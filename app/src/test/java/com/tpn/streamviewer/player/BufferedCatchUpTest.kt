package com.tpn.streamviewer.player

import org.junit.Assert.*
import org.junit.Test

class BufferedCatchUpTest {
    @Test
    fun fifteenFpsNeverSeeksBeforeFirstSampleOrBeyondBufferedData() {
        assertEquals(134L, BufferedCatchUp.targetMs(133_333, 0, 400))
        assertEquals(200L, BufferedCatchUp.targetMs(200_000, 0, 200))
        assertEquals(267L, BufferedCatchUp.targetMs(266_666, 0, 300))
        for (n in 2..90) {
            val first = n * 1_000_000L / 15
            val bufferedMs = (first + 66_666) / 1000
            val seekUs = BufferedCatchUp.targetMs(first, 0, bufferedMs)!! * 1000
            assertTrue(seekUs in first..bufferedMs * 1000)
            assertTrue(seekUs - first < 1000)
        }
    }

    @Test
    fun skipUnbufferedUnknownAndAlreadyCaughtUpSamples() {
        assertNull(BufferedCatchUp.targetMs(133_333, 0, 133))
        assertNull(BufferedCatchUp.targetMs(133_333, 34, 400))
        assertNull(BufferedCatchUp.targetMs(99_999, 0, 400))
        assertNull(BufferedCatchUp.targetMs(Long.MIN_VALUE + 1, 0, 400))
        assertEquals(100L, BufferedCatchUp.targetMs(100_000, 0, 100))
    }

    @Test
    fun fractionalFirstPictureWaitsForNextBufferedUpdateAndSeeksOnlyOnce() {
        val output = OutputStats(0).apply { frame(100, 933_333) }
        val window = BufferedCatchUp.Window()
        assertNull(window.poll(100, output, 0, 933))
        assertTrue(window.pending)
        assertNull(window.poll(125, output, 25, 933))
        assertEquals(934L, window.poll(150, output, 50, 1000))
        assertFalse(window.pending)
        assertNull(window.poll(175, output, 75, 1066))
        assertEquals(933L, window.initialBufferMs)
        assertEquals(934L, window.target)
        assertEquals(50L, window.seekDelayMs)
    }

    @Test
    fun stopPollingOnTimeoutMotionOrClockCatchUpEvenIfMoreDataArrives() {
        for (cause in listOf("timeout", "motion", "clock")) {
            val output = OutputStats(0).apply { frame(100, 933_333) }
            val window = BufferedCatchUp.Window()
            assertNull(window.poll(100, output, 0, 900))
            if (cause == "motion") output.frame(120, 1_000_000)
            assertNull(window.poll(if (cause == "timeout") 400 else 125, output,
                if (cause == "clock") 840 else 25, 1000))
            assertFalse(window.pending)
            assertNull(window.poll(500, output, 100, 1200))
            assertNull(window.seekDelayMs)
        }
    }
}
