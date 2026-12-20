package com.snapsort.bridge

import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.bridge.ReadableType
import com.facebook.react.bridge.WritableMap
import com.snapsort.batch.BatchStatus
import com.snapsort.data.AutoCaptureSettings
import com.snapsort.data.Settings
import com.snapsort.settings.FieldError
import com.snapsort.settings.SettingsInput
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Conversions between native types and the JS shapes of `src/specs/NativeSnapSort.ts`
 * (detailed-design 6-1). Field names here must match the spec exactly.
 */
internal object Mappers {
    /** `Settings` for JS. The guest identity ID stays native. */
    fun settings(s: Settings): WritableMap =
        Arguments.createMap().apply {
            putStringOrNull("targetFolderUri", s.targetFolderUri)
            putStringOrNull("targetFolderName", s.targetFolderName)
            putStringOrNull("awsRegion", s.awsRegion)
            putStringOrNull("bucket", s.bucket)
            putStringOrNull("basePrefix", s.basePrefix)
            putStringOrNull("identityPoolId", s.identityPoolId)
            // Float -> Double would show 0.5f as 0.5 but 0.55f as 0.550000011920929: round to the slider step.
            putDouble("confidenceThreshold", Math.round(s.confidenceThreshold * 100) / 100.0)
        }

    fun settingsInput(m: ReadableMap) =
        SettingsInput(
            awsRegion = m.stringOrNull("awsRegion"),
            bucket = m.stringOrNull("bucket"),
            basePrefix = m.stringOrNull("basePrefix"),
            identityPoolId = m.stringOrNull("identityPoolId"),
            confidenceThreshold =
                if (m.hasKey("confidenceThreshold") &&
                    !m.isNull("confidenceThreshold")
                ) {
                    m.getDouble("confidenceThreshold")
                } else {
                    null
                },
        )

    fun autoCapture(a: AutoCaptureSettings): WritableMap =
        Arguments.createMap().apply {
            putBoolean("enabled", a.enabled)
            putArray("labels", Arguments.fromList(a.labels.toList()))
        }

    /** Missing or malformed fields read as "off" / no labels; unknown labels are dropped by the caller. */
    fun autoCaptureInput(m: ReadableMap): AutoCaptureSettings {
        val enabled = m.hasKey("enabled") && !m.isNull("enabled") && m.getBoolean("enabled")
        val array = if (m.hasKey("labels") && !m.isNull("labels")) m.getArray("labels") else null
        val labels = LinkedHashSet<String>()
        if (array != null) {
            for (i in 0 until array.size()) {
                if (array.getType(i) == ReadableType.String) array.getString(i)?.let(labels::add)
            }
        }
        return AutoCaptureSettings(enabled, labels)
    }

    fun saveResult(errors: List<FieldError>): WritableMap =
        Arguments.createMap().apply {
            putBoolean("ok", errors.isEmpty())
            putArray(
                "errors",
                Arguments.createArray().apply {
                    errors.forEach { e ->
                        pushMap(
                            Arguments.createMap().apply {
                                putString("field", e.field)
                                putString("code", e.code.name)
                            },
                        )
                    }
                },
            )
        }

    fun folder(
        uri: String,
        name: String,
    ): WritableMap =
        Arguments.createMap().apply {
            putString("uri", uri)
            putString("name", name)
        }

    fun connection(errorCode: String?): WritableMap =
        Arguments.createMap().apply {
            putBoolean("ok", errorCode == null)
            putStringOrNull("errorCode", errorCode)
        }

    fun batchStatus(
        s: BatchStatus,
        zone: ZoneId,
    ): WritableMap =
        Arguments.createMap().apply {
            putString("runId", s.runId)
            putString("state", s.state.name)
            putInt("total", s.total)
            putInt("processed", s.processed)
            putInt("uploaded", s.uploaded)
            putInt("failed", s.failed)
            putInt("unknown", s.unknown)
            putString("startedAt", iso(s.startedAt, zone))
            putStringOrNull("finishedAt", s.finishedAt?.let { iso(it, zone) })
            putStringOrNull("errorCode", s.errorCode)
        }

    /** ISO 8601 with the device offset (detailed-design 6-1), e.g. 2026-12-05T10:15:30.123+09:00. */
    fun iso(
        millis: Long,
        zone: ZoneId,
    ): String = OffsetDateTime.ofInstant(Instant.ofEpochMilli(millis), zone).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

    private fun WritableMap.putStringOrNull(
        key: String,
        value: String?,
    ) = if (value == null) putNull(key) else putString(key, value)

    private fun ReadableMap.stringOrNull(key: String): String? = if (hasKey(key) && !isNull(key)) getString(key) else null
}
