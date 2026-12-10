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

package com.reposilite.token.api

import com.reposilite.plugin.api.Event
import com.reposilite.token.AccessTokenIdentifier

/**
 * Reports token creation, updates and explicit removal. Updates include secret and grant writes,
 * even when a write keeps the same value. Reaching the expiry timestamp does not emit an event.
 */
data class AccessTokenLifecycleEvent(
    val identifier: AccessTokenIdentifier,
    val kind: Kind
) : Event {

    enum class Kind {
        CREATED,
        UPDATED,
        REMOVED
    }

}
