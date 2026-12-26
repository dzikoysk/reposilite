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

package com.reposilite.web.application

import com.reposilite.journalist.backend.InMemoryLogger
import com.reposilite.status.FailureFacade
import com.reposilite.status.infrastructure.FailureHandler
import com.reposilite.web.infrastructure.enableDebugRequestLogging
import io.javalin.Javalin
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

internal class DebugLoggingTest {

    @Test
    fun `should log the matched route without request or response data`() {
        // given: debug logging and a route that echoes its input
        val logger = InMemoryLogger()
        val failures = FailureFacade(logger)
        val server = Javalin.create { config ->
            config.enableDebugRequestLogging(logger)
            config.routes.put("/settings/{name}") { ctx -> ctx.result(ctx.body()) }
            config.routes.get("/broken/{name}") { error("Failed to load settings") }
            config.routes.exception(Exception::class.java, FailureHandler(failures))
        }.start("127.0.0.1", 0)

        try {
            // when: a request carries sensitive data
            val request = HttpRequest.newBuilder(URI("http://127.0.0.1:${server.port()}/settings/private-name?key=private-query"))
                .header("Authorization", "private-header")
                .PUT(HttpRequest.BodyPublishers.ofString("private-body"))
                .build()
            val client = HttpClient.newHttpClient()
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            assertThat(response.body()).isEqualTo("private-body")
            val broken = HttpRequest.newBuilder(request.uri().resolve("/broken/private-name")).build()
            client.send(broken, HttpResponse.BodyHandlers.discarding())
            val missing = HttpRequest.newBuilder(request.uri().resolve("/private-missing")).build()
            assertThat(client.send(missing, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(404)
        } finally {
            server.stop()
        }

        // then: only the route template, status and timing are recorded
        assertThat(logger.contains("PUT /settings/{name} returned 200 in ")).isTrue()
        assertThat(logger.contains("GET <unmatched> returned 404 in ")).isTrue()
        assertThat(failures.getRecordedFailures().single().path).isEqualTo("/broken/{name}")
        assertThat(logger.contains("private-")).isFalse()
    }

}
