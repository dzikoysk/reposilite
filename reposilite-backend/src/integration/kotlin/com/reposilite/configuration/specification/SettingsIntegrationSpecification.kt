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

package com.reposilite.configuration.specification

import com.reposilite.ReposiliteSpecification
import com.reposilite.maven.application.MavenSettings
import com.reposilite.maven.application.MirrorCredentials
import com.reposilite.maven.application.MirroredRepositorySettings
import com.reposilite.maven.application.RepositorySettings
import kong.unirest.core.HttpResponse
import kong.unirest.core.Unirest

internal abstract class SettingsIntegrationSpecification : ReposiliteSpecification() {

    protected fun saveMirrorCredentials(password: String): HttpResponse<String> {
        val (name, secret) = useDefaultManagementToken()
        val mirror = MirroredRepositorySettings(
            reference = "http://localhost/releases",
            authorization = MirrorCredentials(login = "synthetic-login", password = password)
        )

        val repository = RepositorySettings(id = "mirror", proxied = listOf(mirror))
        return Unirest.put("$base/api/settings/domain/maven")
            .basicAuth(name, secret)
            .body(MavenSettings(repositories = listOf(repository)))
            .asString()
    }

}
