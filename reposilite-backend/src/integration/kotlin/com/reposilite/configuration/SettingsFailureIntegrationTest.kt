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

package com.reposilite.configuration

import com.reposilite.ExperimentalLocalSpecificationJunitExtension
import com.reposilite.ReposiliteParameters
import com.reposilite.configuration.specification.SettingsIntegrationSpecification
import com.reposilite.journalist.Channel
import com.reposilite.journalist.backend.InMemoryLogger
import com.reposilite.journalist.tinylog.TinyLogLogger
import com.reposilite.journalist.tinylog.TinyLogWriter
import com.reposilite.maven.application.MavenSettings
import com.reposilite.maven.application.MirrorCredentials
import com.reposilite.maven.application.MirroredRepositorySettings
import com.reposilite.maven.application.RepositorySettings
import com.reposilite.status.FailureFacade
import io.javalin.http.HttpStatus.INTERNAL_SERVER_ERROR
import io.javalin.http.HttpStatus.OK
import kong.unirest.core.HttpResponse
import kong.unirest.core.Unirest
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.slf4j.LoggerFactory

@ExtendWith(ExperimentalLocalSpecificationJunitExtension::class)
internal class SettingsFailureIntegrationTest : SettingsIntegrationSpecification() {

    override fun overrideParameters(parameters: ReposiliteParameters) {
        // Capture application errors and Exposed diagnostics through the same Tinylog writer.
        parameters.testEnv = false
        parameters.disableInteractiveConsole = true
    }

    @Test
    fun `should not expose mirror credentials when the database rejects settings`() {
        // given: an incompatible column makes H2 quote rejected settings in its error
        assertSuccessResponse(OK, saveMirrorCredentials("initial-secret"))
        transaction(reposilite.database) {
            exec("UPDATE settings SET content = '0'")
            exec("ALTER TABLE settings ALTER COLUMN content INT")
        }

        val logs = InMemoryLogger(Channel.ALL)
        val subscription = TinyLogLogger(Channel.ALL, logs)

        try {
            // when: both an update and an insert fail
            val update = saveMirrorCredentials("synthetic-secret")
            transaction(reposilite.database) { exec("DELETE FROM settings") }
            val insert = saveMirrorCredentials("synthetic-secret")
            LoggerFactory.getLogger(javaClass).debug("debug-control")

            // then: responses, logs and recorded failures omit the rejected settings
            listOf(update, insert).forEach {
                assertErrorResponse(INTERNAL_SERVER_ERROR, it)
                assertThat(it.body.orEmpty()).doesNotContain("synthetic-secret")
            }
            assertThat(logs.contains("debug-control")).isTrue()
            assertThat(logs.contains("SQL state: 22018")).isTrue()
            assertThat(logs.contains("synthetic-secret")).isFalse()

            val failures = useFacade<FailureFacade>()
            assertThat(failures.getFailuresCount()).isEqualTo(2)
            assertThat(failures.getFailures()).isNotEmpty.allSatisfy {
                assertThat(it).contains("SQL state: 22018").doesNotContain("synthetic-secret")
            }
        } finally {
            TinyLogWriter.unsubscribe(subscription.subscriberId)
        }
    }

    private fun saveMirrorCredentials(password: String): HttpResponse<String> {
        val (name, secret) = useDefaultManagementToken()
        val mirror = MirroredRepositorySettings(
            reference = "http://localhost/releases",
            authorization = MirrorCredentials(login = "synthetic-login", password = password)
        )

        val repository = RepositorySettings(id = "mirror", proxied = listOf(mirror))
        return Unirest.put("$base/api/settings/domain/maven")
            .basicAuth(name, secret)
            .body(MavenSettings(repositories = listOf(repository)))
            .asString()
    }

}
