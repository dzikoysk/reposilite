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

import com.reposilite.shared.extensions.routePattern
import com.reposilite.web.api.ReposiliteRoute
import com.reposilite.web.api.ReposiliteRoutes
import io.javalin.community.routing.Route.AFTER

internal class EndpointAccessLoggingHandler : ReposiliteRoutes() {

    private val collectRequests = ReposiliteRoute<Unit>("/<*>", AFTER) {
        logger.debug("${ctx.method()} ${ctx.routePattern()} from ${ctx.ip()}")
    }

    override val routes = routes(collectRequests)

}
