package com.github.derminator.archipelobby.multiserver

import java.util.concurrent.atomic.AtomicBoolean

interface MultiServerManager {
    suspend fun startServer(roomId: Long)
    suspend fun stopServer(roomId: Long)
    fun isRunning(roomId: Long): Boolean
    fun isServerReady(roomId: Long): Boolean

    /** A generation-bound reservation held until the downstream WebSocket closes. */
    suspend fun acquireServerPortLease(roomId: Long): MultiServerPortLease? = null

    fun isServerGenerationActive(roomId: Long, generation: String): Boolean = false

}

class MultiServerPortLease internal constructor(
    val port: Int,
    val generation: String,
    private val releaseReservation: () -> Unit,
) : AutoCloseable {
    private val released = AtomicBoolean(false)

    override fun close() {
        if (released.compareAndSet(false, true)) releaseReservation()
    }
}
