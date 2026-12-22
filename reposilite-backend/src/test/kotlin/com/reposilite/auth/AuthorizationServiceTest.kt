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

package com.reposilite.auth

import com.reposilite.journalist.backend.InMemoryLogger
import com.reposilite.token.AccessToken
import com.reposilite.token.AccessTokenPermission.MANAGER
import com.reposilite.token.AccessTokenType.PERSISTENT
import com.reposilite.token.Route
import com.reposilite.token.RoutePermission.READ
import com.reposilite.token.RoutePermission.WRITE
import com.reposilite.token.api.AccessTokenDetails
import com.reposilite.token.api.CreateAccessTokenRequest
import com.reposilite.token.application.AccessTokenComponents
import com.reposilite.token.infrastructure.InMemoryAccessTokenRepository
import com.reposilite.user.Team
import com.reposilite.user.TeamId
import com.reposilite.user.User
import com.reposilite.user.UserId
import com.reposilite.user.application.UserComponents
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import panda.std.ResultAssertions.assertError
import panda.std.ResultAssertions.assertOk
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

internal class AuthorizationServiceTest {

    private val logger = InMemoryLogger()

    private val clock = Clock.fixed(Instant.parse("2024-01-01T00:00:00Z"), ZoneOffset.UTC)
    private val repository = InMemoryAccessTokenRepository(clock)
    private val tokens = AccessTokenComponents(logger, database = null, clock = clock)
        .accessTokenFacade(temporaryRepository = repository)
    private val users = UserComponents().userFacade()
    private val auth = AuthorizationService(tokens, users)
    private val team = Team(TeamId(UUID.randomUUID()), "payments", setOf(Route("/payments", WRITE)))
    private val user = User(UserId(UUID.randomUUID()), "alice", teams = setOf(team.id), routes = setOf(Route("/internal", READ)))

    @Test
    fun `should combine direct and team routes for enabled users`() {
        // given: a user with a direct read grant
        users.saveUser(user)
        val principal = Principal.User(user.id)

        // when: the user's team grants write access
        users.saveTeam(team)

        // then: both grants apply without implying read access to the team route
        assertThat(auth.hasPermissionTo(principal, "/internal", READ)).isTrue()
        assertThat(auth.hasPermissionTo(principal, "/payments/app", WRITE)).isTrue()
        assertThat(auth.hasPermissionTo(principal, "/payments/app", READ)).isFalse()

        // when: the user is disabled
        users.saveUser(user.copy(enabled = false))

        // then: both grants stop applying
        assertThat(auth.hasPermissionTo(principal, "/internal", READ)).isFalse()
        assertThat(auth.hasPermissionTo(principal, "/payments/app", WRITE)).isFalse()
    }

    @Test
    fun `should restrict token routes by current owner membership`() {
        // given: a token whose owner is missing
        val token = AccessToken(name = "laptop", expiresAt = clock.instant().plusSeconds(1), owner = user.id)
        val id = assertOk(repository.saveToken(token)).identifier
        val principal = Principal.Token(id)
        assertOk(tokens.addPermission(id, MANAGER))
        assertOk(tokens.addRoute(id, Route("/payments/app", WRITE)))
        users.saveTeam(team)
        assertThat(auth.hasPermissionTo(principal, "/payments/app", WRITE)).isFalse()

        // when: the owner joins the team
        users.saveUser(user)

        // then: only routes granted to both the token and owner apply
        assertThat(auth.hasPermissionTo(principal, "/payments/app", WRITE)).isTrue()
        assertThat(auth.hasPermissionTo(principal, "/payments/other", WRITE)).isFalse()
        assertThat(auth.hasPermissionTo(principal, "/internal", READ)).isFalse()

        // when: the owner is disabled
        users.saveUser(user.copy(enabled = false))

        // then: the token loses access
        assertThat(auth.hasPermissionTo(principal, "/payments/app", WRITE)).isFalse()

        // when: the owner is re-enabled without team membership
        users.saveUser(user.copy(teams = emptySet()))

        // then: the token still lacks access
        assertThat(auth.hasPermissionTo(principal, "/payments/app", WRITE)).isFalse()
    }

    @Test
    fun `should preserve standalone manager access regardless of token name`() {
        // given: a standalone token with a username in its name
        val id = assertOk(repository.saveToken(AccessToken(name = "alice#ci"))).identifier

        // when: the token receives manager permission
        assertOk(tokens.addPermission(id, MANAGER))

        // then: no user or route grant is required
        assertThat(auth.hasPermissionTo(Principal.Token(id), "/private", WRITE)).isTrue()
    }

    @Test
    fun `should keep overlapping grants until the last team loses access`() {
        // given: two teams granting the same route
        val other = team.copy(id = TeamId(UUID.randomUUID()), name = "other")
        users.saveUser(user.copy(teams = setOf(team.id, other.id)))
        users.saveTeam(team)
        users.saveTeam(other)
        val principal = Principal.User(user.id)

        // when: the first team loses access
        users.saveTeam(team.copy(routes = emptySet()))

        // then: the second grant still applies
        assertThat(auth.hasPermissionTo(principal, "/payments/app", WRITE)).isTrue()

        // when: the second team loses access
        users.saveTeam(other.copy(routes = emptySet()))

        // then: the user loses access
        assertThat(auth.hasPermissionTo(principal, "/payments/app", WRITE)).isFalse()
    }

    @Test
    fun `should reject standalone saves and imports over an owned token`() {
        // given: an owned token with a route
        val route = Route("/private", READ)
        val owned = assertOk(repository.saveToken(AccessToken(name = "ci", owner = user.id), routes = setOf(route)))
        val standalone = owned.copy(owner = null, encryptedSecret = "replacement")

        // when: a standalone token with the same name and type is saved or imported
        val saved = tokens.saveToken(CreateAccessTokenRequest(owned.identifier.type, owned.name))
        val imported = tokens.importToken(AccessTokenDetails(standalone, emptySet(), emptySet()))

        // then: the original token and grants are unchanged
        assertThat(assertError(saved).status).isEqualTo(400)
        assertThat(assertError(imported).status).isEqualTo(400)
        assertThat(repository.findAccessTokenByName(owned.name)).isEqualTo(owned)
        assertThat(tokens.getRoutes(owned.identifier)).containsExactly(route)
    }

    @Test
    fun `should reject moving an owned token to persistent storage`() {
        // given: a temporary token with an owner
        val owned = assertOk(repository.saveToken(AccessToken(name = "ci", owner = user.id)))

        // when: the same name is requested as a persistent token
        val result = tokens.saveToken(CreateAccessTokenRequest(PERSISTENT, owned.name))

        // then: the original token remains the only credential
        assertThat(assertError(result).status).isEqualTo(400)
        assertThat(tokens.getAccessTokens()).containsExactly(owned.toDto())
        assertThat(repository.findAccessTokenById(owned.identifier)?.owner).isEqualTo(user.id)
    }

    @Test
    fun `should preserve token ownership when updating metadata`() {
        // given: a token restricted by its owner
        val owned = assertOk(repository.saveToken(AccessToken(name = "ci", owner = user.id)))
        assertOk(tokens.addRoute(owned.identifier, Route("/private", READ)))

        // when: an update omits the owner
        assertOk(repository.saveToken(owned.copy(description = "updated", owner = null)))

        // then: the original owner still restricts the token
        assertThat(repository.findAccessTokenById(owned.identifier)?.owner).isEqualTo(user.id)
        assertThat(auth.hasPermissionTo(Principal.Token(owned.identifier), "/private", READ)).isFalse()
    }

    @Test
    fun `should reject stale updates to deleted tokens`() {
        // given: a deleted token
        val owned = assertOk(repository.saveToken(AccessToken(name = "ci", owner = user.id)))
        assertOk(tokens.deleteToken(owned.identifier))

        // when: a stale copy is saved
        val result = repository.saveToken(owned)

        // then: the token remains deleted
        assertThat(assertError(result).status).isEqualTo(404)
        assertThat(tokens.getAccessTokenById(owned.identifier)).isNull()
    }

    @Test
    fun `should discard ownership when a token name is reused`() {
        // given: an owned token that was deleted
        val owned = assertOk(repository.saveToken(AccessToken(name = "ci", owner = user.id)))
        assertOk(tokens.deleteToken(owned.identifier))

        // when: a standalone token takes the same name
        val replacement = assertOk(repository.saveToken(AccessToken(name = owned.name)))
        assertOk(tokens.addRoute(replacement.identifier, Route("/private", READ)))

        // then: only the replacement can use the route
        assertThat(auth.hasPermissionTo(Principal.Token(owned.identifier), "/private", READ)).isFalse()
        assertThat(auth.hasPermissionTo(Principal.Token(replacement.identifier), "/private", READ)).isTrue()
    }

    @Test
    fun `should reject expired credentials even when their routes match`() {
        // given: an expired token owned by an enabled user
        users.saveUser(user)
        val token = AccessToken(name = "expired", expiresAt = Instant.EPOCH, owner = user.id)
        val expired = assertOk(repository.saveToken(token, routes = setOf(Route("/internal", READ))))

        // when: the token requests a route granted to its owner
        val allowed = auth.hasPermissionTo(Principal.Token(expired.identifier), "/internal", READ)

        // then: expiry prevents access and subsequent grants
        assertThat(allowed).isFalse()
        assertThat(assertError(tokens.addRoute(expired.identifier, Route("/internal", READ))).status).isEqualTo(404)
        assertThat(assertError(tokens.addPermission(expired.identifier, MANAGER)).status).isEqualTo(404)
    }

}
