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

import com.reposilite.journalist.Channel
import com.reposilite.journalist.Journalist
import com.reposilite.journalist.Logger
import com.reposilite.plugin.api.Facade
import com.reposilite.status.api.RecordedFailure

internal const val MAX_RECORDED_FAILURES = 256

class FailureFacade(private val journalist: Journalist) : Journalist, Facade {

    private var totalFailures = 0
    private val exceptions = object : LinkedHashMap<String, CachedFailure>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedFailure>): Boolean =
            size > MAX_RECORDED_FAILURES
    }

    fun throwException(identifier: String, throwable: Throwable) =
        throwException(identifier, Channel.ERROR, throwable)

    private fun throwException(identifier: String, channel: Channel, throwable: Throwable) {
        logger.log(channel, identifier)
        logger.exception(channel, throwable)

        val path = identifier.take(1024)
        val causes = generateSequence(throwable) { it.cause }.take(8).toList()
        val signature = causes.joinToString(prefix = "$path|${identifier.hashCode()}|", separator = "|") {
            "${it.javaClass.name}@${it.stackTrace.firstOrNull() ?: "<unknown stacktrace>"}"
        }
        val trace = causes.joinToString(separator = System.lineSeparator()) {
            "  by ${it.javaClass.simpleName}: ${it.message?.take(2048)}${System.lineSeparator()}${stacktraceToList(it)}"
        }

        synchronized(exceptions) {
            val cached = exceptions[signature]
            exceptions[signature] = cached?.copy(occurrences = cached.occurrences + 1)
                ?: CachedFailure(
                    path = path,
                    type = throwable.javaClass.simpleName,
                    message = throwable.message.orEmpty().take(2048),
                    trace = "failure $path${System.lineSeparator()}$trace".trim().take(8192)
                )
            totalFailures++
        }
    }

    private fun stacktraceToList(throwable: Throwable): String =
        throwable.stackTrace
            .take(5)
            .joinToString(prefix = "  at ", separator = System.lineSeparator())
            .takeIf { it.isNotEmpty() }
            ?: "<unknown stacktrace>"

    fun hasFailures() =
        synchronized(exceptions) { exceptions.isNotEmpty() }

    fun getFailuresCount(): Int =
        synchronized(exceptions) { totalFailures }

    fun getFailures(): Collection<String> =
        getRecordedFailures().map { it.trace }

    fun getRecordedFailures(): Collection<RecordedFailure> =
        synchronized(exceptions) { exceptions.values.map { it.toRecordedFailure() } }

    private data class CachedFailure(
        val path: String,
        val type: String,
        val message: String,
        val trace: String,
        val occurrences: Int = 1
    ) {

        fun toRecordedFailure(): RecordedFailure =
            RecordedFailure(
                path = path,
                type = type,
                message = message,
                trace = trace,
                occurrences = occurrences
            )

    }

    override fun getLogger(): Logger =
        journalist.logger

}
