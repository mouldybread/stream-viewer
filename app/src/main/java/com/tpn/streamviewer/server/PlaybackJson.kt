package com.tpn.streamviewer.server

import com.tpn.streamviewer.BuildConfig
import com.tpn.streamviewer.player.PlaybackMetrics
import org.json.JSONObject

/** The `playback` object of GET /api/status. A value the player cannot report is JSON null. */
internal object PlaybackJson {
    fun toJson(metrics: PlaybackMetrics): JSONObject {
        val out = JSONObject()
        for ((key, value) in metrics.toMap()) {
            out.put(key, value ?: JSONObject.NULL)
        }
        if (BuildConfig.TV_BENCH) {
            out.put("benchAttempt", metrics.benchAttempt ?: JSONObject.NULL)
            metrics.benchInitialBufferMs?.let { out.put("benchInitialBufferMs", it) }
            metrics.benchTargetMs?.let { out.put("benchTargetMs", it) }
            metrics.benchSeekDelayMs?.let { out.put("benchSeekDelayMs", it) }
            metrics.benchTiming?.forEach { (key, value) -> out.put(key, value) }
        }
        return out
    }
}
