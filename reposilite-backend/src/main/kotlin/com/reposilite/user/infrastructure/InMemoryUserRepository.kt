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

package com.reposilite.user.infrastructure

import com.reposilite.user.Team
import com.reposilite.user.TeamId
import com.reposilite.user.User
import com.reposilite.user.UserId
import com.reposilite.user.UserRepository
import com.reposilite.user.UserWithTeams
import java.util.Set.copyOf

internal class InMemoryUserRepository : UserRepository {

    private val users = mutableMapOf<UserId, User>()
    private val teams = mutableMapOf<TeamId, Team>()

    @Synchronized
    override fun saveUser(user: User) {
        users[user.id] = user.copy(teams = copyOf(user.teams), routes = copyOf(user.routes))
    }

    @Synchronized
    override fun saveTeam(team: Team) {
        teams[team.id] = team.copy(routes = copyOf(team.routes))
    }

    @Synchronized
    override fun findUserWithTeams(id: UserId): UserWithTeams? =
        users[id]?.let { user -> UserWithTeams(user, user.teams.mapNotNull(teams::get)) }

}
