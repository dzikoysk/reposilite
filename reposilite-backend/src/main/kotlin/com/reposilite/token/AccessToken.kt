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
package com.reposilite.token

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonFormat
import com.fasterxml.jackson.annotation.JsonIgnore
import com.reposilite.shared.ErrorResponse
import com.reposilite.shared.badRequestError
import com.reposilite.token.AccessTokenType.PERSISTENT
import com.reposilite.token.api.AccessTokenDto
import com.reposilite.token.application.AccessTokenPlugin.Companion.MAX_TOKEN_NAME
import com.reposilite.user.UserId
import panda.std.Result
import panda.std.asSuccess
import java.time.Instant
import java.time.LocalDate

const val UNINITIALIZED_ENTITY_ID: Int = -1

enum class AccessTokenType {
    PERSISTENT,
    TEMPORARY
}

data class AccessTokenIdentifier(
    val type: AccessTokenType = PERSISTENT,
    val value: Int = UNINITIALIZED_ENTITY_ID,
)

data class AccessToken(
    val identifier: AccessTokenIdentifier = AccessTokenIdentifier(),
    val name: String,
    val encryptedSecret: String = "",
    val createdAt: LocalDate = LocalDate.now(),
    val description: String = "",
    val expiresAt: Instant? = null,
    @get:JsonIgnore
    val owner: UserId? = null,
) {

    init {
        validateName(name).orThrow { IllegalStateException(it.message) }
    }

    companion object {
        internal fun validateName(name: String): Result<Unit, ErrorResponse> =
            when {
                name.length >= MAX_TOKEN_NAME -> badRequestError("Access token name is too long")
                ':' in name -> badRequestError("Token name cannot contain ':' character")
                else -> Unit.asSuccess()
            }
    }

    fun isExpired(): Boolean =
        isExpired(Instant.now())

    internal fun isExpired(at: Instant): Boolean =
        expiresAt != null && at.isAfter(expiresAt)

    fun toDto(): AccessTokenDto =
        AccessTokenDto(
            identifier = identifier,
            name = name,
            createdAt = createdAt,
            description = description,
            expiresAt = expiresAt,
        )

}

@JsonFormat(shape = JsonFormat.Shape.OBJECT)
enum class AccessTokenPermission(val identifier: String, val shortcut: String) {

    MANAGER("access-token:manager", "m");

    companion object {

        fun findAccessTokenPermissionByIdentifier(identifier: String): AccessTokenPermission? =
            entries.firstOrNull { it.identifier == identifier }

        fun findAccessTokenPermissionByShortcut(shortcut: String): AccessTokenPermission? =
            entries.firstOrNull { it.shortcut == shortcut }

        fun findByAny(permission: String): AccessTokenPermission? =
            findAccessTokenPermissionByIdentifier(permission) ?: findAccessTokenPermissionByShortcut(permission)

        @JsonCreator
        @JvmStatic
        fun fromObject(data: Map<String, String>): AccessTokenPermission =
            findAccessTokenPermissionByIdentifier(data["identifier"]!!) ?: throw IllegalArgumentException("Unknown access token ($data)")

    }

}
