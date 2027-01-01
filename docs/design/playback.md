# Playback

How a camera gets onto the screen, which players exist, and how the app chooses between them.

## Players

| Player | What it does | When it is used |
|---|---|---|
| WebView | Loads the stream page. The page plays WebRTC or MSE from go2rtc's WebSocket in a `<video>` element. | Explicit or final fallback. |
| Live | RTSP/TCP video only, with asynchronous Android MediaCodec output to the same surface. | Default or explicit `live`. Terminal failure or exhausted retries fall back to Media3 for this camera for 30 minutes. |
| Media3 | ExoPlayer reads go2rtc's RTSP output (`rtsp://<go2rtc host>:8554/<stream>`) over TCP and draws on a `SurfaceView`. Audio is off. | Explicit `media3` or fallback from Live. |

Set `player` in the web interface or with `POST /api/settings`. When no valid preference exists, `PlayerSettings` reads `PlayerKind.DEFAULT` (Live) without writing it. Upgrades preserve explicitly saved Media3 and WebView choices. A change applies to the next camera that starts, not to the one on screen.

## Choosing a player

Low-power mode is off by default. One switch covers all cameras. A saved mapping takes priority for compatibility. Otherwise, for `front` the player looks for an existing saved `front_sub`, then `front-sub`. It never probes unsaved names or chains suffixes. A failed alternate falls back to the normal source on the same player before any player penalty. Controls and status keep the original stream name.

For buffer comparisons with a debug APK, launch the same disposable emulator activity with
`--es debug_buffer_profile standard`, `short` or `long` before the next start. These select
min/max/start/rebuffer durations of 500/1500/250/500, 250/750/100/250 and 1000/3000/500/1000 ms.
Repeat the same synthetic camera sequence per profile, recording first motion, maximum gaps,
drops and reconnects. Release builds ignore this extra and always use standard.

`NativePlayback.wants(streamName)` asks `PlayerSelector`:

1. The preferred player is the saved `player`. (A per-camera override is planned.)
2. Start at the selected player in Live (default), Media3, WebView order. Skip any player blocked for this camera in the last 30 minutes.
3. The WebView is never skipped, so every camera always has a player.

One exhausted start sequence of Media3 counts as one failure. A start sequence is 3 failed tries in a row, 5 s and 10 s apart (the shared backoff). A stall of more than 15 s in buffering counts as a failure too, and so does a picture that stops: once Media3 is playing, no new frame for 5 s is a failure (`frozen`), whatever the player state. After a failure the controller plays the same stream again and the selector sends it to the WebView. After 30 minutes the next start of that camera tries Media3 again. Media3 shows the first picture immediately, but resets its retry budget only after three or more distinct frame timestamps spanning at least 5 seconds without a freeze.

## Live RTSP playback

Live is not an ExoPlayer load-control mode. One socket worker negotiates DESCRIBE, SETUP of one
video track and PLAY, skips RTCP, and sends session OPTIONS keepalives. It requires a 90 kHz
AVC/HEVC track with SDP parameter sets and plain interleaved TCP. Audio, authentication,
redirects, UDP, DON fields and interleaved AVC packetization are not supported. Unsupported
input, rejected authentication, malformed SDP and codec errors trigger immediate fallback.
The existing Media3 container SPS parsers provide dimensions, not scheduling or decoding.

Before the first advancing output timestamp, a missing source, socket failure, startup timeout
(12 s) or frozen picture (5 s) falls back immediately. After motion, transient transport loss,
timeouts, freezes and temporary RTSP responses (404, 408, 454, 500, 502, 503, 504) get up to
three Live reconnects after 1, 2 and 4 seconds. The old decoder, socket and input queue are
released before another start. The status overlay covers the frozen picture; old output
metrics are cleared. The first new picture is shown immediately, but only at least three
distinct timestamps spanning five seconds without a freeze replenish the retry budget.
`reconnects` counts all queued retries for the play request, including after a successful
recovery. A stop, new camera, pause or blank cancels queued retries and invalidates stale
callbacks. Exhaustion uses the usual alternate-source and player fallback rules.

RTP sequence numbers wrap at 65536. A marker commits one Annex B access unit assembled from
single NALs, STAP-A/AP or FU-A/FU packets. Gaps, truncated fragments and missing markers cost
the affected unit and dependents until random access. The first usable timestamp becomes zero;
32-bit wrap is unwrapped, and nonpositive or excessive deltas advance by one tick. This is a
live, low-delay path, not a B-frame presentation scheduler. Output is rendered immediately.

The first frame and normally spaced video go straight to the decoder. When a keyframe
arrives at least 120 ms later than its timestamp interval predicts, Live spaces the
following compressed frames by their RTP timestamps instead of releasing a whole burst
at once. A single cancellable main-thread wakeup feeds the next due frame. This cannot
reconstruct a missing frame or eliminate the initial stall. The reserve is capped at
650 ms and drains by 5% of each frame interval after six seconds without another late
keyframe. Discontinuous timestamps and arrival gaps over a second reset the clock.

The input queue normally holds at most eight complete units. While future frames are
scheduled it can hold up to 24, still limited to 4 MiB total and 2 MiB per unit.
A frame expires 500 ms past its deadline or at over 750 ms of total age, whichever
comes first. When four or more units are pending with no frames scheduled for the
future, a new random-access frame replaces that backlog.
At a limit the queue keeps the newest complete keyframe and every subsequent unit if they
still fit all three bounds. Otherwise it drops the backlog and waits for random access.
For depth or byte pressure without a newer queued keyframe, the RTSP reader can wait up
to 12 ms for space before dropping a reference. Poll and close wake it without blocking
the main looper on a condition. Hard limit hits still count as overflows; proactive trims
are counted as drops, not overflows. One coalesced pump uses available codec
input slots. MediaCodec callbacks, surface lifecycle, release and switching run on the main looper;
obsolete attempts cannot reclaim the surface. Stop closes the socket, clears the queue and releases
the codec before another player starts. Queue depth counts access units here, not Media3 packets;
the live drop count includes units discarded before decoding. These are decoder-output metrics,
not proof that a panel presented a frame or that hardware acceleration was active.

Run `MEDIAMTX_BIN=/path/to/mediamtx bash scripts/ci/live-jvm.sh` with FFmpeg (libx264 and libx265).
This optional test generates both streams on loopback TCP port 18554, reassembles 30 frames per
codec, and feeds them to FFmpeg for independent decode. No emulator or device is used.

## Layers on the screen

`activity_main.xml` stacks the WebView, a `SurfaceView` for Media3, the status overlay and the text views. Exactly one of the WebView and the `SurfaceView` is visible.

- Starting Media3 loads an empty page into the WebView (this closes the stream page's WebSocket and cancels its timers), hides the WebView and shows the `SurfaceView`.
- A switch from one Media3 camera to another keeps the last frame on the `SurfaceView` until the new camera draws its first frame; the black status overlay is not shown. It covers the screen only when Media3 starts from the WebView, or when the new camera backs off or fails, so a frozen frame never passes for live video.
- Media3 counts a camera as playing at its first rendered frame (`onRenderedFirstFrame`), not at `STATE_READY`.
- The RTSP clock starts at 0, but the first decodable keyframe can arrive one keyframe interval later. When that frame is at least 100 ms ahead, Media3 seeks once to the first buffered whole millisecond at or after it. For example 133333 µs rounds to 134 ms, not 133 ms: rounding down can land before the sample queue and force a network PAUSE/PLAY. An exact 200000 µs stays at 200 ms. If the buffered position still reports 133 ms, recheck every 25 ms for up to 300 ms. Never seek past the reported buffer. Cancel on motion, a lead below 100 ms, timeout, or closing the attempt. Confirm reader continuity separately at the fixture. The patched RTSP module also handles sequence wrap and buffered seeking. See `third_party/media3-exoplayer-rtsp/README.md`.
- Stopping Media3 hides the `SurfaceView` and shows the WebView. `PlaybackStopper`, the launch-intent path and the WebView play path all do this through `PlayerController.cancelPendingWork()` or `NativePlayback.stop()`.
- A burn-in blank is a blank page in the WebView. `BurnInController` stops Media3 first so the blank is what shows; the restore plays the stream again.
- Pause and burn-in blank independently block playback. Both cancel delayed starts, watchdogs and tour timers, invalidate the WebView generation, and release the decoder. The last requested camera (including a debounced switch) starts when both blocks lift. Stop clears it. An active tour resumes with a full dwell interval.

## The stream page

The page is three assets: `stream.html` (a shell with `{{STREAM_CSS}}`, `{{STREAM_JS}}` and `{{CONFIG_JSON}}`), `player/stream.css` and `player/stream.js`. `StreamPage` fills the shell in one pass. The stream address, name and protocol are a JSON block that the script parses (every `<` is escaped), not text pasted into code.

`stream.js` has no browser-only code at load time, so the Node tests (`app/src/test/web/stream.test.js`) run it with fakes for the video element, WebSocket, RTCPeerConnection, MediaSource and timers.

### One state machine

States: `idle`, `connecting`, `playing`, `backoff`, `stopped`. The page reports each change to the app (`onStreamState`).

- Every failure goes through one function. It tears the connection and the video element down, moves to `backoff`, and schedules one retry after 5, 10, 20, 40 and then 80 seconds. A picture resets the delay.
- Every timer is registered by name in one place. Starting clears the connection timers, and `window.stopStream()` clears all of them, so a stale timer cannot restart a stopped stream.
- Every callback checks a generation number, so events from a closed socket or an earlier attempt do nothing.
- A start waits 300 ms so the previous decoder is released first.
- No picture for 10 s while playing, or 30 s without a first picture, is a failure.

### WebRTC and MSE

The page tries WebRTC first unless the camera's protocol is `mse`. These end WebRTC and start MSE on the same WebSocket, with `srcObject` cleared before the MSE source is set: no connection in 10 s, ICE failed, ICE disconnected for 3 s, two decode errors with no picture between them, or more than 30 percent of frames dropped over 10 s. The camera then starts on MSE for 30 minutes. When the protocol is `webrtc` these go to the backoff instead.

The SDP offer keeps Constrained Baseline H.264 (`profile-level-id` starting `42e0`) and removes the other H.264 payloads, including their `rtcp-fb` and RTX lines, but only when the offer has a baseline payload. The MSE request lists the first supported H.264 profile and H.265 when the device decodes it. There is no audio codec in it.

### Watchdog

Only progress counts, not a track, a `playing` event or an initial time sample. WebRTC uses non-dropped frames when available, otherwise forward media time. Its 10 s deadline remains armed until motion. Automatic mode also switches to MSE on later stalls, while forced WebRTC retries WebRTC. Android samples the page's progress counter rather than counting MSE catch-up seeks as motion. Each page and in-place switch tags bridge calls with its request generation.

`StreamHealthMonitor` stays as the last resort. While the page says it is connecting or backing off, the watchdog waits, for up to 3 minutes, so the two do not tear down the same stream. After that, or when the page reports nothing, the watchdog reloads the page with its own backoff (5, 10, 20, 40, 80 s).

## Status

`GET /api/status` has `player` and `lowPower` (the saved settings) and `playback` (what the screen is doing):

- Media3 ticks sample actual output count and rate, largest inter-output gap, first frame and motion times, decoder name, buffered duration and the source's TCP packet count, unread bytes and oldest age. See `API.md` for the fields. A native-to-native switch never loads an empty page. The receive queue fails closed on overflow rather than splicing a partial frame into the stream.
- Closing Media3 clears the complete attempt snapshot before releasing the decoder. During backoff only the player and request-level reconnect count remain. A new decoder starts with fresh timing, drop and queue counters.
- While the WebView plays, the page reports `droppedFrames`, `totalFrames`, `fps`, `width`, `height`, `codec`, `transport` (`webrtc` or `mse`), `liveEdgeLagMs` (MSE only) and `reconnects`, when they change and at least every few seconds. A value the page cannot measure is `null`. Until the first report after a start, only `player` is set.
- While nothing plays, every value is `null` and `reconnects` is 0.

The server thread reads a snapshot. Media3's snapshot is refreshed every 2 seconds on the main thread, and the page's numbers are stored when the page sends them. The server never calls a player directly.

## Timing logs

The logcat tag `SV-PERF` has one line per playback event, for measurements on a device (`adb logcat -v monotonic -s SV-PERF:I`). Each line has `ev`, the monotonic time `t` in ms, the `switch` number and `sinceInput` (ms since the play request). Events: `input`, `execute`, `released`, `prepare`, `ready`, `firstFrame`, `overlayShown`, `overlayHidden`, `failure`, `rebufferStart` and `rebufferEnd` (with `durationMs`), `dropped` (as Media3 reports them), `frame` for the first 8 frames of a session (`ptsMs`, `gapMs`) and `frameGap` for any later gap of more than 150 ms between two frames sent to the surface. Nothing else runs per frame.

## What is not done

- A per-camera `player` setting.
- An RTSP port setting. The port is 8554, go2rtc's default.
- Telling the stream page to retry instead of reloading it when the watchdog steps in, and a fallback from MSE back to WebRTC.
- Going back to the released Media3 RTSP artifact. It waits for a Media3 release with the sequence wrap-around fix (androidx/media#3621) and the in-buffer seek fix; `third_party/media3-exoplayer-rtsp/README.md` has the check and the steps.
- Tuning of the Media3 buffers. The values in `Media3Player` (0.5 s minimum, 1.5 s maximum) come from reasoning, not measurement.
