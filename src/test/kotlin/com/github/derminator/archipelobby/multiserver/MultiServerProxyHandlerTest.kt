package com.github.derminator.archipelobby.multiserver

import com.github.derminator.archipelobby.data.RoomService
import io.netty.buffer.PooledByteBufAllocator
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.mockito.Mockito.*
import org.springframework.core.io.buffer.DataBufferUtils
import org.springframework.core.io.buffer.DefaultDataBufferFactory
import org.springframework.core.io.buffer.NettyDataBufferFactory
import org.springframework.http.HttpStatus
import org.springframework.web.reactive.socket.CloseStatus
import org.springframework.web.reactive.socket.HandshakeInfo
import org.springframework.web.reactive.socket.WebSocketMessage
import org.springframework.web.reactive.socket.WebSocketSession
import org.springframework.web.server.ResponseStatusException
import reactor.core.publisher.Mono
import java.net.ServerSocket
import java.net.URI
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

class MultiServerProxyHandlerTest {

    private val publicId = "550e8400-e29b-41d4-a716-446655440000"
    private val hostname = "room-$publicId.example.test"
    private val properties = MultiServerProperties(
        publicDomain = "example.test",
        lobbyHost = "lobby.example.test",
    )

    @Test
    fun `root hostname websocket resolves UUID to the internal room ID`(): Unit = runBlocking {
        val hostnameRouting = RoomHostnameRouting(properties)
        val roomService = mock(RoomService::class.java)
        val manager = mock(MultiServerManager::class.java)
        val session = mock(WebSocketSession::class.java)
        val handshake = mock(HandshakeInfo::class.java)
        `when`(session.handshakeInfo).thenReturn(handshake)
        `when`(handshake.uri).thenReturn(URI("wss://$hostname:443/"))
        `when`(handshake.headers).thenReturn(
            org.springframework.http.HttpHeaders().apply { set("Host", "$hostname:443") },
        )
        `when`(roomService.resolveRoomUrlId(publicId)).thenReturn(42L)
        `when`(manager.acquireServerPortLease(42L)).thenReturn(null)
        `when`(session.close(CloseStatus.SERVICE_RESTARTED)).thenReturn(Mono.empty())

        MultiServerProxyHandler(manager, properties, roomService, hostnameRouting)
            .handle(session)
            .block()

        verify(manager).acquireServerPortLease(42L)
    }

    @Test
    fun `legacy room path is not accepted by the hostname proxy handler`(): Unit = runBlocking {
        val roomService = mock(RoomService::class.java)
        val manager = mock(MultiServerManager::class.java)
        val session = mock(WebSocketSession::class.java)
        val handshake = mock(HandshakeInfo::class.java)
        `when`(session.handshakeInfo).thenReturn(handshake)
        `when`(handshake.uri).thenReturn(URI("wss://$hostname:443/rooms/$publicId/ws"))
        `when`(handshake.headers).thenReturn(
            org.springframework.http.HttpHeaders().apply { set("Host", "$hostname:443") },
        )
        `when`(session.close(CloseStatus.NOT_ACCEPTABLE)).thenReturn(Mono.empty())

        MultiServerProxyHandler(
            manager,
            properties,
            roomService,
            RoomHostnameRouting(properties),
        ).handle(session).block()

        verify(roomService, never()).resolveRoomUrlId(publicId)
        verify(manager, never()).isServerGenerationActive(42L, "generation")
        verify(session).close(CloseStatus.NOT_ACCEPTABLE)
    }

    @Test
    fun `unknown websocket room closes as not acceptable`(): Unit = runBlocking {
        val roomService = mock(RoomService::class.java)
        val manager = mock(MultiServerManager::class.java)
        val session = mock(WebSocketSession::class.java)
        val handshake = mock(HandshakeInfo::class.java)
        `when`(session.handshakeInfo).thenReturn(handshake)
        `when`(handshake.uri).thenReturn(URI("wss://$hostname:443/"))
        `when`(handshake.headers).thenReturn(
            org.springframework.http.HttpHeaders().apply { set("Host", "$hostname:443") },
        )
        `when`(roomService.resolveRoomUrlId(publicId)).thenThrow(
            ResponseStatusException(HttpStatus.NOT_FOUND, "Room not found"),
        )
        `when`(session.close(CloseStatus.NOT_ACCEPTABLE)).thenReturn(Mono.empty())

        MultiServerProxyHandler(manager, properties, roomService, RoomHostnameRouting(properties))
            .handle(session)
            .block()

        verify(session).close(CloseStatus.NOT_ACCEPTABLE)
    }

    @Test
    fun `upstream connection failure releases the acquired room port lease`(): Unit = runBlocking {
        val backend = ServerSocket(0)
        val backendThread = Thread {
            runCatching { backend.accept().use { } }
        }.apply { start() }
        val leaseReleased = AtomicBoolean(false)
        val lease = MultiServerPortLease(backend.localPort, "test-generation") {
            leaseReleased.set(true)
        }
        val roomService = mock(RoomService::class.java)
        val manager = mock(MultiServerManager::class.java)
        val session = mock(WebSocketSession::class.java)
        val handshake = mock(HandshakeInfo::class.java)
        `when`(session.handshakeInfo).thenReturn(handshake)
        `when`(handshake.uri).thenReturn(URI("wss://$hostname:443/"))
        `when`(handshake.headers).thenReturn(
            org.springframework.http.HttpHeaders().apply { set("Host", "$hostname:443") },
        )
        `when`(roomService.resolveRoomUrlId(publicId)).thenReturn(42L)
        `when`(manager.acquireServerPortLease(42L)).thenReturn(lease)

        try {
            assertFails {
                MultiServerProxyHandler(manager, properties, roomService, RoomHostnameRouting(properties))
                    .handle(session)
                    .block(Duration.ofSeconds(5))
            }
            assertTrue(leaseReleased.get())
        } finally {
            backend.close()
            backendThread.join(1_000)
        }
    }

    @Test
    fun `copying a frame leaves source buffer ownership with receive pipeline`() {
        val sourceFactory = NettyDataBufferFactory(PooledByteBufAllocator.DEFAULT)
        val source = sourceFactory.wrap("hello".toByteArray())
        val message = WebSocketMessage(WebSocketMessage.Type.TEXT, source)

        val copied = copyMessage(message, DefaultDataBufferFactory.sharedInstance)

        assertEquals(WebSocketMessage.Type.TEXT, copied.type)
        val copiedBytes = ByteArray(copied.payload.readableByteCount())
        copied.payload.read(copiedBytes)
        assertContentEquals("hello".toByteArray(), copiedBytes)
        assertTrue(DataBufferUtils.release(source))
    }
}
