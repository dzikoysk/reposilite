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

@file:Suppress("FunctionName")

package com.reposilite.web

import com.reposilite.RecommendedLocalSpecificationJunitExtension
import com.reposilite.ReposiliteParameters
import com.reposilite.ReposiliteSpecification
import com.reposilite.configuration.local.LocalConfiguration
import com.reposilite.configuration.shared.infrastructure.SHARED_CONFIGURATION_FILE
import com.reposilite.journalist.Channel
import com.reposilite.maven.application.MavenSettings
import com.reposilite.maven.application.MirrorCredentials
import com.reposilite.maven.application.MirroredRepositorySettings
import com.reposilite.maven.application.RepositorySettings
import io.javalin.http.HttpStatus.OK
import io.javalin.http.HttpStatus.UNAUTHORIZED
import kong.unirest.core.Unirest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import panda.std.reactive.ReferenceUtils
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit.SECONDS

private const val SYNTHETIC_SECRET = "synthetic-debug-secret"

@ExtendWith(RecommendedLocalSpecificationJunitExtension::class)
internal class DebugRequestLoggingIntegrationTest : ReposiliteSpecification() {

    private val logs = CopyOnWriteArrayList<String>()
    private var subscription = 0

    override fun overrideParameters(parameters: ReposiliteParameters) {
        // Isolate request logs from SQL logging.
        parameters.sharedConfigurationPath = parameters.workingDirectory.resolve(SHARED_CONFIGURATION_FILE)
        // Use the application logger so subscribers see request logs.
        parameters.testEnv = false
        parameters.disableInteractiveConsole = true
    }

    override fun overrideLocalConfiguration(localConfiguration: LocalConfiguration) {
        ReferenceUtils.setValue(localConfiguration.debugEnabled, true)
    }

    @BeforeEach
    fun collectLogs() {
        reposilite.journalist.setVisibleThreshold(Channel.ALL)
        subscription = reposilite.journalist.subscribe { logs.add(it.value) }
    }

    @AfterEach
    fun stopCollectingLogs() {
        reposilite.journalist.unsubscribe(subscription)
    }

    @Test
    fun `should not log mirror credentials when settings are saved and fetched`() {
        // given: maven settings with a mirror that requires credentials
        val (name, secret) = useDefaultManagementToken()
        val mirror = MirroredRepositorySettings(
            reference = "http://localhost:1/releases",
            authorization = MirrorCredentials(login = "synthetic-login", password = SYNTHETIC_SECRET)
        )
        val repository = RepositorySettings(id = "mirrored", proxied = listOf(mirror))
        val settings = MavenSettings(repositories = listOf(repository))

        // when: settings are saved and fetched
        val updateResponse = Unirest.put("$base/api/settings/domain/maven")
            .basicAuth(name, secret)
            .body(settings)
            .asEmpty()
        val fetchResponse = Unirest.get("$base/api/settings/domain/maven")
            .basicAuth(name, secret)
            .asString()

        // then: only the route template is logged for both requests
        assertSuccessResponse(OK, updateResponse)
        assertSuccessResponse(OK, fetchResponse) { assertThat(it).contains(SYNTHETIC_SECRET) }
        awaitLog("PUT /api/settings/domain/{name} from ")
        awaitLog("PUT /api/settings/domain/{name} returned 200")
        awaitLog("GET /api/settings/domain/{name} returned 200")
        assertNotLogged("/api/settings/domain/maven", SYNTHETIC_SECRET, "synthetic-login", secret, basicCredentials(name, secret))
    }

    @Test
    fun `should omit request data when authorization fails`() {
        // when: a rejected request carries credentials
        val response = Unirest.post("$base/api/$SYNTHETIC_SECRET-path")
            .header("Authorization", "Bearer $SYNTHETIC_SECRET-authorization")
            .header("X-Synthetic", "$SYNTHETIC_SECRET-header")
            .header("Cookie", "session=$SYNTHETIC_SECRET-cookie")
            .queryString("token", "$SYNTHETIC_SECRET-query")
            .field("password", "$SYNTHETIC_SECRET-form")
            .asEmpty()

        // then: the access, error and request logs omit the supplied values
        assertErrorResponse(UNAUTHORIZED, response)
        awaitLog("ERR RESULT | POST ", "errored with 401")
        awaitLog("POST ", " returned 401")
        assertNotLogged(SYNTHETIC_SECRET)
    }

    @Test
    fun `should not log websocket messages and close reasons`() {
        // given: a remote console client
        val (name, secret) = useDefaultManagementToken()
        val authenticated = CompletableFuture<Unit>()
        val webSocket = HttpClient.newHttpClient()
            .newWebSocketBuilder()
            .buildAsync(
                URI("ws://localhost:${reposilite.parameters.port}/api/console/sock?token=$SYNTHETIC_SECRET-query"),
                object : WebSocket.Listener {
                    override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                        authenticated.complete(Unit)
                        return super.onText(webSocket, data, last)
                    }
                }
            )
            .get(5, SECONDS)

        try {
            // when: the client authenticates and closes the connection
            webSocket.sendText("Authorization:$name:$secret", true).get(5, SECONDS)
            authenticated.get(5, SECONDS)
            webSocket.sendClose(WebSocket.NORMAL_CLOSURE, "$SYNTHETIC_SECRET-reason").get(5, SECONDS)

            // then: only the connection lifecycle is logged
            awaitLog("WS | /api/console/sock connected")
            awaitLog("WS | /api/console/sock closed with status 1000")
            assertNotLogged(SYNTHETIC_SECRET, secret)
        } finally {
            webSocket.abort()
        }
    }

    private fun basicCredentials(name: String, secret: String): String =
        Base64.getEncoder().encodeToString("$name:$secret".toByteArray())

    // The response can arrive before Javalin logs it.
    private fun awaitLog(vararg fragments: String) {
        val deadline = System.nanoTime() + SECONDS.toNanos(5)

        while (logs.none { log -> fragments.all { it in log } }) {
            assertThat(System.nanoTime())
                .describedAs("Missing log entry with ${fragments.toList()}")
                .isLessThan(deadline)
            Thread.sleep(10)
        }
    }

    private fun assertNotLogged(vararg values: String) {
        assertThat(logs).isNotEmpty.allSatisfy { assertThat(it).doesNotContain(*values) }
    }

}
