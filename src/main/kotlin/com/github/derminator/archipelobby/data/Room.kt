package com.github.derminator.archipelobby.data

import org.springframework.data.annotation.Id
import org.springframework.data.annotation.Version
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.reactive.ReactiveCrudRepository
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono

@Table("ROOMS")
data class Room(
    @Id val id: Long? = null,
    val guildId: Long,
    val name: String,
    val generatedGameFilePath: String? = null,
    val walkthroughFilePath: String? = null,
    @Version val version: Long? = null,
    val publicId: String? = null,
    val legacyUrlId: Long? = null,
) {
    companion object {
        const val GENERATING_SENTINEL = "__generating__"
    }
    val isGenerating: Boolean get() = generatedGameFilePath == GENERATING_SENTINEL
    val isGenerated: Boolean get() = generatedGameFilePath != null && !isGenerating
    val urlId: String get() = publicId ?: id?.toString() ?: error("Room has no ID")
}

@Table("ENTRIES")
data class Entry(
    @Id val id: Long? = null,
    val roomId: Long,
    val userId: Long,
    val name: String,
    val game: String,
    val yamlFilePath: String,
    val locationCount: Int = 0,
)

interface RoomRepository : ReactiveCrudRepository<Room, Long> {
    fun findByGuildId(guildId: Long): Flux<Room>
    fun findByPublicId(publicId: String): Mono<Room>
    fun findByLegacyUrlId(legacyUrlId: Long): Mono<Room>
    fun existsByGuildIdAndName(guildId: Long, name: String): Mono<Boolean>
    fun findByGeneratedGameFilePathIsNotNull(): Flux<Room>
}

interface EntryRepository : ReactiveCrudRepository<Entry, Long> {
    fun findByRoomId(roomId: Long): Flux<Entry>
    fun findByUserId(userId: Long): Flux<Entry>
    fun countByRoomIdAndUserId(roomId: Long, userId: Long): Mono<Long>
    fun existsByRoomIdAndName(roomId: Long, name: String): Mono<Boolean>
}

@Table("ENTRY_PATCH_FILES")
data class EntryPatchFile(
    @Id val id: Long? = null,
    val entryId: Long,
    val fileName: String,
    val filePath: String,
)

interface EntryPatchFileRepository : ReactiveCrudRepository<EntryPatchFile, Long> {
    fun findByEntryId(entryId: Long): Flux<EntryPatchFile>
}

@Table("APWORLDS")
data class ApWorld(
    @Id val id: Long? = null,
    val roomId: Long,
    val userId: Long,
    val fileName: String,
    val filePath: String,
    val gameName: String,
)

interface ApWorldRepository : ReactiveCrudRepository<ApWorld, Long> {
    fun findByRoomId(roomId: Long): Flux<ApWorld>
    fun existsByRoomIdAndFileName(roomId: Long, fileName: String): Mono<Boolean>
    fun findByRoomIdAndGameName(roomId: Long, gameName: String): Mono<ApWorld>
}
