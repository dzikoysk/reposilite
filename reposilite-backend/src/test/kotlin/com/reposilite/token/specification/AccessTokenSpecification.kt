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

package com.reposilite.token.specification

import com.reposilite.journalist.backend.AggregatedLogger
import com.reposilite.journalist.backend.InMemoryLogger
import com.reposilite.journalist.backend.PrintStreamLogger
import com.reposilite.plugin.Extensions
import com.reposilite.token.AccessTokenFacade
import com.reposilite.token.AccessTokenType.TEMPORARY
import com.reposilite.token.api.AccessTokenDto
import com.reposilite.token.api.CreateAccessTokenRequest
import com.reposilite.token.api.CreateAccessTokenResponse
import com.reposilite.token.application.AccessTokenComponents
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import panda.std.ResultAssertions.assertOk

internal abstract class AccessTokenSpecification {

    val logger = AggregatedLogger(InMemoryLogger(), PrintStreamLogger(System.out, System.out))

    @TempDir
    lateinit var workingDirectory: Path

    protected val tokenExtensions = Extensions(logger)
    var accessTokenFacade: AccessTokenFacade = AccessTokenComponents(
        journalist = logger,
        extensions = tokenExtensions,
        database = null
    ).accessTokenFacade()

    fun createToken(name: String): CreateAccessTokenResponse =
        assertOk(accessTokenFacade.saveToken(CreateAccessTokenRequest(TEMPORARY, name)))

    fun createToken(name: String, secret: String): AccessTokenDto =
        assertOk(accessTokenFacade.saveToken(CreateAccessTokenRequest(TEMPORARY, name, secret = secret))).accessToken

    fun deleteAllTokens() {
        accessTokenFacade.getAccessTokens().forEach { accessTokenFacade.deleteToken(it.identifier) }
    }
}
