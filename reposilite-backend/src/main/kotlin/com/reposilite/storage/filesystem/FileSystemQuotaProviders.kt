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
import com.reposilite.shared.toErrorResponse
import io.javalin.http.HttpStatus.INSUFFICIENT_STORAGE
import panda.std.Result
import panda.std.asSuccess
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import kotlin.io.path.fileStore

/**
 * @param rootDirectory root directory of storage space
 * @param maxSize the largest amount of storage available for use, in bytes
 */
internal class FixedQuota(
    journalist: Journalist,
    rootDirectory: Path,
    override val usageTracker: UsageTracker,
    private val maxSize: Long,
    filePermissions: Set<PosixFilePermission>,
) : FileSystemStorageProvider(
    journalist = journalist,
    rootDirectory = rootDirectory,
    filePermissions = filePermissions,
) {

    init {
        if (maxSize <= 0) {
            throw IllegalArgumentException("Max size parameter has to be a value greater than 0")
        }
    }

    override fun canHold(contentLength: Long): Result<Long, ErrorResponse> =
        usage()
            .filter({ used -> contentLength == 0L || contentLength <= maxSize - used }) { used ->
                INSUFFICIENT_STORAGE.toErrorResponse("Repository cannot hold the given file ($used + $contentLength > $maxSize)")
            }
            .map { used -> (maxSize - used).coerceAtLeast(0) }

}

/**
 * @param rootDirectory root directory of storage space
 * @param maxPercentage the maximum percentage of the disk available for use
 */
internal class PercentageQuota(
    journalist: Journalist,
    rootDirectory: Path,
    override val usageTracker: UsageTracker,
    private val maxPercentage: Double,
    filePermissions: Set<PosixFilePermission>,
) : FileSystemStorageProvider(
    journalist = journalist,
    rootDirectory = rootDirectory,
    filePermissions = filePermissions,
) {

    init {
        if (maxPercentage > 1 || maxPercentage <= 0) {
            throw IllegalArgumentException("Percentage parameter has to be a value between 0.0 and 1.0")
        }
    }

    override fun canHold(contentLength: Long): Result<Long, ErrorResponse> =
        usage()
            .map { usage ->
                val maxSize = (rootDirectory.fileStore().totalSpace * maxPercentage).toLong()
                (maxSize - usage).coerceAtLeast(0)
            }
            .filter({ available -> contentLength <= available }, { INSUFFICIENT_STORAGE.toErrorResponse("Repository cannot hold the given file ($contentLength too much for $maxPercentage%)") })

}

internal class NoQuota(
    journalist: Journalist,
    rootDirectory: Path,
    filePermissions: Set<PosixFilePermission>,
) : FileSystemStorageProvider(
    journalist = journalist,
    rootDirectory = rootDirectory,
    filePermissions = filePermissions,
) {

    override fun canHold(contentLength: Long): Result<Long, ErrorResponse> =
        Long.MAX_VALUE.asSuccess()

}
