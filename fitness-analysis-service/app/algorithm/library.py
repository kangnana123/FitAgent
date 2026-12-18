from __future__ import annotations

import json
from functools import lru_cache
from pathlib import Path
from app import ROOT

FILE = ROOT / "src/main/resources/fitness/library" / "exercises.json"
METRICS = ("depth", "trunk_lean", "tempo", "bar_path", "knee_travel", "hip_extension", "knee_valgus", "symmetry",
           "rep_count", "pause", "velocity_loss", "ground_contact", "pelvis_drop")
VIEWS = ("side", "front", "back", "oblique")


@lru_cache(maxsize=4)
def load(path: Path = FILE) -> dict:
    """The library json, read once."""
    return json.loads(Path(path).read_text(encoding="utf8"))


def exercises(lib: dict | None = None) -> dict[str, dict]:
    """id -> exercise."""
    return {e["id"]: e for e in (lib or load())["exercises"]}

def valid_metrics(exercise: dict, view: str) -> list[str]:
    """The metric keys a 2D video from `view` can measure for this exercise (exercises.json `views`)."""
    return list((exercise.get("views") or {}).get(view, []))
