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
import com.sun.net.httpserver.HttpServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.extension.ExtendWith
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

@ExtendWith(RecommendedLocalSpecificationJunitExtension::class)
@Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
internal class MavenStreamingCacheIntegrationTest : ReposiliteSpecification() {
    private val prefix = ByteArray(32 * 1024) { 42 }
    private val suffix = ByteArray(128 * 1024) { 17 }
    private val body = prefix + suffix
    private val gav = "example/artifact/1/artifact-1.jar"
    private val client = HttpClient.newBuilder().proxy(ProxySelector.of(null)).connectTimeout(Duration.ofSeconds(5)).build()

    @Test
    fun `streams a shared cache miss before upstream EOF and fills the cache after a disconnect`() {
        val release = CountDownLatch(1)
        withUpstream(writeBody = { output ->
            output.write(prefix)
            output.flush()
            check(release.await(10, SECONDS))
            output.write(suffix)
        }) { requests ->
            try {
                download { first ->
                    assertThat(first.readNBytes(prefix.size)).isEqualTo(prefix)
                    assertThat(cacheContainsArtifact()).isFalse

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

    private fun cacheContainsArtifact(): Boolean =
        mavenFacade.getRepository("streaming")!!.storageProvider.exists(gav.toLocation())

    private fun download(block: (InputStream) -> Unit) {
        val request = HttpRequest.newBuilder(URI("$base/streaming/$gav")).timeout(Duration.ofSeconds(5)).build()
        val response = client.send(request, BodyHandlers.ofInputStream())
        response.body().use {
            assertThat(response.statusCode()).isEqualTo(200)
            block(it)
        }
    }

    private fun withUpstream(writeBody: (OutputStream) -> Unit, block: (AtomicInteger) -> Unit) {
        val requests = AtomicInteger()
        val executor = Executors.newCachedThreadPool()
        val upstream = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        upstream.executor = executor
        upstream.createContext("/$gav") { exchange ->
            try {
                exchange.responseHeaders.set("Content-Type", "application/java-archive")
                exchange.responseHeaders.set("Connection", "close")
                if (exchange.requestMethod == "HEAD") {
                    exchange.responseHeaders.set("Content-Length", body.size.toString())
                    exchange.sendResponseHeaders(200, -1)
                } else {
                    requests.incrementAndGet()
                    exchange.sendResponseHeaders(200, body.size.toLong())
                    writeBody(exchange.responseBody)
                }
            } finally {
                exchange.close()
            }
        }
        upstream.start()

        try {
            useFacade<SharedConfigurationFacade>().getDomainSettings<MavenSettings>().update { settings ->
                settings.copy(repositories = settings.repositories + RepositorySettings(
                    id = "streaming",
                    proxied = listOf(MirroredRepositorySettings(
                        reference = "http://127.0.0.1:${upstream.address.port}",
                        store = true,
                        streamWhileCaching = true,
                    )),
                ))
            }
            block(requests)
        } finally {
            upstream.stop(0)
            executor.shutdownNow()
        }
    }
}
