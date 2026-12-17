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

package com.reposilite.maven

import com.reposilite.auth.AuthenticationFacade
import com.reposilite.journalist.Journalist
import com.reposilite.maven.application.RepositorySettings
import com.reposilite.plugin.Extensions
import com.reposilite.repository.RepositoryFacade
import com.reposilite.repository.RepositoryLoader
import com.reposilite.shared.http.RemoteClientProvider
import com.reposilite.statistics.StatisticsFacade
import com.reposilite.status.FailureFacade
import com.reposilite.storage.StorageFacade
import java.nio.file.Path
import panda.std.reactive.Reference

internal class MavenRepositories(
    journalist: Journalist,
    workingDirectory: Path,
    remoteClientProvider: RemoteClientProvider,
    authenticationFacade: AuthenticationFacade,
    extensions: Extensions,
    failureFacade: FailureFacade,
    statisticsFacade: StatisticsFacade,
    storageFacade: StorageFacade,
    mirrorService: MirrorService,
    resolutionProvider: ResolutionProvider,
    repositoryFacade: RepositoryFacade,
    repositoriesSource: Reference<List<RepositorySettings>>,
) {

    val repositoryService = RepositoryService(
        journalist = journalist,
        repositories = this,
        repositoryFacade = repositoryFacade,
        mirrorService = mirrorService,
        resolutionProvider = resolutionProvider,
        statisticsFacade = statisticsFacade,
        extensions = extensions
    )

    private val loader = RepositoryLoader(journalist, workingDirectory, storageFacade, failureFacade)
    private val factory = RepositoryFactory(
        journalist = journalist,
        authenticationFacade = authenticationFacade,
        remoteClientProvider = remoteClientProvider,
        failureFacade = failureFacade,
        repositoryService = repositoryService,
        loader = loader,
        repositoriesSource = repositoriesSource,
    )
    private val repositories = loader.load(
        source = repositoriesSource,
        id = { it.id },
        shutdown = { it.shutdown() },
        create = factory::createRepository,
    )

    fun getRepository(name: String): Repository? =
        repositories.get()[name]

    fun getRepositories(): Collection<Repository> =
        repositories.get().values

}
