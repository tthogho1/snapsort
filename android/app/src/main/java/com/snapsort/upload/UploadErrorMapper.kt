package com.snapsort.upload

import aws.smithy.kotlin.runtime.ServiceException
import aws.smithy.kotlin.runtime.http.response.HttpResponse
import com.snapsort.common.ErrorCode
import java.io.IOException

/** How an upload failure is handled (detailed-design 1-4). */
enum class UploadErrorKind(
    /** Code recorded when this kind ends the upload. */
    val finalCode: ErrorCode,
    val retryable: Boolean,
) {
    /** Credentials expired or rejected as stale: drop them and retry once in the same attempt. */
    EXPIRED_CREDENTIALS(ErrorCode.CREDENTIALS_ERROR, retryable = false),

    /** Cognito failed temporarily (throttling, network, 5xx). */
    CREDENTIALS_TRANSIENT(ErrorCode.CREDENTIALS_ERROR, retryable = true),

    /** Cognito refused (wrong pool, guest access disabled, settings incomplete). */
    CREDENTIALS_PERMANENT(ErrorCode.CREDENTIALS_ERROR, retryable = false),

    /** I/O failure or timeout talking to S3. */
    NETWORK(ErrorCode.UPLOAD_NETWORK_ERROR, retryable = true),

    /** 5xx, throttling (SlowDown, 429) or S3 request timeout. */
    SERVER(ErrorCode.UPLOAD_SERVER_ERROR, retryable = true),

    /** 403: the IAM policy does not allow this bucket/prefix. */
    FORBIDDEN(ErrorCode.UPLOAD_FORBIDDEN, retryable = false),

    /** No such bucket, or the bucket is in another region. */
    BUCKET(ErrorCode.UPLOAD_BUCKET_ERROR, retryable = false),

    UNKNOWN(ErrorCode.UPLOAD_UNKNOWN_ERROR, retryable = false),
}

/**
 * Credentials could not be obtained. [transient] failures are retried like network errors.
 * The message never contains credentials.
 */
class CredentialsException(
    val transient: Boolean,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** Sorts upload exceptions into [UploadErrorKind] (detailed-design 1-4). */
object UploadErrorMapper {
    private val EXPIRED_CODES = setOf("ExpiredToken", "TokenRefreshRequired", "RequestExpired", "InvalidToken", "InvalidAccessKeyId")
    private val BUCKET_CODES =
        setOf("NoSuchBucket", "PermanentRedirect", "AuthorizationHeaderMalformed", "IllegalLocationConstraintException")
    private val SERVER_CODES =
        setOf("SlowDown", "RequestTimeout", "InternalError", "ServiceUnavailable", "Throttling", "ThrottlingException")
    private const val HTTP_MOVED_PERMANENTLY = 301
    private const val HTTP_FORBIDDEN = 403
    private const val HTTP_TOO_MANY_REQUESTS = 429
    private const val HTTP_SERVER_ERROR = 500

    fun classify(error: Throwable): UploadErrorKind {
        val chain = generateSequence(error) { it.cause }.take(MAX_CAUSES).toList()
        chain.firstNotNullOfOrNull { it as? CredentialsException }?.let {
            return if (it.transient) UploadErrorKind.CREDENTIALS_TRANSIENT else UploadErrorKind.CREDENTIALS_PERMANENT
        }
        chain.firstNotNullOfOrNull { it as? ServiceException }?.let { e ->
            val status = (e.sdkErrorMetadata.protocolResponse as? HttpResponse)?.status?.value
            return classifyService(e.sdkErrorMetadata.errorCode, status)
        }
        if (chain.any { it is IOException }) return UploadErrorKind.NETWORK
        return UploadErrorKind.UNKNOWN
    }

    /** Classifies an S3 error response by its error code and HTTP status. Visible for tests. */
    fun classifyService(
        errorCode: String?,
        httpStatus: Int?,
    ): UploadErrorKind =
        when {
            errorCode in EXPIRED_CODES -> {
                UploadErrorKind.EXPIRED_CREDENTIALS
            }

            errorCode in BUCKET_CODES || httpStatus == HTTP_MOVED_PERMANENTLY -> {
                UploadErrorKind.BUCKET
            }

            errorCode == "AccessDenied" || httpStatus == HTTP_FORBIDDEN -> {
                UploadErrorKind.FORBIDDEN
            }

            errorCode in SERVER_CODES || httpStatus == HTTP_TOO_MANY_REQUESTS || isServerError(httpStatus) -> {
                UploadErrorKind.SERVER
            }

            else -> {
                UploadErrorKind.UNKNOWN
            }
        }

    private fun isServerError(status: Int?) = status != null && status >= HTTP_SERVER_ERROR

    private const val MAX_CAUSES = 10
}
