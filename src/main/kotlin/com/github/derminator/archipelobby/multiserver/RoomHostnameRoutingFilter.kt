package com.github.derminator.archipelobby.multiserver

import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import org.springframework.web.server.WebFilter
import org.springframework.web.server.WebFilterChain
import org.springframework.web.util.UriComponentsBuilder
import reactor.core.publisher.Mono

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
class RoomHostnameRoutingFilter(
    private val routing: RoomHostnameRouting,
) : WebFilter {
    override fun filter(exchange: ServerWebExchange, chain: WebFilterChain): Mono<Void> {
        val request = exchange.request
        val hostAuthorities = request.headers.getOrEmpty(HttpHeaders.HOST)
        if (isInternalWrapperRequest(request.path.value(), hostAuthorities)) return chain.filter(exchange)

        when (val decision = routing.classify(hostAuthorities)) {
            RoomHostnameRouting.Decision.Disabled -> return chain.filter(exchange)
            RoomHostnameRouting.Decision.Lobby -> {
                if (request.method == HttpMethod.GET &&
                    request.path.value() == "/" &&
                    isWebSocketUpgrade(request.headers)
                ) {
                    return reject(exchange, HttpStatus.NOT_FOUND)
                }

                val publicUri = UriComponentsBuilder.fromUri(request.uri)
                    .scheme("https")
                    .host(routing.lobbyHostname)
                    .port(-1)
                    .build(true)
                    .toUri()
                val normalizedRequest = request.mutate().uri(publicUri).build()
                return chain.filter(exchange.mutate().request(normalizedRequest).build())
            }

            is RoomHostnameRouting.Decision.Reject -> return reject(exchange, decision.status)
            is RoomHostnameRouting.Decision.Room -> {
                if (request.method != HttpMethod.GET ||
                    request.path.value() != "/" ||
                    request.uri.rawQuery != null ||
                    !isWebSocketUpgrade(request.headers)
                ) return reject(exchange, HttpStatus.NOT_FOUND)
                return chain.filter(exchange)
            }
        }
    }

    private fun isInternalWrapperRequest(path: String, authorities: List<String>): Boolean =
        authorities.size == 1 &&
                authorities.single().equals(routing.internalAuthority, ignoreCase = true) &&
                (path == "/internal/multiserver" || path.startsWith("/internal/multiserver/"))

    private fun isWebSocketUpgrade(headers: HttpHeaders): Boolean {
        val upgrades = headers.getOrEmpty(HttpHeaders.UPGRADE)
        if (upgrades.size != 1 || !upgrades.single().equals("websocket", ignoreCase = true)) return false
        return headers.getOrEmpty(HttpHeaders.CONNECTION)
            .flatMap { it.split(',') }
            .any { it.trim().equals("upgrade", ignoreCase = true) }
    }

    private fun reject(exchange: ServerWebExchange, status: HttpStatus): Mono<Void> {
        exchange.response.statusCode = status
        return exchange.response.setComplete()
    }
}
