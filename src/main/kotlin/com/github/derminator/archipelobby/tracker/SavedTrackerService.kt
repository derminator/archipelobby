package com.github.derminator.archipelobby.tracker

import com.github.derminator.archipelobby.data.RoomService
import com.github.derminator.archipelobby.generator.PythonScriptRunner
import com.github.derminator.archipelobby.multiserver.MultiServerManager
import com.github.derminator.archipelobby.multiserver.MultiServerProperties
import com.github.derminator.archipelobby.multiserver.SaveDataService
import jakarta.annotation.PostConstruct
import jakarta.annotation.PreDestroy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.core.io.ClassPathResource
import org.springframework.stereotype.Service
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

@Service
@ConditionalOnProperty("archipelobby.multiserver.enabled", havingValue = "true")
class SavedTrackerService(
    private val saveDataService: SaveDataService,
    private val multiServerManager: MultiServerManager,
    private val roomService: RoomService,
    private val pythonScriptRunner: PythonScriptRunner,
    private val multiServerProperties: MultiServerProperties,
    private val locationCheckSender: LocationCheckSender,
) : TrackerService {
    private val logger = LoggerFactory.getLogger(SavedTrackerService::class.java)
    private val locationCache = ConcurrentHashMap<Pair<Long, Int>, CachedLocationData>()
    private val scriptPaths = mutableListOf<Path>()
    private lateinit var locationDetailsScriptPath: Path

    private data class CachedLocationData(val data: SlotLocations, val timestamp: Instant)

    private val jsonMapper = JsonMapper.builder()
        .addModule(KotlinModule.Builder().build())
        .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
        .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
        .build()

    private val archipelagoDir: String by lazy {
        File(multiServerProperties.scriptPath).absoluteFile.parent ?: "."
    }

    @PostConstruct
    fun init() {
        locationDetailsScriptPath = extractScript("scripts/location_details.py", "location_details", ".py")
    }

    private fun extractScript(classpath: String, prefix: String, suffix: String): Path {
        val tempFile = Files.createTempFile(prefix, suffix)
        ClassPathResource(classpath).inputStream.use { input ->
            Files.copy(input, tempFile, StandardCopyOption.REPLACE_EXISTING)
        }
        scriptPaths.add(tempFile)
        return tempFile
    }

    @PreDestroy
    fun cleanup() {
        scriptPaths.forEach { runCatching { Files.deleteIfExists(it) } }
    }

    override suspend fun getTrackerData(roomId: Long): TrackerData {
        if (!multiServerManager.isRunning(roomId)) {
            return TrackerData(emptyList(), "Tracker unavailable while the server is stopped.")
        }
        return try {
            val bytes = saveDataService.get(roomId) ?: error("No saved tracker data")
            val envelope = jsonMapper.readTree(bytes)
            val version = envelope.get("formatVersion")
            require(version != null && version.isIntegralNumber && version.canConvertToInt() && version.asInt() == 1) {
                "Unsupported JSON save format"
            }
            val projection = envelope.get("tracker") ?: error("Missing tracker projection")
            val snapshot = jsonMapper.treeToValue(projection, TrackerSnapshot::class.java)
            TrackerData(snapshot.players.map { player ->
                PlayerProgress(
                    player.slot, player.name, player.game, player.checksDone, player.checksTotal,
                    when (player.statusCode) {
                        0 -> "Disconnected"
                        5 -> "Connected"
                        10 -> "Ready"
                        20 -> "Playing"
                        30 -> "Goal Completed"
                        else -> "Unknown"
                    },
                )
            })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The save contains passwords and stored game data. Do not log parse
            // exceptions, which can include input excerpts.
            logger.warn("Failed to read tracker data for room {} ({})", roomId, e.javaClass.simpleName)
            TrackerData(emptyList(), "Tracker unavailable. Please try again.")
        }
    }

    override suspend fun getSlotLocations(roomId: Long, slot: Int): SlotLocations? {
        if (multiServerManager.getServerPort(roomId) == null) return null

        val cacheKey = roomId to slot
        val cached = locationCache[cacheKey]
        if (cached != null && cached.timestamp.plusSeconds(CACHE_TTL_SECONDS).isAfter(Instant.now())) {
            return cached.data
        }

        return withTrackerFiles(roomId) { multidata, save ->
            val output = withContext(Dispatchers.IO) {
                pythonScriptRunner.run(
                    locationDetailsScriptPath.toAbsolutePath().toString(),
                    archipelagoDir,
                    multidata.toAbsolutePath().toString(),
                    save.toAbsolutePath().toString(),
                    slot.toString(),
                )
            }
            val jsonLine = output.lines().lastOrNull { it.trimStart().startsWith("{") } ?: return@withTrackerFiles null
            val data = jsonMapper.readValue(jsonLine, SlotLocations::class.java)
            locationCache[cacheKey] = CachedLocationData(data, Instant.now())
            data
        }
    }

    override suspend fun sendLocationChecks(roomId: Long, slotName: String, game: String, locationIds: List<Long>): Boolean {
        val port = multiServerManager.getServerPort(roomId) ?: return false

        return try {
            val success = locationCheckSender.sendLocationChecks(port, slotName, game, locationIds)
            if (success) {
                invalidateCache(roomId)
            } else {
                logger.warn("Failed to send location checks for room {}", roomId)
            }
            success
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Failed to send location checks for room {} ({})", roomId, e.javaClass.simpleName)
            false
        }
    }

    override fun invalidateCache(roomId: Long) {
        locationCache.keys.removeIf { it.first == roomId }
    }

    private suspend fun <T> withTrackerFiles(
        roomId: Long,
        block: suspend (multidata: Path, save: Path) -> T?,
    ): T? {
        val multidataBytes = roomService.getGeneratedGameBytes(roomId) ?: return null
        val saveBytes = saveDataService.get(roomId) ?: return null
        val workDir = withContext(Dispatchers.IO) { Files.createTempDirectory("archipelobby-tracker-") }
        return try {
            val multidata = workDir.resolve("game.archipelago")
            val save = workDir.resolve("game.json")
            withContext(Dispatchers.IO) {
                Files.write(multidata, multidataBytes)
                Files.write(save, saveBytes)
            }
            block(multidata, save)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Saved data can contain passwords and stored game state; avoid logging exception details.
            logger.warn("Failed to read tracker locations for room {} ({})", roomId, e.javaClass.simpleName)
            null
        } finally {
            withContext(Dispatchers.IO) {
                runCatching {
                    Files.walk(workDir).use { paths ->
                        paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
                    }
                }
            }
        }
    }

    private data class TrackerSnapshot(val players: List<SavedPlayer>)

    private data class SavedPlayer(
        val slot: Int,
        val name: String,
        val game: String,
        val checksDone: Int,
        val checksTotal: Int,
        val statusCode: Int,
    )

    companion object {
        private const val CACHE_TTL_SECONDS = 30L
    }
}
