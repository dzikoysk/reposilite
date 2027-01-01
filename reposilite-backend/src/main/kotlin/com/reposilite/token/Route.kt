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

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonFormat
import com.reposilite.shared.ErrorResponse
import com.reposilite.shared.badRequestError
import com.reposilite.token.api.CreateAccessTokenRequest
import com.reposilite.token.application.AccessTokenPlugin.Companion.MAX_ROUTE_LENGTH
import panda.std.Result
import panda.std.asSuccess

data class Route(
    val path: String,
    val permission: RoutePermission
) {

    companion object {
        internal fun validatePath(path: String): Result<Unit, ErrorResponse> =
            when {
                path.length > MAX_ROUTE_LENGTH -> badRequestError("Token route is too long")
                else -> Unit.asSuccess()
            }

        internal fun validatePaths(paths: Sequence<String>): Result<Unit, ErrorResponse> =
            when {
                paths.any { it.length > MAX_ROUTE_LENGTH } -> badRequestError("Token route is too long")
                else -> Unit.asSuccess()
            }
    }

    fun hasPermissionTo(toPath: String, requiredPermission: RoutePermission): Boolean =
        permission == requiredPermission && toPath.startsWith(path, ignoreCase = true)

}

internal fun Set<CreateAccessTokenRequest.Route>.toRoutes(): Set<Route> =
    flatMapTo(HashSet()) { route -> route.permissions.map { Route(route.path, it) } }

@JsonFormat(shape = JsonFormat.Shape.OBJECT)
enum class RoutePermission(val identifier: String, val shortcut: String) {

    READ("route:read", "r"),
    WRITE("route:write", "w");

    companion object {

        fun findRoutePermissionByIdentifier(identifier: String): Result<RoutePermission, String> =
            entries
                .firstOrNull { it.identifier == identifier }
                ?.asSuccess()
                ?: Result.error("Unknown permission identifier ($identifier) available options (${entries.joinToString { it.identifier }})")

        fun findRoutePermissionByShortcut(shortcut: String): Result<RoutePermission, String> =
            entries
                .firstOrNull { it.shortcut == shortcut }
                ?.asSuccess()
                ?: Result.error("Unknown permission shortcut ($shortcut) available options (${entries.joinToString { it.shortcut }})")

        @JsonCreator
        @JvmStatic
        fun fromObject(data: Map<String, String>): RoutePermission =
            findRoutePermissionByIdentifier(data["identifier"]!!).orThrow { IllegalArgumentException(it) }

    }

}
