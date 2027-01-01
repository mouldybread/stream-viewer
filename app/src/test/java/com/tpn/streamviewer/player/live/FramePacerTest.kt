package com.tpn.streamviewer.player.live

import org.junit.Assert.*
import org.junit.Test

class FramePacerTest {
    private fun frame(ms: Long, arrival: Long = ms, key: Boolean = ms % 2000L == 0L) =
        AccessUnit(byteArrayOf(1), ms * 1000, key, arrival)

    @Test fun normalArrivalDoesNotAddLatency() {
        val q = LiveQueue()
        for (i in 0..120) {
            val unit = frame(i * 50L)
            assertTrue(q.offer(unit))
            assertSame(unit, q.poll(unit.atMs))
            assertNull(q.delayMs(unit.atMs))
        }
    }

    @Test fun periodicLateKeyframesDoNotRushThroughTheFollowingPictures() {
        // 20 fps. The IDR arrives 500 ms late with the next ten frames behind it.
        val q = LiveQueue()
        val displayed = mutableListOf<Long>()
        var index = 0
        for (now in 0L..8500L step 5L) {
            while (index <= 160) {
                val pts = index * 50L
                val arrival = if (pts < 2000L) pts else maxOf(pts, pts / 2000 * 2000 + 500)
                if (arrival > now) break
                assertTrue(q.offer(frame(pts, arrival)))
                index++
            }
            while (true) {
                val unit = q.poll(now) ?: break
                assertEquals(displayed.size * 50_000L, unit.ptsUs)
                displayed.add(now)
            }
            if (now == 2500L) assertEquals(50L, q.delayMs(now)!!)
        }
        assertEquals(161, displayed.size)
        assertEquals(0L, displayed.first().toLong())
        assertEquals(2500L, displayed[40].toLong())
        assertTrue(displayed.drop(40).zipWithNext().all { (a, b) -> b - a == 50L })
        assertEquals(0, q.stats(8500).overflows)
        assertEquals(0L, q.stats(8500).dropped)
    }

    @Test fun reserveIsBoundedAndDrainsWhenJitterStops() {
        val pacer = FramePacer()
        pacer.deadline(frame(1950))
        pacer.deadline(frame(2000, 2800))
        var due = 0L
        for (pts in 2050L..25000L step 50L) {
            val arrival = maxOf(pts, 2800L)
            due = pacer.deadline(frame(pts, arrival))
            assertTrue(due - arrival in 0L..650L)
        }
        assertEquals(25000L, due)
    }

    @Test fun lossOrLongSilenceStartsANewClock() {
        val pacer = FramePacer()
        pacer.deadline(frame(1950))
        pacer.deadline(frame(2000, 2400))
        assertEquals(2450L, pacer.deadline(frame(2050, 2400)))
        assertEquals(2500L, pacer.deadline(frame(4000, 2500)))
        assertEquals(5500L, pacer.deadline(frame(4050, 5500)))
        assertEquals(5501L, pacer.deadline(frame(4100, 5501)))
    }

    @Test fun closeDiscardsScheduledFrames() {
        val q = LiveQueue()
        q.offer(frame(0))
        q.poll(0)
        q.offer(frame(50, 450, true))
        q.poll(450)
        q.offer(frame(100, 450))
        assertNull(q.poll(455))
        q.close()
        assertNull(q.delayMs(456))
        assertNull(q.poll(500))
    }
}
