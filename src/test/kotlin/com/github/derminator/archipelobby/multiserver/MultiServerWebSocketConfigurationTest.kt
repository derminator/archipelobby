package com.github.derminator.archipelobby.multiserver

import com.github.derminator.archipelobby.data.RoomService
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.http.HttpHeaders
import org.springframework.mock.http.server.reactive.MockServerHttpRequest
import org.springframework.mock.web.server.MockServerWebExchange
import org.springframework.web.reactive.HandlerMapping
import kotlin.test.assertNull
import kotlin.test.assertSame

class MultiServerWebSocketConfigurationTest {
    private val publicId = "550e8400-e29b-41d4-a716-446655440000"
    private val roomHost = "room-$publicId.example.test:443"
    private val routing = RoomHostnameRouting(
        MultiServerProperties(publicDomain = "example.test", lobbyHost = "lobby.example.test"),
    )
    private val handler = MultiServerProxyHandler(
        mock(MultiServerManager::class.java),
        MultiServerProperties(publicDomain = "example.test", lobbyHost = "lobby.example.test"),
        mock(RoomService::class.java),
        routing,
    )

    private fun withMapping(test: (HandlerMapping) -> Unit) {
        val context = AnnotationConfigApplicationContext()
        context.beanFactory.registerSingleton("multiServerProxyHandler", handler)
        context.beanFactory.registerSingleton("roomHostnameRouting", routing)
        context.register(MultiServerWebSocketConfiguration::class.java)
        context.refresh()
        try {
            test(context.getBean("multiServerHandlerMapping", HandlerMapping::class.java))
        } finally {
            context.close()
        }
    }

    @Test
    fun `root WebSocket path maps only when the raw Host selects a room`() {
        val exchange = MockServerWebExchange.from(
            MockServerHttpRequest.get("/")
                .header(HttpHeaders.HOST, roomHost)
                .header(HttpHeaders.UPGRADE, "websocket")
                .header(HttpHeaders.CONNECTION, "keep-alive, Upgrade")
                .build(),
        )

        withMapping { mapping -> assertSame(handler, mapping.getHandler(exchange).block()) }
    }

    @Test
    fun `legacy room path is not a WebSocket route`() {
        val exchange = MockServerWebExchange.from(
            MockServerHttpRequest.get("/rooms/$publicId/ws")
                .header(HttpHeaders.HOST, roomHost)
                .header(HttpHeaders.UPGRADE, "websocket")
                .header(HttpHeaders.CONNECTION, "Upgrade")
                .build(),
        )

        withMapping { mapping -> assertNull(mapping.getHandler(exchange).block()) }
    }
}
