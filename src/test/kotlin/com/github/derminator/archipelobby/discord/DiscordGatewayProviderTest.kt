package com.github.derminator.archipelobby.discord

import discord4j.core.DiscordClient
import discord4j.core.DiscordClientBuilder
import discord4j.core.GatewayDiscordClient
import discord4j.core.shard.GatewayBootstrap
import discord4j.gateway.GatewayClient
import discord4j.gateway.GatewayOptions
import discord4j.gateway.intent.Intent
import discord4j.gateway.intent.IntentSet
import discord4j.rest.request.RouterOptions
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when` as whenever
import reactor.core.publisher.Mono
import java.time.Duration
import java.util.Optional
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DiscordGatewayProviderTest {

    @Test
    fun `requests guild member intent when logging in`() {
        @Suppress("UNCHECKED_CAST")
        val builder = mock(DiscordClientBuilder::class.java) as DiscordClientBuilder<DiscordClient, RouterOptions>
        val discordClient = mock(DiscordClient::class.java)
        @Suppress("UNCHECKED_CAST")
        val gatewayBootstrap = mock(GatewayBootstrap::class.java) as GatewayBootstrap<GatewayOptions>
        val connectedClient = gatewayClient(true)
        whenever(builder.build()).thenReturn(discordClient)
        whenever(discordClient.login()).thenReturn(Mono.just(connectedClient))
        whenever(discordClient.gateway()).thenReturn(gatewayBootstrap)
        whenever(gatewayBootstrap.setEnabledIntents(org.mockito.ArgumentMatchers.any(IntentSet::class.java)))
            .thenReturn(gatewayBootstrap)
        whenever(gatewayBootstrap.login()).thenReturn(Mono.just(connectedClient))

        mockStatic(DiscordClientBuilder::class.java).use { builderStatic ->
            builderStatic.`when`<DiscordClientBuilder<DiscordClient, RouterOptions>> {
                DiscordClientBuilder.create("token")
            }.thenReturn(builder)

            val actual = DiscordGatewayProvider("token").getConnectedClient()

            assertSame(connectedClient, actual)
            val intents = ArgumentCaptor.forClass(IntentSet::class.java)
            verify(gatewayBootstrap).setEnabledIntents(intents.capture())
            assertTrue(intents.value.contains(Intent.GUILDS))
            assertTrue(intents.value.contains(Intent.GUILD_MEMBERS))
        }
    }

    @Test
    fun `returns cached client while connected`() {
        val connectedClient = gatewayClient(true)

        var loginCount = 0
        val provider = DiscordGatewayProvider("token") {
            loginCount++
            connectedClient
        }

        assertSame(connectedClient, provider.getConnectedClient())
        assertSame(connectedClient, provider.getConnectedClient())
        assertEquals(1, loginCount)
    }

    @Test
    fun `does not cache or return disconnected client from login`() {
        val disconnectedClient = gatewayClient(false)
        whenever(disconnectedClient.logout()).thenReturn(Mono.empty())

        val connectedClient = gatewayClient(true)

        val logins = ArrayDeque(listOf(disconnectedClient, connectedClient))
        val provider = DiscordGatewayProvider("token") { logins.removeFirst() }

        assertThrows<IllegalStateException> { provider.getConnectedClient() }
        assertSame(connectedClient, provider.getConnectedClient())
        assertEquals(0, logins.size)
    }

    @Test
    fun `reconnects when cached client is disconnected even if logout fails`() {
        val disconnectedClient = gatewayClient(true, false)
        whenever(disconnectedClient.logout()).thenReturn(Mono.error(RuntimeException("gateway already broken")))

        val reconnectedClient = gatewayClient(true)

        val logins = ArrayDeque(listOf(disconnectedClient, reconnectedClient))
        val provider = DiscordGatewayProvider("token") { logins.removeFirst() }

        assertSame(disconnectedClient, provider.getConnectedClient())
        assertSame(reconnectedClient, provider.getConnectedClient())
        assertEquals(0, logins.size)
    }

    @Test
    fun `reconnect waits only until logout timeout for non completing logout`() {
        val disconnectedClient = gatewayClient(true, false)
        whenever(disconnectedClient.logout()).thenReturn(Mono.never())

        val reconnectedClient = gatewayClient(true)

        val logins = ArrayDeque(listOf(disconnectedClient, reconnectedClient))
        val logoutTimeout = Duration.ofMillis(50)
        val provider = DiscordGatewayProvider("token", logoutTimeout) { logins.removeFirst() }

        assertSame(disconnectedClient, provider.getConnectedClient())

        val startedAt = System.nanoTime()
        assertSame(reconnectedClient, provider.getConnectedClient())
        val elapsed = Duration.ofNanos(System.nanoTime() - startedAt)

        assertTrue(elapsed >= logoutTimeout, "Reconnect should give stale logout a bounded chance to complete")
        assertTrue(elapsed < Duration.ofSeconds(1), "Reconnect should not wait indefinitely for a non-completing logout")
        assertEquals(0, logins.size)
    }

    private fun gatewayClient(vararg connectedStates: Boolean): GatewayDiscordClient {
        val gatewayDiscordClient = mock(GatewayDiscordClient::class.java)
        val gatewayClient = mock(GatewayClient::class.java)
        whenever(gatewayClient.isConnected()).thenReturn(
            Mono.just(connectedStates.first()),
            *connectedStates.drop(1).map { Mono.just(it) }.toTypedArray()
        )
        whenever(gatewayDiscordClient.getGatewayClient(0)).thenReturn(Optional.of(gatewayClient))
        return gatewayDiscordClient
    }
}
