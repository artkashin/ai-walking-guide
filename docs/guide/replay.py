"""Executable examples for the proposed guide. No Android, network, clock or AI."""
from dataclasses import dataclass, field, replace
import json
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]
PLACES = {p["id"]: p for p in json.loads(
    (ROOT / "app/src/main/assets/places/odense.json").read_text(encoding="utf-8")
)["places"]}


@dataclass(frozen=True)
class Offer:
    # Input from discovery and editorial review. Scores are fixtures.
    key: str
    score: int
    ready: bool = True   # reviewed script with supporting evidence
    near: bool = True    # two valid fixes, proximity and spacing checks passed
    relevance: int = 3
    visible: bool = False  # confirmed detail on a fresh matching frame
    goal: bool = False


MUSEUM = Offer("wd:Q490485", 4)
BOAT = Offer("odense:visit:638996", 5)


@dataclass
class Walk:
    outcomes: dict = field(default_factory=dict)  # canonical place -> durable outcome
    active: str = ""
    attempt: int = 0
    position: int = 0
    output: bool = True
    paused: bool = False
    answering: bool = False
    ended: bool = False

    def blocked(self):
        if self.ended:
            return "ended"
        if self.paused:
            return "paused"
        if self.answering:
            return "dialogue"
        if not self.output:
            return "no_output"
        return ""

    def choose(self, offers, *, busy_hint=False, waiting_s=0):
        # waiting_s comes from the original reservation, never from the latest hint.
        if self.blocked():
            return self.blocked()
        if self.active:
            return "continue"
        nearby = [o for o in offers if o.near and o.key not in self.outcomes]
        if not nearby:
            return "no_new_place"
        interesting = [o for o in nearby if 3 <= o.score <= 5]
        if not interesting:
            return "editor_silence"
        ready = [o for o in interesting if o.ready]
        if not ready:
            return "no_script"
        pick = min(ready, key=lambda o: (-o.score, -o.relevance, -o.visible, -o.goal, o.key))
        if busy_hint and waiting_s < 12:
            return "wait_for_gap"
        self.active, self.position = pick.key, 0
        self.attempt += 1
        return "play"

    def control(self, command):
        if self.ended:
            return
        before = self.blocked()
        if command == "stop":
            self.ended, self.active = True, ""
        elif command == "skip":
            if self.active:
                self.outcomes[self.active] = "skipped"
                self.active = ""
        elif command in ("pause", "resume"):
            self.paused = command == "pause"
        elif command in ("question", "answer_done"):
            self.answering = command == "question"
        elif command in ("audio_lost", "audio_back"):
            self.output = command == "audio_back"
        else:
            raise ValueError(command)
        if self.active and before and not self.blocked():
            self.attempt += 1  # fresh player token, same script and bookmark

    def player(self, token, position_ms, *, final_chunk_done=False):
        if not self.active or self.blocked() or self.attempt != token:
            return
        if position_ms <= 0 or position_ms < self.position:
            return
        self.position = position_ms
        if final_chunk_done:
            self.outcomes[self.active] = "completed"
            self.active = ""


class Examples(unittest.TestCase):
    def test_silent_two_hours(self):
        # Sparse fixture. Each tick supplies already qualified arrivals, never a user command.
        walk = Walk()
        events = {30: [MUSEUM], 1800: [Offer("odense:visit:1138070", 2)], 3600: [MUSEUM], 7130: [BOAT]}
        starts, ends = [], []
        for second in range(7201):
            decision = walk.choose(events.get(second, []))
            if decision == "play":
                self.assertTrue(PLACES[walk.active]["facts"])
                starts.append((second, walk.active))
            if second == 1800:
                self.assertEqual(decision, "editor_silence")
            if walk.active and second - starts[-1][0] == 40:
                ends.append((second, walk.active))
                walk.player(walk.attempt, 40000, final_chunk_done=True)
        self.assertEqual(starts, [(30, MUSEUM.key), (7130, BOAT.key)])
        self.assertEqual(ends, [(70, MUSEUM.key), (7170, BOAT.key)])
        self.assertEqual(walk.outcomes, {MUSEUM.key: "completed", BOAT.key: "completed"})

    def test_busy_hints_have_a_deadline(self):
        walk = Walk()
        for elapsed in range(12):
            self.assertEqual(walk.choose([MUSEUM], busy_hint=True, waiting_s=elapsed), "wait_for_gap")
        self.assertEqual(walk.choose([MUSEUM], busy_hint=True, waiting_s=12), "play")
        walk = Walk()
        walk.control("question")
        self.assertEqual(walk.choose([MUSEUM], busy_hint=True, waiting_s=20), "dialogue")
        walk.control("answer_done")
        self.assertEqual(walk.choose([MUSEUM], busy_hint=True, waiting_s=21), "play")

    def test_fresh_image_breaks_a_tie_without_becoming_a_trigger(self):
        planned = replace(MUSEUM, goal=True)
        other = replace(BOAT, score=4, visible=True)
        walk = Walk()
        walk.choose([planned, other])
        self.assertEqual(walk.active, BOAT.key)
        for unseen in (replace(other, visible=False), replace(other, near=False)):
            walk = Walk()
            walk.choose([unseen, planned])
            self.assertEqual(walk.active, MUSEUM.key)

    def test_detour_and_return(self):
        walk = Walk()
        planned = replace(MUSEUM, goal=True)
        walk.choose([planned, BOAT])
        self.assertEqual(walk.active, BOAT.key)
        self.assertEqual(walk.choose([planned]), "continue")
        walk.player(walk.attempt, 30000, final_chunk_done=True)
        walk.choose([planned, BOAT])
        self.assertEqual(walk.active, planned.key)

    def test_editor_and_missing_material(self):
        walk = Walk()
        for score in (1, 2):
            self.assertEqual(walk.choose([replace(MUSEUM, score=score)]), "editor_silence")
        self.assertEqual(walk.choose([replace(BOAT, ready=False)]), "no_script")
        walk.choose([replace(BOAT, ready=False), replace(MUSEUM, score=3)])
        self.assertEqual(walk.active, MUSEUM.key)

    def test_stale_location_prevents_start_only(self):
        walk = Walk()
        self.assertEqual(walk.choose([replace(MUSEUM, near=False)]), "no_new_place")
        self.assertEqual(walk.choose([MUSEUM]), "play")
        self.assertEqual(walk.choose([]), "continue")
        walk.player(walk.attempt, 100)
        self.assertFalse(walk.outcomes)

    def test_interruption_and_reconnect_in_either_order(self):
        for first, last in [("answer_done", "audio_back"), ("audio_back", "answer_done")]:
            walk = Walk()
            walk.choose([MUSEUM])
            old = walk.attempt
            walk.player(old, 17000)
            walk.control("question")
            walk.control("audio_lost")
            walk.control(first)
            walk.player(old, 40000, final_chunk_done=True)
            self.assertTrue(walk.blocked())
            walk.control(last)
            self.assertEqual(walk.choose([BOAT]), "continue")
            walk.player(old, 40000, final_chunk_done=True)
            self.assertEqual((walk.position, walk.active), (17000, MUSEUM.key))
            walk.player(walk.attempt, 40000, final_chunk_done=True)
            self.assertEqual(walk.outcomes, {MUSEUM.key: "completed"})

    def test_pause_skip_restore_and_stop(self):
        walk = Walk()
        walk.choose([MUSEUM])
        walk.control("pause")
        walk.control("audio_lost")
        walk.control("audio_back")
        self.assertEqual(walk.choose([BOAT]), "paused")
        walk.control("resume")
        self.assertEqual(walk.choose([BOAT]), "continue")
        old = walk.attempt
        walk.control("skip")
        walk.player(old, 30000, final_chunk_done=True)
        self.assertEqual(walk.outcomes, {MUSEUM.key: "skipped"})
        restored = Walk(outcomes=walk.outcomes.copy())
        self.assertEqual(restored.choose([MUSEUM]), "no_new_place")
        restored.choose([BOAT])
        restored.control("stop")
        restored.control("audio_back")
        self.assertEqual(restored.choose([BOAT]), "ended")
        self.assertNotIn(BOAT.key, restored.outcomes)


if __name__ == "__main__":
    unittest.main(verbosity=2)
