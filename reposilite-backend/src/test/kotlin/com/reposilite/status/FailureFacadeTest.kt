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
    fun `should bound failure history without losing the total count`() {
        // when: more unique failures occur than the history can retain
        repeat(MAX_RECORDED_FAILURES + 1) { index ->
            failureFacade.throwException("failure-$index", failure("unexpected"))
        }

        // then: only a bounded sample is retained
        val paths = failureFacade.getRecordedFailures().map { it.path }
        assertThat(paths).hasSize(MAX_RECORDED_FAILURES)
        assertThat(paths).doesNotContain("failure-0").contains("failure-$MAX_RECORDED_FAILURES")
        assertThat(failureFacade.getFailuresCount()).isEqualTo(MAX_RECORDED_FAILURES + 1)
    }

    @Test
    fun `should limit retained diagnostics and distinguish long paths`() {
        val prefix = "x".repeat(9000)
        failureFacade.throwException("${prefix}a", failure(prefix))
        failureFacade.throwException("${prefix}b", failure(prefix))

        val failures = failureFacade.getRecordedFailures()
        assertThat(failures).hasSize(2)
        failures.forEach {
            assertThat(it.path).hasSizeLessThanOrEqualTo(1024)
            assertThat(it.message).hasSizeLessThanOrEqualTo(2048)
            assertThat(it.trace).hasSizeLessThanOrEqualTo(8192)
        }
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
