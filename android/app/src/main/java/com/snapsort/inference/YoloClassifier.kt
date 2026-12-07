package com.snapsort.inference

import android.graphics.Bitmap
import com.snapsort.common.AppException
import com.snapsort.common.ErrorCode
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Classifies one bitmap into a single label (detailed-design 2-5).
 * Not thread-safe: create one per batch run and call [close] at the end.
 *
 * Takes ownership of [model]: [close] closes the model's interpreter, so the same [LoadedModel]
 * must not be shared with another classifier or used after [close].
 */
class YoloClassifier(
    private val model: LoadedModel,
    private val parser: YoloOutputParser = YoloOutputParser(),
) : PhotoClassifier {
    private val config = model.config
    private val letterbox = Letterbox(config.inputSize)
    private val inputBuffer = letterbox.newBuffer()
    private val outputBuffer: ByteBuffer =
        ByteBuffer
            .allocateDirect(config.maxDetections * YoloOutputParser.ROW_SIZE * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
    private val output = FloatArray(config.maxDetections * YoloOutputParser.ROW_SIZE)

    override val modelName: String get() = config.displayName

    override fun classify(
        bitmap: Bitmap,
        threshold: Float,
    ): Classification {
        try {
            letterbox.apply(bitmap, config.inputLayout, inputBuffer)
            outputBuffer.rewind()
            model.interpreter.run(inputBuffer, outputBuffer)
            outputBuffer.rewind()
            outputBuffer.asFloatBuffer().get(output)
        } catch (e: RuntimeException) {
            // LiteRT and the buffers may throw various RuntimeExceptions (IllegalArgument/IllegalState,
            // BufferOverflow, ...). All of them mean "this photo failed", not "the whole run failed".
            throw AppException(ErrorCode.INFERENCE_ERROR, "inference failed: ${e.message}", e)
        }
        val detections = parser.parse(output, config.outputFormat, config.maxDetections, model.labels.size)
        return LabelDecider.decide(detections, model.labels, threshold)
    }

    override fun close() = model.close()
}
