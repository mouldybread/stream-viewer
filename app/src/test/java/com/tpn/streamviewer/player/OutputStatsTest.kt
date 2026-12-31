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

    @Test
    fun closedDecoderCannotRepublishItsOutputOrRelabelAnOldSampleAsNew() {
        val output = Media3Output()
        val old = output.open(0, 0)
        repeat(150) { old.frame(100L + it * 67, it * 66_667L) }
        output.publish(old, 11000, PlaybackMetrics(
            player = PlayerKind.MEDIA3, droppedFrames = 2, width = 640, height = 360, codec = "h264",
            decoder = "old", queueOverflows = 1, bufferedMs = 999, benchTargetMs = 934
        ))
        val before = output.snapshot
        output.close(1)
        val waiting = PlaybackMetrics(player = PlayerKind.MEDIA3, reconnects = 1)
        assertEquals(waiting, output.snapshot)
        output.publish(old, 12000, waiting)
        assertEquals(waiting, output.snapshot)
        val next = output.open(16000, 1)
        assertTrue(next.attemptId > old.attemptId)
        assertEquals(waiting.copy(benchAttempt = next.attemptId), output.snapshot)
        next.frame(16200, 0)
        next.frame(16300, 66_667)
        output.publish(next, 16400, waiting)
        val recovered = output.snapshot
        old.frame(16500, 20_000_000)
        output.publish(old, 16600, waiting)
        assertSame(recovered, output.snapshot)
        assertEquals(next.attemptId, recovered.benchAttempt)
        assertEquals(2L, recovered.totalFrames)
        assertEquals(300L, recovered.firstMotionMs)
        assertEquals(1, recovered.reconnects)
        assertEquals(150L, before.totalFrames)
        assertEquals(old.attemptId, before.benchAttempt)
        assertEquals(0, before.reconnects)
        assertFalse(before.toMap().containsKey("benchAttempt"))
    }
}
