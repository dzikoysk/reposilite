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

import com.reposilite.journalist.Journalist
import com.reposilite.shared.ErrorResponse
import com.reposilite.shared.badRequest
import com.reposilite.shared.badRequestError
import com.reposilite.shared.internalServer
import com.reposilite.shared.notFound
import com.reposilite.shared.stream.BoundedInputStream
import com.reposilite.shared.stream.BoundedInputStreamLimitExceededException
import com.reposilite.shared.stream.SizedInputStream
import com.reposilite.shared.toErrorResult
import com.reposilite.storage.FilesComparator
import com.reposilite.storage.StorageProvider
import com.reposilite.storage.VersionComparator
import com.reposilite.storage.api.DirectoryInfo
import com.reposilite.storage.api.DocumentInfo
import com.reposilite.storage.api.FileDetails
import com.reposilite.storage.api.FileType.DIRECTORY
import com.reposilite.storage.api.FileType.FILE
import com.reposilite.storage.api.Location
import com.reposilite.storage.api.SimpleDirectoryInfo
import com.reposilite.storage.openReadChannel
import com.reposilite.storage.type
import io.javalin.http.ContentType
import io.javalin.http.ContentType.APPLICATION_OCTET_STREAM
import io.javalin.http.HttpStatus.INSUFFICIENT_STORAGE
import io.javalin.http.HttpStatus.SERVICE_UNAVAILABLE
import panda.std.Result
import panda.std.asSuccess
import java.io.Closeable
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermission
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.withLock
import kotlin.concurrent.write
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createParentDirectories
import kotlin.io.path.createTempFile
import kotlin.io.path.deleteExisting
import kotlin.io.path.deleteIfExists
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.fileSize
import kotlin.io.path.fileStore
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.isSymbolicLink
import kotlin.io.path.moveTo
import kotlin.io.path.name
import kotlin.io.path.outputStream
import kotlin.io.path.readAttributes
import kotlin.io.path.useDirectoryEntries

/**
 * @param rootDirectory root directory of storage space
 */
abstract class FileSystemStorageProvider protected constructor(
    val journalist: Journalist,
    val rootDirectory: Path,
    private val filePermissions: Set<PosixFilePermission>,
) : StorageProvider {

    private enum class LockMode {
        READ,
        WRITE
    }

    private class FileAccessor(
        val rwLock: ReentrantReadWriteLock = ReentrantReadWriteLock(),
        /** Refcount of in-flight acquires; the accessor is evicted from the map only when this hits zero. */
        val holders: AtomicInteger = AtomicInteger(0),
    )

    internal open val usageTracker: UsageTracker? = null

    private val lifecycle = ReentrantReadWriteLock()
    private var closed = false
    private val lockedLocations = ConcurrentHashMap<Location, FileAccessor>()

    internal fun lockedLocationsSize(): Int =
        lockedLocations.size

    private fun acquireFileAccessLock(location: Location, lockMode: LockMode): Closeable {
        val accessor = lockedLocations.compute(location) { _, existing ->
            (existing ?: FileAccessor()).also { it.holders.incrementAndGet() }
        }!!

        val lock = when (lockMode) {
            LockMode.READ -> accessor.rwLock.readLock()
            LockMode.WRITE -> accessor.rwLock.writeLock()
        }

        try {
            lock.lockInterruptibly()
        } catch (interrupted: InterruptedException) {
            decrementHolders(location, accessor)
            throw IOException("Failed to acquire $lockMode lock for $location", interrupted)
        }

        return Closeable {
            try {
                lock.unlock()
            } finally {
                decrementHolders(location, accessor)
            }
        }
    }

    private fun decrementHolders(location: Location, accessor: FileAccessor) {
        lockedLocations.compute(location) { _, existing ->
            when {
                existing !== accessor -> existing
                accessor.holders.decrementAndGet() == 0 -> null
                else -> existing
            }
        }
    }

    override fun putFile(location: Location, inputStream: InputStream): Result<Unit, ErrorResponse> =
        inputStream.use { data ->
            location.resolveWithRootDirectory().flatMap { file ->
                uploadLimit(file).flatMap { limit ->
                    useTempFile { temporaryFile ->
                        copyBounded(source = data, destination = temporaryFile, maxBytes = limit)
                            .flatMap { commitFile(location, file, temporaryFile) }
                    }
                }
            }
        }

    private fun uploadLimit(file: Path): Result<Long, ErrorResponse> =
        when (usageTracker) {
            null -> canHold(0).map { available -> minOf(available, rootDirectory.fileStore().usableSpace) }
            else -> lifecycle.write {
                canHold(0).map { available ->
                    minOf(available + replacedSize(file), rootDirectory.fileStore().usableSpace)
                }
            }
        }

    private fun mutate(path: Path, action: () -> Result<Unit, ErrorResponse>): Result<Unit, ErrorResponse> {
        // Only quota-enabled repositories need to serialize mutations across different paths.
        val lock = if (usageTracker == null) lifecycle.readLock() else lifecycle.writeLock()
        return lock.withLock {
            when {
                closed -> SERVICE_UNAVAILABLE.toErrorResult("Storage provider is closed")
                usageTracker != null && path.hasLinkedParent() -> badRequestError("Cannot modify files through a symbolic link")
                else -> action()
            }
        }
    }

    private fun Path.hasLinkedParent(): Boolean =
        generateSequence(parent) { it.parent }.takeWhile { it != rootDirectory }.any { it.isSymbolicLink() }

    private fun replacedSize(file: Path): Long =
        if (usageTracker != null && file.isRegularFile(NOFOLLOW_LINKS)) file.fileSize() else 0L

    private fun commitFile(location: Location, file: Path, temporaryFile: Path): Result<Unit, ErrorResponse> =
        acquireFileAccessLock(location, LockMode.WRITE).use {
            mutate(file) {
                val delta = temporaryFile.fileSize() - replacedSize(file)
                canHold(delta.coerceAtLeast(0)).map {
                    file.createParentDirectories()
                    setFilePermissions(temporaryFile)
                    updateUsage(delta) { temporaryFile.moveTo(file, overwrite = true) }
                }
            }
        }

    private fun updateUsage(delta: Long, mutation: () -> Unit) =
        usageTracker?.update(delta, mutation) ?: mutation()

    private fun setFilePermissions(file: Path) {
        try {
            Files.setPosixFilePermissions(file, filePermissions)
        } catch (_: UnsupportedOperationException) {
            // POSIX permissions are not available on all file systems (for example, Windows).
        }
    }

    private inline fun <T> useTempFile(block: (Path) -> T): T {
        val temporaryFile = createTempFile("reposilite-", "-fs-put")
        return try {
            block(temporaryFile)
        } finally {
            temporaryFile.deleteIfExists()
        }
    }

    private fun copyBounded(source: InputStream, destination: Path, maxBytes: Long): Result<Unit, ErrorResponse> =
        try {
            destination.outputStream().use { out -> BoundedInputStream(source, maxBytes).copyTo(out) }
            Unit.asSuccess()
        } catch (overflow: BoundedInputStreamLimitExceededException) {
            INSUFFICIENT_STORAGE.toErrorResult("Upload exceeded the available quota of ${overflow.limitBytes} bytes")
        }

    private class LockedFilterInputStream(
        private val inputStream: InputStream,
        private val lock: Closeable,
    ) : FilterInputStream(inputStream) {
        // Javalin/Jetty may call close() more than once; without the guard the read counter goes negative and wedges future writers.
        private val closed = AtomicBoolean(false)

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                lock.use {
                    inputStream.close()
                }
            }
        }
    }

    override fun getFile(location: Location): Result<InputStream, ErrorResponse> =
        location.resolveWithRootDirectory()
            .exists()
            .flatMap { resource ->
                val lock = acquireFileAccessLock(location, LockMode.READ)

                resource.openReadChannel()
                    .onError { lock.close() }
                    .map { channel ->
                        val stream = LockedFilterInputStream(Channels.newInputStream(channel), lock)
                        try {
                            SizedInputStream(stream, channel.size())
                        } catch (_: IOException) {
                            stream
                        }
                    }
            }

    override fun getFileDetails(location: Location): Result<out FileDetails, ErrorResponse> =
        location.resolveWithRootDirectory()
            .exists()
            .flatMap { toFileDetails(it) }

    private fun toFileDetails(file: Path): Result<out FileDetails, ErrorResponse> =
        Result.`when`(file.exists(), file, notFound("File not found"))
            .flatMap {
                when (it.type()) {
                    FILE -> toDocumentInfo(it)
                    DIRECTORY -> toDirectoryInfo(it)
                }
            }

    private fun toDocumentInfo(path: Path): Result<DocumentInfo, ErrorResponse> =
        path
            .let { path.readAttributes<BasicFileAttributes>() }
            .let {
                DocumentInfo(
                    name = path.name,
                    contentType = ContentType.contentTypeByExtension(path.extension) ?: APPLICATION_OCTET_STREAM,
                    contentLength = it.size(),
                    lastModifiedTime = it.lastModifiedTime().toInstant(),
                )
            }.asSuccess()

    private fun toDirectoryInfo(directory: Path): Result<DirectoryInfo, ErrorResponse> =
        DirectoryInfo(
            name = directory.name,
            files =
            directory.useDirectoryEntries { directoryStream ->
                directoryStream.map { toSimpleFileDetails(it).orThrow { error -> IOException(error.message) } }
                    .sortedWith(FilesComparator({ VersionComparator.asVersion(it.name) }, { it.type == DIRECTORY }))
                    .toList()
            }
        ).asSuccess()

    private fun toSimpleFileDetails(file: Path): Result<out FileDetails, ErrorResponse> =
        when (file.type()) {
            FILE -> toDocumentInfo(file)
            DIRECTORY -> SimpleDirectoryInfo(file.name).asSuccess()
        }

    @OptIn(ExperimentalPathApi::class)
    override fun removeFile(location: Location): Result<Unit, ErrorResponse> =
        location.resolveWithRootDirectory()
            .filter({ !it.normalize().equals(rootDirectory.normalize()) }, { badRequest("Cannot remove repository root") })
            .flatMap { path ->
                mutate(path) {
                    val removed = usageTracker?.sizeOf(path) ?: 0L
                    updateUsage(-removed) {
                        when {
                            path.isDirectory(NOFOLLOW_LINKS) -> path.deleteRecursively()
                            else -> path.deleteExisting()
                        }
                    }
                    Unit.asSuccess()
                }
            }

    override fun getFiles(location: Location): Result<List<Location>, ErrorResponse> =
        location.resolveWithRootDirectory()
            .exists()
            .map {
                it.useDirectoryEntries { directoryStream ->
                    directoryStream.filter { path -> path != it }
                        .map { path -> Location.of(rootDirectory, path) }
                        .toList()
                }
            }

    override fun getLastModifiedTime(location: Location): Result<FileTime, ErrorResponse> =
        location.resolveWithRootDirectory()
            .exists()
            .map { it.getLastModifiedTime() }

    override fun getFileSize(location: Location): Result<Long, ErrorResponse> =
        location.resolveWithRootDirectory()
            .exists()
            .map {
                when (it.type()) {
                    FILE -> it.fileSize()
                    DIRECTORY -> -1
                }
            }

    override fun exists(location: Location): Boolean =
        location.resolveWithRootDirectory()
            .exists()
            .fold({ true }, { false })

    override fun usage(): Result<Long, ErrorResponse> =
        lifecycle.write {
            Result.supplyThrowing { usageTracker?.usage() ?: -1L }
                .mapErr { internalServer("Cannot measure repository usage: ${it.message}") }
        }

    override fun shutdown() {
        lifecycle.write {
            if (closed) return
            closed = true
            usageTracker?.save()
        }
    }

    private fun Result<Path, ErrorResponse>.exists(): Result<Path, ErrorResponse> =
        filter({ it.exists() }) { notFound("File not found") }

    private fun Location.resolveWithRootDirectory(): Result<Path, ErrorResponse> =
        rootDirectory.resolve(toPath()).asSuccess()

}
