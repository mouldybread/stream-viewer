package com.tpn.streamviewer.player.live

/**
 * Per-attempt, monotonic receive clock. A late keyframe followed by a burst must not
 * turn into a sprint through the whole group of pictures. Keep the first frame
 * immediate and use the next PTS intervals to spread the burst, not a fixed preroll.
 */
internal class FramePacer {
    private var previousPtsUs = -1L
    private var previousArrival = 0L
    private var dueUs = 0L
    private var lastLateKey = -1L

    fun deadline(frame: AccessUnit): Long {
        val now = frame.atMs
        val deltaUs = frame.ptsUs - previousPtsUs
        val elapsed = now - previousArrival
        val continuous = previousPtsUs >= 0 && deltaUs in 5_000L..200_000L && elapsed in 0L..1_000L
        previousPtsUs = frame.ptsUs
        previousArrival = now
        if (!continuous) {
            lastLateKey = -1
        } else if (frame.key && elapsed * 1000 - deltaUs >= 120_000L) {
            lastLateKey = now
        }
        val nowUs = now * 1000
        if (lastLateKey < 0) {
            dueUs = nowUs
            return now
        }
        // Once the periodic stalls stop, drain at up to 5% above the source rate.
        val drain = if (now - lastLateKey > 6_000) deltaUs / 20 else 0L
        dueUs = (dueUs + deltaUs - drain).coerceIn(nowUs, nowUs + MAX_LEAD_MS * 1000)
        if (drain > 0 && dueUs == nowUs) lastLateKey = -1
        return dueUs / 1000
    }

    companion object {
        const val MAX_LEAD_MS = 650L
    }
}
