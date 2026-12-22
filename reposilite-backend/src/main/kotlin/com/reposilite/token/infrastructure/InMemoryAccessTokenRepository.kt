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
import com.reposilite.token.UNINITIALIZED_ENTITY_ID
import panda.std.Result
import panda.std.asSuccess
import java.time.Clock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

internal class InMemoryAccessTokenRepository(
    private val clock: Clock = Clock.systemUTC(),
    private val type: AccessTokenType = TEMPORARY
) : AccessTokenRepository {

    private val tokens = ConcurrentHashMap<Int, AccessToken>()
    private val permissions = CopyOnWriteArrayList<Pair<Int, AccessTokenPermission>>()
    private val routes = CopyOnWriteArrayList<Pair<Int, Route>>()
    private val id = AtomicInteger()

    @Deprecated("Use saveToken to handle missing tokens")
    override fun saveAccessToken(accessToken: AccessToken): AccessToken =
        saveToken(accessToken).get()

    override fun saveToken(accessToken: AccessToken): Result<AccessToken, ErrorResponse> =
        when (accessToken.identifier.value) {
            UNINITIALIZED_ENTITY_ID -> createAccessToken(accessToken).asSuccess()
            else -> tokens.computeIfPresent(accessToken.identifier.value) { _, existing ->
                accessToken.copy(owner = existing.owner)
            }?.asSuccess() ?: notFoundError("Token not found")
        }

    private fun createAccessToken(accessToken: AccessToken): AccessToken {
        val identifier = AccessTokenIdentifier(type = type, value = id.incrementAndGet())
        val created = accessToken.copy(identifier = identifier)
        tokens[identifier.value] = created
        return created
    }

    override fun deleteAccessToken(id: AccessTokenIdentifier) {
        evict(id)
    }

    override fun findAccessTokenById(id: AccessTokenIdentifier): AccessToken? =
        tokens[id.value]?.takeUnless { evictIfExpired(it) }

    override fun findAccessTokenByName(name: String): AccessToken? =
        tokens.values.firstOrNull { it.name == name }
            ?.takeUnless { evictIfExpired(it) }

    override fun addPermission(id: AccessTokenIdentifier, permission: AccessTokenPermission): AccessTokenPermission {
        permissions.add(id.value to permission)
        return permission
    }

    override fun deletePermission(id: AccessTokenIdentifier, permission: AccessTokenPermission) {
        permissions.removeIf { (tokenId, associatedPermission) -> id.value == tokenId && permission == associatedPermission }
    }

    override fun findAccessTokenPermissionsById(id: AccessTokenIdentifier): Set<AccessTokenPermission> =
        permissions
            .filter { (tokenId) -> tokenId == id.value }
            .map { it.second }
            .toSet()

    override fun addRoute(id: AccessTokenIdentifier, route: Route): Route {
        routes.add(Pair(id.value, route))
        return route
    }

    override fun deleteRoute(id: AccessTokenIdentifier, route: Route) {
        routes.removeIf { it.first == id.value && it.second == route }
    }

    override fun deleteRoutesByPath(id: AccessTokenIdentifier, path: String) {
        routes.removeIf { it.first == id.value && it.second.path == path }
    }

    override fun findAccessTokenRoutesById(id: AccessTokenIdentifier): Set<Route> =
        routes
            .filter { it.first == id.value }
            .map { it.second }
            .toSet()

    override fun findAll(): Collection<AccessToken> {
        evictExpired()
        return tokens.values.toList()
    }

    override fun countAccessTokens(): Long {
        evictExpired()
        return tokens.size.toLong()
    }

    private fun evictExpired() {
        tokens.values.forEach { evictIfExpired(it) }
    }

    private fun evictIfExpired(token: AccessToken): Boolean {
        if (!token.isExpired(clock.instant())) return false

        val id = token.identifier
        if (tokens.remove(id.value, token)) removeGrants(id)
        return true
    }

    private fun evict(id: AccessTokenIdentifier) {
        tokens.remove(id.value)
        removeGrants(id)
    }

    private fun removeGrants(id: AccessTokenIdentifier) {
        permissions.removeIf { it.first == id.value }
        routes.removeIf { it.first == id.value }
    }

}
