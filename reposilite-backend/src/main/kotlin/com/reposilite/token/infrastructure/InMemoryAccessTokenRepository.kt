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
import com.reposilite.shared.notFoundError
import com.reposilite.token.AccessToken
import com.reposilite.token.AccessTokenIdentifier
import com.reposilite.token.AccessTokenPermission
import com.reposilite.token.AccessTokenRepository
import com.reposilite.token.AccessTokenType
import com.reposilite.token.AccessTokenType.TEMPORARY
import com.reposilite.token.Route
import com.reposilite.token.RoutePermission
import com.reposilite.token.UNINITIALIZED_ENTITY_ID
import com.reposilite.token.api.AccessTokenDetails
import com.reposilite.token.api.UpdateAccessTokenRequest
import com.reposilite.token.toRoutes
import panda.std.Result
import panda.std.asError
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
        val validation = Route.validatePaths(routes.orEmpty().asSequence().map { it.path })
        if (validation.isErr) {
            return validation.error.asError()
        }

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
    override fun deleteAccessToken(id: AccessTokenIdentifier): Result<Unit, ErrorResponse> {
        findDetails(id) ?: return notFoundError("Token not found")
        tokens.remove(id.value)
        return Unit.asSuccess()
    }

    private fun findDetails(id: AccessTokenIdentifier): AccessTokenDetails? {
        val details = tokens[id.value] ?: return null
        if (!details.accessToken.isExpired(clock.instant())) {
            return details
        }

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
    private fun modifyToken(id: AccessTokenIdentifier, update: (AccessTokenDetails) -> AccessTokenDetails): Result<Unit, ErrorResponse> {
        val current = findDetails(id) ?: return notFoundError("Token not found")
        tokens[id.value] = update(current)
        return Unit.asSuccess()
    }

    override fun updateSecret(id: AccessTokenIdentifier, encryptedSecret: String): Result<Unit, ErrorResponse> =
        modifyToken(id) { it.copy(accessToken = it.accessToken.copy(encryptedSecret = encryptedSecret)) }

    @Synchronized
    override fun updateToken(id: AccessTokenIdentifier, request: UpdateAccessTokenRequest): Result<AccessToken, ErrorResponse> {
        val validation = request.validate()
        if (validation.isErr) {
            return validation.error.asError()
        }

        val current = findDetails(id) ?: return notFoundError("Token not found")
        val token = current.accessToken.copy(
            name = request.name ?: current.accessToken.name,
            createdAt = request.createdAt ?: current.accessToken.createdAt,
            description = request.description ?: current.accessToken.description,
            expiresAt = if (request.updateExpiresAt) request.expiresAt else current.accessToken.expiresAt,
        )

        tokens[id.value] = AccessTokenDetails(
            token,
            copyOf(request.permissions ?: current.permissions),
            copyOf(request.routes?.toRoutes() ?: current.routes)
        )
        return token.asSuccess()
    }

    override fun addPermission(id: AccessTokenIdentifier, permission: AccessTokenPermission): Result<AccessTokenPermission, ErrorResponse> =
        modifyToken(id) { it.copy(permissions = copyOf(it.permissions + permission)) }.map { permission }

    override fun deletePermission(id: AccessTokenIdentifier, permission: AccessTokenPermission): Result<Unit, ErrorResponse> =
        modifyToken(id) { it.copy(permissions = copyOf(it.permissions - permission)) }

    @Synchronized
    override fun findAccessTokenPermissionsById(id: AccessTokenIdentifier): Set<AccessTokenPermission> =
        findDetails(id)?.permissions.orEmpty()

    override fun addRoute(id: AccessTokenIdentifier, route: Route): Result<Route, ErrorResponse> =
        Route.validatePath(route.path)
            .flatMap { modifyToken(id) { it.copy(routes = copyOf(it.routes + route)) } }
            .map { route }

    override fun deleteRoute(id: AccessTokenIdentifier, route: Route): Result<Unit, ErrorResponse> =
        modifyToken(id) { it.copy(routes = copyOf(it.routes - route)) }

    override fun replaceRoute(id: AccessTokenIdentifier, path: String, permissions: Set<RoutePermission>): Result<Unit, ErrorResponse> {
        val validation = Route.validatePath(path)
        if (validation.isErr) {
            return validation
        }

        return modifyToken(id) { current ->
            val routes = current.routes.filterNot { it.path == path } + permissions.map { Route(path, it) }
            current.copy(routes = copyOf(routes))
        }
    }

    @Synchronized
    override fun findAccessTokenRoutesById(id: AccessTokenIdentifier): Set<Route> =
        findDetails(id)?.routes.orEmpty()

    private fun activeTokens(): Collection<AccessTokenDetails> {
        val now = clock.instant()
        tokens.values.removeIf { it.accessToken.isExpired(now) }
        return tokens.values
    }

    @Synchronized
    override fun findAll(): Collection<AccessToken> =
        activeTokens().map { it.accessToken }

    @Synchronized
    override fun countAccessTokens(): Long =
        activeTokens().size.toLong()

}
