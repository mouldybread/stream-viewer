package com.tpn.streamviewer.player

/** Debug bench only. The API may acknowledge a switch before the debounced start runs. */
internal object BenchProbe {
    data class Session(val id: Long, val logical: String, val alternate: Boolean)
    @Volatile var session: Session? = null
    @Volatile var foreground = false
    private var generation = 0L

    fun started(request: PlayRequest) {
        session = Session(++generation, request.streamName, request.usingAlternate)
    }
}
