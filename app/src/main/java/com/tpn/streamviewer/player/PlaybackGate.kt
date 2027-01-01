package com.tpn.streamviewer.player

/** Main-thread ownership of the latest intent, including a still-debounced switch. */
internal class PlaybackGate {
    var latest: PlayRequest? = null
        private set
    private var paused = false
    private var blank = false
    val allowed get() = !paused && !blank
    var generation = 0
        private set
    var webGeneration: Int? = null
        private set

    fun request(intent: PlayRequest?) {
        latest = intent
        generation++
        webGeneration = null
    }

    fun pause(value: Boolean) {
        paused = value
        if (value) request(latest)
    }

    fun blank(value: Boolean) {
        blank = value
        if (value) request(latest)
    }

    fun owns(token: Int) = allowed && latest != null && generation == token

    fun openWeb(token: Int) {
        if (owns(token)) webGeneration = token
    }
}
