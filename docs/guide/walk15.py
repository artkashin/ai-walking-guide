"""15 virtual minutes in Odense. No device, cloud, account, or real-time waits."""
import argparse
import csv
import json
import math
import random
import subprocess
from dataclasses import dataclass, field
from itertools import pairwise
from pathlib import Path

from noise import detect
from replay import ROOT, PLACES, Offer, Walk

HERE = Path(__file__).resolve().parent
ANCHORS = json.loads((ROOT / "live/odense/track.json").read_text())["anchors"]
# Editorial and duration fixtures, not measured TTS lengths. No forced launch times.
SCRIPTS = {
    "odense:visit:1138070": (4, 134),
    "wd:Q1522203": (2, 0),
    "wd:Q490485": (5, 150),
    "odense:visit:633857": (4, 95),
    "wd:Q492584": (4, 100),
    "odense:visit:638996": (5, 80),
}
HZ = 50
DURATION = 900


def distance(p, q):
    # Local tangent plane near central Odense.
    return math.hypot((p["lat"] - q["lat"]) * 111200, (p["lon"] - q["lon"]) * 63200)


def fix(meters, rng):
    for p, q in pairwise(ANCHORS):
        length = distance(p, q)
        if meters <= length:
            return {k: p[k] + (q[k] - p[k]) * meters / length + rng.uniform(-1.5, 1.5) / scale
                    for k, scale in (("lat", 111200), ("lon", 63200))}
        meters -= length
    raise ValueError("outside track")


def arrivals(before, point, last, since):
    if not before or (last and (since < 60 or distance(last, point) < 25)):
        return []
    return [Offer(key, score) for key, (score, _) in SCRIPTS.items()
            if PLACES[key]["facts"] and max(distance(PLACES[key], p) for p in (before, point)) <= 65]


def explicit_command(transcript, confidence, final):
    # Proposed policy only for destructive or pausing commands during narration.
    # A speech-start event or an incomplete ASR hypothesis never invokes control().
    if not final or confidence < .85:
        return None
    phrase = " ".join(transcript.casefold().replace(",", " ").strip(" .!?").split())
    return {"гид пауза": "pause", "гид продолжай": "resume", "гид пропусти": "skip"}.get(phrase)


@dataclass
class Result:
    fixes: list = field(default_factory=list)
    started: list = field(default_factory=list)
    finished: list = field(default_factory=list)
    overlaps: list = field(default_factory=list)
    commands: list = field(default_factory=list)
    active_noise: int = 0


def simulate(runs, seed=10, speed=.90, control=False):
    rng, walk, result = random.Random(seed), Walk(), Result()
    starts = {a for a, _ in runs}
    ends = {b for _, b in runs}
    # These are transcript fixtures, independent of the wordless noise track.
    hypotheses = {20: ("гид пауза", .99, False), 35: ("пауза", .97, True),
                  50: ("гид пропусти", .41, True), 60: ("гид, пауза в разговоре", .98, True)}
    if control:
        hypotheses.update({70: ("Гид, пауза!", .98, True), 80: ("Гид, продолжай", .99, True)})
    last = point = reservation = None
    last_start, quiet_until, talking = -100, 0, False
    offers, encountered = [], set()
    for frame in range(DURATION * HZ + 1):
        now = frame / HZ
        if frame in starts:
            talking = True
            result.active_noise += int(bool(walk.active) and not walk.blocked())
        if frame in ends:
            talking, quiet_until = False, now + 1.8
        if frame % (HZ * 2) == 0:
            previous, point = point, fix(172 + speed * now, rng)
            offers = arrivals(previous, point, last, now - last_start)
            result.fixes.append((now, point["lat"], point["lon"]))
        if now in hypotheses:
            action = explicit_command(*hypotheses[now])
            if action:
                result.commands.append((now, action, walk.active, walk.position))
                walk.control(action)
        if walk.active and frame % (HZ * 2) == 0:
            for o in offers:
                pair = (walk.active, o.key)
                if o.score >= 3 and o.key != walk.active and o.key not in walk.outcomes and pair not in encountered:
                    result.overlaps.append((now, *pair, walk.position))
                    encountered.add(pair)
        # Re-evaluate only currently present candidates. A stale waiting ticket cannot start another POI.
        remaining = [o for o in offers if o.key not in walk.outcomes and o.score >= 3]
        if reservation and not any(o.key == reservation[0] for o in remaining):
            reservation = None
        if not walk.active and remaining and reservation is None:
            reservation = (min(remaining, key=lambda o: (-o.score, o.key)).key, now)
        allowed = [o for o in offers if not reservation or o.key == reservation[0]]
        prior = (walk.active, walk.attempt, walk.position)
        decision = walk.choose(allowed, busy_hint=talking or now < quiet_until,
                               waiting_s=now - reservation[1] if reservation else 0)
        if prior[0]:
            assert (walk.active, walk.attempt, walk.position) == prior, "switched mid-story"
        if decision == "play":
            assert len(result.started) == len(result.finished), "two voices"
            last, last_start, reservation = point, now, None
            result.started.append((now, walk.active))
        if walk.active and not walk.blocked() and frame < DURATION * HZ:
            key = walk.active
            position = walk.position + 1000 // HZ
            done = position == SCRIPTS[key][1] * 1000
            walk.player(walk.attempt, position, final_chunk_done=done)
            if done:
                assert walk.outcomes[key] == "completed"
                result.finished.append(((frame + 1) / HZ, key))
            else:
                assert walk.position == position and walk.active == key
    assert len(result.fixes) == 451
    assert {key for _,key in result.finished} == {key for key,(score,_) in SCRIPTS.items() if score >= 3}
    assert result.overlaps and all(pos > 0 for _, _, _, pos in result.overlaps)
    assert not runs or result.active_noise > 0
    assert [k for _, k in result.started] == [k for _, k in result.finished]
    assert len(walk.outcomes) == len(result.started)
    for (start, key), (end, _) in zip(result.started, result.finished):
        extra = 10 if control and start < 70 < end else 0
        assert abs(end - start - SCRIPTS[key][1] - extra) < .001, "missing or repeated audio"
    assert len(result.commands) == (2 if control else 0)
    if control:
        assert result.commands[0][2] and result.commands[0][2:] == result.commands[1][2:]
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--csv", type=Path, help="write the 451 synthetic GPS samples")
    parser.add_argument("--sweep", action="store_true", help="repeat with 100 noise, speed and GPS combinations")
    args = parser.parse_args()
    runs = detect()
    result = simulate(runs)
    check = simulate(runs, control=True)
    clean = simulate([])
    assert [key for _, key in clean.finished] == [key for _, key in result.finished]
    assert [key for _, key in check.finished] == [key for _, key in result.finished]
    assert check.finished[0][0] == result.finished[0][0] + 10
    assert result.overlaps[0][1:3] == (result.started[0][1], result.started[1][1])
    assert result.overlaps[1][1:3] == (result.started[1][1], result.started[2][1])
    assert all(result.finished[i][0] <= result.started[i + 1][0] for i in range(len(result.started)-1))
    print("Clean starts:", clean.started)
    print("VAD bursts, frames, bursts during playback:", len(runs), sum(b-a for a,b in runs), result.active_noise)
    print("Control:", check.commands)
    for (start, key), (end, _) in zip(result.started, result.finished):
        print(start, end, PLACES[key]["title"])
    print("Overlaps:", result.overlaps)
    if args.csv:
        with args.csv.open("w", newline="") as output:
            writer = csv.writer(output)
            writer.writerow(["second", "latitude", "longitude"])
            writer.writerows(result.fixes)
    # Feed the first second of VAD edges after the first launch into the shipping JS.
    launch = round(result.started[0][0] * HZ)
    edges = [event for a, b in runs for when, event in
             ((a, "input_audio_buffer.speech_started"), (b, "input_audio_buffer.speech_stopped"))
             if launch <= when < launch + HZ]
    if args.sweep:
        tests = overlaps = completed = 0
        for activity in (runs, detect(seed=39, mode=3)):
            for velocity in (.83, .85, .87, .90, .93):
                for seed in range(10, 20):
                    trial = simulate(activity, seed, velocity)
                    tests += 1
                    overlaps += len(trial.overlaps)
                    completed += len(trial.finished)
        print("Walks / encounters during speech / completions:", tests, overlaps, completed)
    subprocess.run(["node", str(HERE / "probe_hub.cjs")], input=json.dumps(edges), text=True, check=True)
