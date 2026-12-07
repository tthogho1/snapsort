package com.snapsort.upload

import aws.sdk.kotlin.services.cognitoidentity.CognitoIdentityClient
import aws.sdk.kotlin.services.cognitoidentity.model.GetCredentialsForIdentityRequest
import aws.sdk.kotlin.services.cognitoidentity.model.GetIdRequest
import aws.sdk.kotlin.services.cognitoidentity.model.InternalErrorException
import aws.sdk.kotlin.services.cognitoidentity.model.ResourceNotFoundException
import aws.sdk.kotlin.services.cognitoidentity.model.TooManyRequestsException
import aws.sdk.kotlin.services.s3.S3Client
import aws.sdk.kotlin.services.s3.model.PutObjectRequest
import aws.smithy.kotlin.runtime.ServiceException
import aws.smithy.kotlin.runtime.auth.awscredentials.Credentials
import aws.smithy.kotlin.runtime.auth.awscredentials.CredentialsProvider
import aws.smithy.kotlin.runtime.collections.Attributes
import aws.smithy.kotlin.runtime.content.asByteStream
import aws.smithy.kotlin.runtime.http.response.HttpResponse
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.io.InputStream
import kotlin.time.Duration.Companion.seconds

/** HTTP_TIMEOUT (detailed-design 5-1-1). */
private val CONNECT_TIMEOUT = 10.seconds
private val SOCKET_TIMEOUT = 60.seconds
private const val HTTP_SERVER_ERROR = 500

/** Cognito `GetId` / `GetCredentialsForIdentity` are unsigned: any attempt to sign is a bug. */
private object NoCredentials : CredentialsProvider {
    override suspend fun resolve(attributes: Attributes): Credentials = throw IllegalStateException("Cognito guest calls are unsigned")
}

/**
 * [CognitoApi] over AWS SDK for Kotlin (detailed-design 6-2). One client per region, kept for
 * the process lifetime (a user has one region; a change just adds a client).
 */
class SdkCognitoApi : CognitoApi {
    private val clients = mutableMapOf<String, CognitoIdentityClient>()

    private fun client(region: String): CognitoIdentityClient =
        synchronized(clients) {
            clients.getOrPut(region) {
                CognitoIdentityClient {
                    this.region = region
                    credentialsProvider = NoCredentials
                    httpClient {
                        connectTimeout = CONNECT_TIMEOUT
                        socketReadTimeout = SOCKET_TIMEOUT
                        socketWriteTimeout = SOCKET_TIMEOUT
                    }
                }
            }
        }

    override suspend fun getId(
        region: String,
        identityPoolId: String,
    ): String =
        call("GetId") {
            client(region).getId(GetIdRequest { this.identityPoolId = identityPoolId }).identityId
                ?: throw CredentialsException(transient = false, message = "GetId returned no identity")
        }

    override suspend fun getCredentials(
        region: String,
        identityId: String,
    ): Credentials =
        call("GetCredentialsForIdentity") {
            try {
                val c =
                    client(region).getCredentialsForIdentity(GetCredentialsForIdentityRequest { this.identityId = identityId }).credentials
                        ?: throw CredentialsException(transient = false, message = "no credentials returned")
                Credentials(
                    accessKeyId = checkNotNull(c.accessKeyId),
                    secretAccessKey = checkNotNull(c.secretKey),
                    sessionToken = c.sessionToken,
                    expiration = c.expiration,
                    providerName = "CognitoGuest",
                )
            } catch (e: ResourceNotFoundException) {
                throw CognitoIdentityNotFoundException(e)
            }
        }

    /** Maps SDK failures to [CredentialsException] (detailed-design 6-2 error handling). */
    private suspend fun <T> call(
        operation: String,
        block: suspend () -> T,
    ): T =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: CognitoIdentityNotFoundException) {
            throw e
        } catch (e: CredentialsException) {
            throw e
        } catch (e: Exception) {
            throw CredentialsException(isTransient(e), "$operation failed: ${e::class.simpleName}", e)
        }

    private fun isTransient(e: Exception): Boolean =
        when (e) {
            is TooManyRequestsException, is InternalErrorException, is IOException -> true
            is ServiceException -> ((e.sdkErrorMetadata.protocolResponse as? HttpResponse)?.status?.value ?: 0) >= HTTP_SERVER_ERROR
            else -> generateSequence(e.cause) { it.cause }.any { it is IOException }
        }
}

/** One PutObject call (real one: [SdkObjectPutter]). */
fun interface ObjectPutter {
    suspend fun put(
        target: UploadTarget,
        body: InputStream,
        contentLength: Long,
    )
}

/**
 * Creates and caches the S3 client for a region (detailed-design 2-4 S3ClientFactory).
 * SDK retries are off (`maxAttempts = 1`): a stream body cannot be resent, so [S3Uploader]
 * retries itself and reopens the stream (detailed-design 3-4).
 */
class S3ClientFactory(
    private val credentials: CredentialsProvider,
) {
    private var region: String? = null
    private var client: S3Client? = null

    @Synchronized
    fun get(region: String): S3Client {
        client?.takeIf { this.region == region }?.let { return it }
        client?.close()
        return S3Client {
            this.region = region
            credentialsProvider = credentials
            retryStrategy { maxAttempts = 1 }
            httpClient {
                connectTimeout = CONNECT_TIMEOUT
                socketReadTimeout = SOCKET_TIMEOUT
                socketWriteTimeout = SOCKET_TIMEOUT
            }
        }.also {
            this.region = region
            client = it
        }
    }
}

/** [ObjectPutter] over the SDK: streams the original bytes, never loading the photo into memory. */
class SdkObjectPutter(
    private val factory: S3ClientFactory,
) : ObjectPutter {
    override suspend fun put(
        target: UploadTarget,
        body: InputStream,
        contentLength: Long,
    ) {
        factory.get(target.region).putObject(
            PutObjectRequest {
                bucket = target.bucket
                key = target.key
                contentType = target.contentType
                this.contentLength = contentLength
                metadata = target.metadata
                this.body = body.asByteStream(contentLength)
            },
        )
    }
}
