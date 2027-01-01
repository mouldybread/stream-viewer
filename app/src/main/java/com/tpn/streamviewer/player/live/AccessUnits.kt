package com.tpn.streamviewer.player.live

import java.io.ByteArrayOutputStream
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal enum class VideoCodec(val mime: String, val label: String) {
    AVC("video/avc", "h264"), HEVC("video/hevc", "h265")
}

internal data class AccessUnit(
    val data: ByteArray, val ptsUs: Long, val key: Boolean, val atMs: Long,
    val dueMs: Long = atMs
)

/** Unsigned RTP timestamps at 90 kHz. A new epoch or backwards jump cannot schedule a long wait. */
internal class VideoClock {
    private var previous: Long? = null
    private var ticks = 0L

    fun normalize(timestamp: Long): Long {
        val last = previous
        previous = timestamp
        if (last != null) {
            val delta = (timestamp - last).toInt()
            ticks += if (delta in 1..900_000) delta else 1
        }
        return ticks * 1_000_000L / 90_000L
    }
}

/** A complete video access unit or nothing. The interleaved TCP stream is already ordered. */
internal class RtpAssembler(private val codec: VideoCodec, private val payload: Int) {
    private val clock = VideoClock()
    private val bytes = ByteArrayOutputStream()
    private var expected = -1
    private var ssrc: Long? = null
    private var timestamp = -1L
    private var fragment = -1
    private var damaged = false
    private var key = false
    private var picture = false
    private var needKey = true
    @Volatile var dropped = 0L
        private set

    private fun ByteArray.u(i: Int) = this[i].toInt() and 255
    private fun ByteArray.u16(i: Int) = u(i) * 256 + u(i + 1)
    private fun ByteArray.u32(i: Int) = u16(i) * 65536L + u16(i + 2)

    fun accept(p: ByteArray, nowMs: Long): AccessUnit? {
        require(p.size >= 12 && p.u(0) ushr 6 == 2)
        if (p.u(1) and 127 != payload) return null
        val source = p.u32(8)
        require(ssrc == null || ssrc == source)
        ssrc = source
        var start = 12 + (p.u(0) and 15) * 4
        if (p.u(0) and 16 != 0) {
            require(start + 4 <= p.size)
            start += 4 + 4 * p.u16(start + 2)
        }
        val padding = if (p.u(0) and 32 != 0) p.u(p.lastIndex).also { require(it > 0) } else 0
        val end = p.size - padding
        require(start < end)
        val seq = p.u16(2)
        val time = p.u32(4)
        if (time != timestamp) {
            if (timestamp != -1L) {
                dropped++
                needKey = true
            }
            reset(time)
        }
        // A sequence gap can have removed the first slice even when this timestamp is new.
        if (expected != -1 && expected != seq) damaged = true
        expected = (seq + 1) and 65535
        if (!damaged) {
            if (bytes.size() + p.size + 4 > MAX_UNIT) damaged = true
            else unpack(p, start, end)
        }
        if (p.u(1) and 128 == 0) return null
        val result = when {
            damaged || fragment >= 0 -> {
                dropped++
                needKey = true
                null
            }
            !picture -> null
            needKey && !key -> {
                dropped++
                null
            }
            else -> {
                needKey = false
                AccessUnit(bytes.toByteArray(), clock.normalize(time), key, nowMs)
            }
        }
        reset(-1)
        return result
    }

    private fun reset(time: Long) {
        bytes.reset()
        timestamp = time
        fragment = -1
        key = false
        damaged = false
        picture = false
    }

    private val hevc get() = codec == VideoCodec.HEVC
    private val header get() = if (hevc) 2 else 1

    private fun type(p: ByteArray, at: Int) =
        if (hevc) (p.u(at) ushr 1) and 63 else p.u(at) and 31

    private fun beginNal(t: Int) {
        require(if (hevc) t in 0..47 else t in 1..23)
        key = key || if (hevc) t in 16..21 else t == 5
        picture = picture || if (hevc) t <= 31 else t in 1..5
        bytes.write(START_CODE)
    }

    private fun unpack(p: ByteArray, at: Int, end: Int) {
        require(end - at > header && p.u(at) and 128 == 0)
        when (val kind = type(p, at)) {
            if (hevc) 48 else 24 -> { // AP / STAP-A, without interleaving or DON fields
                require(fragment < 0)
                var i = at + header
                while (i < end) {
                    require(i + 2 <= end)
                    val length = p.u16(i)
                    i += 2
                    require(length > header && i + length <= end)
                    require(bytes.size() + length + 4 <= MAX_UNIT)
                    beginNal(type(p, i))
                    bytes.write(p, i, length)
                    i += length
                }
            }
            if (hevc) 49 else 28 -> { // FU / FU-A
                val fu = p.u(at + header)
                val start = fu and 128 != 0
                val finish = fu and 64 != 0
                val t = fu and (if (hevc) 63 else 31)
                val dataAt = at + header + 1
                require(dataAt < end && !(start && finish))
                if (start && fragment < 0) {
                    fragment = t
                    beginNal(t)
                    if (hevc) {
                        bytes.write((p.u(at) and 129) or (t shl 1))
                        bytes.write(p.u(at + 1))
                    } else {
                        bytes.write((p.u(at) and 224) or t)
                    }
                } else if (start || fragment != t) {
                    damaged = true
                    return
                }
                bytes.write(p, dataAt, end - dataAt)
                if (finish) fragment = -1
            }
            else -> {
                require(fragment < 0)
                beginNal(kind)
                bytes.write(p, at, end - at)
            }
        }
    }

    companion object {
        private const val MAX_UNIT = 2 * 1024 * 1024
        val START_CODE = byteArrayOf(0, 0, 0, 1)
    }
}

/** Only complete, recent units can reach MediaCodec. A lost reference invalidates all dependents. */
internal class LiveQueue(private val timing: LiveTiming? = null) {
    private val lock = ReentrantLock()
    private val space = lock.newCondition()
    private var waiting = false
    private val units = ArrayDeque<AccessUnit>()
    private val pacer = FramePacer()
    private var bytes = 0
    private var needKey = true
    private var closed = false
    private var dropped = 0L
    private var overflows = 0

    data class Stats(val depth: Int, val bytes: Int, val ageMs: Long, val dropped: Long, val overflows: Int)

    /** Only the RTSP reader can wait. Never block the callback thread or wait on a keyframe. */
    fun offer(unit: AccessUnit, fromReader: Boolean = false): Boolean = lock.withLock {
        if (closed) return false
        var now = unit.atMs
        // A fresh random-access point supersedes a burst already waiting for the decoder.
        if (unit.key && unit.data.size <= MAX_BYTES && units.size >= MAX_DEPTH / 2 && !scheduled(now) &&
            !exceeds(now, unit.data.size)) {
            discardPrefix(units.size)
            timing?.trim()
        }
        if (fromReader && !unit.key && exceeds(now, unit.data.size) && !expired(now) &&
            unit.data.size <= MAX_BYTES && !hasNewerKey()) {
            val start = System.nanoTime()
            var left = TimeUnit.MILLISECONDS.toNanos(READER_WAIT_MS)
            waiting = true
            try {
                while (!closed && left > 0 && exceeds(now, unit.data.size)) {
                    left = space.awaitNanos(left)
                    now = unit.atMs + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
                }
            } finally {
                waiting = false
            }
            if (closed) return false
            timing?.readerWait(now - unit.atMs)
        }
        if (exceeds(now, unit.data.size)) {
            recover(now, unit.data.size, unit.key)
        }
        if ((needKey && !unit.key) || unit.data.size > MAX_BYTES) {
            dropped++
            return false
        }
        needKey = false
        val due = pacer.deadline(unit)
        units.addLast(if (due == unit.atMs) unit else unit.copy(dueMs = due))
        bytes += unit.data.size
        return true
    }

    fun poll(now: Long): AccessUnit? = lock.withLock {
        if (expired(now)) recover(now, 0, false)
        if ((units.peekFirst()?.dueMs ?: now) > now) return null
        if (waiting) space.signal()
        val unit = units.pollFirst() ?: return null
        bytes -= unit.data.size
        return unit
    }

    fun delayMs(now: Long): Long? = lock.withLock {
        units.peekFirst()?.let { (it.dueMs - now).coerceAtLeast(0) }
    }

    fun stats(now: Long) = lock.withLock { Stats(units.size, bytes, age(now), dropped, overflows) }

    fun close() = lock.withLock {
        closed = true
        units.clear()
        bytes = 0
        space.signalAll()
    }

    private fun age(now: Long) = units.peekFirst()?.let { (now - it.atMs).coerceAtLeast(0) } ?: 0L
    private fun scheduled(now: Long) = (units.peekLast()?.dueMs ?: now) > now
    private fun expired(now: Long): Boolean {
        val first = units.peekFirst() ?: return false
        return now - first.dueMs > MAX_AGE_MS || age(now) > FramePacer.MAX_LEAD_MS + 100
    }

    private fun depthLimit(now: Long) = if (scheduled(now)) MAX_PACED_DEPTH else MAX_DEPTH

    private fun exceeds(now: Long, incoming: Int): Boolean {
        // Future frames are an intentional jitter reserve, not decoder backpressure.
        return (incoming > 0 && units.size >= depthLimit(now)) ||
            bytes.toLong() + incoming > MAX_BYTES || expired(now)
    }

    private fun hasNewerKey() = units.size > 1 && units.indexOfLast { it.key } > 0

    private fun discardPrefix(count: Int) {
        repeat(count) { bytes -= units.removeFirst().data.size }
        dropped += count
    }

    private fun recover(now: Long, incoming: Int, incomingKey: Boolean) {
        timing?.overflow(units.size, age(now), bytes, incoming, depthLimit(now), expired(now))
        overflows++
        // Keep the newest complete decodable suffix, never splice across a missing reference.
        if (!incomingKey) {
            val cut = units.indexOfLast { it.key }
            if (cut > 0) {
                discardPrefix(cut)
                if (!exceeds(now, incoming)) {
                    timing?.trim()
                    return
                }
            }
        }
        discardPrefix(units.size)
        if (incomingKey && incoming <= MAX_BYTES) timing?.trim()
        needKey = true
    }

    companion object {
        private const val READER_WAIT_MS = 12L
        const val MAX_DEPTH = 8
        const val MAX_PACED_DEPTH = 24
        const val MAX_BYTES = 4 * 1024 * 1024
        const val MAX_AGE_MS = 500L
    }
}
