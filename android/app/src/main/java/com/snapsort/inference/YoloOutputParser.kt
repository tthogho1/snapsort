package com.snapsort.inference

/** One detection decoded from the model output; bbox is not needed for classification. */
data class RawDetection(
    val classId: Int,
    val score: Float,
)

/**
 * Converts the raw output tensor into [RawDetection]s (detailed-design 2-5).
 * Pure Kotlin: no Android dependency.
 *
 * @param onOutOfRangeClass called for each row whose class id is outside the label range; such rows
 *   are dropped. The design requires a WARN log here, which the caller wires up once AppLogger exists.
 */
class YoloOutputParser(
    private val onOutOfRangeClass: (classId: Int) -> Unit = {},
) {
    /**
     * @param output flattened `[1, maxDetections, 6]` float tensor.
     * @param numClasses number of labels; rows whose class id is outside `0 until numClasses` are dropped.
     */
    fun parse(
        output: FloatArray,
        format: OutputFormat,
        maxDetections: Int,
        numClasses: Int,
    ): List<RawDetection> =
        when (format) {
            OutputFormat.END2END_XYXY_CONF_CLS -> parseEnd2End(output, maxDetections, numClasses)
        }

    private fun parseEnd2End(
        output: FloatArray,
        maxDetections: Int,
        numClasses: Int,
    ): List<RawDetection> {
        require(output.size >= maxDetections * ROW_SIZE) {
            "output too small: ${output.size} < ${maxDetections * ROW_SIZE}"
        }
        val result = ArrayList<RawDetection>()
        for (row in 0 until maxDetections) {
            val base = row * ROW_SIZE
            val score = output[base + SCORE_INDEX]
            if (score.isNaN() || score <= 0f) continue // padding rows
            val rawClass = output[base + CLASS_INDEX]
            if (rawClass.isNaN()) continue
            val classId = Math.round(rawClass)
            if (classId !in 0 until numClasses) {
                onOutOfRangeClass(classId)
                continue
            }
            result += RawDetection(classId, score)
        }
        return result
    }

    companion object {
        const val ROW_SIZE = 6
        private const val SCORE_INDEX = 4
        private const val CLASS_INDEX = 5
    }
}
