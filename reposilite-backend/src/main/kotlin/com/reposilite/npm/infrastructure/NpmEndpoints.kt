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

package com.reposilite.npm.infrastructure

import com.reposilite.frontend.FrontendFacade
import com.reposilite.npm.NpmFacade
import com.reposilite.npm.NpmMetadata
import com.reposilite.npm.NpmRepository
import com.reposilite.shared.ContextDsl
import com.reposilite.shared.badRequestError
import com.reposilite.shared.extensions.contentLength
import com.reposilite.shared.notFoundError
import com.reposilite.storage.api.Location
import com.reposilite.storage.api.encodePathSegment
import com.reposilite.web.api.ReposiliteRoute
import com.reposilite.web.api.ReposiliteRoutes
import io.javalin.community.routing.Route.GET
import io.javalin.community.routing.Route.HEAD
import io.javalin.community.routing.Route.PUT
import io.javalin.http.ContentType.APPLICATION_OCTET_STREAM
import io.javalin.http.Context
import io.javalin.http.HandlerType
import io.javalin.http.HttpStatus.CREATED
import panda.std.asError
import panda.std.asSuccess

internal class NpmEndpoints(
    private val npmFacade: NpmFacade,
    private val frontendFacade: FrontendFacade,
) : ReposiliteRoutes() {

    private val packageName = Regex("""(?!_)(?:@[a-z0-9_~-][a-z0-9._~-]*/)?[a-z0-9_~-][a-z0-9._~-]*""")

    private val ping = ReposiliteRoute<Map<String, String>>("/{repository}/-/ping", GET) {
        response = emptyMap<String, String>().asSuccess()
    }

    private val publish = ReposiliteRoute<Map<String, Boolean>>("/{repository}/<name>", PUT) {
        requirePackage { repository, name ->
            authorized(repository.name, name) {
                response = npmFacade
                    .publish(repository, name, ctx.bodyInputStream())
                    .peek {
                        logger.info("DEPLOY | Package $name published to ${repository.name} by ${getSessionIdentifier()}")
                        ctx.status(CREATED)
                    }
                    .map { mapOf("ok" to true) }
            }
        }
    }

    private val tarball = ReposiliteRoute<Context>("/{repository}/<name>/-/{filename}", GET, HEAD) {
        accessed {
            requirePackage { repository, name ->
                response = npmFacade
                    .findTarball(this?.identifier, repository, name, requireParameter("filename"))
                    .flatMap { archive ->
                        ctx.contentType(APPLICATION_OCTET_STREAM)
                        when (ctx.method()) {
                            HandlerType.HEAD -> repository.storageProvider.getFileSize(archive).map { ctx.contentLength(it) }
                            else -> repository.storageProvider.getFile(archive).map { ctx.result(it) }
                        }
                    }
            }
        }
    }

    private val head = ReposiliteRoute<Unit>("/{repository}/<name>", HEAD) {
        accessed {
            requirePackage { repository, name ->
                response = npmFacade.checkPackage(this?.identifier, repository, name)
            }
        }
    }

    private val metadata = ReposiliteRoute<NpmMetadata>("/{repository}/<name>", GET) {
        accessed {
            requirePackage { repository, name ->
                response = npmFacade.findMetadata(this?.identifier, repository, name, registryUrl(ctx, repository.name))
            }
        }
    }

    override val routes = routes(ping, publish, tarball, head, metadata)

    private fun <R> ContextDsl<R>.requirePackage(block: (NpmRepository, Location) -> Unit) {
        val repository = npmFacade.getRepository(requireParameter("repository"))
        val name = requireParameter("name")
        when {
            repository == null -> response = notFoundError()
            name.length > 214 || !packageName.matches(name) -> response = badRequestError("Invalid package name")
            else -> Location.ofRequest(name)
                .peek { block(repository, it) }
                .onError { response = it.asError() }
        }

        response?.onError { ctx.status(it.status) }
    }

    private fun registryUrl(ctx: Context, repository: String): String {
        val prefix = frontendFacade.resolveBasePath(ctx.header(frontendFacade.forwardedPrefixHeader.get()))
        val scheme = if (ctx.header("X-Forwarded-Proto") == "https") "https" else ctx.scheme()
        return "$scheme://${ctx.host()}${prefix.ifEmpty { "/" }}${encodePathSegment(repository)}"
    }

}
