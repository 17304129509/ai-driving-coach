#!/usr/bin/env python
"""Turn opt-in phone captures + labels into the same format the M17 trainer reads.

Inputs
------
capture-dir/  trip-*.csv     written by the app when "保存原始采样（训练用）" is on
labels/       trip-*.labels.json  written by annotate_capture.py (or hand-made)

Outputs (default tools/imu/out_phone)
-------
phone_sessions.npz       <session>__x [N,4] @ 50 Hz,
                         <session>__y [N] (0 normal, 1 harsh_brake, 2 sharp_turn)
phone_manifest.json      source/license, sessions/events, leave-one-session-out folds

Then run the same trainer against this data:
  python tools/imu/train_imu_cnn.py --out tools/imu/out_phone \
      --sessions-file phone_sessions.npz --manifest-file phone_manifest.json \
      --asset-dir app/src/main/assets

The 50 Hz resampling is a linear interpolation of the real ~50 Hz capture; labels are
taken by nearest sample. Each trip is its own session, so folds never split a trip.
Non-target annotations (bump / pothole / phone_move / normal) are preserved in the
manifest and labels JSON for review/A7; they are not classes of this trainer.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path

import numpy as np
import pandas as pd

TARGET_HZ = 50.0
DT = 1.0 / TARGET_HZ
NORMAL, BRAKE, SHARP_TURN = 0, 1, 2
LABEL_TO_INT = {"harsh_brake": BRAKE, "sharp_turn": SHARP_TURN, "lateral": SHARP_TURN}


def training_events(events: list[dict]) -> list[dict]:
    return [
        {"label": LABEL_TO_INT[e["label"]], "start": float(e["start"]), "end": float(e["end"])}
        for e in events
        if e["label"] in LABEL_TO_INT
    ]


def load_trip(csv_path: Path, labels_path: Path):
    df = pd.read_csv(csv_path)
    df = df.sort_values("wall_ms").reset_index(drop=True)
    if len(df) < 2:
        raise ValueError("capture has fewer than 2 rows")
    labels_doc = json.loads(labels_path.read_text(encoding="utf-8"))
    t = (df["wall_ms"].to_numpy(dtype=np.float64) - float(df["wall_ms"].iloc[0])) / 1000.0
    x = df[["longitudinal", "lateral", "vertical", "yaw_rate"]].to_numpy(dtype=np.float64)
    y = np.zeros(len(df), dtype=np.int64)
    for event in labels_doc.get("events", []):
        class_index = LABEL_TO_INT.get(event.get("label", ""))
        if class_index is None:
            continue
        mask = (t >= float(event["start"])) & (t <= float(event["end"]))
        y[mask] = class_index

    grid = np.arange(0.0, float(t[-1]) + 1e-9, DT)
    features = np.stack(
        [np.interp(grid, t, x[:, c]) for c in range(x.shape[1])], axis=1
    ).astype(np.float32)
    nearest = np.clip(np.searchsorted(t, grid, side="left"), 0, len(t) - 1)
    labels = y[nearest].astype(np.int64)
    sid = csv_path.stem  # e.g. trip-<tripId>
    meta = {}
    meta_path = csv_path.with_suffix(".meta.json")
    if meta_path.exists():
        try:
            meta = json.loads(meta_path.read_text(encoding="utf-8"))
        except Exception:
            meta = {}
    for key in ("driver_id", "mount", "route", "notes"):
        if labels_doc.get(key):
            meta[key] = labels_doc[key]
    non_training = [
        e for e in labels_doc.get("events", []) if e.get("label") not in LABEL_TO_INT
    ]
    return sid, {
        "x": features,
        "y": labels,
        "duration_seconds": float(t[-1]),
        "original_hz": float(1.0 / np.median(np.diff(t))),
        "events": training_events(labels_doc.get("events", [])),
        "annotations": labels_doc.get("events", []),
        "meta": meta,
        "non_training_annotations": non_training,
    }


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--capture-dir", type=Path, required=True)
    parser.add_argument("--labels-dir", type=Path, default=None,
                        help="defaults to the capture dir if labels are stored next to the CSVs")
    parser.add_argument("--out", type=Path, default=Path(__file__).resolve().parent / "out_phone")
    args = parser.parse_args()
    labels_dir = args.labels_dir or args.capture_dir
    args.out.mkdir(parents=True, exist_ok=True)

    sessions = {}
    skipped = []
    for csv_path in sorted(args.capture_dir.glob("trip-*.csv")):
        labels_path = labels_dir / (csv_path.stem + ".labels.json")
        if not labels_path.exists():
            skipped.append(f"{csv_path.name}: 缺少 {labels_path.name}")
            continue
        try:
            sid, session = load_trip(csv_path, labels_path)
            sessions[sid] = session
            print(
                f"{sid}: {len(session['x'])} @ 50 Hz, {session['duration_seconds']:.1f}s, "
                f"{len(session['events'])} training events, "
                f"{len(session['non_training_annotations'])} extra annotations"
            )
        except Exception as error:  # noqa: BLE001
            skipped.append(f"{csv_path.name}: {error}")
    if not sessions:
        raise SystemExit("no usable capture/labels pairs found:\n" + "\n".join(skipped))

    arrays = {}
    for sid, s in sessions.items():
        arrays[f"{sid}__x"] = s["x"]
        arrays[f"{sid}__y"] = s["y"]
    np.savez_compressed(args.out / "phone_sessions.npz", **arrays)

    folds = []
    for i, sid in enumerate(sorted(sessions)):
        folds.append({"name": f"fold{i + 1}", "test": [sid]})
    manifest = {
        "source": "Yujian opt-in phone captures (IMU + GPS), collected with explicit consent",
        "license": "project-internal; do not redistribute raw captures",
        "source_csv": str(args.capture_dir),
        "source_hz": sorted({round(s["original_hz"], 1) for s in sessions.values()}),
        "resampled_hz": TARGET_HZ,
        "label_names": ["normal", "harsh_brake", "sharp_turn"],
        "note": (
            "Vehicle-frame channels are produced by the app's VehicleProjector from "
            "device-frame IMU/GPS; timestamps are SessionClock wall ms. Each trip is a "
            "whole session and no trip is split across folds. bump/pothole/phone_move/"
            "normal annotations are kept in session.annotations but are not trainer labels."
        ),
        "folds": folds,
        "training_only": [],
        "skipped": skipped,
        "sessions": {
            sid: {
                "event_type": "phone_capture",
                "source_group": "phone",
                "duration_seconds": s["duration_seconds"],
                "original_hz": s["original_hz"],
                "baseline": None,
                "events": s["events"],
                "annotations": s["annotations"],
                "meta": s["meta"],
            }
            for sid, s in sessions.items()
        },
    }
    (args.out / "phone_manifest.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    print(f"wrote {args.out / 'phone_sessions.npz'}")
    print(f"wrote {args.out / 'phone_manifest.json'}")
    if skipped:
        print("skipped:")
        for line in skipped:
            print(" -", line)


if __name__ == "__main__":
    main()
