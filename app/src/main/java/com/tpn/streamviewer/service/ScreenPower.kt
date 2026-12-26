package com.tpn.streamviewer.service

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.os.PowerManager
import android.util.Log
import com.tpn.streamviewer.esphome.ScreenControl

/**
 * Turns the screen off with DevicePolicyManager.lockNow() and on with a wake lock. Off needs the
 * device admin to be active once: adb shell dpm set-active-admin com.tpn.streamviewer/.service.ScreenAdminReceiver
 * Until then [available] is false and Home Assistant gets no Screen power switch.
 */
class ScreenPower(context: Context) : ScreenControl {
    private val tag = "ScreenPower"
    private val appContext = context.applicationContext
    private val admin = ComponentName(appContext, ScreenAdminReceiver::class.java)

    override fun available(): Boolean = try {
        appContext.getSystemService(DevicePolicyManager::class.java)?.isAdminActive(admin) ?: false
    } catch (e: Exception) {
        false
    }

    override fun isOn(): Boolean = try {
        appContext.getSystemService(PowerManager::class.java)?.isInteractive ?: true
    } catch (e: Exception) {
        true
    }

    override fun set(on: Boolean) {
        if (on) wake() else sleep()
    }

    private fun sleep() {
        val dpm = appContext.getSystemService(DevicePolicyManager::class.java)
        if (dpm == null || !dpm.isAdminActive(admin)) {
            Log.w(tag, "Screen off refused: the device admin is not active")
            return
        }
        try {
            dpm.lockNow()
        } catch (e: SecurityException) {
            Log.w(tag, "Screen off failed", e)
        }
    }

    @Suppress("DEPRECATION")
    private fun wake() {
        val pm = appContext.getSystemService(PowerManager::class.java) ?: return
        try {
            val lock = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "streamviewer:screen"
            )
            lock.acquire(5000L)
        } catch (e: Exception) {
            Log.w(tag, "Screen on failed", e)
        }
    }
}
