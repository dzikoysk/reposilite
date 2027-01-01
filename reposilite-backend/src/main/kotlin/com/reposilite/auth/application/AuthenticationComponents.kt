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

package com.reposilite.auth.application

import com.reposilite.auth.AuthenticationFacade
import com.reposilite.auth.Authenticator
import com.reposilite.auth.AuthorizationService
import com.reposilite.auth.BasicAuthenticator
import com.reposilite.auth.LdapAuthenticator
import com.reposilite.journalist.Journalist
import com.reposilite.plugin.api.PluginComponents
import com.reposilite.status.FailureFacade
import com.reposilite.token.AccessTokenFacade
import com.reposilite.user.UserFacade
import panda.std.reactive.Reference
import java.time.Clock
import java.util.SortedSet

class AuthenticationComponents(
    private val journalist: Journalist,
    private val accessTokenFacade: AccessTokenFacade,
    private val failureFacade: FailureFacade,
    private val authenticationSettings: Reference<AuthenticationSettings>,
    private val disableUserPasswordAuthentication: Boolean = false,
    private val clock: Clock = Clock.systemUTC()
) : PluginComponents {

    private fun basicAuthenticator(): BasicAuthenticator =
        BasicAuthenticator(accessTokenFacade, clock)

    private fun ldapAuthenticator(): LdapAuthenticator =
        LdapAuthenticator(
            journalist = journalist,
            accessTokenFacade = accessTokenFacade,
            failureFacade = failureFacade,
            clock = clock,
            disableUserPasswordAuthentication = disableUserPasswordAuthentication,
            ldapSettings = authenticationSettings.computed { it.ldap },
        )

    private fun authenticators(): SortedSet<Authenticator> =
        sortedSetOf(
            Authenticator.priorityComparator,
            basicAuthenticator(),
            ldapAuthenticator()
        )

    internal fun authenticationFacade(users: UserFacade): AuthenticationFacade =
        AuthenticationFacade(
            authorization = AuthorizationService(accessTokenFacade, users),
            journalist = journalist,
            authenticators = authenticators(),
            accessTokenFacade = accessTokenFacade,
            bruteForceProtectionSettings = authenticationSettings.computed { it.bruteForceProtection },
            clock = clock
        )

}
