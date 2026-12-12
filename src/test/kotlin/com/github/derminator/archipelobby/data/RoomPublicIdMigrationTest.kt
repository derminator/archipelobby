package com.github.derminator.archipelobby.data

import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.util.*
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class RoomPublicIdMigrationTest {
    @Test
    fun `migration assigns UUIDs and legacy aliases without changing existing UUIDs`() {
        val databaseName = "room_public_ids_${UUID.randomUUID().toString().replace("-", "")}"
        val dataSource = DriverManagerDataSource(
            "jdbc:h2:mem:$databaseName;DB_CLOSE_DELAY=-1",
            "sa",
            "",
        )

        Flyway.configure()
            .dataSource(dataSource)
            .target("12")
            .load()
            .migrate()

        val existingPublicId = "550e8400-e29b-41d4-a716-446655440000"
        dataSource.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate("INSERT INTO ROOMS (id, guild_id, name) VALUES (42, 1, 'Legacy room')")
                statement.executeUpdate(
                    "INSERT INTO ROOMS (id, guild_id, name, public_id) " +
                            "VALUES (43, 1, 'UUID room', '$existingPublicId')",
                )
            }
        }

        Flyway.configure()
            .dataSource(dataSource)
            .load()
            .migrate()

        dataSource.connection.use { connection ->
            connection.prepareStatement(
                "SELECT public_id, legacy_url_id FROM ROOMS WHERE id = ?",
            ).use { statement ->
                statement.setLong(1, 42L)
                statement.executeQuery().use { result ->
                    assertEquals(true, result.next())
                    assertNotNull(UUID.fromString(result.getString("public_id")))
                    assertEquals(42L, result.getLong("legacy_url_id"))
                }
            }
            connection.prepareStatement(
                "SELECT public_id, legacy_url_id FROM ROOMS WHERE id = ?",
            ).use { statement ->
                statement.setLong(1, 43L)
                statement.executeQuery().use { result ->
                    assertEquals(true, result.next())
                    assertEquals(existingPublicId, result.getString("public_id"))
                    assertEquals(43L, result.getLong("legacy_url_id"))
                }
            }
        }
    }
}
