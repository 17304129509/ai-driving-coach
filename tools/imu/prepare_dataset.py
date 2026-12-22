#!/usr/bin/env python
"""Prepare the public BYD BMI160 IMU dataset for the M17 brake/turn classifier.

Source (CC BY 4.0):
  BYD Vehicle BMI160 IMU Dataset for Harsh Braking and Lane Change Events,
  Zenodo 10.5281/zenodo.20807506, data/processed/imu_samples_clean.csv

What it does
------------
1. loads each session, removes its static gravity/tilt offset (per-session median of
   acc x/y/z, matching the app's world-frame accelerations that already exclude gravity);
2. resamples every session to a 50 Hz grid with linear interpolation so the same window
   length means the same number of samples as Android's 50 Hz IMU (the original logs are
   ~20 Hz, so no new information is created - this is recorded in the manifest);
3. marks 0 normal / 1 harsh brake / 2 lateral (lane change) per sample from event_class;
4. extracts contiguous event intervals and writes a session-level split manifest that the
   trainer and evaluator reuse (sessions never cross splits).

Outputs (default tools/imu/out):
  byd_sessions.npz      per-session resampled features [N,4] + labels [N]
  byd_manifest.json     source, license, sessions, events, folds
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path

import numpy as np
import pandas as pd

NORMAL, BRAKE, LATERAL = 0, 1, 2
TARGET_HZ = 50.0
DT = 1.0 / TARGET_HZ

DEFAULT_CSV = Path(
    r"E:/project/JS/datasets/byd/byd-atto-imu-driving-events/data/processed/imu_samples_clean.csv"
)
DEFAULT_OUT = Path(__file__).resolve().parent / "out"

# Fixed session-level folds: every held-out fold has one brake session (recall source)
# and one lane-change session (negative/background source). Sessions with no labels are
# training-only background.
FOLDS = [
    {"name": "fold1", "test": ["harsh_braking_20260207_090906", "lane_change_20260207_064825"]},
    {"name": "fold2", "test": ["harsh_braking_20260207_091557", "lane_change_20260207_065922"]},
    {"name": "fold3", "test": ["harsh_braking_20260207_092312", "lane_change_20260207_070340"]},
]


def contiguous_segments(times: np.ndarray, labels: np.ndarray, label: int) -> list[dict]:
    idx = np.where(labels == label)[0]
    segments: list[dict] = []
    if len(idx) == 0:
        return segments
    start = prev = int(idx[0])
    for i in idx[1:]:
        i = int(i)
        if i == prev + 1:
            prev = i
            continue
        segments.append(
            {"label": int(label), "start": float(times[start]), "end": float(times[prev])}
        )
        start = prev = i
    segments.append({"label": int(label), "start": float(times[start]), "end": float(times[prev])})
    return segments


def resample_session(t: np.ndarray, x: np.ndarray, y: np.ndarray):
    grid = np.arange(0.0, float(t[-1]) + 1e-9, DT)
    features = np.stack(
        [np.interp(grid, t, x[:, c]) for c in range(x.shape[1])], axis=1
    ).astype(np.float32)
    # nearest label, so an event boundary is not blurred by interpolation
    nearest = np.clip(np.searchsorted(t, grid, side="left"), 0, len(t) - 1)
    labels = y[nearest].astype(np.int64)
    return grid, features, labels


def load(csv_path: Path):
    df = pd.read_csv(csv_path)
    sessions = {}
    for session_id, group in df.groupby("session_id", sort=True):
        g = group.sort_values("t_seconds").reset_index(drop=True)
        t = g["t_seconds"].to_numpy(dtype=np.float64)
        acc = g[["acc_x", "acc_y", "acc_z"]].to_numpy(dtype=np.float64)
        # Static offset includes mounting tilt and gravity. The app feeds gravity-free
        # world-frame accelerations, so remove each session's own baseline.
        baseline = np.median(acc, axis=0)
        longitudinal = acc[:, 0] - baseline[0]
        lateral = acc[:, 1] - baseline[1]
        vertical = acc[:, 2] - baseline[2]
        yaw_rate = g["gyro_z"].to_numpy(dtype=np.float64)
        features = np.stack([longitudinal, lateral, vertical, yaw_rate], axis=1)

        event_type = str(g["event_type"].iloc[0])
        event_class = g["event_class"].fillna(0).to_numpy(dtype=np.float64)
        labels = np.zeros(len(g), dtype=np.int64)
        if event_type == "harsh_braking":
            labels[event_class != 0] = BRAKE
        elif event_type == "lane_change":
            labels[event_class != 0] = LATERAL

        events = contiguous_segments(t, labels, BRAKE) + contiguous_segments(t, labels, LATERAL)
        grid, x_new, y_new = resample_session(t, features, labels)
        sessions[session_id] = {
            "x": x_new,
            "y": y_new,
            "event_type": event_type,
            "duration_seconds": float(t[-1]),
            "original_hz": float(g["sampling_rate_hz_est"].iloc[0]),
            "baseline": baseline.tolist(),
            "events": events,
        }
        print(
            f"{session_id}: {len(t)} rows @ {sessions[session_id]['original_hz']:.0f} Hz "
            f"-> {len(grid)} @ {TARGET_HZ:.0f} Hz, {len(events)} events"
        )
    return sessions


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--csv", type=Path, default=DEFAULT_CSV)
    parser.add_argument("--out", type=Path, default=DEFAULT_OUT)
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)

    sessions = load(args.csv)
    arrays = {}
    for sid, s in sessions.items():
        arrays[f"{sid}__x"] = s["x"]
        arrays[f"{sid}__y"] = s["y"]
    np.savez_compressed(args.out / "byd_sessions.npz", **arrays)

    covered = {sid for fold in FOLDS for sid in fold["test"]}
    manifest = {
        "source": "BYD Vehicle BMI160 IMU Dataset (Zenodo 10.5281/zenodo.20807506)",
        "license": "CC BY 4.0",
        "source_csv": str(args.csv),
        "source_hz": sorted({s["original_hz"] for s in sessions.values()}),
        "resampled_hz": TARGET_HZ,
        "note": (
            "Source logs are ~20 Hz on a car-mounted BMI160 (not a phone). Features were "
            "linearly resampled to 50 Hz to match the Android 50 Hz windowing; this adds "
            "no information. Labels: 0 normal, 1 harsh brake, 2 lateral (lane change)."
        ),
        "label_names": ["normal", "harsh_brake", "lateral"],
        "folds": FOLDS,
        "training_only": sorted(set(sessions) - covered),
        "sessions": {
            sid: {
                "event_type": s["event_type"],
                "duration_seconds": s["duration_seconds"],
                "original_hz": s["original_hz"],
                "baseline": s["baseline"],
                "events": s["events"],
            }
            for sid, s in sessions.items()
        },
    }
    (args.out / "byd_manifest.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    print(f"wrote {args.out / 'byd_sessions.npz'}")
    print(f"wrote {args.out / 'byd_manifest.json'}")


if __name__ == "__main__":
    main()
