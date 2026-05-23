package com.github.derminator.archipelobby.tracker

import jakarta.annotation.PreDestroy
import kotlinx.coroutines.reactor.awaitSingleOrNull
import org.springframework.stereotype.Component
import org.springframework.web.reactive.socket.WebSocketMessage
import org.springframework.web.reactive.socket.WebSocketSession
import org.springframework.web.reactive.socket.client.ReactorNettyWebSocketClient
import reactor.core.publisher.Mono
import reactor.core.publisher.Sinks
import reactor.netty.http.client.HttpClient
import reactor.netty.resources.ConnectionProvider
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.time.Duration
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

interface LocationCheckSender {
    suspend fun sendLocationChecks(port: Int, slotName: String, game: String, locationIds: List<Long>): Boolean
}

/** Connects to a local Archipelago MultiServer and submits checks as the actual game client. */
@Component
class ArchipelagoLocationCheckClient(
    private val properties: com.github.derminator.archipelobby.multiserver.MultiServerProperties,
) : LocationCheckSender {
    private val connectionProvider = ConnectionProvider.create("archipelago-location-check")
    private val client = ReactorNettyWebSocketClient(HttpClient.create(connectionProvider))
    private val jsonMapper = JsonMapper.builder().build()

    override suspend fun sendLocationChecks(
        port: Int,
        slotName: String,
        game: String,
        locationIds: List<Long>,
    ): Boolean {
        if (locationIds.isEmpty()) return true
        val success = AtomicBoolean(false)
        val uri = URI("ws", null, properties.host, port, "/", null, null)
        client.execute(uri) { session -> exchange(session, slotName, game, locationIds.toSet(), success) }
            .timeout(CONNECTION_TIMEOUT)
            .awaitSingleOrNull()
        return success.get()
    }

    private fun exchange(
        session: WebSocketSession,
        slotName: String,
        game: String,
        requestedIds: Set<Long>,
        success: AtomicBoolean,
    ): Mono<Void> {
        val outbound = Sinks.many().unicast().onBackpressureBuffer<WebSocketMessage>()
        val result = Sinks.one<Boolean>()
        var connectSent = false
        var expectedAcknowledgement = emptySet<Long>()

        fun finish(value: Boolean) {
            result.tryEmitValue(value)
            outbound.tryEmitComplete()
        }

        fun sendPacket(packet: Any): Boolean = try {
            val json = jsonMapper.writeValueAsString(listOf(packet))
            outbound.tryEmitNext(session.textMessage(json)).isSuccess
        } catch (_: Exception) {
            false
        }

        val receive = session.receive()
            .map { it.payloadAsText }
            .doOnNext { raw ->
                try {
                    val packets = jsonMapper.readTree(raw)
                    if (!packets.isArray) {
                        finish(false)
                    } else {
                        packets.iterator().asSequence().forEach { packet ->
                            when (packet.path("cmd").asString()) {
                                "RoomInfo" -> {
                                    if (!connectSent) {
                                        val version = packet.path("version")
                                        if (version.isMissingNode || !sendPacket(connectPacket(version, slotName, game))) {
                                            finish(false)
                                        } else {
                                            connectSent = true
                                        }
                                    }
                                }
                                "ConnectionRefused", "InvalidPacket" -> finish(false)
                                "Connected" -> {
                                    val checked = readIds(packet.path("checked_locations"))
                                    val missing = readIds(packet.path("missing_locations"))
                                    if (checked == null || missing == null ||
                                        !requestedIds.all { it in checked || it in missing }
                                    ) {
                                        finish(false)
                                    } else {
                                        expectedAcknowledgement = requestedIds - checked
                                        if (expectedAcknowledgement.isEmpty()) {
                                            finish(true)
                                        } else if (!sendPacket(
                                                mapOf(
                                                    "cmd" to "LocationChecks",
                                                    "locations" to expectedAcknowledgement.sorted(),
                                                ),
                                            )
                                        ) {
                                            finish(false)
                                        }
                                    }
                                }
                                "RoomUpdate" -> {
                                    val checked = readIds(packet.path("checked_locations"))
                                    if (checked != null && expectedAcknowledgement.isNotEmpty() &&
                                        checked.containsAll(expectedAcknowledgement)
                                    ) {
                                        finish(true)
                                    }
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                    finish(false)
                }
            }
            .doOnError { finish(false) }
            .doOnComplete { finish(false) }
            .takeUntilOther(result.asMono())
            .then()

        val send = session.send(outbound.asFlux()).doOnError { finish(false) }
        return Mono.`when`(send, receive)
            .then(result.asMono().doOnNext(success::set).then())
    }

    private fun connectPacket(version: JsonNode, slotName: String, game: String): Map<String, Any> = mapOf(
        "cmd" to "Connect",
        "password" to "",
        "name" to slotName,
        "game" to game,
        "uuid" to UUID.randomUUID().toString(),
        "version" to version,
        "items_handling" to 0,
        "tags" to emptyList<String>(),
        "slot_data" to false,
    )

    private fun readIds(node: JsonNode): Set<Long>? = if (node.isArray) {
        node.iterator().asSequence().map { it.asLong() }.toSet()
    } else {
        null
    }

    @PreDestroy
    fun shutdown() {
        connectionProvider.dispose()
    }

    private companion object {
        val CONNECTION_TIMEOUT: Duration = Duration.ofSeconds(10)
    }
}
