package com.tpn.streamviewer.player

import org.junit.Assert.*
import org.junit.Test

class OutputStatsTest {
    @Test
    fun `output rate is measured and a seek repeat does not count as motion`() {
        val stats = OutputStats(1000)
        stats.frame(1100, 500)
        stats.frame(1200, 500)
        assertNull(stats.sample(1200, PlaybackMetrics.NONE).firstMotionMs)
        stats.frame(1600, 600)
        val result = stats.sample(3000, PlaybackMetrics.NONE)
        assertEquals(100L, result.firstFrameMs)
        assertEquals(600L, result.firstMotionMs)
        assertEquals(400L, result.maxFrameGapMs)
        assertEquals(3L, result.totalFrames)
        assertEquals(1.5, result.fps!!, 0.001)
        assertEquals(0.0, stats.sample(5000, result).fps!!, 0.001)
    }
}
