package com.snapsort.inference

import android.content.res.AssetManager
import com.snapsort.common.AppException
import com.snapsort.common.ErrorCode
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/** A model whose tensors have been checked against its [config]. */
class LoadedModel(
    val config: ModelConfig,
    val labels: List<String>,
    val interpreter: Interpreter,
) : AutoCloseable {
    override fun close() = interpreter.close()
}

/**
 * Loads `assets/models/{model.json, labels, .tflite}` and validates the tensor contract
 * (detailed-design 6-6). Any mismatch is reported as [ErrorCode.MODEL_INVALID].
 */
class ModelLoader(
    private val assets: AssetManager,
    private val assetDir: String = DEFAULT_ASSET_DIR,
    private val numThreads: Int = NUM_THREADS,
    /** Creates the interpreter from the mapped model; replaceable in JVM tests where LiteRT's native library is absent. */
    private val interpreterFactory: (ByteBuffer, Int) -> Interpreter = ::createInterpreter,
) {
    /** Reads only `model.json` and the label file (cheap; used by `getModelInfo`). */
    fun readMetadata(): Pair<ModelConfig, List<String>> {
        val config = ModelConfig.parse(readText(MODEL_JSON))
        val labels = parseLabels(readText(config.labelsFile))
        return config to labels
    }

    fun load(): LoadedModel {
        val (config, labels) = readMetadata()
        val buffer = mapModel(config.modelFile)
        val interpreter =
            try {
                interpreterFactory(buffer, numThreads)
            } catch (e: IllegalArgumentException) {
                throw AppException(ErrorCode.MODEL_INVALID, "cannot create interpreter for ${config.modelFile}: ${e.message}", e)
            }
        try {
            validateTensors(interpreter, config)
        } catch (e: AppException) {
            interpreter.close()
            throw e
        }
        return LoadedModel(config, labels, interpreter)
    }

    private fun validateTensors(
        interpreter: Interpreter,
        config: ModelConfig,
    ) {
        val input = interpreter.getInputTensor(0)
        val s = config.inputSize
        val expectedInput =
            when (config.inputLayout) {
                InputLayout.NCHW -> intArrayOf(1, 3, s, s)
                InputLayout.NHWC -> intArrayOf(1, s, s, 3)
            }
        if (!input.shape().contentEquals(expectedInput) || input.dataType() != DataType.FLOAT32) {
            throw AppException(
                ErrorCode.MODEL_INVALID,
                "input tensor ${input.shape().contentToString()}/${input.dataType()} != ${expectedInput.contentToString()}/FLOAT32",
            )
        }
        val output = interpreter.getOutputTensor(0)
        val expectedOutput = intArrayOf(1, config.maxDetections, YoloOutputParser.ROW_SIZE)
        if (!output.shape().contentEquals(expectedOutput) || output.dataType() != DataType.FLOAT32) {
            throw AppException(
                ErrorCode.MODEL_INVALID,
                "output tensor ${output.shape().contentToString()}/${output.dataType()} != ${expectedOutput.contentToString()}/FLOAT32",
            )
        }
    }

    private fun mapModel(file: String): MappedByteBuffer =
        try {
            assets.openFd("$assetDir/$file").use { fd ->
                FileInputStream(fd.fileDescriptor).use { stream ->
                    stream.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
                }
            }
        } catch (e: IOException) {
            // Also raised when the asset is compressed (noCompress missing) or is a Git LFS pointer.
            throw AppException(ErrorCode.MODEL_INVALID, "cannot map $file: ${e.message}", e)
        }

    private fun readText(file: String): String =
        try {
            assets.open("$assetDir/$file").bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (e: IOException) {
            throw AppException(ErrorCode.MODEL_INVALID, "cannot read $file: ${e.message}", e)
        }

    companion object {
        const val DEFAULT_ASSET_DIR = "models"
        const val MODEL_JSON = "model.json"
        const val NUM_THREADS = 4

        private fun createInterpreter(
            buffer: ByteBuffer,
            numThreads: Int,
        ): Interpreter = Interpreter(buffer, Interpreter.Options().setNumThreads(numThreads))

        /** One label per line; blank trailing lines are ignored. `unknown` is reserved (detailed-design 5-2-3). */
        fun parseLabels(text: String): List<String> {
            val labels = text.lines().map { it.trim() }.dropLastWhile { it.isEmpty() }
            if (labels.isEmpty()) throw AppException(ErrorCode.MODEL_INVALID, "label file is empty")
            if (labels.any { it.isEmpty() }) throw AppException(ErrorCode.MODEL_INVALID, "label file has a blank line")
            if (labels.any { it.equals(LabelDecider.UNKNOWN_LABEL, ignoreCase = true) }) {
                throw AppException(ErrorCode.MODEL_INVALID, "label '${LabelDecider.UNKNOWN_LABEL}' is reserved")
            }
            return labels
        }
    }
}
