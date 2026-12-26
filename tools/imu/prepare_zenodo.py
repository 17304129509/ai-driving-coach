#!/usr/bin/env python
"""Prepare the Zenodo Driving Events Dataset for the M17 IMU classifier.

Dataset
-------
Zenodo 10.5281/zenodo.6570972, CC BY 4.0
"Driving Events Dataset: a smartphone inertial measurement unit for driving events"
Xiaomi Redmi Note 8 Pro mounted on the instrument panel, landscape, 3 trips,
169 labelled events, raw files ~400 Hz linear acceleration + gyroscope.

Labels (target column)
----------------------
0 non-aggressive event, 1 aggressive right-turn, 2 aggressive left-turn,
3 aggressive lane change right, 4 aggressive braking, 5 aggressive acceleration,
6 aggressive lane change left.

Three-class target required by the project (see 驭见-四人开发分工与验收要求 2.3-2.5):
normal / harsh_brake / sharp_turn. Aggressive lane changes and aggressive
acceleration are NOT target events for this model, so they are mapped to normal
negatives (this also teaches the model not to fire on lane changes).

Axis mapping (checked from the labelled manoeuvres, not copied from the notebook)
--------------------------------------------------------------------------------
The raw linear acceleration is already gravity-free. In the data:
  +LinearAcceleration.x -> forward (braking is negative, acceleration positive)
  +LinearAcceleration.y -> left    (right turn negative)
  +LinearAcceleration.z -> up
  +Gyroscope.z           -> counter-clockwise / left-positive yaw rate
The app's VehicleProjector uses forward/longitudinal, right-positive lateral,
up-positive vertical and left-positive yaw rate, so:
  longitudinal = raw accel x
  lateral      = -raw accel y
  vertical     = raw accel z
  yaw rate     = raw gyro z
This is a fixed device-to-vehicle signed axis permutation; the dataset has no
rotation vector / raw accelerometer, so tilt compensation is not possible.

Resampling
----------
Raw ~400.4 Hz -> 50 Hz:
  1. linearly align gyro to the accel timestamps (files differ by one row);
  2. 4th-order zero-phase Butterworth low-pass at 20 Hz (anti-alias);
  3. linear interpolation onto a 50 Hz grid anchored at the first raw timestamp.
Original Time(s) are used for label alignment; events are kept in original seconds
in the manifest. Trip-level folds hold out one complete trip at a time.

Limitations to report with any result
-------------------------------------
One driver, controlled/scripted manoeuvres, 3 trips, no natural driving, no speed,
no speed-bump/pothole/phone-movement labels. A7 speed-bump evidence stays pending.
"""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path

import numpy as np
import pandas as pd
from scipy import signal

TARGET_HZ = 50.0
LOWPASS_HZ = 20.0
FILTER_ORDER = 4
LABEL_NAMES = ["normal", "harsh_brake", "sharp_turn"]
LABEL_NAMES_5 = ["normal", "harsh_brake", "sharp_turn", "lane_change", "harsh_accel"]

# target -> 3-class label; aggressive lane change (3,6) and aggressive acceleration (5)
# are distractors, mapped to normal.
TARGET_TO_CLASS = {0: 0, 4: 1, 1: 2, 2: 2, 3: 0, 5: 0, 6: 0}
TARGET_TO_CLASS_5 = {0: 0, 4: 1, 1: 2, 2: 2, 3: 3, 6: 3, 5: 4}
TARGET_ORIGINAL = {
    0: "non-aggressive event",
    1: "aggressive right-turn",
    2: "aggressive left-turn",
    3: "aggressive lane change to the right",
    4: "aggressive braking",
    5: "aggressive acceleration",
    6: "aggressive lane change to the left",
}
TRIPS = (1, 2, 3)

DEFAULT_DATA_DIR = Path(r"E:/project/JS/datasets/driving_events_zenodo")
DEFAULT_OUT = Path(__file__).resolve().parent / "out_zenodo"


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def resample_trip(
    data_dir: Path, trip: int, target_hz: float, cutoff_hz: float, label_mode: str
):
    target_to_class = TARGET_TO_CLASS_5 if label_mode == "5class" else TARGET_TO_CLASS
    accel_path = data_dir / f"Linear_Acceleration_{trip}.csv"
    gyro_path = data_dir / f"Gyroscope_{trip}.csv"
    label_path = data_dir / f"Labeled_events_{trip}.csv"

    acc = pd.read_csv(accel_path)
    gyro = pd.read_csv(gyro_path)
    labels = pd.read_csv(label_path)
    labels.columns = [c.strip() for c in labels.columns]

    t = acc["Time (s)"].to_numpy(dtype=np.float64)
    tg = gyro["Time (s)"].to_numpy(dtype=np.float64)
    # one-row length difference between the two files; align gyro to accel stamps
    gyro_z = np.interp(t, tg, gyro["Gyroscope z (rad/s)"].to_numpy(dtype=np.float64))
    raw = np.column_stack(
        [
            acc["Linear Acceleration x (m/s^2)"].to_numpy(dtype=np.float64),
            -acc["Linear Acceleration y (m/s^2)"].to_numpy(dtype=np.float64),
            acc["Linear Acceleration z (m/s^2)"].to_numpy(dtype=np.float64),
            gyro_z,
        ]
    )
    source_hz = float(1.0 / np.median(np.diff(t)))
    sos = signal.butter(
        FILTER_ORDER, cutoff_hz / (source_hz / 2.0), btype="low", output="sos"
    )
    filtered = signal.sosfiltfilt(sos, raw, axis=0)

    n = int(np.floor((t[-1] - t[0]) * target_hz)) + 1
    grid = t[0] + np.arange(n) / target_hz
    x = np.column_stack(
        [np.interp(grid, t, filtered[:, c]) for c in range(filtered.shape[1])]
    ).astype(np.float32)

    y = np.zeros(n, dtype=np.int64)
    events = []
    warnings = []
    original_counts = {}
    for _, row in labels.iterrows():
        target = int(row["target"])
        original_counts[target] = original_counts.get(target, 0) + 1
        cls = target_to_class[target]
        start = float(row["start"])
        end = float(row["end"])
        if end <= start:
            warnings.append(f"trip {trip}: non-positive event {row['event']} {start}-{end}")
            continue
        if start < grid[0] or end > grid[-1]:
            warnings.append(
                f"trip {trip}: event outside grid {row['event']} {start}-{end} "
                f"grid {grid[0]:.3f}-{grid[-1]:.3f}"
            )
        i0 = int(np.searchsorted(grid, start, side="left"))
        i1 = int(np.searchsorted(grid, end, side="right"))
        if i1 <= i0:
            warnings.append(f"trip {trip}: empty event {row['event']} {start}-{end}")
            continue
        if cls != 0:
            y[i0:i1] = cls
            events.append(
                {
                    "label": int(cls),
                    "start": max(start, float(grid[0])),
                    "end": min(end, float(grid[-1])),
                    "raw_target": target,
                    "raw_event": str(row["event"]).strip(),
                }
            )
    events.sort(key=lambda e: (e["start"], e["end"]))
    return {
        "trip": trip,
        "x": x,
        "y": y,
        "t": grid,
        "events": events,
        "duration_seconds": float(grid[-1] - grid[0]),
        "original_hz": source_hz,
        "target_counts": original_counts,
        "warnings": warnings,
        "files": {
            "accel": accel_path.name,
            "gyro": gyro_path.name,
            "labels": label_path.name,
            "sha256": {
                accel_path.name: sha256(accel_path),
                gyro_path.name: sha256(gyro_path),
                label_path.name: sha256(label_path),
            },
        },
    }


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--data-dir", type=Path, default=DEFAULT_DATA_DIR)
    parser.add_argument("--out", type=Path, default=DEFAULT_OUT)
    parser.add_argument("--hz", type=float, default=TARGET_HZ)
    parser.add_argument("--lowpass-hz", type=float, default=LOWPASS_HZ)
    parser.add_argument("--label-mode", choices=("3class", "5class"), default="3class",
                        help="3class = target normal/brake/turn (project target); "
                             "5class = keep lane-change/accel as aux classes")
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    label_names = LABEL_NAMES_5 if args.label_mode == "5class" else LABEL_NAMES

    trips = {}
    for trip in TRIPS:
        info = resample_trip(args.data_dir, trip, args.hz, args.lowpass_hz, args.label_mode)
        sid = f"zenodo_trip_{trip}"
        trips[sid] = info
        counts = np.bincount(info["y"], minlength=len(label_names)).tolist()
        print(
            f"{sid}: {len(info['x'])} samples @ {args.hz:.0f} Hz, "
            f"{info['duration_seconds']:.1f} s, source {info['original_hz']:.1f} Hz, "
            f"labels {counts}, events {len(info['events'])}, "
            f"targets {info['target_counts']}"
        )
        for w in info["warnings"]:
            print("  WARN", w)

    arrays = {}
    for sid, info in trips.items():
        arrays[f"{sid}__x"] = info["x"]
        arrays[f"{sid}__y"] = info["y"]
        arrays[f"{sid}__t"] = info["t"]
    np.savez_compressed(args.out / "zenodo_sessions.npz", **arrays)

    manifest = {
        "source": "Zenodo Driving Events Dataset (CC BY 4.0, 10.5281/zenodo.6570972)",
        "license": "CC BY 4.0",
        "license_url": "https://creativecommons.org/licenses/by/4.0/",
        "sources": [
            "Escottá, A. T.; Beccaro, W. Driving Events Dataset: a smartphone inertial "
            "measurement unit for driving events. Zenodo (2022), "
            "https://doi.org/10.5281/zenodo.6570972"
        ],
        "label_names": label_names,
        "label_mode": args.label_mode,
        "label_mapping": (
            {
                "normal": ["background", "non-aggressive event"],
                "harsh_brake": ["aggressive braking"],
                "sharp_turn": ["aggressive right-turn", "aggressive left-turn"],
                "lane_change": ["aggressive lane change left/right"],
                "harsh_accel": ["aggressive acceleration"],
            }
            if args.label_mode == "5class"
            else {
                "normal": [
                    "background",
                    "non-aggressive event",
                    "aggressive lane change left/right",
                    "aggressive acceleration",
                ],
                "harsh_brake": ["aggressive braking"],
                "sharp_turn": ["aggressive right-turn", "aggressive left-turn"],
            }
        ),
        "original_targets": {str(k): v for k, v in TARGET_ORIGINAL.items()},
        "folds": [
            {"name": f"leave_trip_{trip}", "test": [f"zenodo_trip_{trip}"]}
            for trip in TRIPS
        ],
        "training_only": [],
        "axis_mapping": {
            "longitudinal": "raw LinearAcceleration.x",
            "lateral": "-raw LinearAcceleration.y",
            "vertical": "raw LinearAcceleration.z",
            "yaw_rate": "raw Gyroscope.z",
            "note": (
                "signed axis permutation inferred from labelled aggressive braking/turns; "
                "the raw linear acceleration is gravity-free, so no gravity/tilt offset is "
                "subtracted; the dataset has no rotation vector, so no dynamic vehicle-frame "
                "projection is possible"
            ),
        },
        "resampling": {
            "target_hz": args.hz,
            "lowpass_hz": args.lowpass_hz,
            "filter": f"order-{FILTER_ORDER} zero-phase Butterworth low-pass",
            "method": (
                "gyro linearly aligned to accel timestamps; low-pass at native rate; "
                "linear interpolation to a 50 Hz grid anchored at first raw timestamp"
            ),
            "label_alignment": "original Labeled_events start/end seconds, no time shift",
        },
        "dataset_rates_hz": {
            f"trip_{info['trip']}": info["original_hz"] for info in trips.values()
        },
        "dataset_duration_seconds": float(sum(i["duration_seconds"] for i in trips.values())),
        "note": (
            "Single driver, 3 trips, scripted aggressive manoeuvres, 400 Hz phone IMU. "
            "No speed/GPS, no speed-bump/pothole/phone-movement labels. Public-data "
            "preliminary evidence only; A7 speed-bump criterion stays pending."
        ),
        "sessions": {
            sid: {
                "event_type": "phone_imu",
                "source_group": "zenodo",
                "duration_seconds": info["duration_seconds"],
                "original_hz": info["original_hz"],
                "events": info["events"],
                "meta": {
                    "trip": info["trip"],
                    "original_target_counts": info["target_counts"],
                    "files": info["files"],
                    "warnings": info["warnings"],
                },
            }
            for sid, info in trips.items()
        },
    }
    (args.out / "zenodo_manifest.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    print(f"wrote {args.out / 'zenodo_sessions.npz'}")
    print(f"wrote {args.out / 'zenodo_manifest.json'}")


if __name__ == "__main__":
    main()
