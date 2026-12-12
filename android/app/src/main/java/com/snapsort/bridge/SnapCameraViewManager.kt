package com.snapsort.bridge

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
        )

    companion object {
        const val NAME = "SnapCameraView"
    }
}
