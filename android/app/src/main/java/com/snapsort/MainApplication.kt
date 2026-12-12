package com.snapsort

import android.app.Application
import com.facebook.react.PackageList
import com.facebook.react.ReactApplication
import com.facebook.react.ReactHost
import com.facebook.react.ReactNativeApplicationEntryPoint.loadReactNative
import com.facebook.react.defaults.DefaultReactHost.getDefaultReactHost
import com.snapsort.bridge.SnapSortPackage
import com.snapsort.common.ErrorCode
import com.snapsort.common.ServiceLocator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class MainApplication :
    Application(),
    ReactApplication {
    override val reactHost: ReactHost by lazy {
        getDefaultReactHost(
            context = applicationContext,
            packageList =
                PackageList(this).packages.apply {
                    // Packages that cannot be autolinked yet can be added manually here, for example:
                    // add(MyReactNativePackage())
                    add(SnapSortPackage())
                },
        )
    }

    /** Closes runs left open by a killed process, then keeps the newest BATCH_RUN_KEEP runs (detailed-design 4-1). */
    private fun cleanUpRuns() {
        ServiceLocator.appScope.launch {
            try {
                ServiceLocator.scheduler.reconcile()
                ServiceLocator.database.batchRunDao().pruneKeepingLatest(BATCH_RUN_KEEP)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ServiceLocator.logger.e("run cleanup failed", ErrorCode.E_UNEXPECTED, e)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ServiceLocator.init(this)
        cleanUpRuns()
        loadReactNative(this)
    }

    private companion object {
        const val BATCH_RUN_KEEP = 50
    }
}
