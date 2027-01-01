package com.tpn.streamviewer.player

import com.tpn.streamviewer.security.CameraInput

/** Playback state that MainActivity kept in private fields, shared by the player classes. */
class PlayerState {
    internal val gate = PlaybackGate()
    internal var profile = BufferProfile.STANDARD
    var currentGo2rtcUrl: String = ""
    var currentStreamName: String = ""
    var currentProtocol: String = CameraInput.DEFAULT_PROTOCOL
    var pendingPlayRequest = false
    var lastStreamActivity = 0L
    var lastErrorRecoveryTime = 0L

    /** The latest metrics the current stream page sent, published on the main thread. */
    @Volatile
    var webMetrics: PlaybackMetrics = PlaybackMetrics.NONE

    /**
     * When the stream page last said it was connecting or backing off, or 0 while it plays. The
     * page retries by itself, so the app's watchdog leaves it alone for a while (see
     * [StreamHealthMonitor]).
     */
    @Volatile
    var pageRecoveringSince = 0L
}
