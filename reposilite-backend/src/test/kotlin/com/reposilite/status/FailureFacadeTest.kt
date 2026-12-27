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

import com.reposilite.status.api.RecordedFailure
import com.reposilite.status.specification.FailureSpecification
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

internal class FailureFacadeTest : FailureSpecification() {

    @Test
    fun `should store failure`() {
        // given: an exception with a message
        val message = "Unlucky"
        val exception = failure(message)

        // when: an error has been registered in failure facade
        failureFacade.throwException("PATH /com/reposilite", exception)

        // then: service properly registered thrown exception
        val recordedFailure = RecordedFailure(
            path = "PATH /com/reposilite",
            type = "RuntimeException",
            message = message,
            trace = trace(message),
            occurrences = 1
        )
        assertThat(failureFacade.hasFailures()).isTrue
        assertThat(failureFacade.getRecordedFailures()).containsExactly(recordedFailure)
        assertThat(failureFacade.getFailures()).containsExactly(recordedFailure.trace)
    }

    @Test
    fun `should count duplicated failures`() {
        // when: the same source fails more than once
        listOf("Unlucky", "Still unlucky").forEach { message ->
            failureFacade.throwException("PATH /com/reposilite", failure(message))
        }

        // then: the failure is stored once with an incremented occurrence count
        val recordedFailure = RecordedFailure(
            path = "PATH /com/reposilite",
            type = "RuntimeException",
            message = "Unlucky",
            trace = trace("Unlucky"),
            occurrences = 2
        )
        assertThat(failureFacade.getRecordedFailures()).containsExactly(recordedFailure)
        assertThat(failureFacade.getFailures()).containsExactly(recordedFailure.trace)
        assertThat(failureFacade.getFailuresCount()).isEqualTo(2)
    }

    @Test
    fun `should limit recorded failures without losing the total count`() {
        // given: the failure history is full
        repeat(MAX_RECORDED_FAILURES) { index ->
            failureFacade.throwException("failure-$index", failure("unexpected"))
        }

        // when: a new failure is recorded
        failureFacade.throwException("new-failure", failure("unexpected"))

        // then: the history stays bounded and the total includes evicted failures
        assertThat(failureFacade.getRecordedFailures()).hasSize(MAX_RECORDED_FAILURES)
        assertThat(failureFacade.getFailuresCount()).isEqualTo(MAX_RECORDED_FAILURES + 1)
    }

    @Test
    fun `should keep failures separate when their truncated paths match`() {
        // given: two paths differ only beyond the stored prefix
        val prefix = "x".repeat(1024)
        val message = "y".repeat(2049)

        // when: both paths fail with the same message
        failureFacade.throwException("${prefix}a", failure(message))
        failureFacade.throwException("${prefix}b", failure(message))

        // then: both failures are retained with truncated diagnostics
        val failures = failureFacade.getRecordedFailures()
        assertThat(failures).hasSize(2)
        failures.forEach { recordedFailure ->
            assertThat(recordedFailure.path).isEqualTo(prefix)
            assertThat(recordedFailure.message).isEqualTo(message.take(2048))
        }
    }

    @Test
    fun `should truncate long failure traces`() {
        // given: four causes whose messages alone fill the trace limit
        val message = "x".repeat(2048)
        var exception = failure(message)
        repeat(3) { exception = failure(message, exception) }

        // when: the failure is recorded
        failureFacade.throwException("PATH /com/reposilite", exception)

        // then: the full trace is capped even though each message fits
        assertThat(failureFacade.getFailures().single()).hasSize(8192)
    }

    @Test
    fun `should separate failures with different root causes`() {
        // when: the same source and wrapper location fail for different reasons
        failureFacade.throwException(
            "PATH /com/reposilite",
            failure("Wrapped failure", cause(IllegalArgumentException("invalid")))
        )
        failureFacade.throwException(
            "PATH /com/reposilite",
            failure("Wrapped failure", cause(IllegalStateException("unavailable")))
        )

        // then: each root cause is recorded as a separate failure
        assertThat(failureFacade.getRecordedFailures()).containsExactlyInAnyOrder(
            RecordedFailure(
                path = "PATH /com/reposilite",
                type = "RuntimeException",
                message = "Wrapped failure",
                trace = trace("Wrapped failure", "IllegalArgumentException: invalid"),
                occurrences = 1
            ),
            RecordedFailure(
                path = "PATH /com/reposilite",
                type = "RuntimeException",
                message = "Wrapped failure",
                trace = trace("Wrapped failure", "IllegalStateException: unavailable"),
                occurrences = 1
            )
        )
    }

}
