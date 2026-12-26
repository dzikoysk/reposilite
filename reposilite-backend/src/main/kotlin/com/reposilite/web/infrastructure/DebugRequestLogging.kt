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
import io.javalin.config.JavalinConfig
import io.javalin.http.Context

// The concrete path can contain credentials even when there is no matching route.
internal fun Context.routePattern(): String =
    endpoints().matchedHttpEndpoint()?.path ?: "<unmatched>"

internal fun JavalinConfig.enableDebugRequestLogging(logger: Logger) {
    requestLogger.http { ctx, duration ->
        logger.info("${ctx.method()} ${ctx.routePattern()} returned ${ctx.res().status} in ${duration.toInt()} ms")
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
