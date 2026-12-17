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

import com.reposilite.configuration.shared.api.Doc
import com.reposilite.storage.StorageProviderSettings
import io.javalin.openapi.Custom

@Doc(title = "File system Storage Provider", description = "Local file system (disk) storage provider settings")
data class FileSystemStorageProviderSettings(
    @get:Custom(name = "const", value = "fs")
    override val type: String = "fs",
    @get:Doc(title = "Quota", description = "Limit stored data to a size (500MB, 10GB) or a percentage of total disk capacity (90%). Leave unset or use 100% to disable quota tracking.")
    val quota: String? = null,
    @get:Doc(title = "Mount", description = "Use custom directory to locate the repository data (optional, by default it's './repositories/{name}')")
    val mount: String = "",
    @get:Doc(title = "File permissions", description = "Set POSIX permissions for newly created files in octal format, e.g. 644 (optional, by default: 600). Owner read access is required.")
    val filePermissions: String = "600",
) : StorageProviderSettings
