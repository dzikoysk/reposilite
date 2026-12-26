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

package com.reposilite.token.application

import com.reposilite.journalist.Journalist
import com.reposilite.plugin.Extensions
import com.reposilite.plugin.api.PluginComponents
import com.reposilite.token.AccessTokenFacade
import com.reposilite.token.AccessTokenRepository
import com.reposilite.token.AccessTokenType.PERSISTENT
import com.reposilite.token.ExportService
import com.reposilite.token.infrastructure.InMemoryAccessTokenRepository
import com.reposilite.token.infrastructure.SqlAccessTokenRepository
import org.jetbrains.exposed.v1.jdbc.Database
import java.time.Clock

@OptIn(ExperimentalVersionOverloading::class)
class AccessTokenComponents(
    private val journalist: Journalist,
    private val database: Database?,
    private val runMigrations: Array<String> = emptyArray(),
    private val extensions: Extensions = Extensions(journalist),
    @IntroducedAt("3.7.0")
    private val clock: Clock = Clock.systemDefaultZone()
) : PluginComponents {

    private fun temporaryRepository(): AccessTokenRepository =
        InMemoryAccessTokenRepository(clock)

    private fun persistentRepository(): AccessTokenRepository =
        when (database) {
            null -> InMemoryAccessTokenRepository(clock, PERSISTENT)
            else -> SqlAccessTokenRepository(database, journalist, runMigrations)
        }

    private fun exportService(): ExportService =
        ExportService()

    fun accessTokenFacade(
        temporaryRepository: AccessTokenRepository = temporaryRepository(),
        persistentRepository: AccessTokenRepository = persistentRepository(),
        exportService: ExportService = exportService()
    ): AccessTokenFacade =
        AccessTokenFacade(
            journalist = journalist,
            temporaryRepository = temporaryRepository,
            persistentRepository = persistentRepository,
            exportService = exportService,
            pluginExtensions = extensions,
            clock = clock
        )

}
