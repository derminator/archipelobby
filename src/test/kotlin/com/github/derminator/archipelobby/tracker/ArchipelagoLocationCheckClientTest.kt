package com.github.derminator.archipelobby.tracker

import com.github.derminator.archipelobby.multiserver.MultiServerProperties
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import reactor.netty.http.server.HttpServer
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ArchipelagoLocationCheckClientTest {
    private val mapper = JsonMapper.builder().build()

    @Test
    fun `connects as the player's game without tracker tags and confirms submitted checks`(): Unit = runBlocking {
        var capturedConnect: JsonNode? = null
        var capturedLocationIds: List<Long>? = null
        val roomInfo = """[{"cmd":"RoomInfo","version":{"major":0,"minor":6,"build":8,"class":"Version"}}]"""
        val server = HttpServer.create()
            .host("127.0.0.1")
            .port(0)
            .route { routes ->
                routes.ws("/") { inbound, outbound ->
                    val replies = inbound.receive().asString().map { raw ->
                        val packet = mapper.readTree(raw).first()
                        when (packet.path("cmd").asString()) {
                            "Connect" -> {
                                capturedConnect = packet
                                """[{"cmd":"Connected","missing_locations":[100,102],"checked_locations":[]}]"""
                            }
                            "LocationChecks" -> {
                                capturedLocationIds = packet.path("locations").iterator().asSequence()
                                    .map { it.asLong() }
                                    .toList()
                                """[{"cmd":"RoomUpdate","checked_locations":[100,102]}]"""
                            }
                            else -> "[]"
                        }
                    }
                    outbound.sendString(Flux.concat(Mono.just(roomInfo), replies)).then()
                }
            }
            .bindNow()
        val client = ArchipelagoLocationCheckClient(MultiServerProperties(host = "127.0.0.1"))

        try {
            val success = client.sendLocationChecks(
                server.port(),
                "Alice",
                "Manual_TestGame",
                listOf(100L, 102L),
            )

            assertTrue(success)
            val connect = requireNotNull(capturedConnect)
            assertEquals("Alice", connect.path("name").asString())
            assertEquals("Manual_TestGame", connect.path("game").asString())
            assertTrue(connect.path("tags").isArray && connect.path("tags").isEmpty)
            assertEquals(listOf(100L, 102L), capturedLocationIds)
        } finally {
            client.shutdown()
            server.disposeNow()
        }
    }
}
