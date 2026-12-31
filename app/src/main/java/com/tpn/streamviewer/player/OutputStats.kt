package com.tpn.streamviewer.player

import java.util.concurrent.atomic.AtomicLong

/** One decoder attempt. The decoder thread writes, existing watchdog ticks sample the rate. */
internal class OutputStats(private val startedMs: Long) {
    val attemptId = generation.incrementAndGet()
    private var count = 0L
    private var sampleAt = startedMs
    private var sampleCount = 0L
    private var rate: Double? = null
    private var first: Long? = null
    private var motion: Long? = null
    val hasMotion: Boolean
        @Synchronized get() = motion != null
    private var firstPts = 0L
    val firstPtsUs: Long?
        @Synchronized get() = firstPts.takeIf { count > 0 }
    private var maxGap: Long? = null
    val window = MotionWindow()
    @Volatile var lastFrameMs = 0L
        private set

    @Synchronized
    fun frame(now: Long, ptsUs: Long): Long {
        if (count == 0L) {
            first = now - startedMs
            firstPts = ptsUs
        } else {
            if (motion == null && ptsUs > firstPts) motion = now - startedMs
            maxGap = maxOf(maxGap ?: 0, now - lastFrameMs)
        }
        lastFrameMs = now
        window.frame(now, ptsUs)
        return ++count
    }

    @Synchronized
    fun sample(now: Long, base: PlaybackMetrics): PlaybackMetrics {
        if (now - sampleAt >= 1_000L) {
            rate = 1000.0 * (count - sampleCount) / (now - sampleAt)
            sampleAt = now
            sampleCount = count
        }
        return base.copy(
            benchAttempt = attemptId, totalFrames = count, fps = rate, firstFrameMs = first,
            firstMotionMs = motion, maxFrameGapMs = maxGap
        )
    }

    private companion object {
        val generation = AtomicLong()
    }
}
