package com.tpn.streamviewer.player.live

/** One bench decoder attempt. Interval peaks reset at the existing watchdog sample. */
internal class LiveTiming {
    private var packetAt = -1L
    private var inputAt = -1L
    private var outputAt = -1L
    private var waitingAt = -1L
    private var burstAt = -1L
    private var burst = 0L
    private var packetGap = 0L
    private var inputGap = 0L
    private var outputGap = 0L
    private var mainDelay = 0L
    private var inputWait = 0L
    private var peakBurst = 0L
    private var lastDepth = 0L
    private var lastAge = 0L
    private var lastBytes = 0L
    private var limit = 0L
    private var trims = 0L
    private var readerWait = 0L

    @Synchronized fun trim() { trims++ }
    @Synchronized fun readerWait(ms: Long) { readerWait = maxOf(readerWait, ms) }

    @Synchronized fun packet(now: Long) {
        if (packetAt >= 0) packetGap = maxOf(packetGap, now - packetAt)
        packetAt = now
    }

    @Synchronized fun unit(now: Long) {
        if (burstAt < 0 || now - burstAt >= 100) {
            burstAt = now
            burst = 0
        }
        peakBurst = maxOf(peakBurst, ++burst)
    }

    @Synchronized fun dispatch(posted: Long, now: Long) {
        mainDelay = maxOf(mainDelay, now - posted)
    }

    @Synchronized fun waiting(now: Long) {
        if (waitingAt < 0) waitingAt = now
    }

    @Synchronized fun input(now: Long) {
        if (inputAt >= 0) inputGap = maxOf(inputGap, now - inputAt)
        inputAt = now
        if (waitingAt >= 0) inputWait = maxOf(inputWait, now - waitingAt)
        waitingAt = -1
    }

    @Synchronized fun output(now: Long) {
        if (outputAt >= 0) outputGap = maxOf(outputGap, now - outputAt)
        outputAt = now
    }

    @Synchronized fun overflow(depth: Int, age: Long, bytes: Int, incoming: Int, depthLimit: Int, expired: Boolean) {
        lastDepth = depth.toLong()
        lastAge = age
        lastBytes = bytes.toLong() + incoming
        limit = (if (depth >= depthLimit && incoming > 0) 1L else 0L) or
            (if (lastBytes > LiveQueue.MAX_BYTES) 2L else 0L) or
            (if (expired) 4L else 0L)
    }

    @Synchronized fun sample(now: Long): Map<String, Long> {
        val result = mapOf(
            "benchKeyTrims" to trims, "benchReaderWaitMs" to readerWait,
            "benchSampleMs" to now, "benchPacketGapMs" to packetGap,
            "benchUnits100Ms" to peakBurst, "benchMainDelayMs" to mainDelay,
            "benchInputGapMs" to inputGap, "benchOutputGapMs" to outputGap,
            "benchInputWaitMs" to maxOf(inputWait, if (waitingAt < 0) 0L else now - waitingAt),
            "benchOverflowMask" to limit, "benchOverflowDepth" to lastDepth,
            "benchOverflowAgeMs" to lastAge, "benchOfferedBytes" to lastBytes
        )
        packetGap = 0; inputGap = 0; outputGap = 0
        mainDelay = 0; inputWait = 0; peakBurst = 0; readerWait = 0
        return result
    }
}
