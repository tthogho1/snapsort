package com.snapsort.inference

/**
 * Result of classifying one photo.
 * @property confidence score of the adopted detection, or null for [LabelDecider.UNKNOWN_LABEL].
 * @property topScore highest score among all detections regardless of threshold (0 if none).
 */
data class Classification(
    val label: String,
    val confidence: Float?,
    val topScore: Float,
)

/**
 * Picks one label per photo (requirements 4-0): the detection with the highest score
 * at or above [threshold]; otherwise [UNKNOWN_LABEL]. Ties go to the smaller class id.
 */
object LabelDecider {
    const val UNKNOWN_LABEL = "unknown"

    fun decide(
        detections: List<RawDetection>,
        labels: List<String>,
        threshold: Float,
    ): Classification {
        val topScore = detections.maxOfOrNull { it.score } ?: 0f
        val best =
            detections
                .asSequence()
                .filter { it.score >= threshold && it.classId in labels.indices }
                .sortedWith(compareByDescending<RawDetection> { it.score }.thenBy { it.classId })
                .firstOrNull()
                ?: return Classification(UNKNOWN_LABEL, null, topScore)
        return Classification(labels[best.classId], best.score, best.score)
    }
}
