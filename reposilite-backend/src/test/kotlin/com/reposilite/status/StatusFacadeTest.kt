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

package com.reposilite.status

import com.reposilite.VERSION
import com.reposilite.journalist.backend.InMemoryLogger
import com.reposilite.shared.http.HttpRemoteClientProvider
import com.reposilite.status.api.InstanceStatusResponse
import com.reposilite.status.api.ResourcePools
import com.reposilite.status.api.ThreadPoolStatus
import com.sun.net.httpserver.HttpServer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger

private const val REMOTE_VERSION_CHECK_PROPERTY = "reposilite.status.remote-version-check"

internal class StatusFacadeTest {

    @Test
    fun `should return null without waiting for remote version check`() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { unavailableServer ->
            val statusFacade = createStatusFacade("http://127.0.0.1:${unavailableServer.localPort}")

            val status = assertTimeoutPreemptively<InstanceStatusResponse>(Duration.ofSeconds(1)) {
                statusFacade.fetchInstanceStatus()
            }

            assertThat(status.version).isEqualTo(VERSION)
            assertThat(status.latestVersion).isNull()
        }
    }

    @Test
    fun `should return remote version once available`() {
        val requests = AtomicInteger()
        val versionServer = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        versionServer.createContext("/") { exchange ->
            requests.incrementAndGet()
            VERSION.toByteArray().also { version ->
                exchange.sendResponseHeaders(200, version.size.toLong())
                exchange.responseBody.use { it.write(version) }
            }
        }
        versionServer.start()

        try {
            val statusFacade = createStatusFacade("http://127.0.0.1:${versionServer.address.port}")
            val status = assertTimeoutPreemptively<InstanceStatusResponse>(Duration.ofSeconds(1)) {
                generateSequence { statusFacade.fetchInstanceStatus() }
                    .first { it.latestVersion != null }
            }

            assertThat(status.latestVersion).isEqualTo(VERSION)
            repeat(10) { assertThat(statusFacade.getLatestVersion()).isEqualTo(VERSION) }
            assertThat(requests).hasValue(1)
        } finally {
            versionServer.stop(0)
        }
    }

    @Test
    fun `should return null when remote version check is disabled`() {
        System.setProperty(REMOTE_VERSION_CHECK_PROPERTY, "false")

        try {
            assertThat(createStatusFacade("https://example.com").fetchInstanceStatus().latestVersion).isNull()
        } finally {
            System.clearProperty(REMOTE_VERSION_CHECK_PROPERTY)
        }
    }

    @Test
    fun `should keep only the latest status snapshots with their pool samples`() {
        var queued = 0
        val statusFacade = createStatusFacade("https://example.com") {
            ResourcePools(web = ThreadPoolStatus(active = 8, capacity = 8, queued = queued, reserved = 4), io = null, database = null)
        }

        repeat(250) {
            queued++
            statusFacade.recordStatusSnapshot()
        }

        assertThat(statusFacade.getLatestStatusSnapshots().map { it.resourcePools?.web?.queued })
            .containsExactlyElementsOf(11..250)
    }

    @Test
    fun `should count JVM threads outside the calling thread group`() {
        // given: a status query running in its own thread group
        val result = CompletableFuture<Int>()
        val statusFacade = createStatusFacade("", testEnv = true)
        val thread = Thread(ThreadGroup("status-query"), {
            result.complete(statusFacade.fetchInstanceStatus().usedThreads)
        }, "status-query")

        // when: the isolated thread requests the thread count
        thread.start()

        // then: the count includes threads outside that group
        try {
            assertThat(result.get(5, SECONDS)).isGreaterThan(1)
        } finally {
            thread.join(5_000)
        }
    }

    private fun createStatusFacade(
        remoteVersionUrl: String,
        testEnv: Boolean = false,
        resourcePools: () -> ResourcePools = { ResourcePools(web = null, io = null, database = null) }
    ): StatusFacade {
        val failureFacade = FailureFacade(InMemoryLogger())

        return StatusFacade(
            testEnv = testEnv,
            status = { true },
            remoteVersionUrl = remoteVersionUrl,
            remoteClientProvider = HttpRemoteClientProvider(failureFacade),
            failureFacade = failureFacade,
            resourcePools = resourcePools
        )
    }

}
