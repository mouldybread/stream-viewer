package com.tpn.streamviewer.player

/** Main thread owns the attempt. A closed decoder can never publish a new snapshot. */
internal class Media3Output {
    var active: OutputStats? = null
        private set
    @Volatile var snapshot = PlaybackMetrics(player = PlayerKind.MEDIA3)
        private set

    fun open(now: Long, reconnects: Int): OutputStats {
        val attempt = OutputStats(now)
        active = attempt
        snapshot = PlaybackMetrics(
            player = PlayerKind.MEDIA3, reconnects = reconnects, benchAttempt = attempt.attemptId
        )
        return attempt
    }

    fun close(reconnects: Int) {
        active = null
        snapshot = PlaybackMetrics(player = PlayerKind.MEDIA3, reconnects = reconnects)
    }

    fun publish(attempt: OutputStats, now: Long, base: PlaybackMetrics) {
        if (active === attempt) snapshot = attempt.sample(now, base)
    }
}
