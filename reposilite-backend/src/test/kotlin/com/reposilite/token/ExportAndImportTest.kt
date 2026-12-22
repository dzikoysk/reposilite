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
import com.reposilite.console.CommandStatus.SUCCEEDED
import com.reposilite.journalist.backend.InMemoryLogger
import com.reposilite.token.AccessTokenPermission.MANAGER
import com.reposilite.token.RoutePermission.READ
import com.reposilite.token.api.AccessTokenDetails
import com.reposilite.token.specification.AccessTokenSpecification
import com.reposilite.user.UserId
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import panda.std.ResultAssertions.assertError
import panda.std.ResultAssertions.assertOk
import java.time.Instant
import java.util.UUID
import kotlin.io.path.exists

internal class ExportAndImportTest : AccessTokenSpecification() {

    @Test
    fun `should keep ownership out of token exports`() {
        // given: a token with an owner
        val owner = UserId(UUID.randomUUID())
        val token = AccessToken(name = "ci", owner = owner)
        val details = AccessTokenDetails(token, emptySet(), emptySet())

        // when: the token is exported
        val file = ExportService().exportToFile(listOf(details), workingDirectory.resolve("tokens.json"))

        // then: the token cannot be restored as a standalone credential
        assertThat(assertOk(accessTokenFacade.importFromFile(file))).isEmpty()
        assertThat(assertError(accessTokenFacade.importToken(details)).status).isEqualTo(400)
        assertThat(accessTokenFacade.getAccessToken(token.name)).isNull()
        assertThat(token.toDto()).isEqualTo(token.copy(owner = null).toDto())
    }

    @Test
    fun `should preserve expiry when importing a standalone token`() {
        // given: an exported token with a limited lifetime
        val token = AccessToken(name = "ci", expiresAt = Instant.parse("2099-01-01T00:00:00Z"))
        val details = AccessTokenDetails(token, emptySet(), emptySet())

        // when: the token is imported
        val imported = assertOk(accessTokenFacade.importToken(details))

        // then: it retains its original expiration
        assertThat(imported.expiresAt).isEqualTo(token.expiresAt)
    }

    @Test
    fun `should export and import tokens`() {
        // given: a facade with 3 tokens
        val tokens = List(3) { createToken("token-$it", "secret-$it") }
            .forEach {
                assertOk(accessTokenFacade.addPermission(it.identifier, MANAGER))
                assertOk(accessTokenFacade.addRoute(it.identifier, Route("/test", READ)))
            }
            .let { accessTokenFacade.getAccessTokens() }
            .map { accessTokenFacade.getAccessTokenDetailsById(it.identifier)!! }

        val fileName = "test.json"
        val journalist = ReposiliteJournalist(InMemoryLogger(), 0, testEnv = true, noColor = false)
        val context = CommandContext(journalist)

        // when: tokens are exported to file
        val exportCommand = ExportTokensCommand(workingDirectory, accessTokenFacade).also { it.name = fileName }
        exportCommand.execute(context)

        // then: tokens were successfully exported
        assertThat(context.status).isEqualTo(SUCCEEDED)
        assertThat(context.output()).containsExactly("Standalone tokens have been exported to ${workingDirectory.resolve(fileName)} in JSON format.")
        assertThat(workingDirectory.resolve(fileName).exists()).isTrue

        // given: a facade without tokens
        deleteAllTokens()

        // when: exported tokens are imported from the given file
        val importCommand = ImportTokensCommand(workingDirectory, accessTokenFacade).also { it.name = fileName }
        importCommand.execute(context)

        // then: the imported tokens match the old ones
        assertThat(context.status).isEqualTo(SUCCEEDED)

        tokens.forEach {
            val token = accessTokenFacade.getAccessTokenDetailsById(accessTokenFacade.getAccessToken(it.accessToken.name)!!.identifier)!!
            assertThat(token.accessToken.copy(identifier = it.accessToken.identifier)).isEqualTo(it.accessToken)
            assertThat(token.permissions).isEqualTo(it.permissions)
            assertThat(token.routes).isEqualTo(it.routes)
        }

        for (message in context.output()) {
            println(message)
        }
    }

}
