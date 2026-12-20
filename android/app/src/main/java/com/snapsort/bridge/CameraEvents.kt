package com.snapsort.bridge

import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.WritableMap
import com.facebook.react.uimanager.events.Event
import com.snapsort.camera.CaptureOutcome

/** What started a capture: the shutter (`takePhoto`) or auto-capture (O-05) with its target. */
internal sealed class CaptureTrigger(
    val js: String,
) {
    object Manual : CaptureTrigger("manual")

    class Auto(
        val label: String,
    ) : CaptureTrigger("auto")
}

/** `onCaptureResult` (basic-design 3-2 `CaptureResult`). */
internal class CaptureResultEvent(
    surfaceId: Int,
    viewTag: Int,
    private val outcome: CaptureOutcome,
    private val trigger: CaptureTrigger,
) : Event<CaptureResultEvent>(surfaceId, viewTag) {
    override fun getEventName() = NAME

    override fun getEventData(): WritableMap =
        Arguments.createMap().apply {
            when (outcome) {
                is CaptureOutcome.Saved -> {
                    putBoolean("ok", true)
                    putString("fileName", outcome.fileName)
                    putNull("errorCode")
                }

                is CaptureOutcome.Failed -> {
                    putBoolean("ok", false)
                    putNull("fileName")
                    putString("errorCode", outcome.errorCode.code)
                }
            }
            putString("trigger", trigger.js)
            if (trigger is CaptureTrigger.Auto) putString("label", trigger.label) else putNull("label")
        }

    companion object {
        const val NAME = "topCaptureResult"
    }
}

/** `onCameraError`: the camera could not be started (basic-design 3-2). */
internal class CameraErrorEvent(
    surfaceId: Int,
    viewTag: Int,
    private val code: String,
    private val message: String,
) : Event<CameraErrorEvent>(surfaceId, viewTag) {
    override fun getEventName() = NAME

    override fun getEventData(): WritableMap =
        Arguments.createMap().apply {
            putString("code", code)
            putString("message", message)
        }

    companion object {
        const val NAME = "topCameraError"
    }
}

/**
 * `onCameraReadyChange`: the camera opened (`ready = true`, a photo can be taken) or stopped being
 * open (`ready = false`). The screen enables the shutter only while ready (basic-design SCR-02).
 */
internal class CameraReadyChangeEvent(
    surfaceId: Int,
    viewTag: Int,
    private val ready: Boolean,
) : Event<CameraReadyChangeEvent>(surfaceId, viewTag) {
    override fun getEventName() = NAME

    override fun getEventData(): WritableMap = Arguments.createMap().apply { putBoolean("ready", ready) }

    companion object {
        const val NAME = "topCameraReadyChange"
    }
}

/** `onAutoCaptureStatus`: the auto-capture state changed (O-05). */
internal class AutoCaptureStatusEvent(
    surfaceId: Int,
    viewTag: Int,
    private val state: String,
    private val errorCode: String?,
) : Event<AutoCaptureStatusEvent>(surfaceId, viewTag) {
    override fun getEventName() = NAME

    override fun getEventData(): WritableMap =
        Arguments.createMap().apply {
            putString("state", state)
            if (errorCode != null) putString("errorCode", errorCode) else putNull("errorCode")
        }

    companion object {
        const val NAME = "topAutoCaptureStatus"
    }
}
