package com.tpn.streamviewer.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * Starts the service, and so the web server and ESPHome API, after a reboot or an update of this app.
 * Android does not restart an updated app's service on its own, and from Android 12 it refuses a
 * foreground service start from the background; both broadcasts are exempt, so the start is allowed.
 * It does not open the screen: Android 10 and later do not let an app open an Activity from the background.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (!startsService(intent?.action)) return
        try {
            ContextCompat.startForegroundService(context, Intent(context, StreamViewerService::class.java))
        } catch (e: Exception) {
            Log.e("BootReceiver", "Could not start the service after ${intent?.action}", e)
        }
    }

    companion object {
        fun startsService(action: String?): Boolean =
            action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED
    }
}
