package com.github.derminator.archipelobby.multiserver

import com.github.derminator.archipelobby.data.RoomRepository
import com.github.derminator.archipelobby.generator.PythonScriptRunner
import kotlinx.coroutines.*
import kotlinx.coroutines.reactive.asFlow
import kotlinx.coroutines.reactor.awaitSingleOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.SmartLifecycle
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.lang.Process
import java.lang.Runnable
import java.lang.Thread
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@Service
@ConditionalOnProperty("archipelobby.multiserver.enabled", havingValue = "true")
class ProcessMultiServerManager(
    private val properties: MultiServerProperties,
    private val roomRepository: RoomRepository,
    private val pythonScriptRunner: PythonScriptRunner,
    private val internalToken: InternalToken,
) : MultiServerManager, SmartLifecycle {

    private val logger = LoggerFactory.getLogger(ProcessMultiServerManager::class.java)
    private val processes = ConcurrentHashMap<Long, ManagedServer>()
    private val roomLocks = ConcurrentHashMap<Long, Mutex>()
    private val allocationMutex = Mutex()
    private val pendingPorts = ConcurrentHashMap.newKeySet<Int>()
    private val portLeaseCounts = ConcurrentHashMap<Int, AtomicInteger>()
    private val lifecycleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var running = false

    private data class ManagedServer(
        val process: Process,
        val port: Int,
        val logThread: Thread,
        val readyToken: String,
        @Volatile var ready: Boolean = false,
    )

    private fun lockFor(roomId: Long): Mutex = roomLocks.computeIfAbsent(roomId) { Mutex() }

    private fun archipelagoDir(): String =
        File(properties.scriptPath).absoluteFile.parent ?: "."

    override suspend fun startServer(roomId: Long) {
        try {
            startServerLocked(roomId)
        } catch (e: IllegalArgumentException) {
            throw ResponseStatusException(HttpStatus.CONFLICT, e.message ?: "Unable to start MultiServer", e)
        } catch (e: IllegalStateException) {
            throw ResponseStatusException(HttpStatus.CONFLICT, e.message ?: "Unable to start MultiServer", e)
        }
    }

    private suspend fun startServerLocked(roomId: Long) {
        lockFor(roomId).withLock {
            val existing = processes[roomId]
            if (existing != null && existing.process.isAlive) {
                logger.info("Server for room {} is already running on port {}", roomId, existing.port)
                return
            }
            if (existing != null) {
                processes.remove(roomId, existing)
            }

            val room = roomRepository.findById(roomId).awaitSingleOrNull()
                ?: throw IllegalArgumentException("Room $roomId not found")

            if (!room.isGenerated) {
                throw IllegalStateException("Room $roomId does not have a generated game")
            }

            val port = allocatePort()
            try {
                logger.info("Starting MultiServer for room {} on port {}", roomId, port)
                val readyToken = UUID.randomUUID().toString()

                val process = pythonScriptRunner.runInBackground(
                    scriptPath = properties.wrapperScriptPath,
                    extraEnv = mapOf(
                        "ARCHIPELOBBY_SPRING_TOKEN" to internalToken.value,
                        "ARCHIPELOBBY_READY_TOKEN" to readyToken,
                    ),
                    "--spring-url", properties.internalBaseUrl,
                    "--room-id", roomId.toString(),
                    "--archipelago-dir", archipelagoDir(),
                    "--port", port.toString(),
                    "--host", properties.bindHost,
                )

                lateinit var managed: ManagedServer
                val logThread = Thread({
                    BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line == "$READY_PREFIX$readyToken" &&
                                process.isAlive && processes[roomId] === managed
                            ) {
                                managed.ready = true
                                logger.info(
                                    "MultiServer for room {} is accepting connections on port {}",
                                    roomId,
                                    port,
                                )
                            } else {
                                logger.info("[multiserver:{}] {}", roomId, line)
                            }
                        }
                    }
                    val exitCode = process.waitFor()
                    // CAS remove so a racing startServer that already put a fresh
                    // ManagedServer for this room isn't clobbered.
                    processes.remove(roomId, managed)
                    if (exitCode != 0) {
                        logger.error("MultiServer for room {} exited with code {}", roomId, exitCode)
                    } else {
                        logger.info("MultiServer for room {} stopped", roomId)
                    }
                }, "multiserver-log-$roomId").apply { isDaemon = true }

                managed = ManagedServer(process, port, logThread, readyToken)
                processes[roomId] = managed
                logThread.start()

                if (!process.isAlive) {
                    processes.remove(roomId, managed)
                    throw IllegalStateException("MultiServer for room $roomId exited immediately")
                }

                logger.info("MultiServer for room {} started on port {}", roomId, port)
            } finally {
                pendingPorts.remove(port)
            }
        }
    }

    override suspend fun stopServer(roomId: Long) {
        lockFor(roomId).withLock {
            val managed = processes[roomId] ?: return
            if (!managed.process.isAlive) {
                processes.remove(roomId, managed)
                return
            }

            logger.info("Stopping MultiServer for room {} (port {})", roomId, managed.port)
            managed.process.destroy()
            val stopped = withContext(Dispatchers.IO) {
                managed.process.waitFor(10, TimeUnit.SECONDS)
            }
            if (!stopped) {
                logger.warn("MultiServer for room {} did not stop gracefully, forcing", roomId)
                managed.process.destroyForcibly()
                val forced = withContext(Dispatchers.IO) {
                    managed.process.waitFor(10, TimeUnit.SECONDS)
                }
                if (!forced) {
                    logger.error("MultiServer for room {} did not exit after being forced", roomId)
                }
            }
        }
    }

    override fun isRunning(roomId: Long): Boolean = aliveServer(roomId) != null

    override fun isServerReady(roomId: Long): Boolean = aliveServer(roomId)?.ready == true

    override fun isServerGenerationActive(roomId: Long, generation: String): Boolean =
        aliveServer(roomId)?.let { it.ready && it.readyToken == generation } == true

    override suspend fun acquireServerPortLease(roomId: Long): MultiServerPortLease? =
        lockFor(roomId).withLock roomLock@{
            val managed = aliveServer(roomId)?.takeIf { it.ready } ?: return@roomLock null
            allocationMutex.withLock allocationLock@{
                if (processes[roomId] !== managed || !managed.process.isAlive || !managed.ready) {
                    return@allocationLock null
                }
                portLeaseCounts.computeIfAbsent(managed.port) { AtomicInteger() }.incrementAndGet()
                MultiServerPortLease(managed.port, managed.readyToken) {
                    releasePortLease(managed.port)
                }
            }
        }

    private fun releasePortLease(port: Int) {
        portLeaseCounts.computeIfPresent(port) { _, count ->
            if (count.decrementAndGet() == 0) null else count
        }
    }

    /**
     * The room's managed server, but only while its process is alive. If the
     * process has exited, drops the stale entry (the log thread also removes it,
     * but asynchronously) so callers never observe a dead — or since-reused —
     * server.
     */
    private fun aliveServer(roomId: Long): ManagedServer? {
        val managed = processes[roomId] ?: return null
        if (!managed.process.isAlive) {
            processes.remove(roomId, managed)
            return null
        }
        return managed
    }

    private suspend fun allocatePort(): Int = allocationMutex.withLock {
        val usedPorts = processes.values.mapTo(mutableSetOf()) { it.port }
        usedPorts.addAll(pendingPorts)
        usedPorts.addAll(portLeaseCounts.keys)
        val port = (properties.portRangeStart..properties.portRangeEnd).firstOrNull {
            it !in usedPorts && canBind(it)
        }
            ?: error("No available ports in range ${properties.portRangeStart}-${properties.portRangeEnd}")
        // Reserve the port so a concurrent allocation for a different room doesn't
        // pick it before this caller can put a ManagedServer in `processes`.
        pendingPorts.add(port)
        port
    }

    private fun canBind(port: Int): Boolean = runCatching {
        ServerSocket().use { socket ->
            socket.reuseAddress = false
            socket.bind(InetSocketAddress(properties.bindHost, port))
        }
    }.isSuccess

    // SmartLifecycle

    override fun start() {
        running = true
        logger.info("Auto-starting MultiServers for rooms with generated games")
        lifecycleScope.launch {
            roomRepository.findByGeneratedGameFilePathIsNotNull().asFlow().collect { room ->
                if (room.isGenerated && room.id != null) {
                    try {
                        startServer(room.id)
                    } catch (e: Exception) {
                        logger.error("Failed to auto-start MultiServer for room {}", room.id, e)
                    }
                }
            }
        }
    }

    override fun stop(callback: Runnable) {
        logger.info("Shutting down all MultiServers")
        lifecycleScope.launch {
            try {
                stopAll()
            } finally {
                running = false
                callback.run()
            }
        }
    }

    override fun stop() {
        // SmartLifecycle.stop(Runnable) is preferred; this fallback supports direct
        // invocation of the synchronous variant.
        runBlocking { stopAll() }
        running = false
    }

    private suspend fun stopAll() = coroutineScope {
        processes.keys.toList().forEach { roomId ->
            launch { runCatching { stopServer(roomId) } }
        }
    }

    override fun isRunning(): Boolean = running

    override fun getPhase(): Int = Int.MAX_VALUE - 1

    companion object {
        private const val READY_PREFIX = "ARCHIPELOBBY_READY="
    }
}
