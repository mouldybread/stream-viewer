package com.tpn.streamviewer.player.live

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

class BurstRecoveryTest {
    private fun frame(i: Int, key: Boolean = i % 15 == 0, ms: Long = i * 2L, size: Int = 1) =
        AccessUnit(ByteArray(size), i * 1_000_000L / 15, key, ms)

    @Test fun burstOf45FramesIn90msSkipsToKeysWithoutSplicing() {
        val timing = LiveTiming()
        val q = LiveQueue(timing)
        val rendered = mutableListOf<Long>()
        repeat(45) { i ->
            assertTrue(q.offer(frame(i), fromReader = true))
            // Simulate a decoder draining ten frames per GOP, with five waiting at each IDR.
            if (i % 15 < 10) rendered += q.poll(i * 2L)!!.ptsUs
            assertTrue(q.stats(i * 2L).depth <= LiveQueue.MAX_DEPTH)
        }
        assertEquals((0..44).filter { it % 15 < 10 }.map { frame(it).ptsUs }, rendered)
        assertEquals(10L, q.stats(90).dropped)
        assertEquals(0, q.stats(90).overflows)
        assertEquals(2L, timing.sample(90).getValue("benchKeyTrims"))
        for (i in 40..44) assertEquals(frame(i).ptsUs, q.poll(90)!!.ptsUs)
        assertNull(q.poll(90))
    }

    @Test fun depthPressureKeepsNewestKeyAndAllDependents() {
        val q = LiveQueue()
        repeat(9) { assertTrue(q.offer(frame(it, it in listOf(0, 1, 3)))) }
        assertEquals(3L, q.stats(18).dropped)
        assertEquals(6, q.stats(18).bytes)
        assertEquals(1, q.stats(18).overflows)
        for (i in 3..8) assertEquals(frame(i).ptsUs, q.poll(18)!!.ptsUs)
        assertNull(q.poll(18))
    }

    @Test fun ageAndByteLimitsRecheckTheRetainedSuffix() {
        val q = LiveQueue()
        q.offer(frame(0, ms = 0))
        q.offer(frame(1, true, 400))
        q.offer(frame(2, false, 420))
        assertEquals(frame(1).ptsUs, q.poll(501)!!.ptsUs)
        assertEquals(frame(2).ptsUs, q.poll(501)!!.ptsUs)
        val half = LiveQueue.MAX_BYTES / 2
        q.offer(frame(3, true, 510, half))
        q.offer(frame(4, true, 511, half))
        assertTrue(q.offer(frame(5, false, 512, half)))
        assertEquals(LiveQueue.MAX_BYTES, q.stats(512).bytes)
        assertFalse(q.offer(frame(6, false, 513)))
        assertEquals(0, q.stats(513).bytes)
        assertFalse(q.offer(frame(7, false, 514)))
        assertTrue(q.offer(frame(8, true, 515)))
    }

    @Test fun readerCannotDeadlockOnAFullQueue() {
        val q = LiveQueue()
        repeat(8) { assertTrue(q.offer(frame(it))) }
        val result = FutureTask { q.offer(frame(8), fromReader = true) }
        Thread(result).start()
        assertFalse(result.get(2, TimeUnit.SECONDS))
        assertNull(q.poll(30))
        assertFalse(q.offer(frame(9)))
        assertTrue(q.offer(frame(15)))
        q.close()
        assertFalse(q.offer(frame(30), fromReader = true))
    }
}
