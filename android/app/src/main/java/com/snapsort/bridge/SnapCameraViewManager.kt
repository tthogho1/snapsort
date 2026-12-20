package com.snapsort.bridge

import com.facebook.react.bridge.ReadableArray
import com.facebook.react.bridge.ReadableType
import com.facebook.react.module.annotations.ReactModule
import com.facebook.react.uimanager.SimpleViewManager
import com.facebook.react.uimanager.ThemedReactContext
import com.facebook.react.uimanager.ViewManagerDelegate
import com.facebook.react.uimanager.annotations.ReactProp
import com.facebook.react.viewmanagers.SnapCameraViewManagerDelegate
import com.facebook.react.viewmanagers.SnapCameraViewManagerInterface

/** Fabric view manager for `SnapCameraView` (src/specs/SnapCameraViewNativeComponent.ts). */
@ReactModule(name = SnapCameraViewManager.NAME)
class SnapCameraViewManager :
    SimpleViewManager<SnapCameraView>(),
    SnapCameraViewManagerInterface<SnapCameraView> {
    private val delegate = SnapCameraViewManagerDelegate(this)

    override fun getDelegate(): ViewManagerDelegate<SnapCameraView> = delegate

    override fun getName() = NAME

    override fun createViewInstance(context: ThemedReactContext) = SnapCameraView(context)

    @ReactProp(name = "active")
    override fun setActive(
        view: SnapCameraView,
        value: Boolean,
    ) = view.setActive(value)

    @ReactProp(name = "autoCapture", defaultBoolean = false)
    override fun setAutoCapture(
        view: SnapCameraView,
        value: Boolean,
    ) = view.setAutoCapture(value)

    @ReactProp(name = "targetLabels")
    override fun setTargetLabels(
        view: SnapCameraView,
        value: ReadableArray?,
    ) {
        val labels = LinkedHashSet<String>()
        if (value != null) {
            for (i in 0 until value.size()) {
                if (value.getType(i) == ReadableType.String) value.getString(i)?.let(labels::add)
            }
        }
        view.setTargetLabels(labels)
    }

    @ReactProp(name = "threshold", defaultFloat = 0.5f)
    override fun setThreshold(
        view: SnapCameraView,
        value: Float,
    ) = view.setThreshold(value)

    override fun takePhoto(view: SnapCameraView) = view.takePhoto()

    override fun onDropViewInstance(view: SnapCameraView) {
        view.release()
        super.onDropViewInstance(view)
    }

    override fun getExportedCustomDirectEventTypeConstants(): Map<String, Any> =
        mapOf(
            CaptureResultEvent.NAME to mapOf("registrationName" to "onCaptureResult"),
            CameraErrorEvent.NAME to mapOf("registrationName" to "onCameraError"),
            CameraReadyChangeEvent.NAME to mapOf("registrationName" to "onCameraReadyChange"),
            AutoCaptureStatusEvent.NAME to mapOf("registrationName" to "onAutoCaptureStatus"),
        )

    companion object {
        const val NAME = "SnapCameraView"
    }
}
