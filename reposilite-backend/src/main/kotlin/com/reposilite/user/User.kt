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

import com.reposilite.token.Route
import java.util.UUID

@JvmInline
value class UserId(val value: UUID)

internal data class User(
    val id: UserId,
    val name: String,
    val enabled: Boolean = true,
    val teams: Set<TeamId> = emptySet(),
    val routes: Set<Route> = emptySet()
)
