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

import com.reposilite.plugin.api.Facade
import com.reposilite.token.RoutePermission

internal class UserFacade(private val repository: UserRepository) : Facade {

    fun saveUser(user: User) =
        repository.saveUser(user)

    fun saveTeam(team: Team) =
        repository.saveTeam(team)

    fun hasPermissionTo(id: UserId, path: String, permission: RoutePermission): Boolean {
        val (user, teams) = repository.findUserWithTeams(id) ?: return false
        if (!user.enabled) {
            return false
        }

        return user.routes.any { it.hasPermissionTo(path, permission) } ||
            teams.any { team -> team.routes.any { it.hasPermissionTo(path, permission) } }
    }

}
