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

package com.reposilite.auth

import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.Expiry
import com.github.benmanes.caffeine.cache.Ticker
import com.reposilite.auth.api.Credentials
import com.reposilite.auth.api.SessionDetails
import com.reposilite.auth.application.BruteForceProtectionSettings
import com.reposilite.journalist.Journalist
import com.reposilite.journalist.Logger
import com.reposilite.plugin.api.Facade
import com.reposilite.shared.ErrorResponse
import com.reposilite.shared.notFoundError
import com.reposilite.shared.unauthorizedError
import com.reposilite.token.AccessTokenFacade
import com.reposilite.token.AccessTokenIdentifier
import com.reposilite.token.api.AccessTokenDto
import com.reposilite.token.api.AccessTokenLifecycleEvent
import panda.std.Result
import panda.std.asSuccess
import panda.std.reactive.Reference
import java.time.Clock
import java.time.Duration
import java.util.SortedSet
import java.util.concurrent.TimeUnit.HOURS

private val MAX_CREDENTIAL_AGE = Duration.ofMinutes(10)

private data class FailedAttempt(
    val count: Int,
    val firstFailureMillis: Long
)

class AuthenticationFacade internal constructor(
    private val journalist: Journalist,
    private val authenticators: SortedSet<Authenticator>,
    private val accessTokenFacade: AccessTokenFacade,
    private val bruteForceProtectionSettings: Reference<BruteForceProtectionSettings>,
    private val clock: Clock,
    private val ticker: Ticker
) : Journalist, Facade {

    constructor(
        journalist: Journalist,
        authenticators: SortedSet<Authenticator>,
        accessTokenFacade: AccessTokenFacade,
        bruteForceProtectionSettings: Reference<BruteForceProtectionSettings> = Reference.reference(BruteForceProtectionSettings())
    ) : this(
        journalist, authenticators, accessTokenFacade, bruteForceProtectionSettings,
        Clock.systemUTC(), Ticker.systemTicker()
    )

    @Volatile
    private var authenticationCache = createAuthenticationCache()

    init {
        accessTokenFacade.lifecycleEvents.registerEvent<AccessTokenLifecycleEvent> {
            authenticationCache = createAuthenticationCache()
        }
    }

    private val failedAttempts: Cache<String, FailedAttempt> by lazy {
        Caffeine
            .newBuilder()
            .ticker(ticker)
            .expireAfterWrite(1, HOURS)
            .build()
    }

    fun registerAuthenticator(authenticator: Authenticator) {
        this.authenticators.add(authenticator)
    }

    fun authenticateByCredentials(credentials: Credentials): Result<out AccessTokenDto, ErrorResponse> {
        if (isBruteForceBlocked(credentials.ip)) {
            return unauthorizedError("Invalid authorization credentials")
        }

        val cache = authenticationCache
        val result =
            cache
                .getIfPresent(credentials)
                ?.takeUnless { it.isExpired(clock.instant()) }
                ?.asSuccess()
                ?: authenticators
                    .asSequence()
                    .filter { it.enabled() }
                    .map { authenticator ->
                        authenticator
                            .authenticate(credentials)
                            .onError { logger.debug("${credentials.name}@${credentials.ip} failed to authenticate with ${authenticator.realm()} realm due to $it") }
                    }
                    .firstOrNull { it.isOk }
                    ?.peek { cache.put(credentials, it) }
                ?: unauthorizedError("Invalid authorization credentials")

        trackBruteForceAttempt(ip = credentials.ip, success = result.isOk)
        return result
    }

    private fun createAuthenticationCache(): Cache<Credentials, AccessTokenDto> =
        Caffeine.newBuilder()
            .maximumSize(16)
            .ticker(ticker)
            .expireAfter(Expiry.writing<Credentials, AccessTokenDto> { _, token ->
                val remaining = token.expiresAt?.let { Duration.between(clock.instant(), it) }
                remaining?.coerceIn(Duration.ZERO, MAX_CREDENTIAL_AGE) ?: MAX_CREDENTIAL_AGE
            })
            .build()

    private fun isBruteForceBlocked(ip: String): Boolean {
        if (bruteForceProtectionSettings.map { !it.enabled }) {
            return false
        }

        val attempt = failedAttempts.getIfPresent(ip) ?: return false

        if (attempt.count < bruteForceProtectionSettings.map { it.maxAttempts }) {
            return false
        }

        val banDuration = bruteForceProtectionSettings.map { it.banDurationSeconds } * 1000
        val trackedDuration = clock.millis() - attempt.firstFailureMillis

        if (trackedDuration < banDuration) {
            return true // Host is still blocked
        }

        failedAttempts.invalidate(ip) // Ban duration has passed, unblocking the host
        return false
    }

    private fun trackBruteForceAttempt(ip: String, success: Boolean) {
        if (bruteForceProtectionSettings.map { !it.enabled }) {
            return
        }

        if (success) {
            failedAttempts.invalidate(ip)
            return
        }

        val current = failedAttempts.getIfPresent(ip)
        val updated =
            FailedAttempt(
                count = (current?.count ?: 0) + 1,
                firstFailureMillis = current?.firstFailureMillis ?: clock.millis()
            )
        failedAttempts.put(ip, updated)

        if (updated.count == bruteForceProtectionSettings.map { it.maxAttempts }) {
            logger.warn("Brute force protection: IP $ip has been blocked after ${bruteForceProtectionSettings.map { it.maxAttempts }} failed authentication attempts")
        }
    }

    fun getSessionDetails(identifier: AccessTokenIdentifier): Result<SessionDetails, ErrorResponse> =
        accessTokenFacade.getAccessTokenById(identifier)
            ?.let {
                SessionDetails(
                    accessToken = it,
                    permissions = accessTokenFacade.getPermissions(it.identifier),
                    routes = accessTokenFacade.getRoutes(it.identifier)
                )
            }
            ?.asSuccess()
            ?: notFoundError("Token $identifier not found")

    override fun getLogger(): Logger =
        journalist.logger

}
