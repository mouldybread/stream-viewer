#!/usr/bin/env bash
# Optional real RTP/SDP integration test. No Android device or ADB calls.
set -euo pipefail
cd "$(dirname "$0")/../.."
root=$PWD
server=$(realpath "$(command -v "${MEDIAMTX_BIN:-mediamtx}")")
work=$(mktemp -d)
pids=()
cleanup() {
    for (( i=${#pids[@]} - 1; i >= 0; i-- )); do
        kill "${pids[i]}" 2>/dev/null || true
        wait "${pids[i]}" 2>/dev/null || true
    done
    rm -rf "$work"
}
trap cleanup EXIT
(cd "$work" && exec "$server" "$root/scripts/ci/live-jvm.yml") >"$work/server.log" 2>&1 &
pids+=("$!")
ready() {
    for _ in {1..120}; do
        grep -Fq "$1" "$work/server.log" && return 0
        kill -0 "${pids[0]}" 2>/dev/null || break
        sleep 0.25
    done
    tail -30 "$work/server.log"
    return 1
}
ready "127.0.0.1:18554"
for name in avc hevc; do
    encoder=(-c:v libx264 -threads 1 -profile:v baseline)
    if [[ "$name" == hevc ]]; then
        encoder=(-c:v libx265 -x265-params pools=1:frame-threads=1:log-level=error)
    fi
    ffmpeg -nostdin -loglevel error -re -f lavfi -i testsrc2=size=640x360:rate=15 \
        "${encoder[@]}" -preset ultrafast -tune zerolatency -g 15 -pix_fmt yuv420p \
        -f rtsp -rtsp_transport tcp "rtsp://127.0.0.1:18554/$name" &
    pids+=("$!")
    ready "is publishing to path '$name'"
done
SV_LOOPBACK_VIDEO=1 bash gradlew :app:testDebugUnitTest --tests '*LiveIntegrationTest' --rerun
