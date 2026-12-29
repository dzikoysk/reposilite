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

import com.reposilite.status.FailureFacade
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.createParentDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.name
import kotlin.io.path.notExists
import kotlin.io.path.readText
import kotlin.io.path.writeText

internal class UsageTracker(
    private val root: Path,
    private val counter: Path,
    private val failureFacade: FailureFacade,
) {

    private var bytes: Long? = null

    fun restore() {
        bytes = runCatching {
            if (counter.notExists()) return@runCatching null

            // A saved count is valid for one startup only.
            try {
                counter.readText().trim().toLong().also { require(it >= 0) }
            } finally {
                counter.deleteExisting()
            }
        }
            .onFailure { failureFacade.throwException("Cannot restore usage for $root", it) }
            .getOrNull()
    }

    fun save() {
        val usage = bytes ?: return
        runCatching {
            val temporary = counter.resolveSibling("${counter.name}.tmp")
            temporary.createParentDirectories()
            temporary.writeText("$usage\n")
            Files.move(temporary, counter, ATOMIC_MOVE)
        }.onFailure { failureFacade.throwException("Cannot save usage for $root", it) }
    }

    fun usage(): Long =
        bytes ?: sizeOf(root).also { bytes = it }

    fun update(delta: Long, mutation: () -> Unit) {
        val previous = bytes
        // A failed move or recursive deletion can leave a partially changed tree.
        bytes = null
        mutation()
        bytes = previous?.let { it + delta }?.takeIf { it >= 0 }
    }

    fun sizeOf(path: Path): Long {
        var size = 0L
        Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.isRegularFile) {
                    size += attrs.size()
                }
                return FileVisitResult.CONTINUE
            }
        })
        return size
    }

}
