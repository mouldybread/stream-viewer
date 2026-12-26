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
