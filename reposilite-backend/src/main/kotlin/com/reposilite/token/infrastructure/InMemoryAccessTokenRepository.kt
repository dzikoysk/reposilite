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

import com.reposilite.shared.ErrorResponse
import com.reposilite.shared.badRequestError
import com.reposilite.shared.notFoundError
import com.reposilite.token.AccessToken
import com.reposilite.token.AccessTokenIdentifier
import com.reposilite.token.AccessTokenPermission
import com.reposilite.token.AccessTokenRepository
import com.reposilite.token.AccessTokenType
import com.reposilite.token.AccessTokenType.TEMPORARY
import com.reposilite.token.Route
import com.reposilite.token.UNINITIALIZED_ENTITY_ID
import com.reposilite.token.api.AccessTokenDetails
import com.reposilite.token.application.AccessTokenPlugin.Companion.MAX_ROUTE_LENGTH
import panda.std.Result
import panda.std.asSuccess
import java.time.Clock
import java.util.Set.copyOf

internal class InMemoryAccessTokenRepository(
    private val clock: Clock = Clock.systemUTC(),
    private val type: AccessTokenType = TEMPORARY
) : AccessTokenRepository {

    private val tokens = mutableMapOf<Int, AccessTokenDetails>()
    private var nextId = 0

    @Synchronized
    override fun saveToken(
        accessToken: AccessToken,
        permissions: Set<AccessTokenPermission>?,
        routes: Set<Route>?
    ): Result<AccessToken, ErrorResponse> {
        val id = accessToken.identifier
        val current = tokens[id.value]
        val token = when {
            id.value == UNINITIALIZED_ENTITY_ID -> accessToken.copy(identifier = AccessTokenIdentifier(type, ++nextId))
            current == null -> return notFoundError("Token not found")
            else -> accessToken.copy(owner = current.accessToken.owner)
        }

        tokens[token.identifier.value] = AccessTokenDetails(
            token,
            copyOf(permissions ?: current?.permissions.orEmpty()),
            copyOf(routes ?: current?.routes.orEmpty())
        )
        return token.asSuccess()
    }

    @Synchronized
    override fun deleteAccessToken(id: AccessTokenIdentifier) {
        tokens.remove(id.value)
    }

    private fun findDetails(id: AccessTokenIdentifier): AccessTokenDetails? {
        val details = tokens[id.value] ?: return null
        if (!details.accessToken.isExpired(clock.instant())) return details

        tokens.remove(id.value)
        return null
    }

    @Synchronized
    override fun findAccessTokenById(id: AccessTokenIdentifier): AccessToken? =
        findDetails(id)?.accessToken

    @Synchronized
    override fun findAccessTokenByName(name: String): AccessToken? =
        tokens.values.firstOrNull { it.accessToken.name == name }
            ?.let { findAccessTokenById(it.accessToken.identifier) }

    @Synchronized
    private fun modifyGrants(id: AccessTokenIdentifier, update: (AccessTokenDetails) -> AccessTokenDetails): Result<Unit, ErrorResponse> {
        val current = findDetails(id) ?: return notFoundError("Token not found")
        tokens[id.value] = update(current)
        return Unit.asSuccess()
    }

    override fun updateGrants(
        id: AccessTokenIdentifier,
        permissions: Set<AccessTokenPermission>?,
        routes: Set<Route>?
    ): Result<Unit, ErrorResponse> =
        modifyGrants(id) { current ->
            current.copy(
                permissions = copyOf(permissions ?: current.permissions),
                routes = copyOf(routes ?: current.routes)
            )
        }

    override fun addPermission(id: AccessTokenIdentifier, permission: AccessTokenPermission): Result<AccessTokenPermission, ErrorResponse> =
        modifyGrants(id) { it.copy(permissions = copyOf(it.permissions + permission)) }.map { permission }

    override fun deletePermission(id: AccessTokenIdentifier, permission: AccessTokenPermission): Result<Unit, ErrorResponse> =
        modifyGrants(id) { it.copy(permissions = copyOf(it.permissions - permission)) }

    @Synchronized
    override fun findAccessTokenPermissionsById(id: AccessTokenIdentifier): Set<AccessTokenPermission> =
        findDetails(id)?.permissions.orEmpty()

    override fun addRoute(id: AccessTokenIdentifier, route: Route): Result<Route, ErrorResponse> {
        if (route.path.length > MAX_ROUTE_LENGTH) return badRequestError("Token route is too long")
        return modifyGrants(id) { it.copy(routes = copyOf(it.routes + route)) }.map { route }
    }

    override fun deleteRoute(id: AccessTokenIdentifier, route: Route): Result<Unit, ErrorResponse> =
        modifyGrants(id) { it.copy(routes = copyOf(it.routes - route)) }

    override fun deleteRoutesByPath(id: AccessTokenIdentifier, path: String): Result<Unit, ErrorResponse> =
        modifyGrants(id) { it.copy(routes = copyOf(it.routes.filterNot { route -> route.path == path })) }

    @Synchronized
    override fun findAccessTokenRoutesById(id: AccessTokenIdentifier): Set<Route> =
        findDetails(id)?.routes.orEmpty()

    @Synchronized
    override fun findAll(): Collection<AccessToken> {
        val now = clock.instant()
        tokens.values.removeIf { it.accessToken.isExpired(now) }
        return tokens.values.map { it.accessToken }
    }

    override fun countAccessTokens(): Long =
        findAll().size.toLong()

}
