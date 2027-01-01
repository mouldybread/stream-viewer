package com.tpn.streamviewer.player.live

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.NalUnitUtil
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.util.Base64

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
    fun hevcTimestampAndPacketSequenceBothWrapInALargePicture() {
        val frame = ByteArray(60_000) { 42 }
        repeat(24) { slice ->
            val fu = when (slice) {
                0 -> 0x93
                23 -> 0x53
                else -> 19
            }
            val packet = rtp(65530 + slice, 0xfffffff0, slice == 23, 98, 1, fu) + frame
            val unit = hevc.accept(packet, slice.toLong())
            if (slice != 23) assertNull(unit) else {
                assertTrue(unit!!.key)
                assertEquals(6 + 24 * frame.size, unit.data.size)
            }
        }
        assertEquals(100_000L, hevc.accept(rtp(18, 8984, true, 2, 1, 5), 100)!!.ptsUs)
        assertEquals(0L, hevc.dropped)
    }

    @Test
    fun oversizedFragmentedUnitInvalidatesDependentPicturesButNotNextKeyframe() {
        val payload = ByteArray(60_000)
        repeat(36) { slice ->
            val fu = if (slice == 0) 0x85 else if (slice == 35) 0x45 else 5
            assertNull(avc.accept(rtp(slice, 0, slice == 35, 0x7c, fu) + payload, 0))
        }
        assertNull(avc.accept(rtp(36, 50, true, 0x41, 1), 1))
        val key = avc.accept(rtp(37, 100, true, 0x65, 2), 2)!!
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 0x65, 2), key.data)
        assertEquals(2L, avc.dropped)
    }

    @Test
    fun reorderedAndDiscontinuousPtsFollowTheLowDelayPolicyNotBFrameScheduling() {
        val clock = VideoClock()
        val normalized = listOf(0L, 12000L, 6000L, 6000L, 18000L, 2_000_000L, 2_006_000L)
            .map(clock::normalize)
        assertTrue(normalized.zipWithNext().all { (a, b) -> b > a })
        for (index in listOf(2, 3, 5)) {
            assertTrue(normalized[index] - normalized[index - 1] in 11L..12L)
        }
        assertTrue(normalized[6] - normalized[5] in 66666L..66667L)
    }

    @OptIn(UnstableApi::class)
    @Test
    fun newSpsAndPpsInTheNextRandomAccessPictureReachTheDecoderUnchanged() {
        // Generated from solid colour, x264 baseline, 15 fps. Cropped sizes are not multiples of 16.
        val configs = listOf("Z0LADNoFBn58BEAAAAMAQAAAB6PFCqg=", "Z0LAFtoCgL/lwEQAAAMABAAAAwB6PFi6gA==")
        val pps = Base64.getDecoder().decode("aM4PyA==")
        configs.forEachIndexed { i, encoded ->
            val sps = Base64.getDecoder().decode(encoded)
            val time = i * 90000L
            assertNull(avc.accept(rtp(i * 3, time, false) + sps, time))
            assertNull(avc.accept(rtp(i * 3 + 1, time, false) + pps, time))
            val unit = avc.accept(rtp(i * 3 + 2, time, true, 0x65, 1), time)!!
            val start = RtpAssembler.START_CODE
            assertArrayEquals(start + sps + start + pps + start + byteArrayOf(0x65, 1), unit.data)
            val size = NalUnitUtil.parseSpsNalUnit(unit.data, 4, sps.size + 4)
            assertEquals(320 * (i + 1), size.width)
            assertEquals(180 * (i + 1), size.height)
        }
    }

    @Test
    fun recoveringKeyReplacesAFullQueueAndAClosedQueueCannotBeReused() {
        val queue = LiveQueue()
        repeat(LiveQueue.MAX_DEPTH) {
            assertTrue(queue.offer(AccessUnit(byteArrayOf(1), 0, it == 0, 10)))
        }
        val key = AccessUnit(byteArrayOf(2), 1, true, 20)
        assertTrue(queue.offer(key))
        assertEquals(LiveQueue.MAX_DEPTH.toLong(), queue.stats(20).dropped)
        assertSame(key, queue.poll(20))
        assertNull(queue.poll(20))
        queue.close()
        queue.close()
        assertFalse(queue.offer(key))
        assertNull(queue.poll(30))
        assertTrue(LiveQueue().offer(key))
    }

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
