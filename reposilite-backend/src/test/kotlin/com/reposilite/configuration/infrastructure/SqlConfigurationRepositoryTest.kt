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

package com.reposilite.configuration.infrastructure

import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.core.SqlLogger
import org.jetbrains.exposed.v1.core.Transaction
import org.jetbrains.exposed.v1.core.statements.StatementContext
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.core.statements.expandArgs
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.sqlite.SQLiteErrorCode.SQLITE_READONLY
import java.nio.file.Path
import java.sql.SQLException

internal class SqlConfigurationRepositoryTest {

    @Test
    fun `should exclude settings writes from expanded SQL logs`(@TempDir directory: Path) {
        // given: a database that records SQL with bound values
        val statements = mutableListOf<String>()
        val config = DatabaseConfig {
            sqlLogger = object : SqlLogger {
                override fun log(context: StatementContext, transaction: Transaction) {
                    statements.add(context.expandArgs(transaction))
                }
            }
        }
        val database = Database.connect("jdbc:sqlite:${directory.resolve("settings.db")}", databaseConfig = config)
        val repository = SqlConfigurationRepository(database)
        statements.clear()

        // when: settings are inserted and updated
        repository.saveConfiguration("shared", "first-secret")
        transaction(database) {
            repository.saveConfiguration("shared", "second-secret")

            // then: ordinary queries in the same transaction still log without exposing either value
            assertThat(repository.findConfiguration("shared")).isEqualTo("second-secret")
        }
        assertThat(statements).isNotEmpty()
        assertThat(statements.joinToString()).doesNotContain("first-secret", "second-secret")

        // when: SQLite rejects a settings update
        val failure = assertThrows<SQLException> {
            transaction(database) {
                maxAttempts = 1
                exec("PRAGMA query_only = ON", explicitStatementType = StatementType.OTHER)
                repository.saveConfiguration("shared", "rejected-secret")
            }
        }

        // then: Exposed does not log the rejected value during error handling
        assertThat(failure.errorCode).isEqualTo(SQLITE_READONLY.code)
        assertThat(statements.joinToString()).doesNotContain("rejected-secret")
    }

}
