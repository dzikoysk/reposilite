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

package com.reposilite.web.infrastructure

import com.reposilite.journalist.Channel
import com.reposilite.journalist.backend.PublisherLogger
import io.javalin.Javalin
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.SECONDS

internal class DebugRequestLoggingTest {

    private val logs = LinkedBlockingQueue<String>()
    private val message = CompletableFuture<String>()
    private val server = Javalin.create { config ->
        val logger = PublisherLogger(Channel.ALL)
        logger.subscribe { logs.add(it.value) }
        config.enableDebugRequestLogging(logger)
        config.routes.put("/settings/{name}") { ctx ->
            ctx.header("Set-Cookie", "session=private-cookie")
            ctx.header("Content-Encoding", "identity")
            ctx.header("Cache-Control", "no-store, no-transform")
            ctx.contentType("application/json").result("""{"token":"private-response"}""")
        }
        config.routes.ws("/console") { ws -> ws.onMessage { message.complete(it.message()) } }
    }.start("127.0.0.1", 0)

    @AfterEach
    fun stopServer() {
        server.stop()
    }

    @Test
    fun `should log request diagnostics without credentials or payloads`() {
        // given: a settings request with sensitive headers, query parameters and body
        val request = HttpRequest.newBuilder(URI("http://127.0.0.1:${server.port()}/settings/maven?key=private-query"))
            .header("Authorization", "Bearer private-token")
            .header("Cookie", "session=private-cookie")
            .header("Content-Type", "text/plain; charset=UTF-8")
            .PUT(HttpRequest.BodyPublishers.ofString("private-body"))
            .build()

        // when: the server returns a sensitive response
        val response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString())

        // then: only the path and selected metadata are logged
        assertThat(response.body()).contains("private-response")
        assertThat(logs.poll(5, SECONDS))
            .contains("PUT /settings/maven returned 200", "route=/settings/{name}", "Authorization=[redacted]")
            .containsIgnoringCase("request=text/plain; charset=UTF-8, 12 B")
            .contains("response=application/json", "encoding=identity", "cache=no-store, no-transform")
            .doesNotContain("private-")
    }

    @Test
    fun `should log WebSocket connections without messages or close reasons`() {
        // given: a remote console connection
        val socket = HttpClient.newHttpClient().newWebSocketBuilder()
            .buildAsync(URI("ws://127.0.0.1:${server.port()}/console?key=private-query"), object : WebSocket.Listener {})
            .get(5, SECONDS)

        // when: the client sends credentials and closes the connection
        socket.sendText("Authorization:manager:private-secret", true).get(5, SECONDS)
        socket.sendClose(WebSocket.NORMAL_CLOSURE, "private-reason").get(5, SECONDS)

        // then: only the connection lifecycle is logged
        assertThat(message.get(5, SECONDS)).isEqualTo("Authorization:manager:private-secret")
        assertThat(logs.poll(5, SECONDS)).isEqualTo("WS | /console connected")
        assertThat(logs.poll(5, SECONDS)).isEqualTo("WS | /console closed with status 1000")
    }

}
