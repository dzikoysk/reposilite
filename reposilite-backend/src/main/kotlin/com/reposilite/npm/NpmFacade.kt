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

import com.reposilite.npm.application.NpmRepositorySettings
import com.reposilite.npm.infrastructure.SqlNpmPackageRepository
import com.reposilite.plugin.api.Facade
import com.reposilite.repository.RepositoryFacade
import com.reposilite.repository.RepositoryLoader
import com.reposilite.repository.api.RepositoryProvider
import com.reposilite.shared.ErrorResponse
import com.reposilite.shared.notFound
import com.reposilite.storage.api.Location
import com.reposilite.token.AccessTokenIdentifier
import panda.std.Result
import panda.std.reactive.Reference
import java.io.InputStream

internal class NpmFacade(
    private val repositoryFacade: RepositoryFacade,
    packages: SqlNpmPackageRepository,
    loader: RepositoryLoader,
    repositoriesSource: Reference<List<NpmRepositorySettings>>,
) : Facade, RepositoryProvider {

    private val repositories = loader.load(
        source = repositoriesSource,
        id = { it.id },
        shutdown = { it.shutdown() },
        create = { identity, settings ->
            NpmRepository(identity, settings.visibility, loader.openStorage(identity, settings.storageProvider), packages)
        },
    )

    fun getRepository(name: String): NpmRepository? =
        repositories.get()[name]

    override fun getRepositories(): Collection<NpmRepository> =
        repositories.get().values

    fun publish(repository: NpmRepository, name: Location, body: InputStream): Result<Unit, ErrorResponse> =
        readPublication(name, repository.visibility, body)
            .flatMap { repository.addVersion(name, it) }

    fun checkPackage(accessToken: AccessTokenIdentifier?, repository: NpmRepository, name: Location): Result<Unit, ErrorResponse> =
        repositoryFacade
            .canAccessResource(accessToken, repository, name)
            .filter({ repository.hasPackage(name) }, { notFound() })

    fun findMetadata(
        accessToken: AccessTokenIdentifier?,
        repository: NpmRepository,
        name: Location,
        registry: String,
    ): Result<NpmMetadata, ErrorResponse> =
        repositoryFacade
            .canAccessResource(accessToken, repository, name)
            .flatMap { repository.metadata(name, registry) }

    fun findTarball(
        accessToken: AccessTokenIdentifier?,
        repository: NpmRepository,
        name: Location,
        filename: String,
    ): Result<Location, ErrorResponse> =
        repositoryFacade
            .canAccessResource(accessToken, repository, name)
            .flatMap { repository.findTarball(name, filename) }

}
