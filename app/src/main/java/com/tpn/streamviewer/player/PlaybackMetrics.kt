package com.tpn.streamviewer.player

/**
 * What a player can say about the picture it shows. A value the player cannot measure is null,
 * never a guess. [toMap] is the shape of the `playback` object in `GET /api/status`.
 */
data class PlaybackMetrics(
    val player: PlayerKind? = null,
    val droppedFrames: Long? = null,
    val totalFrames: Long? = null,
    val fps: Double? = null,
    val width: Int? = null,
    val height: Int? = null,
    val codec: String? = null,
    val transport: String? = null,
    val liveEdgeLagMs: Long? = null,
    val decoder: String? = null,
    val firstFrameMs: Long? = null,
    val firstMotionMs: Long? = null,
    val maxFrameGapMs: Long? = null,
    val bufferedMs: Long? = null,
    val queueBytes: Int? = null,
    val queueDepth: Int? = null,
    val queueAgeMs: Long? = null,
    val queueOverflows: Int? = null,
    val reconnects: Int = 0,
    // Tied to this immutable sample, not read from a separate mutable owner. Never in toMap().
    internal val benchAttempt: Long? = null,
    internal val benchInitialBufferMs: Long? = null,
    internal val benchTargetMs: Long? = null,
    internal val benchSeekDelayMs: Long? = null,
    internal val benchTiming: Map<String, Long>? = null
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "player" to player?.id,
        "droppedFrames" to droppedFrames,
        "totalFrames" to totalFrames,
        "fps" to fps,
        "width" to width,
        "height" to height,
        "codec" to codec,
        "transport" to transport,
        "liveEdgeLagMs" to liveEdgeLagMs,
        "decoder" to decoder,
        "firstFrameMs" to firstFrameMs,
        "firstMotionMs" to firstMotionMs,
        "maxFrameGapMs" to maxFrameGapMs,
        "bufferedMs" to bufferedMs,
        "queueBytes" to queueBytes,
        "queueDepth" to queueDepth,
        "queueAgeMs" to queueAgeMs,
        "queueOverflows" to queueOverflows,
        "reconnects" to reconnects
    )

    companion object {
        val NONE = PlaybackMetrics()
    }
}
