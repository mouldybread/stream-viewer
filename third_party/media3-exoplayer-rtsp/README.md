# Media3 RTSP, patched

This module replaces the `androidx.media3:media3-exoplayer-rtsp` artifact. It is the RTSP module of
[androidx/media](https://github.com/androidx/media) at tag `1.11.1` (commit
`8c6678b657ede1e7883fc164ef73ed483c7796c3`, folder `libraries/exoplayer_rtsp/src/main`), Apache
License 2.0 (`LICENSE`), with three fixes that no Media3 release had when it was copied (December
2026). Everything else in Media3 still comes from the released artifacts, at the `media3` version in
`gradle/libs.versions.toml`, which must stay 1.11.1 while this module exists.

`patches/stream-viewer.patch` is the whole difference from upstream; each change is also marked
`Stream Viewer patch` in the code.

## The fixes

1. **RTP sequence number wrap-around** (`RtpPacketReorderingQueue`, `reader/RtpH265Reader`).
   Upstream issue [androidx/media#3621](https://github.com/androidx/media/issues/3621), fixed on
   `main` by commit `f301528ed3dd3f79847adacda3ec386296da9512` (11 Dec 2026), not in 1.11.2 or
   1.12.0-rc02. The wrap-around added 65535 instead of 65536, so packet 0 after 65535 was dropped
   every 65,536 packets. The decoder then loses frames until the next keyframe. On a Chromecast
   with Google TV it showed as a freeze of 0.2 to 3.5 s every 160 s at 4 Mbit/s and every 86 s at
   8 Mbit/s (logcat: `RtpH264Reader: Received RTP packet with unexpected sequence number.
   Expected: 0; received: 1. Dropping packet.`). With the fix, 7 minutes at 8 Mbit/s across 4 to 5
   wraps had no warning and no stall.
2. **Seeking inside the buffer** (`RtspMediaPeriod.seekToUs`). Fixed upstream in 1.12.0-rc02 and
   `main`. `requestedSeekPositionUs` was set before the in-buffer seek, and only an RTSP PLAY
   response clears it, so after an in-buffer seek `getBufferedPositionUs()` stayed at the seek
   position and the player stayed in buffering for good. Stream Viewer's catch-up seek after the
   first frame (`Media3Player.catchUp`) needs this fix: without it, nearly every camera switch froze
   on its first frame.

3. **Seeking inside the buffer with a track turned off** (`RtspMediaPeriod.BufferedSeek`).
   Not fixed upstream (`main`, December 2026). The check included tracks that are not selected.
   Stream Viewer turns audio off, so the audio queue is empty, the check failed, and the catch-up
   seek became an RTSP PLAY request. On a camera with audio served by go2rtc the picture then
   stayed on its first frame.

4. **Bounded TCP reception** (local, not an upstream fix). Each track permits at most 4 MiB,
   4096 packets or 3 seconds of backlog. The shared RTSP receiver never waits for capacity.
   Exceeding a bound clears the queue and fails the loader with an IOException, so playback
   reconnects instead of feeding damaged frames. Each source owns its own `RtpBacklog`;
   closing it drops pending data and wakes waiting readers before releasing the player.

`src/test/.../StreamViewerPatchesTest.java` covers wrap-around and the seek decision, including
disabled audio and a missing selected sample. Device checks still cover the actual player.

## When to remove this module

Check when Media3 publishes a new release (Media3's
[releases](https://github.com/androidx/media/releases) and `RELEASENOTES.md`; Dependabot does not
offer Media3 updates while this module exists). The module can go when a stable release has all of:

- the wrap-around fix: the RTSP extension notes mention #3621, or `calculateSequenceNumberShift`
  in `RtpPacketReorderingQueue.java` no longer adds `RtpPacket.MAX_SEQUENCE_NUMBER`;
- the seek fix: in `RtspMediaPeriod.seekToUs`, `requestedSeekPositionUs = positionUs` comes after
  the `seekInsideBufferUs` check, not before it (true from 1.12.0-rc02);
- the turned-off track fix: `seekInsideBufferUs` skips tracks that are not loading.

Before removing this module, also provide equivalent bounded TCP reception and migrate
the app's `setRtpBacklog` and metrics calls. To reproduce, apply the patch with
`patch -p1 < /path/to/stream-viewer.patch` in a clean upstream `libraries/exoplayer_rtsp/src/main`.

Then:

1. Set `media3` in `gradle/libs.versions.toml` to that release and add back
   `androidx-media3-exoplayer-rtsp = { group = "androidx.media3", name = "media3-exoplayer-rtsp", version.ref = "media3" }`.
2. In `app/build.gradle.kts`, replace `implementation(project(":media3-exoplayer-rtsp"))` with
   `implementation(libs.androidx.media3.exoplayer.rtsp)`.
3. Remove the `include` and `projectDir` lines from `settings.gradle.kts`, this folder, the
   `androidx.media3` ignore in `.github/dependabot.yml`, the Media3 section of
   `THIRD_PARTY_NOTICES.md`, and the `errorprone-annotations`, `checker-qual`,
   `kotlin-annotations-jvm` and `android-library` catalog entries if nothing else uses them.
4. Run the checks below.

If Media3 has to move to a new version before all the fixes are released, copy that version's
`libraries/exoplayer_rtsp/src/main` again, apply `patches/stream-viewer.patch` (fix up by hand if it
no longer applies) and update the version, commit and dates in this file.

## Checking

- `./gradlew :media3-exoplayer-rtsp:testDebugUnitTest :app:testDebugUnitTest`
- On a device with the `SV-PERF` logs (`docs/design/playback.md`): switch cameras about 30 times;
  every switch logs `catchUp` and then frames with growing `ptsMs`, never a stall after the seek.
  Include a camera that has an audio track.
- Play one camera of at least 4 Mbit/s for 15 minutes: no `unexpected sequence number` warning and
  no `frameGap` or `rebufferStart` lines.
