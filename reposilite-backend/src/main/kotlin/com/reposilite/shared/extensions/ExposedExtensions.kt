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

package com.reposilite.shared.extensions

import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.statements.api.ExposedConnection
import org.jetbrains.exposed.v1.jdbc.statements.api.JdbcPreparedStatementApi
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.sql.SQLException

fun ExposedConnection<*>.executeQuery(
    query: String,
    returnKeys: Boolean = false
) {
    var statement: JdbcPreparedStatementApi? = null

    try {
        statement = prepareStatement(query, returnKeys)
        statement.executeUpdate()
    } finally {
        statement?.closeIfPossible()
    }
}

internal fun Database.redactedTransaction(block: JdbcTransaction.() -> Unit) {
    try {
        transaction(this) {
            val restoreLogger = unregisterInterceptor(defaultLogger)
            block()

            // Restoring in finally would let Exposed log the failed statement after the block throws.
            if (restoreLogger) {
                registerInterceptor(defaultLogger)
            }
        }
    } catch (exception: SQLException) {
        // Both the driver message and the cause can contain bound values.
        val source = exception.cause ?: exception
        throw SQLException(
            "Database transaction failed (${source.javaClass.name}, SQL state: ${exception.sqlState}, code: ${exception.errorCode})",
            exception.sqlState,
            exception.errorCode
        ).also { it.stackTrace = source.stackTrace }
    }
}

fun Op.Companion.andOf(vararg ops: () -> Op<Boolean>): Op<Boolean> {
    require(ops.isNotEmpty()) { "At least one operation required to build 'and' query" }
    var operation: Op<Boolean>? = null
    ops.forEach { op -> operation = operation?.and(op()) ?: op() }
    return operation!!
}