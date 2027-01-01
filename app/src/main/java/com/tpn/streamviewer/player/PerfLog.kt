package com.tpn.streamviewer.player

import android.os.SystemClock
import android.util.Log
import com.tpn.streamviewer.BuildConfig

/**
 * Timing lines for playback measurements, under the logcat tag `SV-PERF`. Each line has the
 * monotonic time `t` and, after a switch, `sinceInput` (ms since the play request). Main thread,
 * except [event], which any thread may call.
 */
object PerfLog {
    private const val TAG = "SV-PERF"
    @Volatile private var inputAt = 0L
    @Volatile private var switchId = 0

    /** A play request: starts a new switch measurement. */
    fun input(stream: String, detail: String = "") {
        inputAt = SystemClock.elapsedRealtime()
        switchId++
        event("input", "stream=$stream $detail".trim())
    }

    fun event(name: String, detail: String = "") {
        if (BuildConfig.TV_BENCH) return
        val now = SystemClock.elapsedRealtime()
        val since = if (inputAt != 0L) " sinceInput=${now - inputAt}" else ""
        Log.i(TAG, "ev=$name t=$now switch=$switchId$since $detail".trim())
    }
}
