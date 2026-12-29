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
import com.reposilite.status.FailureFacade
import com.reposilite.storage.StorageProviderFactory
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.util.UUID
import java.util.regex.Pattern
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import panda.std.Result
import panda.std.asError
import panda.std.asSuccess

class FileSystemStorageProviderFactory : StorageProviderFactory<FileSystemStorageProvider, FileSystemStorageProviderSettings> {

    internal companion object {
        private val DISPLAY_SIZE_PATTERN = Pattern.compile("(\\d+)(([KkMmGg])[Bb])")
        private const val KB_FACTOR: Long = 1024
        private const val MB_FACTOR = 1024 * KB_FACTOR
        private const val GB_FACTOR = 1024 * MB_FACTOR

        fun parseFilePermissions(value: String): Result<Set<PosixFilePermission>, String> {
            val trimmed = value.trim()
            val normalized = if (trimmed.length == 4 && trimmed.startsWith("0")) trimmed.substring(1) else trimmed
            if (!normalized.matches(Regex("[0-7]{3}"))) {
                return "File permissions must be an octal value with three digits (for example: 644)".asError()
            }

            val mode = normalized.toInt(8)
            val permissions = mutableSetOf<PosixFilePermission>()
            if ((mode and 256) != 0) permissions += PosixFilePermission.OWNER_READ
            if ((mode and 128) != 0) permissions += PosixFilePermission.OWNER_WRITE
            if ((mode and 64) != 0) permissions += PosixFilePermission.OWNER_EXECUTE
            if ((mode and 32) != 0) permissions += PosixFilePermission.GROUP_READ
            if ((mode and 16) != 0) permissions += PosixFilePermission.GROUP_WRITE
            if ((mode and 8) != 0) permissions += PosixFilePermission.GROUP_EXECUTE
            if ((mode and 4) != 0) permissions += PosixFilePermission.OTHERS_READ
            if ((mode and 2) != 0) permissions += PosixFilePermission.OTHERS_WRITE
            if ((mode and 1) != 0) permissions += PosixFilePermission.OTHERS_EXECUTE
            return when {
                PosixFilePermission.OWNER_READ in permissions -> permissions.asSuccess()
                else -> "File permissions must allow the owner to read files".asError()
            }
        }

        private fun displaySizeToBytesCount(displaySize: String): Long {
            val match = DISPLAY_SIZE_PATTERN.matcher(displaySize)

            if (!match.matches() || match.groupCount() != 3) {
                return displaySize.toLong()
            }

            val value = match.group(1).toLong()

            return when (match.group(2).uppercase()) {
                "GB" -> value * GB_FACTOR
                "MB" -> value * MB_FACTOR
                "KB" -> value * KB_FACTOR
                else -> throw NumberFormatException("Wrong format")
            }
        }
    }

    override fun create(
        journalist: Journalist,
        failureFacade: FailureFacade,
        workingDirectory: Path,
        repositoryName: String,
        settings: FileSystemStorageProviderSettings,
    ): FileSystemStorageProvider {
        val filePermissions = parseFilePermissions(settings.filePermissions)
            .orThrow { IllegalArgumentException(it) }
        val repositoryDirectory =
            if (settings.mount.isEmpty())
                workingDirectory.resolve(repositoryName)
            else
                workingDirectory.resolve(settings.mount)

        repositoryDirectory.createDirectories()

        val root = repositoryDirectory.toRealPath()
        val key = UUID.nameUUIDFromBytes(root.toString().toByteArray())
        val counter = workingDirectory.resolveSibling(".local").resolve("usage").resolve(key.toString())
        val quota = settings.quota

        if (quota == null || quota == "100%") {
            runCatching { counter.deleteIfExists() }
                .onFailure { failureFacade.throwException("Cannot discard usage for $repositoryName", it) }
            return NoQuota(journalist, repositoryDirectory, filePermissions)
        }

        val tracker = UsageTracker(root, counter, failureFacade)
        return when {
            quota.endsWith("%") -> PercentageQuota(journalist, repositoryDirectory, tracker, quota.dropLast(1).toInt() / 100.0, filePermissions)
            else -> FixedQuota(journalist, repositoryDirectory, tracker, displaySizeToBytesCount(quota), filePermissions)
        }.also { tracker.restore() }
    }

    override val settingsType: Class<FileSystemStorageProviderSettings> =
        FileSystemStorageProviderSettings::class.java

    override val type: String =
        "fs"

}
