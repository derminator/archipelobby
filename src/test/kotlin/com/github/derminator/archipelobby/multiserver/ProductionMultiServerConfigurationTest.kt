package com.github.derminator.archipelobby.multiserver

import org.junit.jupiter.api.Test
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ProductionMultiServerConfigurationTest {
    private val contextRunner = ApplicationContextRunner()
        .withUserConfiguration(TestConfiguration::class.java)

    @Test
    fun `production refuses missing wildcard and lobby host configuration`() {
        contextRunner.withPropertyValues(
            "spring.profiles.active=prod",
            "archipelobby.discord.bot-login.base-url=https://lobby.example.test",
        ).run { context ->
            assertNotNull(context.startupFailure)
        }
    }

    @Test
    fun `production refuses explicitly blank hostname configuration`() {
        contextRunner.withPropertyValues(
            "spring.profiles.active=prod",
            "archipelobby.multiserver.public-domain=",
            "archipelobby.multiserver.lobby-host=",
            "archipelobby.discord.bot-login.base-url=https://lobby.example.test",
        ).run { context ->
            assertNotNull(context.startupFailure)
        }
    }

    @Test
    fun `production refuses child listeners bound outside loopback`() {
        contextRunner.withPropertyValues(
            "spring.profiles.active=prod",
            "archipelobby.multiserver.public-domain=example.test",
            "archipelobby.multiserver.lobby-host=lobby.example.test",
            "archipelobby.multiserver.bind-host=0.0.0.0",
            "archipelobby.discord.bot-login.base-url=https://lobby.example.test",
        ).run { context ->
            assertNotNull(context.startupFailure)
        }
    }

    @Test
    fun `production refuses a public base URL that is not the secure lobby origin`() {
        contextRunner.withPropertyValues(
            "spring.profiles.active=prod",
            "archipelobby.multiserver.public-domain=example.test",
            "archipelobby.multiserver.lobby-host=lobby.example.test",
            "archipelobby.discord.bot-login.base-url=http://lobby.example.test",
        ).run { context ->
            assertNotNull(context.startupFailure)
        }
    }

    @Test
    fun `development remains usable without public hostname routing`() {
        contextRunner.withPropertyValues("spring.profiles.active=dev").run { context ->
            assertNull(context.startupFailure)
        }
    }

    @Test
    fun `mixed production and development profiles do not bypass production validation`() {
        contextRunner.withPropertyValues(
            "spring.profiles.active=prod,dev",
            "archipelobby.discord.bot-login.base-url=https://lobby.example.test",
        ).run { context ->
            assertNotNull(context.startupFailure)
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(MultiServerProperties::class)
    @Import(RoomHostnameRouting::class, ProductionMultiServerConfigurationValidator::class)
    private class TestConfiguration
}
