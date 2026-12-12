package com.github.derminator.archipelobby.discord

import discord4j.common.util.Snowflake
import discord4j.core.GatewayDiscordClient
import discord4j.core.`object`.entity.Guild
import discord4j.core.`object`.entity.Member
import discord4j.gateway.GatewayClient
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.toList
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when` as whenever
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.util.Optional

class RealDiscordServiceTest {

    @Test
    fun `loads complete guild membership for the owner selector`() = runBlocking<Unit> {
        val guildId = 123L
        val expectedMember = mock(Member::class.java)
        whenever(expectedMember.id).thenReturn(Snowflake.of(456L))
        whenever(expectedMember.username).thenReturn("uncached-member")

        val guild = mock(Guild::class.java)
        whenever(guild.members).thenReturn(Flux.empty())
        whenever(guild.requestMembers()).thenReturn(Flux.just(expectedMember))

        val gatewayClient = mock(GatewayClient::class.java)
        whenever(gatewayClient.isConnected()).thenReturn(Mono.just(true))
        val client = mock(GatewayDiscordClient::class.java)
        whenever(client.getGatewayClient(0)).thenReturn(Optional.of(gatewayClient))
        whenever(client.getGuildById(Snowflake.of(guildId))).thenReturn(Mono.just(guild))

        val service = RealDiscordService(DiscordGatewayProvider("token") { client })

        assertEquals(
            listOf(UserInfo(456L, "uncached-member")),
            service.getGuildMembers(guildId).toList()
        )
        verify(guild).requestMembers()
    }
}
