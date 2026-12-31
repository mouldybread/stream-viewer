package com.tpn.streamviewer.player.live

import com.tpn.streamviewer.player.OutputStats
import com.tpn.streamviewer.player.PlaybackMetrics
import com.tpn.streamviewer.player.PlayerKind
import com.tpn.streamviewer.supervisor.Backoff

/** Main looper only. The budget belongs to one play request, not an individual socket. */
internal class LiveRecovery(
    private val post: (Runnable, Long) -> Unit,
    private val remove: (Runnable) -> Unit
) {
    private val delays = listOf(1_000L, 2_000L, 4_000L)
    private val backoff = Backoff(delays)
    private var pending: Runnable? = null
    var reconnects = 0
        private set

    /** Initial 404s and one-picture starts must still reach the normal fallback immediately. */
    fun schedule(temporary: Boolean, output: OutputStats, open: () -> Unit): Boolean {
        if (!temporary || pending != null || (reconnects == 0 && !output.hasMotion)) return false
        if (output.window.stable) backoff.reset()
        if (backoff.attempts >= delays.size) return false
        val task = object : Runnable {
            override fun run() {
                if (pending !== this) return
                pending = null
                open()
            }
        }
        pending = task
        reconnects++
        post(task, backoff.nextDelayMs())
        return true
    }

    // In backoff/connecting there is no current decoder output, not even the previous first frame.
    fun waiting() = PlaybackMetrics(player = PlayerKind.LIVE, reconnects = reconnects)

    fun cancel() {
        val old = pending
        pending = null
        if (old != null) remove(old)
        backoff.reset()
        reconnects = 0
    }
}
