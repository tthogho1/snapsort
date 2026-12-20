package com.snapsort.testutil

import android.graphics.Bitmap
import androidx.camera.core.ImageInfo
import androidx.camera.core.ImageProxy
import com.snapsort.inference.RawDetection
import com.snapsort.inference.YoloDetector
import io.mockk.every
import io.mockk.mockk

/**
 * Fakes for the auto-capture unit tests (O-05): a MockK ImageProxy that hands out a Robolectric Bitmap,
 * and a MockK YoloDetector. Needs Robolectric (Bitmap) in the caller.
 */
object AutoCaptureFakes {
    val LABELS = listOf("cat", "dog", "bird")

    /** An ImageProxy whose `toBitmap()` returns a 640x480 Bitmap and whose rotation is [rotation]. */
    fun imageProxy(rotation: Int = 0): ImageProxy {
        val proxy = mockk<ImageProxy>(relaxed = true)
        val info = mockk<ImageInfo>()
        every { info.rotationDegrees } returns rotation
        every { proxy.imageInfo } returns info
        every { proxy.toBitmap() } answers { Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888) }
        return proxy
    }

    /** A YoloDetector whose `detect` returns [detections] (default: nothing found). */
    fun detector(
        labels: List<String> = LABELS,
        detections: List<RawDetection> = emptyList(),
    ): YoloDetector {
        val d = mockk<YoloDetector>(relaxed = true)
        every { d.labels } returns labels
        every { d.detect(any()) } returns detections
        return d
    }
}
