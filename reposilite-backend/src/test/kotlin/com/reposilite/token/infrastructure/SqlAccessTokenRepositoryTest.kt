/*
 * Copyright (c) 2020-2026 dzikoysk
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.reposilite.token.infrastructure

import com.reposilite.DatabaseMigrations.MIGRATION_004
import com.reposilite.configuration.local.infrastructure.DatabaseConnectionFactory
import com.reposilite.journalist.backend.InMemoryLogger
import com.reposilite.token.AccessToken
import com.reposilite.token.AccessTokenPermission.MANAGER
import com.reposilite.token.AccessTokenRepository
import com.reposilite.token.AccessTokenType.PERSISTENT
import com.reposilite.token.AccessTokenType.TEMPORARY
import com.reposilite.token.Route
import com.reposilite.token.RoutePermission.READ
import com.reposilite.token.RoutePermission.WRITE
import com.reposilite.token.api.AccessTokenLifecycleEvent
import com.reposilite.token.api.CreateAccessTokenRequest
import com.reposilite.token.api.SecretType.ENCRYPTED
import com.reposilite.token.api.UpdateAccessTokenRequest
import com.reposilite.token.application.AccessTokenComponents
import com.reposilite.user.UserId
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import panda.std.ResultAssertions.assertError
import panda.std.ResultAssertions.assertOk
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

internal class SqlAccessTokenRepositoryTest {

    private val journalist = InMemoryLogger()

    @TempDir
    lateinit var workingDirectory: Path

    @ParameterizedTest
    @ValueSource(strings = ["sqlite --temporary", "h2 --temporary"])
    fun `should reject owned tokens without storing them as standalone tokens`(databaseConfiguration: String) {
        DatabaseConnectionFactory.createConnection(workingDirectory, databaseConfiguration, 1).use {
            val repository = SqlAccessTokenRepository(it.database, journalist, emptyArray())

            // given: a token with an owner
            val token = AccessToken(name = "owned", owner = UserId(UUID.randomUUID()))

            // when: the SQL repository tries to save it
            val result = repository.saveToken(token)

            // then: no standalone token is stored
            assertThat(assertError(result).status).isEqualTo(400)
            assertThat(repository.findAccessTokenByName(token.name)).isNull()
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["sqlite --temporary", "h2 --temporary"])
    fun `deleting an access token removes its permissions and routes on all targets`(databaseConfiguration: String) {
        val connection = DatabaseConnectionFactory.createConnection(workingDirectory, databaseConfiguration, 1)

        connection.use {
            val repository = SqlAccessTokenRepository(it.database, journalist, emptyArray())

            val token = assertOk(repository.saveToken(AccessToken(name = "test", encryptedSecret = "secret")))
            assertOk(repository.addPermission(token.identifier, MANAGER))
            assertOk(repository.addRoute(token.identifier, Route("/private", READ)))

            // given: the dependent rows are persisted
            assertThat(countPermissions(it.database)).isEqualTo(1)
            assertThat(countRoutes(it.database)).isEqualTo(1)

            // when: the token is deleted
            repository.deleteAccessToken(token.identifier)

            // then: the dependent rows are removed alongside it (foreign key cascade)
            assertThat(countPermissions(it.database)).isZero()
            assertThat(countRoutes(it.database)).isZero()
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["sqlite --temporary", "h2 --temporary"])
    fun `persists and reads back the token expiration`(databaseConfiguration: String) {
        val connection = DatabaseConnectionFactory.createConnection(workingDirectory, databaseConfiguration, 1)

        connection.use {
            val repository = SqlAccessTokenRepository(it.database, journalist, emptyArray())
            val expiresAt = Instant.now().plusSeconds(3600).truncatedTo(ChronoUnit.SECONDS)

            // when: a persistent token with an expiration is saved
            val saved = assertOk(repository.saveToken(AccessToken(name = "expiring", encryptedSecret = "secret", expiresAt = expiresAt)))

            // then: the expiration survives a round-trip through the database
            assertThat(repository.findAccessTokenByName("expiring")?.expiresAt).isEqualTo(expiresAt)
            assertThat(repository.findAccessTokenById(saved.identifier)?.expiresAt).isEqualTo(expiresAt)
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["sqlite --temporary", "h2 --temporary"])
    fun `renaming a token preserves its identifier`(databaseConfiguration: String) {
        DatabaseConnectionFactory.createConnection(workingDirectory, databaseConfiguration, 1).use {
            val repository = SqlAccessTokenRepository(it.database, journalist, emptyArray())
            // given: a persistent token
            val token = assertOk(repository.saveToken(AccessToken(name = "original")))

            // when: the token is saved under a new name
            val renamed = assertOk(repository.saveToken(token.copy(name = "renamed")))

            // then: the new name resolves to the same token
            assertThat(renamed.identifier).isEqualTo(token.identifier)
            assertThat(repository.findAccessTokenByName("original")).isNull()
            assertThat(repository.findAccessTokenByName("renamed")).isEqualTo(renamed)
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["sqlite --temporary", "h2 --temporary"])
    fun `should report a missing token when saving a stale update`(databaseConfiguration: String) {
        DatabaseConnectionFactory.createConnection(workingDirectory, databaseConfiguration, 1).use {
            val repository = SqlAccessTokenRepository(it.database, journalist, emptyArray())

            // given: a deleted persistent token
            val token = assertOk(repository.saveToken(AccessToken(name = "removed")))
            repository.deleteAccessToken(token.identifier)

            // when: stale metadata and grant updates are attempted
            val result = repository.saveToken(token)
            val id = token.identifier
            val route = Route("/private", READ)
            val grants = repository.updateToken(id, UpdateAccessTokenRequest(
                permissions = setOf(MANAGER),
                routes = setOf(CreateAccessTokenRequest.Route(route.path, setOf(READ)))
            ))
            val permission = repository.addPermission(id, MANAGER)
            val added = repository.addRoute(id, route)
            val removedPermission = repository.deletePermission(id, MANAGER)
            val removedRoute = repository.deleteRoute(id, route)
            val removedPath = repository.deleteRoutesByPath(id, route.path)

            // then: neither write can recreate the token or its grants
            assertThat(assertError(result).status).isEqualTo(404)
            assertThat(assertError(grants).status).isEqualTo(404)
            assertThat(assertError(permission).status).isEqualTo(404)
            assertThat(assertError(added).status).isEqualTo(404)
            assertThat(assertError(removedPermission).status).isEqualTo(404)
            assertThat(assertError(removedRoute).status).isEqualTo(404)
            assertThat(assertError(removedPath).status).isEqualTo(404)
            assertThat(repository.findAccessTokenPermissionsById(token.identifier)).isEmpty()
            assertThat(repository.findAccessTokenRoutesById(token.identifier)).isEmpty()
            assertThat(repository.findAccessTokenById(token.identifier)).isNull()
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["sqlite --temporary", "h2 --temporary"])
    fun `should remove individual grants without deleting the token`(databaseConfiguration: String) {
        DatabaseConnectionFactory.createConnection(workingDirectory, databaseConfiguration, 1).use {
            // given: a token with a permission and two routes
            val repository = SqlAccessTokenRepository(it.database, journalist, emptyArray())
            val token = assertOk(repository.saveToken(AccessToken(name = "ci")))
            val id = token.identifier
            val permission = assertOk(repository.addPermission(id, MANAGER))
            val route = assertOk(repository.addRoute(id, Route("/private", READ)))
            val other = assertOk(repository.addRoute(id, Route("/other", READ)))

            // when: the grants are removed individually and by path
            assertOk(repository.deletePermission(id, permission))
            assertOk(repository.deleteRoute(id, route))
            assertThat(repository.findAccessTokenRoutesById(id)).containsExactly(other)
            assertOk(repository.deleteRoutesByPath(id, other.path))
            assertOk(repository.deleteRoutesByPath(id, other.path))

            // then: only the token remains
            assertThat(repository.findAccessTokenById(id)).isEqualTo(token)
            assertThat(repository.findAccessTokenPermissionsById(id)).isEmpty()
            assertThat(repository.findAccessTokenRoutesById(id)).isEmpty()
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["sqlite --temporary", "h2 --temporary"])
    fun `should enforce the same route limit for individual and bulk writes`(databaseConfiguration: String) {
        DatabaseConnectionFactory.createConnection(workingDirectory, databaseConfiguration, 1).use { connection ->
            val sql = SqlAccessTokenRepository(connection.database, journalist, emptyArray())
            for (repository in listOf(sql, InMemoryAccessTokenRepository())) {
                // given: a token with a route at the storage limit
                val route = Route("x".repeat(1024), READ)
                val token = assertOk(repository.saveToken(AccessToken(name = "ci"), routes = setOf(route)))
                val invalid = route.copy(path = route.path + "x")

                // when: each write attempts to add an oversized route
                val save = repository.saveToken(token.copy(description = "changed"), routes = setOf(invalid))
                val update = repository.updateToken(token.identifier, UpdateAccessTokenRequest(
                    permissions = setOf(MANAGER),
                    routes = setOf(CreateAccessTokenRequest.Route(invalid.path, setOf(READ)))
                ))
                val add = repository.addRoute(token.identifier, invalid)

                // then: the original token and grants are unchanged
                assertThat(assertError(save).status).isEqualTo(400)
                assertThat(assertError(update).status).isEqualTo(400)
                assertThat(assertError(add).status).isEqualTo(400)
                assertThat(repository.findAccessTokenById(token.identifier)).isEqualTo(token)
                assertThat(repository.findAccessTokenPermissionsById(token.identifier)).isEmpty()
                assertThat(repository.findAccessTokenRoutesById(token.identifier)).containsExactly(route)
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["sqlite --temporary", "h2 --temporary"])
    fun `should update metadata and grants together without changing the secret or expiry`(databaseConfiguration: String) {
        DatabaseConnectionFactory.createConnection(workingDirectory, databaseConfiguration, 1).use { connection ->
            val sql = SqlAccessTokenRepository(connection.database, journalist, emptyArray())
            for (repository in listOf(sql, InMemoryAccessTokenRepository(type = PERSISTENT))) {
                // given: an expiring token
                val expiry = Instant.now().plusSeconds(3600).truncatedTo(ChronoUnit.SECONDS)
                val token = assertOk(repository.saveToken(AccessToken(name = "ci", encryptedSecret = "original", expiresAt = expiry)))
                val date = LocalDate.of(2024, 1, 1)

                // when: a single update changes metadata and grants
                val request = UpdateAccessTokenRequest(name = "renamed", createdAt = date, permissions = setOf(MANAGER))
                val updated = assertOk(repository.updateToken(token.identifier, request))

                // then: the stored token retains all omitted fields
                assertThat(updated).isEqualTo(token.copy(name = "renamed", createdAt = date))
                assertThat(repository.findAccessTokenByName("renamed")).isEqualTo(updated)
                assertThat(repository.findAccessTokenPermissionsById(token.identifier)).containsExactly(MANAGER)
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["sqlite --temporary", "h2 --temporary"])
    fun `should keep independent changes when renaming and rotating a token`(databaseConfiguration: String) {
        DatabaseConnectionFactory.createConnection(workingDirectory, databaseConfiguration, 1).use { connection ->
            val sql = SqlAccessTokenRepository(connection.database, journalist, emptyArray())
            for (storage in listOf(sql, InMemoryAccessTokenRepository(type = PERSISTENT))) {
                // given: a stale snapshot and a more recent description
                val token = assertOk(storage.saveToken(AccessToken(name = "ci", encryptedSecret = "original")))
                val facade = AccessTokenComponents(journalist, connection.database).accessTokenFacade(persistentRepository = storage)
                assertOk(storage.updateToken(token.identifier, UpdateAccessTokenRequest(description = "changed")))

                // when: a rename and a rotation use the earlier identifier
                assertOk(facade.renameToken(token.identifier, "new"))
                assertOk(facade.regenerateAccessToken(token.toDto(), "rotated", ENCRYPTED))

                // then: only the requested fields change
                assertThat(storage.findAccessTokenById(token.identifier))
                    .isEqualTo(token.copy(name = "new", description = "changed", encryptedSecret = "rotated"))
            }
        }
    }

    @Test
    fun `should preserve a secret rotated between lookup and metadata update`() {
        DatabaseConnectionFactory.createConnection(workingDirectory, "h2 --temporary", 1).use { connection ->
            val sql = SqlAccessTokenRepository(connection.database, journalist, emptyArray())
            for (storage in listOf(sql, InMemoryAccessTokenRepository(type = PERSISTENT))) {
                // given: another writer rotates the secret immediately after the lookup
                val expiry = Instant.now().plusSeconds(3600).truncatedTo(ChronoUnit.SECONDS)
                val token = assertOk(storage.saveToken(AccessToken(name = "ci", encryptedSecret = "original", expiresAt = expiry)))
                val repository = object : AccessTokenRepository by storage {
                    override fun findAccessTokenByName(name: String): AccessToken? =
                        storage.findAccessTokenByName(name)?.also {
                            assertOk(storage.saveToken(it.copy(encryptedSecret = "rotated")))
                        }
                }
                val facade = AccessTokenComponents(journalist, connection.database)
                    .accessTokenFacade(persistentRepository = repository)

                // when: the caller edits the description and permissions and clears the expiry
                val request = UpdateAccessTokenRequest(description = "changed", permissions = setOf(MANAGER), updateExpiresAt = true)
                assertOk(facade.updateAccessToken(token.name, request))

                // then: the update keeps the latest credential
                val updated = storage.findAccessTokenById(token.identifier)
                assertThat(updated).isEqualTo(token.copy(encryptedSecret = "rotated", description = "changed", expiresAt = null))
                assertThat(storage.findAccessTokenPermissionsById(token.identifier)).containsExactly(MANAGER)
            }
        }
    }

    @Test
    fun `should keep the persistent token when removal fails during a type change`() {
        DatabaseConnectionFactory.createConnection(workingDirectory, "sqlite --temporary", 1).use { connection ->
            // given: a persistent token that cannot be removed
            val repository = SqlAccessTokenRepository(connection.database, journalist, emptyArray())
            val facade = AccessTokenComponents(journalist, connection.database).accessTokenFacade(persistentRepository = repository)
            val token = assertOk(repository.saveToken(AccessToken(name = "ci")))
            transaction(connection.database) {
                exec("CREATE TRIGGER reject_delete BEFORE DELETE ON access_token BEGIN SELECT RAISE(ABORT, 'Delete failed'); END")
            }

            // when: a temporary token attempts to replace it
            val result = facade.saveToken(CreateAccessTokenRequest(TEMPORARY, token.name))

            // then: only the original credential remains
            assertThat(assertError(result).status).isEqualTo(500)
            assertThat(facade.getAccessTokens()).containsExactly(token.toDto())
        }
    }

    @Test
    fun `should roll back token and grant changes when a route insert fails`() {
        DatabaseConnectionFactory.createConnection(workingDirectory, "h2 --temporary", 1).use { connection ->
            // given: a persistent token and a database that rejects the replacement route
            val repository = SqlAccessTokenRepository(connection.database, journalist, emptyArray())
            val facade = AccessTokenComponents(journalist, connection.database).accessTokenFacade(persistentRepository = repository)
            val route = Route("/original", READ)
            val original = assertOk(repository.saveToken(AccessToken(name = "ci", encryptedSecret = "original"), setOf(MANAGER), setOf(route)))
            transaction(connection.database) {
                exec("ALTER TABLE permission_route ADD CONSTRAINT reject_new_route CHECK (route <> '/new' AND permission <> 'route:write')")
            }
            val events = mutableListOf<AccessTokenLifecycleEvent>()
            facade.lifecycleEvents.registerEvent<AccessTokenLifecycleEvent> { events.add(it) }
            val routes = setOf(CreateAccessTokenRequest.Route("/new", setOf(READ)))

            // when: direct and compound writes fail during the route insert
            val replaced = facade.replaceRoute(original.identifier, route.path, setOf(READ, WRITE))
            val added = facade.addRoute(original.identifier, Route("/new", READ))
            val save = facade.saveToken(CreateAccessTokenRequest(original.identifier.type, original.name, routes = routes))
            val update = facade.updateAccessToken(original.name, UpdateAccessTokenRequest(name = "renamed", description = "new", routes = routes))

            // then: no operation commits or publishes a partial change
            assertThat(assertError(replaced).status).isEqualTo(500)
            assertThat(assertError(added).status).isEqualTo(500)
            assertThat(assertError(save).status).isEqualTo(500)
            assertThat(assertError(update).status).isEqualTo(500)
            assertThat(repository.findAccessTokenById(original.identifier)).isEqualTo(original)
            assertThat(facade.getPermissions(original.identifier)).containsExactly(MANAGER)
            assertThat(facade.getRoutes(original.identifier)).containsExactly(route)
            assertThat(events).isEmpty()
        }
    }

    @Test
    fun `migration 004 removes orphaned permissions and routes`() {
        // given: a SQLite database without foreign key enforcement (the legacy state that leaked rows)
        val databaseFile = workingDirectory.resolve("orphans.db").toAbsolutePath()
        val database = Database.connect("jdbc:sqlite:$databaseFile", driver = "org.sqlite.JDBC")

        val repository = SqlAccessTokenRepository(database, journalist, emptyArray())
        val token = assertOk(repository.saveToken(AccessToken(name = "valid", encryptedSecret = "secret")))
        assertOk(repository.addPermission(token.identifier, MANAGER))
        assertOk(repository.addRoute(token.identifier, Route("/valid", READ)))

        // and: permissions and routes pointing at a token that no longer exists
        transaction(database) {
            val ghost = EntityID(token.identifier.value + 1000, AccessTokenTable)
            PermissionToAccessTokenTable.insert {
                it[accessTokenId] = ghost
                it[permission] = MANAGER.identifier
            }
            PermissionToRouteTable.insert {
                it[accessTokenId] = ghost
                it[routeId] = UUID.nameUUIDFromBytes("/ghost".toByteArray())
                it[route] = "/ghost"
                it[permission] = READ.identifier
            }
        }
        assertThat(countPermissions(database)).isEqualTo(2)
        assertThat(countRoutes(database)).isEqualTo(2)

        // when: migration 004 runs
        SqlAccessTokenRepository(database, journalist, arrayOf(MIGRATION_004))

        // then: only the rows of the existing token remain
        assertThat(countPermissions(database)).isEqualTo(1)
        assertThat(countRoutes(database)).isEqualTo(1)
        assertThat(repository.findAccessTokenPermissionsById(token.identifier)).containsExactly(MANAGER)
        assertThat(repository.findAccessTokenRoutesById(token.identifier)).containsExactly(Route("/valid", READ))
    }

    private fun countPermissions(database: Database): Long =
        transaction(database) { PermissionToAccessTokenTable.selectAll().count() }

    private fun countRoutes(database: Database): Long =
        transaction(database) { PermissionToRouteTable.selectAll().count() }

}
