package com.snapsort.inference

import android.graphics.Bitmap
import com.snapsort.common.AppException
import com.snapsort.common.ErrorCode
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Runs the model on one bitmap and returns every detection (detailed-design 2-5). Shared by
 * [YoloClassifier] (one label per photo, batch) and the camera's auto-capture (any target label).
 *
 * Not thread-safe: its buffers are reused between calls. Takes ownership of [model]: [close]
 * closes the model's interpreter, so the same [LoadedModel] must not be shared or used after it.
 */
class YoloDetector(
    private val model: LoadedModel,
    private val parser: YoloOutputParser = YoloOutputParser(),
) : AutoCloseable {
    val config: ModelConfig get() = model.config
    val labels: List<String> get() = model.labels

    private val letterbox = Letterbox(model.config.inputSize)
    private val inputBuffer = letterbox.newBuffer()
    private val outputBuffer: ByteBuffer =
        ByteBuffer
            .allocateDirect(model.config.maxDetections * YoloOutputParser.ROW_SIZE * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
    private val output = FloatArray(model.config.maxDetections * YoloOutputParser.ROW_SIZE)

    /** Throws [AppException] INFERENCE_ERROR when inference fails. */
    fun detect(bitmap: Bitmap): List<RawDetection> {
        try {
            letterbox.apply(bitmap, config.inputLayout, inputBuffer)
            outputBuffer.rewind()
            model.interpreter.run(inputBuffer, outputBuffer)
            outputBuffer.rewind()
            outputBuffer.asFloatBuffer().get(output)
        } catch (e: RuntimeException) {
            // LiteRT and the buffers may throw various RuntimeExceptions (IllegalArgument/IllegalState,
            // BufferOverflow, ...). All of them mean "this image failed", not "the whole run failed".
            throw AppException(ErrorCode.INFERENCE_ERROR, "inference failed: ${e.message}", e)
        }
        return parser.parse(output, config.outputFormat, config.maxDetections, labels.size)
    }

    override fun close() = model.close()
}
