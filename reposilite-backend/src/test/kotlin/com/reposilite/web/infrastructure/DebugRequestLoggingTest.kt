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

import com.reposilite.journalist.backend.InMemoryLogger
import com.reposilite.status.FailureFacade
import com.reposilite.status.infrastructure.FailureHandler
import io.javalin.Javalin
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

internal class DebugRequestLoggingTest {

    @Test
    fun `should log paths and content metadata without exposing request or response data`() {
        // given: debug logging and a route that echoes its input
        val logger = InMemoryLogger()
        val failures = FailureFacade(logger)
        val server = Javalin.create { config ->
            config.enableDebugRequestLogging(logger)
            config.routes.put("/settings/{name}") { ctx ->
                ctx.header("Set-Cookie", "session=private-cookie")
                ctx.res().setContentLengthLong(ctx.req().contentLengthLong)
                ctx.contentType("text/plain").result(ctx.body())
            }
            config.routes.get("/releases/{file}") { error("Failed to load artifact") }
            config.routes.exception(Exception::class.java, FailureHandler(failures))
        }.start("127.0.0.1", 0)

        try {
            // when: a request carries sensitive data
            val request = HttpRequest.newBuilder(URI("http://127.0.0.1:${server.port()}/settings/maven?key=private-query"))
                .header("Authorization", "private-header")
                .header("Content-Type", "text/plain; name=private-parameter")
                .PUT(HttpRequest.BodyPublishers.ofString("private-body"))
                .build()
            val client = HttpClient.newHttpClient()
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            assertThat(response.body()).isEqualTo("private-body")
            listOf("first.jar", "second.jar").forEach { file ->
                val broken = HttpRequest.newBuilder(request.uri().resolve("/releases/$file?key=private-query")).build()
                client.send(broken, HttpResponse.BodyHandlers.discarding())
            }
            val missing = HttpRequest.newBuilder(request.uri().resolve("/missing?key=private-query"))
                .header("Content-Type", "application/private-type")
                .build()
            assertThat(client.send(missing, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(404)
        } finally {
            server.stop()
        }

        // then: the logs retain the requested paths and failures stay distinct per artifact
        assertThat(logger.contains("PUT /settings/maven returned 200 in ")).isTrue()
        assertThat(logger.contains("route=/settings/{name}")).isTrue()
        assertThat(logger.contains("request=text/plain, 12 B")).isTrue()
        assertThat(logger.contains("response=text/plain, 12 B")).isTrue()
        assertThat(logger.contains("GET /missing returned 404 in ")).isTrue()
        assertThat(logger.contains("route=<unmatched> | request=other")).isTrue()
        assertThat(failures.getRecordedFailures().map { it.path })
            .containsExactlyInAnyOrder("/releases/first.jar", "/releases/second.jar")
        assertThat(logger.contains("private-")).isFalse()
    }

}
