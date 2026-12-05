package com.snapsort.testutil

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.snapsort.inference.LoadedModel
import com.snapsort.inference.ModelLoader
import com.snapsort.inference.YoloClassifier
import com.snapsort.inference.YoloOutputParser
import com.snapsort.pipeline.ImageLoader
import java.io.File

/** Shared helpers for the android-instrumented integration tests. */
object TestSupport {
    private val inst get() = InstrumentationRegistry.getInstrumentation()

    /** Context of the app under test (real model assets live here). */
    val target: Context get() = inst.targetContext

    /** AssetManager of the test APK (images and generated invalid model sets live here). */
    val testAssets: AssetManager get() = inst.context.assets

    fun loadRealModel(): LoadedModel = ModelLoader(target.assets).load()

    fun newClassifier(parser: YoloOutputParser = YoloOutputParser()): YoloClassifier = YoloClassifier(loadRealModel(), parser)

    fun imageLoader(): ImageLoader = ImageLoader(target.contentResolver)

    fun readTestAsset(path: String): ByteArray = testAssets.open(path).use { it.readBytes() }

    /** Loads [file] through [ImageLoader] (file:// Uri). */
    fun loadImage(
        file: File,
        mimeType: String = "image/jpeg",
        minLongSide: Int = ImageLoader.DECODE_MIN_LONG_SIDE,
    ): Bitmap = imageLoader().load(Uri.fromFile(file), mimeType, file.lastModified(), minLongSide).bitmap

    fun decodeTestAsset(path: String): Bitmap {
        val bytes = readTestAsset(path)
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }
}

/** Files created in the app cache for one test; [cleanup] removes them (re-runnable). */
class TempFiles(
    name: String,
) {
    val dir = File(TestSupport.target.cacheDir, name).apply { mkdirs() }

    /** Copies `androidTest/assets/images/<name>` into the cache directory. */
    fun image(name: String): File = File(dir, name).also { out -> out.writeBytes(TestSupport.readTestAsset("images/$name")) }

    fun file(name: String): File = File(dir, name)

    fun cleanup() {
        dir.deleteRecursively()
    }
}
