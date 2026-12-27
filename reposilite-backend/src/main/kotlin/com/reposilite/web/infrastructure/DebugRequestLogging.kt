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

package com.reposilite.web.infrastructure

import com.reposilite.journalist.Logger
import com.reposilite.shared.extensions.uri
import io.javalin.config.JavalinConfig
import io.javalin.http.Header.AUTHORIZATION
import io.javalin.http.Header.CACHE_CONTROL
import io.javalin.http.Header.CONTENT_ENCODING
import io.javalin.http.Header.CONTENT_LENGTH

internal fun JavalinConfig.enableDebugRequestLogging(logger: Logger) {
    requestLogger.http { ctx, duration ->
        val route = ctx.endpoints().matchedHttpEndpoint()?.path ?: "<unmatched>"
        val response = ctx.res()
        val details = listOfNotNull(
            "${ctx.method()} ${ctx.uri()} returned ${response.status} in ${duration.toInt()} ms",
            "route=$route",
            contentDetails("request", ctx.contentType(), ctx.req().contentLengthLong),
            contentDetails("response", response.contentType, response.getHeader(CONTENT_LENGTH)?.toLongOrNull()),
            ctx.header(AUTHORIZATION)?.let { "Authorization=[redacted]" },
            response.getHeader(CONTENT_ENCODING)?.let { "encoding=$it" },
            response.getHeader(CACHE_CONTROL)?.let { "cache=$it" }
        )
        logger.info(details.joinToString(" | "))
    }

    requestLogger.ws { ws ->
        ws.onConnect { ctx -> logger.info("WS | ${ctx.endpoint().path} connected") }
        ws.onClose { ctx -> logger.info("WS | ${ctx.endpoint().path} closed with status ${ctx.status()}") }
        ws.onError { ctx ->
            val error = ctx.error()?.javaClass?.name ?: "unknown error"
            logger.info("WS | ${ctx.endpoint().path} failed with $error")
        }
    }
}

private fun contentDetails(label: String, contentType: String?, length: Long?): String? {
    val size = length?.takeIf { it >= 0 }?.let { "$it B" }
    val details = listOfNotNull(contentType, size)
    return if (details.isEmpty()) null else "$label=${details.joinToString(", ")}"
}
