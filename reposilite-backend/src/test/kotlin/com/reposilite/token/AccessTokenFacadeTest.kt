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

package com.reposilite.token

import com.reposilite.token.AccessTokenType.PERSISTENT
import com.reposilite.token.RoutePermission.READ
import com.reposilite.token.api.AccessTokenDetails
import com.reposilite.token.api.AccessTokenDto
import com.reposilite.token.api.AccessTokenLifecycleEvent
import com.reposilite.token.api.AccessTokenLifecycleEvent.Kind.CREATED
import com.reposilite.token.api.AccessTokenLifecycleEvent.Kind.REMOVED
import com.reposilite.token.api.AccessTokenLifecycleEvent.Kind.UPDATED
import com.reposilite.token.api.CreateAccessTokenRequest
import com.reposilite.token.api.UpdateAccessTokenRequest
import com.reposilite.token.application.AccessTokenComponents
import com.reposilite.token.infrastructure.InMemoryAccessTokenRepository
import com.reposilite.token.specification.AccessTokenSpecification
import com.reposilite.user.UserId
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import panda.std.ResultAssertions.assertError
import panda.std.ResultAssertions.assertOk
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

internal class AccessTokenFacadeTest : AccessTokenSpecification() {

    @Test
    fun `should publish a persistent token when the temporary token disappears during save`() {
        // given: the temporary token is removed after lookup
        val storage = InMemoryAccessTokenRepository()
        val token = assertOk(storage.saveToken(AccessToken(name = "ci")))
        val temporary = object : AccessTokenRepository by storage {
            override fun findAccessTokenByName(name: String): AccessToken? =
                storage.findAccessTokenByName(name)?.also { assertOk(storage.deleteAccessToken(it.identifier)) }
        }
        val facade = AccessTokenComponents(logger, database = null).accessTokenFacade(temporaryRepository = temporary)
        val events = mutableListOf<AccessTokenLifecycleEvent>()
        facade.lifecycleEvents.registerEvent<AccessTokenLifecycleEvent> { events.add(it) }

        // when: a persistent token replaces it
        val saved = assertOk(facade.saveToken(CreateAccessTokenRequest(AccessTokenType.PERSISTENT, token.name)))

        // then: the caller gets the working secret and only the creation event is published
        assertThat(facade.secretMatches(saved.accessToken.identifier, saved.secret)).isTrue()
        assertThat(events).containsExactly(AccessTokenLifecycleEvent(saved.accessToken.identifier, CREATED))
        assertThat(assertError(facade.deleteToken(token.identifier)).status).isEqualTo(404)
    }

    @Test
    fun `should preserve a concurrent secret rotation when updating token details`() {
        // given: another writer rotates the secret after each lookup
        val storage = InMemoryAccessTokenRepository()
        val token = assertOk(storage.saveToken(AccessToken(name = "ci", encryptedSecret = "original")))
        val repository = object : AccessTokenRepository by storage {
            override fun findAccessTokenById(id: AccessTokenIdentifier): AccessToken? =
                storage.findAccessTokenById(id)?.also { assertOk(storage.updateSecret(id, it.encryptedSecret + "-rotated")) }
        }
        val facade = AccessTokenComponents(logger, database = null).accessTokenFacade(temporaryRepository = repository)
        val snapshot = facade.getAccessTokenById(token.identifier)!!

        // when: the caller submits an earlier snapshot
        assertOk(facade.updateTokenDetails(snapshot.copy(name = "new")))

        // then: only the initial lookup was needed and the rotated secret remains
        assertThat(storage.findAccessTokenById(token.identifier)?.encryptedSecret).isEqualTo("original-rotated")
    }

    @Nested
    inner class Ownership {

        private val owner = UserId(UUID.randomUUID())
        private val repository = InMemoryAccessTokenRepository()
        private val facade = AccessTokenComponents(logger, database = null).accessTokenFacade(temporaryRepository = repository)

        @Test
        fun `should reject standalone saves and imports over an owned token`() {
            // given: an owned token with a route
            val route = Route("/private", READ)
            val owned = assertOk(repository.saveToken(AccessToken(name = "ci", owner = owner), routes = setOf(route)))
            val standalone = owned.copy(owner = null, encryptedSecret = "replacement")

            // when: a standalone token with the same name and type is saved or imported
            val saved = facade.saveToken(CreateAccessTokenRequest(owned.identifier.type, owned.name))
            val imported = facade.importToken(AccessTokenDetails(standalone, emptySet(), emptySet()))

            // then: the original token and grants are unchanged
            assertThat(assertError(saved).status).isEqualTo(400)
            assertThat(assertError(imported).status).isEqualTo(400)
            assertThat(repository.findAccessTokenByName(owned.name)).isEqualTo(owned)
            assertThat(facade.getRoutes(owned.identifier)).containsExactly(route)
        }

        @Test
        fun `should reject moving an owned token to persistent storage`() {
            // given: a temporary token with an owner
            val owned = assertOk(repository.saveToken(AccessToken(name = "ci", owner = owner)))

            // when: the same name is requested as a persistent token
            val result = facade.saveToken(CreateAccessTokenRequest(PERSISTENT, owned.name))

            // then: the original token remains the only credential
            assertThat(assertError(result).status).isEqualTo(400)
            assertThat(facade.getAccessTokens()).containsExactly(owned.toDto())
            assertThat(repository.findAccessTokenById(owned.identifier)?.owner).isEqualTo(owner)
        }

        @Test
        fun `should preserve token ownership when updating metadata`() {
            // given: a token restricted by its owner
            val owned = assertOk(repository.saveToken(AccessToken(name = "ci", owner = owner)))
            assertOk(facade.addRoute(owned.identifier, Route("/private", READ)))

            // when: an update omits the owner
            assertOk(repository.saveToken(owned.copy(description = "updated", owner = null)))

            // then: the original owner still restricts the token
            assertThat(repository.findAccessTokenById(owned.identifier)?.owner).isEqualTo(owner)
            assertThat(facade.getRoutes(owned.identifier)).containsExactly(Route("/private", READ))
        }

        @Test
        fun `should reject stale updates to deleted tokens`() {
            // given: a deleted token
            val owned = assertOk(repository.saveToken(AccessToken(name = "ci", owner = owner)))
            assertOk(facade.deleteToken(owned.identifier))

            // when: a stale copy is saved
            val result = repository.saveToken(owned)

            // then: the token remains deleted
            assertThat(assertError(result).status).isEqualTo(404)
            assertThat(facade.getAccessTokenById(owned.identifier)).isNull()
        }

    }

    @Test
    fun `should report token expiry from expiresAt`() {
        val id = AccessTokenIdentifier(value = 1)
        assertThat(AccessTokenDto(id, "no-expiry", LocalDate.now(), "", null).isExpired()).isFalse()
        assertThat(AccessTokenDto(id, "future", LocalDate.now(), "", Instant.now().plusSeconds(60)).isExpired()).isFalse()
        assertThat(AccessTokenDto(id, "past", LocalDate.now(), "", Instant.now().minusSeconds(60)).isExpired()).isTrue()
    }

    @Test
    fun `should resolve persistent tokens in their own in-memory repository`() {
        // given: a temporary token with the first available identifier
        val temporary = createToken("temporary").accessToken

        // when: the first persistent token is saved without a database
        val request = CreateAccessTokenRequest(AccessTokenType.PERSISTENT, "persistent")
        val persistent = assertOk(accessTokenFacade.saveToken(request)).accessToken

        // then: each identifier resolves to its own token
        assertThat(persistent.identifier.type).isEqualTo(AccessTokenType.PERSISTENT)
        assertThat(accessTokenFacade.getAccessTokenById(persistent.identifier)).isEqualTo(persistent)
        assertThat(accessTokenFacade.getAccessTokenById(temporary.identifier)).isEqualTo(temporary)
    }

    @Test
    fun `should reject invalid names before saving a token`() {
        // given: a token name containing the credentials separator
        val request = CreateAccessTokenRequest(AccessTokenType.TEMPORARY, "invalid:name")

        // when: the token is saved
        val result = accessTokenFacade.saveToken(request)

        // then: validation fails without creating a token
        assertThat(assertError(result).status).isEqualTo(400)
        assertThat(accessTokenFacade.count()).isZero()
    }

    @Test
    fun `should reject grant changes after revocation without publishing an update`() {
        // given: a token revoked between lookup and grant replacement
        val storage = InMemoryAccessTokenRepository()
        val token = assertOk(storage.saveToken(AccessToken(name = "ci")))
        val repository = object : AccessTokenRepository by storage {
            override fun findAccessTokenByName(name: String): AccessToken? =
                storage.findAccessTokenByName(name)?.also { storage.deleteAccessToken(it.identifier) }
        }
        val facade = AccessTokenComponents(logger, database = null).accessTokenFacade(temporaryRepository = repository)
        val events = mutableListOf<AccessTokenLifecycleEvent>()
        facade.lifecycleEvents.registerEvent<AccessTokenLifecycleEvent> { events.add(it) }

        // when: permissions and routes are replaced
        val result = facade.updateAccessToken(token.name, UpdateAccessTokenRequest(
            permissions = setOf(AccessTokenPermission.MANAGER),
            routes = setOf(CreateAccessTokenRequest.Route("/private", setOf(RoutePermission.READ)))
        ))

        // then: the token stays revoked without orphan grants or an update event
        assertThat(assertError(result).status).isEqualTo(404)
        assertThat(facade.getPermissions(token.identifier)).isEmpty()
        assertThat(facade.getRoutes(token.identifier)).isEmpty()
        assertThat(events).isEmpty()
    }

    @Test
    fun `should add and remove individual grants on an existing token`() {
        // given: an existing token
        val id = createToken("ci").accessToken.identifier
        val route = Route("/private", RoutePermission.READ)

        // when: individual grants are added
        val permission = assertOk(accessTokenFacade.addPermission(id, AccessTokenPermission.MANAGER))
        val added = assertOk(accessTokenFacade.addRoute(id, route))

        // then: the returned grants match the stored values
        assertThat(permission).isEqualTo(AccessTokenPermission.MANAGER)
        assertThat(added).isEqualTo(route)
        assertThat(accessTokenFacade.getPermissions(id)).containsExactly(permission)
        assertThat(accessTokenFacade.getRoutes(id)).containsExactly(route)

        // when: grants are removed individually and by path
        assertOk(accessTokenFacade.deletePermission(id, permission))
        assertOk(accessTokenFacade.deleteRoute(id, route))
        assertThat(accessTokenFacade.getRoutes(id)).isEmpty()
        assertOk(accessTokenFacade.addRoute(id, route))
        assertOk(accessTokenFacade.deleteRoutesByPath(id, route.path))
        assertOk(accessTokenFacade.deleteRoutesByPath(id, route.path))

        // then: removing an absent grant remains idempotent
        assertThat(accessTokenFacade.getPermissions(id)).isEmpty()
        assertThat(accessTokenFacade.getRoutes(id)).isEmpty()
    }

    @Test
    fun `should reject individual grants after revocation without publishing updates`() {
        // given: a revoked token
        val id = createToken("ci").accessToken.identifier
        assertOk(accessTokenFacade.deleteToken(id))
        val events = mutableListOf<AccessTokenLifecycleEvent>()
        tokenExtensions.registerEvent<AccessTokenLifecycleEvent> { events.add(it) }

        // when: a stale caller adds or removes grants
        val route = Route("/private", RoutePermission.READ)
        val permission = accessTokenFacade.addPermission(id, AccessTokenPermission.MANAGER)
        val added = accessTokenFacade.addRoute(id, route)
        val removedPermission = accessTokenFacade.deletePermission(id, AccessTokenPermission.MANAGER)
        val removedRoute = accessTokenFacade.deleteRoute(id, route)
        val removedPath = accessTokenFacade.deleteRoutesByPath(id, route.path)

        // then: every operation reports the missing token without publishing an update
        assertThat(assertError(permission).status).isEqualTo(404)
        assertThat(assertError(added).status).isEqualTo(404)
        assertThat(assertError(removedPermission).status).isEqualTo(404)
        assertThat(assertError(removedRoute).status).isEqualTo(404)
        assertThat(assertError(removedPath).status).isEqualTo(404)
        assertThat(accessTokenFacade.getPermissions(id)).isEmpty()
        assertThat(accessTokenFacade.getRoutes(id)).isEmpty()
        assertThat(events).isEmpty()
    }

    @Test
    fun `should reject oversized routes before changing the token`() {
        // given: a token with a known secret
        val token = createToken("ci", "original")
        val routes = setOf(CreateAccessTokenRequest.Route("/" + "x".repeat(1024), setOf(RoutePermission.READ)))

        // when: the token is replaced or edited with an invalid route
        val save = accessTokenFacade.saveToken(CreateAccessTokenRequest(token.identifier.type, token.name, routes = routes))
        val update = accessTokenFacade.updateAccessToken(token.name, UpdateAccessTokenRequest(description = "changed", routes = routes))

        // then: both requests fail before writing
        assertThat(assertError(save).status).isEqualTo(400)
        assertThat(assertError(update).status).isEqualTo(400)
        assertThat(accessTokenFacade.getAccessToken(token.name)).isEqualTo(token)
        assertThat(accessTokenFacade.secretMatches(token.identifier, "original")).isTrue()
    }

    @Test
    fun `should distinguish invalid updates from missing tokens`() {
        // given: a token that has been removed
        val token = createToken("ci").accessToken
        assertOk(accessTokenFacade.deleteToken(token.identifier))

        // when: stale updates are submitted with invalid and valid names
        val invalid = accessTokenFacade.updateTokenDetails(token.copy(name = "invalid:name"))
        val missing = accessTokenFacade.updateTokenDetails(token)

        // then: the reason for each failure is preserved
        assertThat(assertError(invalid).status).isEqualTo(400)
        assertThat(assertError(missing).status).isEqualTo(404)
    }

    @Test
    fun `should create token using the date in the clock's time zone`() {
        // given: a clock just past midnight in its local time zone
        val clock = Clock.fixed(Instant.parse("2024-01-01T23:30:00Z"), ZoneOffset.ofHours(2))
        val facade = AccessTokenComponents(logger, database = null, clock = clock).accessTokenFacade()
        val request = CreateAccessTokenRequest(AccessTokenType.TEMPORARY, "reposilite", expiresAt = clock.instant().plusSeconds(1))

        // when: a token is created
        val result = facade.saveToken(request)

        // then: the stored token uses the local date
        val token = assertOk(result).accessToken
        assertThat(facade.getAccessToken(token.name)).isEqualTo(token)
        assertThat(token.name).isEqualTo("reposilite")
        assertThat(token.createdAt).isEqualTo(LocalDate.of(2024, 1, 2))
    }

    @Test
    fun `should update token` () {
        // given: an existing token and its updated version
        val token = createToken("nanomaven").accessToken
        val updatedToken = token.copy(name = "reposilite")

        // when: token is updated
        assertOk(accessTokenFacade.updateTokenDetails(updatedToken))

        // then: stored token should be updated
        val storedToken = accessTokenFacade.getAccessToken("reposilite")!!
        assertThat(storedToken.name).isEqualTo("reposilite")
    }

    @Test
    fun `should preserve the secret when updating an existing token`() {
        // given: a token with a known secret
        val token = createToken("reposilite", "original-secret")

        // when: the token is updated via updateAccessToken (the UI's edit path)
        assertOk(accessTokenFacade.updateAccessToken(token.name, UpdateAccessTokenRequest(description = "updated")))

        // then: the secret is unchanged and the new metadata is applied
        assertThat(accessTokenFacade.secretMatches(token.identifier, "original-secret")).isTrue
        assertThat(accessTokenFacade.getAccessToken(token.name)!!.description).isEqualTo("updated")
    }

    @Test
    fun `should update a token to an already-past expiration without failing`() {
        // given: an existing token
        val token = createToken("reposilite").accessToken

        // when: it is updated with an expiration in the past (which evicts it on the next lookup)
        val result = accessTokenFacade.updateAccessToken(token.name, UpdateAccessTokenRequest(expiresAt = Instant.now().minusSeconds(60), updateExpiresAt = true))

        // then: the update returns the resulting details instead of throwing
        assertOk(result)
    }

    @Test
    fun `should update only the provided fields and leave the rest unchanged`() {
        // given: a token with a description, manager permission, a route, and an expiry
        val token = createToken("reposilite").accessToken
        val expiry = Instant.now().plusSeconds(3600)
        assertOk(accessTokenFacade.updateAccessToken(token.name, UpdateAccessTokenRequest(
            description = "original",
            permissions = setOf(AccessTokenPermission.MANAGER),
            routes = setOf(CreateAccessTokenRequest.Route("/releases", setOf(RoutePermission.READ))),
            expiresAt = expiry,
            updateExpiresAt = true,
        )))

        // when: only the description is updated, every other field omitted
        assertOk(accessTokenFacade.updateAccessToken(token.name, UpdateAccessTokenRequest(description = "changed")))

        // then: the description changes; permissions, routes and expiry are preserved
        val updated = accessTokenFacade.getAccessToken(token.name)!!
        assertThat(updated.description).isEqualTo("changed")
        assertThat(updated.expiresAt).isEqualTo(expiry)
        assertThat(accessTokenFacade.getPermissions(token.identifier)).contains(AccessTokenPermission.MANAGER)
        assertThat(accessTokenFacade.getRoutes(token.identifier)).isNotEmpty
    }

    @Test
    fun `should clear permissions and routes when explicitly set to empty`() {
        // given: a token granted a manager permission and a route
        val token = createToken("reposilite").accessToken
        assertOk(accessTokenFacade.updateAccessToken(token.name, UpdateAccessTokenRequest(
            permissions = setOf(AccessTokenPermission.MANAGER),
            routes = setOf(CreateAccessTokenRequest.Route("/releases", setOf(RoutePermission.READ))),
        )))
        assertThat(accessTokenFacade.getPermissions(token.identifier)).contains(AccessTokenPermission.MANAGER)
        assertThat(accessTokenFacade.getRoutes(token.identifier)).isNotEmpty

        // when: permissions and routes are explicitly set to empty (not omitted)
        assertOk(accessTokenFacade.updateAccessToken(token.name, UpdateAccessTokenRequest(permissions = emptySet(), routes = emptySet())))

        // then: both are cleared
        assertThat(accessTokenFacade.getPermissions(token.identifier)).isEmpty()
        assertThat(accessTokenFacade.getRoutes(token.identifier)).isEmpty()
    }

    @Test
    fun `should fail to update a non-existing token`() {
        // when: a token that does not exist is updated
        val result = accessTokenFacade.updateAccessToken("ghost", UpdateAccessTokenRequest(description = "updated"))

        // then: a not-found error is returned
        assertThat(result.isErr).isTrue
        assertThat(result.error.status).isEqualTo(404)
    }

    @Test
    fun `should preserve creation date when updating an existing token`() {
        // given: a token whose creation date is in the past
        val token = createToken("reposilite").accessToken
        val originalCreatedAt = LocalDate.now().minusDays(30)
        assertOk(accessTokenFacade.updateTokenDetails(token.copy(createdAt = originalCreatedAt)))

        // when: the token is updated via updateAccessToken (the UI's edit path)
        assertOk(accessTokenFacade.updateAccessToken(token.name, UpdateAccessTokenRequest(description = "updated")))

        // then: the original creation date is retained, not reset to today
        assertThat(accessTokenFacade.getAccessToken(token.name)!!.createdAt).isEqualTo(originalCreatedAt)
    }

    @Test
    fun `should delete token`() {
        // given: an existing token
        val token = createToken("reposilite").accessToken

        // when: token is deleted
        val result = accessTokenFacade.deleteToken(token.identifier)

        // then: proper token has been deleted, and it is no longer available
        assertOk(result)
        assertThat(accessTokenFacade.getAccessToken(token.name)).isNull()
    }

    @Test
    fun `should find token by given name`() {
        // given: an existing token
        val token = createToken("reposilite").accessToken

        // when: token is requested by its name
        val foundToken = accessTokenFacade.getAccessToken(token.name)

        // then: proper token has been found
        assertThat(foundToken).isEqualTo(token)
    }

    @Test
    fun `should not find expired token by name`() {
        // given: a token that expires in the past
        val response = assertOk(accessTokenFacade.saveToken(
            CreateAccessTokenRequest(
                type = AccessTokenType.TEMPORARY,
                name = "expired-token",
                expiresAt = Instant.now().minusSeconds(60),
            )
        ))

        // when: token is looked up by name
        val found = accessTokenFacade.getAccessToken("expired-token")

        // then: expired token should not be found
        assertThat(found).isNull()
    }

    @Test
    fun `should not find expired token by id`() {
        // given: a token that expires in the past
        val response = assertOk(accessTokenFacade.saveToken(
            CreateAccessTokenRequest(
                type = AccessTokenType.TEMPORARY,
                name = "expired-token",
                expiresAt = Instant.now().minusSeconds(60),
            )
        ))

        // when: token is looked up by id
        val found = accessTokenFacade.getAccessTokenById(response.accessToken.identifier)

        // then: expired token should not be found
        assertThat(found).isNull()
    }

    @Test
    fun `should find non-expired token`() {
        // given: a token that expires in the future
        val response = assertOk(accessTokenFacade.saveToken(
            CreateAccessTokenRequest(
                type = AccessTokenType.TEMPORARY,
                name = "valid-token",
                expiresAt = Instant.now().plusSeconds(3600),
            )
        ))

        // when: token is looked up by name
        val found = accessTokenFacade.getAccessToken("valid-token")

        // then: non-expired token should be found
        assertThat(found).isNotNull
        assertThat(found!!.name).isEqualTo("valid-token")
    }

    @Test
    fun `should find token without expiration`() {
        // given: a token with no expiration (null expiresAt)
        val response = createToken("no-expiry-token")

        // when: token is looked up by name
        val found = accessTokenFacade.getAccessToken("no-expiry-token")

        // then: token with no expiration should always be found
        assertThat(found).isNotNull
        assertThat(found!!.name).isEqualTo("no-expiry-token")
    }

    @Test
    fun `should exclude expired tokens from the count`() {
        // given: one expired and one active token
        val repository = InMemoryAccessTokenRepository()
        assertOk(repository.saveToken(AccessToken(name = "expired", expiresAt = Instant.EPOCH)))
        assertOk(repository.saveToken(AccessToken(name = "active")))

        // when: tokens are counted before any lookup
        val count = repository.countAccessTokens()

        // then: only the active token is counted
        assertThat(count).isEqualTo(1L)
    }

    @Test
    fun `should exclude expired tokens from findAll`() {
        // given: one expired and one valid token
        deleteAllTokens()
        assertOk(accessTokenFacade.saveToken(
            CreateAccessTokenRequest(
                type = AccessTokenType.TEMPORARY,
                name = "expired",
                expiresAt = Instant.now().minusSeconds(60),
            )
        ))
        assertOk(accessTokenFacade.saveToken(
            CreateAccessTokenRequest(
                type = AccessTokenType.TEMPORARY,
                name = "valid",
                expiresAt = Instant.now().plusSeconds(3600),
            )
        ))

        // when: all tokens are listed
        val allTokens = accessTokenFacade.getAccessTokens()

        // then: only the valid token should be present
        assertThat(allTokens).hasSize(1)
        assertThat(allTokens.first().name).isEqualTo("valid")
    }

    @Test
    fun `should clean up routes and permissions of expired tokens`() {
        // given: an expired token with a route and permission
        deleteAllTokens()
        val response = assertOk(accessTokenFacade.saveToken(
            CreateAccessTokenRequest(
                type = AccessTokenType.TEMPORARY,
                name = "expired-with-routes",
                expiresAt = Instant.now().minusSeconds(60),
                routes = setOf(CreateAccessTokenRequest.Route("/releases", setOf(RoutePermission.READ))),
                permissions = setOf(AccessTokenPermission.MANAGER),
            )
        ))
        val tokenId = response.accessToken.identifier

        // when: the expired token is looked up (triggering eviction)
        val found = accessTokenFacade.getAccessToken("expired-with-routes")

        // then: token, routes, and permissions should all be cleaned up
        assertThat(found).isNull()
        assertThat(accessTokenFacade.getRoutes(tokenId)).isEmpty()
        assertThat(accessTokenFacade.getPermissions(tokenId)).isEmpty()
    }

    @Test
    fun `should regenerate token`() {
        // given: an existing token and its updated version
        val token = createToken("reposilite").accessToken

        // when: token is updated
        accessTokenFacade.regenerateAccessToken(token, "new secret")

        // then: stored token should be updated
        assertThat(accessTokenFacade.secretMatches(token.identifier, "new secret")).isTrue
    }

    @Test
    fun `should update existing token in place when creating token with the same type`() {
        // given: an existing token with a permission
        val existingToken = createToken("reposilite").accessToken
        assertOk(accessTokenFacade.addPermission(existingToken.identifier, AccessTokenPermission.MANAGER))

        // when: a token with the same name and type is created again without permissions
        val updatedToken = assertOk(accessTokenFacade.saveToken(
            CreateAccessTokenRequest(
                type = existingToken.identifier.type,
                name = existingToken.name,
                secret = "updated-secret"
            )
        )).accessToken

        // then: existing token is updated in place and its permissions match the request
        assertThat(updatedToken.identifier).isEqualTo(existingToken.identifier)
        assertThat(accessTokenFacade.secretMatches(updatedToken.identifier, "updated-secret")).isTrue
        assertThat(accessTokenFacade.getPermissions(updatedToken.identifier)).isEmpty()
    }

    @Nested
    inner class LifecycleEvents {

        private val events = mutableListOf<AccessTokenLifecycleEvent>()

        @Test
        fun `should publish creation, updates and removal of the same token`() {
            // given: a listener recording token changes
            tokenExtensions.registerEvent<AccessTokenLifecycleEvent> { events.add(it) }

            // when: a token is created, granted permissions, replaced, rotated and removed
            val token = createToken("releases").accessToken
            assertOk(accessTokenFacade.addPermission(token.identifier, AccessTokenPermission.MANAGER))
            createToken(token.name)
            assertOk(accessTokenFacade.regenerateAccessToken(token, "replacement"))
            assertOk(accessTokenFacade.deleteToken(token.identifier))
            assertError(accessTokenFacade.deleteToken(token.identifier))

            // then: all changes carry the same identifier and removal is reported once
            assertThat(events).containsExactly(
                AccessTokenLifecycleEvent(token.identifier, CREATED),
                AccessTokenLifecycleEvent(token.identifier, UPDATED),
                AccessTokenLifecycleEvent(token.identifier, UPDATED),
                AccessTokenLifecycleEvent(token.identifier, UPDATED),
                AccessTokenLifecycleEvent(token.identifier, REMOVED)
            )
        }

        @Test
        fun `should notify remaining listeners when a listener fails`() {
            // given: a failing listener followed by a recording listener
            val token = createToken("releases").accessToken
            tokenExtensions.registerEvent<AccessTokenLifecycleEvent> { error("listener failed") }
            tokenExtensions.registerEvent<AccessTokenLifecycleEvent> { events.add(it) }

            // when: the token is rotated and then removed
            val secret = assertOk(accessTokenFacade.regenerateAccessToken(token, null))
            val matches = accessTokenFacade.secretMatches(token.identifier, secret)
            assertOk(accessTokenFacade.deleteToken(token.identifier))

            // then: rotation succeeded and the second listener received both events
            assertThat(matches).isTrue()
            assertThat(events).containsExactly(
                AccessTokenLifecycleEvent(token.identifier, UPDATED),
                AccessTokenLifecycleEvent(token.identifier, REMOVED)
            )
        }
    }
}
