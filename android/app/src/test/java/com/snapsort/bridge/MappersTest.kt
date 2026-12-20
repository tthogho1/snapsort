package com.snapsort.bridge

import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.JavaOnlyArray
import com.facebook.react.bridge.JavaOnlyMap
import com.facebook.react.bridge.ReadableArray
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.bridge.ReadableType
import com.snapsort.batch.BatchStatus
import com.snapsort.data.AutoCaptureSettings
import com.snapsort.data.RunState
import com.snapsort.data.Settings
import com.snapsort.settings.FieldError
import com.snapsort.settings.ValidationCode
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneId

/** docs/tests/unit/mappers.md. Arguments.createMap/createArray return JVM-only fakes (no SoLoader). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class MappersTest {
    @Before
    fun setUp() {
        mockkStatic(Arguments::class)
        every { Arguments.createMap() } answers { JavaOnlyMap() }
        every { Arguments.createArray() } answers { JavaOnlyArray() }
        every { Arguments.fromList(any()) } answers { JavaOnlyArray.from(firstArg<List<*>>()) }
    }

    @After
    fun tearDown() = unmockkAll()

    private val tokyo = ZoneId.of("Asia/Tokyo")
    private val started = Instant.parse("2026-12-05T01:15:30.123Z").toEpochMilli()

    private fun keys(m: ReadableMap): Set<String> {
        val it = m.keySetIterator()
        val out = mutableSetOf<String>()
        while (it.hasNextKey()) out += it.nextKey()
        return out
    }

    private fun isNullValue(
        m: ReadableMap,
        key: String,
    ) = m.hasKey(key) && m.isNull(key)

    private fun settings() =
        Settings(
            targetFolderUri = "content://tree/photos",
            targetFolderName = "photos",
            awsRegion = "ap-northeast-1",
            bucket = "snapsort-photos",
            basePrefix = "snapsort",
            identityPoolId = "ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef",
            confidenceThreshold = 0.55f,
            cognitoIdentityId = "ap-northeast-1:guest-1",
        )

    private fun status(
        state: RunState = RunState.RUNNING,
        finishedAt: Long? = null,
        errorCode: String? = null,
    ) = BatchStatus("run-1", state, 10, 5, 2, 1, started, finishedAt, errorCode)

    @Test
    fun `UT-MAP-001 settings は 7 項目を JS の型どおりに写す`() {
        val m = Mappers.settings(settings())
        assertEquals(
            "UT-MAP-001 keys",
            setOf("targetFolderUri", "targetFolderName", "awsRegion", "bucket", "basePrefix", "identityPoolId", "confidenceThreshold"),
            keys(m),
        )
        assertEquals("UT-MAP-001", "content://tree/photos", m.getString("targetFolderUri"))
        assertEquals("UT-MAP-001", "photos", m.getString("targetFolderName"))
        assertEquals("UT-MAP-001", "ap-northeast-1", m.getString("awsRegion"))
        assertEquals("UT-MAP-001", "snapsort-photos", m.getString("bucket"))
        assertEquals("UT-MAP-001", "snapsort", m.getString("basePrefix"))
        assertEquals("UT-MAP-001", "ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef", m.getString("identityPoolId"))
        assertEquals("UT-MAP-001 type", ReadableType.Number, m.getType("confidenceThreshold"))
        assertEquals("UT-MAP-001 threshold", 0.55, m.getDouble("confidenceThreshold"), 0.0)
    }

    @Test
    fun `UT-MAP-002 ゲスト ID は JS に渡さない`() {
        val m = Mappers.settings(settings())
        assertFalse("UT-MAP-002 key", m.hasKey("cognitoIdentityId"))
        for (k in keys(m)) {
            if (m.getType(k) == ReadableType.String) {
                assertFalse("UT-MAP-002 value of $k", m.getString(k)!!.contains("guest-1"))
            }
        }
    }

    @Test
    fun `UT-MAP-003 未設定の項目は null として渡す`() {
        val m = Mappers.settings(Settings())
        for (k in listOf("targetFolderUri", "targetFolderName", "awsRegion", "bucket", "basePrefix", "identityPoolId")) {
            assertTrue("UT-MAP-003 $k exists and is null", isNullValue(m, k))
        }
        assertEquals("UT-MAP-003 threshold", 0.5, m.getDouble("confidenceThreshold"), 0.0)
    }

    @Test
    fun `UT-MAP-004 しきい値は小数 2 桁に丸めて渡す`() {
        val cases = listOf(0.1f to 0.1, 0.15f to 0.15, 0.5f to 0.5, 0.55f to 0.55, 0.95f to 0.95, 0.1234f to 0.12)
        for ((input, expected) in cases) {
            val m = Mappers.settings(Settings(confidenceThreshold = input))
            assertEquals("UT-MAP-004 $input", expected, m.getDouble("confidenceThreshold"), 0.0)
        }
    }

    @Test
    fun `UT-MAP-005 settingsInput は JS の入力を SettingsInput に変換する`() {
        val map =
            JavaOnlyMap.of(
                "awsRegion",
                " ap-northeast-1 ",
                "bucket",
                "snapsort-photos",
                "basePrefix",
                "snapsort",
                "identityPoolId",
                "ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef",
                "confidenceThreshold",
                0.55,
            )
        val input = Mappers.settingsInput(map)
        assertEquals("UT-MAP-005 region not trimmed", " ap-northeast-1 ", input.awsRegion)
        assertEquals("UT-MAP-005", "snapsort-photos", input.bucket)
        assertEquals("UT-MAP-005", "snapsort", input.basePrefix)
        assertEquals("UT-MAP-005", "ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef", input.identityPoolId)
        assertEquals("UT-MAP-005", 0.55, input.confidenceThreshold!!, 0.0)
    }

    @Test
    fun `UT-MAP-006 キーがない null の項目は null になる`() {
        val a = Mappers.settingsInput(JavaOnlyMap())
        val b =
            Mappers.settingsInput(
                JavaOnlyMap.of("awsRegion", null, "bucket", null, "basePrefix", null, "identityPoolId", null, "confidenceThreshold", null),
            )
        for ((label, input) in listOf("A" to a, "B" to b)) {
            assertEquals(
                "UT-MAP-006 $label",
                listOf(null, null, null, null, null),
                listOf(input.awsRegion, input.bucket, input.basePrefix, input.identityPoolId, input.confidenceThreshold),
            )
        }
        val c =
            Mappers.settingsInput(
                JavaOnlyMap.of("awsRegion", null, "bucket", null, "basePrefix", null, "identityPoolId", null, "confidenceThreshold", 0.5),
            )
        assertEquals("UT-MAP-006 C strings", listOf(null, null, null, null), listOf(c.awsRegion, c.bucket, c.basePrefix, c.identityPoolId))
        assertEquals("UT-MAP-006 C threshold", 0.5, c.confidenceThreshold!!, 0.0)
    }

    @Test
    fun `UT-MAP-007 saveResult はエラーなしで ok=true と空の配列`() {
        val m = Mappers.saveResult(emptyList())
        assertTrue("UT-MAP-007 ok", m.getBoolean("ok"))
        assertTrue("UT-MAP-007 errors key exists", m.hasKey("errors"))
        assertEquals("UT-MAP-007 errors empty", 0, m.getArray("errors")!!.size())
    }

    @Test
    fun `UT-MAP-008 saveResult はエラーを順序どおりに field と code で渡す`() {
        val errors =
            listOf(
                FieldError("targetFolderUri", ValidationCode.V_FOLDER_REQUIRED),
                FieldError("awsRegion", ValidationCode.V_REGION_FORMAT),
                FieldError("identityPoolId", ValidationCode.V_POOL_REGION_MISMATCH),
            )
        val m = Mappers.saveResult(errors)
        assertFalse("UT-MAP-008 ok", m.getBoolean("ok"))
        val array = m.getArray("errors")!!
        assertEquals("UT-MAP-008 size", 3, array.size())
        val expected =
            listOf(
                "targetFolderUri" to "V_FOLDER_REQUIRED",
                "awsRegion" to "V_REGION_FORMAT",
                "identityPoolId" to "V_POOL_REGION_MISMATCH",
            )
        for ((i, pair) in expected.withIndex()) {
            val e = array.getMap(i)!!
            assertEquals("UT-MAP-008 keys #$i", setOf("field", "code"), keys(e))
            assertEquals("UT-MAP-008 field #$i", pair.first, e.getString("field"))
            assertEquals("UT-MAP-008 code #$i", pair.second, e.getString("code"))
        }
    }

    @Test
    fun `UT-MAP-009 folder は uri と name を渡す`() {
        val m = Mappers.folder("content://tree/写真", "旅行 📷")
        assertEquals("UT-MAP-009 keys", setOf("uri", "name"), keys(m))
        assertEquals("UT-MAP-009 uri", "content://tree/写真", m.getString("uri"))
        assertEquals("UT-MAP-009 name", "旅行 📷", m.getString("name"))
    }

    @Test
    fun `UT-MAP-010 connection は成功と失敗で ok と errorCode を切り替える`() {
        val ok = Mappers.connection(null)
        assertTrue("UT-MAP-010 ok", ok.getBoolean("ok"))
        assertTrue("UT-MAP-010 errorCode null", isNullValue(ok, "errorCode"))
        val ng = Mappers.connection("CREDENTIALS_ERROR")
        assertFalse("UT-MAP-010 ng", ng.getBoolean("ok"))
        assertEquals("UT-MAP-010 errorCode", "CREDENTIALS_ERROR", ng.getString("errorCode"))
    }

    @Test
    fun `UT-MAP-011 batchStatus は 10 項目を JS の型どおりに写す`() {
        val m = Mappers.batchStatus(status(), tokyo)
        assertEquals(
            "UT-MAP-011 keys",
            setOf("runId", "state", "total", "processed", "uploaded", "failed", "unknown", "startedAt", "finishedAt", "errorCode"),
            keys(m),
        )
        assertEquals("UT-MAP-011 runId", "run-1", m.getString("runId"))
        assertEquals("UT-MAP-011 state", "RUNNING", m.getString("state"))
        assertEquals("UT-MAP-011 total", 10, m.getInt("total"))
        assertEquals("UT-MAP-011 processed", 7, m.getInt("processed"))
        assertEquals("UT-MAP-011 uploaded", 5, m.getInt("uploaded"))
        assertEquals("UT-MAP-011 failed", 2, m.getInt("failed"))
        assertEquals("UT-MAP-011 unknown", 1, m.getInt("unknown"))
        assertEquals("UT-MAP-011 startedAt", "2026-12-05T10:15:30.123+09:00", m.getString("startedAt"))
        assertTrue("UT-MAP-011 finishedAt null", isNullValue(m, "finishedAt"))
        assertTrue("UT-MAP-011 errorCode null", isNullValue(m, "errorCode"))
        // JavaOnlyMap stores every number as Double (JS has one number type); check whole values.
        for (k in listOf("total", "processed", "uploaded", "failed", "unknown")) {
            val v = m.getDouble(k)
            assertTrue("UT-MAP-011 $k is an integer", v == Math.floor(v))
        }
    }

    @Test
    fun `UT-MAP-012 終了した実行は finishedAt と errorCode を持つ`() {
        val m = Mappers.batchStatus(status(RunState.FAILED, started + 60_000, "MODEL_INVALID"), tokyo)
        assertEquals("UT-MAP-012 state", "FAILED", m.getString("state"))
        assertEquals("UT-MAP-012 errorCode", "MODEL_INVALID", m.getString("errorCode"))
        assertEquals("UT-MAP-012 finishedAt", "2026-12-05T10:16:30.123+09:00", m.getString("finishedAt"))
    }

    @Test
    fun `UT-MAP-013 すべての RunState が列挙名で渡る`() {
        val expected =
            mapOf(
                RunState.QUEUED to "QUEUED",
                RunState.RUNNING to "RUNNING",
                RunState.SUCCEEDED to "SUCCEEDED",
                RunState.FAILED to "FAILED",
                RunState.CANCELLED to "CANCELLED",
            )
        assertEquals("UT-MAP-013 all states covered", expected.keys, RunState.values().toSet())
        for ((state, name) in expected) {
            assertEquals("UT-MAP-013 $state", name, Mappers.batchStatus(status(state), tokyo).getString("state"))
        }
    }

    @Test
    fun `UT-MAP-014 iso は端末のオフセット付き ISO 8601`() {
        val t = Instant.parse("2026-12-05T01:15:30.123Z").toEpochMilli()
        assertEquals("UT-MAP-014 tokyo", "2026-12-05T10:15:30.123+09:00", Mappers.iso(t, tokyo))
        assertEquals("UT-MAP-014 utc", "2026-12-05T01:15:30.123Z", Mappers.iso(t, ZoneId.of("UTC")))
        assertEquals("UT-MAP-014 new york", "2026-12-04T20:15:30.123-05:00", Mappers.iso(t, ZoneId.of("America/New_York")))
        assertEquals(
            "UT-MAP-014 year change",
            "2027-01-01T01:00:00+09:00",
            Mappers.iso(Instant.parse("2026-12-31T16:00:00Z").toEpochMilli(), tokyo),
        )
        assertEquals(
            "UT-MAP-014 no millis",
            "2026-12-05T10:15:30+09:00",
            Mappers.iso(Instant.parse("2026-12-05T01:15:30Z").toEpochMilli(), tokyo),
        )
        assertEquals("UT-MAP-014 epoch", "1970-01-01T00:00:00Z", Mappers.iso(0, ZoneId.of("UTC")))
    }

    // ---- auto-capture settings (O-05, 2026-12-20) ----

    private fun stringsOf(array: ReadableArray?): List<String> = (0 until array!!.size()).map { array.getString(it)!! }

    private fun inputMap(
        enabled: Boolean? = null,
        labels: ReadableArray? = null,
        enabledNull: Boolean = false,
        labelsNull: Boolean = false,
    ): JavaOnlyMap =
        JavaOnlyMap().apply {
            if (enabled != null) putBoolean("enabled", enabled)
            if (enabledNull) putNull("enabled")
            if (labels != null) putArray("labels", labels)
            if (labelsNull) putNull("labels")
        }

    @Test
    fun `UT-MAP-015 autoCapture は enabled と labels を JS の型どおりに写す`() {
        val m = Mappers.autoCapture(AutoCaptureSettings(true, linkedSetOf("dog", "cat")))

        assertEquals("UT-MAP-015 keys", setOf("enabled", "labels"), keys(m))
        assertEquals("UT-MAP-015 enabled type", ReadableType.Boolean, m.getType("enabled"))
        assertTrue("UT-MAP-015 enabled", m.getBoolean("enabled"))
        assertEquals("UT-MAP-015 labels type", ReadableType.Array, m.getType("labels"))
        assertEquals("UT-MAP-015 labels", listOf("dog", "cat"), stringsOf(m.getArray("labels")))
    }

    @Test
    fun `UT-MAP-016 autoCapture は空のラベルを空の配列にし、オフを false にする`() {
        val m = Mappers.autoCapture(AutoCaptureSettings())

        assertFalse("UT-MAP-016 enabled", m.getBoolean("enabled"))
        assertFalse("UT-MAP-016 labels not null", m.isNull("labels"))
        assertEquals("UT-MAP-016 labels", 0, m.getArray("labels")!!.size())
    }

    @Test
    fun `UT-MAP-017 autoCapture は日本語・空白・記号を含むラベルをそのまま渡す`() {
        val labels = linkedSetOf("猫", "traffic light", "a,b", "🐱")

        val m = Mappers.autoCapture(AutoCaptureSettings(true, labels))

        assertEquals("UT-MAP-017", labels.toList(), stringsOf(m.getArray("labels")))
    }

    @Test
    fun `UT-MAP-018 autoCaptureInput は JS の入力を AutoCaptureSettings に変換する`() {
        val r = Mappers.autoCaptureInput(inputMap(true, JavaOnlyArray.of("dog", "cat")))

        assertEquals("UT-MAP-018", AutoCaptureSettings(true, linkedSetOf("dog", "cat")), r)
        assertEquals("UT-MAP-018 order", listOf("dog", "cat"), r.labels.toList())
    }

    @Test
    fun `UT-MAP-019 autoCaptureInput はキーがない・null の項目を オフ・ラベルなし にする`() {
        assertEquals("UT-MAP-019 A", AutoCaptureSettings(false, emptySet()), Mappers.autoCaptureInput(inputMap()))
        assertEquals(
            "UT-MAP-019 B",
            AutoCaptureSettings(false, emptySet()),
            Mappers.autoCaptureInput(inputMap(enabledNull = true, labelsNull = true)),
        )
        assertEquals("UT-MAP-019 C", AutoCaptureSettings(true, emptySet()), Mappers.autoCaptureInput(inputMap(enabled = true)))
        assertEquals(
            "UT-MAP-019 D",
            AutoCaptureSettings(false, setOf("dog")),
            Mappers.autoCaptureInput(inputMap(labels = JavaOnlyArray.of("dog"))),
        )
    }

    @Test
    fun `UT-MAP-020 autoCaptureInput は文字列でない要素を無視し、重複を 1 つにする`() {
        val a = Mappers.autoCaptureInput(inputMap(true, JavaOnlyArray.of("dog", 1, null, true, "cat", JavaOnlyMap())))
        assertEquals("UT-MAP-020 A", listOf("dog", "cat"), a.labels.toList())

        val b = Mappers.autoCaptureInput(inputMap(true, JavaOnlyArray.of("dog", "dog", "cat", "dog")))
        assertEquals("UT-MAP-020 B", listOf("dog", "cat"), b.labels.toList())

        val c = Mappers.autoCaptureInput(inputMap(true, JavaOnlyArray.of("", "dog")))
        assertEquals("UT-MAP-020 C", listOf("", "dog"), c.labels.toList())
    }

    @Test
    fun `UT-MAP-021 autoCapture と autoCaptureInput は往復しても内容が変わらない`() {
        val input = inputMap(true, JavaOnlyArray.of("dog", "cat", "猫"))

        val m = Mappers.autoCapture(Mappers.autoCaptureInput(input))

        assertTrue("UT-MAP-021 enabled", m.getBoolean("enabled"))
        assertEquals("UT-MAP-021 labels", listOf("dog", "cat", "猫"), stringsOf(m.getArray("labels")))
    }
}
