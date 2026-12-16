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

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.TimeoutException

internal class GrowingCacheFileTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `closing a waiting reader wakes it`() {
        val (_, staging) = staging()
        staging.open()!!.use { reader ->
            whileWaiting({ reader.read() }) { waiting ->
                reader.close()
                assertThatThrownBy { waiting.get(5, SECONDS) }.hasCauseInstanceOf(IOException::class.java)
            }
        }
    }

    @Test
    fun `a reader that consumed all available bytes sees a later failure`() {
        val (file, staging) = staging()
        staging.open()!!.use { slowReader ->
            staging.open()!!.use { reader ->
                staging.trackWrites(Files.newOutputStream(file)).use { it.write(byteArrayOf(17)) }
                assertThat(reader.read()).isEqualTo(17)
                whileWaiting({ reader.read() }) { waiting ->
                    staging.finish("cache write failed")
                    assertThatThrownBy { waiting.get(5, SECONDS) }.hasCauseInstanceOf(IOException::class.java)
                }
                assertThatThrownBy { slowReader.read() }.isInstanceOf(IOException::class.java)
            }
        }
    }

    @Test
    fun `an empty stream waits for successful completion before reaching EOF`() {
        val (_, staging) = staging(length = 0)
        staging.open()!!.use { reader ->
            whileWaiting({ reader.read() }) { waiting ->
                staging.finish(null)
                assertThat(waiting.get(5, SECONDS)).isEqualTo(-1)
            }
        }
    }

    private fun staging(length: Long = -1): Pair<Path, GrowingCacheFile> {
        val file = Files.createTempFile(directory, "cache-", ".tmp")
        return file to GrowingCacheFile().also { it.begin(file, length) }
    }

    private fun whileWaiting(read: () -> Int, block: (Future<Int>) -> Unit) {
        val started = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val waiting = executor.submit<Int> {
                started.countDown()
                read()
            }
            assertThat(started.await(5, SECONDS)).isTrue()
            assertThatThrownBy { waiting.get(100, MILLISECONDS) }.isInstanceOf(TimeoutException::class.java)
            block(waiting)
        } finally {
            executor.shutdownNow()
        }
    }
}
