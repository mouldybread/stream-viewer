package com.tpn.streamviewer.player

/** A millisecond target just before the first sample makes Media3 send RTSP PAUSE + PLAY. */
internal object BufferedCatchUp {
    private const val MIN_AHEAD_MS = 100L

    fun targetMs(firstUs: Long, currentMs: Long, bufferedMs: Long): Long? {
        if (firstUs < 0 || currentMs < 0) return null
        val whole = firstUs / 1000
        if (whole - currentMs < MIN_AHEAD_MS) return null
        // Ceiling, without adding to an arbitrary microsecond timestamp or advancing exact PTS.
        val target = if (firstUs % 1000 == 0L) whole else whole + 1
        return target.takeIf { it <= bufferedMs }
    }
}
