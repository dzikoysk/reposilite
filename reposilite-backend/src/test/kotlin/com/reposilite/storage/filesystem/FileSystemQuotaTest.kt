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

package com.reposilite.storage.filesystem

import com.reposilite.journalist.backend.InMemoryLogger
import com.reposilite.status.FailureFacade
import com.reposilite.storage.api.toLocation
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.fileStore
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS.WINDOWS
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.NullSource
import org.junit.jupiter.params.provider.ValueSource
import panda.std.ResultAssertions.assertError
import panda.std.ResultAssertions.assertOk

internal class FileSystemQuotaTest {

    @TempDir
    lateinit var workspace: Path

    private val logger = InMemoryLogger()
    private val failures = FailureFacade(logger)
    private val root by lazy { workspace.resolve("repositories/test").createDirectories() }

    private fun storage(quota: String? = "10") =
        FileSystemStorageProviderFactory().create(
            journalist = logger,
            failureFacade = failures,
            workingDirectory = workspace.resolve("repositories"),
            repositoryName = "test",
            settings = FileSystemStorageProviderSettings(quota = quota)
        )

    @Test
    fun `should count existing files and reject uploads exceeding the remaining space`() {
        // given
        root.resolve("existing").writeText("12345678")
        val storage = storage()

        // when
        assertOk(storage.putFile("fits".toLocation(), "12".byteInputStream()))
        val rejected = storage.putFile("extra".toLocation(), "1".byteInputStream())

        // then
        assertThat(assertError(rejected).status).isEqualTo(507)
        assertThat(storage.exists("extra".toLocation())).isFalse
        assertThat(assertOk(storage.usage())).isEqualTo(10L)
    }

    @Test
    fun `should charge only the size difference when replacing a file`() {
        // given
        val storage = storage()
        val file = "artifact".toLocation()
        assertOk(storage.putFile(file, "1234567890".byteInputStream()))

        // when
        repeat(2) { assertOk(storage.putFile(file, "123456".byteInputStream())) }
        assertOk(storage.putFile("other".toLocation(), "1234".byteInputStream()))
        val rejected = storage.putFile(file, "1234567".byteInputStream())

        // then
        assertThat(assertError(rejected).status).isEqualTo(507)
        assertThat(root.resolve("artifact").readText()).isEqualTo("123456")
        assertThat(assertOk(storage.usage())).isEqualTo(10L)
    }

    @Test
    fun `should release the bytes of deleted files and directories`() {
        // given
        val storage = storage()
        assertOk(storage.putFile("group/a".toLocation(), "12".byteInputStream()))
        assertOk(storage.putFile("group/sub/b".toLocation(), "345".byteInputStream()))
        assertOk(storage.putFile("keep".toLocation(), "67890".byteInputStream()))

        // when
        assertOk(storage.removeFile("group/a".toLocation()))
        assertThat(assertOk(storage.usage())).isEqualTo(8L)
        assertOk(storage.removeFile("group".toLocation()))

        // then
        assertThat(assertOk(storage.usage())).isEqualTo(5L)
        assertThat(assertOk(storage.canHold(5))).isEqualTo(5L)
    }

    @Test
    fun `should consume saved usage once and rescan after an unclean shutdown`() {
        // given: a clean shutdown saves the last known count outside the repository
        val first = storage()
        assertOk(first.putFile("artifact".toLocation(), "123".byteInputStream()))
        first.shutdown()
        val counter = workspace.resolve(".local/usage").listDirectoryEntries().single()
        assertThat(counter.readText().trim()).isEqualTo("3")

        // when: an offline change distinguishes a restored count from a scan
        root.resolve("offline").writeText("45")
        val second = storage()
        assertThat(counter).doesNotExist()
        assertThat(assertOk(second.usage())).isEqualTo(3L)
        assertOk(second.putFile("another".toLocation(), "6".byteInputStream()))

        // then: without another shutdown, the next provider measures the files
        assertThat(counter).doesNotExist()
        assertThat(assertOk(storage().usage())).isEqualTo(6L)
    }

    @ParameterizedTest
    @ValueSource(strings = ["bad%", "101%", "0"])
    fun `should preserve saved usage when the quota is invalid`(quota: String) {
        // given
        val first = storage()
        assertOk(first.putFile("artifact".toLocation(), "123".byteInputStream()))
        first.shutdown()
        val counter = workspace.resolve(".local/usage").listDirectoryEntries().single()

        // when
        assertThrows<IllegalArgumentException> { storage(quota) }

        // then
        assertThat(counter.readText().trim()).isEqualTo("3")
        val restored = storage()
        assertThat(counter).doesNotExist()
        assertThat(assertOk(restored.usage())).isEqualTo(3L)
    }

    @Test
    fun `should report a broken counter and measure usage on first request`() {
        // given
        val counter = workspace.resolve("counter")
        counter.writeText("bad count")

        // when
        val tracker = UsageTracker(root, counter, failures)
        tracker.restore()
        root.resolve("artifact").writeText("123")

        // then
        assertThat(failures.hasFailures()).isTrue()
        assertThat(counter).doesNotExist()
        assertThat(tracker.usage()).isEqualTo(3L)
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = ["100%"])
    fun `should count files written while the quota was disabled when enabling it again`(quota: String?) {
        // given
        val original = storage()
        assertOk(original.usage())
        original.shutdown()
        val unlimited = storage(quota)
        assertOk(unlimited.putFile("artifact".toLocation(), "12345678901".byteInputStream()))
        assertThat(assertOk(unlimited.usage())).isEqualTo(-1L)

        // when
        unlimited.shutdown()
        val limited = storage()

        // then
        assertThat(assertError(unlimited.removeFile("artifact".toLocation())).status).isEqualTo(503)
        assertThat(assertError(limited.canHold(1)).message).contains("11 + 1 > 10")
        assertOk(limited.putFile("artifact".toLocation(), "123".byteInputStream()))
        assertThat(assertOk(limited.usage())).isEqualTo(3L)
    }

    @Test
    fun `should apply a percentage to total disk capacity`() {
        // given
        root.resolve("artifact").writeText("123")
        val storage = storage("50%")

        // when
        val available = assertOk(storage.canHold(0))

        // then
        assertThat(available).isEqualTo(root.fileStore().totalSpace / 2 - 3)
    }

    @Test
    @DisabledOnOs(WINDOWS)
    fun `should exclude symbolic links from usage and refuse writes through them`(@TempDir other: Path) {
        // given
        other.resolve("artifact").writeText("123")
        Files.createSymbolicLink(root.resolve("link"), other)
        val storage = storage()

        // when
        val written = storage.putFile("link/artifact".toLocation(), "4".byteInputStream())
        val removed = storage.removeFile("link/artifact".toLocation())

        // then
        assertThat(assertError(written).status).isEqualTo(400)
        assertThat(assertError(removed).status).isEqualTo(400)
        assertThat(assertOk(storage.usage())).isZero()
        assertThat(other.resolve("artifact").readText()).isEqualTo("123")
    }

    @Test
    fun `should measure usage again after a partial deletion`() {
        // given
        val file = root.resolve("artifact")
        file.writeText("123")
        val tracker = UsageTracker(root, workspace.resolve("counter"), failures)
        assertThat(tracker.usage()).isEqualTo(3L)

        // when
        assertThrows<IOException> {
            tracker.update(-3) {
                file.writeText("1")
                throw IOException("Deletion interrupted")
            }
        }

        // then
        assertThat(tracker.usage()).isEqualTo(1L)
    }

}
