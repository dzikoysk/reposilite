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

package com.reposilite.token.infrastructure

import com.reposilite.console.CommandContext
import com.reposilite.console.CommandStatus.FAILED
import com.reposilite.console.api.ReposiliteCommand
import com.reposilite.token.AccessTokenFacade
import com.reposilite.token.AccessTokenPermission
import com.reposilite.token.AccessTokenType.PERSISTENT
import com.reposilite.token.api.CreateAccessTokenRequest
import com.reposilite.token.api.UpdateAccessTokenRequest
import picocli.CommandLine.Command
import picocli.CommandLine.Option
import picocli.CommandLine.Parameters

@Command(name = "tokens", description = ["List all generated tokens"])
internal class TokensCommand(private val accessTokenFacade: AccessTokenFacade) : ReposiliteCommand {

    override fun execute(context: CommandContext) {
        context.append("Tokens (${accessTokenFacade.count()})")

        accessTokenFacade.getAccessTokens().forEach { token ->
            context.append("- ${token.name}: ${accessTokenFacade.getPermissions(token.identifier)}")
            val routes = accessTokenFacade.getRoutes(token.identifier)

            routes.groupBy { it.path }
                .forEach { (route, permissions) ->
                    context.append("  > $route : ${permissions.map { it.permission } }")
                }

            if (routes.isEmpty()) {
                context.append("  > ~ no routes ~")
            }
        }
    }

}

@Command(name = "token-generate", description = ["Generate a new access token"])
internal class KeygenCommand(private val accessTokenFacade: AccessTokenFacade) : ReposiliteCommand {

    @Option(names = ["--secret", "-s"], description = ["Override generated token with custom secret"], required = false)
    var secret: String? = null

    @Option(names = ["--silent"], description = ["Do not print the generated token secret to the console"], required = false)
    var silent: Boolean = false

    @Parameters(index = "0", paramLabel = "<name>", description = ["Access token name"])
    private lateinit var name: String

    @Parameters(index = "1", paramLabel = "[<permissions>]", defaultValue = "", description = [
        "Access token permissions, e.g. m, optional. Available permissions",
        "m - marks token as management token and grants access to all features and paths by default (access_token:manager)"
    ])
    private lateinit var permissions: String

    override val sensitiveInput: Boolean
        get() = secret != null

    override fun execute(context: CommandContext) {
        val mappedPermissions = mapPermissions(context, permissions) ?: return

        val response = accessTokenFacade.saveToken(
            CreateAccessTokenRequest(
                type = PERSISTENT,
                name = name,
                secret = secret,
                permissions = mappedPermissions
            )
        ).onError {
            context.status = FAILED
            context.append(it.message)
        }.orNull() ?: return

        if (silent) {
            context.append("Generated new access token for $name with '$permissions' permissions.")
        } else {
            context.append("Generated new access token for $name with '$permissions' permissions. Secret:")
            context.append(response.secret)
        }
    }

}

@Command(name = "token-modify", description = ["Change token permissions"])
internal class ChModCommand(private val accessTokenFacade: AccessTokenFacade) : ReposiliteCommand {

    @Parameters(index = "0", paramLabel = "<name>", description = ["Name of token to update"])
    private lateinit var name: String

    @Parameters(index = "1", paramLabel = "<permissions>", description = ["New permissions"])
    private lateinit var permissions: String

    override fun execute(context: CommandContext) {
        val mappedPermissions = mapPermissions(context, permissions) ?: return

        accessTokenFacade.updateAccessToken(name, UpdateAccessTokenRequest(permissions = mappedPermissions))
            .peek { context.append("Permissions have been changed to '$permissions'") }
            .onError {
                context.status = FAILED
                context.append(if (it.status == 404) "Token '$name' not found" else it.message)
            }
    }

}

private fun mapPermissions(context: CommandContext, permissions: String): Set<AccessTokenPermission>? {
    val mappedPermissions = permissions.toCharArray()
        .map { AccessTokenPermission.findAccessTokenPermissionByShortcut(it.toString()) }
        .takeIf { it.none { element -> element == null } }
        ?.filterNotNull()
        ?.toSet()

    if (mappedPermissions == null) {
        context.status = FAILED
        context.append("Unknown permissions '$permissions'. Type 'help token-generate' to display supported permissions")
        return null
    }

    return mappedPermissions
}

@Command(name = "token-rename", description = ["Change token name"])
internal class ChNameCommand(private val accessTokenFacade: AccessTokenFacade) : ReposiliteCommand {

    @Parameters(index = "0", paramLabel = "<name>", description = ["Name of token to update"])
    private lateinit var name: String

    @Parameters(index = "1", paramLabel = "<new name>", description = ["New token name"])
    private lateinit var updatedName: String

    override fun execute(context: CommandContext) {
        val token = accessTokenFacade.getAccessToken(name)
        if (token == null) {
            context.status = FAILED
            context.append("Token '$name' not found")
            return
        }

        accessTokenFacade.updateTokenDetails(token.copy(name = updatedName))
            .peek { context.append("Token name has been changed from '$name' to '$updatedName'") }
            .onError {
                context.status = FAILED
                context.append(if (it.status == 404) "Token '$name' not found" else it.message)
            }
    }

}

@Command(name = "token-revoke", description = ["Revoke token"])
internal class RevokeCommand(private val accessTokenFacade: AccessTokenFacade) : ReposiliteCommand {

    @Parameters(index = "0", paramLabel = "<name>", description = ["Name of token to revoke"])
    private lateinit var name: String

    override fun execute(context: CommandContext) {
        val token = accessTokenFacade.getAccessToken(name)
        if (token == null) {
            context.status = FAILED
            context.append("Token '$name' not found")
            return
        }

        accessTokenFacade.deleteToken(token.identifier)
            .peek { context.append("Token for '$name' has been revoked") }
            .onError {
                context.status = FAILED
                context.append(it.message)
            }
    }

}

@Command(name = "token-regenerate", description = ["Regenerate token secret"])
internal class RegenerateCommand(private val accessTokenFacade: AccessTokenFacade) : ReposiliteCommand {

    @Parameters(index = "0", paramLabel = "<name>", description = ["Name of token to revoke"])
    private lateinit var name: String

    @Option(names = ["--secret", "-s"], description = ["Override generated token with custom secret"], required = false)
    var secret: String? = null

    @Option(names = ["--silent"], description = ["Do not print regenerated token secret"], required = false)
    var silent: Boolean = false

    override val sensitiveInput: Boolean
        get() = secret != null

    override fun execute(context: CommandContext) {
        accessTokenFacade.getAccessToken(name)
            ?.also { token ->
                accessTokenFacade.regenerateAccessToken(token, secret)
                    .peek {
                        if (silent) {
                            context.append("Secret for '$name' has been regenerated")
                        } else {
                            context.append("New secret for '$name': $it")
                        }
                    }
                    .onError {
                        context.status = FAILED
                        context.append(if (it.status == 404) "Token '$name' not found" else it.message)
                    }
            }
            ?: run {
                context.status = FAILED
                context.append("Token '$name' not found")
            }
    }

}
