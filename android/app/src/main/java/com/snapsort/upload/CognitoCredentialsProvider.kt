package com.snapsort.upload

import aws.smithy.kotlin.runtime.auth.awscredentials.Credentials
import aws.smithy.kotlin.runtime.auth.awscredentials.CredentialsProvider
import aws.smithy.kotlin.runtime.collections.Attributes
import com.snapsort.common.AppLogger
import com.snapsort.common.Clock
import com.snapsort.data.SettingsRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration.Companion.minutes

/** The Cognito identity calls the provider needs (real one: [SdkCognitoApi]). */
interface CognitoApi {
    /** `GetId`. Throws [CredentialsException] on failure. */
    suspend fun getId(
        region: String,
        identityPoolId: String,
    ): String

    /**
     * `GetCredentialsForIdentity`. Throws [CognitoIdentityNotFoundException] when the identity
     * no longer exists, [CredentialsException] on other failures.
     */
    suspend fun getCredentials(
        region: String,
        identityId: String,
    ): Credentials
}

/** The stored guest identity is gone (e.g. the pool was recreated). */
class CognitoIdentityNotFoundException(
    cause: Throwable? = null,
) : Exception("identity not found", cause)

/** What [S3Uploader] needs from a credentials source. */
interface CredentialSource {
    suspend fun current(): Credentials

    /** Drops cached credentials so the next [current] fetches new ones. */
    fun invalidate()
}

/**
 * Temporary credentials from a Cognito identity pool's guest access (detailed-design 1-5).
 *
 * - Cached in memory only, reused until 5 minutes before they expire.
 * - The guest identity ID is kept in settings; if Cognito no longer knows it, a new one is
 *   fetched once.
 * - Also plugged into the S3 client as its [CredentialsProvider], so signing uses the same cache.
 */
class CognitoCredentialsProvider(
    private val settings: SettingsRepository,
    private val api: CognitoApi,
    private val clock: Clock,
    private val logger: AppLogger,
) : CredentialsProvider,
    CredentialSource {
    private data class Cached(
        val region: String,
        val identityPoolId: String,
        val credentials: Credentials,
    )

    private val mutex = Mutex()

    @Volatile
    private var cached: Cached? = null

    override suspend fun resolve(attributes: Attributes): Credentials = current()

    override suspend fun current(): Credentials =
        mutex.withLock {
            val (region, poolId) = target()
            cached?.takeIf { it.region == region && it.identityPoolId == poolId && isFresh(it.credentials) }?.let { return it.credentials }
            fetch(region, poolId)
        }

    /** Fetches new credentials ignoring the cache (`testConnection`, detailed-design 1-5). */
    suspend fun fresh(): Credentials =
        mutex.withLock {
            val (region, poolId) = target()
            fetch(region, poolId)
        }

    override fun invalidate() {
        cached = null
    }

    private suspend fun target(): Pair<String, String> {
        val s = settings.current()
        val region = s.awsRegion
        val poolId = s.identityPoolId
        if (region == null || poolId == null) throw CredentialsException(transient = false, message = "region or identity pool is not set")
        return region to poolId
    }

    private fun isFresh(c: Credentials): Boolean {
        val exp = c.expiration ?: return false
        val expiresAt = exp.epochSeconds * MILLIS_PER_SECOND + exp.nanosecondsOfSecond / NANOS_PER_MILLI
        return expiresAt - clock.nowMillis() > REFRESH_MARGIN_MILLIS
    }

    private suspend fun fetch(
        region: String,
        poolId: String,
    ): Credentials {
        val credentials =
            try {
                api.getCredentials(region, identityId(region, poolId))
            } catch (e: CognitoIdentityNotFoundException) {
                logger.w("guest identity not found in pool ${AppLogger.maskPoolId(poolId)}; getting a new one")
                settings.clearCognitoIdentityId()
                try {
                    api.getCredentials(region, identityId(region, poolId))
                } catch (again: CognitoIdentityNotFoundException) {
                    throw CredentialsException(transient = false, message = "new guest identity not found", cause = again)
                }
            }
        cached = Cached(region, poolId, credentials)
        return credentials
    }

    private suspend fun identityId(
        region: String,
        poolId: String,
    ): String =
        settings.current().cognitoIdentityId
            ?: api.getId(region, poolId).also { settings.saveCognitoIdentityId(it) }

    companion object {
        /** CREDENTIALS_REFRESH_MARGIN (detailed-design 5-1-1). */
        val REFRESH_MARGIN_MILLIS = 5.minutes.inWholeMilliseconds
        private const val MILLIS_PER_SECOND = 1_000L
        private const val NANOS_PER_MILLI = 1_000_000
    }
}
