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

package com.reposilite.shared

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import panda.std.ResultAssertions.assertError

internal class BasicAuthenticationTest {

    @ParameterizedTest
    @ValueSource(strings = ["Basic", "xBasic"])
    fun `should reject malformed Base64 credentials`(method: String) {
        // given: an authorization header with invalid Base64
        val header = "$method invalid!"

        // when: credentials are extracted from the header
        val result = extractFromHeader(header)

        // then: the request is rejected as unauthorized
        assertError(unauthorized("Invalid authorization credentials format"), result)
    }

}
