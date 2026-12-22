#!/usr/bin/env python
"""Merge prepared 3-class Zenodo phone sessions with BYD brake sessions.

Purpose
-------
The Zenodo phone set has only 22 aggressive-brake events across 3 trips; when a
whole trip is held out, one training fold has only 7 brake events. BYD (CC BY 4.0,
car-mounted BMI160, ~20 Hz) has 56 brake events and is added to the training folds
as external brake support.

The phone test folds remain the same leave-one-trip-out folds from
prepare_zenodo.py. BYD sessions are never used as test sessions here, so the
reported metric is still on the phone held-out trip. BYD lane-change labels are
mapped to normal in the 3-class target (normal/harsh_brake/sharp_turn).
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path

import numpy as np

DEFAULT_ZENODO = Path(__file__).resolve().parent / "out_zenodo"
DEFAULT_BYD = Path(__file__).resolve().parent / "out"
DEFAULT_OUT = Path(__file__).resolve().parent / "out_zenodo_byd"


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--zenodo-dir", type=Path, default=DEFAULT_ZENODO)
    parser.add_argument("--byd-dir", type=Path, default=DEFAULT_BYD)
    parser.add_argument("--out", type=Path, default=DEFAULT_OUT)
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)

    zen = json.loads((args.zenodo_dir / "zenodo_manifest.json").read_text(encoding="utf-8"))
    byd_manifest = json.loads((args.byd_dir / "byd_manifest.json").read_text(encoding="utf-8"))
    zen_npz = np.load(args.zenodo_dir / "zenodo_sessions.npz")
    byd_npz = np.load(args.byd_dir / "byd_sessions.npz")

    if zen["label_names"] != ["normal", "harsh_brake", "sharp_turn"]:
        raise SystemExit(f"expected 3-class Zenodo manifest, got {zen['label_names']}")

    arrays = {}
    sessions = {}
    for sid, meta in zen["sessions"].items():
        arrays[f"{sid}__x"] = zen_npz[f"{sid}__x"]
        arrays[f"{sid}__y"] = zen_npz[f"{sid}__y"]
        if f"{sid}__t" in zen_npz:
            arrays[f"{sid}__t"] = zen_npz[f"{sid}__t"]
        m = dict(meta)
        m["source_group"] = "zenodo"
        sessions[sid] = m
    for sid, meta in byd_manifest["sessions"].items():
        arrays[f"{sid}__x"] = byd_npz[f"{sid}__x"]
        old_y = byd_npz[f"{sid}__y"]
        new_y = np.zeros_like(old_y)
        new_y[old_y == 1] = 1
        # BYD class 2 = lane change -> normal in the 3-class target
        arrays[f"{sid}__y"] = new_y
        events = [
            {"label": 1, "start": e["start"], "end": e["end"]}
            for e in meta["events"]
            if e["label"] == 1
        ]
        sessions[sid] = {
            "event_type": "car_imu",
            "source_group": "byd",
            "duration_seconds": meta["duration_seconds"],
            "original_hz": meta["original_hz"],
            "events": events,
            "meta": {"source": "BYD BMI160", "mapped_lane_change_to_normal": True},
        }
    np.savez_compressed(args.out / "zenodo_byd_sessions.npz", **arrays)

    manifest = {
        "source": (
            "Zenodo Driving Events phone set (CC BY 4.0) + BYD BMI160 car IMU "
            "(CC BY 4.0), 3-class target"
        ),
        "license": "CC BY 4.0 (Zenodo); CC BY 4.0 (BYD)",
        "label_names": ["normal", "harsh_brake", "sharp_turn"],
        "sources": [zen["source"], byd_manifest["source"]],
        "label_mapping": zen["label_mapping"],
        "axis_mapping": zen["axis_mapping"],
        "resampling": zen["resampling"],
        "folds": zen["folds"],  # phone trips are the held-out test folds
        "training_only": [],
        "note": (
            "Phone test folds are leave-one-trip-out. All BYD sessions are training-only "
            "external brake support (no BYD test session in this run). BYD lane-change "
            "events are mapped to normal. BYD is ~20 Hz car-mounted; Zenodo is ~400 Hz "
            "phone data downsampled. A7 speed-bump criterion remains untested."
        ),
        "sessions": sessions,
    }
    (args.out / "zenodo_byd_manifest.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    print(f"wrote {args.out / 'zenodo_byd_sessions.npz'}")
    print(f"wrote {args.out / 'zenodo_byd_manifest.json'}")
    print("phone test folds:", [f["test"] for f in manifest["folds"]])
    print("byd training sessions:", sorted(s for s in sessions if s not in {
        sid for f in manifest["folds"] for sid in f["test"]
    }))


if __name__ == "__main__":
    main()
