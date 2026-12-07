package com.snapsort.upload

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** Whether a network is available before trying to upload (detailed-design 1-4). */
fun interface NetworkChecker {
    fun isConnected(): Boolean
}

/**
 * Has an active network with internet capability. Does not require VALIDATED: captive or
 * emulator networks may not validate yet still work, and a real failure is retried anyway.
 */
class AndroidNetworkChecker(
    context: Context,
) : NetworkChecker {
    private val cm = context.getSystemService(ConnectivityManager::class.java)

    override fun isConnected(): Boolean {
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}
