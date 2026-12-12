package com.github.derminator.archipelobby.multiserver

import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import kotlin.test.assertEquals
import kotlin.test.assertIs

class RoomHostnameRoutingTest {
    private val publicId = "550e8400-e29b-41d4-a716-446655440000"
    private val routing = RoomHostnameRouting(
        MultiServerProperties(
            publicDomain = "example.test",
            lobbyHost = "lobby.example.test",
        ),
    )

    @Test
    fun `canonical room hostname maps to its UUID with or without explicit TLS port`() {
        assertEquals(
            RoomHostnameRouting.Decision.Room(publicId),
            routing.classify(listOf("room-$publicId.example.test")),
        )
        assertEquals(
            RoomHostnameRouting.Decision.Room(publicId),
            routing.classify(listOf("room-$publicId.example.test:443")),
        )
    }

    @Test
    fun `only the configured lobby hostname is classified as lobby`() {
        assertEquals(
            RoomHostnameRouting.Decision.Lobby,
            routing.classify(listOf("lobby.example.test:443")),
        )
        assertIs<RoomHostnameRouting.Decision.Reject>(
            routing.classify(listOf("admin.example.test")),
        )
    }

    @Test
    fun `noncanonical and off-domain room labels are rejected`() {
        val invalidHosts = listOf(
            "room-${publicId.uppercase()}.example.test",
            "room-$publicId.example.test.evil.test",
            "nested.room-$publicId.example.test",
            "player-$publicId.example.test",
        )
        invalidHosts.forEach { host ->
            assertIs<RoomHostnameRouting.Decision.Reject>(routing.classify(listOf(host)), host)
        }
    }

    @Test
    fun `malformed and nondefault authority ports are rejected as bad requests`() {
        val invalidAuthorities = listOf(
            "room-$publicId.example.test:80",
            "room-$publicId.example.test:8443",
            "room-$publicId.example.test.",
            "room-$publicId.example.test,attacker.test",
            "room-$publicId.example.test/path",
        )
        invalidAuthorities.forEach { authority ->
            val decision = routing.classify(listOf(authority))
            assertEquals(HttpStatus.BAD_REQUEST, assertIs<RoomHostnameRouting.Decision.Reject>(decision).status)
        }
    }

    @Test
    fun `missing or duplicate Host authorities are rejected`() {
        assertEquals(
            HttpStatus.BAD_REQUEST,
            assertIs<RoomHostnameRouting.Decision.Reject>(routing.classify(emptyList())).status,
        )
        assertEquals(
            HttpStatus.BAD_REQUEST,
            assertIs<RoomHostnameRouting.Decision.Reject>(
                routing.classify(listOf("lobby.example.test", "room-$publicId.example.test")),
            ).status,
        )
    }

    @Test
    fun `hostname routing is disabled when no public routing configuration is supplied`() {
        assertEquals(
            RoomHostnameRouting.Decision.Disabled,
            RoomHostnameRouting(MultiServerProperties()).classify(emptyList()),
        )
    }
}
