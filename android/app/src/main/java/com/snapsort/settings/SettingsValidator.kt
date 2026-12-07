package com.snapsort.settings

import com.snapsort.data.S3Settings

/** Settings-screen input as received from JS (`SettingsInput`, detailed-design 6-1). */
data class SettingsInput(
    val awsRegion: String?,
    val bucket: String?,
    val basePrefix: String?,
    val identityPoolId: String?,
    val confidenceThreshold: Double?,
)

/** Input-check codes (detailed-design 5-1-2); JS maps them to MSG-040..047. */
enum class ValidationCode {
    V_REQUIRED,
    V_FOLDER_REQUIRED,
    V_REGION_FORMAT,
    V_BUCKET_FORMAT,
    V_PREFIX_FORMAT,
    V_POOL_FORMAT,
    V_POOL_REGION_MISMATCH,
    V_THRESHOLD_RANGE,
}

/** One failed check. [field] is a `SettingsInput` key, or `targetFolderUri` for the folder. */
data class FieldError(
    val field: String,
    val code: ValidationCode,
)

/** Result of [SettingsValidator.validate]: either errors, or the normalized values to save. */
data class ValidationResult(
    val errors: List<FieldError>,
    val value: S3Settings?,
) {
    val ok: Boolean get() = errors.isEmpty()
}

/**
 * Checks settings-screen input (detailed-design 5-1-2). Pure Kotlin. The native result is the
 * source of truth; JS only displays it. Text fields are trimmed before checking and saving.
 * Each field reports at most one error.
 */
object SettingsValidator {
    const val FIELD_FOLDER = "targetFolderUri"
    const val FIELD_REGION = "awsRegion"
    const val FIELD_BUCKET = "bucket"
    const val FIELD_PREFIX = "basePrefix"
    const val FIELD_POOL = "identityPoolId"
    const val FIELD_THRESHOLD = "confidenceThreshold"

    const val THRESHOLD_MIN = 0.10
    const val THRESHOLD_MAX = 0.95
    private const val THRESHOLD_EPSILON = 1e-6

    private const val BUCKET_MIN = 3
    private const val BUCKET_MAX = 63
    private const val PREFIX_MAX = 200

    private const val REGION_PATTERN = "[a-z]{2}(-[a-z]+)+-\\d"
    private val REGION = Regex("^$REGION_PATTERN$")
    private val BUCKET = Regex("^[a-z0-9][a-z0-9.-]*[a-z0-9]$")
    private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
    private val PREFIX_CHARS = Regex("^[A-Za-z0-9!_.*'()/-]+$")
    private val POOL = Regex("^($REGION_PATTERN):[0-9a-f-]{36}$")

    /**
     * @param hasFolder a target folder is saved and its persisted permission is still valid
     *   (checked by the caller, which has Android access).
     */
    fun validate(
        input: SettingsInput,
        hasFolder: Boolean,
    ): ValidationResult {
        val errors = mutableListOf<FieldError>()
        if (!hasFolder) errors += FieldError(FIELD_FOLDER, ValidationCode.V_FOLDER_REQUIRED)

        val region = input.awsRegion?.trim().orEmpty()
        val bucket = input.bucket?.trim().orEmpty()
        val prefix = input.basePrefix?.trim().orEmpty()
        val pool = input.identityPoolId?.trim().orEmpty()

        val regionOk = check(errors, FIELD_REGION, region, ValidationCode.V_REGION_FORMAT) { REGION.matches(it) }
        check(errors, FIELD_BUCKET, bucket, ValidationCode.V_BUCKET_FORMAT, ::isValidBucket)
        check(errors, FIELD_PREFIX, prefix, ValidationCode.V_PREFIX_FORMAT, ::isValidPrefix)
        val poolOk = check(errors, FIELD_POOL, pool, ValidationCode.V_POOL_FORMAT) { POOL.matches(it) }
        if (regionOk && poolOk && pool.substringBefore(':') != region) {
            errors += FieldError(FIELD_POOL, ValidationCode.V_POOL_REGION_MISMATCH)
        }

        val threshold = input.confidenceThreshold
        if (threshold == null) {
            errors += FieldError(FIELD_THRESHOLD, ValidationCode.V_REQUIRED)
        } else if (threshold.isNaN() || threshold < THRESHOLD_MIN - THRESHOLD_EPSILON || threshold > THRESHOLD_MAX + THRESHOLD_EPSILON) {
            errors += FieldError(FIELD_THRESHOLD, ValidationCode.V_THRESHOLD_RANGE)
        }

        if (errors.isNotEmpty()) return ValidationResult(errors, null)
        return ValidationResult(emptyList(), S3Settings(region, bucket, prefix, pool, threshold!!.toFloat()))
    }

    /** Adds V_REQUIRED or [formatCode] for [field]; returns true when [value] passed. */
    private inline fun check(
        errors: MutableList<FieldError>,
        field: String,
        value: String,
        formatCode: ValidationCode,
        isValid: (String) -> Boolean,
    ): Boolean {
        val code =
            when {
                value.isEmpty() -> ValidationCode.V_REQUIRED
                !isValid(value) -> formatCode
                else -> return true
            }
        errors += FieldError(field, code)
        return false
    }

    private fun isValidBucket(value: String): Boolean =
        value.length in BUCKET_MIN..BUCKET_MAX &&
            BUCKET.matches(value) &&
            !value.contains("..") &&
            !IPV4.matches(value)

    /** No leading/trailing `/`, no `//`, no `..` segment; `\` and control characters fail the character set. */
    private fun isValidPrefix(value: String): Boolean =
        value.length <= PREFIX_MAX &&
            PREFIX_CHARS.matches(value) &&
            !value.startsWith("/") &&
            !value.endsWith("/") &&
            !value.contains("//") &&
            value.split('/').none { it == ".." }
}
