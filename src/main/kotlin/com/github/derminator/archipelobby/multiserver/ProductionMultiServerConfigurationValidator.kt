package com.github.derminator.archipelobby.multiserver

import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component
import java.net.URI

@Component
@Profile("prod")
class ProductionMultiServerConfigurationValidator(
    private val properties: MultiServerProperties,
    private val routing: RoomHostnameRouting,
    @Value("\${archipelobby.discord.bot-login.base-url}") private val publicBaseUrl: String,
) {
    init {
        require(routing.enabled) {
            "Production requires archipelobby.multiserver.public-domain and lobby-host"
        }
        require(properties.host == LOOPBACK && properties.bindHost == LOOPBACK) {
            "Production MultiServer proxy and child listeners must bind to $LOOPBACK"
        }
        require(isValidPublicOrigin(publicBaseUrl, routing.lobbyHostname)) {
            "Production public base URL must be HTTPS on the configured lobby hostname"
        }
        require(isLoopbackInternalBaseUrl(properties.internalBaseUrl)) {
            "MultiServer internal-base-url must target localhost or 127.0.0.1"
        }
    }

    private fun isValidPublicOrigin(value: String, lobbyHost: String): Boolean {
        val uri = runCatching { URI(value) }.getOrNull() ?: return false
        return uri.scheme == "https" &&
                uri.host.equals(lobbyHost, ignoreCase = true) &&
                uri.rawUserInfo == null &&
                uri.port in setOf(-1, 443) &&
                uri.rawPath.isNullOrEmpty() &&
                uri.rawQuery == null &&
                uri.rawFragment == null
    }

    private fun isLoopbackInternalBaseUrl(value: String): Boolean {
        val uri = runCatching { URI(value) }.getOrNull() ?: return false
        return uri.scheme == "http" &&
                uri.host?.lowercase() in setOf("localhost", LOOPBACK) &&
                uri.rawUserInfo == null &&
                uri.port in 1..65535 &&
                uri.rawQuery == null &&
                uri.rawFragment == null
    }

    companion object {
        private const val LOOPBACK = "127.0.0.1"
    }
}
