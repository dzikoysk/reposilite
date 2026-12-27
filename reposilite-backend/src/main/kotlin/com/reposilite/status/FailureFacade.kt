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

package com.reposilite.status

import com.github.benmanes.caffeine.cache.Caffeine
import com.reposilite.journalist.Channel
import com.reposilite.journalist.Journalist
import com.reposilite.journalist.Logger
import com.reposilite.plugin.api.Facade
import com.reposilite.status.api.RecordedFailure
import java.util.concurrent.atomic.AtomicInteger

internal const val MAX_RECORDED_FAILURES = 256

class FailureFacade(private val journalist: Journalist) : Journalist, Facade {

    private val totalFailures = AtomicInteger()
    private val exceptions = Caffeine.newBuilder()
        .maximumSize(MAX_RECORDED_FAILURES.toLong())
        .executor(Runnable::run)
        .build<String, RecordedFailure>()
        .asMap()

    fun throwException(identifier: String, throwable: Throwable) {
        logger.log(Channel.ERROR, identifier)
        logger.exception(Channel.ERROR, throwable)

        val path = identifier.take(1024)
        val causes = generateSequence(throwable) { it.cause }.take(8).toList()
        val signature = causes.joinToString(prefix = "$path|${identifier.hashCode()}|", separator = "|") {
            "${it.javaClass.name}@${it.stackTrace.firstOrNull() ?: "<unknown stacktrace>"}"
        }
        val trace = causes.joinToString(separator = System.lineSeparator()) {
            "  by ${it.javaClass.simpleName}: ${it.message?.take(2048)}${System.lineSeparator()}${stacktraceToList(it)}"
        }

        exceptions.compute(signature) { _, cached ->
            cached?.copy(occurrences = cached.occurrences + 1)
                ?: RecordedFailure(
                    path = path,
                    type = throwable.javaClass.simpleName,
                    message = throwable.message.orEmpty().take(2048),
                    trace = "failure $path${System.lineSeparator()}$trace".trim().take(8192),
                    occurrences = 1
                )
        }
        totalFailures.incrementAndGet()
    }

    private fun stacktraceToList(throwable: Throwable): String =
        throwable.stackTrace
            .take(5)
            .joinToString(prefix = "  at ", separator = System.lineSeparator())
            .takeIf { it.isNotEmpty() }
            ?: "<unknown stacktrace>"

    fun hasFailures() =
        exceptions.isNotEmpty()

    fun getFailuresCount(): Int =
        totalFailures.get()

    fun getFailures(): Collection<String> =
        getRecordedFailures().map { it.trace }

    fun getRecordedFailures(): Collection<RecordedFailure> =
        exceptions.values.toList()

    override fun getLogger(): Logger =
        journalist.logger

}
