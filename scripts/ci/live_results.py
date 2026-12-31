"""Validate one synthetic playback trial or summarize a complete alternating run."""
import json
import sys
from pathlib import Path
from statistics import median


def require(condition, message):
    if not condition:
        raise SystemExit("FAIL: " + message)


def trial(folder, player, profile, elapsed, before, after, pss):
    work = Path(folder)
    events = [line.split()[1:] for line in (work / "events").read_text().splitlines()]
    require(events == [["open", "cam1"], ["close", "cam1"]], "expected exactly one cam1 session")
    samples = []
    for name in ("start", "end"):
        status = json.loads((work / name).read_text())
        sample = status["playback"]
        require(status["player"] == sample["player"] == player and status["playing"]
                and status["streamName"] == "cam1", "player or camera changed")
        require(sample["firstMotionMs"] is not None and sample["totalFrames"] >= 2,
                "no advancing output timestamp")
        require(sample["reconnects"] == 0 and sample["queueOverflows"] == 0,
                "reconnect or queue overflow")
        samples.append(sample)
    start, end = samples
    frames = end["totalFrames"] - start["totalFrames"]
    require(frames > 0 and start["firstMotionMs"] == end["firstMotionMs"], "stalled or restarted")
    seconds = int(elapsed) / 1e9
    cpu = None
    if before.isdigit() and after.isdigit() and int(after) >= int(before):
        cpu = round((int(after) - int(before)) / seconds, 3)
    return dict(end, profile=profile if player == "media3" else None,
                outputPerSecond=round(frames / seconds, 2),
                cpuTicksPerSecond=cpu, pssKiB=int(pss) if pss.isdigit() else None)


def summarize(rows):
    medians = {}
    for player in ("media3", "live"):
        group = [row for row in rows if row["player"] == player]
        require(group and len(group) * 2 == len(rows), "incomplete pairs")
        values = {}
        for key in ("firstMotionMs", "cpuTicksPerSecond", "pssKiB", "outputPerSecond", "maxFrameGapMs"):
            samples = [row[key] for row in group]
            values[key] = median(samples) if None not in samples else None
        medians[player] = values
    base, live = medians["media3"], medians["live"]
    gains = {}
    for key in ("firstMotionMs", "cpuTicksPerSecond", "pssKiB"):
        gains[key] = (round(100 * (1 - live[key] / base[key]), 2)
                      if base[key] and live[key] is not None else None)
    return dict(pairs=len(rows) // 2, medians=medians, liveReductionPercent=gains)


if __name__ == "__main__":
    if len(sys.argv) == 2:
        result = summarize([json.loads(line) for line in Path(sys.argv[1]).read_text().splitlines()])
    else:
        result = trial(*sys.argv[1:])
    print(json.dumps(result, sort_keys=True))
