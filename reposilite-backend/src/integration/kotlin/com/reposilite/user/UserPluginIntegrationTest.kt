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

package com.reposilite.user

import com.reposilite.RecommendedLocalSpecificationJunitExtension
import com.reposilite.ReposiliteSpecification
import com.reposilite.auth.AuthenticationFacade
import com.reposilite.auth.Principal
import com.reposilite.token.AccessTokenFacade
import com.reposilite.token.AccessTokenPermission.MANAGER
import com.reposilite.token.AccessTokenType.PERSISTENT
import com.reposilite.token.Route
import com.reposilite.token.RoutePermission.READ
import com.reposilite.token.api.CreateAccessTokenRequest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import panda.std.ResultAssertions.assertOk
import java.time.Instant
import java.util.UUID

@ExtendWith(RecommendedLocalSpecificationJunitExtension::class)
internal class UserPluginIntegrationTest : ReposiliteSpecification() {

    @Test
    fun `should authorize users and tokens from the same instance`() {
        // given: a user and a standalone token registered on the running instance
        val user = User(UserId(UUID.randomUUID()), "alice", routes = setOf(Route("/internal", READ)))
        useFacade<UserFacade>().saveUser(user)
        useAuth("reader", "reader-secret", routes = mapOf("/private" to READ))
        val token = useFacade<AccessTokenFacade>().getAccessToken("reader")!!

        // when: authorization is resolved from the authentication plugin
        val auth = useFacade<AuthenticationFacade>()

        // then: it uses the grants of each principal
        assertThat(auth.hasPermissionTo(Principal.User(user.id), "/internal", READ)).isTrue()
        assertThat(auth.hasPermissionTo(Principal.Token(token.identifier), "/private/app", READ)).isTrue()
    }

    @Test
    fun `should reject expired persistent manager tokens`() {
        // given: an expired manager token that remains in SQL
        val tokens = useFacade<AccessTokenFacade>()
        val request = CreateAccessTokenRequest(PERSISTENT, "expired-manager", permissions = setOf(MANAGER), expiresAt = Instant.EPOCH)
        val token = assertOk(tokens.saveToken(request)).accessToken
        assertThat(tokens.getAccessTokenById(token.identifier)).isNotNull()

        // when: the manager requests a private route
        val allowed = useFacade<AuthenticationFacade>().hasPermissionTo(Principal.Token(token.identifier), "/private", READ)

        // then: expiry takes precedence over manager privileges
        assertThat(allowed).isFalse()
    }

}
