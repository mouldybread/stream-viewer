package com.tpn.streamviewer.player.live

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.NalUnitUtil
import com.tpn.streamviewer.BuildConfig
import com.tpn.streamviewer.player.FrameWatchdog
import com.tpn.streamviewer.player.OutputStats
import com.tpn.streamviewer.player.PerfLog
import com.tpn.streamviewer.player.PlayRequest
import com.tpn.streamviewer.player.PlaybackMetrics
import com.tpn.streamviewer.player.PlayerKind
import com.tpn.streamviewer.player.PlayerPhase
import com.tpn.streamviewer.player.RtspUrl
import com.tpn.streamviewer.player.StreamPlayer
import com.tpn.streamviewer.player.StreamPlayerListener
import java.io.IOException
import java.nio.ByteBuffer
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean

/**
 * No player timeline, audio or seeks. Only the RTSP worker assembles packets. Codec callbacks,
 * surface changes, stop and fallback share the main looper, so release precedes the next owner.
 */
@OptIn(UnstableApi::class)
internal class LivePlayer(private val view: SurfaceView) : StreamPlayer, SurfaceHolder.Callback {
    override val kind = PlayerKind.LIVE
    override var listener: StreamPlayerListener? = null
    private val main = Handler(Looper.getMainLooper())
    private val recovery = LiveRecovery(
        post = { task, delay -> main.postDelayed(task, delay) },
        remove = { main.removeCallbacks(it) }
    )
    private var current: Attempt? = null
    @Volatile private var snapshot = PlaybackMetrics(player = kind)

    override fun metrics() = snapshot

    override fun start(request: PlayRequest) {
        stop()
        val url = RtspUrl.build(request.go2rtcUrl, request.sourceName)
        if (url == null) {
            listener?.onPhase(kind, PlayerPhase.FAILED)
            return
        }
        view.holder.addCallback(this)
        open(url)
    }

    private fun open(url: String) {
        val attempt = Attempt(url)
        current = attempt
        listener?.onPhase(kind, PlayerPhase.CONNECTING)
        main.postDelayed(attempt.tick, TICK_MS)
        if (view.holder.surface.isValid) attempt.connect()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        current?.connect()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        val attempt = current ?: return
        attempt.dispose()
        // A pause/stop before this message runs invalidates it. Never keep a dead surface.
        main.post { attempt.fail("surface") }
    }

    override fun stop() {
        // There is deliberately no current attempt while a retry is pending.
        val old = current
        current = null
        recovery.cancel()
        view.holder.removeCallback(this)
        old?.dispose()
        snapshot = recovery.waiting()
    }

    override fun release() = stop()

    private inner class Attempt(private val url: String) {
        private val started = SystemClock.elapsedRealtime()
        private val session = LiveRtsp(url)
        private val timing = if (BuildConfig.TV_BENCH) LiveTiming() else null
        private val queue = LiveQueue(timing)
        private val output = OutputStats(started)
        private val pumpPending = AtomicBoolean()
        private var wakeAt = Long.MAX_VALUE
        private val wake = Runnable {
            wakeAt = Long.MAX_VALUE
            guarded { pump() }
        }
        private val inputs = ArrayDeque<Int>()
        private var decoder: MediaCodec? = null
        private var width = 0
        private var height = 0
        private var codec: VideoCodec? = null
        private var assembler: RtpAssembler? = null
        private var connected = false
        private var disposed = false

        val tick = object : Runnable {
            override fun run() {
                if (current !== this@Attempt || disposed) return
                val now = SystemClock.elapsedRealtime()
                refresh(now)
                if (output.lastFrameMs == 0L && now - started > START_LIMIT_MS) {
                    fail("startup", temporary = true)
                } else if (FrameWatchdog.isFrozen(PlayerPhase.PLAYING, output.lastFrameMs, now)) {
                    fail("frozen", temporary = true)
                } else main.postDelayed(this, TICK_MS)
            }
        }

        fun connect() {
            if (connected || disposed) return
            connected = true
            PerfLog.event("prepare", "player=live")
            Thread({
                try {
                    lateinit var reader: RtpAssembler
                    session.receive({ track ->
                        reader = RtpAssembler(track.codec, track.payload)
                        val format = createFormat(track)
                        main.post {
                            guarded {
                                assembler = reader
                                codec = track.codec
                                configure(format)
                            }
                        }
                    }, { packet ->
                        val now = SystemClock.elapsedRealtime()
                        timing?.packet(now)
                        val unit = reader.accept(packet, now)
                        if (unit != null) timing?.unit(now)
                        // Coalesce wakeups: a slow decoder must not produce a growing Handler queue.
                        if (unit != null && queue.offer(unit, fromReader = true) && pumpPending.compareAndSet(false, true)) {
                            val posted = if (timing != null) SystemClock.elapsedRealtime() else 0L
                            main.post {
                                timing?.dispatch(posted, SystemClock.elapsedRealtime())
                                pumpPending.set(false)
                                guarded { pump() }
                            }
                        }
                    })
                } catch (e: Exception) {
                    val temporary = e is IOException
                    if (!session.closed) main.post { fail("rtsp", temporary) }
                } finally {
                    session.close()
                }
            }, "LiveRTSP").start()
        }

        private fun guarded(action: () -> Unit) {
            if (current !== this || disposed) return
            try {
                action()
            } catch (e: Exception) {
                fail("decoder")
            }
        }

        private fun configure(format: MediaFormat) {
            val surface = view.holder.surface
            check(surface.isValid && decoder == null)
            width = format.getInteger(MediaFormat.KEY_WIDTH)
            height = format.getInteger(MediaFormat.KEY_HEIGHT)
            val device = MediaCodec.createDecoderByType(requireNotNull(codec).mime)
            decoder = device
            device.setCallback(callbacks, main)
            device.configure(format, surface, null, 0)
            device.start()
        }

        private val callbacks = object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = guarded {
                timing?.input(SystemClock.elapsedRealtime())
                inputs.addLast(index)
                pump()
            }

            override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) = guarded {
                timing?.output(SystemClock.elapsedRealtime())
                check(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0)
                val render = info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                codec.releaseOutputBuffer(index, render)
                if (render) {
                    val now = SystemClock.elapsedRealtime()
                    val gap = if (output.lastFrameMs == 0L) 0 else now - output.lastFrameMs
                    val count = output.frame(now, info.presentationTimeUs)
                    if (count == 1L) {
                        PerfLog.event("firstFrame", "player=live")
                        refresh(now)
                        listener?.onPhase(kind, PlayerPhase.PLAYING)
                    }
                    if (count <= 8 || gap > 150) {
                        PerfLog.event(if (count <= 8) "frame" else "frameGap",
                            "n=$count ptsMs=${info.presentationTimeUs / 1000} gapMs=$gap")
                    }
                }
            }

            override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) = guarded {
                width = format.getInteger(MediaFormat.KEY_WIDTH)
                height = format.getInteger(MediaFormat.KEY_HEIGHT)
            }

            override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
                if (!disposed) fail("codec")
            }
        }

        private fun pump() {
            val device = decoder ?: return
            while (inputs.isNotEmpty()) {
                val now = SystemClock.elapsedRealtime()
                val unit = queue.poll(now)
                if (unit == null) {
                    val delay = queue.delayMs(now) ?: break
                    if (now + delay < wakeAt) {
                        main.removeCallbacks(wake)
                        wakeAt = now + delay
                        main.postDelayed(wake, delay)
                    }
                    break
                }
                val index = inputs.removeFirst()
                val buffer = requireNotNull(device.getInputBuffer(index))
                buffer.clear()
                buffer.put(unit.data)
                device.queueInputBuffer(index, 0, unit.data.size, unit.ptsUs,
                    if (unit.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            }
            if (timing != null && inputs.isEmpty()) {
                val now = SystemClock.elapsedRealtime()
                if (queue.stats(now).depth > 0) timing.waiting(now)
            }
        }

        private fun refresh(now: Long) {
            val depth = queue.stats(now)
            snapshot = output.sample(now, PlaybackMetrics(
                player = kind, codec = codec?.label, transport = "rtp-tcp",
                width = width.takeIf { it > 0 }, height = height.takeIf { it > 0 },
                droppedFrames = depth.dropped + (assembler?.dropped ?: 0L),
                decoder = decoder?.name, queueBytes = depth.bytes, queueDepth = depth.depth,
                queueAgeMs = depth.ageMs, queueOverflows = depth.overflows, reconnects = recovery.reconnects,
                benchTiming = timing?.sample(now)
            ))
        }

        fun fail(reason: String, temporary: Boolean = false) {
            if (current !== this) return
            PerfLog.event("failure", "player=live reason=$reason")
            if (!disposed && recovery.schedule(temporary, output) { open(url) }) {
                current = null
                snapshot = recovery.waiting()
                dispose()
                listener?.onPhase(kind, PlayerPhase.BACKOFF)
                return
            }
            stop()
            listener?.onPhase(kind, PlayerPhase.FAILED)
        }

        fun dispose() {
            if (disposed) return
            disposed = true
            main.removeCallbacks(tick)
            main.removeCallbacks(wake)
            queue.close()
            session.close()
            inputs.clear()
            val device = decoder ?: return
            decoder = null
            runCatching { device.release() }
            PerfLog.event("released", "player=live")
        }
    }

    companion object {
        private const val START_LIMIT_MS = 12_000L
        private const val TICK_MS = 2_000L

        /** Reuse the existing Media3 container parsers only for SPS dimensions. */
        private fun createFormat(track: VideoTrack): MediaFormat {
            val params = track.parameters
            val hevc = track.codec == VideoCodec.HEVC
            val sps = params[if (hevc) 1 else 0]
            val (width, height) = if (hevc) {
                NalUnitUtil.parseH265SpsNalUnit(sps, 4, sps.size, null).let { it.width to it.height }
            } else {
                NalUnitUtil.parseSpsNalUnit(sps, 4, sps.size).let { it.width to it.height }
            }
            require(width in 1..8192 && height in 1..8192)
            return MediaFormat.createVideoFormat(track.codec.mime, width, height).apply {
                if (hevc) {
                    setByteBuffer("csd-0", ByteBuffer.wrap(params[0] + params[1] + params[2]))
                } else {
                    setByteBuffer("csd-0", ByteBuffer.wrap(params[0]))
                    setByteBuffer("csd-1", ByteBuffer.wrap(params[1]))
                }
            }
        }
    }
}
