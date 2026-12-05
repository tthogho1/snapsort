package com.snapsort.pipeline

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** ImageLoader.sampleSize / isHeif (pure functions). Cases UT-IMG-001..005. */
class ImageLoaderCompanionTest {
    @Test
    fun `UT-IMG-001 縮小できない長辺では 1 を返す`() {
        for (longSide in listOf(0, 1, 100, 639, 640, 641, 1279)) {
            assertEquals(1, ImageLoader.sampleSize(longSide, 640), "UT-IMG-001 longSide=$longSide")
        }
    }

    @Test
    fun `UT-IMG-002 縮小後の長辺がちょうど最小長辺になる境界`() {
        val expected = mapOf(1280 to 2, 1281 to 2, 2559 to 2, 2560 to 4, 5119 to 4, 5120 to 8)
        for ((longSide, sample) in expected) {
            assertEquals(sample, ImageLoader.sampleSize(longSide, 640), "UT-IMG-002 longSide=$longSide")
        }
    }

    @Test
    fun `UT-IMG-003 一般的なカメラ解像度での値`() {
        val expected = mapOf(1920 to 2, 4000 to 4, 4032 to 4, 8000 to 8, 12000 to 16, 16000 to 16)
        for ((longSide, sample) in expected) {
            val actual = ImageLoader.sampleSize(longSide, 640)
            assertEquals(sample, actual, "UT-IMG-003 longSide=$longSide")
            assertTrue(longSide / actual >= 640, "UT-IMG-003 longSide=$longSide reduced side >= 640")
            assertTrue(actual > 0 && (actual and (actual - 1)) == 0, "UT-IMG-003 longSide=$longSide power of two")
        }
    }

    @Test
    fun `UT-IMG-004 minLongSide を変えた場合も同じ規則で計算する`() {
        val expected = mapOf(100 to 8, 500 to 2, 501 to 1, 1000 to 1, 2000 to 1)
        for ((min, sample) in expected) {
            assertEquals(sample, ImageLoader.sampleSize(1000, min), "UT-IMG-004 minLongSide=$min")
        }
    }

    @Test
    fun `UT-IMG-005 HEIC と HEIF の MIME を判定する（大文字小文字を区別しない）`() {
        for (mime in listOf("image/heic", "image/heif", "IMAGE/HEIC", "Image/Heif")) {
            assertTrue(ImageLoader.isHeif(mime), "UT-IMG-005 true expected for '$mime'")
        }
        val falses =
            listOf(
                "image/jpeg",
                "image/png",
                "image/heic-sequence",
                "image/heics",
                "image/heic ",
                "heic",
                "",
                "application/octet-stream",
            )
        for (mime in falses) {
            assertFalse(ImageLoader.isHeif(mime), "UT-IMG-005 false expected for '$mime'")
        }
    }
}
