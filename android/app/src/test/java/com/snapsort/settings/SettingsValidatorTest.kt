package com.snapsort.settings

import com.snapsort.data.S3Settings
import com.snapsort.settings.SettingsValidator.FIELD_BUCKET
import com.snapsort.settings.SettingsValidator.FIELD_FOLDER
import com.snapsort.settings.SettingsValidator.FIELD_POOL
import com.snapsort.settings.SettingsValidator.FIELD_PREFIX
import com.snapsort.settings.SettingsValidator.FIELD_REGION
import com.snapsort.settings.SettingsValidator.FIELD_THRESHOLD
import com.snapsort.settings.ValidationCode.V_BUCKET_FORMAT
import com.snapsort.settings.ValidationCode.V_FOLDER_REQUIRED
import com.snapsort.settings.ValidationCode.V_POOL_FORMAT
import com.snapsort.settings.ValidationCode.V_POOL_REGION_MISMATCH
import com.snapsort.settings.ValidationCode.V_PREFIX_FORMAT
import com.snapsort.settings.ValidationCode.V_REGION_FORMAT
import com.snapsort.settings.ValidationCode.V_REQUIRED
import com.snapsort.settings.ValidationCode.V_THRESHOLD_RANGE
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class SettingsValidatorTest {
    private val pool = "ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef"
    private val valid = SettingsInput("ap-northeast-1", "snapsort-photos", "snapsort", pool, 0.5)

    private fun errorsFor(
        input: SettingsInput,
        hasFolder: Boolean = true,
    ) = SettingsValidator.validate(input, hasFolder).errors

    private fun codeFor(
        field: String,
        input: SettingsInput,
    ) = errorsFor(input).singleOrNull { it.field == field }?.code

    @Test
    fun `valid input passes and is returned for saving`() {
        val r = SettingsValidator.validate(valid, hasFolder = true)
        assertTrue(r.ok)
        assertEquals(S3Settings("ap-northeast-1", "snapsort-photos", "snapsort", pool, 0.5f), r.value)
    }

    @Test
    fun `text fields are trimmed before checking and saving`() {
        val r = SettingsValidator.validate(SettingsInput(" ap-northeast-1 ", " snapsort-photos\n", "  a/b  ", " $pool ", 0.5), true)
        assertTrue(r.ok, r.errors.toString())
        assertEquals("a/b", r.value!!.basePrefix)
        assertEquals(pool, r.value?.identityPoolId)
    }

    @Test
    fun `missing folder is reported`() {
        assertEquals(listOf(FieldError(FIELD_FOLDER, V_FOLDER_REQUIRED)), errorsFor(valid, hasFolder = false))
    }

    @Test
    fun `empty or blank fields are V_REQUIRED and nothing is returned`() {
        val r = SettingsValidator.validate(SettingsInput(null, "", "   ", null, null), true)
        assertNull(r.value)
        assertEquals(
            listOf(FIELD_REGION, FIELD_BUCKET, FIELD_PREFIX, FIELD_POOL, FIELD_THRESHOLD).map { FieldError(it, V_REQUIRED) },
            r.errors,
        )
    }

    @ParameterizedTest
    @ValueSource(strings = ["us-east-1", "ap-northeast-1", "eu-central-2", "us-gov-west-1"])
    fun `valid regions`(region: String) {
        assertNull(codeFor(FIELD_REGION, valid.copy(awsRegion = region, identityPoolId = "$region:${pool.substringAfter(':')}")))
    }

    @ParameterizedTest
    @ValueSource(strings = ["tokyo", "AP-NORTHEAST-1", "ap-northeast", "ap-northeast-12", "a-northeast-1", "ap_northeast_1"])
    fun `invalid regions`(region: String) {
        assertEquals(V_REGION_FORMAT, codeFor(FIELD_REGION, valid.copy(awsRegion = region)))
    }

    @ParameterizedTest
    @ValueSource(strings = ["abc", "my.bucket-1", "a23456789012345678901234567890123456789012345678901234567890123"])
    fun `valid buckets`(bucket: String) {
        assertNull(codeFor(FIELD_BUCKET, valid.copy(bucket = bucket)))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "ab", // too short
            "a234567890123456789012345678901234567890123456789012345678901234", // 64 chars
            "My-Bucket", // upper case
            "-bucket", // must start with a letter or digit
            "bucket-", // must end with a letter or digit
            "my..bucket",
            "my_bucket",
            "192.168.1.10", // IP address form
        ],
    )
    fun `invalid buckets`(bucket: String) {
        assertEquals(V_BUCKET_FORMAT, codeFor(FIELD_BUCKET, valid.copy(bucket = bucket)))
    }

    @ParameterizedTest
    @ValueSource(strings = ["snapsort", "a/b/c", "photos-2026", "x.y", "A!_.*'()-z", "a..b"])
    fun `valid prefixes`(prefix: String) {
        assertNull(codeFor(FIELD_PREFIX, valid.copy(basePrefix = prefix)))
    }

    @ParameterizedTest
    @ValueSource(strings = ["/snapsort", "snapsort/", "a//b", "..", "a/../b", "a\\b", "a b", "写真", "a\u0001b", "a?b"])
    fun `invalid prefixes`(prefix: String) {
        assertEquals(V_PREFIX_FORMAT, codeFor(FIELD_PREFIX, valid.copy(basePrefix = prefix)))
    }

    @Test
    fun `prefix length limit is 200`() {
        assertNull(codeFor(FIELD_PREFIX, valid.copy(basePrefix = "a".repeat(200))))
        assertEquals(V_PREFIX_FORMAT, codeFor(FIELD_PREFIX, valid.copy(basePrefix = "a".repeat(201))))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "12345678-90ab-cdef-1234-567890abcdef", // no region
            "ap-northeast-1:12345678-90AB-CDEF-1234-567890ABCDEF", // upper case
            "ap-northeast-1:1234", // too short
            "ap-northeast-1_12345678-90ab-cdef-1234-567890abcdef",
        ],
    )
    fun `invalid pool ids`(id: String) {
        assertEquals(V_POOL_FORMAT, codeFor(FIELD_POOL, valid.copy(identityPoolId = id)))
    }

    @Test
    fun `pool region must match the AWS region`() {
        assertEquals(V_POOL_REGION_MISMATCH, codeFor(FIELD_POOL, valid.copy(awsRegion = "us-east-1")))
    }

    @Test
    fun `region mismatch is not reported when the region itself is invalid`() {
        val errors = errorsFor(valid.copy(awsRegion = "tokyo"))
        assertEquals(listOf(FieldError(FIELD_REGION, V_REGION_FORMAT)), errors)
    }

    @ParameterizedTest
    @ValueSource(doubles = [0.10, 0.5, 0.95, 0.1 + 0.05 * 17])
    fun `thresholds in range`(t: Double) {
        assertNull(codeFor(FIELD_THRESHOLD, valid.copy(confidenceThreshold = t)))
    }

    @ParameterizedTest
    @ValueSource(doubles = [0.09, 0.96, 0.0, 1.0, -0.5, Double.NaN])
    fun `thresholds out of range`(t: Double) {
        assertEquals(V_THRESHOLD_RANGE, codeFor(FIELD_THRESHOLD, valid.copy(confidenceThreshold = t)))
    }

    @Test
    fun `every field reports at most one error`() {
        val errors = errorsFor(SettingsInput("tokyo", "AB", "/x/", "bad", 2.0), hasFolder = false)
        assertEquals(errors.size, errors.map { it.field }.toSet().size)
        assertEquals(6, errors.size)
    }

    // ---- spec-traceable cases (docs/tests/unit/settings-validator.md) ----

    private val uuid = "12345678-90ab-cdef-1234-567890abcdef"

    @Test
    fun `UT-VAL-001 すべて正しい入力はエラーなしで正規化済みの値を返す`() {
        val r = SettingsValidator.validate(valid, hasFolder = true)
        assertTrue(r.ok, "UT-VAL-001")
        assertTrue(r.errors.isEmpty(), "UT-VAL-001")
        assertEquals(S3Settings("ap-northeast-1", "snapsort-photos", "snapsort", pool, 0.5f), r.value, "UT-VAL-001")
    }

    @Test
    fun `UT-VAL-002 前後の空白はすべてのテキスト項目で除去して保存する`() {
        for (wrap in listOf("  %s  ", "\t%s\n", "　%s　")) {
            val input =
                SettingsInput(
                    wrap.format("ap-northeast-1"),
                    wrap.format("snapsort-photos"),
                    wrap.format("snapsort"),
                    wrap.format(pool),
                    0.5,
                )
            val r = SettingsValidator.validate(input, true)
            assertTrue(r.ok, "UT-VAL-002 wrap=[$wrap] ${r.errors}")
            assertEquals(S3Settings("ap-northeast-1", "snapsort-photos", "snapsort", pool, 0.5f), r.value, "UT-VAL-002")
        }
    }

    @Test
    fun `UT-VAL-003 対象フォルダがなければ V_FOLDER_REQUIRED を targetFolderUri に付ける`() {
        val r = SettingsValidator.validate(valid, hasFolder = false)
        assertEquals(listOf(FieldError("targetFolderUri", V_FOLDER_REQUIRED)), r.errors, "UT-VAL-003")
        assertTrue(!r.ok, "UT-VAL-003")
        assertNull(r.value, "UT-VAL-003")
        assertEquals("targetFolderUri", FIELD_FOLDER, "UT-VAL-003")
    }

    @Test
    fun `UT-VAL-004 必須のテキスト項目が null 空 空白だけなら V_REQUIRED`() {
        val fields = listOf(FIELD_REGION, FIELD_BUCKET, FIELD_PREFIX, FIELD_POOL)
        for (field in fields) {
            for (v in listOf<String?>(null, "", "   ")) {
                val input =
                    when (field) {
                        FIELD_REGION -> valid.copy(awsRegion = v)
                        FIELD_BUCKET -> valid.copy(bucket = v)
                        FIELD_PREFIX -> valid.copy(basePrefix = v)
                        else -> valid.copy(identityPoolId = v)
                    }
                assertEquals(
                    listOf(FieldError(field, V_REQUIRED)),
                    errorsFor(input),
                    "UT-VAL-004 field=$field value=[$v]",
                )
            }
        }
    }

    @Test
    fun `UT-VAL-005 リージョンの形式`() {
        for (r in listOf("ap-northeast-1", "us-east-1", "us-gov-west-1", "eu-central-2")) {
            val input = valid.copy(awsRegion = r, identityPoolId = "$r:$uuid")
            assertNull(codeFor(FIELD_REGION, input), "UT-VAL-005 valid $r")
        }
        val bad =
            listOf(
                "tokyo",
                "AP-northeast-1",
                "ap-northeast-",
                "ap-northeast-12",
                "apnortheast1",
                "a-east-1",
                "ap_northeast_1",
                "ap-northeast-1 x",
                "日本-1",
            )
        for (r in bad) {
            val errors = errorsFor(valid.copy(awsRegion = r, identityPoolId = "$r:$uuid"))
            assertEquals(
                listOf(V_REGION_FORMAT),
                errors.filter { it.field == FIELD_REGION }.map { it.code },
                "UT-VAL-005 invalid [$r]",
            )
        }
    }

    @Test
    fun `UT-VAL-006 バケット名の長さの境界`() {
        assertEquals(V_BUCKET_FORMAT, codeFor(FIELD_BUCKET, valid.copy(bucket = "ab")), "UT-VAL-006 2")
        assertNull(codeFor(FIELD_BUCKET, valid.copy(bucket = "abc")), "UT-VAL-006 3")
        assertNull(codeFor(FIELD_BUCKET, valid.copy(bucket = "a".repeat(63))), "UT-VAL-006 63")
        assertEquals(V_BUCKET_FORMAT, codeFor(FIELD_BUCKET, valid.copy(bucket = "a".repeat(64))), "UT-VAL-006 64")
    }

    @Test
    fun `UT-VAL-007 バケット名の文字種 先頭と末尾`() {
        val bad = listOf("MyBucket", "my_bucket", "-abc", ".abc", "abc-", "abc.", "my bucket", "バケット", "abc/def", "abc!")
        for (b in bad) {
            assertEquals(V_BUCKET_FORMAT, codeFor(FIELD_BUCKET, valid.copy(bucket = b)), "UT-VAL-007 invalid [$b]")
        }
        for (b in listOf("my-bucket.1", "a1b", "0abc0", "my.bucket-name")) {
            assertNull(codeFor(FIELD_BUCKET, valid.copy(bucket = b)), "UT-VAL-007 valid [$b]")
        }
    }

    @Test
    fun `UT-VAL-008 バケット名に連続ドットと IP アドレスの形は使えない`() {
        for (b in listOf("a..b", "my..bucket", "192.168.1.1", "1.2.3.4", "999.999.999.999")) {
            assertEquals(V_BUCKET_FORMAT, codeFor(FIELD_BUCKET, valid.copy(bucket = b)), "UT-VAL-008 invalid [$b]")
        }
        for (b in listOf("192.168.1", "1.2.3.4.5", "a1.2.3.4", "192.168.1.a")) {
            assertNull(codeFor(FIELD_BUCKET, valid.copy(bucket = b)), "UT-VAL-008 valid [$b]")
        }
    }

    @Test
    fun `UT-VAL-009 ベースフォルダの正常値`() {
        val ok = listOf("snapsort", "a/b/c", "photo-2026_1.0", "A!*'()", "a..b", "a/.../b", "a/./b", ".hidden", "0")
        for (p in ok) {
            assertNull(codeFor(FIELD_PREFIX, valid.copy(basePrefix = p)), "UT-VAL-009 [$p]")
        }
    }

    @Test
    fun `UT-VAL-010 ベースフォルダの長さの境界`() {
        assertEquals(V_REQUIRED, codeFor(FIELD_PREFIX, valid.copy(basePrefix = "")), "UT-VAL-010 empty")
        assertNull(codeFor(FIELD_PREFIX, valid.copy(basePrefix = "a")), "UT-VAL-010 1")
        assertNull(codeFor(FIELD_PREFIX, valid.copy(basePrefix = "a".repeat(200))), "UT-VAL-010 200")
        assertEquals(V_PREFIX_FORMAT, codeFor(FIELD_PREFIX, valid.copy(basePrefix = "a".repeat(201))), "UT-VAL-010 201")
        val nested = "a".repeat(99) + "/" + "b".repeat(100) // 99 + 1 + 100 = 200
        assertEquals(200, nested.length)
        assertNull(codeFor(FIELD_PREFIX, valid.copy(basePrefix = nested)), "UT-VAL-010 nested 200")
    }

    @Test
    fun `UT-VAL-011 ベースフォルダの禁止パターン`() {
        val bad =
            listOf(
                "/a",
                "a/",
                "/",
                "a//b",
                "..",
                "../a",
                "a/..",
                "a/../b",
                "a\\b",
                "a b",
                "a\tb",
                "a\nb",
                "a\u0000b",
                "写真",
                "a?b",
                "a#b",
                "a%b",
                "a:b",
            )
        for (p in bad) {
            val errors = errorsFor(valid.copy(basePrefix = p)).filter { it.field == FIELD_PREFIX }
            assertEquals(listOf(FieldError(FIELD_PREFIX, V_PREFIX_FORMAT)), errors, "UT-VAL-011 [${p.replace("\u0000", "\\0")}]")
        }
        assertNull(codeFor(FIELD_PREFIX, valid.copy(basePrefix = " a ")), "UT-VAL-011 trimmed")
    }

    @Test
    fun `UT-VAL-012 ID プール ID の形式`() {
        assertNull(codeFor(FIELD_POOL, valid), "UT-VAL-012 valid")
        val bad =
            listOf(
                "ap-northeast-1:" + uuid.dropLast(1),
                "ap-northeast-1:" + uuid + "0",
                "ap-northeast-1:" + uuid.uppercase(),
                "ap-northeast-1:" + "g" + uuid.drop(1),
                "ap-northeast-1$uuid",
                "ap-northeast-1:x:$uuid",
                "tokyo:$uuid",
                "ap-northeast-1:",
                uuid,
            )
        for (id in bad) {
            val region = id.substringBefore(':').takeIf { it.startsWith("ap-") } ?: "ap-northeast-1"
            val errors = errorsFor(valid.copy(awsRegion = region, identityPoolId = id)).filter { it.field == FIELD_POOL }
            assertEquals(listOf(FieldError(FIELD_POOL, V_POOL_FORMAT)), errors, "UT-VAL-012 [$id]")
        }
    }

    @Test
    fun `UT-VAL-013 ID プールのリージョンが AWS リージョンと違えば V_POOL_REGION_MISMATCH`() {
        val r1 = SettingsValidator.validate(valid.copy(awsRegion = "ap-northeast-1", identityPoolId = "us-east-1:$uuid"), true)
        assertEquals(listOf(FieldError(FIELD_POOL, V_POOL_REGION_MISMATCH)), r1.errors, "UT-VAL-013 a")
        assertNull(r1.value, "UT-VAL-013 a")
        val r2 = SettingsValidator.validate(valid.copy(awsRegion = "us-east-1", identityPoolId = "us-east-2:$uuid"), true)
        assertEquals(listOf(FieldError(FIELD_POOL, V_POOL_REGION_MISMATCH)), r2.errors, "UT-VAL-013 b")
        assertNull(r2.value, "UT-VAL-013 b")
    }

    @Test
    fun `UT-VAL-014 リージョンが一致すれば不一致エラーは出ない`() {
        val r = SettingsValidator.validate(valid.copy(awsRegion = " ap-northeast-1 ", identityPoolId = " ap-northeast-1:$uuid "), true)
        assertTrue(r.errors.isEmpty(), "UT-VAL-014 ${r.errors}")
    }

    @Test
    fun `UT-VAL-015 不一致判定はリージョンまたは ID プール ID の形式が不正なときは行わない`() {
        val a = errorsFor(valid.copy(awsRegion = "tokyo", identityPoolId = "us-east-1:$uuid"))
        assertEquals(listOf(FieldError(FIELD_REGION, V_REGION_FORMAT)), a, "UT-VAL-015 A")
        val b = errorsFor(valid.copy(identityPoolId = "bad"))
        assertEquals(listOf(FieldError(FIELD_POOL, V_POOL_FORMAT)), b, "UT-VAL-015 B")
        val c = errorsFor(valid.copy(awsRegion = "", identityPoolId = ""))
        assertEquals(listOf(FieldError(FIELD_REGION, V_REQUIRED), FieldError(FIELD_POOL, V_REQUIRED)), c, "UT-VAL-015 C")
        val d = errorsFor(valid.copy(identityPoolId = ""))
        assertEquals(listOf(FieldError(FIELD_POOL, V_REQUIRED)), d, "UT-VAL-015 D")
    }

    @Test
    fun `UT-VAL-016 しきい値の範囲と境界`() {
        val ok = listOf(0.10, 0.95, 0.5, 0.10 - 5e-7, 0.95 + 5e-7, 0.1 + 0.05 * 3)
        for (t in ok) {
            assertNull(codeFor(FIELD_THRESHOLD, valid.copy(confidenceThreshold = t)), "UT-VAL-016 ok $t")
        }
        val ng = listOf(0.09, 0.96, 0.0, 1.0, -0.5, 0.10 - 2e-6, 0.95 + 2e-6, 100.0)
        for (t in ng) {
            assertEquals(V_THRESHOLD_RANGE, codeFor(FIELD_THRESHOLD, valid.copy(confidenceThreshold = t)), "UT-VAL-016 ng $t")
        }
    }

    @Test
    fun `UT-VAL-017 しきい値が null なら V_REQUIRED NaN 無限大なら V_THRESHOLD_RANGE`() {
        assertEquals(
            listOf(FieldError(FIELD_THRESHOLD, V_REQUIRED)),
            errorsFor(valid.copy(confidenceThreshold = null)),
            "UT-VAL-017 null",
        )
        for (t in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertEquals(
                listOf(FieldError(FIELD_THRESHOLD, V_THRESHOLD_RANGE)),
                errorsFor(valid.copy(confidenceThreshold = t)),
                "UT-VAL-017 $t",
            )
        }
    }

    @Test
    fun `UT-VAL-018 保存用のしきい値は Float に変換される`() {
        for (t in listOf(0.55, 0.1, 0.95)) {
            val r = SettingsValidator.validate(valid.copy(confidenceThreshold = t), true)
            assertEquals(t.toFloat(), r.value!!.confidenceThreshold, "UT-VAL-018 $t")
        }
        assertEquals(
            0.55f,
            SettingsValidator.validate(valid.copy(confidenceThreshold = 0.55), true).value!!.confidenceThreshold,
            "UT-VAL-018",
        )
    }

    @Test
    fun `UT-VAL-019 1 項目につきエラーは 1 件だけ`() {
        val errors = errorsFor(SettingsInput("", "", "", "", 0.5))
        assertEquals(
            listOf(FIELD_REGION, FIELD_BUCKET, FIELD_PREFIX, FIELD_POOL).map { FieldError(it, V_REQUIRED) },
            errors,
            "UT-VAL-019",
        )
        assertEquals(errors.map { it.field }.toSet().size, errors.size, "UT-VAL-019")
    }

    private val multiBad = SettingsInput("x", "B", "/a", "y", 2.0)

    @Test
    fun `UT-VAL-020 複数の項目が不正なときはすべて返し 順序は固定`() {
        val r = SettingsValidator.validate(multiBad, hasFolder = false)
        assertEquals(
            listOf(FIELD_FOLDER, FIELD_REGION, FIELD_BUCKET, FIELD_PREFIX, FIELD_POOL, FIELD_THRESHOLD),
            r.errors.map { it.field },
            "UT-VAL-020",
        )
        assertEquals(
            listOf(V_FOLDER_REQUIRED, V_REGION_FORMAT, V_BUCKET_FORMAT, V_PREFIX_FORMAT, V_POOL_FORMAT, V_THRESHOLD_RANGE),
            r.errors.map { it.code },
            "UT-VAL-020",
        )
        assertNull(r.value, "UT-VAL-020")
    }

    @Test
    fun `UT-VAL-021 フィールド名とコードの名前が JS 側の仕様と一致する`() {
        assertEquals("targetFolderUri", SettingsValidator.FIELD_FOLDER, "UT-VAL-021")
        assertEquals("awsRegion", SettingsValidator.FIELD_REGION, "UT-VAL-021")
        assertEquals("bucket", SettingsValidator.FIELD_BUCKET, "UT-VAL-021")
        assertEquals("basePrefix", SettingsValidator.FIELD_PREFIX, "UT-VAL-021")
        assertEquals("identityPoolId", SettingsValidator.FIELD_POOL, "UT-VAL-021")
        assertEquals("confidenceThreshold", SettingsValidator.FIELD_THRESHOLD, "UT-VAL-021")
        assertEquals(
            listOf(
                "V_REQUIRED",
                "V_FOLDER_REQUIRED",
                "V_REGION_FORMAT",
                "V_BUCKET_FORMAT",
                "V_PREFIX_FORMAT",
                "V_POOL_FORMAT",
                "V_POOL_REGION_MISMATCH",
                "V_THRESHOLD_RANGE",
            ).sorted(),
            ValidationCode.values().map { it.name }.sorted(),
            "UT-VAL-021",
        )
        assertEquals(0.10, SettingsValidator.THRESHOLD_MIN, 0.0, "UT-VAL-021")
        assertEquals(0.95, SettingsValidator.THRESHOLD_MAX, 0.0, "UT-VAL-021")
    }

    @Test
    fun `UT-VAL-022 同じ入力に対して毎回同じ結果を返す`() {
        val snapshot = multiBad.copy()
        val first = SettingsValidator.validate(multiBad, hasFolder = false)
        val second = SettingsValidator.validate(multiBad, hasFolder = false)
        assertEquals(first, second, "UT-VAL-022")
        assertEquals(snapshot, multiBad, "UT-VAL-022")
    }
}
