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

import com.reposilite.shared.stream.SizedInputStream
import java.io.EOFException
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.util.Objects.checkFromIndexSize
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal class GrowingCacheFile {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var path: Path? = null
    private var length = -1L
    private var written = 0L
    private var finished = false
    private var failure: String? = null

    fun begin(file: Path, contentLength: Long) = lock.withLock {
        path = file
        length = contentLength
    }

    // Readers that already opened a channel can keep reading while the staging file is published.
    fun seal() = lock.withLock { path = null }

    fun finish(error: String?) = lock.withLock {
        failure = error
        finished = true
        changed.signalAll()
    }

    fun open(): InputStream? = lock.withLock {
        path?.let {
            val reader = Reader(FileChannel.open(it))
            if (length > 0) SizedInputStream(reader, length) else reader
        }
    }

    // A client with a Content-Length can accept the body without reading EOF.
    private fun readableBytes(): Long =
        if (!finished && length > 0) minOf(written, length - 1) else written

    fun trackWrites(output: OutputStream): OutputStream = object : FilterOutputStream(output) {
        override fun write(value: Int) {
            out.write(value)
            advance(1)
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            out.write(bytes, offset, length)
            advance(length)
        }
    }

    private fun advance(count: Int) = lock.withLock {
        written += count
        changed.signalAll()
    }

    private inner class Reader(private val channel: FileChannel) : InputStream() {
        private val singleByte = ByteArray(1)
        private var position = 0L
        private var closed = false

        override fun read(): Int =
            if (read(singleByte, 0, 1) == -1) -1 else singleByte[0].toInt() and 0xff

        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            checkFromIndexSize(offset, length, bytes.size)
            if (length == 0) return 0

            val count = lock.withLock {
                while (position == readableBytes() && !finished && !closed) {
                    try {
                        changed.await()
                    } catch (interrupted: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw IOException("Interrupted while waiting for cached bytes", interrupted)
                    }
                }
                if (closed) throw IOException("Cache stream is closed")
                failure?.let { throw IOException(it) }
                minOf(length.toLong(), readableBytes() - position).toInt()
            }
            if (count == 0) return -1
            val read = channel.read(ByteBuffer.wrap(bytes, offset, count), position)
            if (read <= 0) throw EOFException("Could not read staged cache bytes")
            position += read
            return read
        }

        override fun close() {
            lock.withLock {
                closed = true
                changed.signalAll()
            }
            channel.close()
        }
    }
}
