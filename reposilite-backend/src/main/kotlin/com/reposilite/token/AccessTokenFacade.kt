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

import com.reposilite.journalist.Journalist
import com.reposilite.journalist.Logger
import com.reposilite.plugin.Extensions
import com.reposilite.plugin.api.Facade
import com.reposilite.shared.ErrorResponse
import com.reposilite.shared.badRequestError
import com.reposilite.shared.internalServerError
import com.reposilite.shared.notFoundError
import com.reposilite.storage.api.Location
import com.reposilite.token.AccessTokenPermission.MANAGER
import com.reposilite.token.AccessTokenSecurityProvider.generateSecret
import com.reposilite.token.AccessTokenType.PERSISTENT
import com.reposilite.token.api.AccessTokenDetails
import com.reposilite.token.api.AccessTokenDetailsDto
import com.reposilite.token.api.AccessTokenDto
import com.reposilite.token.api.AccessTokenLifecycleEvent
import com.reposilite.token.api.AccessTokenLifecycleEvent.Kind
import com.reposilite.token.api.AccessTokenLifecycleEvent.Kind.CREATED
import com.reposilite.token.api.AccessTokenLifecycleEvent.Kind.REMOVED
import com.reposilite.token.api.AccessTokenLifecycleEvent.Kind.UPDATED
import com.reposilite.token.api.CreateAccessTokenRequest
import com.reposilite.token.api.CreateAccessTokenResponse
import com.reposilite.token.api.SecretType
import com.reposilite.token.api.SecretType.ENCRYPTED
import com.reposilite.token.api.SecretType.RAW
import com.reposilite.token.api.UpdateAccessTokenRequest
import panda.std.Result
import panda.std.asSuccess
import panda.std.letIf
import java.nio.file.Path
import java.time.Clock
import java.time.LocalDate

class AccessTokenFacade internal constructor(
    private val journalist: Journalist,
    private val temporaryRepository: AccessTokenRepository,
    private val persistentRepository: AccessTokenRepository,
    private val exportService: ExportService,
    private val pluginExtensions: Extensions,
    private val clock: Clock
) : Facade, Journalist {

    internal val lifecycleEvents = Extensions(journalist)

    @Deprecated("Use saveToken to handle missing tokens")
    fun createAccessToken(request: CreateAccessTokenRequest): CreateAccessTokenResponse =
        saveToken(request).get()

    fun saveToken(request: CreateAccessTokenRequest): Result<CreateAccessTokenResponse, ErrorResponse> =
        tokenMutation {
            AccessToken.nameError(request.name)?.let { return badRequestError(it) }

            val existingToken = request.type.getRepository().findAccessTokenByName(request.name)
            val oppositeToken = request.type.getOppositeRepository().findAccessTokenByName(request.name)

            if (oppositeToken?.owner != null) return badRequestError("Cannot change the type of an owned token")

            val secret = request.secret ?: generateSecret()
            val encodedSecret =
                when (request.secretType) {
                    RAW -> AccessTokenSecurityProvider.encodeSecret(secret)
                    ENCRYPTED -> secret
                }

            val token = AccessToken(
                identifier = existingToken?.identifier ?: AccessTokenIdentifier(type = request.type),
                name = request.name,
                createdAt = LocalDate.now(clock),
                encryptedSecret = encodedSecret,
                description = request.description,
                expiresAt = request.expiresAt,
                owner = existingToken?.owner,
            )

            request.type.getRepository().saveToken(token).map { createdToken ->
                val routes = try {
                    oppositeToken?.let {
                        request.type.getOppositeRepository().deleteAccessToken(it.identifier)
                        notifyTokenChange(it.identifier, REMOVED)
                    }
                    syncPermissionsAndRoutes(createdToken.identifier, request.permissions, request.routes)
                } finally {
                    notifyTokenChange(createdToken.identifier, if (existingToken == null) CREATED else UPDATED)
                }

                CreateAccessTokenResponse(
                    accessToken = createdToken.toDto(),
                    permissions = request.permissions,
                    secret = secret,
                    routes = routes
                )
            }
        }

    fun updateAccessToken(name: String, request: UpdateAccessTokenRequest): Result<AccessTokenDetailsDto, ErrorResponse> =
        tokenMutation {
            val existing = getAccessToken(name) ?: return notFoundError("Token not found")
            val raw = getRawAccessTokenById(existing.identifier) ?: return notFoundError("Token not found")

            val updated = when {
                request.description == null && !request.updateExpiresAt -> raw.asSuccess()
                else -> raw.identifier.type.getRepository().saveToken(raw.copy(
                    description = request.description ?: raw.description,
                    expiresAt = if (request.updateExpiresAt) request.expiresAt else raw.expiresAt,
                ))
            }

            updated.map { token ->
                try {
                    syncPermissionsAndRoutes(token.identifier, request.permissions, request.routes)
                } finally {
                    notifyTokenChange(token.identifier, UPDATED)
                }
                getAccessTokenDetails(token.toDto())
            }
        }

    private inline fun <T> tokenMutation(block: () -> Result<T, ErrorResponse>): Result<T, ErrorResponse> =
        try {
            block()
        } catch (exception: Exception) {
            logger.exception(exception)
            internalServerError("Failed to update access token")
        }

    private fun syncPermissionsAndRoutes(
        identifier: AccessTokenIdentifier,
        permissions: Set<AccessTokenPermission>?,
        routeRequests: Set<CreateAccessTokenRequest.Route>?,
    ): Set<Route> {
        val repository = identifier.type.getRepository()
        permissions?.let {
            val currentPermissions = getPermissions(identifier)
            (currentPermissions - it).forEach { permission -> repository.deletePermission(identifier, permission) }
            (it - currentPermissions).forEach { permission -> repository.addPermission(identifier, permission) }
        }

        if (routeRequests == null) return getRoutes(identifier)

        val routes = routeRequests.flatMapTo(HashSet()) { route -> route.permissions.map { Route(route.path, it) } }
        val currentRoutes = getRoutes(identifier)
        (currentRoutes - routes).forEach { repository.deleteRoute(identifier, it) }
        (routes - currentRoutes).forEach { repository.addRoute(identifier, it) }
        return routes
    }

    @Deprecated("Use importToken to handle missing tokens")
    fun addAccessToken(accessTokenDetails: AccessTokenDetails): AccessTokenDto =
        importToken(accessTokenDetails).get()

    fun importToken(accessTokenDetails: AccessTokenDetails): Result<AccessTokenDto, ErrorResponse> =
        with (accessTokenDetails) {
            if (accessToken.owner != null) return badRequestError("Cannot import an owned token")

            saveToken(
                CreateAccessTokenRequest(
                    type = accessToken.identifier.type,
                    name = accessToken.name,
                    secretType = ENCRYPTED,
                    secret = accessToken.encryptedSecret,
                    description = accessToken.description,
                    expiresAt = accessToken.expiresAt,
                    permissions = permissions,
                    routes = routes.mapTo(mutableSetOf()) { CreateAccessTokenRequest.Route(it.path, setOf(it.permission)) }
                )
            ).map { it.accessToken }
        }

    fun exportToFile(toFile: Path): Path =
        getAccessTokens()
            .mapNotNull { getAccessTokenDetailsById(it.identifier) }
            .let { exportService.exportToFile(it, toFile) }

    fun importFromFile(fromFile: Path): Result<Collection<AccessTokenDetails>, Exception> =
        exportService.importFromFile(fromFile)

    fun secretMatches(id: AccessTokenIdentifier, secret: String): Boolean =
        getRawAccessTokenById(id)
            ?.let { AccessTokenSecurityProvider.matches(it.encryptedSecret, secret) }
            ?: false

    fun addPermission(identifier: AccessTokenIdentifier, permission: AccessTokenPermission): AccessTokenPermission =
        modifyToken(identifier) { addPermission(identifier, permission) }

    fun hasPermission(identifier: AccessTokenIdentifier, permission: AccessTokenPermission): Boolean =
        identifier.type.getRepository().findAccessTokenPermissionsById(identifier).contains(permission)

    @Deprecated("Use hasPermissionTo(identifier, repositoryName, gav, requiredPermission) for artifacts")
    fun hasPermissionTo(identifier: AccessTokenIdentifier, toPath: String, requiredPermission: RoutePermission): Boolean =
        hasRoutePermission(identifier, toPath, requiredPermission)

    fun hasPermissionTo(identifier: AccessTokenIdentifier, repositoryName: String, gav: Location, requiredPermission: RoutePermission): Boolean =
        hasRoutePermission(identifier, "/$repositoryName/$gav", requiredPermission)

    internal fun hasRoutePermission(identifier: AccessTokenIdentifier, path: String, requiredPermission: RoutePermission): Boolean =
        hasPermission(identifier, MANAGER) || getRoutes(identifier).any { it.hasPermissionTo(path, requiredPermission) }

    internal fun hasPermissionTo(token: AccessToken, path: String, permission: RoutePermission): Boolean =
        when (token.owner) {
            null -> hasRoutePermission(token.identifier, path, permission)
            else -> getRoutes(token.identifier).any { it.hasPermissionTo(path, permission) }
        }

    fun canSee(identifier: AccessTokenIdentifier, pathFragment: String): Boolean =
        hasPermission(identifier, MANAGER) || identifier.type.getRepository()
            .findAccessTokenRoutesById(identifier)
            .any { it.path.startsWith(pathFragment, ignoreCase = true) || pathFragment.startsWith(it.path) }

    fun deletePermission(identifier: AccessTokenIdentifier, permission: AccessTokenPermission) =
        modifyToken(identifier) { deletePermission(identifier, permission) }

    fun getPermissions(identifier: AccessTokenIdentifier): Set<AccessTokenPermission> =
        identifier.type.getRepository().findAccessTokenPermissionsById(identifier)

    fun addRoute(identifier: AccessTokenIdentifier, route: Route): Route =
        modifyToken(identifier) { addRoute(identifier, route) }

    fun deleteRoute(identifier: AccessTokenIdentifier, route: Route) =
        modifyToken(identifier) { deleteRoute(identifier, route) }

    fun deleteRoutesByPath(identifier: AccessTokenIdentifier, path: String) =
        modifyToken(identifier) { deleteRoutesByPath(identifier, path) }

    fun getRoutes(id: AccessTokenIdentifier): Set<Route> =
        id.type.getRepository().findAccessTokenRoutesById(id)

    fun updateToken(updatedToken: AccessTokenDto): AccessTokenDto? =
        updateTokenDetails(updatedToken).orNull()

    internal fun updateTokenDetails(updatedToken: AccessTokenDto): Result<AccessTokenDto, ErrorResponse> =
        tokenMutation {
            AccessToken.nameError(updatedToken.name)?.let { return badRequestError(it) }
            val current = getRawAccessTokenById(updatedToken.identifier) ?: return notFoundError("Token not found")
            val updated = current.copy(
                name = updatedToken.name,
                createdAt = updatedToken.createdAt,
                description = updatedToken.description
            )
            saveUpdatedToken(updated).map { it.toDto() }
        }

    private fun saveUpdatedToken(token: AccessToken): Result<AccessToken, ErrorResponse> =
        token.identifier.type.getRepository().saveToken(token)
            .peek { notifyTokenChange(it.identifier, UPDATED) }

    fun deleteToken(id: AccessTokenIdentifier): Result<Unit, ErrorResponse> =
        tokenMutation {
            getRawAccessTokenById(id)
                ?.let { modifyToken(id, REMOVED) { deleteAccessToken(id) } }
                ?.asSuccess()
                ?: notFoundError("Token not found")
        }

    fun regenerateAccessToken(accessTokenDto: AccessTokenDto, secret: String?, secretType: SecretType = RAW): Result<String, ErrorResponse> =
        tokenMutation {
            val rawSecret = secret ?: generateSecret()
            val encodedSecret = rawSecret.letIf(secretType == RAW) { AccessTokenSecurityProvider.encodeSecret(it) } // encode if not already encoded

            getRawAccessTokenById(accessTokenDto.identifier)
                ?.copy(encryptedSecret = encodedSecret)
                ?.let { saveUpdatedToken(it) }
                ?.map { rawSecret }
                ?: notFoundError("Token not found")
        }

    internal fun findActiveToken(id: AccessTokenIdentifier): AccessToken? =
        getRawAccessTokenById(id)?.takeUnless { it.isExpired(clock.instant()) }

    internal fun isExpired(token: AccessTokenDto): Boolean =
        token.isExpired(clock.instant())

    private fun getRawAccessTokenById(id: AccessTokenIdentifier): AccessToken? =
        id.type.getRepository().findAccessTokenById(id)

    fun getAccessTokenById(id: AccessTokenIdentifier): AccessTokenDto? =
        getRawAccessTokenById(id)?.toDto()

    internal fun getAccessTokenDetailsById(id: AccessTokenIdentifier): AccessTokenDetails? =
        getRawAccessTokenById(id)?.let { AccessTokenDetails(it, getPermissions(id), getRoutes(id)) }

    fun getAccessToken(name: String): AccessTokenDto? =
        (temporaryRepository.findAccessTokenByName(name) ?: persistentRepository.findAccessTokenByName(name))?.toDto()

    fun getAccessTokens(): Collection<AccessTokenDto> =
        (temporaryRepository.findAll() + persistentRepository.findAll()).map { it.toDto() }

    fun getAccessTokenDetails(token: AccessTokenDto): AccessTokenDetailsDto =
        AccessTokenDetailsDto.of(token, getPermissions(token.identifier), getRoutes(token.identifier))

    fun getAccessTokensDetails(): Collection<AccessTokenDetailsDto> =
        getAccessTokens().map { getAccessTokenDetails(it) }

    fun count(): Long =
        temporaryRepository.countAccessTokens() + persistentRepository.countAccessTokens()

    private inline fun <T> modifyToken(
        identifier: AccessTokenIdentifier,
        kind: Kind = UPDATED,
        block: AccessTokenRepository.() -> T
    ): T =
        identifier.type.getRepository().block().also { notifyTokenChange(identifier, kind) }

    private fun notifyTokenChange(identifier: AccessTokenIdentifier, kind: Kind) {
        val event = lifecycleEvents.emitEvent(AccessTokenLifecycleEvent(identifier, kind))
        pluginExtensions.emitEventSafely(event)
    }

    private fun AccessTokenType.getRepository(): AccessTokenRepository =
        if (this == PERSISTENT) persistentRepository else temporaryRepository

    private fun AccessTokenType.getOppositeRepository(): AccessTokenRepository =
        if (this == PERSISTENT) temporaryRepository else persistentRepository

    override fun getLogger(): Logger =
        journalist.logger

}
