"""Host-only bench tests. No subprocess, Android device or camera required."""
import io
import json
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock, patch

import tv_bench as tv


class DeviceFake:
    pid = "321"

    def __init__(self):
        self.now = self.session = self.frames = 0
        self.attempt = self.reconnects = 0
        self.foreground = True
        self.name = self.tour = self.fail = None
        self.names = []
        self.player = "media3"
        self.low = False
        self.server_url = None

    def sleep(self, seconds):
        self.now += seconds

    def stop(self):
        self.name = self.tour = None

    def start(self, name):
        self.name = name
        self.session += 1
        self.attempt += 1
        self.frames = self.reconnects = 0

    def reconnect(self):
        self.attempt += 1
        self.reconnects += 1
        self.frames = 0

    def launch(self):
        self.foreground = True

    def shell(self, *args):
        if args[0] == "pidof":
            return self.pid
        if "android.intent.category.HOME" in args:
            self.foreground = False
        elif tv.ACTIVITY in args:
            self.foreground = True
            self.start(self.name)

    def cpu(self):
        return int(self.now * 5)

    def pss(self):
        return 100

    def api(self, path, body=None):
        if path == "config":
            self.server_url = body["go2rtcUrl"]
            self.start(body["streamName"])
        elif path == "settings":
            self.player, self.low = body["player"], body["lowPower"]
        elif path == "cameras":
            self.names = [c["streamName"] for c in body]
        elif path == "tour/start":
            # /api/config must prime the URL that getSavedGo2rtcUrl returns, even after stop.
            if not self.server_url:
                raise AssertionError("tour without server")
            self.tour = self.now
        elif path == "status":
            if self.tour is not None:
                name = self.names[int((self.now - self.tour) // 20) % len(self.names)]
                if name != self.name:
                    self.start(name)
            self.frames += 15
            bad = self.name and (self.name == self.fail or self.name.startswith("missing-"))
            actual = ("media3" if self.player == "live" else "webview") if bad else self.player
            if self.name and self.name.startswith("missing-") and self.player == "media3" and self.frames == 15:
                actual = "media3"  # A real missing input starts native before handing off.
            return dict(player=self.player, playing=bool(self.name), lowPower=self.low,
                        benchForeground=self.foreground, streamName=self.name, benchAlternate=self.low,
                        benchSession=self.session if self.name and self.foreground and actual != "webview" else None,
                        tourActive=self.tour is not None,
                        playback=dict(player=actual, totalFrames=self.frames, firstMotionMs=200,
                                      benchAttempt=self.attempt, codec="h264", reconnects=self.reconnects,
                                      queueOverflows=0, maxFrameGapMs=90))


class BenchTest(unittest.TestCase):
    def test_short_endurance_preserves_standard_suite(self):
        short = tv.suite_stages(True)
        self.assertEqual(short[:8], tv.SUITE[:8])
        self.assertEqual(short[8:], (("continuous", 1, 10800), ("tour", 1, 3600)))
        self.assertEqual(tv.suite_stages(False)[8:], (("continuous", 1, 43200), ("tour", 1, 43200)))

    def test_timing_allowlist_and_deduplication(self):
        fake = DeviceFake()
        fake.player = "live"
        fake.start("cam1")
        s = fake.api("status")
        s["playback"].update(benchSampleMs=2010, benchPacketGapMs=850, benchOverflowMask=1,
                             benchInputWaitMs=120, benchPrivate="hidden", benchMainDelayMs=5)
        fake.api = Mock(return_value=s)
        emit = Mock()
        suite = tv.Suite(fake, SimpleNamespace(config=None, tolerate_overflow=True,
                                              stop_file=self.folder / "stop"), emit)
        suite.status()
        suite.status()
        self.assertEqual(emit.call_count, 1)
        self.assertEqual(emit.call_args.kwargs["benchPacketGapMs"], 850)
        self.assertNotIn("benchPrivate", emit.call_args.kwargs)
        s["playback"]["benchSampleMs"] += 2000
        suite.status()
        self.assertEqual(emit.call_count, 2)

    def test_endurance_overflow_recovery(self):
        fake = DeviceFake()
        fake.player = "live"
        fake.start("camera")
        events = []
        guard = tv.OverflowGuard(lambda event, **kw: events.append(event))
        def sample(t, frames, count=1, **fields):
            s = fake.api("status")
            s["playback"].update(totalFrames=frames, queueOverflows=count, **fields)
            with patch("tv_bench.clock", return_value=t):
                return tv.moving(s, "live", "camera", guard=guard)
        sample(0, 20)
        sample(1, 20)
        sample(2, 30)
        self.assertIsNotNone(guard.pending)
        sample(3, 40)
        sample(4, 50)
        self.assertEqual(events, ["overflow", "overflow-recovered"])
        self.assertIsNone(guard.pending)
        fake.start("next")
        fake.start("camera")
        sample(20, 10, 0)
        with self.assertRaisesRegex(tv.Failure, "repeated-overflow"):
            sample(59, 20, 1)
        sample(61, 25, 1)
        with self.assertRaisesRegex(tv.Failure, "overflow-recovery-timeout"):
            sample(67, 26)

    def test_tolerance_does_not_mask_other_failures(self):
        fake = DeviceFake()
        fake.player = "live"
        fake.start("camera")
        s = fake.api("status")
        p = s["playback"]
        p["queueOverflows"] = 1
        with self.assertRaisesRegex(tv.Failure, "retry-or-overflow"):
            tv.moving(s, "live", "camera")
        for field, value, reason in [("reconnects", 1, "retry-or-overflow"),
                                     ("maxFrameGapMs", 5000, "freeze"),
                                     ("queueOverflows", 2, "repeated-overflow")]:
            with patch.dict(p, {field: value}), self.assertRaisesRegex(tv.Failure, reason):
                tv.moving(s, "live", "camera", guard=tv.OverflowGuard(Mock()))
        guard = tv.OverflowGuard(Mock())
        tv.moving(s, "live", "camera", guard=guard)
        p["benchAttempt"] += 1
        with self.assertRaisesRegex(tv.Failure, "overflow-recovery-interrupted"):
            tv.moving(s, "live", "camera", guard=guard)

    def setUp(self):
        self.mock = patch("tv_bench.subprocess.run", side_effect=AssertionError("no real subprocess"))
        self.mock.start()
        self.addCleanup(self.mock.stop)
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.folder = Path(tmp.name)

    def test_explicit_serial_and_isolated_package(self):
        for serial in ("", None, "-d", "a b"):
            with self.assertRaises(tv.Failure):
                tv.Bench(serial, "standard")
        bench = tv.Bench("selected", "standard")
        bench.adb = Mock(side_effect=["different"])
        with self.assertRaisesRegex(tv.Failure, "serial-mismatch"):
            bench.connect()
        bench.adb = Mock(side_effect=["selected", "package:bench", "123", "40000", "", "", ""])
        bench.api = Mock(return_value={"status": "ok"})
        with self.assertRaisesRegex(tv.Failure, "not-bench-service"):
            bench.connect()
        bench.close()
        calls = [call.args for call in bench.adb.call_args_list]
        self.assertIn(("forward", "tcp:0", "tcp:19090"), calls)
        self.assertEqual(("forward", "--remove", "tcp:40000"), calls[-1])
        self.assertIn(("shell", "am", "force-stop", tv.PACKAGE), calls)
        self.assertTrue(all("com.tpn.streamviewer" not in args for args in calls))

    def test_reject_unsafe_origins(self):
        for url in ("http://example.org", "http://x:y@127.0.0.1", "file:///tmp", "http://127.0.0.1/?token"):
            data = dict(go2rtcUrl=url, streams=["one"])
            with patch("sys.stdin", io.StringIO(json.dumps(data))), self.assertRaises(tv.Failure):
                tv.config("-")

    def simulate(self, mode, fail=None):
        fake = DeviceFake()
        fake.fail = fail
        options = SimpleNamespace(mode=mode, config="-", cycles=1, seconds=2, player="both",
                                  stop_file=self.folder / "stop")
        data = dict(go2rtcUrl="http://127.0.0.1:1984", streams=["hidden-a", "hidden-b"],
                    lowPowerStreamName="hidden-b")
        self.events = []
        with patch("sys.stdin", io.StringIO(json.dumps(data))), patch("tv_bench.clock", lambda: fake.now), \
                patch("tv_bench.time.sleep", fake.sleep):
            suite = tv.Suite(fake, options, lambda event, **kw: self.events.append(dict(event=event, **kw)))
            suite.run()
        return suite

    def test_each_mode_completes_with_fake_motion(self):
        for mode in tv.MODES[:-1]:
            if mode == "disconnect":
                continue
            with self.subTest(mode=mode):
                suite = self.simulate(mode)
                self.assertEqual(set(tv.summarize(suite.rows)["medians"]), {"live", "media3"})
                self.assertNotIn("hidden", json.dumps(self.events))
                self.assertNotIn("127.0.0.1", json.dumps(self.events))
                if mode == "sweep":
                    self.assertTrue(all(r["seconds"] >= 10 for r in suite.rows))

    def test_sweep_continues_but_failure_is_visible(self):
        with self.assertRaisesRegex(tv.Failure, "incomplete-sweep"):
            self.simulate("sweep", "hidden-a")
        self.assertEqual(2, sum(r["event"] == "error" for r in self.events))
        self.assertEqual(2, sum(r["event"] == "trial" and r["stream"] == 2 for r in self.events))
        self.assertNotIn("hidden", json.dumps(self.events))

    def test_stale_snapshot_not_counted_and_stop_file_aborts(self):
        fake = DeviceFake()
        fake.start("a")
        s = fake.api("status")
        self.assertFalse(tv.moving(s, "media3", "a", s["benchSession"]))
        s["playback"]["firstMotionMs"] = None
        self.assertFalse(tv.moving(s, "media3", "a"))
        (self.folder / "stop").touch()
        with self.assertRaisesRegex(tv.Failure, "stop-requested"):
            self.simulate("steady")

    def test_disconnect_restores_publisher_without_another_play(self):
        fake = DeviceFake()
        opt = SimpleNamespace(mode="disconnect", config=None, cycles=1, seconds=2, player="live",
                              fixture_dir=self.folder, stop_file=self.folder / "stop")
        fixture = Mock()
        fixture.seen.return_value = True
        fixture.restore.side_effect = fake.reconnect
        suite = tv.Suite(fake, opt, Mock())
        suite.play = Mock(wraps=suite.play)
        with patch("tv_bench.Publisher", return_value=fixture), patch("tv_bench.clock", lambda: fake.now), \
                patch("tv_bench.time.sleep", fake.sleep):
            suite.run()
            suite.play.assert_called_once_with("cam1")
            fixture.unplug.assert_called_once()
            fixture.restore.assert_called_once()
            fixture.seen.return_value = False
            with self.assertRaisesRegex(tv.Failure, "reader-never-closed"):
                suite.run()
            self.assertEqual(fixture.restore.call_count, 2)

    def test_tokenless_webview_is_pending_only_until_startup_deadline(self):
        for transient in (True, False):
            fake = DeviceFake()
            suite = tv.Suite(fake, SimpleNamespace(config=None, stop_file=self.folder / "stop"), Mock())
            status = suite.status
            def racing():
                s = status()
                if s["playing"] and (not transient or fake.now < 1):
                    s.pop("benchSession")
                    s["playback"].update(player="webview", benchAttempt=None, codec=None)
                return s
            suite.status = racing
            with patch("tv_bench.clock", lambda: fake.now), patch("tv_bench.time.sleep", fake.sleep):
                if transient:
                    suite.trial("media3", 0, 2)
                    self.assertEqual(1000, suite.rows[0]["observedMs"])
                else:
                    with self.assertRaisesRegex(tv.Failure, "unexpected-webview"):
                        suite.trial("media3", 0, 2)
                    self.assertEqual(40, fake.now)
                    self.assertFalse(suite.rows)

    def test_switch_rejects_old_stream_tokens_and_confirmed_fallback(self):
        fake = DeviceFake()
        fake.start("cam1")
        s = fake.api("status")
        self.assertFalse(tv.moving(s, "media3", "cam2"))
        self.assertFalse(tv.moving(s, "media3", "cam1", old=2))
        s["playback"]["player"] = "webview"
        self.assertFalse(tv.moving(s, "media3", "cam1", old=1))
        with self.assertRaisesRegex(tv.Failure, "unexpected-webview"):
            tv.moving(s, "media3", "cam1")
        s.pop("benchSession")
        self.assertFalse(tv.moving(s, "media3", "cam1"))
        with self.assertRaisesRegex(tv.Failure, "unexpected-webview"):
            tv.moving(s, "media3", "cam1", starting=False)

    def test_tour_waits_for_new_token_on_first_and_next_camera(self):
        fake = DeviceFake()
        suite = tv.Suite(fake, SimpleNamespace(config=None, stop_file=self.folder / "stop"), Mock())
        suite.setup()
        suite.play("cam1")
        status = suite.status
        previous = None
        def racing():
            nonlocal previous
            s = status()
            if s["tourActive"]:
                elapsed = fake.now % 20
                if fake.now == 20:
                    return previous  # A delayed, internally consistent previous-camera response.
                if fake.now == 0:
                    s["streamName"] = "cam2"
                    s["benchSession"] -= 1
                elif elapsed < 2:
                    s["benchSession"] -= 1
                elif elapsed < 3:
                    s.pop("benchSession")
                    s["playback"].update(player="webview", benchAttempt=None)
                previous = s
            return s
        suite.status = racing
        visits = []
        suite.emit = lambda event, **fields: visits.append((fake.now, fields["stream"])) if event == "visit" else None
        with patch("tv_bench.clock", lambda: fake.now), patch("tv_bench.time.sleep", fake.sleep):
            suite.tour("media3", 2)
        self.assertEqual([(4, 1), (23, 2)], visits)

    def test_fallback_ignores_acknowledgement_and_stale_native_ownership(self):
        for player in ("media3", "live"):
            fake = DeviceFake()
            fake.player = player
            fake.start("cam1")
            old = fake.session
            suite = tv.Suite(fake, SimpleNamespace(config=None, stop_file=self.folder / "stop"), Mock())
            status = suite.status
            def racing():
                s = status()
                if s["streamName"].startswith("missing-"):
                    s["benchSession"] = None
                    s["playback"]["player"] = "webview" if player == "media3" else "media3"
                    if fake.now == 0.5:
                        s["benchSession"] = old
                        s["playback"]["player"] = "media3"
                    elif fake.now == 1:
                        s["streamName"] = "cam1"
                        s["benchSession"] = old + 1
                        s["playback"]["player"] = "media3"
                    elif fake.now == 2:
                        s["benchSession"] = old + 1
                        s["playback"]["player"] = player
                    elif fake.now >= 2.5 and player == "live":
                        s["benchSession"] = old + 2
                return s
            suite.status = racing
            with patch("tv_bench.clock", lambda: fake.now), patch("tv_bench.time.sleep", fake.sleep):
                suite.offline(player)
            self.assertEqual(2.5, fake.now)

    def test_stale_high_count_cannot_anchor_or_pass_recovery(self):
        fake = DeviceFake()
        fake.start("cam1")
        fake.frames = 135
        before = fake.api("status")
        progress = tv.RecoveryProgress(before, "media3")
        saved = json.dumps(before)
        fake.reconnects = 1  # Old snapshot with new retry count, even if it appears to rise.
        self.assertFalse(progress.observe(fake.api("status")))
        self.assertFalse(progress.observe(fake.api("status")))
        self.assertIsNone(progress.baseline)
        fake.reconnect()
        fresh = fake.api("status")
        self.assertFalse(progress.observe(fresh))
        self.assertFalse(progress.observe(fresh))
        self.assertTrue(progress.observe(fake.api("status")))  # 30 is below the old 150.
        self.assertEqual(saved, json.dumps(before))

    def test_attempt_change_even_to_larger_count_needs_its_own_progress(self):
        fake = DeviceFake()
        fake.start("cam1")
        before = fake.api("status")
        progress = tv.RecoveryProgress(before, "media3")
        fake.reconnect()
        self.assertFalse(progress.observe(fake.api("status")))
        delayed = fake.api("status")
        fake.reconnect()
        fake.frames = 200
        newer = fake.api("status")
        self.assertFalse(progress.observe(newer))
        self.assertFalse(progress.observe(delayed))
        self.assertFalse(progress.observe(newer))
        self.assertTrue(progress.observe(fake.api("status")))
        fake.start("cam1")
        with self.assertRaisesRegex(tv.Failure, "session-replaced"):
            progress.observe(fake.api("status"))
        before["playback"].pop("benchAttempt")
        with self.assertRaisesRegex(tv.Failure, "bench-attempt-required"):
            tv.RecoveryProgress(before, "media3")

    def test_same_session_replacement_cannot_pass_a_healthy_trial(self):
        fake = DeviceFake()
        opt = SimpleNamespace(config=None, stop_file=self.folder / "stop")
        suite = tv.Suite(fake, opt, Mock())
        def replace(seconds):
            fake.sleep(seconds)
            fake.attempt += 1  # Same stream/session, rising counter, no visible reconnect.
        with patch("tv_bench.clock", lambda: fake.now), patch("tv_bench.time.sleep", replace), \
                self.assertRaisesRegex(tv.Failure, "attempt-replaced"):
            suite.trial("media3", 0, 3)

    def test_disconnect_rejects_external_directory_and_unverified_publisher(self):
        with self.assertRaisesRegex(tv.Failure, "not-private-fixture"):
            tv.Publisher(self.folder)
        with patch("tv_bench.HARDWARE", self.folder.parent), self.assertRaisesRegex(tv.Failure, "invalid-fixture"):
            tv.Publisher(self.folder)

    def test_only_an_interrupted_fixture_restarts_and_survives_the_cli(self):
        fixture = tv.Publisher.__new__(tv.Publisher)
        fixture.root = self.folder
        fixture.events = self.folder / "events.log"
        fixture.events.touch()
        fixture.ffmpeg = "ffmpeg"
        with patch("tv_bench.subprocess.run", return_value=SimpleNamespace(returncode=0)) as run:
            fixture.restore()
            run.assert_not_called()
            fixture.interrupted = True
            fixture.restore()
            fixture.restore()
            run.assert_called_once()
            self.assertTrue(run.call_args.kwargs["start_new_session"])
            self.assertEqual(["plug", "cam1"], run.call_args.args[0][-2:])

if __name__ == "__main__":
    unittest.main()
