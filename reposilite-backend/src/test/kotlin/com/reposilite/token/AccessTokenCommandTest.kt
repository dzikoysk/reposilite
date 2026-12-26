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

import com.reposilite.ReposiliteJournalist
import com.reposilite.console.CommandContext
import com.reposilite.console.CommandStatus.FAILED
import com.reposilite.console.CommandStatus.SUCCEEDED
import com.reposilite.journalist.backend.InMemoryLogger
import com.reposilite.shared.ErrorResponse
import com.reposilite.token.application.AccessTokenComponents
import com.reposilite.token.infrastructure.ChModCommand
import com.reposilite.token.infrastructure.ChNameCommand
import com.reposilite.token.infrastructure.InMemoryAccessTokenRepository
import com.reposilite.token.infrastructure.KeygenCommand
import com.reposilite.token.infrastructure.RevokeCommand
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import panda.std.Result
import panda.std.ResultAssertions.assertOk
import picocli.CommandLine

internal class AccessTokenCommandTest {

    private val logger = ReposiliteJournalist(InMemoryLogger(), 0, testEnv = true, noColor = false)
    private val context = CommandContext(logger)
    private val storage = InMemoryAccessTokenRepository()
    private val repository = object : AccessTokenRepository by storage {
        override fun saveToken(accessToken: AccessToken): Result<AccessToken, ErrorResponse> {
            storage.deleteAccessToken(accessToken.identifier)
            return storage.saveToken(accessToken)
        }
    }
    private val components = AccessTokenComponents(logger, database = null)

    @Test
    fun `should fail generation when the token is deleted during save`() {
        // given: a token deleted just before the new secret is saved
        assertOk(storage.saveToken(AccessToken(name = "ci")))
        val command = KeygenCommand(components.accessTokenFacade(persistentRepository = repository))
        CommandLine(command).parseArgs("ci")

        // when: the command runs
        command.execute(context)

        // then: the command reports the missing token
        assertThat(context.status).isEqualTo(FAILED)
        assertThat(context.output()).containsExactly("Token not found")
        assertThat(storage.countAccessTokens()).isZero()
    }

    @Test
    fun `should fail rename when the token is deleted during save`() {
        // given: a token deleted just before the new name is saved
        val token = assertOk(storage.saveToken(AccessToken(name = "ci")))
        val command = ChNameCommand(components.accessTokenFacade(temporaryRepository = repository))
        CommandLine(command).parseArgs("ci", "new")

        // when: the command runs
        command.execute(context)

        // then: the command reports the missing token
        assertThat(context.status).isEqualTo(FAILED)
        assertThat(context.output()).containsExactly("Token 'ci' not found")
        assertThat(storage.findAccessTokenById(token.identifier)).isNull()
    }

    @Test
    fun `should change permissions without rewriting the token`() {
        // given: a repository where a full token save would delete the token
        val token = assertOk(storage.saveToken(AccessToken(name = "ci")))
        val facade = components.accessTokenFacade(temporaryRepository = repository)
        val command = ChModCommand(facade)
        CommandLine(command).parseArgs("ci", "m")

        // when: only the permissions change
        command.execute(context)

        // then: the grant changes and the credential remains intact
        assertThat(context.status).isEqualTo(SUCCEEDED)
        assertThat(storage.findAccessTokenById(token.identifier)).isEqualTo(token)
        assertThat(facade.getPermissions(token.identifier)).containsExactly(AccessTokenPermission.MANAGER)
    }

    @Test
    fun `should report a failed revocation`() {
        // given: a repository that cannot delete the token
        val token = assertOk(storage.saveToken(AccessToken(name = "ci")))
        val failing = object : AccessTokenRepository by storage {
            override fun deleteAccessToken(id: AccessTokenIdentifier) {
                error("Delete failed")
            }
        }
        val command = RevokeCommand(components.accessTokenFacade(temporaryRepository = failing))
        CommandLine(command).parseArgs("ci")

        // when: the token is revoked
        command.execute(context)

        // then: the command reports failure and the credential still exists
        assertThat(context.status).isEqualTo(FAILED)
        assertThat(storage.findAccessTokenById(token.identifier)).isEqualTo(token)
    }

}
