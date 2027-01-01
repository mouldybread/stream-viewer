# Isolated TV playback measurements

Use only with an explicitly authorized TV and the separate **Stream Viewer Bench** debug app.
Build with `bash gradlew -PtvBench=true :app:assembleDebug` and check the manifest package
`com.tpn.streamviewer.bench` before handing the APK to the reviewer. Keep the bench APK
separate: a subsequent normal debug build overwrites the same Gradle output. Normal debug
and release keep their application ID and port. Bench has no boot, admin or watchdog receivers,
no ESPHome listener, and an authenticated HTTP service bound to 127.0.0.1:19090. Its app log
buffer and player detail logs are disabled. Do not collect system or third-party logs; those
are outside the harness's redaction boundary.

## Running

The reviewer installs and removes the APK separately. The harness requires Python 3 on Linux
and platform-tools. It validates a matching explicit serial, debug bench package and bench
health marker before authenticated control. Only a dynamic forward to 19090 is created;
only that forward is removed. No install, device reboot, power or network setting, log clearing,
fixture management or production app commands. Background tests open Android Home then return
to the same bench activity. Cold starts and cleanup force-stop **only** the bench package.

For synthetic playback the reviewer separately runs the loopback fake go2rtc and owns both
`adb -s "$SERIAL" reverse --no-rebind tcp:8554 tcp:8554` and the equivalent for 1984.
Keep those mappings and publishers alive throughout the run. The runner does not alter them.

```sh
mkdir -p build/hardware
python3 -B scripts/ci/tv_bench.py --serial "$SERIAL" --mode smoke --output build/hardware/smoke.jsonl
python3 -B scripts/ci/tv_bench.py --serial "$SERIAL" --mode sweep --config - \
  --output build/hardware/sweep.jsonl < "$PRIVATE_INPUT"
python3 -B scripts/ci/tv_bench.py --serial "$SERIAL" --mode suite --output build/hardware/suite.jsonl
```

For private streams use `--config -` (stdin) or a private file outside the checkout. The JSON
object has `go2rtcUrl` (credential-free HTTP(S) origin, private IP literal), `streams` (array
of distinct stream names) and optional `lowPowerStreamName` for the first stream. The player
uses RTSP TCP 8554. No camera names or URLs in command arguments. The app stores its own
private camera list; remove the bench app after testing. Leave config unset for the synthetic
suite. Use only synthetic inputs for failure injection. A sweep checks each stream for at least
10 seconds of moving output; individual playback failures are recorded and the next stream
is tested, with a failing exit after the sweep. Infrastructure or process loss aborts the run.

Select `--player both` (default, alternating pair order), `live` or `media3`. Single modes:
`smoke`, `sweep`, `cold`, `switch`, `steady`, `tour`, `low-power`, `rapid`, `resume`,
`offline`, `fallback`, `continuous`. Use `--cycles` and `--seconds` for partial diagnostics,
and `--profile standard|short|long` for Media3. Long modes default to 12 hours per player.

## Unattended suite

Run in a supervised terminal with a reliable connection. Only one run may hold the local
`build/hardware/tv-bench.lock`. Create `build/hardware/tv-bench.stop` (or the supplied
`--stop-file`) to stop at the next check. Remove it before restarting. SIGTERM and Ctrl-C
also enter cleanup. A disconnected device may require manual cleanup. Each run needs a
fresh output file; restart selected stages with `--from-step` and `--through-step`.

1. 30 cold starts per player.
2. 50 pairs of warm switches per player (100 changes).
3. 30 minutes steady per player.
4. 30 minutes touring per player, 20 seconds per camera.
5. 15 minutes on the low-power source per player, keeping the main camera identity.
6. 50 bursts of 10 rapid changes per player. Only the final requested source should settle.
7. 50 Home and return cycles per player.
8. 20 loss/recovery cycles per player, selecting a fresh absent source then the healthy one.
9. Live only: 12 hours continuous.
10. Live only: 12 hours touring.

For a four-hour diagnostic instead, use `--mode suite --player live --from-step 9
--through-step 10 --short-endurance`. This runs three hours continuously and
one hour switching every 20 seconds. Overflow tolerance is a separate option.

For a separate recovery-tolerant run, add `--tolerate-overflow` to
`--mode suite --player live --from-step 9`. This does not change the player.
Each isolated overflow is logged. Two subsequent samples must show increasing
frame counts within five seconds on the same session and decoder attempt.
A switch before recovery, multiple overflows in a sample or a second overflow
within 60 seconds (even across cameras) fails the run. Freeze, reconnect and
fallback checks remain strict. Report these results separately from strict runs.

## Separate publisher disconnect experiment

Unlike the absent-source switch, `disconnect` tests an established reader. It is deliberately
outside the suite. It requires Linux with Python pidfd support, a separate instance of
`scripts/ci/fake-go2rtc/fake-go2rtc.sh`, its working directory below `build/hardware/` and
an otherwise idle fixture. The reviewer supplies the usual reverse mappings; the runner
does not change them. Do not use this mode with private inputs.

```sh
python3 -B scripts/ci/tv_bench.py --serial "$SERIAL" --mode disconnect --player media3 \
  --fixture-dir "$FAKE_GO2RTC_DIR" --output build/hardware/disconnect-media3.jsonl
```

Repeat with `--player live` and a new output file. After proving motion, the runner checks
the fresh reader event, directory ownership, loopback config, exact generated FFmpeg
arguments, executable and fixture log descriptor. Only the pinned cam1 publisher receives
SIGTERM. The runner waits for reader closure and restores that publisher in cleanup. It
does not issue another play command. A new reader and rising output on the same logical
camera are required. A recovery on a different player is reported, but fails the same-player
gate. This mode requires bench v5 or newer. Before unplugging, it records the active
`playback.benchAttempt` and `benchSession`. Recovery requires a higher attempt ID, a positive
reconnect count and two rising frame samples on that same new attempt in the original
session. A further retry needs its own baseline even when its frame count is higher.
If interrupted or restoration fails, the reviewer should check the publisher before
continuing. This tests publisher loss, not loss of the ADB transport or Wi-Fi.

After established motion, Live should now report a positive reconnect count on recovery
without switching to Media3. Its bounded delays are 1, 2 and 4 seconds. Use the separate
`fallback` mode to check an initially absent stream still changes players immediately.

## Evidence

With a timing-enabled bench APK, tolerant Live runs emit a numeric `timing` row
for each new observed snapshot (normally every two seconds). Interval peaks:
`benchPacketGapMs` measures time between RTP reads, not wire arrival;
`benchUnits100Ms` counts the busiest 100 ms bucket of assembled frames;
`benchMainDelayMs` measures the wait for a posted pump on the main thread.
`benchInputGapMs` and `benchOutputGapMs` measure time between codec callbacks;
`benchInputWaitMs` measures waiting for an input slot while video is queued.
Callback gaps alone do not prove decoder starvation. Compare adjacent snapshots,
including the sample following recovery. The last overflow snapshot persists
until the next overflow or decoder change: `benchOverflowMask` bits 1/2/4
mean frame count/byte limit/age, with pre-clear `benchOverflowDepth`,
`benchOverflowAgeMs` and `benchOfferedBytes` (including the incoming frame).
Do not count repeated snapshots of one overflow as separate incidents.
`benchKeyTrims` counts keyframe trims per decoder attempt, including proactive
replacement. `benchReaderWaitMs` is the peak intentional wait for input queue
space in the interval. Account for that wait when interpreting RTP read gaps.

For direct LAN playback, use a restricted synthetic RTSP/TCP server on 8554
with the same two generated sources. Confirm both streams are readable from
the TV before switching. Use the private `--config -` input with the server
origin and synthetic names instead of ADB reverse. ADB is still used for
control and sampling. Label tunnelled and direct results separately.

Bench-only attempt IDs increase per decoder within the app process. They are null in
backoff. On Media3 the first reported buffered position is `benchInitialBufferMs`. Compare
it with the rounded catch-up destination `benchTargetMs`. A `benchSeekDelayMs` of zero
means immediate seek, a positive value means a later buffered update permitted the seek,
and an absent delay means no seek was issued. These are observations of the player, not
proof of RTSP reader continuity. Check the fixture events separately.

Each JSONL line is flushed and synced. The file is created exclusively with mode 0600. Only
ordinal stream numbers and allowlisted metrics are reported. Require a final `complete` event
and successful exit. Startup and gaps are decoder-output observations; `observedMs` also
includes dispatch, polling delay and, for cold starts, launch. The bench-only session token
is published after the native start, not on HTTP acknowledgement. Tests reject stale tokens,
missing motion, wrong player or alternate, fallback, retry, queue overflow (by default) and freezes on
healthy input. CPU is app ticks per second and PSS is a process snapshot in KiB, not system
load. Null means unavailable. Compare like-for-like trials, not mixed mode medians. Apply
the same reliability and performance gates as [the emulator comparison](emulator-tests.md#comparing-live-and-media3).
No screen sleep, wall-power, end-to-end display latency or decoder hardware claim follows
from these measurements. Run `python3 -B scripts/ci/test_tv_bench.py` for offline fake tests.
