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

@file:Suppress("RemoveRedundantQualifierName")

package com.reposilite.token.infrastructure

import com.reposilite.DatabaseMigrations.MIGRATION_004
import com.reposilite.journalist.Journalist
import com.reposilite.shared.ErrorResponse
import com.reposilite.shared.badRequestError
import com.reposilite.shared.extensions.andOf
import com.reposilite.shared.internalServerError
import com.reposilite.shared.notFoundError
import com.reposilite.token.AccessToken
import com.reposilite.token.AccessTokenIdentifier
import com.reposilite.token.AccessTokenPermission
import com.reposilite.token.AccessTokenPermission.Companion.findAccessTokenPermissionByIdentifier
import com.reposilite.token.AccessTokenRepository
import com.reposilite.token.AccessTokenType.PERSISTENT
import com.reposilite.token.Route
import com.reposilite.token.RoutePermission.Companion.findRoutePermissionByIdentifier
import com.reposilite.token.UNINITIALIZED_ENTITY_ID
import com.reposilite.token.application.AccessTokenPlugin.Companion.MAX_ROUTE_LENGTH
import com.reposilite.token.application.AccessTokenPlugin.Companion.MAX_TOKEN_NAME
import java.sql.SQLException
import java.util.UUID
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ReferenceOption.CASCADE
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.dao.id.IntIdTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.notInSubQuery
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.date
import org.jetbrains.exposed.v1.javatime.timestamp
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import panda.std.Result
import panda.std.asSuccess
import panda.std.firstAndMap

object AccessTokenTable : IntIdTable("access_token") {
    val name = varchar("name", MAX_TOKEN_NAME).uniqueIndex("uq_name")
    val secret = varchar("secret", 512)
    val createdAt = date("createdAt")
    val description = text("description")
    val expiresAt = timestamp("expiresAt").nullable()
}

object PermissionToAccessTokenTable : Table("permission_access_token") {
    val accessTokenId = reference("access_token_id", AccessTokenTable.id, onDelete = CASCADE, onUpdate = CASCADE)
    val permission = varchar("permission", 48)

    init {
        index("index_access_token_id", isUnique = false, accessTokenId)
        uniqueIndex("unique_access_token_id_permission", accessTokenId, permission)
    }
}

object PermissionToRouteTable : Table("permission_route") {
    val accessTokenId = reference("access_token_id", AccessTokenTable.id, onDelete = CASCADE, onUpdate = CASCADE)
    val routeId = javaUUID("route_id")
    val route = varchar("route", MAX_ROUTE_LENGTH)
    val permission = varchar("permission", 48)

    init {
        index("index_access_token_id_route_id", isUnique = false, accessTokenId, routeId)
        uniqueIndex("unique_access_token_id_route_id_permission", accessTokenId, routeId, permission)
    }
}

internal class SqlAccessTokenRepository(
    private val database: Database,
    private val journalist: Journalist,
    private val runMigrations: Array<String>
) : AccessTokenRepository {

    init {
        transaction(database) {
            SchemaUtils.create(AccessTokenTable, PermissionToAccessTokenTable, PermissionToRouteTable)
            SchemaUtils.createMissingTablesAndColumns(AccessTokenTable, PermissionToAccessTokenTable, PermissionToRouteTable)
        }
        runFixes()
    }

    private fun runFixes() {
        // 004 Fix: Remove permissions and routes orphaned by deletes that did not cascade, e.g. on SQLite
        // databases where foreign key enforcement was disabled (see PRAGMA foreign_keys in DatabaseConnection).
        if (MIGRATION_004 in runMigrations) {
            transaction(database) {
                val removedPermissions = PermissionToAccessTokenTable.deleteWhere {
                    PermissionToAccessTokenTable.accessTokenId notInSubQuery AccessTokenTable.select(AccessTokenTable.id)
                }
                val removedRoutes = PermissionToRouteTable.deleteWhere {
                    PermissionToRouteTable.accessTokenId notInSubQuery AccessTokenTable.select(AccessTokenTable.id)
                }
                journalist.logger.info("SqlAccessTokenRepository | Removed $removedPermissions orphaned permission(s) and $removedRoutes orphaned route(s)")
            }
        }
    }

    override fun saveToken(
        accessToken: AccessToken,
        permissions: Set<AccessTokenPermission>?,
        routes: Set<Route>?
    ): Result<AccessToken, ErrorResponse> {
        if (accessToken.owner != null) return badRequestError("Persistent tokens do not support ownership")

        return transaction(database) {
            when (accessToken.identifier.value) {
                UNINITIALIZED_ENTITY_ID -> createAccessToken(accessToken).asSuccess()
                else -> updateAccessToken(accessToken)
            }.peek { token -> replaceGrants(token.identifier, permissions, routes) }
        }
    }

    private fun createAccessToken(accessToken: AccessToken): AccessToken {
        AccessTokenTable.insert {
            it[this.name] = accessToken.name
            it[this.secret] = accessToken.encryptedSecret
            it[this.createdAt] = accessToken.createdAt
            it[this.description] = accessToken.description
            it[this.expiresAt] = accessToken.expiresAt
        }
        return accessToken.copy(identifier = AccessTokenIdentifier(PERSISTENT, getIdByName(accessToken.name)))
    }

    private fun updateAccessToken(accessToken: AccessToken): Result<AccessToken, ErrorResponse> {
        val updated = AccessTokenTable.update({ AccessTokenTable.id eq accessToken.identifier.value }, body = {
            it[this.name] = accessToken.name
            it[this.secret] = accessToken.encryptedSecret
            it[this.createdAt] = accessToken.createdAt
            it[this.description] = accessToken.description
            it[this.expiresAt] = accessToken.expiresAt
        })
        return when {
            updated > 0 || findAccessTokenById(accessToken.identifier) != null -> accessToken.asSuccess()
            else -> notFoundError("Token not found")
        }
    }

    private fun modifyGrants(id: AccessTokenIdentifier, update: () -> Unit): Result<Unit, ErrorResponse> =
        try {
            transaction(database) {
                val token = AccessTokenTable.select(AccessTokenTable.id).where { AccessTokenTable.id eq id.value }.forUpdate()
                if (token.firstOrNull() == null) return@transaction notFoundError("Token not found")
                update().asSuccess()
            }
        } catch (exception: SQLException) {
            journalist.logger.exception(exception)
            internalServerError("Failed to update access token")
        }

    override fun updateGrants(
        id: AccessTokenIdentifier,
        permissions: Set<AccessTokenPermission>?,
        routes: Set<Route>?
    ): Result<Unit, ErrorResponse> =
        modifyGrants(id) { replaceGrants(id, permissions, routes) }

    private fun replaceGrants(
        id: AccessTokenIdentifier,
        permissions: Set<AccessTokenPermission>?,
        routes: Set<Route>?
    ) {
        if (permissions != null) {
            val current = findAccessTokenPermissionsById(id)
            (current - permissions).forEach { removePermission(id, it) }
            (permissions - current).forEach { insertPermission(id, it) }
        }

        if (routes != null) {
            val current = findAccessTokenRoutesById(id)
            (current - routes).forEach { removeRoute(id, it) }
            (routes - current).forEach { insertRoute(id, it) }
        }
    }

    override fun addPermission(id: AccessTokenIdentifier, permission: AccessTokenPermission): Result<AccessTokenPermission, ErrorResponse> =
        modifyGrants(id) { insertPermission(id, permission) }.map { permission }

    private fun insertPermission(id: AccessTokenIdentifier, permission: AccessTokenPermission) {
        PermissionToAccessTokenTable.insert {
            it[this.accessTokenId] = EntityID(id.value, AccessTokenTable)
            it[this.permission] = permission.identifier
        }
    }

    override fun deletePermission(id: AccessTokenIdentifier, permission: AccessTokenPermission): Result<Unit, ErrorResponse> =
        modifyGrants(id) { removePermission(id, permission) }

    private fun removePermission(id: AccessTokenIdentifier, permission: AccessTokenPermission) {
        PermissionToAccessTokenTable.deleteWhere {
            Op.andOf(
                { PermissionToAccessTokenTable.accessTokenId eq id.value },
                { PermissionToAccessTokenTable.permission eq permission.identifier }
            )
        }
    }

    override fun addRoute(id: AccessTokenIdentifier, route: Route): Result<Route, ErrorResponse> {
        if (route.path.length > MAX_ROUTE_LENGTH) return badRequestError("Token route is too long")
        return modifyGrants(id) { insertRoute(id, route) }.map { route }
    }

    private fun insertRoute(id: AccessTokenIdentifier, route: Route) {
        PermissionToRouteTable.insert {
            it[this.accessTokenId] = EntityID(id.value, AccessTokenTable)
            it[this.routeId] = UUID.nameUUIDFromBytes(route.path.toByteArray())
            it[this.route] = route.path
            it[this.permission] = route.permission.identifier
        }
    }

    override fun deleteRoutesByPath(id: AccessTokenIdentifier, path: String): Result<Unit, ErrorResponse> =
        modifyGrants(id) {
            PermissionToRouteTable.deleteWhere {
                Op.andOf(
                    { PermissionToRouteTable.accessTokenId eq id.value },
                    { PermissionToRouteTable.route eq path }
                )
            }
        }

    override fun deleteRoute(id: AccessTokenIdentifier, route: Route): Result<Unit, ErrorResponse> =
        modifyGrants(id) { removeRoute(id, route) }

    private fun removeRoute(id: AccessTokenIdentifier, route: Route) {
        PermissionToRouteTable.deleteWhere {
            Op.andOf(
                { PermissionToRouteTable.accessTokenId eq id.value },
                { PermissionToRouteTable.route eq route.path },
                { PermissionToRouteTable.permission eq route.permission.identifier }
            )
        }
    }

    private fun getIdByName(name: String): Int =
        AccessTokenTable
            .selectAll()
            .where { AccessTokenTable.name eq name }
            .map { it[AccessTokenTable.id] }
            .firstOrNull()
            ?.value
            ?: UNINITIALIZED_ENTITY_ID

    override fun deleteAccessToken(id: AccessTokenIdentifier) {
        transaction(database) {
            AccessTokenTable.deleteWhere { AccessTokenTable.id eq id.value }
        }
    }

    override fun findAccessTokenPermissionsById(id: AccessTokenIdentifier): Set<AccessTokenPermission> =
        transaction(database) {
            PermissionToAccessTokenTable.selectAll().where { PermissionToAccessTokenTable.accessTokenId eq id.value }
                .map { findAccessTokenPermissionByIdentifier(it[PermissionToAccessTokenTable.permission])!! }
                .toSet()
        }

    override fun findAccessTokenRoutesById(id: AccessTokenIdentifier): Set<Route> =
        transaction(database) {
            PermissionToRouteTable.selectAll().where { PermissionToRouteTable.accessTokenId eq id.value }
                .map { Route(it[PermissionToRouteTable.route], findRoutePermissionByIdentifier(it[PermissionToRouteTable.permission]).get()) }
                .toSet()
        }

    private fun toAccessToken(result: ResultRow): AccessToken =
        AccessToken(
            AccessTokenIdentifier(PERSISTENT, result[AccessTokenTable.id].value),
            result[AccessTokenTable.name],
            result[AccessTokenTable.secret],
            result[AccessTokenTable.createdAt],
            result[AccessTokenTable.description],
            result[AccessTokenTable.expiresAt]
        )

    override fun findAccessTokenByName(name: String): AccessToken? =
        transaction(database) {
            AccessTokenTable.selectAll().where { AccessTokenTable.name eq name }.firstAndMap { toAccessToken(it) }
        }

    override fun findAccessTokenById(id: AccessTokenIdentifier): AccessToken? =
        transaction(database) {
            AccessTokenTable.selectAll().where { AccessTokenTable.id eq id.value }.firstAndMap { toAccessToken(it) }
        }

    override fun findAll(): Collection<AccessToken> =
        transaction(database) {
            AccessTokenTable.selectAll().map { toAccessToken(it) }
        }

    override fun countAccessTokens(): Long =
        transaction(database) {
            AccessTokenTable.selectAll().count()
        }

}
