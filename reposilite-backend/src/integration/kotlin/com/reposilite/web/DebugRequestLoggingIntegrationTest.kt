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

@file:Suppress("FunctionName")

package com.reposilite.web

import com.reposilite.RecommendedLocalSpecificationJunitExtension
import com.reposilite.web.specification.DebugRequestLoggingIntegrationSpecification
import io.javalin.http.HttpStatus.OK
import io.javalin.http.HttpStatus.UNAUTHORIZED
import kong.unirest.core.Unirest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

private const val SYNTHETIC_SECRET = "synthetic-debug-secret"

@ExtendWith(RecommendedLocalSpecificationJunitExtension::class)
internal class DebugRequestLoggingIntegrationTest : DebugRequestLoggingIntegrationSpecification() {

    @Test
    fun `should not log mirror credentials when settings are saved and fetched`() {
        // given: a management token
        val (name, secret) = useDefaultManagementToken()

        // when: settings are saved and fetched
        val updateResponse = saveMirrorCredentials(SYNTHETIC_SECRET)
        val fetchResponse = Unirest.get("$base/api/settings/domain/maven")
            .basicAuth(name, secret)
            .asString()

        // then: the request paths are logged without credentials
        assertSuccessResponse(OK, updateResponse)
        assertSuccessResponse(OK, fetchResponse) { assertThat(it).contains(SYNTHETIC_SECRET) }
        awaitLog("PUT /api/settings/domain/maven from ")
        awaitLog("PUT /api/settings/domain/maven returned 200")
        awaitLog("GET /api/settings/domain/maven returned 200")
        awaitLog("route=/api/settings/domain/{name}")
        awaitLog("response=application/json")
        assertNotLogged(SYNTHETIC_SECRET, "synthetic-login", secret, basicCredentials(name, secret))
    }

    @Test
    fun `should omit credentials when authorization fails`() {
        // when: a rejected request carries credentials
        val response = Unirest.post("$base/api/restricted")
            .header("Authorization", "Bearer $SYNTHETIC_SECRET-authorization")
            .header("X-Synthetic", "$SYNTHETIC_SECRET-header")
            .header("Cookie", "session=$SYNTHETIC_SECRET-cookie")
            .queryString("token", "$SYNTHETIC_SECRET-query")
            .field("password", "$SYNTHETIC_SECRET-form")
            .asEmpty()

        // then: the access, error and request logs keep the path without credentials
        assertErrorResponse(UNAUTHORIZED, response)
        awaitLog("POST /api/restricted from ")
        awaitLog("ERR RESULT | POST /api/restricted errored with 401")
        awaitLog("POST /api/restricted returned 401")
        awaitLog("request=application/x-www-form-urlencoded")
        assertNotLogged(SYNTHETIC_SECRET)
    }

    @Test
    fun `should not log WebSocket messages and close reasons`() {
        // given: a management token for the remote console
        val (name, secret) = useDefaultManagementToken()

        // when: the client authenticates and closes the connection
        authenticateAndCloseConsole(name, secret, queryToken = "$SYNTHETIC_SECRET-query", closeReason = "$SYNTHETIC_SECRET-reason")

        // then: only the connection lifecycle is logged
        awaitLog("WS | /api/console/sock connected")
        awaitLog("WS | /api/console/sock closed with status 1000")
        assertNotLogged(SYNTHETIC_SECRET, secret)
    }

}
