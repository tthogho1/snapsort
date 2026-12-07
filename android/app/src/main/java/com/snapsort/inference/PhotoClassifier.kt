package com.snapsort.inference

import android.graphics.Bitmap

/** Decides one label for a photo (F-04). [YoloClassifier] is the real one; tests use fakes. */
interface PhotoClassifier : AutoCloseable {
    /** e.g. `yolo26n-coco@1`, recorded with each photo and sent as S3 metadata. */
    val modelName: String

    /** Throws [com.snapsort.common.AppException] INFERENCE_ERROR when inference fails. */
    fun classify(
        bitmap: Bitmap,
        threshold: Float,
    ): Classification
}
