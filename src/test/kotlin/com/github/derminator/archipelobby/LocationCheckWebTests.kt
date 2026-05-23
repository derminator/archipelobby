package com.github.derminator.archipelobby

import com.github.derminator.archipelobby.data.*
import com.github.derminator.archipelobby.discord.DiscordService
import com.github.derminator.archipelobby.discord.UserInfo
import com.github.derminator.archipelobby.generator.ArchipelagoGeneratorService
import com.github.derminator.archipelobby.generator.GameCatalogService
import com.github.derminator.archipelobby.multiserver.MultiServerManager
import com.github.derminator.archipelobby.security.DiscordPrincipal
import com.github.derminator.archipelobby.tracker.LocationDetail
import com.github.derminator.archipelobby.tracker.PlayerProgress
import com.github.derminator.archipelobby.tracker.SlotLocations
import com.github.derminator.archipelobby.tracker.TrackerData
import com.github.derminator.archipelobby.tracker.TrackerService
import com.github.derminator.archipelobby.storage.UploadsService
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.r2dbc.autoconfigure.R2dbcAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.http.MediaType
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.*
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.reactive.server.WebTestClient
import org.springframework.web.reactive.function.BodyInserters
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono

@SpringBootTest
@EnableAutoConfiguration(exclude = [R2dbcAutoConfiguration::class])
class LocationCheckWebTests {
    @MockitoBean
    lateinit var discordService: DiscordService

    @MockitoBean
    lateinit var roomRepository: RoomRepository

    @MockitoBean
    lateinit var entryRepository: EntryRepository

    @MockitoBean
    lateinit var entryPatchFileRepository: EntryPatchFileRepository

    @MockitoBean
    lateinit var apWorldRepository: ApWorldRepository

    @MockitoBean
    lateinit var apSaveRepository: ApSaveRepository

    @MockitoBean
    lateinit var gameCatalogService: GameCatalogService

    @MockitoBean
    lateinit var archipelagoGeneratorService: ArchipelagoGeneratorService

    @MockitoBean
    lateinit var multiServerManager: MultiServerManager

    @MockitoBean
    lateinit var trackerService: TrackerService

    @Autowired
    lateinit var uploadsService: UploadsService

    @Autowired
    lateinit var context: ApplicationContext

    private lateinit var webTestClient: WebTestClient
    private val testPrincipal = DiscordPrincipal(0L, "admin")

    @BeforeEach
    fun setup() = runBlocking {
        `when`(discordService.getGuildsForUser(anyLong())).thenReturn(emptyFlow())
        `when`(discordService.getAdminGuildsForUser(anyLong())).thenReturn(emptyFlow())
        `when`(discordService.isMemberOfAnyGuild(anyLong())).thenReturn(true)
        `when`(discordService.isMemberOfGuild(anyLong(), anyLong())).thenReturn(true)
        `when`(discordService.isAdminOfGuild(anyLong(), anyLong())).thenReturn(false)
        `when`(discordService.getUserInfo(anyLong())).thenReturn(UserInfo(0L, "test-user"))
        `when`(entryRepository.findByUserId(anyLong())).thenReturn(Flux.empty())
        `when`(entryRepository.countByRoomIdAndUserId(anyLong(), anyLong())).thenReturn(Mono.just(0L))
        `when`(entryRepository.findByRoomId(anyLong())).thenReturn(Flux.empty())
        `when`(entryPatchFileRepository.findByEntryId(anyLong())).thenReturn(Flux.empty())
        `when`(apWorldRepository.findByRoomId(anyLong())).thenReturn(Flux.empty())
        `when`(apSaveRepository.deleteByRoomId(anyLong())).thenReturn(Mono.empty())
        `when`(gameCatalogService.listCoreGames()).thenReturn(emptyList())

        webTestClient = WebTestClient.bindToApplicationContext(context)
            .apply(springSecurity())
            .configureClient()
            .build()
    }

    @Test
    fun `locations page supports UUID room URLs and shows checked and unchecked locations to owner`(): Unit = runBlocking {
        val roomId = 1L
        val roomUrlId = "550e8400-e29b-41d4-a716-446655440000"
        val entryId = 1L
        val userId = 0L
        val room = Room(roomId, 123, "Test Room", generatedGameFilePath = "path/to/game.archipelago", publicId = roomUrlId)
        val entry = Entry(entryId, roomId, userId, "Alice", "Manual_TestGame", "path/to/file.yaml")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(roomRepository.findByPublicId(roomUrlId)).thenReturn(Mono.just(room))
        `when`(entryRepository.findById(entryId)).thenReturn(Mono.just(entry))
        `when`(discordService.isMemberOfGuild(userId, 123)).thenReturn(true)
        `when`(entryRepository.findByRoomId(roomId)).thenReturn(Flux.empty())
        `when`(trackerService.getTrackerData(roomId)).thenReturn(
            TrackerData(listOf(PlayerProgress(1, "Alice", "Manual_TestGame", 2, 5, "Playing")))
        )
        `when`(trackerService.getSlotLocations(roomId, 1)).thenReturn(
            SlotLocations(
                1,
                "Manual_TestGame",
                listOf(
                    LocationDetail(100, "Location A", false),
                    LocationDetail(101, "Location B", true),
                    LocationDetail(102, "Location C", false),
                ),
            )
        )

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        )
            .get().uri("/rooms/$roomUrlId/entries/$entryId/locations")
            .exchange()
            .expectStatus().isOk
            .expectBody().consumeWith { response ->
                val body = response.responseBodyContent!!.toString(Charsets.UTF_8)
                assert(body.contains("Location A"))
                assert(body.contains("Location B"))
                assert(body.contains("Location C"))
                assert(body.contains("Check Selected"))
                assert(body.contains("/rooms/$roomUrlId"))
            }
    }

    @Test
    fun `locations page returns forbidden for non-owner`(): Unit = runBlocking {
        val roomId = 1L
        val entryId = 1L
        val room = Room(roomId, 123, "Test Room")
        val entry = Entry(entryId, roomId, 999L, "Other", "Manual_TestGame", "path/to/file.yaml")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isMemberOfGuild(0L, 123)).thenReturn(true)
        `when`(entryRepository.findById(entryId)).thenReturn(Mono.just(entry))

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        )
            .get().uri("/rooms/$roomId/entries/$entryId/locations")
            .exchange()
            .expectStatus().isForbidden
    }

    @Test
    fun `location checks submit for entry owner`(): Unit = runBlocking {
        val roomId = 1L
        val entryId = 1L
        val room = Room(roomId, 123, "Test Room")
        val entry = Entry(entryId, roomId, 0L, "Alice", "Manual_TestGame", "path/to/file.yaml")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isMemberOfGuild(0L, 123)).thenReturn(true)
        `when`(entryRepository.findById(entryId)).thenReturn(Mono.just(entry))
        `when`(trackerService.sendLocationChecks(roomId, "Alice", "Manual_TestGame", listOf(100L, 102L))).thenReturn(true)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        ).mutateWith(csrf())
            .post().uri("/rooms/$roomId/entries/$entryId/check-locations")
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .body(BodyInserters.fromFormData("locationIds", "100").with("locationIds", "102"))
            .exchange()
            .expectStatus().is3xxRedirection
            .expectHeader().valueMatches("Location", ".*/rooms/$roomId/entries/$entryId/locations")
    }

    @Test
    fun `location checks return forbidden for non-owner`(): Unit = runBlocking {
        val roomId = 1L
        val entryId = 1L
        val room = Room(roomId, 123, "Test Room")
        val entry = Entry(entryId, roomId, 999L, "Other", "Manual_TestGame", "path/to/file.yaml")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isMemberOfGuild(0L, 123)).thenReturn(true)
        `when`(entryRepository.findById(entryId)).thenReturn(Mono.just(entry))

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        ).mutateWith(csrf())
            .post().uri("/rooms/$roomId/entries/$entryId/check-locations")
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .body(BodyInserters.fromFormData("locationIds", "100"))
            .exchange()
            .expectStatus().isForbidden
    }

    @Test
    fun `room tracker links the owner's entry to location checks`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(roomId, 123, "Test Room", generatedGameFilePath = "path/to/game.archipelago")
        val entry = Entry(1L, roomId, 0L, "Alice", "Manual_TestGame", "path/to/file.yaml")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isMemberOfGuild(0L, 123)).thenReturn(true)
        `when`(entryRepository.findByRoomId(roomId)).thenReturn(Flux.just(entry))
        `when`(multiServerManager.isRunning(roomId)).thenReturn(true)
        `when`(trackerService.getTrackerData(roomId)).thenReturn(
            TrackerData(listOf(PlayerProgress(1, "Alice", "Manual_TestGame", 2, 5, "Playing")))
        )

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        )
            .get().uri("/rooms/$roomId")
            .exchange()
            .expectStatus().isOk
            .expectBody().consumeWith { response ->
                val body = response.responseBodyContent!!.toString(Charsets.UTF_8)
                assert(body.contains("Check Locations"))
                assert(body.contains("/rooms/$roomId/entries/1/locations"))
            }
    }
}
