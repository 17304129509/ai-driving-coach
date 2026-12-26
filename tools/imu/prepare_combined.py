#!/usr/bin/env python
"""Build the mixed public-dataset training set for the improved M17 model.

Sources (both openly licensed, both checked for the project's use)
-----------------------------------------------------------------
1. BYD BMI160 dataset (CC BY 4.0, Zenodo 10.5281/zenodo.20807506)
   Car-mounted 6-axis IMU, ~20 Hz, 3 brake trips (56 events) + 7 lane-change trips
   (48 events). Event labels come from the original push-button release.

2. Driving Events database (CC0 1.0, Harvard Dataverse doi:10.7910/DVN/F5JZHF)
   Smartphone (Xiaomi Redmi Note 8 Pro) on the instrument panel, ~8.8 Hz, one driver,
   nine controlled activity runs (Right / Aggressive Right / Left / Aggressive Left /
   Brake / Aggressive Brake / Accelerate / Aggressive Accelerate / Idling).
   The release labels whole activity runs, not event onsets, so event labels are
   derived as **weak supervision**: inside an aggressive run, only intervals that
   actually show the kinematic signature are positive (brake <= -2.7 m/s^2, accel
   >= 2.0 m/s^2, turn |lateral| >= 1.2 m/s^2 or |yaw| >= 0.2 rad/s, each >= 0.4 s).
   Normal runs and the rest of the aggressive runs are labelled normal. This is
   recorded as weak supervision; it is not independent ground truth.

Classes (0..4): normal, harsh_brake, sharp_turn, lane_change, harsh_accel.
CC0 provides no lane-change labels; BYD provides no sharp-turn labels. Every fold
holds out complete sessions. CC0 activity runs are split into four contiguous pieces so
each fold sees a piece of every activity; BYD trips are never split.

Axis mapping for CC0, inferred from label statistics and documented in the manifest:
  longitudinal = -(ACCEL_Z - median), lateral = ACCEL_X - median,
  vertical = ACCEL_Y - median, yaw rate = GYRO_Y.
"""
from __future__ import annotations

import argparse
import json
import sqlite3
from pathlib import Path

import numpy as np
import pandas as pd

TARGET_HZ = 50.0
DT = 1.0 / TARGET_HZ
NORMAL, BRAKE, TURN, LANE, ACCEL = 0, 1, 2, 3, 4
LABEL_NAMES = ["normal", "harsh_brake", "sharp_turn", "lane_change", "harsh_accel"]
FOLDS_COUNT = 4

DEFAULT_BYD_OUT = Path(__file__).resolve().parent / "out"
DEFAULT_CC0_DB = Path(r"E:/project/JS/datasets/driving_events.db")
DEFAULT_OUT = Path(__file__).resolve().parent / "out_mix"

WEAK_MIN_DURATION_S = 0.4


def contiguous_segments(times: np.ndarray, labels: np.ndarray, label: int) -> list[dict]:
    idx = np.where(labels == label)[0]
    segments = []
    if len(idx) == 0:
        return segments
    start = prev = int(idx[0])
    for i in idx[1:]:
        i = int(i)
        if i == prev + 1:
            prev = i
            continue
        segments.append({"label": int(label), "start": float(times[start]), "end": float(times[prev])})
        start = prev = i
    segments.append({"label": int(label), "start": float(times[start]), "end": float(times[prev])})
    return segments


def weak_intervals(mask: np.ndarray, min_duration_s: float) -> list[tuple[int, int]]:
    idx = np.where(mask)[0]
    if len(idx) == 0:
        return []
    min_samples = max(1, int(round(min_duration_s * WEAK_RATE_HZ)))
    intervals = []
    start = prev = int(idx[0])
    for i in idx[1:]:
        i = int(i)
        if i == prev + 1:
            prev = i
            continue
        if prev - start + 1 >= min_samples:
            intervals.append((start, prev))
        start = prev = i
    if prev - start + 1 >= min_samples:
        intervals.append((start, prev))
    return intervals


# Filled by load_cc0(); weak_intervals needs the measured rate (not hard-coded).
WEAK_RATE_HZ = 8.8


def load_cc0(db_path: Path):
    global WEAK_RATE_HZ
    con = sqlite3.connect(db_path)
    df = pd.read_sql_query(
        "select TIME, ACCEL_X, ACCEL_Y, ACCEL_Z, GYRO_X, GYRO_Y, GYRO_Z, CURRENT_SPEED, ACTIVITY "
        "from SENSOR_TABLE",
        con,
    )
    con.close()
    if df.empty:
        raise SystemExit("CC0 driving_events.db is empty")
    first = pd.to_datetime(df["TIME"].iloc[0], format="%H:%M:%S")
    last = pd.to_datetime(df["TIME"].iloc[-1], format="%H:%M:%S")
    span = max(1.0, (last - first).total_seconds())
    rate = len(df) / span
    WEAK_RATE_HZ = rate
    t = np.arange(len(df), dtype=np.float64) / rate

    acc = df[["ACCEL_X", "ACCEL_Y", "ACCEL_Z"]].to_numpy(dtype=np.float64)
    baseline = np.median(acc, axis=0)
    lateral = acc[:, 0] - baseline[0]
    vertical = acc[:, 1] - baseline[1]
    longitudinal = -(acc[:, 2] - baseline[2])
    yaw_rate = df["GYRO_Y"].to_numpy(dtype=np.float64)
    features = np.stack([longitudinal, lateral, vertical, yaw_rate], axis=1)
    activity = df["ACTIVITY"].astype(str).to_numpy()

    # ---- weak event labels inside controlled aggressive runs ----
    labels = np.zeros(len(df), dtype=np.int64)
    aggressive_brake = (activity == "Aggressive Brake") & (longitudinal <= -2.7)
    aggressive_accel = (activity == "Aggressive Accelerate") & (longitudinal >= 2.0)
    aggressive_turn = np.isin(activity, ["Aggressive Left", "Aggressive Right"]) & (
        (np.abs(lateral) >= 1.2) | (np.abs(yaw_rate) >= 0.2)
    )
    for mask, cls in ((aggressive_brake, BRAKE), (aggressive_turn, TURN), (aggressive_accel, ACCEL)):
        for a, b in weak_intervals(mask, WEAK_MIN_DURATION_S):
            labels[a:b + 1] = cls
    # All other rows (normal runs, idle parts of aggressive runs) stay NORMAL.

    grid = np.arange(0.0, float(t[-1]) + 1e-9, DT)
    x_new = np.stack([np.interp(grid, t, features[:, c]) for c in range(4)], axis=1).astype(np.float32)
    nearest = np.clip(np.searchsorted(t, grid, side="left"), 0, len(t) - 1)
    y_new = labels[nearest]

    # Split every activity run into four contiguous pieces (one per fold) to keep
    # each fold's CC0 test set covering all aggressive activities.
    sessions = {}
    starts = [0] + [i for i in range(1, len(activity)) if activity[i] != activity[i - 1]]
    ends = [s - 1 for s in starts[1:]] + [len(activity) - 1]
    for run_idx, (s, e) in enumerate(zip(starts, ends)):
        act = activity[s]
        slug = act.strip().lower().replace(" ", "_")
        t_start, t_end = float(t[s]), float(t[e])
        g0 = int(np.searchsorted(grid, t_start, side="left"))
        g1 = int(np.searchsorted(grid, t_end, side="right"))
        g0 = max(0, min(g0, len(grid)))
        g1 = max(g0, min(g1, len(grid)))
        if g1 - g0 < 2:
            continue
        edges = np.linspace(g0, g1, FOLDS_COUNT + 1, dtype=int)
        for piece in range(FOLDS_COUNT):
            a, b = int(edges[piece]), int(edges[piece + 1])
            if b - a < 2:
                continue
            sid = f"cc0_{slug}_p{piece}"
            xs = x_new[a:b]
            ys = y_new[a:b]
            piece_times = grid[a:b]
            events = []
            for cls in (BRAKE, TURN, ACCEL):
                events += contiguous_segments(piece_times, ys, cls)
            sessions[sid] = {
                "x": xs,
                "y": ys,
                "events": events,
                "duration_seconds": float(piece_times[-1] - piece_times[0]),
                "original_hz": float(rate),
                "meta": {"source": "CC0 Harvard Driving Events", "activity_run": act, "piece": piece},
            }
    return sessions, rate, baseline.tolist()


def load_byd(out_dir: Path):
    sessions = np.load(out_dir / "byd_sessions.npz")
    manifest = json.loads((out_dir / "byd_manifest.json").read_text(encoding="utf-8"))
    result = {}
    for sid, meta in manifest["sessions"].items():
        y_old = sessions[f"{sid}__y"]
        y_new = np.zeros_like(y_old)
        y_new[y_old == 1] = BRAKE
        y_new[y_old == 2] = LANE
        events = []
        for e in meta["events"]:
            if e["label"] == 1:
                events.append({"label": BRAKE, "start": e["start"], "end": e["end"]})
            elif e["label"] == 2:
                events.append({"label": LANE, "start": e["start"], "end": e["end"]})
        result[sid] = {
            "x": sessions[f"{sid}__x"],
            "y": y_new,
            "events": events,
            "duration_seconds": meta["duration_seconds"],
            "original_hz": meta["original_hz"],
            "meta": {"source": "BYD BMI160"},
        }
    return result


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--byd-out", type=Path, default=DEFAULT_BYD_OUT)
    parser.add_argument("--cc0-db", type=Path, default=DEFAULT_CC0_DB)
    parser.add_argument("--out", type=Path, default=DEFAULT_OUT)
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)

    byd = load_byd(args.byd_out)
    cc0, cc0_rate, cc0_baseline = load_cc0(args.cc0_db)
    sessions = {**byd, **cc0}

    arrays = {}
    for sid, s in sessions.items():
        arrays[f"{sid}__x"] = s["x"]
        arrays[f"{sid}__y"] = s["y"]
    np.savez_compressed(args.out / "mix_sessions.npz", **arrays)

    byd_brake = [
        "harsh_braking_20260207_090906",
        "harsh_braking_20260207_091557",
        "harsh_braking_20260207_092312",
    ]
    byd_lane = [
        "lane_change_20260207_064825",
        "lane_change_20260207_065922",
        "lane_change_20260207_070340",
    ]
    cc0_fold = {k: sorted([sid for sid in cc0 if sid.endswith(f"_p{k}")]) for k in range(FOLDS_COUNT)}
    folds = [
        {"name": "fold1", "test": [byd_brake[0], byd_lane[0]] + cc0_fold[0]},
        {"name": "fold2", "test": [byd_brake[1], byd_lane[1]] + cc0_fold[1]},
        {"name": "fold3", "test": [byd_brake[2], byd_lane[2]] + cc0_fold[2]},
        {
            "name": "fold4",
            "test": ["lane_change_20260207_063342", "lane_change_20260207_063914"] + cc0_fold[3],
        },
    ]
    tested = {sid for fold in folds for sid in fold["test"]}
    manifest = {
        "source": "BYD BMI160 (CC BY 4.0) + Harvard Driving Events (CC0 1.0) mixed",
        "license": "BYD: CC BY 4.0 | Harvard Driving Events: CC0 1.0",
        "sources": [
            "BYD Vehicle BMI160 IMU Dataset, Zenodo 10.5281/zenodo.20807506 (CC BY 4.0)",
            "Driving Events, Harvard Dataverse doi:10.7910/DVN/F5JZHF (CC0 1.0)",
        ],
        "label_names": LABEL_NAMES,
        "resampled_hz": TARGET_HZ,
        "cc0_rate_hz": cc0_rate,
        "cc0_baseline": cc0_baseline,
        "weak_supervision": {
            "source": "CC0 Driving Events (activity-run labels)",
            "rule": (
                "inside aggressive runs only: brake <= -2.7, accel >= 2.0, "
                "turn |lateral| >= 1.2 or |yaw| >= 0.2, min duration 0.4 s; everything else normal"
            ),
            "note": "weak, kinematic labels derived from activity-run metadata; not independent GT",
        },
        "note": (
            "BYD ~20 Hz car IMU; CC0 ~8.8 Hz smartphone IMU on the instrument panel. "
            "CC0 times use row-order/estimated rate because only whole seconds are stored. "
            "All features resampled to 50 Hz for window parity; this adds no information."
        ),
        "folds": folds,
        "training_only": sorted(set(sessions) - tested),
        "sessions": {
            sid: {
                "event_type": "mixed",
                "duration_seconds": s["duration_seconds"],
                "original_hz": s["original_hz"],
                "events": s["events"],
                "meta": s["meta"],
            }
            for sid, s in sessions.items()
        },
    }
    (args.out / "mix_manifest.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    total_counts = np.zeros(len(LABEL_NAMES), dtype=np.int64)
    for sid in sorted(sessions):
        s = sessions[sid]
        counts = np.bincount(s["y"], minlength=len(LABEL_NAMES)).tolist()
        total_counts += np.asarray(counts)
        print(f"{sid}: {len(s['x'])} @50Hz, {s['duration_seconds']:.1f}s, classes {counts}, events {len(s['events'])}")
    print("total class counts:", total_counts.tolist())
    print(f"wrote {args.out / 'mix_sessions.npz'}")
    print(f"wrote {args.out / 'mix_manifest.json'}")


if __name__ == "__main__":
    main()
