package com.snapsort.bridge

import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.module.annotations.ReactModule
import com.snapsort.common.AppException
import com.snapsort.common.ErrorCode
import com.snapsort.inference.ModelLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * JS boundary of the native layer (detailed-design 2-4). Work runs on [Dispatchers.IO]
 * and results are returned through Promises with error codes from [ErrorCode].
 */
@ReactModule(name = SnapSortModule.NAME)
class SnapSortModule(
    reactContext: ReactApplicationContext,
) : NativeSnapSortSpec(reactContext) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun getName(): String = NAME

    override fun getModelInfo(promise: Promise) {
        scope.launch {
            try {
                val (config, labels) = ModelLoader(reactApplicationContext.assets).readMetadata()
                val map =
                    Arguments.createMap().apply {
                        putString("name", config.name)
                        putString("version", config.version)
                        putInt("numClasses", labels.size)
                        putInt("inputSize", config.inputSize)
                    }
                promise.resolve(map)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppException) {
                promise.reject(e.errorCode.code, e.message, e)
            } catch (e: Exception) {
                promise.reject(ErrorCode.E_UNEXPECTED.code, e.message, e)
            }
        }
    }

    override fun invalidate() {
        scope.cancel()
        super.invalidate()
    }

    companion object {
        const val NAME = "SnapSort"
    }
}
