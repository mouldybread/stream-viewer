package com.tpn.streamviewer.player.live

import com.tpn.streamviewer.player.PlaybackMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LiveTimingTest {
    @Test fun separateDeliveryDispatchAndDecoderWait() {
        val t = LiveTiming()
        t.packet(0); t.packet(700)
        t.unit(700); t.unit(705); t.unit(713)
        t.dispatch(700, 722)
        t.input(600); t.waiting(722); t.waiting(730); t.input(900)
        t.output(601); t.output(945)
        val s = t.sample(1000)
        assertEquals(700L, s.getValue("benchPacketGapMs"))
        assertEquals(3L, s.getValue("benchUnits100Ms"))
        assertEquals(22L, s.getValue("benchMainDelayMs"))
        assertEquals(178L, s.getValue("benchInputWaitMs"))
        assertEquals(300L, s.getValue("benchInputGapMs"))
        assertEquals(344L, s.getValue("benchOutputGapMs"))
        assertFalse(PlaybackMetrics(benchTiming = s).toMap().keys.any { it.startsWith("bench") })
        assertEquals(0L, t.sample(1001).getValue("benchPacketGapMs"))
    }

    @Test fun recordBeforeClearingQueue() {
        val t = LiveTiming()
        val q = LiveQueue(t)
        repeat(9) { q.offer(AccessUnit(byteArrayOf(0), 0, it == 0 || it == 8, it.toLong())) }
        val s = t.sample(9)
        assertEquals(1L, s.getValue("benchOverflowMask"))
        assertEquals(8L, s.getValue("benchOverflowDepth"))
        assertEquals(9L, s.getValue("benchOfferedBytes"))
        q.poll(510)
        assertEquals(4L, t.sample(510).getValue("benchOverflowMask"))
        assertEquals(502L, t.sample(511).getValue("benchOverflowAgeMs"))
        q.offer(AccessUnit(ByteArray(LiveQueue.MAX_BYTES + 1), 0, true, 520))
        assertEquals(2L, t.sample(521).getValue("benchOverflowMask"))
    }
}
