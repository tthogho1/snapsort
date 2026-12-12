package com.snapsort.bridge

import com.facebook.react.BaseReactPackage
import com.facebook.react.bridge.NativeModule
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.module.model.ReactModuleInfo
import com.facebook.react.module.model.ReactModuleInfoProvider
import com.facebook.react.uimanager.ViewManager

/** Registers the SnapSort TurboModule and the camera view (`SnapCameraView`). */
class SnapSortPackage : BaseReactPackage() {
    override fun getModule(
        name: String,
        reactContext: ReactApplicationContext,
    ): NativeModule? = if (name == SnapSortModule.NAME) SnapSortModule(reactContext) else null

    override fun createViewManagers(reactContext: ReactApplicationContext): List<ViewManager<*, *>> = listOf(SnapCameraViewManager())

    override fun getReactModuleInfoProvider() =
        ReactModuleInfoProvider {
            mapOf(
                SnapSortModule.NAME to
                    ReactModuleInfo(
                        name = SnapSortModule.NAME,
                        className = SnapSortModule.NAME,
                        canOverrideExistingModule = false,
                        needsEagerInit = false,
                        isCxxModule = false,
                        isTurboModule = true,
                    ),
            )
        }
}
