package com.github.derminator.archipelobby.multiserver

import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import java.net.URI
import java.util.*

@Component
class RoomHostnameRouting(private val properties: MultiServerProperties) {
    sealed interface Decision {
        data object Disabled : Decision
        data object Lobby : Decision
        data class Room(val publicId: String) : Decision
        data class Reject(val status: HttpStatus) : Decision
    }

    private val publicDomain = properties.publicDomain.lowercase(Locale.ROOT)
    private val lobbyHost = properties.lobbyHost.lowercase(Locale.ROOT)
    val publicDomainName: String get() = publicDomain
    val lobbyHostname: String get() = lobbyHost
    val internalAuthority: String = requireNotNull(URI(properties.internalBaseUrl).rawAuthority)
        .lowercase(Locale.ROOT)
    val enabled: Boolean = publicDomain.isNotBlank() || lobbyHost.isNotBlank()

    init {
        if (enabled) {
            require(publicDomain.isNotBlank() && lobbyHost.isNotBlank()) {
                "Both archipelobby.multiserver.public-domain and lobby-host must be configured together"
            }
            require(publicDomain == properties.publicDomain && isDnsName(publicDomain, requireDot = true)) {
                "archipelobby.multiserver.public-domain must be a canonical DNS suffix"
            }
            require(lobbyHost == properties.lobbyHost && isDnsName(lobbyHost, requireDot = true)) {
                "archipelobby.multiserver.lobby-host must be a canonical DNS hostname"
            }
            require(lobbyHost == publicDomain || lobbyHost.endsWith(".$publicDomain")) {
                "archipelobby.multiserver.lobby-host must be the public domain or one of its subdomains"
            }
        }
    }

    fun classify(hostAuthorities: List<String>): Decision {
        if (!enabled) return Decision.Disabled
        if (hostAuthorities.size != 1) return Decision.Reject(HttpStatus.BAD_REQUEST)

        val host = parseAuthority(hostAuthorities.single())
            ?: return Decision.Reject(HttpStatus.BAD_REQUEST)
        if (host.equals(lobbyHost, ignoreCase = true)) return Decision.Lobby

        val publicId = roomPublicId(host)
            ?: return Decision.Reject(HttpStatus.NOT_FOUND)
        return Decision.Room(publicId)
    }

    fun roomPublicId(hostAuthorities: List<String>): String? =
        (classify(hostAuthorities) as? Decision.Room)?.publicId

    private fun roomPublicId(host: String): String? {
        val suffix = ".${publicDomain}"
        if (!host.endsWith(suffix, ignoreCase = true)) return null

        val label = host.dropLast(suffix.length)
        if (label.isBlank() || '.' in label || !label.startsWith("room-")) return null

        val publicId = label.removePrefix("room-")
        if (!UUID_PATTERN.matches(publicId)) return null
        return runCatching { UUID.fromString(publicId).toString() }
            .getOrNull()
            ?.takeIf { it == publicId }
    }

    private fun parseAuthority(authority: String): String? {
        if (authority.isBlank() || authority != authority.trim()) return null
        if (authority.any { it <= ' ' || it >= '\u007f' || it in ",/@\\[]" }) return null

        val colonCount = authority.count { it == ':' }
        val host = when {
            colonCount == 0 -> authority
            colonCount == 1 && authority.endsWith(":443") -> authority.dropLast(4)
            else -> return null
        }
        return host.takeIf { isDnsName(it, requireDot = false) }
    }

    private fun isDnsName(host: String, requireDot: Boolean): Boolean {
        if (host.isEmpty() || host.length > 253) return false
        if (requireDot && '.' !in host) return false
        return host.split('.').all { label ->
            label.length in 1..63 &&
                    label.first().isLetterOrDigitAscii() &&
                    label.last().isLetterOrDigitAscii() &&
                    label.all { it.isLetterOrDigitAscii() || it == '-' }
        }
    }

    private fun Char.isLetterOrDigitAscii(): Boolean =
        this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'

    companion object {
        private val UUID_PATTERN = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    }
}
