package com.snapsort.inference

import android.graphics.Bitmap

/**
 * Classifies one bitmap into a single label (detailed-design 2-5).
 * Not thread-safe: create one per batch run and call [close] at the end.
 *
 * Takes ownership of the model through [detector]: [close] closes the model's interpreter.
 */
class YoloClassifier(
    private val detector: YoloDetector,
) : PhotoClassifier {
    constructor(model: LoadedModel, parser: YoloOutputParser = YoloOutputParser()) : this(YoloDetector(model, parser))

    override val modelName: String get() = detector.config.displayName

    override fun classify(
        bitmap: Bitmap,
        threshold: Float,
    ): Classification = LabelDecider.decide(detector.detect(bitmap), detector.labels, threshold)

    override fun close() = detector.close()
}
