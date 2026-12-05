package com.snapsort.common

/** An anticipated business error carrying an [ErrorCode] (detailed-design 3-2). */
class AppException(
    val errorCode: ErrorCode,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)
