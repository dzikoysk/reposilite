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
import panda.std.Result
import panda.std.asSuccess

interface AccessTokenRepository {

    @Suppress("DEPRECATION")
    fun saveToken(accessToken: AccessToken): Result<AccessToken, ErrorResponse> =
        saveAccessToken(accessToken).asSuccess()

    @Deprecated("Use saveToken to handle missing tokens")
    fun saveAccessToken(accessToken: AccessToken): AccessToken

    fun deleteAccessToken(id: AccessTokenIdentifier)

    fun findAccessTokenById(id: AccessTokenIdentifier): AccessToken?

    fun findAccessTokenByName(name: String): AccessToken?

    fun addPermission(id: AccessTokenIdentifier, permission: AccessTokenPermission): AccessTokenPermission

    fun deletePermission(id: AccessTokenIdentifier, permission: AccessTokenPermission)

    fun findAccessTokenPermissionsById(id: AccessTokenIdentifier): Set<AccessTokenPermission>

    fun addRoute(id: AccessTokenIdentifier, route: Route): Route

    fun deleteRoute(id: AccessTokenIdentifier, route: Route)

    fun deleteRoutesByPath(id: AccessTokenIdentifier, path: String)

    fun findAccessTokenRoutesById(id: AccessTokenIdentifier): Set<Route>

    fun findAll(): Collection<AccessToken>

    fun countAccessTokens(): Long

}
