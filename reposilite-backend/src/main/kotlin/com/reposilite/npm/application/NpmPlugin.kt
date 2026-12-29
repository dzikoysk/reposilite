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

package com.reposilite.npm.application

import com.reposilite.configuration.shared.SharedConfigurationFacade
import com.reposilite.frontend.FrontendFacade
import com.reposilite.npm.NpmFacade
import com.reposilite.npm.infrastructure.NpmEndpoints
import com.reposilite.npm.infrastructure.SqlNpmPackageRepository
import com.reposilite.plugin.api.Plugin
import com.reposilite.plugin.api.ReposiliteDisposeEvent
import com.reposilite.plugin.api.ReposilitePlugin
import com.reposilite.plugin.event
import com.reposilite.plugin.facade
import com.reposilite.plugin.parameters
import com.reposilite.plugin.reposilite
import com.reposilite.repository.RepositoryFacade
import com.reposilite.repository.RepositoryLoader
import com.reposilite.status.FailureFacade
import com.reposilite.storage.StorageFacade

private const val NPM_REPOSITORY_TYPE = "npm"

@Plugin(
    name = NPM_REPOSITORY_TYPE,
    dependencies = ["failure", "shared-configuration", "frontend", "storage", "repository"],
    settings = NpmSettings::class,
)
internal class NpmPlugin : ReposilitePlugin() {

    override fun initialize(): NpmFacade {
        val failureFacade = facade<FailureFacade>()
        val frontendFacade = facade<FrontendFacade>()
        val repositoryFacade = facade<RepositoryFacade>()
        val sharedConfigurationFacade = facade<SharedConfigurationFacade>()
        val storageFacade = facade<StorageFacade>()

        val settings = sharedConfigurationFacade.getDomainSettings<NpmSettings>()
        val npmFacade = NpmFacade(
            repositoryFacade = repositoryFacade,
            packages = SqlNpmPackageRepository(reposilite().database),
            loader = RepositoryLoader(this, parameters().workingDirectory, storageFacade, failureFacade),
            repositoriesSource = settings.computed { it.repositories },
        )

        repositoryFacade
            .register(
                type = NPM_REPOSITORY_TYPE,
                routes = NpmEndpoints(npmFacade, frontendFacade),
                provider = npmFacade,
            )
            .onError { failureFacade.throwException("Cannot register npm repositories", IllegalArgumentException(it)) }

        event { _: ReposiliteDisposeEvent ->
            npmFacade.getRepositories().forEach { it.shutdown() }
        }

        return npmFacade
    }

}
