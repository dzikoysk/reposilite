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

package com.reposilite.npm

import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.databind.node.ObjectNode
import com.reposilite.npm.infrastructure.SqlNpmPackageRepository
import com.reposilite.repository.api.RepositoryIdentity
import com.reposilite.repository.api.RepositoryInfo
import com.reposilite.repository.api.RepositoryVisibility
import com.reposilite.shared.ErrorResponse
import com.reposilite.shared.notFoundError
import com.reposilite.shared.toErrorResult
import com.reposilite.storage.StorageProvider
import com.reposilite.storage.api.Location
import io.javalin.http.HttpStatus.CONFLICT
import panda.std.Result
import panda.std.asSuccess
import panda.std.ok
import java.util.UUID

internal class NpmMetadata(
    val name: String,
    val versions: Map<String, ObjectNode>,
    @get:JsonProperty("dist-tags")
    val tags: Map<String, String>,
)

internal class NpmRepository(
    identity: RepositoryIdentity,
    override val visibility: RepositoryVisibility,
    val storageProvider: StorageProvider,
    private val packages: SqlNpmPackageRepository,
) : RepositoryInfo {

    override val name = identity.name

    fun addVersion(packageName: Location, publication: NpmPublication): Result<Unit, ErrorResponse> {
        val archive = packageName.resolve("-/${UUID.randomUUID()}.tgz")
        return storageProvider
            .putFile(archive, publication.tarball.inputStream())
            .flatMap {
                when {
                    packages.publish(name, packageName, publication, archive) -> ok()
                    else -> {
                        storageProvider.removeFile(archive)
                        CONFLICT.toErrorResult("Version ${publication.version} already exists")
                    }
                }
            }
    }

    fun hasPackage(packageName: Location): Boolean =
        packages.hasPackage(name, packageName)

    fun metadata(packageName: Location, registry: String): Result<NpmMetadata, ErrorResponse> {
        val metadata = packages.findMetadata(name, packageName) ?: return notFoundError()
        metadata.versions.forEach { (version, manifest) ->
            manifest.withObjectProperty("dist").put("tarball", "$registry/$packageName/-/${packageName.tarballName(version)}")
        }
        return metadata.asSuccess()
    }

    fun findTarball(packageName: Location, filename: String): Result<Location, ErrorResponse> {
        val version = filename.removePrefix("${packageName.getSimpleName()}-").removeSuffix(".tgz")
        if (filename != packageName.tarballName(version) || !packageName.isValidVersion(version)) {
            return notFoundError()
        }
        return packages.findArchive(name, packageName, version)?.asSuccess() ?: notFoundError()
    }

    fun shutdown() =
        storageProvider.shutdown()

}
