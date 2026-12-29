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

package com.reposilite.repository

import com.reposilite.journalist.Journalist
import com.reposilite.repository.api.RepositoryIdentity
import com.reposilite.repository.api.RepositoryInfo
import com.reposilite.status.FailureFacade
import com.reposilite.storage.StorageFacade
import com.reposilite.storage.StorageProvider
import com.reposilite.storage.StorageProviderSettings
import panda.std.Result.supplyThrowing
import panda.std.reactive.Reference
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference

internal class RepositoryLoader(
    private val journalist: Journalist,
    private val workingDirectory: Path,
    private val storageFacade: StorageFacade,
    private val failureFacade: FailureFacade,
) {

    fun <S, R : RepositoryInfo> load(
        source: Reference<List<S>>,
        id: (S) -> String,
        shutdown: (R) -> Unit,
        create: (RepositoryIdentity, S) -> R,
    ): AtomicReference<Map<String, R>> {
        fun createRepositories(settings: List<S>): Map<String, R> =
            settings
                .groupBy(id)
                .mapNotNull { (name, configurations) ->
                    RepositoryIdentity
                        .create(name)
                        .filter({ configurations.size == 1 }, { "Duplicate repository name '$name'" })
                        .mapErr<Exception> { IllegalArgumentException(it) }
                        .flatMap { identity -> supplyThrowing { create(identity, configurations.single()) } }
                        .onError { failureFacade.throwException("Cannot load $name repository", it) }
                        .orNull()
                }
                .associateBy { it.name }

        val repositories = AtomicReference(createRepositories(source.get()))
        source.subscribe { settings ->
            repositories.getAndSet(createRepositories(settings)).values.forEach(shutdown)
        }
        return repositories
    }

    fun openStorage(identity: RepositoryIdentity, settings: StorageProviderSettings): StorageProvider =
        storageFacade.createStorageProvider(
            journalist = journalist,
            failureFacade = failureFacade,
            workingDirectory = workingDirectory.resolve("repositories"),
            repository = identity.name,
            storageSettings = settings,
        ) ?: throw IllegalArgumentException("Unknown storage provider '${settings.type}'")

}
