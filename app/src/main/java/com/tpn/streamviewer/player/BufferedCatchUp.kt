package com.tpn.streamviewer.player

/** A millisecond target just before the first sample makes Media3 send RTSP PAUSE + PLAY. */
internal object BufferedCatchUp {
    private const val MIN_AHEAD_MS = 100L

    private fun ahead(firstUs: Long, currentMs: Long): Long? {
        if (firstUs < 0 || currentMs < 0) return null
        val whole = firstUs / 1000
        if (whole - currentMs < MIN_AHEAD_MS) return null
        // Ceiling, without adding to an arbitrary microsecond timestamp or advancing exact PTS.
        return if (firstUs % 1000 == 0L) whole else whole + 1
    }

    fun targetMs(firstUs: Long, currentMs: Long, bufferedMs: Long): Long? =
        ahead(firstUs, currentMs)?.takeIf { it <= bufferedMs }

    const val POLL_MS = 25L
    private const val LIMIT_MS = 300L

    /** Per decoder. First render can precede the buffered-position update for the next packet. */
    class Window {
        private var started: Long? = null
        private var done = false
        val pending get() = started != null && !done
        var initialBufferMs: Long? = null
            private set
        var target: Long? = null
            private set
        var seekDelayMs: Long? = null
            private set

        fun poll(now: Long, output: OutputStats, currentMs: Long, bufferedMs: Long): Long? {
            if (done) return null
            val elapsed = now - (started ?: now.also {
                started = it
                initialBufferMs = bufferedMs
            })
            val firstUs = output.firstPtsUs
            val candidate = firstUs?.let { ahead(it, currentMs) }
            if (target == null) target = candidate
            if (elapsed >= LIMIT_MS || output.hasMotion || (firstUs != null && candidate == null)) {
                done = true
                return null
            }
            val seek = targetMs(firstUs ?: return null, currentMs, bufferedMs) ?: return null
            done = true
            seekDelayMs = elapsed
            return seek
        }
    }
}
