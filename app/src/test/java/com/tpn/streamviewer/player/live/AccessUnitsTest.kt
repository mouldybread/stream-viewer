package com.tpn.streamviewer.player.live

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

internal fun rtp(seq: Int, timestamp: Long, marker: Boolean, vararg payload: Int): ByteArray =
    ByteBuffer.allocate(12 + payload.size).apply {
        put(0x80.toByte())
        put((if (marker) 0xe0 else 0x60).toByte())
        putShort(seq.toShort())
        putInt(timestamp.toInt())
        putInt(123)
        payload.forEach { put(it.toByte()) }
    }.array()

class AccessUnitsTest {
    private val avc = RtpAssembler(VideoCodec.AVC, 96)
    private val hevc = RtpAssembler(VideoCodec.HEVC, 96)

    @Test
    fun fragmentedAvcCrossesSequenceAndTimestampWrap() {
        assertNull(avc.accept(rtp(65535, 0xfffffff0, false, 0x7c, 0x85, 1), 20))
        val frame = avc.accept(rtp(0, 0xfffffff0, true, 0x7c, 0x45, 2), 23)!!
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 0x65, 1, 2), frame.data)
        assertTrue(frame.key)
        assertEquals(0L, frame.ptsUs)
        val second = avc.accept(rtp(1, 8984, true, 0x41, 9), 123)!!
        assertEquals(100_000L, second.ptsUs)
        assertFalse(second.key)
    }

    @Test
    fun missingSliceDiscardsDependentsUntilTheNextRandomAccessUnit() {
        assertNotNull(avc.accept(rtp(0, 50, true, 0x65, 1), 0))
        assertNull(avc.accept(rtp(1, 100, false, 0x7c, 0x81, 1), 1))
        assertNull(avc.accept(rtp(3, 100, true, 0x7c, 0x41, 2), 2))
        assertNull(avc.accept(rtp(4, 200, true, 0x41, 9), 3))
        assertTrue(avc.accept(rtp(5, 300, true, 0x65, 9), 4)!!.key)
        assertEquals(2L, avc.dropped)
    }

    @Test
    fun incompleteKeyAndDependentBeforeFirstKeyAreNeverSent() {
        assertNull(avc.accept(rtp(1, 100, true, 0x41, 3), 0))
        assertNull(avc.accept(rtp(2, 200, true, 0x7c, 0x85, 1), 1))
        assertNull(avc.accept(rtp(3, 300, true, 0x7c, 0x45, 2), 2))
        assertNull(avc.accept(rtp(4, 400, false, 0x65, 1), 3))
        assertNull(avc.accept(rtp(5, 500, true, 0x41, 1), 4))
        assertNotNull(avc.accept(rtp(6, 600, true, 0x65, 9), 5))
    }

    @Test
    fun hevcFuReconstitutesBothHeaderBytes() {
        assertNull(hevc.accept(rtp(1, 1, false, 98, 1, 0x93, 7), 1))
        val frame = hevc.accept(rtp(2, 1, true, 98, 1, 0x53, 8), 2)!!
        assertTrue(frame.key)
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 38, 1, 7, 8), frame.data)
    }

    @Test
    fun aggregationBoundsAndAnnexBStartCodes() {
        val frame = avc.accept(rtp(1, 0, true, 24, 0, 2, 7, 1, 0, 2, 0x65, 2), 0)!!
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 7, 1, 0, 0, 0, 1, 0x65, 2), frame.data)
        assertTrue(hevc.accept(rtp(1, 0, true, 96, 1, 0, 3, 42, 1, 2), 0)!!.key)
        assertThrows(IllegalArgumentException::class.java) {
            avc.accept(rtp(2, 90, true, 24, 0, 255, 1), 10)
        }
    }

    @Test
    fun clockIsMonotonicAcrossDiscontinuities() {
        val clock = VideoClock()
        assertEquals(0L, clock.normalize(9000))
        assertEquals(100_000L, clock.normalize(18000))
        val third = clock.normalize(17900)
        assertTrue(third in 100001..100020)
        assertTrue(clock.normalize(3_000_000) in third + 1..third + 20)
    }

    @Test
    fun backlogEvictionByDepthAgeOrBytesRequiresAnotherKeyAndCloseIsTerminal() {
        val queue = LiveQueue()
        fun frame(key: Boolean, size: Int = 1, time: Long = 0) = AccessUnit(ByteArray(size), 0, key, time)
        repeat(LiveQueue.MAX_DEPTH) { assertTrue(queue.offer(frame(it == 0))) }
        assertFalse(queue.offer(frame(false)))
        assertNull(queue.poll(0))
        assertTrue(queue.offer(frame(true, LiveQueue.MAX_BYTES)))
        assertFalse(queue.offer(frame(false)))
        assertTrue(queue.offer(frame(true)))
        assertNull(queue.poll(LiveQueue.MAX_AGE_MS + 1))
        assertEquals(3, queue.stats(510).overflows)
        assertFalse(queue.offer(frame(false)))
        assertTrue(queue.offer(frame(true, time = 600)))
        assertEquals(15L, queue.stats(615).ageMs)
        queue.close()
        assertFalse(queue.offer(frame(true)))
        assertEquals(0, queue.stats(700).bytes)
    }
}
