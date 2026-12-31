#!/usr/bin/env bash
# Only for a disposable emulator. See docs/design/emulator-tests.md.
set -euo pipefail

die() { echo "FAIL: $*" >&2; exit 1; }
[[ ${1:-} == --disposable-emulator && -n ${2:-} && $# -le 3 ]] ||
    die 'usage: ANDROID_SERIAL=emulator-N live-benchmark.sh --disposable-emulator DEBUG_APK|--installed [--existing-fixture]'
[[ -z ${3:-} || $3 == --existing-fixture ]] || die "invalid fixture option"
[[ ${ANDROID_SERIAL:-} =~ ^emulator-[0-9]+$ ]] || die "explicit emulator serial required"
RUNS=${RUNS:-3}
STEADY_SECONDS=${STEADY_SECONDS:-15}
PROFILE=${PROFILE:-standard}
LIVE_FIRST=${LIVE_FIRST:-0}
USE_ADB_REVERSE=${USE_ADB_REVERSE:-0}
[[ $USE_ADB_REVERSE =~ ^[01]$ ]] || die "invalid USE_ADB_REVERSE"
[[ $LIVE_FIRST =~ ^[01]$ ]] || die "invalid LIVE_FIRST"
[[ $RUNS =~ ^[1-9][0-9]?$ && $STEADY_SECONDS =~ ^[1-9][0-9]{0,3}$ && $STEADY_SECONDS -ge 5 ]] ||
    die "invalid trial count or steady interval (minimum 5 seconds)"
[[ $PROFILE =~ ^(standard|short|long)$ ]] || die "invalid buffer profile"
adb() { command adb -s "$ANDROID_SERIAL" "$@"; }
qemu() { [[ $(adb shell getprop "$1" | tr -d '\r') == 1 ]]; }
qemu ro.kernel.qemu || qemu ro.boot.qemu || die "not a verified emulator"

# Use a private fixture and port forward unless explicitly borrowing an existing fixture.
owned=0
if [[ ${3:-} != --existing-fixture ]]; then
    FAKE_GO2RTC_DIR=$(mktemp -d)
    owned=1
fi
source "$(dirname "${BASH_SOURCE[0]}")/lib/common.sh"
port=""
reversed=()
cleanup() {
    local remote
    if [[ -n ${port:-} ]]; then
        if [[ -n $CODE ]]; then
            http "${AUTH[@]}" -X POST "$BASE/api/stop" >/dev/null
            post_json /api/settings '{"player":"media3"}' >/dev/null
        fi
        adb forward --remove "tcp:$port" || true
    fi
    for remote in "${reversed[@]}"; do
        adb reverse --remove "$remote" || true
    done
    if ((owned)); then
        fake stop || true
        rm -rf "$FAKE_GO2RTC_DIR"
    fi
    rm -rf "$WORK"
}
trap cleanup EXIT
if ((owned)); then
    fake start || die "loopback fixture failed"
fi
[[ -f $EVENTS ]] || die "missing fixture event log"
if ((USE_ADB_REVERSE)); then
    for remote in tcp:8554 tcp:1984; do
        adb reverse --no-rebind "$remote" "$remote" || die "cannot reserve $remote on emulator"
        reversed+=("$remote")
    done
    GO2RTC=http://127.0.0.1:1984
fi
if [[ $2 != --installed ]]; then
    adb install -r -g "$2" >/dev/null || die "APK installation failed"
fi
port=$(adb forward tcp:0 tcp:9090 | tr -d '\r')
[[ $port =~ ^[0-9]+$ ]] || die "ADB did not assign a port"
# RequestGuard checks the server port in Host. Redirect only the TCP connection.
curl() { command curl --noproxy '*' --connect-to "127.0.0.1:9090:127.0.0.1:$port" "$@"; }
keep_awake
launch --es debug_buffer_profile "$PROFILE" || die "server did not start"
CODE=$(read_code) || die "debug build required"
AUTH=(-H "X-Access-Code: $CODE")
wait_until 90 status_is displayAttached true || die "display did not attach"
pid=$(app_pid)
[[ $pid =~ ^[0-9]+$ ]] || die "no single app process"

ok() { [[ $1 == 200 ]] || die "$2 returned HTTP $1"; }
stop() {
    ok "$(http "${AUTH[@]}" -X POST "$BASE/api/stop")" stop
    wait_until 30 status_is playback.player null || die "decoder still active"
}
select_player() {
    ok "$(post_json /api/settings "{\"player\":\"$1\",\"lowPower\":false}")" settings
    wait_until 20 status_is player "$1" || die "player preference not saved"
}
stop
ok "$(post_json /api/burn-in/toggle '{"enabled":false}')" burn-in
ok "$(post_json /api/cameras "$CAMERAS")" cameras

ticks() {
    adb shell "run-as $PKG cat /proc/$pid/stat" 2>/dev/null |
        awk 'NF >= 15 && $14 ~ /^[0-9]+$/ && $15 ~ /^[0-9]+$/ { print $14 + $15 }' || true
}
trial() {
    local start offset before after pss
    echo "trial $round/$RUNS: $1 ($PROFILE)" >&2
    select_player "$1"
    offset=$(wc -l < "$EVENTS")
    ok "$(play cam1)" play
    wait_until 90 native_motion "$1" cam1 1 || die "$1: no moving output (actual player: $(json playback.player))"
    cp "$WORK/body" "$WORK/start"
    before=$(ticks)
    start=$(date +%s%N)
    sleep "$STEADY_SECONDS"
    after=$(ticks)
    local elapsed=$(( $(date +%s%N) - start ))
    ok "$(http "${AUTH[@]}" "$BASE/api/status")" status
    cp "$WORK/body" "$WORK/end"
    pss=$(adb shell dumpsys meminfo "$pid" | awk '
        /TOTAL PSS:/ {for (i=1;i<NF;i++) if ($i=="PSS:") p=$(i+1)}
        $1=="TOTAL" && $2 ~ /^[0-9]+$/ {p=$2}
        END {print p}' || true)
    [[ $(app_pid) == "$pid" ]] || die "app process changed"
    stop
    closed() {
        tail -n "+$((offset+1))" "$EVENTS" > "$WORK/events"
        grep -q ' close cam1' "$WORK/events"
    }
    wait_until 30 closed || die "RTSP reader did not close"
    python3 "$CI_DIR/live_results.py" "$WORK" "$1" "$PROFILE" "$elapsed" "$before" "$after" "$pss" |
        tee -a "$WORK/results"
}
for ((round=1; round<=RUNS; round++)); do
    if (((round + LIVE_FIRST) % 2)); then trial media3; trial live; else trial live; trial media3; fi
done

# Force a genuine RTSP failure without disturbing either publisher.
select_player live
ok "$(play missing)" play
wait_until 60 status_is playback.player media3 || die "live did not hand off to Media3"
[[ $(json player) == live && $(json streamName) == missing ]] || die "fallback changed preference or camera"
wait_log 'Live failed for missing, using media3' 15 || die "missing live failure event"
stop
echo "live -> Media3 fallback verified" >&2
python3 "$CI_DIR/live_results.py" "$WORK/results"
