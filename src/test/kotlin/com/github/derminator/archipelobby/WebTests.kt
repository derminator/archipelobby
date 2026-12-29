package com.github.derminator.archipelobby

import com.github.derminator.archipelobby.data.*
import com.github.derminator.archipelobby.discord.DiscordService
import com.github.derminator.archipelobby.discord.GuildInfo
import com.github.derminator.archipelobby.discord.UserInfo
import com.github.derminator.archipelobby.generator.ArchipelagoGeneratorService
import com.github.derminator.archipelobby.generator.GameCatalogService
import com.github.derminator.archipelobby.multiserver.InternalToken
import com.github.derminator.archipelobby.multiserver.MultiServerManager
import com.github.derminator.archipelobby.tracker.PlayerProgress
import com.github.derminator.archipelobby.tracker.TrackerData
import com.github.derminator.archipelobby.tracker.TrackerService
import com.github.derminator.archipelobby.security.DiscordPrincipal
import com.github.derminator.archipelobby.security.BotLoginService
import com.github.derminator.archipelobby.storage.UploadsService
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.anyString
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.r2dbc.autoconfigure.R2dbcAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.dao.OptimisticLockingFailureException
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.client.MultipartBodyBuilder
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.*
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.reactive.server.WebTestClient
import org.springframework.test.web.reactive.server.expectBody
import org.springframework.web.reactive.function.BodyInserters
import org.springframework.web.server.ResponseStatusException
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertContentEquals

@SpringBootTest
@EnableAutoConfiguration(
    exclude = [
        R2dbcAutoConfiguration::class,
    ]
)
class WebTests {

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
    lateinit var internalToken: InternalToken

    @Autowired
    lateinit var context: ApplicationContext

    @Autowired
    lateinit var botLoginService: BotLoginService

    lateinit var webTestClient: WebTestClient

    private val testPrincipal = DiscordPrincipal(0L, "admin")

    @BeforeEach
    fun setup() = runBlocking {
        `when`(discordService.getGuildsForUser(anyLong())).thenReturn(emptyFlow())
        `when`(discordService.getAdminGuildsForUser(anyLong())).thenReturn(emptyFlow())
        `when`(discordService.isMemberOfAnyGuild(anyLong())).thenReturn(true)
        `when`(discordService.isMemberOfGuild(anyLong(), anyLong())).thenReturn(true)
        `when`(discordService.isAdminOfGuild(anyLong(), anyLong())).thenReturn(false)
        `when`(discordService.getUserInfo(anyLong())).thenReturn(UserInfo(0L, "test-user"))
        `when`(discordService.getGuildMembers(anyLong())).thenReturn(emptyFlow())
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
    fun `index page is accessible without authentication`() {
        webTestClient.get().uri("/")
            .exchange()
            .expectStatus().isOk
            .expectBody<String>().consumeWith { response ->
                val body = response.responseBody
                assert(body != null)
                assert(body!!.contains("Login with Discord"))
                assert(!body.contains("Logged in as:"))
            }
    }

    @Test
    fun `index page shows username when authenticated`() {
        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(
                    testPrincipal,
                    null,
                    listOf(SimpleGrantedAuthority("ROLE_USER"))
                )
            )
        )
            .get().uri("/")
            .exchange()
            .expectStatus().isOk
            .expectBody<String>().consumeWith { response ->
                val body = response.responseBody
                assert(body != null)
                assert(body!!.contains("Logged in as:"))
                assert(body.contains("admin"))
                assert(body.contains("Logout"))
            }
    }

    @Test
    fun `index page shows username when authenticated with form login`() {
        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(
                    DiscordPrincipal(
                        0L,
                        "admin"
                    ), null, listOf(SimpleGrantedAuthority("ROLE_USER"))
                )
            )
        )
            .get().uri("/")
            .exchange()
            .expectStatus().isOk
            .expectBody<String>().consumeWith { response ->
                val body = response.responseBody
                assert(body != null)
                assert(body!!.contains("Logged in as:"))
                assert(body.contains("admin"))
            }
    }

    @Test
    fun `non-existent page shows 404 for authenticated user`() {
        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(
                    testPrincipal,
                    null,
                    listOf(SimpleGrantedAuthority("ROLE_USER"))
                )
            )
        )
            .get().uri("/this-page-does-not-exist")
            .header("Accept", "text/html")
            .exchange()
            .expectStatus().isNotFound
            .expectBody<String>().consumeWith { response ->
                val body = response.responseBody
                assert(body != null)
                assert(body!!.contains("404"))
                assert(body.contains("Page Not Found"))
            }
    }

    @Test
    fun `bad request shows generic error page`() {
        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(
                    testPrincipal,
                    null,
                    listOf(SimpleGrantedAuthority("ROLE_USER"))
                )
            ),
        )
            .get().uri("/rooms/abc")
            .header("Accept", "text/html")
            .exchange()
            .expectStatus().isBadRequest
            .expectBody<String>().consumeWith { response ->
                val body = response.responseBody
                assert(body != null)
                assert(body!!.contains("An error occurred"))
                assert(body.contains("Error - Archipelobby"))
            }
    }

    @Test
    fun `internal server error shows generic error page`() {
        `when`(roomRepository.findById(anyLong())).thenThrow(RuntimeException("Test exception"))

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(
                    testPrincipal,
                    null,
                    listOf(SimpleGrantedAuthority("ROLE_USER"))
                )
            )
        )
            .get().uri("/rooms/123")
            .header("Accept", "text/html")
            .exchange()
            .expectStatus().is5xxServerError
            .expectBody<String>().consumeWith { response ->
                val body = response.responseBody
                assert(body != null)
                assert(body!!.contains("An error occurred"))
            }
    }

    @Test
    fun `non-existent page redirects to login for unauthenticated user`() {
        // Since we didn't permit the non-existent path, it should redirect to log in first
        webTestClient.get().uri("/this-page-does-not-exist")
            .header("Accept", "text/html")
            .exchange()
            .expectStatus().is3xxRedirection
            .expectHeader().valueMatches("Location", ".*/login")
    }

    @Test
    fun `UUID room URL loads the room preview`(): Unit = runBlocking {
        val publicId = "550e8400-e29b-41d4-a716-446655440000"
        val room = Room(id = 42L, guildId = 123L, name = "UUID Room", publicId = publicId)
        `when`(roomRepository.findByPublicId(publicId)).thenReturn(Mono.just(room))
        `when`(roomRepository.findById(42L)).thenReturn(Mono.just(room))
        `when`(entryRepository.findByRoomId(42L)).thenReturn(Flux.empty())

        webTestClient.get().uri("/rooms/$publicId")
            .exchange()
            .expectStatus().isOk
            .expectBody<String>().consumeWith { response ->
                assert(response.responseBody!!.contains("UUID Room"))
                assert(response.responseBody!!.contains("/rooms/login/discord?redirect_to=/rooms/$publicId"))
            }
    }

    @Test
    fun `legacy numeric room URL still loads a room without a public ID`(): Unit = runBlocking {
        val room = Room(id = 42L, guildId = 123L, name = "Legacy Room")
        `when`(roomRepository.findById(42L)).thenReturn(Mono.just(room))
        `when`(entryRepository.findByRoomId(42L)).thenReturn(Flux.empty())

        webTestClient.get().uri("/rooms/42")
            .exchange()
            .expectStatus().isOk
            .expectBody<String>().consumeWith { response ->
                assert(response.responseBody!!.contains("Legacy Room"))
            }
    }

    @Test
    fun `numeric database ID does not expose a UUID room`(): Unit = runBlocking {
        val room = Room(
            id = 42L,
            guildId = 123L,
            name = "UUID Room",
            publicId = "550e8400-e29b-41d4-a716-446655440000",
        )
        `when`(roomRepository.findById(42L)).thenReturn(Mono.just(room))

        webTestClient.get().uri("/rooms/42")
            .exchange()
            .expectStatus().isNotFound
    }

    @Test
    fun `adding entry with duplicate name returns error banner in room page`(): Unit = runBlocking {
        val roomId = 1L
        `when`(entryRepository.existsByRoomIdAndName(anyLong(), anyString())).thenReturn(Mono.just(true))
        `when`(roomRepository.findById(anyLong())).thenReturn(Mono.just(Room(roomId, 123, "Test Room")))
        `when`(discordService.isMemberOfGuild(anyLong(), anyLong())).thenReturn(true)
        `when`(entryRepository.findByRoomId(roomId)).thenReturn(Flux.empty())
        `when`(gameCatalogService.listCoreGames())
            .thenReturn(listOf(com.github.derminator.archipelobby.generator.GameInfo("Test Game")))

        val bodyBuilder = MultipartBodyBuilder()
        bodyBuilder.part("yamlFile", "name: Duplicate Name\ngame: Test Game".toByteArray())
            .filename("test.yaml")

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(
                    testPrincipal,
                    null,
                    listOf(SimpleGrantedAuthority("ROLE_USER"))
                )
            )
        )
            .mutateWith(csrf())
            .post().uri("/rooms/$roomId/entries")
            .contentType(MediaType.MULTIPART_FORM_DATA)
            .bodyValue(bodyBuilder.build())
            .exchange()
            .expectStatus().isOk
            .expectBody<String>().consumeWith { response ->
                val body = response.responseBody
                assert(body != null)
                assert(body!!.contains("class=\"error-banner\""))
                assert(body.contains("Conflict") || body.contains("already exists"))
            }
    }

    @Test
    fun `adding entry with unsupported game is rejected`(): Unit = runBlocking {
        val roomId = 1L
        `when`(entryRepository.existsByRoomIdAndName(anyLong(), anyString())).thenReturn(Mono.just(false))
        `when`(roomRepository.findById(anyLong())).thenReturn(Mono.just(Room(roomId, 123, "Test Room")))
        `when`(discordService.isMemberOfGuild(anyLong(), anyLong())).thenReturn(true)
        `when`(entryRepository.findByRoomId(roomId)).thenReturn(Flux.empty())
        `when`(gameCatalogService.listCoreGames())
            .thenReturn(listOf(com.github.derminator.archipelobby.generator.GameInfo("Known Game")))

        val bodyBuilder = MultipartBodyBuilder()
        bodyBuilder.part("yamlFile", "name: Player\ngame: Unknown Game".toByteArray())
            .filename("test.yaml")

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(
                    testPrincipal,
                    null,
                    listOf(SimpleGrantedAuthority("ROLE_USER"))
                )
            )
        )
            .mutateWith(csrf())
            .post().uri("/rooms/$roomId/entries")
            .contentType(MediaType.MULTIPART_FORM_DATA)
            .bodyValue(bodyBuilder.build())
            .exchange()
            .expectStatus().isOk
            .expectBody<String>().consumeWith { response ->
                val body = response.responseBody
                assert(body != null)
                assert(body!!.contains("class=\"error-banner\""))
                assert(body.contains("Unknown Game") && body.contains("not supported"))
            }
    }

    @Test
    fun `entry cannot be deleted through a different room URL`(): Unit = runBlocking {
        val publicId = "550e8400-e29b-41d4-a716-446655440000"
        val routeRoom = Room(id = 42L, guildId = 123L, name = "Route Room", publicId = publicId)
        val owningRoom = Room(id = 99L, guildId = 123L, name = "Owning Room")
        val entry = Entry(id = 7L, roomId = 99L, userId = testPrincipal.userId, name = "Player", game = "Game", yamlFilePath = "player.yaml")
        `when`(roomRepository.findByPublicId(publicId)).thenReturn(Mono.just(routeRoom))
        `when`(roomRepository.findById(99L)).thenReturn(Mono.just(owningRoom))
        `when`(entryRepository.findById(7L)).thenReturn(Mono.just(entry))
        `when`(entryRepository.deleteById(7L)).thenReturn(Mono.empty())

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(
                    testPrincipal,
                    null,
                    listOf(SimpleGrantedAuthority("ROLE_USER")),
                ),
            ),
        )
            .mutateWith(csrf())
            .post().uri("/rooms/$publicId/entries/7/delete")
            .exchange()
            .expectStatus().isForbidden

        verify(entryRepository, never()).deleteById(7L)
    }

    @Test
    fun `APWorld cannot be deleted through a different room URL`(): Unit = runBlocking {
        val publicId = "550e8400-e29b-41d4-a716-446655440000"
        val routeRoom = Room(id = 42L, guildId = 123L, name = "Route Room", publicId = publicId)
        val owningRoom = Room(id = 99L, guildId = 123L, name = "Owning Room")
        val apWorld = ApWorld(
            id = 7L,
            roomId = 99L,
            userId = testPrincipal.userId,
            fileName = "game.apworld",
            filePath = "game.apworld",
            gameName = "Game",
        )
        `when`(roomRepository.findByPublicId(publicId)).thenReturn(Mono.just(routeRoom))
        `when`(roomRepository.findById(99L)).thenReturn(Mono.just(owningRoom))
        `when`(apWorldRepository.findById(7L)).thenReturn(Mono.just(apWorld))
        `when`(apWorldRepository.deleteById(7L)).thenReturn(Mono.empty())

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(
                    testPrincipal,
                    null,
                    listOf(SimpleGrantedAuthority("ROLE_USER")),
                ),
            ),
        )
            .mutateWith(csrf())
            .post().uri("/rooms/$publicId/apworlds/7/delete")
            .exchange()
            .expectStatus().isForbidden

        verify(apWorldRepository, never()).deleteById(7L)
    }

    @Test
    fun `admin can change an entry owner to a member of the room guild`(): Unit = runBlocking {
        val publicId = "550e8400-e29b-41d4-a716-446655440000"
        val room = Room(id = 42L, guildId = 123L, name = "Room", publicId = publicId)
        val entry = Entry(id = 7L, roomId = 42L, userId = 10L, name = "Slot", game = "Game", yamlFilePath = "slot.yaml")
        `when`(roomRepository.findByPublicId(publicId)).thenReturn(Mono.just(room))
        `when`(roomRepository.findById(42L)).thenReturn(Mono.just(room))
        `when`(entryRepository.findById(7L)).thenReturn(Mono.just(entry))
        `when`(discordService.isAdminOfGuild(testPrincipal.userId, 123L)).thenReturn(true)
        `when`(discordService.isMemberOfGuild(20L, 123L)).thenReturn(true)
        `when`(entryRepository.save(any(Entry::class.java))).thenAnswer { invocation ->
            Mono.just(invocation.getArgument<Entry>(0))
        }

        webTestClient.mutateWith(mockAuthentication(UsernamePasswordAuthenticationToken(
            testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER"))
        ))).mutateWith(csrf())
            .post().uri("/rooms/$publicId/entries/7/user")
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .body(BodyInserters.fromFormData("userId", "20"))
            .exchange()
            .expectStatus().is3xxRedirection

        verify(entryRepository).save(entry.copy(userId = 20L))
    }

    @Test
    fun `admin cannot assign an entry to someone outside the guild`(): Unit = runBlocking {
        val room = Room(id = 42L, guildId = 123L, name = "Room")
        val entry = Entry(id = 7L, roomId = 42L, userId = 10L, name = "Slot", game = "Game", yamlFilePath = "slot.yaml")
        `when`(entryRepository.findById(7L)).thenReturn(Mono.just(entry))
        `when`(roomRepository.findById(42L)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(testPrincipal.userId, 123L)).thenReturn(true)
        `when`(discordService.isMemberOfGuild(20L, 123L)).thenReturn(false)

        webTestClient.mutateWith(mockAuthentication(UsernamePasswordAuthenticationToken(
            testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER"))
        ))).mutateWith(csrf())
            .post().uri("/rooms/42/entries/7/user")
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .body(BodyInserters.fromFormData("userId", "20"))
            .exchange()
            .expectStatus().isBadRequest

        verify(entryRepository, never()).save(any(Entry::class.java))
    }

    @Test
    fun `non-admin cannot change an entry owner`(): Unit = runBlocking {
        val publicId = "550e8400-e29b-41d4-a716-446655440000"
        val room = Room(id = 42L, guildId = 123L, name = "Room", publicId = publicId)
        `when`(roomRepository.findByPublicId(publicId)).thenReturn(Mono.just(room))
        `when`(roomRepository.findById(42L)).thenReturn(Mono.just(room))
        `when`(entryRepository.findById(7L)).thenReturn(Mono.just(
            Entry(id = 7L, roomId = 42L, userId = 10L, name = "Slot", game = "Game", yamlFilePath = "slot.yaml")
        ))

        webTestClient.mutateWith(mockAuthentication(UsernamePasswordAuthenticationToken(
            testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER"))
        ))).mutateWith(csrf())
            .post().uri("/rooms/$publicId/entries/7/user")
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .body(BodyInserters.fromFormData("userId", "20"))
            .exchange()
            .expectStatus().isForbidden

        verify(entryRepository, never()).save(any(Entry::class.java))
    }

    @Test
    fun `creating a room redirects to a UUID URL`(): Unit = runBlocking {
        `when`(discordService.isAdminOfGuild(testPrincipal.userId, 123L)).thenReturn(true)
        `when`(roomRepository.existsByGuildIdAndName(123L, "Test Room")).thenReturn(Mono.just(false))
        `when`(roomRepository.save(any(Room::class.java))).thenAnswer { invocation ->
            Mono.just(invocation.getArgument<Room>(0).copy(id = 1L))
        }

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(
                    testPrincipal,
                    null,
                    listOf(SimpleGrantedAuthority("ROLE_USER"))
                )
            )
        )
            .mutateWith(csrf())
            .post().uri("/rooms")
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .body(BodyInserters.fromFormData("guildId", "123").with("name", "Test Room"))
            .exchange()
            .expectStatus().is3xxRedirection
            .expectHeader().valueMatches(
                "Location",
                "/rooms/[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}",
            )
    }

    @Test
    fun `rooms page links UUID rooms by public ID and legacy rooms by numeric ID`(): Unit = runBlocking {
        val publicId = "550e8400-e29b-41d4-a716-446655440000"
        `when`(discordService.getGuildsForUser(testPrincipal.userId)).thenReturn(flowOf(GuildInfo(123L, "Guild")))
        `when`(roomRepository.findByGuildId(123L)).thenReturn(
            Flux.just(
                Room(id = 42L, guildId = 123L, name = "Legacy Room"),
                Room(id = 43L, guildId = 123L, name = "UUID Room", publicId = publicId),
            ),
        )
        `when`(entryRepository.countByRoomIdAndUserId(anyLong(), anyLong())).thenReturn(Mono.just(0L))

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(
                    testPrincipal,
                    null,
                    listOf(SimpleGrantedAuthority("ROLE_USER")),
                ),
            ),
        )
            .get().uri("/rooms")
            .exchange()
            .expectStatus().isOk
            .expectBody<String>().consumeWith { response ->
                val body = response.responseBody!!
                assert(body.contains("href=\"/rooms/42\""))
                assert(body.contains("href=\"/rooms/$publicId\""))
                assert(!body.contains("href=\"/rooms/43\""))
            }
    }

    @Test
    fun `rooms page is accessible for user who is not admin in all joined guilds`(): Unit = runBlocking {
        val userId = 0L

        `when`(discordService.getGuildsForUser(userId)).thenReturn(
            flowOf(
                GuildInfo(1, "Guild 1"),
                GuildInfo(2, "Guild 2")
            )
        )
        `when`(discordService.getAdminGuildsForUser(userId)).thenReturn(emptyFlow())
        `when`(roomRepository.findByGuildId(anyLong())).thenReturn(Flux.empty())

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(
                    testPrincipal,
                    null,
                    listOf(SimpleGrantedAuthority("ROLE_USER"))
                )
            )
        )
            .get().uri("/rooms")
            .exchange()
            .expectStatus().isOk
            .expectBody<String>().consumeWith { response ->
                val body = response.responseBody
                assert(body != null)
                assert(!body!!.contains("Guild 1"))
                assert(!body.contains("Guild 2"))
                assert(!body.contains("Guild 3"))
                assert(!body.contains("Create a Room"))
            }
    }

    @Test
    fun `rooms page is accessible with form login`(): Unit = runBlocking {
        val userId = 0L
        `when`(discordService.getGuildsForUser(userId)).thenReturn(emptyFlow())
        `when`(discordService.getAdminGuildsForUser(userId)).thenReturn(emptyFlow())
        `when`(entryRepository.findByUserId(userId)).thenReturn(Flux.empty())

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(
                    testPrincipal,
                    null,
                    listOf(SimpleGrantedAuthority("ROLE_USER"))
                )
            )
        )
            .get().uri("/rooms")
            .exchange()
            .expectStatus().isOk
    }

    @Test
    fun `session cookie is persistent after form login`() {
        val loginResult = webTestClient
            .mutateWith(csrf())
            .post().uri("/login")
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .body(BodyInserters.fromFormData("username", "admin").with("password", "password"))
            .exchange()
            .expectStatus().is3xxRedirection
            .expectBody<String>().returnResult()

        val sessionCookie = loginResult.responseCookies.entries
            .flatMap { it.value }
            .firstOrNull { it.maxAge.seconds > 0 }

        assert(sessionCookie != null) {
            "Expected a persistent session cookie with max-age > 0, but none was found. " +
                "Cookies: ${loginResult.responseCookies}"
        }
        assert(sessionCookie!!.maxAge >= WebSessionConfiguration.SESSION_DURATION) {
            "Expected max-age >= ${WebSessionConfiguration.SESSION_DURATION}, got ${sessionCookie.maxAge}"
        }

        // The session cookie must grant access to a protected resource
        webTestClient
            .get().uri("/rooms")
            .cookie(sessionCookie.name, sessionCookie.value)
            .exchange()
            .expectStatus().isOk
    }

    @Test
    fun `bot login link establishes an authenticated session`(): Unit = runBlocking {
        `when`(discordService.getUserInfo(0L)).thenReturn(UserInfo(0L, "bot-user"))
        val link = requireNotNull(botLoginService.createLoginLink(0L))
        val token = link.substringAfter("token=")

        val loginResult = webTestClient.get().uri { builder ->
            builder.path("/login/bot").queryParam("token", token).build()
        }
            .exchange()
            .expectStatus().is3xxRedirection
            .expectHeader().valueEquals("Location", "/rooms")
            .expectBody<String>().returnResult()
        val sessionCookie = loginResult.responseCookies.values.flatten().single()

        webTestClient.get().uri("/rooms")
            .cookie(sessionCookie.name, sessionCookie.value)
            .exchange()
            .expectStatus().isOk

        webTestClient.get().uri { builder ->
            builder.path("/login/bot").queryParam("token", token).build()
        }
            .exchange()
            .expectStatus().isUnauthorized
    }

    @Test
    fun `invalid bot login link is rejected without authentication`() {
        webTestClient.get().uri("/login/bot?token=invalid")
            .exchange()
            .expectStatus().isUnauthorized
    }

    @Test
    fun `deleteEntry redirects to room page for entry owner`(): Unit = runBlocking {
        val userId = 0L
        val roomId = 1L
        val entryId = 1L
        val room = Room(roomId, 123, "Test Room")
        val entry = Entry(entryId, roomId, userId, "Test Entry", "Test Game", "path/to/file.yaml")
        `when`(entryRepository.findById(entryId)).thenReturn(Mono.just(entry))
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(userId, 123)).thenReturn(false)
        `when`(entryRepository.deleteById(entryId)).thenReturn(Mono.empty())

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(
                    testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER"))
                )
            )
        )
            .mutateWith(csrf())
            .post().uri("/rooms/$roomId/entries/$entryId/delete")
            .exchange()
            .expectStatus().is3xxRedirection
            .expectHeader().valueMatches("Location", ".*/rooms/$roomId")
    }

    @Test
    fun `deleteEntry returns forbidden for non-owner non-admin`(): Unit = runBlocking {
        val userId = 0L
        val roomId = 1L
        val entryId = 1L
        val room = Room(roomId, 123, "Test Room")
        val entry = Entry(entryId, roomId, 999L, "Test Entry", "Test Game", "path/to/file.yaml")
        `when`(entryRepository.findById(entryId)).thenReturn(Mono.just(entry))
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(userId, 123)).thenReturn(false)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(
                    testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER"))
                )
            )
        )
            .mutateWith(csrf())
            .post().uri("/rooms/$roomId/entries/$entryId/delete")
            .exchange()
            .expectStatus().isForbidden
    }

    @Test
    fun `deleteApWorld redirects to room page for apworld owner`(): Unit = runBlocking {
        val userId = 0L
        val roomId = 1L
        val apWorldId = 1L
        val room = Room(roomId, 123, "Test Room")
        val apWorld = ApWorld(apWorldId, roomId, userId, "test.apworld", "path/to/test.apworld", "Test Game")
        `when`(apWorldRepository.findById(apWorldId)).thenReturn(Mono.just(apWorld))
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(userId, 123)).thenReturn(false)
        `when`(apWorldRepository.deleteById(apWorldId)).thenReturn(Mono.empty())

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(
                    testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER"))
                )
            )
        )
            .mutateWith(csrf())
            .post().uri("/rooms/$roomId/apworlds/$apWorldId/delete")
            .exchange()
            .expectStatus().is3xxRedirection
            .expectHeader().valueMatches("Location", ".*/rooms/$roomId")
    }

    @Test
    fun `deleteApWorld returns forbidden for non-owner non-admin`(): Unit = runBlocking {
        val userId = 0L
        val roomId = 1L
        val apWorldId = 1L
        val room = Room(roomId, 123, "Test Room")
        val apWorld = ApWorld(apWorldId, roomId, 999L, "test.apworld", "path/to/test.apworld", "Test Game")
        `when`(apWorldRepository.findById(apWorldId)).thenReturn(Mono.just(apWorld))
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(userId, 123)).thenReturn(false)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(
                    testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER"))
                )
            )
        )
            .mutateWith(csrf())
            .post().uri("/rooms/$roomId/apworlds/$apWorldId/delete")
            .exchange()
            .expectStatus().isForbidden
    }

    @Test
    fun `deleteRoom redirects to home for admin`(): Unit = runBlocking {
        val userId = 0L
        val roomId = 1L
        val room = Room(roomId, 123, "Test Room")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(userId, 123)).thenReturn(true)
        `when`(roomRepository.deleteById(roomId)).thenReturn(Mono.empty())

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(
                    testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER"))
                )
            )
        )
            .mutateWith(csrf())
            .post().uri("/rooms/$roomId/delete")
            .exchange()
            .expectStatus().is3xxRedirection
            .expectHeader().valueMatches("Location", ".*/")
    }

    @Test
    fun `deleteRoom returns forbidden for non-admin`(): Unit = runBlocking {
        val userId = 0L
        val roomId = 1L
        val room = Room(roomId, 123, "Test Room")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(userId, 123)).thenReturn(false)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(
                    testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER"))
                )
            )
        )
            .mutateWith(csrf())
            .post().uri("/rooms/$roomId/delete")
            .exchange()
            .expectStatus().isForbidden
    }

    @Test
    fun `room detail page is accessible with form login`(): Unit = runBlocking {
        val userId = 0L
        val roomId = 1L
        val room = Room(roomId, 123, "Test Room")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isMemberOfGuild(userId, 123)).thenReturn(true)
        `when`(discordService.isAdminOfGuild(userId, 123)).thenReturn(false)
        `when`(entryRepository.findByRoomId(roomId)).thenReturn(Flux.empty())

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(
                    testPrincipal,
                    null,
                    listOf(SimpleGrantedAuthority("ROLE_USER"))
                )
            )
        )
            .get().uri("/rooms/$roomId")
            .exchange()
            .expectStatus().isOk
    }

    @Test
    fun `uploadGame returns forbidden for non-admin`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(roomId, 123, "Test Room")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(false)

        val builder = MultipartBodyBuilder()
        builder.part("gameFile", ByteArray(0)).filename("game.archipelago")

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        ).mutateWith(csrf())
            .post().uri("/rooms/$roomId/upload-game")
            .contentType(MediaType.MULTIPART_FORM_DATA)
            .bodyValue(builder.build())
            .exchange()
            .expectStatus().isForbidden
    }

    @Test
    fun `uploadGame with archipelago file redirects for admin`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(roomId, 123, "Test Room")
        val entry = Entry(1L, roomId, 0L, "Player", "Game", "path/to/file.yaml")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(true)
        `when`(entryRepository.findByRoomId(roomId)).thenReturn(Flux.just(entry))
        `when`(roomRepository.save(any(Room::class.java))).thenReturn(Mono.just(room.copy(generatedGameFilePath = "path/to/game.archipelago")))

        val builder = MultipartBodyBuilder()
        builder.part("gameFile", "fake archipelago content".toByteArray()).filename("game.archipelago")

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        ).mutateWith(csrf())
            .post().uri("/rooms/$roomId/upload-game")
            .contentType(MediaType.MULTIPART_FORM_DATA)
            .bodyValue(builder.build())
            .exchange()
            .expectStatus().is3xxRedirection
            .expectHeader().valueMatches("Location", ".*/rooms/$roomId")
    }

    @Test
    fun `uploadGame with zip file redirects for admin`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(roomId, 123, "Test Room")
        val entry = Entry(1L, roomId, 0L, "Player", "Game", "path/to/file.yaml")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(true)
        `when`(entryRepository.findByRoomId(roomId)).thenReturn(Flux.just(entry))
        `when`(roomRepository.save(any(Room::class.java))).thenReturn(Mono.just(room.copy(generatedGameFilePath = "path/to/game.archipelago")))

        val zipBytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zos ->
                zos.putNextEntry(ZipEntry("game.archipelago"))
                zos.write("fake archipelago content".toByteArray())
                zos.closeEntry()
            }
        }.toByteArray()

        val builder = MultipartBodyBuilder()
        builder.part("gameFile", zipBytes).filename("game.zip")

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        ).mutateWith(csrf())
            .post().uri("/rooms/$roomId/upload-game")
            .contentType(MediaType.MULTIPART_FORM_DATA)
            .bodyValue(builder.build())
            .exchange()
            .expectStatus().is3xxRedirection
            .expectHeader().valueMatches("Location", ".*/rooms/$roomId")
    }

    @Test
    fun `uploadGame returns conflict error banner when room already has generated game`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(roomId, 123, "Test Room", generatedGameFilePath = "existing/path.archipelago")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(true)
        `when`(discordService.isMemberOfGuild(0L, 123)).thenReturn(true)
        `when`(entryRepository.findByRoomId(roomId)).thenReturn(Flux.empty())

        val builder = MultipartBodyBuilder()
        builder.part("gameFile", "fake content".toByteArray()).filename("game.archipelago")

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        ).mutateWith(csrf())
            .post().uri("/rooms/$roomId/upload-game")
            .contentType(MediaType.MULTIPART_FORM_DATA)
            .bodyValue(builder.build())
            .exchange()
            .expectStatus().isOk
            .expectBody<String>().consumeWith { response ->
                val body = response.responseBody!!
                assert(body.contains("class=\"error-banner\""))
                assert(body.contains("already been generated") || body.contains("Conflict"))
            }
    }

    @Test
    fun `uploadGame returns error banner when room has no entries`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(roomId, 123, "Test Room")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(true)
        `when`(discordService.isMemberOfGuild(0L, 123)).thenReturn(true)
        `when`(entryRepository.findByRoomId(roomId)).thenReturn(Flux.empty())

        val builder = MultipartBodyBuilder()
        builder.part("gameFile", "fake content".toByteArray()).filename("game.archipelago")

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        ).mutateWith(csrf())
            .post().uri("/rooms/$roomId/upload-game")
            .contentType(MediaType.MULTIPART_FORM_DATA)
            .bodyValue(builder.build())
            .exchange()
            .expectStatus().isOk
            .expectBody<String>().consumeWith { response ->
                val body = response.responseBody!!
                assert(body.contains("class=\"error-banner\""))
                assert(body.contains("no entries") || body.contains("Unprocessable"))
            }
    }

    @Test
    fun `uploadGame returns conflict error banner on concurrent modification`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(roomId, 123, "Test Room")
        val entry = Entry(1L, roomId, 0L, "Player", "Game", "path/to/file.yaml")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(true)
        `when`(discordService.isMemberOfGuild(0L, 123)).thenReturn(true)
        `when`(entryRepository.findByRoomId(roomId)).thenReturn(Flux.just(entry))
        `when`(roomRepository.save(any(Room::class.java))).thenThrow(OptimisticLockingFailureException("concurrent modification"))

        val builder = MultipartBodyBuilder()
        builder.part("gameFile", "fake content".toByteArray()).filename("game.archipelago")

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        ).mutateWith(csrf())
            .post().uri("/rooms/$roomId/upload-game")
            .contentType(MediaType.MULTIPART_FORM_DATA)
            .bodyValue(builder.build())
            .exchange()
            .expectStatus().isOk
            .expectBody<String>().consumeWith { response ->
                val body = response.responseBody!!
                assert(body.contains("class=\"error-banner\""))
                assert(body.contains("concurrently") || body.contains("Conflict"))
            }
    }

    @Test
    fun `generateGame returns conflict when game already generated`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(roomId, 123, "Test Room", generatedGameFilePath = "existing/path.archipelago")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(true)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        ).mutateWith(csrf())
            .post().uri("/rooms/$roomId/generate")
            .exchange()
            .expectStatus().isEqualTo(409)
    }

    @Test
    fun `deleteGeneratedGame redirects for admin`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(roomId, 123, "Test Room", generatedGameFilePath = "path/to/game.archipelago")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(true)
        `when`(roomRepository.save(any(Room::class.java))).thenReturn(Mono.just(room.copy(generatedGameFilePath = null)))

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        ).mutateWith(csrf())
            .post().uri("/rooms/$roomId/generated-game/delete")
            .exchange()
            .expectStatus().is3xxRedirection
            .expectHeader().valueMatches("Location", ".*/rooms/$roomId")
    }

    @Test
    fun `deleteGeneratedGame returns forbidden for non-admin`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(roomId, 123, "Test Room", generatedGameFilePath = "path/to/game.archipelago")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(false)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        ).mutateWith(csrf())
            .post().uri("/rooms/$roomId/generated-game/delete")
            .exchange()
            .expectStatus().isForbidden
    }

    @Test
    fun `deleteGeneratedGame returns conflict when generation is in progress`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(roomId, 123, "Test Room", generatedGameFilePath = Room.GENERATING_SENTINEL)
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(true)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        ).mutateWith(csrf())
            .post().uri("/rooms/$roomId/generated-game/delete")
            .exchange()
            .expectStatus().isEqualTo(409)
    }

    @Test
    fun `downloadWalkthrough returns walkthrough for admin`(): Unit = runBlocking {
        val roomId = 1L
        val walkthroughContent = "spoiler content".toByteArray()
        val walkthroughPath = uploadsService.saveFile(walkthroughContent, "Test Room_Spoiler.txt")
        val room = Room(
            roomId, 123, "Test Room",
            generatedGameFilePath = "path/to/game.archipelago",
            walkthroughFilePath = walkthroughPath,
        )
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(true)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        )
            .get().uri("/rooms/$roomId/walkthrough/download")
            .exchange()
            .expectStatus().isOk
            .expectHeader().valueMatches("Content-Disposition", ".*Test Room_Spoiler\\.txt.*")
            .expectBody<ByteArray>().consumeWith { response ->
                assert(response.responseBody != null)
                assert(response.responseBody!!.contentEquals(walkthroughContent))
            }
    }

    @Test
    fun `downloadWalkthrough returns forbidden for non-admin`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(
            roomId, 123, "Test Room",
            generatedGameFilePath = "path/to/game.archipelago",
            walkthroughFilePath = "path/to/walkthrough.txt",
        )
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(false)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        )
            .get().uri("/rooms/$roomId/walkthrough/download")
            .exchange()
            .expectStatus().isForbidden
    }

    @Test
    fun `downloadPatch returns patch for room member`(): Unit = runBlocking {
        val roomId = 1L
        val entryId = 5L
        val patchId = 9L
        val patchContent = "fake patch bytes".toByteArray()
        val patchPath = uploadsService.saveFile(patchContent, "AP_1_P1_Alice.apz3")
        val room = Room(roomId, 123, "Test Room", generatedGameFilePath = "path/to/game.archipelago")
        val entry = Entry(entryId, roomId, 0L, "Alice", "A Link to the Past", "path/to/alice.yaml")
        val patch = EntryPatchFile(patchId, entryId, "AP_1_P1_Alice.apz3", patchPath)
        `when`(entryPatchFileRepository.findById(patchId)).thenReturn(Mono.just(patch))
        `when`(entryRepository.findById(entryId)).thenReturn(Mono.just(entry))
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isMemberOfGuild(0L, 123)).thenReturn(true)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        )
            .get().uri("/rooms/$roomId/patches/$patchId/download")
            .exchange()
            .expectStatus().isOk
            .expectHeader().valueMatches("Content-Disposition", ".*AP_1_P1_Alice\\.apz3.*")
            .expectBody<ByteArray>().consumeWith { response ->
                assert(response.responseBody != null)
                assert(response.responseBody!!.contentEquals(patchContent))
            }
    }

    @Test
    fun `downloadPatch returns forbidden for non-member`(): Unit = runBlocking {
        val roomId = 1L
        val entryId = 5L
        val patchId = 9L
        val room = Room(roomId, 123, "Test Room", generatedGameFilePath = "path/to/game.archipelago")
        val entry = Entry(entryId, roomId, 0L, "Alice", "A Link to the Past", "path/to/alice.yaml")
        val patch = EntryPatchFile(patchId, entryId, "AP_1_P1_Alice.apz3", "path/to/patch.apz3")
        `when`(entryPatchFileRepository.findById(patchId)).thenReturn(Mono.just(patch))
        `when`(entryRepository.findById(entryId)).thenReturn(Mono.just(entry))
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isMemberOfGuild(0L, 123)).thenReturn(false)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        )
            .get().uri("/rooms/$roomId/patches/$patchId/download")
            .exchange()
            .expectStatus().isForbidden
    }

    @Test
    fun `downloadPatch returns not found when file is missing`(): Unit = runBlocking {
        val roomId = 1L
        val entryId = 5L
        val patchId = 9L
        val room = Room(roomId, 123, "Test Room", generatedGameFilePath = "path/to/game.archipelago")
        val entry = Entry(entryId, roomId, 0L, "Alice", "A Link to the Past", "path/to/alice.yaml")
        val patch = EntryPatchFile(patchId, entryId, "AP_1_P1_Alice.apz3", "path/that/does/not/exist.apz3")
        `when`(entryPatchFileRepository.findById(patchId)).thenReturn(Mono.just(patch))
        `when`(entryRepository.findById(entryId)).thenReturn(Mono.just(entry))
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isMemberOfGuild(0L, 123)).thenReturn(true)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        )
            .get().uri("/rooms/$roomId/patches/$patchId/download")
            .exchange()
            .expectStatus().isNotFound
    }

    @Test
    fun `startServer redirects for admin`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(roomId, 123, "Test Room", generatedGameFilePath = "path/to/game.archipelago")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(true)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        ).mutateWith(csrf())
            .post().uri("/rooms/$roomId/server/start")
            .exchange()
            .expectStatus().is3xxRedirection
            .expectHeader().valueMatches("Location", ".*/rooms/$roomId")

        verify(multiServerManager).startServer(roomId)
    }

    @Test
    fun `startServer returns forbidden for non-admin`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(roomId, 123, "Test Room", generatedGameFilePath = "path/to/game.archipelago")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(false)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        ).mutateWith(csrf())
            .post().uri("/rooms/$roomId/server/start")
            .exchange()
            .expectStatus().isForbidden

        verify(multiServerManager, never()).startServer(anyLong())
    }

    @Test
    fun `startServer renders conflict when no game generated`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(roomId, 123, "Test Room")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(true)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        ).mutateWith(csrf())
            .post().uri("/rooms/$roomId/server/start")
            .exchange()
            .expectStatus().isOk
            .expectBody<String>().consumeWith { response ->
                val body = response.responseBody!!
                assert(body.contains("class=\"error-banner\""))
                assert(body.contains("No generated game"))
            }

        verify(multiServerManager, never()).startServer(anyLong())
    }

    @Test
    fun `startServer renders manager conflict`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(roomId, 123, "Test Room", generatedGameFilePath = "path/to/game.archipelago")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(true)
        doThrow(ResponseStatusException(HttpStatus.CONFLICT, "No available ports")).`when`(multiServerManager).startServer(roomId)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        ).mutateWith(csrf())
            .post().uri("/rooms/$roomId/server/start")
            .exchange()
            .expectStatus().isOk
            .expectBody<String>().consumeWith { response ->
                val body = response.responseBody!!
                assert(body.contains("class=\"error-banner\""))
                assert(body.contains("No available ports"))
            }
    }

    @Test
    fun `stopServer redirects for admin`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(roomId, 123, "Test Room", generatedGameFilePath = "path/to/game.archipelago")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(true)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        ).mutateWith(csrf())
            .post().uri("/rooms/$roomId/server/stop")
            .exchange()
            .expectStatus().is3xxRedirection
            .expectHeader().valueMatches("Location", ".*/rooms/$roomId")

        verify(multiServerManager).stopServer(roomId)
    }

    @Test
    fun `stopServer renders conflict`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(roomId, 123, "Test Room", generatedGameFilePath = "path/to/game.archipelago")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(true)
        doThrow(ResponseStatusException(HttpStatus.CONFLICT, "Server state changed")).`when`(multiServerManager).stopServer(roomId)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        ).mutateWith(csrf())
            .post().uri("/rooms/$roomId/server/stop")
            .exchange()
            .expectStatus().isOk
            .expectBody<String>().consumeWith { response ->
                val body = response.responseBody!!
                assert(body.contains("class=\"error-banner\""))
                assert(body.contains("Server state changed"))
            }
    }

    @Test
    fun `stopServer returns forbidden for non-admin`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(roomId, 123, "Test Room", generatedGameFilePath = "path/to/game.archipelago")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(false)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        ).mutateWith(csrf())
            .post().uri("/rooms/$roomId/server/stop")
            .exchange()
            .expectStatus().isForbidden

        verify(multiServerManager, never()).stopServer(anyLong())
    }

    @Test
    fun `room page shows server running status with connection info`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(
            roomId, 123, "Test Room",
            generatedGameFilePath = "path/to/game.archipelago",
        )
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isMemberOfGuild(0L, 123)).thenReturn(true)
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(false)
        `when`(entryRepository.findByRoomId(roomId)).thenReturn(Flux.empty())
        `when`(multiServerManager.isRunning(roomId)).thenReturn(true)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        )
            .get().uri("/rooms/$roomId")
            .exchange()
            .expectStatus().isOk
            .expectBody<String>().consumeWith { response ->
                val body = response.responseBody!!
                assert(body.contains("Running"))
                assert(body.contains("/rooms/$roomId/ws"))
            }
    }

    @Test
    fun `room page shows server stopped status`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(
            roomId, 123, "Test Room",
            generatedGameFilePath = "path/to/game.archipelago",
        )
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isMemberOfGuild(0L, 123)).thenReturn(true)
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(false)
        `when`(entryRepository.findByRoomId(roomId)).thenReturn(Flux.empty())
        `when`(multiServerManager.isRunning(roomId)).thenReturn(false)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        )
            .get().uri("/rooms/$roomId")
            .exchange()
            .expectStatus().isOk
            .expectBody<String>().consumeWith { response ->
                val body = response.responseBody!!
                assert(body.contains("Stopped"))
                assert(!body.contains("Connect at"))
            }
    }

    @Test
    fun `room page shows start button for admin when server stopped`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(
            roomId, 123, "Test Room",
            generatedGameFilePath = "path/to/game.archipelago",
        )
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isMemberOfGuild(0L, 123)).thenReturn(true)
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(true)
        `when`(entryRepository.findByRoomId(roomId)).thenReturn(Flux.empty())
        `when`(multiServerManager.isRunning(roomId)).thenReturn(false)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        )
            .get().uri("/rooms/$roomId")
            .exchange()
            .expectStatus().isOk
            .expectBody<String>().consumeWith { response ->
                val body = response.responseBody!!
                assert(body.contains("Start Server"))
                assert(!body.contains("Stop Server"))
            }
    }

    @Test
    fun `room page shows stop button for admin when server running`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(
            roomId, 123, "Test Room",
            generatedGameFilePath = "path/to/game.archipelago",
        )
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isMemberOfGuild(0L, 123)).thenReturn(true)
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(true)
        `when`(entryRepository.findByRoomId(roomId)).thenReturn(Flux.empty())
        `when`(multiServerManager.isRunning(roomId)).thenReturn(true)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        )
            .get().uri("/rooms/$roomId")
            .exchange()
            .expectStatus().isOk
            .expectBody<String>().consumeWith { response ->
                val body = response.responseBody!!
                assert(body.contains("Stop Server"))
                assert(!body.contains("Start Server"))
            }
    }

    @Test
    fun `room page hides server buttons for non-admin`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(
            roomId, 123, "Test Room",
            generatedGameFilePath = "path/to/game.archipelago",
        )
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isMemberOfGuild(0L, 123)).thenReturn(true)
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(false)
        `when`(entryRepository.findByRoomId(roomId)).thenReturn(Flux.empty())
        `when`(multiServerManager.isRunning(roomId)).thenReturn(true)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        )
            .get().uri("/rooms/$roomId")
            .exchange()
            .expectStatus().isOk
            .expectBody<String>().consumeWith { response ->
                val body = response.responseBody!!
                assert(body.contains("Running"))
                assert(body.contains("/rooms/$roomId/ws"))
                assert(!body.contains("Start Server"))
                assert(!body.contains("Stop Server"))
            }
    }

    @Test
    fun `deleteGeneratedGame stops the server`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(
            roomId, 123, "Test Room",
            generatedGameFilePath = "path/to/game.archipelago",
        )
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(true)
        `when`(entryRepository.findByRoomId(roomId)).thenReturn(Flux.empty())
        `when`(roomRepository.save(any(Room::class.java))).thenReturn(
            Mono.just(room.copy(generatedGameFilePath = null))
        )

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        ).mutateWith(csrf())
            .post().uri("/rooms/$roomId/generated-game/delete")
            .exchange()
            .expectStatus().is3xxRedirection

        verify(multiServerManager).stopServer(roomId)
    }

    @Test
    fun `deleteRoom stops the server`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(roomId, 123, "Test Room", generatedGameFilePath = "path/to/game.archipelago")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(true)
        `when`(roomRepository.deleteById(roomId)).thenReturn(Mono.empty())

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        ).mutateWith(csrf())
            .post().uri("/rooms/$roomId/delete")
            .exchange()
            .expectStatus().is3xxRedirection

        verify(multiServerManager).stopServer(roomId)
    }

    @Test
    fun `internal save endpoint returns data for the correct token`(): Unit = runBlocking {
        val roomId = 1L
        val saveBytes = """{"formatVersion":1,"state":{},"tracker":{"players":[]}}""".toByteArray()
        `when`(apSaveRepository.findDataByRoomId(roomId)).thenReturn(Mono.just(saveBytes))

        webTestClient
            .get().uri("/internal/multiserver/save/$roomId")
            .header("Authorization", "Bearer ${internalToken.value}")
            .exchange()
            .expectStatus().isOk
            .expectHeader().contentType(MediaType.APPLICATION_JSON)
            .expectBody<ByteArray>().consumeWith { response ->
                assert(response.responseBody!!.contentEquals(saveBytes))
            }
    }

    @Test
    fun `internal save endpoint stores JSON bytes unchanged`(): Unit = runBlocking {
        val saveBytes = """{"formatVersion":1,"state":{},"tracker":{"players":[]}}""".toByteArray()
        `when`(apSaveRepository.upsert(anyLong(), any(ByteArray::class.java) ?: byteArrayOf()))
            .thenReturn(Mono.just(1))

        webTestClient.put().uri("/internal/multiserver/save/42")
            .header("Authorization", "Bearer ${internalToken.value}")
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(saveBytes)
            .exchange()
            .expectStatus().isNoContent

        val captured = ArgumentCaptor.forClass(ByteArray::class.java)
        verify(apSaveRepository).upsert(org.mockito.ArgumentMatchers.eq(42L), captured.capture() ?: byteArrayOf())
        assertContentEquals(saveBytes, captured.value)
    }

    @Test
    fun `internal save writes reject unauthorized requests`(): Unit = runBlocking {
        webTestClient.put().uri("/internal/multiserver/save/42")
            .header("Authorization", "Bearer wrong-token")
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue("{}".toByteArray())
            .exchange()
            .expectStatus().isNotFound
        verify(apSaveRepository, never()).upsert(anyLong(), any(ByteArray::class.java) ?: byteArrayOf())
    }

    @Test
    fun `internal save endpoint returns 404 for a wrong token`(): Unit = runBlocking {
        webTestClient
            .get().uri("/internal/multiserver/save/1")
            .header("Authorization", "Bearer not-the-real-token")
            .exchange()
            .expectStatus().isNotFound
    }

    @Test
    fun `internal save endpoint returns 404 when the auth header is missing`(): Unit = runBlocking {
        webTestClient
            .get().uri("/internal/multiserver/save/1")
            .exchange()
            .expectStatus().isNotFound
    }

    @Test
    fun `room page shows tracker table when tracker data is available`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(
            roomId, 123, "Test Room",
            generatedGameFilePath = "path/to/game.archipelago",
        )
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isMemberOfGuild(0L, 123)).thenReturn(true)
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(false)
        `when`(entryRepository.findByRoomId(roomId)).thenReturn(Flux.empty())
        `when`(multiServerManager.isRunning(roomId)).thenReturn(true)
        `when`(trackerService.getTrackerData(roomId)).thenReturn(
            TrackerData(
                listOf(
                    PlayerProgress(1, "Alice", "A Link to the Past", 42, 216, "Playing"),
                    PlayerProgress(2, "Bob", "Factorio", 10, 50, "Connected"),
                )
            )
        )

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        )
            .get().uri("/rooms/$roomId")
            .exchange()
            .expectStatus().isOk
            .expectBody<String>().consumeWith { response ->
                val body = response.responseBody!!
                assert(body.contains("Tracker"))
                assert(body.contains("Alice"))
                assert(body.contains("A Link to the Past"))
                assert(body.contains("42 / 216"))
                assert(body.contains("Playing"))
                assert(body.contains("Bob"))
                assert(body.contains("Factorio"))
                assert(body.contains("10 / 50"))
            }
    }

    @Test
    fun `room page hides tracker when no tracker data`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(
            roomId, 123, "Test Room",
            generatedGameFilePath = "path/to/game.archipelago",
        )
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isMemberOfGuild(0L, 123)).thenReturn(true)
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(false)
        `when`(entryRepository.findByRoomId(roomId)).thenReturn(Flux.empty())
        `when`(multiServerManager.isRunning(roomId)).thenReturn(false)
        `when`(trackerService.getTrackerData(roomId)).thenReturn(null)

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        )
            .get().uri("/rooms/$roomId")
            .exchange()
            .expectStatus().isOk
            .expectBody<String>().consumeWith { response ->
                val body = response.responseBody!!
                assert(!body.contains("Tracker"))
                assert(!body.contains("tracker-table"))
            }
    }

    @Test
    fun `room page shows tracker failures rather than an empty table`(): Unit = runBlocking {
        val roomId = 1L
        val room = Room(roomId, 123, "Test Room", generatedGameFilePath = "game.archipelago")
        `when`(roomRepository.findById(roomId)).thenReturn(Mono.just(room))
        `when`(discordService.isMemberOfGuild(0L, 123)).thenReturn(true)
        `when`(discordService.isAdminOfGuild(0L, 123)).thenReturn(false)
        `when`(entryRepository.findByRoomId(roomId)).thenReturn(Flux.empty())
        `when`(multiServerManager.isRunning(roomId)).thenReturn(true)
        `when`(trackerService.getTrackerData(roomId)).thenReturn(TrackerData(emptyList(), "Failed to read save"))

        webTestClient.mutateWith(
            mockAuthentication(
                UsernamePasswordAuthenticationToken(testPrincipal, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
            )
        ).get().uri("/rooms/$roomId").exchange()
            .expectStatus().isOk
            .expectBody<String>().consumeWith { response ->
                val body = response.responseBody!!
                assert(body.contains("Failed to read save"))
                assert(!body.contains("tracker-table"))
            }
    }
}
