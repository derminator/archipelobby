package com.github.derminator.archipelobby.multiserver

import com.github.derminator.archipelobby.data.RoomService
import jakarta.annotation.PreDestroy
import kotlinx.coroutines.reactor.mono
import org.slf4j.LoggerFactory
import org.springframework.core.io.buffer.DataBufferFactory
import org.springframework.stereotype.Component
import org.springframework.web.reactive.socket.CloseStatus
import org.springframework.web.reactive.socket.WebSocketHandler
import org.springframework.web.reactive.socket.WebSocketMessage
import org.springframework.web.reactive.socket.WebSocketSession
import org.springframework.web.reactive.socket.client.ReactorNettyWebSocketClient
import org.springframework.web.server.ResponseStatusException
import reactor.core.publisher.Mono
import reactor.netty.http.client.HttpClient
import reactor.netty.resources.ConnectionProvider
import java.net.URI

/**
 * Reverse-proxy a downstream client WebSocket connection to the local
 * MultiServer process for a given room. Spring serves all rooms on its
 * common port; this handler establishes the upstream connection and pipes
 * frames in both directions.
 */
@Component
class MultiServerProxyHandler(
    private val multiServerManager: MultiServerManager,
    private val properties: MultiServerProperties,
    private val roomService: RoomService,
    private val hostnameRouting: RoomHostnameRouting,
) : WebSocketHandler {

    private val logger = LoggerFactory.getLogger(MultiServerProxyHandler::class.java)
    private val connectionProvider = ConnectionProvider.create("multiserver-proxy")
    private val client = ReactorNettyWebSocketClient(HttpClient.create(connectionProvider))

    @PreDestroy
    fun shutdown() {
        connectionProvider.dispose()
    }

    override fun handle(session: WebSocketSession): Mono<Void> {
        val roomUrlId = extractRoomUrlId(session) ?: return session.close(CloseStatus.NOT_ACCEPTABLE)
        return mono { roomService.resolveRoomUrlId(roomUrlId) }
            .flatMap { roomId ->
                mono {
                    multiServerManager.acquireServerPortLease(roomId)
                        ?.let(PortLeaseResult::Acquired)
                        ?: PortLeaseResult.Unavailable
                }.flatMap { result ->
                    when (result) {
                        is PortLeaseResult.Acquired -> Mono.using(
                            { result.lease },
                            { lease -> proxy(session, roomId, lease) },
                            MultiServerPortLease::close,
                        )

                        PortLeaseResult.Unavailable -> session.close(CloseStatus.SERVICE_RESTARTED)
                    }
                }
            }
            .onErrorResume(ResponseStatusException::class.java) {
                session.close(CloseStatus.NOT_ACCEPTABLE)
            }
    }

    private fun proxy(
        downstream: WebSocketSession,
        roomId: Long,
        lease: MultiServerPortLease,
    ): Mono<Void> {
        val upstreamUri = URI("ws://${properties.host}:${lease.port}")
        return client.execute(upstreamUri) { upstream ->
            if (!multiServerManager.isServerGenerationActive(roomId, lease.generation)) {
                upstream.close(CloseStatus.SERVICE_RESTARTED)
                    .then(downstream.close(CloseStatus.SERVICE_RESTARTED))
            } else {
                val downToUp = upstream.send(downstream.receive().map { copyMessage(it, upstream.bufferFactory()) })
                val upToDown = downstream.send(upstream.receive().map { copyMessage(it, downstream.bufferFactory()) })
                Mono.firstWithSignal(downToUp, upToDown)
            }
        }.doOnError { e -> logger.warn("WebSocket proxy error", e) }
    }

    private fun extractRoomUrlId(session: WebSocketSession): String? {
        if (session.handshakeInfo.uri.path != "/") return null
        return hostnameRouting.roomPublicId(
            session.handshakeInfo.headers.getOrEmpty(org.springframework.http.HttpHeaders.HOST),
        )
    }

    private sealed interface PortLeaseResult {
        data class Acquired(val lease: MultiServerPortLease) : PortLeaseResult
        data object Unavailable : PortLeaseResult
    }
}

/**
 * Copy a frame between sessions without transferring ownership of the source
 * payload. The receiver pipeline remains responsible for releasing that buffer.
 */
internal fun copyMessage(message: WebSocketMessage, target: DataBufferFactory): WebSocketMessage {
    val payload = message.payload
    val bytes = ByteArray(payload.readableByteCount())
    payload.read(bytes)
    return WebSocketMessage(message.type, target.wrap(bytes))
}
