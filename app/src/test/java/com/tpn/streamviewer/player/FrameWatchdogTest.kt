package com.tpn.streamviewer.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameWatchdogTest {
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
