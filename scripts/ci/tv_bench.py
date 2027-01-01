#!/usr/bin/env python3
"""Explicit-device, bench-APK-only playback measurements. No fixture or install management."""
import argparse
import fcntl
import http.client
import ipaddress
import json
import os
import re
import secrets
import select
import shutil
import signal
import statistics
import subprocess
import sys
import time
from pathlib import Path
from urllib.parse import urlsplit

PACKAGE = "com.tpn.streamviewer.bench"
ACTIVITY = PACKAGE + "/com.tpn.streamviewer.MainActivity"
HOST = "127.0.0.1:19090"
HARDWARE = Path(__file__).resolve().parents[2] / "build" / "hardware"
MODES = ("smoke", "sweep", "switch", "cold", "steady", "rapid", "resume", "offline",
         "fallback", "low-power", "continuous", "tour", "disconnect", "suite")
# Per player: two warm switches and ten rapid commands per respective cycle.
SUITE = (("cold", 30, 3), ("switch", 50, 3), ("steady", 1, 1800), ("tour", 1, 1800),
         ("low-power", 1, 900), ("rapid", 50, 3), ("resume", 50, 3), ("offline", 20, 3),
         ("continuous", 1, 43200), ("tour", 1, 43200))
METRICS = ("firstFrameMs", "firstMotionMs", "maxFrameGapMs", "totalFrames", "fps",
           "width", "height", "droppedFrames", "reconnects", "queueOverflows", "bufferedMs",
           "queueBytes", "queueAgeMs", "queueDepth", "benchAttempt",
           "benchInitialBufferMs", "benchTargetMs", "benchSeekDelayMs",
           "benchSampleMs", "benchPacketGapMs", "benchUnits100Ms", "benchMainDelayMs",
           "benchInputGapMs", "benchOutputGapMs", "benchInputWaitMs", "benchOverflowMask",
           "benchOverflowDepth", "benchOverflowAgeMs", "benchOfferedBytes",
           "benchKeyTrims", "benchReaderWaitMs")
clock = time.monotonic


class Failure(Exception):
    """Only constant, non-identifying reason codes may cross the reporting boundary."""


def check(condition, code):
    if not condition:
        raise Failure(code)


def config(path):
    if path is None:
        return "http://127.0.0.1:1984", ["cam1", "cam2"], "cam2"
    try:
        data = json.loads(sys.stdin.read(65536) if path == "-" else Path(path).read_text())
        url, streams = data["go2rtcUrl"], data["streams"]
        parsed = urlsplit(url)
        ip = ipaddress.ip_address(parsed.hostname)
        check(parsed.scheme in ("http", "https") and parsed.username is None and
              parsed.path in ("", "/") and not parsed.query and not parsed.fragment and
              (parsed.port is None or parsed.port > 0), "invalid-origin")
        check(ip.is_loopback or any(ip in ipaddress.ip_network(net) for net in
              ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "fc00::/7")), "not-private")
        check(isinstance(streams, list) and 0 < len(streams) <= 100 and
              len(set(streams)) == len(streams), "invalid-stream-list")
        alternate = data.get("lowPowerStreamName")
        for name in streams + ([] if alternate is None else [alternate]):
            check(isinstance(name, str) and name.strip() == name and 0 < len(name) <= 256
                  and name.isprintable() and "://" not in name, "invalid-stream")
        check(alternate != streams[0], "alternate-is-main")
        return url, streams, alternate
    except (KeyError, ValueError, OSError, TypeError, AttributeError):
        raise Failure("invalid-config") from None


def until(seconds, predicate, reason, interval=0.5):
    deadline = clock() + seconds
    while clock() < deadline:
        value = predicate()
        if value:
            return value
        time.sleep(interval)
    raise Failure(reason() if callable(reason) else reason)


class Publisher:
    """A single synthetic publisher. Never signal an arbitrary numeric PID or the server."""
    def __init__(self, directory):
        self.root = directory.resolve(strict=True)
        check(HARDWARE.resolve() in self.root.parents and self.root.stat().st_uid == os.getuid(),
              "not-private-fixture")
        for name in ("events.log", "ffmpeg-cam1.pid", "ffmpeg-cam1.log", "mediamtx.yml", "mediamtx.pid",
                     "mediamtx.log"):
            path = self.root / name
            check(not path.is_symlink() and path.is_file() and path.stat().st_uid == os.getuid()
                  and path.stat().st_nlink == 1, "invalid-fixture-files")
        lines = (self.root / "mediamtx.yml").read_text().splitlines()
        check("rtspAddress: 127.0.0.1:8554" in lines and "rtspTransports: [tcp]" in lines,
              "not-loopback-fixture")
        self.events = self.root / "events.log"
        self.offset = self.events.stat().st_size
        self.pidfile = self.root / "ffmpeg-cam1.pid"
        self.ffmpeg = shutil.which("ffmpeg")
        check(self.ffmpeg and hasattr(os, "pidfd_open") and hasattr(signal, "pidfd_send_signal"),
              "pidfd-and-ffmpeg-required")

    def seen(self, event):
        with self.events.open() as log:
            log.seek(self.offset)
            return any(line.split()[1:] == [event, "cam1"] for line in log)

    def unplug(self):
        check(self.seen("open") and not self.seen("close"), "not-a-single-active-reader")
        pid = int(self.pidfile.read_text())
        check(pid > 1, "invalid-publisher")
        handle = os.pidfd_open(pid)
        try:
            proc = Path("/proc") / str(pid)
            argv = (proc / "cmdline").read_bytes().decode().rstrip("\0").split("\0")
            check(proc.stat().st_uid == os.getuid() and (proc / "exe").samefile(self.ffmpeg) and
                  argv[1:] == ("-nostdin -loglevel warning -re -f lavfi -i testsrc2=size=640x360:rate=15 "
                               "-c:v libx264 -preset ultrafast -tune zerolatency -profile:v baseline "
                               "-g 15 -pix_fmt yuv420p -f rtsp -rtsp_transport tcp "
                               "rtsp://127.0.0.1:8554/cam1").split() and
                  (proc / "fd/2").samefile(self.root / "ffmpeg-cam1.log"), "wrong-publisher")
            signal.pidfd_send_signal(handle, signal.SIGTERM)
            self.interrupted = True
            check(select.select([handle], [], [], 8)[0], "publisher-stop-timeout")
            check(int(self.pidfile.read_text()) == pid, "publisher-changed")
            self.pidfile.unlink()
        finally:
            os.close(handle)

    interrupted = False

    def restore(self):
        if not self.interrupted:
            return
        self.offset = self.events.stat().st_size
        script = Path(__file__).parent / "fake-go2rtc" / "fake-go2rtc.sh"
        env = dict(os.environ, FAKE_GO2RTC_DIR=str(self.root), FFMPEG_BIN=self.ffmpeg)
        proc = subprocess.run(["bash", str(script), "plug", "cam1"], env=env, timeout=40,
                              start_new_session=True,
                              stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        check(proc.returncode == 0, "publisher-restart-failed")
        self.interrupted = False


class Bench:
    def __init__(self, serial, profile):
        check(re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._:-]{0,127}", serial or ""), "explicit-serial-required")
        self.serial, self.profile = serial, profile
        self.port = self.code = self.pid = None
        self.started = False

    def adb(self, *args):
        try:
            proc = subprocess.run(["adb", "-s", self.serial, *args], stdin=subprocess.DEVNULL,
                                  capture_output=True, timeout=12)
            check(proc.returncode == 0, "adb-failed")
            return proc.stdout.decode(errors="replace").strip()
        except (subprocess.TimeoutExpired, OSError):
            raise Failure("adb-unavailable") from None

    def shell(self, *args):
        return self.adb("shell", *args)

    def connect(self):
        check(self.adb("get-serialno") == self.serial, "serial-mismatch")
        check(self.shell("pm", "path", PACKAGE).startswith("package:"), "bench-not-installed")
        check(self.shell("run-as", PACKAGE, "id", "-u").isdigit(), "bench-not-debuggable")
        port = self.adb("forward", "tcp:0", "tcp:19090")
        check(port.isdigit() and 0 < int(port) <= 65535, "invalid-forward")
        self.port = int(port)
        self.launch()

    def api(self, path, body=None):
        headers = {"Host": HOST, "Content-Type": "application/json"}
        if path != "health":
            check(self.code is not None, "unauthenticated")
            headers["X-Access-Code"] = self.code
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            payload = json.dumps(body).encode() if body is not None else None
            conn.request("POST" if payload else "GET", "/api/" + path, payload, headers)
            response = conn.getresponse()
            check(response.status == 200, "http-" + str(response.status))
            return json.loads(response.read(262144))
        except (ValueError, OSError, http.client.HTTPException):
            raise Failure("http-unavailable") from None
        finally:
            conn.close()

    def launch(self):
        self.code = None
        self.shell("am", "start", "-n", ACTIVITY, "--es", "debug_buffer_profile", self.profile)
        self.started = True

        def healthy():
            try:
                response = self.api("health")
            except Failure as error:
                if str(error) == "http-unavailable":
                    return False
                raise
            check(response.get("benchPackage") == PACKAGE, "not-bench-service")
            return True

        until(40, healthy, "bench-start-timeout")
        # Only the debuggable, independently installed bench package; never print the XML.
        xml = self.shell("run-as", PACKAGE, "cat", "shared_prefs/remote_access.xml")
        match = re.search(r'name="access_code">([0-9]{6})<', xml)
        check(match, "bench-not-ready")
        self.code = match.group(1)
        until(25, lambda: self.api("status").get("benchForeground"), "not-foreground")
        self.pid = self.shell("pidof", PACKAGE)
        check(self.pid.isdigit(), "invalid-process")

    def stop(self):
        self.api("stop", {})

        def idle():
            s = self.api("status")
            return not s["playing"] and not s["tourActive"] and s["playback"]["player"] is None

        until(15, idle, "stop-timeout")
        check(self.shell("pidof", PACKAGE) == self.pid, "process-changed")

    def close(self):
        try:
            if self.code:
                self.stop()
        finally:
            try:
                if self.started:
                    self.shell("am", "force-stop", PACKAGE)
            finally:
                if self.port:
                    self.adb("forward", "--remove", "tcp:" + str(self.port))

    def cpu(self):
        try:
            fields = self.shell("run-as", PACKAGE, "cat", "/proc/" + self.pid + "/stat").rsplit(")", 1)[1].split()
            return int(fields[11]) + int(fields[12])
        except (Failure, IndexError, ValueError):
            return None

    def pss(self):
        try:
            raw = self.shell("dumpsys", "meminfo", self.pid)
            result = re.search(r"(?:TOTAL PSS:|^\s*TOTAL)\s+(\d+)", raw, re.M)
            return int(result.group(1)) if result else None
        except Failure:
            return None


def metrics(p):
    fields = {key: p[key] for key in METRICS if type(p.get(key)) in (int, float)}
    fields["codec"] = p.get("codec") if p.get("codec") in ("h264", "h265", "av1", "vp9") else None
    decoder = p.get("decoder") or ""
    fields["decoder"] = decoder if re.fullmatch(r"(?:OMX|c2)\.[\w.\-]{1,120}", decoder, re.I) else None
    return fields


def fresh_session(status, old):
    token = status.get("benchSession")
    return type(token) is int and token > (old or 0)


def startup_reason(s, stream, default):
    if (s and s["streamName"] == stream and s["playing"] and not s.get("benchSession")
            and s["playback"]["player"] == "webview"):
        return "unexpected-webview"
    return default


class OverflowGuard:
    """Only for opted-in Live endurance runs. Counters reset on tour switches."""
    def __init__(self, emit):
        self.emit = emit
        self.owner = self.previous = self.pending = None
        self.count = 0

    def observe(self, status):
        p = status["playback"]
        owner = (status["benchSession"], p.get("benchAttempt"))
        if owner != self.owner:
            check(self.pending is None, "overflow-recovery-interrupted")
            self.owner, self.count = owner, 0
        now = clock()
        count = p.get("queueOverflows")
        check(type(count) is int and count >= self.count, "overflow-counter-invalid")
        frames = p.get("totalFrames") or 0
        if count > self.count:
            self.emit("overflow", delta=count - self.count, **metrics(p))
            check(count == self.count + 1 and
                  (self.previous is None or now - self.previous >= 60), "repeated-overflow")
            self.count, self.previous = count, now
            self.pending = (frames, 0)
        elif self.pending is not None:
            elapsed = now - self.previous
            check(elapsed <= 5, "overflow-recovery-timeout")
            last, rises = self.pending
            check(frames >= last, "counter-reset")
            if frames > last and status["playing"] and p.get("firstMotionMs") is not None:
                self.pending = (frames, rises + 1)
                if rises + 1 == 2:
                    self.pending = None
                    self.emit("overflow-recovered", observedMs=round(elapsed * 1000), **metrics(p))


def moving(status, player, stream, old=None, alternate=False, *, starting=True, guard=None):
    """Ignore acknowledgements for an earlier start; never count a fallback as success."""
    p = status["playback"]
    check(status["player"] == player, "preference-changed")
    check(status.get("benchForeground"), "background")
    if status["streamName"] != stream:
        return False
    # The controller acknowledges the name before it owns a decoder. In that window
    # the default WebView metrics are not proof of a fallback (or of a successful start).
    if starting and not fresh_session(status, old):
        return False
    if status["playing"] and p["player"] == "webview":
        raise Failure("unexpected-webview")
    if not status.get("benchSession"):
        return False
    check(p["player"] == player, "unexpected-fallback")
    check(status.get("benchAlternate") is alternate, "wrong-source")
    check(p["reconnects"] == 0 and (guard is not None or p.get("queueOverflows") in (None, 0)), "retry-or-overflow")
    check((p.get("maxFrameGapMs") or 0) < 5000, "freeze")
    if guard is not None and not (starting and p.get("firstMotionMs") is None
                                  and p.get("queueOverflows") is None):
        guard.observe(status)
    return status if (status["playing"] and p["firstMotionMs"] is not None and
                      (p["totalFrames"] or 0) >= 2) else False


class RecoveryProgress:
    """Compare frames only within one new decoder attempt, never across resets."""
    def __init__(self, before, player):
        check(moving(before, player, "cam1", starting=False), "missing-before-motion")
        self.session = before["benchSession"]
        self.player = player
        self.floor = before["playback"].get("benchAttempt")
        check(type(self.floor) is int and self.floor > 0, "bench-attempt-required")
        self.highest = self.floor
        self.baseline = None

    def observe(self, s):
        p = s["playback"]
        check(s["streamName"] == "cam1" and s["player"] == self.player and s["playing"], "logical-change")
        check(s.get("benchForeground"), "background")
        if p["player"] is not None and p["player"] != self.player:
            raise Failure("recovery-used-fallback")
        if not s.get("benchSession"):
            return False
        check(s["benchSession"] == self.session and s.get("benchAlternate") is False, "session-replaced")
        attempt = p.get("benchAttempt")
        if type(attempt) is not int:
            self.floor, self.baseline = self.highest, None
            return False
        if attempt <= self.floor or attempt < self.highest:
            return False
        # A further restart invalidates the previous baseline even before it has a picture.
        if attempt > self.highest:
            self.highest, self.baseline = attempt, None
        count = p["totalFrames"] or 0
        if (p["player"] != self.player or p["reconnects"] <= 0 or p["firstMotionMs"] is None or count < 2):
            return False
        if self.baseline is None:
            self.baseline = (attempt, p["reconnects"], p["firstMotionMs"], count)
            return False
        identity, retries, motion, first = self.baseline
        if attempt != identity:
            return False
        check((p["reconnects"], p["firstMotionMs"]) == (retries, motion) and count >= first, "counter-reset")
        return s if count > first else False


class Suite:
    def __init__(self, bench, options, emit):
        self.device, self.options, self.emit = bench, options, emit
        self.url, self.names, self.alt = config(options.config)
        self.round = self.errors = 0
        self.latest = {}
        self.rows = []
        self.guard = OverflowGuard(emit) if getattr(options, "tolerate_overflow", False) else None
        self.last_timing = None

    def setup(self):
        self.device.stop()
        self.device.api("burn-in/toggle", {"enabled": False})
        cameras = [{"name": "Test" + str(i + 1), "streamName": name} for i, name in enumerate(self.names)]
        if self.alt:
            cameras[0]["lowPowerStreamName"] = self.alt
        self.device.api("cameras", cameras)

    def select(self, player, low=False):
        self.device.api("settings", {"player": player, "lowPower": low})
        s = self.device.api("status")
        check(s["player"] == player and s["lowPower"] is low, "settings-not-applied")

    def play(self, name):
        self.device.api("config", {"streamName": name, "go2rtcUrl": self.url})

    def status(self):
        check(not self.options.stop_file.exists(), "stop-requested")
        s = self.device.api("status")
        self.latest = metrics(s["playback"])
        self.latest["activePlayer"] = s["playback"]["player"] if s["playback"]["player"] in (
            "media3", "live", "webview") else None
        if self.guard and "benchSampleMs" in self.latest:
            key = (self.latest.get("benchAttempt"), self.latest["benchSampleMs"])
            if key != self.last_timing:
                self.emit("timing", **self.latest)
                self.last_timing = key
        return s

    def trial(self, player, index, duration, action="play"):
        name = self.names[index]
        old = self.status().get("benchSession")
        started = clock()
        if action == "resume":
            self.device.shell("am", "start", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.HOME")
            def paused():
                s = self.status()
                return s.get("benchForeground") is False and not s.get("benchSession")
            until(15, paused, "pause-timeout")
            started = clock()
            self.device.shell("am", "start", "-n", ACTIVITY)
            until(20, lambda: self.status().get("benchForeground"), "resume-timeout")
        elif action == "rapid":
            for i in range(1, 10):
                self.play(self.names[i % 2])
                time.sleep(0.12)
            old = self.status().get("benchSession") or old
            started = clock()
            self.play(name)
        elif action == "cold":
            self.device.shell("am", "force-stop", PACKAGE)
            started = clock()
            self.device.launch()
            self.select(player)
            old = self.status().get("benchSession")
            self.play(name)
        else:
            self.play(name)
        low = action == "alternate"
        pending = None
        def started_motion():
            nonlocal pending
            pending = self.status()
            return moving(pending, player, name, old, low, guard=self.guard)
        initial = until(40, started_motion, lambda: startup_reason(pending, name, "no-motion"))
        observed = round((clock() - started) * 1000)
        token = initial["benchSession"]
        attempt = initial["playback"].get("benchAttempt")
        first = last = initial["playback"]["totalFrames"]
        cpu = self.device.cpu()
        begin = progress = heartbeat = clock()
        while clock() - begin < duration + 20:
            time.sleep(1)
            s = self.status()
            check(moving(s, player, name, alternate=low, starting=False, guard=self.guard)
                  and s["benchSession"] == token, "session-replaced")
            p = s["playback"]
            check(p.get("benchAttempt") == attempt, "attempt-replaced")
            count = p["totalFrames"]
            now = clock()
            check(count >= last and p["firstMotionMs"] == initial["playback"]["firstMotionMs"], "counter-reset")
            if count > last:
                progress, last = now, count
            check(now - progress < 5, "stale-output")
            if (now - begin >= duration and last > first and progress == now
                    and (self.guard is None or self.guard.pending is None)):
                break
            if now - heartbeat >= 30:
                check(self.device.shell("pidof", PACKAGE) == self.device.pid, "process-changed")
                self.emit("heartbeat", player=player, stream=index + 1, **metrics(p),
                          pssKiB=self.device.pss(), seconds=round(now - begin, 1))
                heartbeat = now
        else:
            raise Failure("progress-timeout")
        end_cpu = self.device.cpu()
        seconds = now - begin
        rate = None if cpu is None or end_cpu is None else round((end_cpu - cpu) / seconds, 3)
        check(self.device.shell("pidof", PACKAGE) == self.device.pid, "process-changed")
        row = dict(player=player, stream=index + 1, round=self.round, action=action,
                   observedMs=observed, seconds=round(seconds, 2), outputPerSecond=round((last - first) / seconds, 2),
                   cpuTicksPerSecond=rate, pssKiB=self.device.pss(), **metrics(p))
        self.rows.append(row)
        self.emit("trial", **row)

    def offline(self, player):
        missing = "missing-" + secrets.token_hex(8)
        old = self.status().get("benchSession")
        saw_native = False
        self.play(missing)
        def failed():
            nonlocal saw_native
            s = self.status()
            check(s["player"] == player, "preference-changed")
            check(s.get("benchForeground"), "background")
            if s["streamName"] != missing or not s["playing"]:
                return False
            p = s["playback"]
            if fresh_session(s, old):
                if player == "live" and p["player"] == "media3":
                    return True
                if p["player"] == player:
                    saw_native = True
            # Media3 retries the absent source before handing off to a tokenless WebView.
            # Never accept the indistinguishable early acknowledgement as that handoff.
            return player == "media3" and saw_native and not s.get("benchSession") and p["player"] == "webview"
        until(90, failed, "missing-fallback")
        self.emit("fallback", player=player, round=self.round)
        self.device.stop()

    def disconnect(self, player):
        fixture = Publisher(self.options.fixture_dir)
        self.trial(player, 0, 3, "before-disconnect")
        progress = RecoveryProgress(self.status(), player)
        started = clock()
        try:
            fixture.unplug()
            until(10, lambda: fixture.seen("close"), "reader-never-closed")
            self.emit("disconnected", player=player, round=self.round)
            time.sleep(2)
        finally:
            fixture.restore()
        # No play or settings calls during recovery. A fallback remains visible and fails parity.
        restored = clock()
        until(60, lambda: fixture.seen("open"), "reader-not-reopened")
        def first_motion():
            progress.observe(self.status())
            return progress.baseline
        until(35, first_motion, "no-recovery")
        end = until(10, lambda: progress.observe(self.status()), "recovery-frozen")
        owner = end["playback"]["player"]
        self.emit("recovery", player=player, round=self.round, activePlayer=owner,
                  outageMs=round(1000 * (clock() - started)), afterRestoreMs=round(1000 * (clock() - restored)),
                  **metrics(end["playback"]))

    def run(self):
        self.setup()
        opt = self.options
        players = ["media3", "live"] if opt.player == "both" else [opt.player]
        mode = opt.mode
        cycles = opt.cycles or {"switch": 10, "cold": 3, "resume": 50, "offline": 20, "rapid": 5}.get(mode, 1)
        seconds = opt.seconds or {"sweep": 10, "steady": 120, "continuous": 43200, "tour": 43200}.get(mode, 3)
        if mode in ("switch", "rapid", "tour"):
            check(len(self.names) >= 2, "need-two-streams")
        if mode == "sweep":
            seconds = max(10, seconds)
        for r in range(cycles):
            self.round = r + 1
            for player in (players if r % 2 == 0 else players[::-1]):
                self.device.stop()
                self.select(player)
                indexes = range(len(self.names)) if mode == "sweep" else [0]
                for index in indexes:
                    check(not opt.stop_file.exists(), "stop-requested")
                    self.latest = {}
                    self.emit("begin", player=player, stream=index + 1, round=self.round)
                    try:
                        if mode == "disconnect":
                            self.disconnect(player)
                            continue
                        if mode in ("offline", "fallback"):
                            self.trial(player, 0, 2, "before-loss")
                            self.offline(player)
                        if mode == "low-power":
                            check(self.alt, "no-alternate")
                            self.select(player, True)
                        action = {"cold": "cold", "low-power": "alternate"}.get(mode, "play")
                        self.trial(player, index, 3 if mode == "tour" else seconds, action)
                        if mode == "switch":
                            self.trial(player, 1, seconds, "switch")
                            self.trial(player, 0, seconds, "switch")
                        elif mode in ("rapid", "resume"):
                            self.trial(player, 0, seconds, mode)
                        elif mode == "tour":
                            self.tour(player, seconds)
                    except Failure as error:
                        self.errors += 1
                        self.emit("error", player=player, stream=index + 1, round=self.round,
                                  reason=str(error), **self.latest)
                        if mode != "sweep" or str(error) in ("stop-requested", "process-changed",
                                                             "adb-failed", "adb-unavailable"):
                            raise
                    finally:
                        self.device.stop()
        self.emit("summary", **summarize(self.rows), failures=self.errors)
        check(not self.errors, "incomplete-sweep")

    def tour(self, player, seconds):
        token = self.status().get("benchSession")
        self.device.stop()
        self.device.api("tour/start", {"duration": 20})
        pending = None
        def initial():
            nonlocal pending
            pending = self.status()
            if not pending["tourActive"] or pending["streamName"] != self.names[0]:
                return False
            moving(pending, player, self.names[0], old=token, guard=self.guard)
            return fresh_session(pending, token)
        until(12, initial, lambda: startup_reason(pending, self.names[0], "tour-start-timeout"))
        begin = switched = progress = heartbeat = clock()
        cpu = self.device.cpu()
        index, attempt, last, visits = -1, None, 0, 0
        while (clock() - begin < seconds or visits < 2 or not last
               or (self.guard is not None and self.guard.pending is not None)):
            time.sleep(1)
            s = self.status()
            now = clock()
            check(s["tourActive"] and now - switched < 30, "tour-stalled")
            if index < 0 or s["streamName"] != self.names[index]:
                check(self.guard is None or self.guard.pending is None, "overflow-recovery-interrupted")
                check(index < 0 or last > 1, "tour-no-motion")
                index = (index + 1) % len(self.names)
                check(s["streamName"] == self.names[index], "tour-order")
                switched = progress = now
                last = 0
            if not moving(s, player, self.names[index], old=token, starting=not last, guard=self.guard):
                check(now - switched < 12 and not last, startup_reason(s, self.names[index], "tour-no-motion"))
                continue
            if not last:
                check(s["benchSession"] != token, "unchanged-session")
                token, visits = s["benchSession"], visits + 1
                attempt = s["playback"].get("benchAttempt")
                self.emit("visit", player=player, stream=index + 1, visit=visits, **self.latest)
            count = s["playback"]["totalFrames"]
            check(s["playback"].get("benchAttempt") == attempt, "attempt-replaced")
            check(s["benchSession"] == token and count >= last, "tour-restarted")
            if count > last:
                progress, last = now, count
            check(now - progress < 5, "tour-stale-output")
            if now - heartbeat >= 30:
                check(self.device.shell("pidof", PACKAGE) == self.device.pid, "process-changed")
                current = self.device.cpu()
                rate = None if cpu is None or current is None else round((current - cpu) / (now - heartbeat), 3)
                self.emit("heartbeat", player=player, stream=index + 1, seconds=round(now - begin),
                          cpuTicksPerSecond=rate, pssKiB=self.device.pss(), **self.latest)
                heartbeat, cpu = now, current
        self.emit("tour-complete", player=player, visits=visits, seconds=round(clock() - begin))


def summarize(rows):
    medians = {}
    for player in ("media3", "live"):
        group = [row for row in rows if row["player"] == player]
        if not group:
            continue
        values = {"trials": len(group)}
        for key in ("firstMotionMs", "observedMs", "maxFrameGapMs", "cpuTicksPerSecond", "pssKiB", "outputPerSecond"):
            samples = [r.get(key) for r in group]
            values[key] = statistics.median(samples) if None not in samples else None
        medians[player] = values
    return {"medians": medians}


def suite_stages(short_endurance):
    if not short_endurance:
        return SUITE
    return SUITE[:8] + (("continuous", 1, 10800), ("tour", 1, 3600))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--mode", required=True, choices=MODES)
    parser.add_argument("--player", choices=("both", "media3", "live"), default="both")
    parser.add_argument("--profile", choices=("standard", "short", "long"), default="standard")
    parser.add_argument("--config", help="private JSON file or - for stdin; default uses synthetic streams")
    parser.add_argument("--fixture-dir", type=Path, help="only disconnect: dedicated fixture under build/hardware")
    parser.add_argument("--cycles", type=int)
    parser.add_argument("--seconds", type=int)
    parser.add_argument("--output", required=True, help="new private JSONL file")
    parser.add_argument("--stop-file", type=Path, default=HARDWARE / "tv-bench.stop")
    parser.add_argument("--from-step", type=int, default=1, choices=range(1, len(SUITE) + 1))
    parser.add_argument("--through-step", type=int, default=len(SUITE), choices=range(1, len(SUITE) + 1))
    parser.add_argument("--tolerate-overflow", action="store_true",
                        help="Live suite steps 9-10 only: require recovery after isolated overflows")
    parser.add_argument("--short-endurance", action="store_true",
                        help="Live suite: 3 hours continuous then 1 hour touring")
    args = parser.parse_args()
    if args.short_endurance and (args.mode != "suite" or args.player != "live" or
                                 args.from_step != 9 or args.through_step != 10):
        parser.error("--short-endurance requires --mode suite --player live --from-step 9 --through-step 10")
    if args.tolerate_overflow and (args.mode != "suite" or args.from_step < 9 or args.player != "live"):
        parser.error("--tolerate-overflow requires --mode suite --from-step 9 or 10 --player live")
    if (args.mode == "disconnect") != bool(args.fixture_dir) or (args.fixture_dir and args.config):
        parser.error("disconnect requires an isolated synthetic --fixture-dir and no private config")
    if not (1 <= (args.cycles if args.cycles is not None else 1) <= 1000 and
            1 <= (args.seconds if args.seconds is not None else 1) <= 86400):
        parser.error("invalid positive trial count or duration")
    if args.mode == "suite" and (args.cycles or args.seconds or args.from_step > args.through_step):
        parser.error("suite uses fixed cycles and seconds; choose an ordered step range")
    def interrupted(*_):
        raise KeyboardInterrupt
    signal.signal(signal.SIGTERM, interrupted)
    HARDWARE.mkdir(parents=True, exist_ok=True)
    lock = (HARDWARE / "tv-bench.lock").open("a")
    try:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except BlockingIOError:
        sys.exit("another bench run is active")
    try:
        fd = os.open(args.output, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    except OSError:
        sys.exit("cannot create new output")
    with os.fdopen(fd, "w") as out:
        def emit(event, **fields):
            line = json.dumps(dict(event=event, time=int(time.time()), mode=args.mode,
                                   profile=args.profile, **fields), sort_keys=True, allow_nan=False)
            print(line, file=out, flush=True)
            os.fsync(out.fileno())
            try:
                print(line, flush=True)
            except BrokenPipeError:
                pass  # a closed progress pipe must not discard the durable measurement
        try:
            device = Bench(args.serial, args.profile)
            suite = Suite(device, args, emit)
            check(not args.stop_file.exists(), "stop-requested")
            try:
                device.connect()
                if args.mode == "suite":
                    requested = args.player
                    for step, (mode, cycles, seconds) in enumerate(suite_stages(args.short_endurance), 1):
                        if not args.from_step <= step <= args.through_step:
                            continue
                        if step >= 9 and requested == "media3":
                            continue
                        args.mode, args.cycles, args.seconds = mode, cycles, seconds
                        args.player = "live" if step >= 9 else requested
                        emit("stage", step=step, player=args.player, cycles=cycles, seconds=seconds,
                             tolerateOverflow=args.tolerate_overflow)
                        suite.rows.clear()
                        suite.run()
                    args.mode = "suite"
                else:
                    suite.run()
            finally:
                device.close()
        except (Exception, KeyboardInterrupt) as error:
            emit("failed", reason=str(error) if isinstance(error, Failure) else type(error).__name__)
            return 1
        emit("complete")
        return 0


if __name__ == "__main__":
    sys.exit(main())
