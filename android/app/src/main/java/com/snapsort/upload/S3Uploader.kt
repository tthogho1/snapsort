package com.snapsort.upload

import com.snapsort.common.AppLogger
import com.snapsort.common.ErrorCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.io.FileNotFoundException
import java.io.InputStream
import kotlin.time.Duration

/** Where and how one photo is stored in S3. [metadata] keys have no `x-amz-meta-` prefix. */
data class UploadTarget(
    val region: String,
    val bucket: String,
    val key: String,
    val contentType: String,
    val metadata: Map<String, String>,
)

/** Opens the original photo. Called once per attempt, because a sent stream cannot be reused. */
fun interface StreamOpener {
    /** Throws [FileNotFoundException] if the file is gone. */
    fun open(): InputStream
}

data class UploadRequest(
    val target: UploadTarget,
    /** From the folder scan; null when the provider does not report a size (U-04). */
    val sizeBytes: Long?,
    val source: StreamOpener,
)

sealed interface UploadResult {
    /** Upload attempts made, counted into `photo_record.attempt_count`. */
    val attempts: Int

    data class Success(
        override val attempts: Int,
    ) : UploadResult

    data class Failure(
        val code: ErrorCode,
        /** For `photo_record.error_message`: no credentials, no signed request. */
        val message: String?,
        override val attempts: Int,
    ) : UploadResult
}

/**
 * Sends a photo's original bytes with PutObject, retrying itself (detailed-design 1-4):
 * - no network: fail at once with NETWORK_UNAVAILABLE (the next run resends);
 * - network errors, 5xx, throttling, transient Cognito errors: up to [RetryPolicy.maxAttempts]
 *   attempts with backoff;
 * - expired credentials: drop them and retry once within the same attempt;
 * - 403, wrong bucket/region, Cognito refusal: fail without retrying.
 */
class S3Uploader(
    private val network: NetworkChecker,
    private val credentials: CredentialSource,
    private val putter: ObjectPutter,
    private val retry: RetryPolicy,
    private val logger: AppLogger,
    private val sleep: suspend (Duration) -> Unit = { delay(it) },
) {
    suspend fun upload(request: UploadRequest): UploadResult {
        if (!network.isConnected()) return UploadResult.Failure(ErrorCode.NETWORK_UNAVAILABLE, "no network", attempts = 0)

        val length =
            request.sizeBytes?.takeIf { it >= 0 }
                ?: try {
                    countBytes(request.source)
                } catch (e: FileNotFoundException) {
                    return UploadResult.Failure(ErrorCode.FILE_NOT_FOUND, e.message, attempts = 0)
                }

        var attempt = 1
        var refreshedInAttempt = false
        while (true) {
            val error =
                try {
                    credentials.current()
                    val stream =
                        try {
                            request.source.open()
                        } catch (e: FileNotFoundException) {
                            return UploadResult.Failure(ErrorCode.FILE_NOT_FOUND, e.message, attempt)
                        }
                    stream.use { putter.put(request.target, it, length) }
                    return UploadResult.Success(attempt)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    e
                }

            val kind = UploadErrorMapper.classify(error)
            val message = describe(error)
            when {
                kind == UploadErrorKind.EXPIRED_CREDENTIALS && !refreshedInAttempt -> {
                    logger.w("credentials rejected ($message); refreshing once")
                    credentials.invalidate()
                    refreshedInAttempt = true
                }

                kind.retryable && retry.canRetry(attempt) -> {
                    val wait = retry.delayFor(attempt)
                    logger.w("upload attempt $attempt failed ($message); retrying in $wait", kind.finalCode)
                    sleep(wait)
                    attempt++
                    refreshedInAttempt = false
                }

                else -> {
                    return UploadResult.Failure(kind.finalCode, message, attempt)
                }
            }
        }
    }

    /** When the size is unknown, read the stream once to count it, then reopen to send (U-04). */
    private fun countBytes(source: StreamOpener): Long =
        source.open().use { input ->
            val buffer = ByteArray(COUNT_BUFFER)
            var total = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
            }
            total
        }

    /** Exception class and message only: SDK messages carry codes and request IDs, never credentials. */
    private fun describe(e: Throwable): String = "${e::class.simpleName}: ${e.message}"

    private companion object {
        const val COUNT_BUFFER = 64 * 1024
    }
}
