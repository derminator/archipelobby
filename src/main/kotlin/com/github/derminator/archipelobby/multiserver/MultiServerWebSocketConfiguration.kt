package com.github.derminator.archipelobby.multiserver

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.Ordered
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.web.reactive.HandlerMapping
import org.springframework.web.reactive.handler.AbstractHandlerMapping
import org.springframework.web.reactive.socket.WebSocketHandler
import org.springframework.web.reactive.socket.server.support.WebSocketHandlerAdapter
import org.springframework.web.server.ServerWebExchange
import reactor.core.publisher.Mono

@Configuration
class MultiServerWebSocketConfiguration {
    @Bean
    fun multiServerHandlerMapping(
        handler: MultiServerProxyHandler,
        routing: RoomHostnameRouting,
    ): HandlerMapping = RoomHostnameWebSocketHandlerMapping(handler, routing)

    @Bean
    fun webSocketHandlerAdapter(): WebSocketHandlerAdapter = WebSocketHandlerAdapter()
}

private class RoomHostnameWebSocketHandlerMapping(
    private val handler: WebSocketHandler,
    private val routing: RoomHostnameRouting,
) : AbstractHandlerMapping() {
    init {
        order = HIGHEST_PRECEDENCE
    }

    override fun getHandlerInternal(exchange: ServerWebExchange): Mono<*> {
        val request = exchange.request
        if (request.method != HttpMethod.GET || request.path.value() != "/" || !isWebSocketUpgrade(request.headers)) {
            return Mono.empty<Any>()
        }
        return when (routing.classify(request.headers.getOrEmpty(HttpHeaders.HOST))) {
            is RoomHostnameRouting.Decision.Room -> Mono.just(handler)
            else -> Mono.empty<Any>()
        }
    }

    private fun isWebSocketUpgrade(headers: HttpHeaders): Boolean {
        val upgrades = headers.getOrEmpty(HttpHeaders.UPGRADE)
        if (upgrades.size != 1 || !upgrades.single().equals("websocket", ignoreCase = true)) return false
        return headers.getOrEmpty(HttpHeaders.CONNECTION)
            .flatMap { it.split(',') }
            .any { it.trim().equals("upgrade", ignoreCase = true) }
    }
}
