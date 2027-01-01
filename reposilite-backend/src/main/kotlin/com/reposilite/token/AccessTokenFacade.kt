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
import com.reposilite.shared.notFoundError
import com.reposilite.storage.api.Location
import com.reposilite.token.AccessTokenPermission.MANAGER
import com.reposilite.token.AccessTokenSecurityProvider.generateSecret
import com.reposilite.token.AccessTokenType.PERSISTENT
import com.reposilite.token.AccessTokenType.TEMPORARY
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
import panda.std.asError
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

    @Deprecated("Use saveToken to handle validation and storage errors")
    fun createAccessToken(request: CreateAccessTokenRequest): CreateAccessTokenResponse =
        saveToken(request).get()

    fun saveToken(request: CreateAccessTokenRequest): Result<CreateAccessTokenResponse, ErrorResponse> {
        val validation = Route.validatePaths(request.routes.asSequence().map { it.path })
            .flatMap { AccessToken.validateName(request.name) }
        if (validation.isErr) {
            return validation.error.asError()
        }

        val existingToken = request.type.getRepository().findAccessTokenByName(request.name)
        val oppositeToken = request.type.getOppositeRepository().findAccessTokenByName(request.name)

        if (existingToken?.owner != null || oppositeToken?.owner != null) {
            return badRequestError("Cannot replace an owned token")
        }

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
        )

        val routes = request.routes.toRoutes()

        return replaceToken(token, request.permissions, routes, oppositeToken?.identifier)
            .map { saved ->
                notifyTokenChange(saved.identifier, if (existingToken == null) CREATED else UPDATED)
                CreateAccessTokenResponse(saved.toDto(), request.permissions, routes, secret)
            }
    }

    private fun replaceToken(
        token: AccessToken,
        permissions: Set<AccessTokenPermission>,
        routes: Set<Route>,
        oppositeId: AccessTokenIdentifier?
    ): Result<AccessToken, ErrorResponse> {
        // Complete the persistent write first so a failure leaves temporary credentials intact.
        if (oppositeId?.type == PERSISTENT) {
            val removal = deleteToken(oppositeId)
            if (removal.isErr) {
                return removal.error.asError()
            }
        }

        val saved = token.identifier.type.getRepository().saveToken(token, permissions, routes)
        if (saved.isOk && oppositeId?.type == TEMPORARY) {
            val removal = deleteToken(oppositeId)
            if (removal.isErr && removal.error.status != 404) {
                return removal.error.asError()
            }
        }

        return saved
    }

    fun updateAccessToken(name: String, request: UpdateAccessTokenRequest): Result<AccessTokenDetailsDto, ErrorResponse> {
        val token = getRawAccessTokenByName(name) ?: return notFoundError("Token not found")

        return modifyToken(token.identifier) { updateToken(token.identifier, request) }
            .map { getAccessTokenDetails(it.toDto()) }
    }

    @Deprecated("Use importToken to handle validation and storage errors")
    fun addAccessToken(accessTokenDetails: AccessTokenDetails): AccessTokenDto =
        importToken(accessTokenDetails).get()

    fun importToken(accessTokenDetails: AccessTokenDetails): Result<AccessTokenDto, ErrorResponse> =
        with (accessTokenDetails) {
            if (accessToken.owner != null) {
                return badRequestError("Cannot import an owned token")
            }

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

    fun addPermission(identifier: AccessTokenIdentifier, permission: AccessTokenPermission): Result<AccessTokenPermission, ErrorResponse> =
        modifyToken(identifier) { addPermission(identifier, permission) }

    fun hasPermission(identifier: AccessTokenIdentifier, permission: AccessTokenPermission): Boolean =
        identifier.type.getRepository().findAccessTokenPermissionsById(identifier).contains(permission)

    @Deprecated("Use hasPermissionTo(identifier, repositoryName, gav, requiredPermission) for artifacts")
    fun hasPermissionTo(identifier: AccessTokenIdentifier, toPath: String, requiredPermission: RoutePermission): Boolean =
        hasRoutePermission(identifier, toPath, requiredPermission)

    fun hasPermissionTo(identifier: AccessTokenIdentifier, repositoryName: String, gav: Location, requiredPermission: RoutePermission): Boolean =
        hasRoutePermission(identifier, "/$repositoryName/$gav", requiredPermission)

    internal fun hasRoutePermission(identifier: AccessTokenIdentifier, path: String, requiredPermission: RoutePermission): Boolean =
        hasPermission(identifier, MANAGER) || hasExplicitRoute(identifier, path, requiredPermission)

    internal fun hasExplicitRoute(identifier: AccessTokenIdentifier, path: String, permission: RoutePermission): Boolean =
        getRoutes(identifier).any { it.hasPermissionTo(path, permission) }

    fun canSee(identifier: AccessTokenIdentifier, pathFragment: String): Boolean =
        hasPermission(identifier, MANAGER) || identifier.type.getRepository()
            .findAccessTokenRoutesById(identifier)
            .any { it.path.startsWith(pathFragment, ignoreCase = true) || pathFragment.startsWith(it.path) }

    fun deletePermission(identifier: AccessTokenIdentifier, permission: AccessTokenPermission): Result<Unit, ErrorResponse> =
        modifyToken(identifier) { deletePermission(identifier, permission) }

    fun getPermissions(identifier: AccessTokenIdentifier): Set<AccessTokenPermission> =
        identifier.type.getRepository().findAccessTokenPermissionsById(identifier)

    fun addRoute(identifier: AccessTokenIdentifier, route: Route): Result<Route, ErrorResponse> =
        modifyToken(identifier) { addRoute(identifier, route) }

    fun deleteRoute(identifier: AccessTokenIdentifier, route: Route): Result<Unit, ErrorResponse> =
        modifyToken(identifier) { deleteRoute(identifier, route) }

    fun replaceRoute(id: AccessTokenIdentifier, path: String, permissions: Set<RoutePermission>): Result<Unit, ErrorResponse> =
        modifyToken(id) { replaceRoute(id, path, permissions) }

    fun deleteRoutesByPath(identifier: AccessTokenIdentifier, path: String): Result<Unit, ErrorResponse> =
        modifyToken(identifier) { deleteRoutesByPath(identifier, path) }

    fun getRoutes(id: AccessTokenIdentifier): Set<Route> =
        id.type.getRepository().findAccessTokenRoutesById(id)

    @Deprecated("Use updateTokenDetails to handle validation and storage errors")
    fun updateToken(updatedToken: AccessTokenDto): AccessTokenDto? {
        val result = updateTokenDetails(updatedToken)
        return if (result.isErr && result.error.status == 404) null else result.get()
    }

    fun renameToken(id: AccessTokenIdentifier, name: String): Result<AccessTokenDto, ErrorResponse> =
        modifyToken(id) { updateToken(id, UpdateAccessTokenRequest(name = name)) }
            .map { it.toDto() }

    fun updateTokenDetails(updatedToken: AccessTokenDto): Result<AccessTokenDto, ErrorResponse> {
        val request = UpdateAccessTokenRequest(
            name = updatedToken.name,
            createdAt = updatedToken.createdAt,
            description = updatedToken.description
        )

        return modifyToken(updatedToken.identifier) { updateToken(updatedToken.identifier, request) }
            .map { it.toDto() }
    }

    fun deleteToken(id: AccessTokenIdentifier): Result<Unit, ErrorResponse> =
        modifyToken(id, REMOVED) { deleteAccessToken(id) }

    fun regenerateAccessToken(accessTokenDto: AccessTokenDto, secret: String?, secretType: SecretType = RAW): Result<String, ErrorResponse> {
        val rawSecret = secret ?: generateSecret()
        val encodedSecret = rawSecret.letIf(secretType == RAW) { AccessTokenSecurityProvider.encodeSecret(it) } // encode if not already encoded

        return modifyToken(accessTokenDto.identifier) { updateSecret(accessTokenDto.identifier, encodedSecret) }
            .map { rawSecret }
    }

    internal fun findActiveToken(id: AccessTokenIdentifier): AccessToken? =
        getRawAccessTokenById(id)?.takeUnless { it.isExpired(clock.instant()) }

    private fun getRawAccessTokenById(id: AccessTokenIdentifier): AccessToken? =
        id.type.getRepository().findAccessTokenById(id)

    fun getAccessTokenById(id: AccessTokenIdentifier): AccessTokenDto? =
        getRawAccessTokenById(id)?.toDto()

    internal fun getAccessTokenDetailsById(id: AccessTokenIdentifier): AccessTokenDetails? =
        getRawAccessTokenById(id)?.let { AccessTokenDetails(it, getPermissions(id), getRoutes(id)) }

    fun getAccessToken(name: String): AccessTokenDto? =
        getRawAccessTokenByName(name)?.toDto()

    private fun getRawAccessTokenByName(name: String): AccessToken? =
        temporaryRepository.findAccessTokenByName(name) ?: persistentRepository.findAccessTokenByName(name)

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
        block: AccessTokenRepository.() -> Result<T, ErrorResponse>
    ): Result<T, ErrorResponse> =
        identifier.type.getRepository()
            .block()
            .peek { notifyTokenChange(identifier, kind) }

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
