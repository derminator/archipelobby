package com.github.derminator.archipelobby

import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.mock.env.MockEnvironment
import org.springframework.mock.http.server.reactive.MockServerHttpRequest
import org.springframework.mock.web.server.MockServerWebExchange
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.web.server.WebFilterExchange
import org.springframework.security.web.server.savedrequest.WebSessionServerRequestCache
import org.springframework.web.server.WebFilterChain
import reactor.core.publisher.Mono
import java.net.URI
import kotlin.test.assertEquals

class SecurityConfigurationTest {

    @Test
    fun `login without a room redirect honors the saved request`() {
        val exchange = MockServerWebExchange.from(
            MockServerHttpRequest.get("/rooms").accept(MediaType.TEXT_HTML).build(),
        )
        WebSessionServerRequestCache().saveRequest(exchange).block()

        val handler = SecurityConfiguration(MockEnvironment()).loginRedirectSuccessHandler()
        val webFilterExchange = WebFilterExchange(exchange, WebFilterChain { Mono.empty() })

        handler.onAuthenticationSuccess(
            webFilterExchange,
            UsernamePasswordAuthenticationToken("user", "password"),
        ).block()

        assertEquals(URI.create("/rooms"), exchange.response.headers.location)
    }

    @Test
    fun `login with a room redirect prefers the room over the saved request`() {
        val exchange = MockServerWebExchange.from(
            MockServerHttpRequest.get("/rooms").accept(MediaType.TEXT_HTML).build(),
        )
        WebSessionServerRequestCache().saveRequest(exchange).block()
        exchange.session.block()!!.attributes[SecurityConfiguration.LOGIN_REDIRECT_SESSION_KEY] = "/rooms/room-id"

        val handler = SecurityConfiguration(MockEnvironment()).loginRedirectSuccessHandler()
        val webFilterExchange = WebFilterExchange(exchange, WebFilterChain { Mono.empty() })

        handler.onAuthenticationSuccess(
            webFilterExchange,
            UsernamePasswordAuthenticationToken("user", "password"),
        ).block()

        assertEquals(URI.create("/rooms/room-id"), exchange.response.headers.location)
    }
}
