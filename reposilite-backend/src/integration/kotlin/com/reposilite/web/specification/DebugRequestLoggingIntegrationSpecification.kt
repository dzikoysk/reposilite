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

package com.reposilite.web.specification

import com.reposilite.ReposiliteParameters
import com.reposilite.configuration.local.LocalConfiguration
import com.reposilite.configuration.shared.infrastructure.SHARED_CONFIGURATION_FILE
import com.reposilite.configuration.specification.SettingsIntegrationSpecification
import com.reposilite.journalist.Channel
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import panda.std.reactive.ReferenceUtils
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit.SECONDS

internal abstract class DebugRequestLoggingIntegrationSpecification : SettingsIntegrationSpecification() {

    private val logs = CopyOnWriteArrayList<String>()
    private var subscription = 0
    private var console: WebSocket? = null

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
    fun closeConsoleAndStopCollectingLogs() {
        console?.abort()
        reposilite.journalist.unsubscribe(subscription)
    }

    protected fun authenticateAndCloseConsole(name: String, secret: String, queryToken: String, closeReason: String) {
        val reply = CompletableFuture<Unit>()
        val webSocket = HttpClient.newHttpClient()
            .newWebSocketBuilder()
            .buildAsync(
                URI("ws://localhost:${reposilite.parameters.port}/api/console/sock?token=$queryToken"),
                object : WebSocket.Listener {
                    override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                        reply.complete(Unit)
                        return super.onText(webSocket, data, last)
                    }
                }
            )
            .get(5, SECONDS)

        console = webSocket
        webSocket.sendText("Authorization:$name:$secret", true).get(5, SECONDS)
        reply.get(5, SECONDS)
        webSocket.sendClose(WebSocket.NORMAL_CLOSURE, closeReason).get(5, SECONDS)
    }

    protected fun basicCredentials(name: String, secret: String): String =
        Base64.getEncoder().encodeToString("$name:$secret".toByteArray())

    // The response can arrive before Javalin logs it.
    protected fun awaitLog(vararg fragments: String) {
        val deadline = System.nanoTime() + SECONDS.toNanos(5)

        while (logs.none { log -> fragments.all { it in log } }) {
            assertThat(System.nanoTime())
                .describedAs("Missing log entry with ${fragments.toList()}")
                .isLessThan(deadline)
            Thread.sleep(10)
        }
    }

    protected fun assertNotLogged(vararg values: String) {
        assertThat(logs).isNotEmpty.allSatisfy { assertThat(it).doesNotContain(*values) }
    }

}
