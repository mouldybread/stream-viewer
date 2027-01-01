package com.tpn.streamviewer.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameWatchdogTest {
    @Test
    fun `three first-picture freezes never earn a reset`() {
        repeat(3) {
            val motion = MotionWindow()
            motion.frame(100, 0)
            motion.frame(5100, 0)
            assertFalse(motion.stable)
        }
    }

    @Test
    fun `progress must span five seconds within one uninterrupted attempt`() {
        val motion = MotionWindow()
        motion.frame(100, 1)
        motion.frame(5200, 2)
        motion.frame(9000, 3)
        assertFalse(motion.stable)
        motion.frame(10200, 4)
        assertTrue(motion.stable)
    }

    @Test
    fun `no frame for more than 5 s while playing is frozen`() {
        assertTrue(FrameWatchdog.isFrozen(PlayerPhase.PLAYING, 1_000L, 6_001L))
    }

    @Test
    fun `a frame within 5 s is not frozen`() {
        assertFalse(FrameWatchdog.isFrozen(PlayerPhase.PLAYING, 1_000L, 6_000L))
    }

    @Test
    fun `before the first frame the buffering stall check is in charge`() {
        assertFalse(FrameWatchdog.isFrozen(PlayerPhase.PLAYING, 0L, 60_000L))
        assertFalse(FrameWatchdog.isFrozen(PlayerPhase.CONNECTING, 1_000L, 60_000L))
    }
}
