package com.snapsort.inference

/** A target label seen in a camera frame, with the score of its best detection. */
data class TargetHit(
    val label: String,
    val score: Float,
)

/**
 * Decides whether any of the user's target labels is in a frame (auto-capture, O-05).
 * Unlike [LabelDecider], which picks the single top label of a photo, a target counts even when a
 * non-target object scores higher. Pure Kotlin: no Android dependency.
 */
object TargetMatcher {
    /**
     * @return the highest-scoring detection at or above [threshold] whose label is in [targets],
     *   or null. Ties go to the smaller class id. Class ids outside [labels] are ignored.
     */
    fun match(
        detections: List<RawDetection>,
        labels: List<String>,
        targets: Set<String>,
        threshold: Float,
    ): TargetHit? {
        if (targets.isEmpty()) return null
        return detections
            .asSequence()
            .filter { it.score >= threshold && it.classId in labels.indices && labels[it.classId] in targets }
            .sortedWith(compareByDescending<RawDetection> { it.score }.thenBy { it.classId })
            .firstOrNull()
            ?.let { TargetHit(labels[it.classId], it.score) }
    }
}
