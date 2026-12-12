package com.github.derminator.archipelobby.data

import com.github.derminator.archipelobby.discord.DiscordService
import com.github.derminator.archipelobby.discord.GuildInfo
import com.github.derminator.archipelobby.discord.UserInfo
import com.github.derminator.archipelobby.extractFilesFromZip
import com.github.derminator.archipelobby.matchPatchesToEntries
import com.github.derminator.archipelobby.generator.ArchipelagoGeneratorService
import com.github.derminator.archipelobby.generator.GameCatalogService
import com.github.derminator.archipelobby.generator.GameInfo
import com.github.derminator.archipelobby.multiserver.MultiServerManager
import com.github.derminator.archipelobby.multiserver.SaveDataService
import com.github.derminator.archipelobby.storage.UploadsService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.slf4j.LoggerFactory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.reactive.asFlow
import kotlinx.coroutines.reactive.awaitSingle
import kotlinx.coroutines.reactor.awaitSingleOrNull
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.OptimisticLockingFailureException
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import java.util.UUID

@Service
class RoomService(
    private val roomRepository: RoomRepository,
    private val entryRepository: EntryRepository,
    private val entryPatchFileRepository: EntryPatchFileRepository,
    private val apWorldRepository: ApWorldRepository,
    private val discordService: DiscordService,
    private val uploadsService: UploadsService,
    private val archipelagoGeneratorService: ArchipelagoGeneratorService,
    private val gameCatalogService: GameCatalogService,
    private val multiServerManager: MultiServerManager,
    private val saveDataService: SaveDataService,
) {
    private val logger = LoggerFactory.getLogger(RoomService::class.java)

    /** Resolves a public UUID, or a legacy numeric URL for a pre-UUID room. */
    suspend fun resolveRoomUrlId(urlId: String): Long {
        val normalizedUuid = runCatching { UUID.fromString(urlId).toString() }
            .getOrNull()
            ?.takeIf { it.equals(urlId, ignoreCase = true) }

        val room = if (normalizedUuid != null) {
            roomRepository.findByPublicId(normalizedUuid).awaitSingleOrNull()
        } else {
            val legacyId = urlId.toLongOrNull()
                ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid room ID")
            roomRepository.findById(legacyId).awaitSingleOrNull()
                ?.takeIf { it.publicId == null }
        }
        return room?.id ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Room not found")
    }

    suspend fun getRoomsForUser(userId: Long): List<Room> {
        return entryRepository.findByUserId(userId)
            .map { it.roomId }
            .distinct()
            .asFlow()
            .toList()
            .map { roomRepository.findById(it).awaitSingle() }
    }

    suspend fun getAdminGuilds(userId: Long): Flow<GuildInfo> =
        discordService.getAdminGuildsForUser(userId)

    suspend fun getGuildMembersForRoom(roomId: Long, userId: Long): List<UserInfo> {
        val room = roomRepository.findById(roomId).awaitSingleOrNull()
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Room not found")
        if (!discordService.isAdminOfGuild(userId, room.guildId)) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Not an admin of this guild")
        }
        return discordService.getGuildMembers(room.guildId).toList().sortedBy { it.username.lowercase() }
    }

    @Transactional
    suspend fun changeEntryUser(entryId: Long, roomId: Long, adminUserId: Long, newUserId: Long) {
        val entry = entryRepository.findById(entryId).awaitSingleOrNull()
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Entry not found")
        if (entry.roomId != roomId) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Entry does not belong to this room")
        }
        val room = roomRepository.findById(roomId).awaitSingle()
        if (!discordService.isAdminOfGuild(adminUserId, room.guildId)) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Not an admin of this guild")
        }
        if (room.generatedGameFilePath != null) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Cannot change entry owners after the game has been generated")
        }
        if (!discordService.isMemberOfGuild(newUserId, room.guildId)) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Selected user is not a member of this guild")
        }
        entryRepository.save(entry.copy(userId = newUserId)).awaitSingle()
    }

    suspend fun getJoinableRooms(userId: Long): List<Room> {
        val result = mutableListOf<Room>()
        discordService.getGuildsForUser(userId).collect { guild ->
            roomRepository.findByGuildId(guild.id).asFlow().collect { room ->
                if (room.id == null) return@collect
                val hasEntries =
                    entryRepository.countByRoomIdAndUserId(room.id, userId).awaitSingle() > 0
                if (!hasEntries) {
                    result.add(room)
                }
            }
        }
        return result
    }

    @Transactional
    suspend fun createRoom(guildId: Long, name: String, userId: Long): Room {
        if (!discordService.isAdminOfGuild(userId, guildId)) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Not an admin of this guild")
        }

        val roomExists = roomRepository.existsByGuildIdAndName(guildId, name).awaitSingle()
        if (roomExists) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "A room with this name already exists in this guild")
        }

        return roomRepository.save(
            Room(guildId = guildId, name = name, publicId = UUID.randomUUID().toString()),
        ).awaitSingle()
    }

    private suspend fun isRoomJoinable(room: Room, userId: Long): Boolean =
        discordService.isMemberOfGuild(userId, room.guildId)

    @Transactional
    suspend fun addEntry(
        roomId: Long,
        userId: Long,
        entryName: String,
        game: String,
        yamlFilePath: String,
        apWorldFile: ApWorldFile? = null,
    ): Entry {
        val room = roomRepository.findById(roomId).awaitSingle()
        if (!isRoomJoinable(room, userId)) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Cannot join this room")
        }

        if (room.generatedGameFilePath != null) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Game has already been generated for this room")
        }

        if (entryName.isBlank()) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Entry name cannot be empty")
        }

        val nameExists = entryRepository.existsByRoomIdAndName(roomId, entryName).awaitSingle()
        if (nameExists) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "An entry with this name already exists in this room")
        }

        val supportedGames = buildRoomGames(roomId).map { it.name }.toMutableSet()
        apWorldFile?.gameName?.takeIf { it.isNotBlank() }?.let { supportedGames.add(it) }
        if (game !in supportedGames) {
            throw ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Game '$game' is not supported in this room. " +
                    "Upload an apworld that provides it, or pick a game from the supported list.",
            )
        }

        val existingApWorlds = apWorldRepository.findByRoomId(roomId).asFlow().toList()
        val apWorldContents = buildMap {
            for (aw in existingApWorlds) put(aw.fileName, uploadsService.getFile(aw.filePath))
            if (apWorldFile != null) put(apWorldFile.fileName, uploadsService.getFile(apWorldFile.filePath))
        }
        val yamlContent = uploadsService.getFile(yamlFilePath)
        val locationCount = archipelagoGeneratorService.getLocationCount(yamlContent, apWorldContents)

        val entry = entryRepository.save(
            Entry(
                roomId = roomId,
                userId = userId,
                name = entryName,
                game = game,
                yamlFilePath = yamlFilePath,
                locationCount = locationCount,
            ),
        ).awaitSingle()

        if (apWorldFile != null) {
            if (apWorldRepository.existsByRoomIdAndFileName(roomId, apWorldFile.fileName).awaitSingle()) {
                throw ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "An APWorld with filename '${apWorldFile.fileName}' already exists in this room",
                )
            }
            val conflicting = apWorldRepository
                .findByRoomIdAndGameName(roomId, apWorldFile.gameName)
                .awaitSingleOrNull()
            if (conflicting != null) {
                throw ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "An APWorld for game '${apWorldFile.gameName}' is already uploaded to " +
                        "this room (${conflicting.fileName}). Remove it before uploading a replacement.",
                )
            }
            try {
                apWorldRepository.save(
                    ApWorld(
                        roomId = roomId,
                        userId = userId,
                        fileName = apWorldFile.fileName,
                        filePath = apWorldFile.filePath,
                        gameName = apWorldFile.gameName,
                    ),
                ).awaitSingle()
            } catch (e: DataIntegrityViolationException) {
                throw ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "An APWorld for game '${apWorldFile.gameName}' is already uploaded to this room.",
                    e,
                )
            }
        }

        return entry
    }

    @Transactional
    suspend fun deleteEntry(entryId: Long, roomId: Long, userId: Long) {
        val entry = entryRepository.findById(entryId).awaitSingleOrNull()
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Entry not found")
        if (entry.roomId != roomId) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Entry does not belong to this room")
        }
        val room = roomRepository.findById(entry.roomId).awaitSingle()
        val isAdmin = discordService.isAdminOfGuild(userId, room.guildId)

        if (entry.userId != userId && !isAdmin) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Cannot delete another user's entry")
        }

        if (room.generatedGameFilePath != null) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Cannot delete entries after the game has been generated")
        }

        entryRepository.deleteById(entryId).awaitSingleOrNull()
    }

    // Callers stop the room's server (RoomController) before invoking this, so the
    // server's up-to-10s shutdown wait stays out of this transaction.
    @Transactional
    suspend fun deleteRoom(roomId: Long, userId: Long) {
        val room = roomRepository.findById(roomId).awaitSingle()
        val isAdmin = discordService.isAdminOfGuild(userId, room.guildId)
        if (!isAdmin) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Not an admin of this guild")
        }
        roomRepository.deleteById(roomId).awaitSingleOrNull()
    }

    /**
     * Retrieves room with entries; enforces membership or admin access
     */
    suspend fun getRoom(roomId: Long, userId: Long): RoomWithEntries {
        val room =
            roomRepository.findById(roomId).awaitSingleOrNull() ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)
        if (!isRoomJoinable(room, userId)) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied to room")
        }
        val isAdmin = discordService.isAdminOfGuild(userId, room.guildId)
        val entries = channelFlow {
            entryRepository.findByRoomId(roomId)
                .asFlow()
                .collect { entry ->
                    launch {
                        if (entry.id == null) error("Entry ID is null after saving")
                        val patches = entryPatchFileRepository.findByEntryId(entry.id).asFlow().toList()
                            .mapNotNull { patch -> patch.id?.let { PatchFileInfo(it, patch.fileName) } }
                        send(
                            EntryInfo(
                                entry.id,
                                entry.name,
                                entry.game,
                                discordService.getUserInfo(entry.userId),
                                entry.locationCount,
                                patches,
                            ),
                        )
                    }
                }
        }
        val roomGames = buildRoomGames(roomId)
        return RoomWithEntries(room, entries, isAdmin, roomGames)
    }

    private suspend fun buildRoomGames(roomId: Long): List<GameInfo> {
        val coreGames = gameCatalogService.listCoreGames()
        val apWorlds = apWorldRepository.findByRoomId(roomId).asFlow().toList()
        val apWorldByGame = apWorlds
            .filter { it.gameName.isNotBlank() }
            .associateBy { it.gameName }
        // Archipelago's loader uses the apworld's class at generation time when
        // a game is provided by both a core world and an uploaded apworld, so
        // swap the core entry in place when an apworld shadows it.
        val merged = coreGames.map { core ->
            apWorldByGame[core.name]
                ?.let { GameInfo(core.name, apworldFileName = it.fileName) }
                ?: core
        }.toMutableList()
        val coreNames = coreGames.map { it.name }.toSet()
        for (apWorld in apWorlds) {
            if (apWorld.gameName.isBlank()) continue
            if (apWorld.gameName !in coreNames) {
                merged.add(GameInfo(apWorld.gameName, apworldFileName = apWorld.fileName))
            }
        }
        return merged.sortedBy { it.name.lowercase() }
    }

    suspend fun getEntry(entryId: Long): Entry? = entryRepository.findById(entryId).awaitSingleOrNull()

    suspend fun getEntryForDownload(entryId: Long, roomId: Long, userId: Long): Entry {
        val entry = entryRepository.findById(entryId).awaitSingleOrNull()
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Entry not found")
        if (entry.roomId != roomId) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Entry does not belong to this room")
        }
        val room = roomRepository.findById(roomId).awaitSingle()
        if (!discordService.isMemberOfGuild(userId, room.guildId)) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied to room")
        }
        return entry
    }


    fun getApWorldsForRoom(roomId: Long, userId: Long): Flow<ApWorldInfo> = channelFlow {
        val room = roomRepository.findById(roomId).awaitSingleOrNull()
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Room not found")
        if (!discordService.isMemberOfGuild(userId, room.guildId)) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied to room")
        }
        apWorldRepository.findByRoomId(roomId)
            .asFlow()
            .collect { apWorld ->
                launch {
                    if (apWorld.id == null) error("ApWorld ID is null")
                    send(ApWorldInfo(apWorld.id, apWorld.fileName, discordService.getUserInfo(apWorld.userId)))
                }
            }
    }

    suspend fun getApWorld(apWorldId: Long): ApWorld? = apWorldRepository.findById(apWorldId).awaitSingleOrNull()

    suspend fun getPatchForDownload(patchId: Long, roomId: Long, userId: Long): EntryPatchFile {
        val patch = entryPatchFileRepository.findById(patchId).awaitSingleOrNull()
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Patch file not found")
        val entry = entryRepository.findById(patch.entryId).awaitSingleOrNull()
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Patch file not found")
        if (entry.roomId != roomId) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Patch does not belong to this room")
        }
        val room = roomRepository.findById(roomId).awaitSingle()
        if (!discordService.isMemberOfGuild(userId, room.guildId)) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied to room")
        }
        return patch
    }

    suspend fun getApWorldForDownload(apWorldId: Long, roomId: Long, userId: Long): ApWorld {
        val apWorld = apWorldRepository.findById(apWorldId).awaitSingleOrNull()
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "APWorld not found")
        if (apWorld.roomId != roomId) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "APWorld does not belong to this room")
        }
        val room = roomRepository.findById(roomId).awaitSingle()
        if (!discordService.isMemberOfGuild(userId, room.guildId)) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied to room")
        }
        return apWorld
    }

    @Transactional
    suspend fun deleteApWorld(apWorldId: Long, roomId: Long, userId: Long) {
        val apWorld = apWorldRepository.findById(apWorldId).awaitSingleOrNull()
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "APWorld not found")
        if (apWorld.roomId != roomId) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "APWorld does not belong to this room")
        }
        val room = roomRepository.findById(apWorld.roomId).awaitSingle()
        val isAdmin = discordService.isAdminOfGuild(userId, room.guildId)

        if (apWorld.userId != userId && !isAdmin) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Cannot delete another user's APWorld")
        }

        if (room.generatedGameFilePath != null) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Cannot delete APWorlds after the game has been generated")
        }

        apWorldRepository.deleteById(apWorldId).awaitSingleOrNull()
    }

    suspend fun generateGame(roomId: Long, userId: Long) {
        val (room, entries) = validateAndFetchRoomDetailsForGeneration(roomId, userId)
        val yamlFiles = entries.associate { it.name to uploadsService.getFile(it.yamlFilePath) }

        val apWorlds = apWorldRepository.findByRoomId(roomId).asFlow().toList()
        val apWorldFiles = apWorlds.associate { it.fileName to uploadsService.getFile(it.filePath) }

        // Lock the room immediately so entry/APWorld changes are blocked during generation.
        val lockedRoom = try {
            roomRepository.save(room.copy(generatedGameFilePath = Room.GENERATING_SENTINEL)).awaitSingle()
        } catch (_: OptimisticLockingFailureException) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Room was modified concurrently, please try again")
        }

        val generatedGame = try {
            archipelagoGeneratorService.generate(yamlFiles, apWorldFiles)
        } catch (e: Exception) {
            runCatching {
                roomRepository.save(lockedRoom.copy(generatedGameFilePath = null, walkthroughFilePath = null))
                    .awaitSingle()
            }
            throw e
        }

        val gameFilePath = uploadsService.saveFile(generatedGame.archipelagoBytes, "${room.name}.archipelago")
        val walkthroughFilePath = uploadsService.saveFile(generatedGame.walkthroughBytes, "${room.name}_Spoiler.txt")
        val savedRoom = try {
            roomRepository.save(
                lockedRoom.copy(generatedGameFilePath = gameFilePath, walkthroughFilePath = walkthroughFilePath)
            ).awaitSingle()
        } catch (_: OptimisticLockingFailureException) {
            uploadsService.deleteFile(gameFilePath)
            uploadsService.deleteFile(walkthroughFilePath)
            runCatching {
                roomRepository.save(lockedRoom.copy(generatedGameFilePath = null, walkthroughFilePath = null))
                    .awaitSingle()
            }
            throw ResponseStatusException(HttpStatus.CONFLICT, "Room was modified concurrently, please try again")
        }

        // Persist per-slot patch files once the game is committed. Entries can no longer be
        // mutated (generatedGameFilePath is set), so doing this last keeps the rollback above
        // simple. A failure here propagates rather than silently dropping a patch.
        persistPatchFiles(entries, generatedGame.patchFiles)

        val savedRoomId = savedRoom.id ?: error("Room ID is null after save")
        try {
            multiServerManager.startServer(savedRoomId)
        } catch (e: Exception) {
            if (e is CancellationException) {
                currentCoroutineContext().ensureActive()
            }
            logger.error("Failed to auto-start server for room {} after generation", savedRoomId, e)
        }
    }

    /**
     * Saves each patch file extracted from a generated/uploaded game and records it against the
     * owning slot. Failures propagate: it is better to surface an error than to silently lose a
     * patch file.
     */
    private suspend fun persistPatchFiles(entries: List<Entry>, patchFiles: Map<String, ByteArray>) {
        if (patchFiles.isEmpty()) return
        val byEntryId = matchPatchesToEntries(entries, patchFiles)
        for ((entryId, patches) in byEntryId) {
            for ((fileName, bytes) in patches) {
                val path = uploadsService.saveFile(bytes, fileName)
                entryPatchFileRepository.save(
                    EntryPatchFile(entryId = entryId, fileName = fileName, filePath = path),
                ).awaitSingle()
            }
        }
    }

    private suspend fun validateAndFetchRoomDetailsForGeneration(
        roomId: Long,
        userId: Long
    ): Pair<Room, List<Entry>> {
        val room = roomRepository.findById(roomId).awaitSingleOrNull()
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Room not found")
        if (!discordService.isAdminOfGuild(userId, room.guildId)) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Not an admin of this guild")
        }
        if (room.generatedGameFilePath != null) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Game has already been generated for this room")
        }

        val entries = entryRepository.findByRoomId(roomId).asFlow().toList()
        if (entries.isEmpty()) {
            throw ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Cannot generate a game with no entries")
        }
        return Pair(room, entries)
    }

    @Transactional
    suspend fun uploadGame(roomId: Long, userId: Long, gameBytes: ByteArray, filename: String) {
        val (room, entries) = validateAndFetchRoomDetailsForGeneration(roomId, userId)

        val archipelagoBytes: ByteArray?
        val walkthroughBytes: ByteArray?
        val patchFiles: Map<String, ByteArray>
        when {
            filename.endsWith(".archipelago") -> {
                archipelagoBytes = gameBytes
                walkthroughBytes = null
                patchFiles = emptyMap()
            }
            filename.endsWith(".zip") -> {
                val extracted = extractFilesFromZip(gameBytes)
                if (extracted.archipelagoBytes == null) throw ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "ZIP file does not contain a .archipelago file",
                )
                archipelagoBytes = extracted.archipelagoBytes
                walkthroughBytes = extracted.walkthroughBytes
                patchFiles = extracted.patchFiles
            }
            else -> throw ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "File must be a .archipelago file or a .zip containing one",
            )
        }

        val gameFilePath = uploadsService.saveFile(archipelagoBytes, "${room.name}.archipelago")
        val walkthroughFilePath = walkthroughBytes?.let {
            uploadsService.saveFile(it, "${room.name}_Spoiler.txt")
        }
        val savedRoom = try {
            roomRepository.save(
                room.copy(generatedGameFilePath = gameFilePath, walkthroughFilePath = walkthroughFilePath)
            ).awaitSingle()
        } catch (_: OptimisticLockingFailureException) {
            uploadsService.deleteFile(gameFilePath)
            walkthroughFilePath?.let { uploadsService.deleteFile(it) }
            throw ResponseStatusException(HttpStatus.CONFLICT, "Room was modified concurrently, please try again")
        }

        persistPatchFiles(entries, patchFiles)

        val savedRoomId = savedRoom.id ?: error("Room ID is null after save")
        try {
            multiServerManager.startServer(savedRoomId)
        } catch (e: Exception) {
            if (e is CancellationException) {
                currentCoroutineContext().ensureActive()
            }
            logger.error("Failed to auto-start server for room {} after upload", savedRoomId, e)
        }
    }

    // Callers stop the room's server (RoomController) before invoking this, so the
    // server is confirmed dead before the save state is cleared (a late autosave
    // can't resurrect it) and the shutdown wait stays out of this transaction.
    @Transactional
    suspend fun deleteGeneratedGame(roomId: Long, userId: Long) {
        val room = roomRepository.findById(roomId).awaitSingleOrNull()
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Room not found")
        if (!discordService.isAdminOfGuild(userId, room.guildId)) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Not an admin of this guild")
        }
        if (room.isGenerating) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Game generation is in progress")
        }
        val filePath = room.generatedGameFilePath
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "No generated game found for this room")

        roomRepository.save(
            room.copy(generatedGameFilePath = null, walkthroughFilePath = null)
        ).awaitSingle()
        saveDataService.clear(roomId)
        runCatching { uploadsService.deleteFile(filePath) }.onFailure {
            if (it is CancellationException) {
                currentCoroutineContext().ensureActive()
            }
        }
        room.walkthroughFilePath?.let { runCatching { uploadsService.deleteFile(it) } }

        // Remove the per-slot patch files and their records too, so submissions reopen cleanly.
        val entries = entryRepository.findByRoomId(roomId).asFlow().toList()
        for (entry in entries) {
            val entryId = entry.id ?: continue
            entryPatchFileRepository.findByEntryId(entryId).asFlow().collect { patch ->
                runCatching { uploadsService.deleteFile(patch.filePath) }.onFailure {
                    if (it is CancellationException) {
                        currentCoroutineContext().ensureActive()
                    }
                }
                patch.id?.let { entryPatchFileRepository.deleteById(it).awaitSingleOrNull() }
            }
        }
    }

    suspend fun getGeneratedGameBytes(roomId: Long): ByteArray? {
        val room = roomRepository.findById(roomId).awaitSingleOrNull() ?: return null
        val path = room.generatedGameFilePath?.takeUnless { it == Room.GENERATING_SENTINEL } ?: return null
        return if (uploadsService.fileExists(path)) uploadsService.getFile(path) else null
    }

    suspend fun getGeneratedGameForDownload(roomId: Long, userId: Long): Room {
        val room = roomRepository.findById(roomId).awaitSingleOrNull()
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Room not found")
        if (!discordService.isMemberOfGuild(userId, room.guildId)) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied to room")
        }
        if (room.isGenerating) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Game generation is in progress")
        }
        if (room.generatedGameFilePath == null) {
            throw ResponseStatusException(HttpStatus.NOT_FOUND, "No generated game found for this room")
        }
        return room
    }

    suspend fun getWalkthroughForDownload(roomId: Long, userId: Long): Room {
        val room = roomRepository.findById(roomId).awaitSingleOrNull()
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Room not found")
        if (!discordService.isAdminOfGuild(userId, room.guildId)) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied to room")
        }
        if (room.walkthroughFilePath == null) {
            throw ResponseStatusException(HttpStatus.NOT_FOUND, "No walkthrough found for this room")
        }
        return room
    }

    suspend fun startServer(roomId: Long, userId: Long) {
        val room = roomRepository.findById(roomId).awaitSingleOrNull()
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Room not found")
        if (!discordService.isAdminOfGuild(userId, room.guildId)) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Not an admin of this guild")
        }
        if (!room.isGenerated) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "No generated game to start a server for")
        }
        multiServerManager.startServer(roomId)
    }

    suspend fun stopServer(roomId: Long, userId: Long) {
        val room = roomRepository.findById(roomId).awaitSingleOrNull()
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Room not found")
        if (!discordService.isAdminOfGuild(userId, room.guildId)) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Not an admin of this guild")
        }
        multiServerManager.stopServer(roomId)
    }

    fun isServerRunning(roomId: Long): Boolean = multiServerManager.isRunning(roomId)

    suspend fun getRoomForPreview(roomId: Long): RoomPreview {
        val room = roomRepository.findById(roomId).awaitSingleOrNull()
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)
        val entries = entryRepository.findByRoomId(roomId).asFlow().toList()
        val games = entries.map { it.game }.distinct().sorted()
        return RoomPreview(room.name, entries.size, games)
    }
}

data class RoomPreview(val name: String, val entryCount: Int, val games: List<String>)
data class ApWorldFile(val fileName: String, val filePath: String, val gameName: String)
data class EntryInfo(
    val id: Long,
    val name: String,
    val game: String,
    val user: UserInfo,
    val locationCount: Int,
    val patches: List<PatchFileInfo> = emptyList(),
)
data class PatchFileInfo(val id: Long, val fileName: String)
data class ApWorldInfo(val id: Long, val fileName: String, val user: UserInfo)
data class RoomWithEntries(
    val room: Room,
    val entries: Flow<EntryInfo>,
    val isAdmin: Boolean,
    val roomGames: List<GameInfo>,
)
