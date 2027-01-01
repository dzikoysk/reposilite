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

import com.reposilite.shared.ErrorResponse
import com.reposilite.token.api.UpdateAccessTokenRequest
import panda.std.Result

interface AccessTokenRepository {

    fun saveToken(
        accessToken: AccessToken,
        permissions: Set<AccessTokenPermission>? = null,
        routes: Set<Route>? = null
    ): Result<AccessToken, ErrorResponse>

    fun deleteAccessToken(id: AccessTokenIdentifier): Result<Unit, ErrorResponse>

    fun findAccessTokenById(id: AccessTokenIdentifier): AccessToken?

    fun findAccessTokenByName(name: String): AccessToken?

    fun updateToken(id: AccessTokenIdentifier, request: UpdateAccessTokenRequest): Result<AccessToken, ErrorResponse>

    fun updateSecret(id: AccessTokenIdentifier, encryptedSecret: String): Result<Unit, ErrorResponse>

    fun addPermission(id: AccessTokenIdentifier, permission: AccessTokenPermission): Result<AccessTokenPermission, ErrorResponse>

    fun deletePermission(id: AccessTokenIdentifier, permission: AccessTokenPermission): Result<Unit, ErrorResponse>

    fun findAccessTokenPermissionsById(id: AccessTokenIdentifier): Set<AccessTokenPermission>

    fun addRoute(id: AccessTokenIdentifier, route: Route): Result<Route, ErrorResponse>

    fun deleteRoute(id: AccessTokenIdentifier, route: Route): Result<Unit, ErrorResponse>

    fun replaceRoute(id: AccessTokenIdentifier, path: String, permissions: Set<RoutePermission>): Result<Unit, ErrorResponse>

    fun deleteRoutesByPath(id: AccessTokenIdentifier, path: String): Result<Unit, ErrorResponse> =
        replaceRoute(id, path, emptySet())

    fun findAccessTokenRoutesById(id: AccessTokenIdentifier): Set<Route>

    fun findAll(): Collection<AccessToken>

    fun countAccessTokens(): Long

}
