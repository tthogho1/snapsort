package com.snapsort.inference

import com.snapsort.common.AppException
import com.snapsort.common.ErrorCode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Tensor layout of the model input. */
@Serializable
enum class InputLayout {
    NCHW,
    NHWC,
}

/** Output formats understood by [YoloOutputParser]. */
@Serializable
enum class OutputFormat {
    /** `[1, N, 6]` rows of `x1, y1, x2, y2, score, classId` (NMS-free end-to-end head). */
    @SerialName("end2end_xyxy_conf_cls")
    END2END_XYXY_CONF_CLS,
}

/**
 * Contents of `assets/models/model.json` (basic-design 5-2 FILE-01).
 * Pure Kotlin so that it can be unit-tested on the JVM.
 */
@Serializable
data class ModelConfig(
    val name: String,
    val version: String,
    val modelFile: String,
    val labelsFile: String,
    val inputSize: Int,
    val inputLayout: InputLayout,
    val outputFormat: OutputFormat,
    val maxDetections: Int,
) {
    /** Identifier stored in records and S3 metadata, e.g. `yolo26n-coco@1`. */
    val displayName: String get() = "$name@$version"

    companion object {
        private val json = Json { ignoreUnknownKeys = false }

        /** Integer fields; kotlinx.serialization would otherwise accept quoted numbers such as `"640"`. */
        private val INT_FIELDS = listOf("inputSize", "maxDetections")

        /**
         * Parses and validates `model.json`.
         * @throws AppException with [ErrorCode.MODEL_INVALID] when the JSON is malformed or a value is out of range.
         */
        fun parse(text: String): ModelConfig {
            val config =
                try {
                    val element = json.parseToJsonElement(text)
                    rejectQuotedNumbers(element)
                    json.decodeFromJsonElement(serializer(), element)
                } catch (e: SerializationException) {
                    throw AppException(ErrorCode.MODEL_INVALID, "model.json is invalid: ${e.message}", e)
                } catch (e: IllegalArgumentException) {
                    throw AppException(ErrorCode.MODEL_INVALID, "model.json is invalid: ${e.message}", e)
                }
            config.validate()
            return config
        }

        private fun rejectQuotedNumbers(element: JsonElement) {
            val obj = element as? JsonObject ?: return // the decoder reports the non-object case
            for (field in INT_FIELDS) {
                val value = obj[field]
                if (value is JsonPrimitive && value.isString) {
                    throw AppException(ErrorCode.MODEL_INVALID, "model.json: $field must be a number, not a string")
                }
            }
        }
    }

    private fun validate() {
        fun fail(reason: String): Nothing = throw AppException(ErrorCode.MODEL_INVALID, "model.json: $reason")
        if (name.isBlank()) fail("name is blank")
        if (version.isBlank()) fail("version is blank")
        if (!isPlainFileName(modelFile)) fail("modelFile is invalid")
        if (!isPlainFileName(labelsFile)) fail("labelsFile is invalid")
        if (inputSize !in 32..4096) fail("inputSize out of range: $inputSize")
        if (maxDetections !in 1..10_000) fail("maxDetections out of range: $maxDetections")
    }

    /** A file name directly under the model asset directory (no path separators or parent references). */
    private fun isPlainFileName(name: String): Boolean =
        name.isNotBlank() && !name.contains("..") && !name.contains('/') && !name.contains('\\')
}
