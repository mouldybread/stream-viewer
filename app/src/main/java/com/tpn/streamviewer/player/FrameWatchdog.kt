package com.tpn.streamviewer.player

/**
 * Detects a picture that stopped while Media3 is playing. The buffering stall check cannot see
 * it: a player stuck after its first frame may never change state again.
 */
internal object FrameWatchdog {
    const val FROZEN_MS = 5_000L

    fun isFrozen(phase: PlayerPhase, lastFrameAtMs: Long, nowMs: Long): Boolean =
        phase == PlayerPhase.PLAYING && lastFrameAtMs != 0L && nowMs - lastFrameAtMs > FROZEN_MS
}

/** One instance per attempt. A single frame (even if the catch-up seek repeats it) isn't motion. */
internal class MotionWindow {
    private var since = 0L
    private var last = 0L
    private var count = 0
    private var pts = Long.MIN_VALUE

    @Volatile
    var stable = false
        private set

    fun frame(now: Long, ptsUs: Long) {
        if (stable || ptsUs == pts) return
        pts = ptsUs
        if (count == 0 || now - last > FrameWatchdog.FROZEN_MS) {
            since = now
            count = 0
        }
        last = now
        stable = ++count >= 3 && now - since >= 5_000
    }
}
