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

package com.reposilite.maven

import com.reposilite.RecommendedLocalSpecificationJunitExtension
import com.reposilite.RecommendedRemoteSpecificationJunitExtension
import com.reposilite.maven.api.LookupRequest
import com.reposilite.maven.specification.MavenIntegrationSpecification
import com.reposilite.storage.api.toLocation
import io.javalin.http.HttpStatus.BAD_GATEWAY
import io.javalin.http.HttpStatus.BAD_REQUEST
import io.javalin.http.HttpStatus.NOT_FOUND
import java.io.ByteArrayOutputStream
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import kong.unirest.core.HeaderNames.CONTENT_LENGTH
import kong.unirest.core.HeaderNames.CONTENT_TYPE
import kong.unirest.core.Unirest.get
import kong.unirest.core.Unirest.head
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(RecommendedLocalSpecificationJunitExtension::class)
internal class LocalMavenMirrorsIntegrationTest : MavenMirrorsIntegrationTest()

@ExtendWith(RecommendedRemoteSpecificationJunitExtension::class)
internal class RemoteMavenMirrorsIntegrationTest : MavenMirrorsIntegrationTest()

internal abstract class MavenMirrorsIntegrationTest : MavenIntegrationSpecification() {

    @Test
    fun `should proxy remote file`() {
        // given: a remote server and artifact
        useProxiedHost("com/reposilite/remote.jar", "content") { gav, content ->
            // when: non-existing file is requested
            val notFoundResponse = get("$base/proxied/not/found.jar").asString()

            // then: service responds with 404 status page
            assertThat(notFoundResponse.status).isEqualTo(NOT_FOUND.code)
            assertThat(notFoundResponse.body)
                .contains("<title>Reposilite - 404 Not Found</title>")
                .contains("404︱</span>Resource not found")

            // when: file that exists in remote repository is requested
            val response = get("$base/proxied/$gav").asString()

            // then: service responds with its content
            assertThat(response.body).isEqualTo(content)
            assertThat(response.isSuccess).isTrue
        }
    }

    @Test
    fun `should not proxy file with forbidden extension`() {
        // given: a remote server and artifact
        useProxiedHost("com/reposilite/remote.file", "content") { gav, _ ->
            // when: file that exists in remote repository is requested
            val response = get("$base/proxied/$gav").asString()
            // then: service responds with 404 status page as .file extension is not allowed
            assertThat(response.isSuccess).isFalse
        }
    }

    @Test
    fun `should preserve the upstream request target and skip blocked groups`() {
        // given: a mirror that records every request and can serve either group
        val requests = ConcurrentLinkedQueue<String>()
        val upstream = startProxiedHost(blockedGroups = listOf("com.blocked")) { config ->
            config.routes.before { ctx -> requests.add("${ctx.method()} ${ctx.req().requestURI}") }
            config.routes.head("/releases/<gav>") { ctx -> ctx.contentType("application/java-archive") }
            config.routes.get("/releases/<gav>") { ctx -> ctx.result(ctx.pathParam("gav")) }
        }

        try {
            // when: an allowed artifact has a literal percent sequence in its name
            val allowed = get("$base/proxied/com/example/notes%2520draft.jar").asString()

            // then: HEAD and GET preserve the exact upstream path and return the intended artifact
            assertThat(allowed.status).isEqualTo(200)
            assertThat(allowed.body).isEqualTo("com/example/notes%20draft.jar")
            assertThat(requests).containsExactly(
                "HEAD /releases/com/example/notes%2520draft.jar",
                "GET /releases/com/example/notes%2520draft.jar",
            )

            // when: the client requests an artifact from a blocked group
            requests.clear()
            val blocked = get("$base/proxied/com/blocked/notes.jar").asString()

            // then: the request stops before it reaches the upstream
            assertThat(blocked.status).isEqualTo(NOT_FOUND.code)
            assertThat(requests).isEmpty()

            // when: the client hides the blocked group behind a current-directory segment
            val dotted = get("$base/proxied/com/./blocked/notes.jar").asString()
            val encodedDot = get("$base/proxied/com/%2E/blocked/notes.jar").asString()

            // then: both requests are rejected before they reach the upstream
            assertThat(dotted.status).isEqualTo(BAD_REQUEST.code)
            assertThat(encodedDot.status).isEqualTo(BAD_REQUEST.code)
            assertThat(requests).isEmpty()
        } finally {
            upstream.stop()
        }
    }

    @Test
    fun `should stream a decoded mirror response when HEAD describes different bytes`() {
        // given: an upstream whose HEAD length differs from the gzip-decoded GET body
        val gav = "com/reposilite/encoded.pom"
        val content = "<project/>".repeat(4096).toByteArray()
        val encoded = ByteArrayOutputStream().use { output ->
            GZIPOutputStream(output).use { it.write(content) }
            output.toByteArray()
        }
        val upstream = startProxiedHost { config ->
            config.routes.head("/releases/$gav") { ctx -> ctx.header(CONTENT_LENGTH, "3") }
            config.routes.get("/releases/$gav") { ctx -> ctx.header("Content-Encoding", "x-gzip").result(encoded) }
        }

        try {
            // when: the artifact is streamed through a mirror that does not store files
            val streamed = get("$base/proxied/$gav").asBytes()

            // then: the decoded body is sent without a Content-Length header
            assertThat(streamed.status).isEqualTo(200)
            assertThat(streamed.body).isEqualTo(content)
            assertThat(streamed.headers.get(CONTENT_LENGTH)).isEmpty()

            // when: the artifact is fetched through a mirror that stores files
            val stored = get("$base/proxied-stored/$gav").asBytes()

            // then: the stored body is sent with its own length
            assertThat(stored.status).isEqualTo(200)
            assertThat(stored.body).isEqualTo(content)
            assertThat(stored.headers.getFirst(CONTENT_LENGTH)).isEqualTo(content.size.toString())
        } finally {
            upstream.stop()
        }
    }

    @Test
    fun `should render bad gateway when upstream HEAD succeeds but GET fails`() {
        // given: an upstream where HEAD reports the artifact exists but GET fails (network blip / 5xx mid-fetch)
        val gav = "com/reposilite/broken.jar"
        val upstream = startProxiedHost { config ->
            config.routes.head("/releases/$gav") { ctx -> ctx.contentType("application/java-archive").header("Content-Length", "100").status(200) }
            config.routes.get("/releases/$gav") { ctx -> ctx.status(500).result("upstream temporarily unavailable") }
        }

        try {
            // when: client requests the artifact through the proxy
            val response = get("$base/proxied/$gav").asString()

            // then: the status page reflects the upstream failure
            assertThat(response.status).isEqualTo(BAD_GATEWAY.code)
            assertThat(response.body)
                .contains("<title>Reposilite - 502 Bad Gateway</title>")
                .contains("502︱</span>Bad Gateway")
            assertThat(response.headers.getFirst(CONTENT_LENGTH)).isNotEqualTo("100")
            assertThat(response.headers.getFirst(CONTENT_TYPE)).startsWith("text/html")
        } finally {
            upstream.stop()
        }
    }

    @Test
    fun `should retry an incomplete mirror download without caching the partial file`() {
        // given: an upstream that cuts the first download short and serves the full file afterwards
        val gav = "com/reposilite/incomplete.jar"
        val content = "complete artifact".toByteArray()
        val first = AtomicBoolean(true)
        val upstream = startProxiedHost { config ->
            config.routes.head("/releases/$gav") { ctx -> ctx.header(CONTENT_LENGTH, content.size.toString()) }
            config.routes.get("/releases/$gav") { ctx ->
                if (first.getAndSet(false)) {
                    ctx.res().setContentLength(content.size)
                    ctx.res().setHeader("Connection", "close")
                    ctx.res().outputStream.write(content, 0, 1)
                    ctx.res().flushBuffer()
                } else {
                    ctx.result(content)
                }
            }
        }

        try {
            // when: the client requests the artifact while the upstream cuts the response short
            val url = "$base/proxied-stored/$gav"
            val incomplete = get(url).asEmpty()

            // then: the upstream failure is reported and the partial file is not stored
            assertThat(incomplete.status).isEqualTo(BAD_GATEWAY.code)
            assertThat(mavenFacade.getRepository("proxied-stored")!!.storageProvider.exists(gav.toLocation())).isFalse()

            // when: the client retries after the upstream recovers
            val retry = get(url).asBytes()

            // then: the complete artifact is served
            assertThat(retry.status).isEqualTo(200)
            assertThat(retry.body).isEqualTo(content)
        } finally {
            upstream.stop()
        }
    }

    @Test
    fun `should not download or cache an artifact on head request`() {
        val gav = "com/reposilite/head-only.jar"
        val getHits = AtomicInteger()
        val upstream = startProxiedHost { config ->
            config.routes.head("/releases/$gav") { ctx ->
                ctx.contentType("application/java-archive").header("Content-Length", "10").status(200)
            }
            config.routes.get("/releases/$gav") { ctx ->
                getHits.incrementAndGet()
                ctx.result("0123456789")
            }
        }

        try {
            val response = head("$base/proxied-stored/$gav").asEmpty()

            assertThat(response.isSuccess).isTrue
            assertThat(response.headers.getFirst(CONTENT_LENGTH)).isEqualTo("10")
            assertThat(response.headers.getFirst(CONTENT_TYPE)).isEqualTo("application/java-archive")
            assertThat(getHits.get()).isZero()
            assertThat(mavenFacade.getRepository("proxied-stored")!!.storageProvider.exists(gav.toLocation())).isFalse
        } finally {
            upstream.stop()
        }
    }

    @Test
    fun `should not duplicate concurrent mirror downloads for the same artifact`() {
        // given: a remote server that counts how many times the artifact is fetched
        val gav = "com/reposilite/concurrent.jar"
        val content = "concurrent-content"
        val upstreamHits = AtomicInteger(0)
        val upstream = startProxiedHost { config ->
            config.routes.head("/releases/$gav") { ctx ->
                ctx.contentType("application/java-archive").header("Content-Length", content.length.toString()).status(200)
            }
            config.routes.get("/releases/$gav") { ctx ->
                upstreamHits.incrementAndGet()
                Thread.sleep(300)
                ctx.result(content)
            }
        }

        try {
            // when: five clients request the same artifact in parallel through a storing mirror
            val executor = Executors.newFixedThreadPool(5)
            try {
                val responses = (1..5)
                    .map { executor.submit(Callable { get("$base/proxied-stored/$gav").asString() }) }
                    .map { it.get(30, TimeUnit.SECONDS) }

                // then: every client gets the artifact and the upstream is contacted only once
                assertThat(responses).allSatisfy { response ->
                    assertThat(response.status).isEqualTo(200)
                    assertThat(response.body).isEqualTo(content)
                }
                assertThat(upstreamHits.get()).isEqualTo(1)
            } finally {
                executor.shutdownNow()
            }
        } finally {
            upstream.stop()
        }
    }

    @Test
    fun `should prioritize upstream metadata file over local copy`() = runBlocking {
        // given: a remote server and artifact
        useProxiedHost("com/reposilite/maven-metadata.xml", "upstream") { gav, _ ->
            // and: local repository with cached metadata file
            useDocument("proxied", "com/reposilite", "maven-metadata.xml", "local", true)

            // when: metadata file is requested
            val response = get("$base/proxied/$gav").asString()

            // then: service responds with upstream metadata file
            assertThat(response.body).isEqualTo("upstream")
            assertThat(response.isSuccess).isTrue

            // and: local metadata file is updated
            val localFile = mavenFacade.findFile(
                LookupRequest(
                    accessToken = null,
                    repository = "proxied",
                    gav = "com/reposilite/maven-metadata.xml".toLocation(),
                )
            )
            assertThat(localFile.isOk).isTrue
            assertThat(localFile.get().content.readAllBytes().decodeToString()).isEqualTo("upstream")
        }
    }

}
