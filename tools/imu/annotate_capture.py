#!/usr/bin/env python
"""Label one Yujian phone capture (trip-*.csv) with event intervals.

Usage
-----
python tools/imu/annotate_capture.py --capture "capture/trip-trip-....csv"
  -> interactive prompts, writes trip-....labels.json next to the CSV.

python tools/imu/annotate_capture.py --capture x.csv --events "harsh_brake:12.5:13.3;sharp_turn:40.1:42.0"
  -> non-interactive write.

Labels:
  training classes : harsh_brake, sharp_turn (legacy alias: lateral -> sharp_turn)
  annotations only : bump, pothole, phone_move, normal
bump / pothole / phone_move / normal are preserved for review and future A7
evaluation; they are not classes of the 3-class trainer.
Times are seconds from the first CSV row (same t as prepare_phone_captures.py).
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path

import numpy as np
import pandas as pd

LABEL_MAP = {
    "1": "harsh_brake",
    "2": "sharp_turn",
    "3": "bump",
    "4": "pothole",
    "5": "phone_move",
    "6": "normal",
}
ACCEPTED = {
    "harsh_brake",
    "sharp_turn",
    "lateral",  # legacy alias -> sharp_turn
    "bump",
    "pothole",
    "phone_move",
    "normal",
}
ALIASES = {"lateral": "sharp_turn"}


def load(csv_path: Path):
    df = pd.read_csv(csv_path)
    if "wall_ms" not in df.columns:
        raise SystemExit("not a Yujian capture: missing wall_ms column")
    t = (df["wall_ms"].to_numpy(dtype=np.float64) - float(df["wall_ms"].iloc[0])) / 1000.0
    return df, t


def peaks(df: pd.DataFrame, t: np.ndarray, column: str, sign: int, count: int = 5):
    values = sign * df[column].to_numpy(dtype=np.float64)
    order = np.argsort(values)[-count:][::-1]
    return ", ".join(f"{t[i]:.1f}s ({values[i]:.2f})" for i in order if values[i] > 0)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--capture", type=Path, required=True)
    parser.add_argument(
        "--events",
        default="",
        help="harsh_brake:start:end;sharp_turn:start:end;bump:start:end;...",
    )
    parser.add_argument("--out", type=Path, default=None)
    parser.add_argument("--driver-id", default="", help="anonymous driver code, e.g. D01")
    parser.add_argument("--mount", default="", help="phone mount position/orientation")
    parser.add_argument("--route", default="", help="route description")
    parser.add_argument("--notes", default="", help="free-text review notes")
    args = parser.parse_args()

    df, t = load(args.capture)
    duration = float(t[-1]) if len(t) else 0.0
    labels_path = args.out or args.capture.with_suffix(".labels.json")
    events = []

    def add_event(label: str, start: float, end: float) -> None:
        label = ALIASES.get(label, label)
        if label not in ACCEPTED:
            raise ValueError(f"unknown label '{label}'")
        events.append({"label": label, "start": start, "end": end})

    if args.events.strip():
        for chunk in args.events.split(";"):
            parts = chunk.strip().split(":")
            if len(parts) != 3:
                raise SystemExit(f"bad event '{chunk}', expected label:start:end")
            label, start, end = parts[0], float(parts[1]), float(parts[2])
            if label not in ACCEPTED:
                raise SystemExit(f"unknown label '{label}'")
            add_event(label, start, end)
    else:
        print(
            f"{args.capture.name}: {len(df)} rows, {duration:.1f} s, "
            f"{'50' if 'sampling' not in df else 'phone'} Hz capture"
        )
        print("longitudinal peaks (m/s^2):", peaks(df, t, "longitudinal", -1))
        print("lateral peaks (m/s^2):    ", peaks(df, t, "lateral", 1))
        print("vertical peaks (m/s^2):   ", peaks(df, t, "vertical", 1))
        print(
            "Enter intervals; blank label ends. "
            "Labels: 1=harsh_brake 2=sharp_turn 3=bump 4=pothole 5=phone_move 6=normal"
        )
        while True:
            raw = input("type [1/2/3/4/5/6 or blank=end]: ").strip()
            if not raw:
                break
            label = LABEL_MAP.get(raw, raw)
            if label not in ACCEPTED:
                print(
                    "unknown label; allowed 1/2/3/4/5/6 or "
                    "harsh_brake/sharp_turn/bump/pothole/phone_move/normal"
                )
                continue
            label = ALIASES.get(label, label)
            try:
                start = float(input("start (s): ").strip())
                end = float(input("end (s): ").strip())
            except ValueError:
                print("start/end must be numbers")
                continue
            if not (0.0 <= start < end <= duration):
                print(f"need 0 <= start < end <= {duration:.1f}")
                continue
            events.append({"label": label, "start": start, "end": end})
            print(f"added {label} {start:.1f}-{end:.1f}")

    events.sort(key=lambda e: e["start"])
    labels_path.write_text(
        json.dumps(
            {
                "capture": args.capture.name,
                "duration_seconds": duration,
                "driver_id": args.driver_id,
                "mount": args.mount,
                "route": args.route,
                "notes": args.notes,
                "events": events,
                "note": (
                    "harsh_brake/sharp_turn are the 3-class training events; "
                    "bump/pothole/phone_move/normal are annotations only"
                ),
            },
            ensure_ascii=False,
            indent=2,
        ),
        encoding="utf-8",
    )
    print(f"wrote {labels_path} ({len(events)} events)")


if __name__ == "__main__":
    main()
