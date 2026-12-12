package com.github.derminator.archipelobby.multiserver

import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.mock.http.server.reactive.MockServerHttpRequest
import org.springframework.mock.web.server.MockServerWebExchange
import org.springframework.web.server.ServerWebExchange
import org.springframework.web.server.WebFilterChain
import reactor.core.publisher.Mono
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RoomHostnameRoutingFilterTest {
    private val publicId = "550e8400-e29b-41d4-a716-446655440000"
    private val filter = RoomHostnameRoutingFilter(
        RoomHostnameRouting(
            MultiServerProperties(
                publicDomain = "example.test",
                lobbyHost = "lobby.example.test",
            ),
        ),
    )

    @Test
    fun `gameplay WebSocket stays on root path for host-aware handler mapping`() {
        val exchange = exchange(
            path = "/",
            host = "room-$publicId.example.test:443",
            websocket = true,
            forwardedHost = "lobby.example.test",
        )
        var forwardedPath: String? = null
        val chain = WebFilterChain { routed ->
            forwardedPath = routed.request.path.value()
            Mono.empty()
        }

        filter.filter(exchange, chain).block()

        assertEquals("/", forwardedPath)
    }

    @Test
    fun `lobby Host is authoritative and normalized to public HTTPS`() {
        val exchange = exchange(
            path = "/",
            host = "lobby.example.test",
            forwardedHost = "room-$publicId.example.test",
        )
        var forwardedExchange: ServerWebExchange? = null
        val chain = WebFilterChain { routed ->
            forwardedExchange = routed
            Mono.empty()
        }

        filter.filter(exchange, chain).block()

        assertEquals("/", forwardedExchange?.request?.path?.value())
        assertEquals("https", forwardedExchange?.request?.uri?.scheme)
    }

    @Test
    fun `forwarded lobby Host cannot authorize an unknown raw Host`() {
        val exchange = exchange(
            path = "/",
            host = "attacker.test",
            forwardedHost = "lobby.example.test",
        )
        var chainCalled = false
        val chain = WebFilterChain {
            chainCalled = true
            Mono.empty()
        }

        filter.filter(exchange, chain).block()

        assertFalse(chainCalled)
        assertEquals(HttpStatus.NOT_FOUND, exchange.response.statusCode)
    }

    @Test
    fun `internal wrapper authority is allowed only for its authenticated endpoint path`() {
        val internalExchange = exchange(
            path = "/internal/multiserver/saves/42",
            host = "localhost:8080",
        )
        var internalChainCalled = false
        filter.filter(internalExchange, WebFilterChain {
            internalChainCalled = true
            Mono.empty()
        }).block()

        val appExchange = exchange(path = "/", host = "localhost:8080")
        var appChainCalled = false
        filter.filter(appExchange, WebFilterChain {
            appChainCalled = true
            Mono.empty()
        }).block()

        assertTrue(internalChainCalled)
        assertFalse(appChainCalled)
        assertEquals(HttpStatus.BAD_REQUEST, appExchange.response.statusCode)
    }

    @Test
    fun `gameplay Host rejects normal HTTP and nonroot paths`() {
        val normalHttpExchange = exchange(path = "/", host = "room-$publicId.example.test")
        val nonrootExchange = exchange(
            path = "/rooms/$publicId/ws",
            host = "room-$publicId.example.test",
            websocket = true,
        )

        filter.filter(normalHttpExchange, WebFilterChain { Mono.empty() }).block()
        filter.filter(nonrootExchange, WebFilterChain { Mono.empty() }).block()

        assertEquals(HttpStatus.NOT_FOUND, normalHttpExchange.response.statusCode)
        assertEquals(HttpStatus.NOT_FOUND, nonrootExchange.response.statusCode)
    }

    @Test
    fun `duplicate raw Host values are rejected`() {
        val exchange = MockServerWebExchange.from(
            MockServerHttpRequest.get("/")
                .header(HttpHeaders.HOST, "lobby.example.test", "room-$publicId.example.test")
                .build(),
        )
        var chainCalled = false

        filter.filter(exchange, WebFilterChain {
            chainCalled = true
            Mono.empty()
        }).block()

        assertFalse(chainCalled)
        assertEquals(HttpStatus.BAD_REQUEST, exchange.response.statusCode)
    }

    private fun exchange(
        path: String,
        host: String,
        websocket: Boolean = false,
        forwardedHost: String? = null,
    ): MockServerWebExchange {
        val request = MockServerHttpRequest.get(path)
            .header(HttpHeaders.HOST, host)
            .apply {
                if (websocket) {
                    header(HttpHeaders.UPGRADE, "websocket")
                    header(HttpHeaders.CONNECTION, "Upgrade")
                }
                if (forwardedHost != null) header("X-Forwarded-Host", forwardedHost)
            }
            .build()
        return MockServerWebExchange.from(request)
    }
}
