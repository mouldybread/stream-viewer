"""Host-only benchmark regressions. No Android device or real ADB binary."""
import json
import subprocess
import tempfile
import unittest
from pathlib import Path

import live_results


class ResultsTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.folder = Path(work.name)
        (self.folder / "events").write_text("1 open cam1\n2 close cam1\n")
        self.sample("start", 5)
        self.sample("end", 105)

    def sample(self, name, frames, player="live", motion=500, overflow=0):
        playback = dict(player=player, totalFrames=frames, firstMotionMs=motion,
                        maxFrameGapMs=90, reconnects=0, queueOverflows=overflow)
        (self.folder / name).write_text(json.dumps(dict(
            player="live", playback=playback, playing=True, streamName="cam1")))

    def measure(self):
        return live_results.trial(self.folder, "live", "standard", "10000000000", "30", "80", "")

    def test_motion_and_partial_metrics(self):
        live = self.measure()
        self.assertEqual(10, live["outputPerSecond"])
        self.assertEqual(5, live["cpuTicksPerSecond"])
        media3 = dict(live, player="media3", firstMotionMs=1000, pssKiB=500, cpuTicksPerSecond=10)
        gains = live_results.summarize([media3, live])["liveReductionPercent"]
        self.assertEqual({"firstMotionMs": 50, "cpuTicksPerSecond": 50, "pssKiB": None}, gains)

    def test_stalls_and_fallback_are_not_measurements(self):
        for args in (dict(frames=5), dict(frames=6, player="media3"),
                     dict(frames=6, motion=None), dict(frames=6, overflow=1)):
            self.sample("end", **args)
            with self.assertRaises(SystemExit):
                self.measure()
        (self.folder / "events").write_text("1 open cam1\n2 open cam1\n3 close cam1\n")
        self.sample("end", 105)
        with self.assertRaises(SystemExit):
            self.measure()

    def test_guard_before_install(self):
        # No real adb in PATH. A shell stub records any attempted command.
        script = Path(__file__).with_name("live-benchmark.sh")
        stub = 'command() { echo "$*" >&2; echo 0; }; source "$@"'
        (self.folder / "tr").symlink_to("/usr/bin/tr")
        for serial, flag, probes in (("other", "--disposable-emulator", 0),
                                     ("emulator-5554", "--wrong", 0),
                                     ("emulator-5554", "--disposable-emulator", 2)):
            run = subprocess.run(
                ["/bin/bash", "-c", stub, "_", str(script), flag, "test.apk"],
                env={"PATH": str(self.folder), "ANDROID_SERIAL": serial, "USE_ADB_REVERSE": "1"},
                text=True, capture_output=True)
            self.assertNotEqual(0, run.returncode)
            self.assertEqual(probes, run.stderr.count("adb -s"))
            self.assertNotIn(" install ", run.stderr)
            self.assertNotIn(" forward ", run.stderr)
            self.assertNotIn(" reverse ", run.stderr)

    def test_reverse_cleanup_only_removes_owned_ports(self):
        script = Path(__file__).with_name("live-benchmark.sh")
        for tool in ("tr", "dirname", "mktemp", "rm"):
            (self.folder / tool).symlink_to("/usr/bin/" + tool)
        (self.folder / "events.log").touch()
        stub = """
            command() {
                shift 3
                echo "$*" >&2
                case "$*" in
                    'shell getprop ro.kernel.qemu') echo 1 ;;
                    'reverse --no-rebind '*) [[ $3 != "$BUSY" ]] ;;
                    'reverse --remove '*) return 0 ;;
                    *) return 1 ;;
                esac
            }
            source "$@"
        """
        ports = ["tcp:8554", "tcp:1984"]
        for busy, owned in (("tcp:8554", 0), ("tcp:1984", 1), ("none", 2)):
            run = subprocess.run(
                ["/bin/bash", "-c", stub, "_", str(script), "--disposable-emulator",
                 "--installed", "--existing-fixture"],
                env={"PATH": str(self.folder), "ANDROID_SERIAL": "emulator-5554",
                     "USE_ADB_REVERSE": "1", "BUSY": busy, "FAKE_GO2RTC_DIR": str(self.folder)},
                text=True, capture_output=True)
            self.assertNotEqual(0, run.returncode)  # port busy, or deliberate forward failure
            calls = [line for line in run.stderr.splitlines() if line.startswith("reverse ")]
            self.assertEqual([f"reverse --no-rebind {p} {p}" for p in ports[:owned + 1]] +
                             [f"reverse --remove {p}" for p in ports[:owned]], calls)


if __name__ == "__main__":
    unittest.main()
