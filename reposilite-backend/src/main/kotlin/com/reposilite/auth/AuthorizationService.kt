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

import com.reposilite.token.AccessTokenFacade
import com.reposilite.token.AccessTokenIdentifier
import com.reposilite.token.RoutePermission
import com.reposilite.user.UserFacade

internal class AuthorizationService(
    private val tokens: AccessTokenFacade,
    private val users: UserFacade
) {

    fun hasPermissionTo(principal: Principal, path: String, permission: RoutePermission): Boolean =
        when (principal) {
            is Principal.User -> users.hasPermissionTo(principal.id, path, permission)
            is Principal.Token -> hasPermissionTo(principal.id, path, permission)
        }

    private fun hasPermissionTo(id: AccessTokenIdentifier, path: String, permission: RoutePermission): Boolean {
        val token = tokens.findActiveToken(id) ?: return false
        val owner = token.owner ?: return tokens.hasRoutePermission(id, path, permission)

        return tokens.hasExplicitRoute(id, path, permission) && users.hasPermissionTo(owner, path, permission)
    }

}
