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

package com.reposilite.maven

import com.reposilite.RecommendedLocalSpecificationJunitExtension
import com.reposilite.ReposiliteSpecification
import com.reposilite.configuration.shared.SharedConfigurationFacade
import com.reposilite.maven.application.MavenSettings
import com.reposilite.maven.application.MirroredRepositorySettings
import com.reposilite.maven.application.RepositorySettings
import com.reposilite.storage.api.toLocation
import com.sun.net.httpserver.HttpHandler
import com.sun.net.httpserver.HttpServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ProxySelector
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse.BodyHandlers
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream

@ExtendWith(RecommendedLocalSpecificationJunitExtension::class)
@Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
internal class MavenStreamingCacheIntegrationTest : ReposiliteSpecification() {
    private val prefix = ByteArray(64 * 1024) { 42 }
    private val suffix = ByteArray(128 * 1024) { 17 }
    private val body = prefix + suffix
    private val gav = "example/artifact/1/artifact-1.jar"
    private val client = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .proxy(ProxySelector.of(null))
        .connectTimeout(Duration.ofSeconds(5))
        .build()

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `streams a shared cache miss before upstream EOF even when mirror priority changes`(chunked: Boolean) {
        val release = CountDownLatch(1)
        withUpstream(chunked = chunked, alternateMirror = true, writeBody = { output ->
            output.write(prefix)
            output.flush()
            check(release.await(10, SECONDS))
            output.write(suffix)
        }) { requests ->
            try {
                download(expectChunked = chunked) { first ->
                    assertThat(first.readNBytes(prefix.size)).isEqualTo(prefix)
                    assertThat(cacheContainsArtifact()).isFalse

                    val repository = mavenFacade.getRepository("streaming")!!
                    repository.resolutionCache!!.recordPinnedMirror(gav.toLocation(), false, repository.mirrorHosts.last().host)

                    download { reader ->
                        assertThat(reader.readNBytes(prefix.size)).isEqualTo(prefix)
                        assertThat(requests.get()).isEqualTo(1)
                        first.close()
                        release.countDown()
                        assertThat(reader.readAllBytes()).isEqualTo(suffix)
                    }
                }
                assertThat(cacheContainsArtifact()).isTrue
                download { cached -> assertThat(cached.readAllBytes()).isEqualTo(body) }
                assertThat(requests.get()).isEqualTo(1)
            } finally {
                release.countDown()
            }
        }
    }

    @Test
    fun `a truncated transfer fails its reader and does not leave a cache hit`() {
        val release = CountDownLatch(1)
        withUpstream(writeBody = { output ->
            output.write(prefix)
            output.flush()
            check(release.await(10, SECONDS))
        }) { _ ->
            try {
                download { reader ->
                    assertThat(reader.readNBytes(prefix.size)).isEqualTo(prefix)
                    release.countDown()
                    assertThatThrownBy { reader.readAllBytes() }.isInstanceOf(IOException::class.java)
                }
                assertThat(cacheContainsArtifact()).isFalse
            } finally {
                release.countDown()
            }
        }
    }

    @Test
    fun `a broken gzip body aborts an already committed chunked response`() {
        val encodedPrefix = ByteArrayOutputStream().let { buffer ->
            GZIPOutputStream(buffer, true).use { gzip ->
                gzip.write(prefix)
                gzip.flush()
                buffer.toByteArray()
            }
        }
        val release = CountDownLatch(1)
        withUpstream(chunked = true, encoding = "gzip", writeBody = { output ->
            output.write(encodedPrefix)
            output.flush()
            check(release.await(10, SECONDS))
        }) { _ ->
            try {
                download(expectChunked = true) { reader ->
                    assertThat(reader.readNBytes(prefix.size)).isEqualTo(prefix)
                    release.countDown()
                    assertThatThrownBy { reader.readAllBytes() }.isInstanceOf(IOException::class.java)
                }
                assertThat(cacheContainsArtifact()).isFalse
            } finally {
                release.countDown()
            }
        }
    }

    private fun cacheContainsArtifact(): Boolean =
        mavenFacade.getRepository("streaming")!!.storageProvider.exists(gav.toLocation())

    private fun download(expectChunked: Boolean? = null, block: (InputStream) -> Unit) {
        val request = HttpRequest.newBuilder(URI("$base/streaming/$gav")).timeout(Duration.ofSeconds(5)).build()
        val response = client.send(request, BodyHandlers.ofInputStream())
        response.body().use {
            assertThat(response.statusCode()).isEqualTo(200)
            if (expectChunked != null) {
                assertThat(response.headers().firstValue("Transfer-Encoding").orElse("") == "chunked").isEqualTo(expectChunked)
            }
            block(it)
        }
    }

    private fun withUpstream(
        chunked: Boolean = false,
        encoding: String? = null,
        alternateMirror: Boolean = false,
        writeBody: (OutputStream) -> Unit,
        block: (AtomicInteger) -> Unit,
    ) {
        val requests = AtomicInteger()
        val executor = Executors.newCachedThreadPool()
        val upstream = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        upstream.executor = executor
        val handler = HttpHandler { exchange ->
            try {
                exchange.responseHeaders.set("Content-Type", "application/java-archive")
                exchange.responseHeaders.set("Connection", "close")
                encoding?.let { exchange.responseHeaders.set("Content-Encoding", it) }
                if (exchange.requestMethod == "HEAD") {
                    if (!chunked) exchange.responseHeaders.set("Content-Length", body.size.toString())
                    exchange.sendResponseHeaders(200, -1)
                } else {
                    requests.incrementAndGet()
                    exchange.sendResponseHeaders(200, if (chunked) 0L else body.size.toLong())
                    writeBody(exchange.responseBody)
                }
            } finally {
                exchange.close()
            }
        }
        upstream.createContext("/$gav", handler)
        if (alternateMirror) upstream.createContext("/alternate/$gav", handler)
        upstream.start()

        try {
            val mirror = MirroredRepositorySettings(
                reference = "http://127.0.0.1:${upstream.address.port}",
                store = true,
                streamWhileCaching = true,
            )
            useFacade<SharedConfigurationFacade>().getDomainSettings<MavenSettings>().update { settings ->
                settings.copy(repositories = settings.repositories + RepositorySettings(
                    id = "streaming",
                    resolutionCacheMaxEntries = 16,
                    proxied = if (alternateMirror) listOf(mirror, mirror.copy(reference = "${mirror.reference}/alternate")) else listOf(mirror),
                ))
            }
            block(requests)
        } finally {
            upstream.stop(0)
            executor.shutdownNow()
        }
    }
}
