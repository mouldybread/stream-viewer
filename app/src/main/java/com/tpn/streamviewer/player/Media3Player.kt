package com.tpn.streamviewer.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Log as MediaLog
import com.tpn.streamviewer.BuildConfig
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.rtsp.RtpBacklog
import com.tpn.streamviewer.supervisor.Backoff

/**
 * Shows a camera with Media3 (ExoPlayer) over RTSP from go2rtc, on a [SurfaceView]. Audio is off.
 *
 * A failed start or a dropped stream is retried with the shared backoff (5, 10, 20 s). After
 * [MAX_START_FAILURES] failures in a row the player reports [PlayerPhase.FAILED] and stops, so the
 * owner can fall back to another player. Only sustained motion resets the count.
 *
 * All methods run on the main thread. [metrics] may be called from any thread: it returns a
 * snapshot that is refreshed on the main thread.
 */
@OptIn(UnstableApi::class)
internal class Media3Player(
    private val context: Context,
    private val surface: SurfaceView,
    private val rtspPort: () -> Int = { RtspUrl.DEFAULT_PORT },
    private val profile: () -> BufferProfile = { BufferProfile.STANDARD }
) : StreamPlayer {
    override val kind: PlayerKind = PlayerKind.MEDIA3
    override var listener: StreamPlayerListener? = null

    private val tag = "Media3Player"
    private val main = Handler(Looper.getMainLooper())
    private val backoff = Backoff()

    private var exo: ExoPlayer? = null
    private var request: PlayRequest? = null
    private var phase = PlayerPhase.IDLE
    private var failures = 0
    private var output = OutputStats(0L)
    private var backlog = RtpBacklog()
    private var overflows = 0
    private var decoder: String? = null
    private var reconnects = 0
    private var droppedFrames = 0L
    private var bufferingSince = 0L
    private var rebufferSince = 0L
    private var retryTask: Runnable? = null

    // Frame timing for SV-PERF, written on the playback thread only.
    private var lastReleaseNs = 0L

    // The first frame's timestamp, from the playback thread, for the catch-up seek (main thread).
    @Volatile
    private var firstFramePtsUs = C.TIME_UNSET
    private var catchUpDone = false
    private var catchUpSeeking = false

    @Volatile
    private var snapshot = PlaybackMetrics(player = PlayerKind.MEDIA3)

    private val tick = object : Runnable {
        override fun run() {
            val attempt = output
            refreshMetrics()
            val since = bufferingSince
            if (since != 0L && SystemClock.elapsedRealtime() - since > STALL_MS && exo != null) {
                handleFailure("stalled")
            } else if (FrameWatchdog.isFrozen(phase, output.lastFrameMs, SystemClock.elapsedRealtime()) && exo != null) {
                handleFailure("frozen")
            }
            if (output === attempt && request != null && phase != PlayerPhase.FAILED) main.postDelayed(this, TICK_MS)
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_READY -> onReady()
                Player.STATE_BUFFERING -> {
                    val now = SystemClock.elapsedRealtime()
                    if (bufferingSince == 0L) bufferingSince = now
                    if (phase == PlayerPhase.PLAYING && rebufferSince == 0L && !catchUpSeeking) {
                        rebufferSince = now
                        PerfLog.event("rebufferStart", "stream=${request?.streamName}")
                    }
                }
                Player.STATE_ENDED -> handleFailure("stream ended")
                else -> Unit
            }
        }

        override fun onRenderedFirstFrame() {
            PerfLog.event("firstFrame", "stream=${request?.streamName}")
            onPicture()
            catchUp()
        }

        override fun onPlayerError(error: PlaybackException) {
            handleFailure(error.errorCodeName)
        }
    }

    private val analytics = object : AnalyticsListener {
        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long
        ) {
            decoder = decoderName
        }

        override fun onDroppedVideoFrames(
            eventTime: AnalyticsListener.EventTime,
            droppedFrames: Int,
            elapsedMs: Long
        ) {
            this@Media3Player.droppedFrames += droppedFrames.toLong()
            PerfLog.event("dropped", "count=$droppedFrames elapsedMs=$elapsedMs total=${this@Media3Player.droppedFrames}")
        }
    }

    override fun start(request: PlayRequest) {
        if (BuildConfig.TV_BENCH) MediaLog.setLogLevel(MediaLog.LOG_LEVEL_OFF)
        stop()
        this.request = request
        main.postDelayed(tick, TICK_MS)
        open()
    }

    override fun stop() {
        retryTask?.let { main.removeCallbacks(it) }
        retryTask = null
        main.removeCallbacks(tick)
        closePlayer()
        request = null
        phase = PlayerPhase.IDLE
        failures = 0
        reconnects = 0
        overflows = 0
        droppedFrames = 0L
        bufferingSince = 0L
        rebufferSince = 0L
        backoff.reset()
        snapshot = PlaybackMetrics(player = PlayerKind.MEDIA3)
    }

    override fun release() {
        stop()
    }

    override fun metrics(): PlaybackMetrics = snapshot

    private fun open() {
        val current = request ?: return
        val url = RtspUrl.build(current.go2rtcUrl, current.sourceName, rtspPort())
        if (url == null) {
            if (!BuildConfig.TV_BENCH) Log.e(tag, "No RTSP address for ${current.streamName}")
            setPhase(PlayerPhase.FAILED)
            return
        }

        closePlayer()
        setPhase(PlayerPhase.CONNECTING)
        bufferingSince = SystemClock.elapsedRealtime()
        val attempt = OutputStats(bufferingSince)
        output = attempt
        backlog = RtpBacklog()
        decoder = null
        droppedFrames = 0
        rebufferSince = 0L
        val buffers = profile()
        PerfLog.event("prepare", "stream=${current.streamName} profile=$buffers")

        // Small buffers keep the picture close to live; the values are tuned from measurements.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(buffers.minMs, buffers.maxMs, buffers.startMs, buffers.rebufferMs)
            .build()
        val player = ExoPlayer.Builder(context).setLoadControl(loadControl).build()
        player.setVideoSurfaceView(surface)
        player.volume = 0f
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
            .build()
        player.addListener(playerListener)
        player.addAnalyticsListener(analytics)
        lastReleaseNs = 0L
        firstFramePtsUs = C.TIME_UNSET
        catchUpDone = false
        catchUpSeeking = false
        // Called on the playback thread for every frame sent to the surface. Logs the first frames
        // of a session and any gap between frames above FRAME_GAP_LOG_MS; nothing else per frame.
        player.setVideoFrameMetadataListener { presentationTimeUs, releaseTimeNs, _, _ ->
            val n = attempt.frame(SystemClock.elapsedRealtime(), presentationTimeUs)
            if (n == 1L) firstFramePtsUs = presentationTimeUs
            val gapMs = if (lastReleaseNs != 0L) (releaseTimeNs - lastReleaseNs) / 1_000_000 else 0L
            lastReleaseNs = releaseTimeNs
            if (n <= FIRST_FRAMES_LOGGED) {
                PerfLog.event("frame", "n=$n ptsMs=${presentationTimeUs / 1000} gapMs=$gapMs")
            } else if (gapMs > FRAME_GAP_LOG_MS) {
                PerfLog.event("frameGap", "n=$n ptsMs=${presentationTimeUs / 1000} gapMs=$gapMs")
            }
        }

        val source = RtspMediaSource.Factory()
            .setRtpBacklog(backlog)
            .setForceUseRtpTcp(true)
            .setTimeoutMs(RTSP_TIMEOUT_MS)
            .createMediaSource(MediaItem.fromUri(url))
        player.setMediaSource(source)
        player.prepare()
        player.playWhenReady = true
        exo = player
    }

    private fun closePlayer() {
        val player = exo ?: return
        exo = null
        player.removeListener(playerListener)
        player.removeAnalyticsListener(analytics)
        overflows += backlog.snapshot().overflows
        backlog.close()
        player.clearVideoSurfaceView(surface)
        player.release()
        PerfLog.event("released")
    }

    /**
     * READY means the player has data, not that a frame is on the screen. Before the first
     * frame the stall clock keeps running, so a player that never draws still counts as stalled.
     */
    private fun onReady() {
        PerfLog.event("ready", "stream=${request?.streamName}")
        catchUpSeeking = false
        if (phase != PlayerPhase.PLAYING) return
        bufferingSince = 0L
        if (rebufferSince != 0L) {
            PerfLog.event("rebufferEnd", "durationMs=${SystemClock.elapsedRealtime() - rebufferSince}")
            rebufferSince = 0L
        }
        refreshMetrics()
    }

    /**
     * The RTSP clock starts at 0 when the session starts, but the first frame that can be decoded
     * is the next keyframe, some time later. Left alone, that frame stays frozen until the clock
     * reaches it, and the camera then plays that much behind live. Seeking to the frame's own
     * time once moves the clock there; the frame is already buffered, so no RTSP request is sent.
     */
    private fun catchUp() {
        if (catchUpDone) return
        catchUpDone = true
        val player = exo ?: return
        val targetMs = firstFramePtsUs.takeIf { it != C.TIME_UNSET }?.div(1000) ?: return
        val behindMs = targetMs - player.currentPosition
        if (behindMs < CATCH_UP_MIN_MS) return
        PerfLog.event("catchUp", "fromMs=${player.currentPosition} toMs=$targetMs")
        catchUpSeeking = true
        player.seekTo(targetMs)
    }

    /** The first frame of this session is on the surface. */
    private fun onPicture() {
        bufferingSince = 0L
        if (phase != PlayerPhase.PLAYING) {
            setPhase(PlayerPhase.PLAYING)
        }
        refreshMetrics()
    }

    private fun handleFailure(reason: String) {
        Log.w(tag, "Media3 failure: $reason")
        PerfLog.event("failure", "reason=$reason")
        closePlayer()
        bufferingSince = 0L
        if (output.window.stable) {
            failures = 0
            backoff.reset()
        }
        failures++
        reconnects++
        if (request?.usingAlternate == true || failures >= MAX_START_FAILURES) {
            refreshMetrics()
            setPhase(PlayerPhase.FAILED)
            return
        }
        setPhase(PlayerPhase.BACKOFF)
        val task = Runnable {
            retryTask = null
            open()
        }
        retryTask = task
        main.postDelayed(task, backoff.nextDelayMs())
    }

    private fun setPhase(next: PlayerPhase) {
        phase = next
        listener?.onPhase(kind, next)
    }

    private fun refreshMetrics() {
        val player = exo
        val format = player?.videoFormat
        val offset = player?.currentLiveOffset
        val queue = backlog.snapshot()
        val metrics = PlaybackMetrics(
            player = PlayerKind.MEDIA3,
            droppedFrames = droppedFrames,
            decoder = decoder,
            bufferedMs = player?.totalBufferedDuration,
            queueDepth = queue.packets,
            queueBytes = queue.bytes,
            queueAgeMs = queue.ageMs,
            queueOverflows = overflows + queue.overflows,
            width = format?.width?.takeIf { it > 0 },
            height = format?.height?.takeIf { it > 0 },
            codec = codecName(format?.sampleMimeType),
            transport = "rtp-tcp",
            liveEdgeLagMs = offset?.takeIf { it != C.TIME_UNSET },
            reconnects = reconnects
        )
        snapshot = output.sample(SystemClock.elapsedRealtime(), metrics)
    }

    private fun codecName(mime: String?): String? = when (mime) {
        null -> null
        MimeTypes.VIDEO_H264 -> "h264"
        MimeTypes.VIDEO_H265 -> "h265"
        else -> mime
    }

    companion object {
        const val MAX_START_FAILURES = 3
        private const val RTSP_TIMEOUT_MS = 5_000L
        private const val CATCH_UP_MIN_MS = 100L
        private const val STALL_MS = 15_000L
        private const val TICK_MS = 2_000L
        private const val FIRST_FRAMES_LOGGED = 8
        private const val FRAME_GAP_LOG_MS = 150L
    }
}
