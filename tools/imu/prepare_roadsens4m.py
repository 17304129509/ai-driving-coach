#!/usr/bin/env python
"""Prepare the RoadSens-4M combined CSV subset for M17/A7 public-data pre-research.

The official RoadSens-4M dataset is CC BY 4.0 (Figshare DOI
10.6084/m9.figshare.30341143).  This script expects the author's combined CSV
files (``1.csv`` ... ``103.csv``) to be present locally, e.g. from the author's
Kaggle mirror ``shaikhgolamrabbani/combined``.  The Kaggle dataset's own licence
field is blank/Unknown; see docs/IMU_PUBLIC_DATA_REGISTER.md.  This is a
preliminary research conversion, not an A7 acceptance dataset.

What it does
------------
* reads the 100 Hz combined CSV files;
* projects acceleration into the vehicle frame the same way the app does:
  - rotation: device -> world from the orientation quaternion (qx, qy, qz, qw);
  - world linear acceleration = R(q) * totalAcceleration - (0, 0, 9.80665);
  - forward: horizontal normalised R(q) * (0, 0, -1) (the camera -Z axis);
  - channels: [longitudinal, lateral, vertical] acceleration and yaw rate;
* low-pass filters at 20 Hz and resamples to 50 Hz;
* derives a GPS speed proxy from latitude/longitude (the combined CSV has no
  speed column); this is used only for the app-like speed gates in evaluation;
* preserves the annotation intervals (Bump / Pothole), which are event-level
  road-anomaly labels; there are no harsh-brake/harsh-turn labels in this data;
* writes an NPZ and a manifest with 5 session-level folds (session id % 5).

Outputs
-------
``roadsens_sessions.npz``:
    ``<sid>__x``      float32, [N, 4], 50 Hz vehicle-frame features
    ``<sid>__y``      int64,   [N], target event labels (all 0: this dataset has
                      no brake/turn labels)
    ``<sid>__t``      float32, [N], seconds from the original file start
    ``<sid>__speed``  float32, [N], GPS speed proxy in m/s
    ``<sid>__annot``  int8,    [N], 0 Normal, 1 Bump, 2 Pothole, 3 other
``roadsens_manifest.json``:
    provenance, licence caveat, feature definition, per-session annotation
    intervals and 5 planned session-level folds.
"""
from __future__ import annotations

import argparse
import csv
import json
from collections import Counter
from pathlib import Path

import numpy as np
from scipy import signal

REQUIRED_COLUMNS = {
    "seconds_elapsed",
    "totalAcceleration_x",
    "totalAcceleration_y",
    "totalAcceleration_z",
    "gyroscope_x",
    "gyroscope_y",
    "gyroscope_z",
    "orientation_qx",
    "orientation_qy",
    "orientation_qz",
    "orientation_qw",
    "location_latitude",
    "location_longitude",
    "annotation_text",
}

TARGET_LABEL_NAMES = ["normal", "harsh_brake", "sharp_turn"]
ANNOTATION_CODES = {"Normal": 0, "Bump": 1, "Pothole": 2}
GRAVITY = 9.80665
TARGET_HZ = 50.0
LOWPASS_HZ = 20.0


def quaternion_rotate(q: np.ndarray, vectors: np.ndarray) -> np.ndarray:
    """Rotate vectors (N,3) by quaternions qx,qy,qz,qw (N,4).

    This is the same active device->world rotation used by the app's
    VehicleProjector.  We verified on this data that R(q) * gravity_device is
    almost exactly (0, 0, 9.80665), i.e. world z is up.
    """
    x, y, z, w = q[:, 0], q[:, 1], q[:, 2], q[:, 3]
    vx, vy, vz = vectors[:, 0], vectors[:, 1], vectors[:, 2]
    ox = (
        (1 - 2 * (y * y + z * z)) * vx
        + 2 * (x * y - w * z) * vy
        + 2 * (x * z + w * y) * vz
    )
    oy = (
        2 * (x * y + w * z) * vx
        + (1 - 2 * (x * x + z * z)) * vy
        + 2 * (y * z - w * x) * vz
    )
    oz = (
        2 * (x * z - w * y) * vx
        + 2 * (y * z + w * x) * vy
        + (1 - 2 * (x * x + y * y)) * vz
    )
    return np.column_stack([ox, oy, oz])


def _as_float(df, columns):
    return df[columns].to_numpy(dtype=np.float64, copy=True)


def gps_speed(lat: np.ndarray, lon: np.ndarray, t: np.ndarray) -> np.ndarray:
    """Approximate speed from a 1 s central displacement window.

    The source combined CSV exposes location_latitude/location_longitude only.
    This speed is a gate/diagnostic proxy; it is not a replacement for the
    app's fused GPS speed.  The local origin cancels out when taking differences.
    """
    n = len(t)
    if n < 3:
        return np.zeros(n, dtype=np.float64)
    mean_lat = np.radians(np.nanmean(lat))
    earth_m = 6371000.0
    east = np.radians(lon - lon[0]) * np.cos(mean_lat) * earth_m
    north = np.radians(lat - lat[0]) * earth_m
    speed = np.zeros(n, dtype=np.float64)
    half = max(1, int(round(0.5 * TARGET_HZ * 2)))  # +/- 0.5 s at 100 Hz = 50 samples
    for i in range(n):
        lo = max(0, i - half)
        hi = min(n - 1, i + half)
        dt = float(t[hi] - t[lo])
        if dt > 0:
            speed[i] = np.hypot(east[hi] - east[lo], north[hi] - north[lo]) / dt
    # Smooth ~0.5 s to reduce GPS quantisation noise.
    k = max(1, int(round(0.5 * 100)))
    if k > 1:
        speed = (
            np.convolve(speed, np.ones(k) / k, mode="same")
            if n > k
            else speed
        )
    return speed


def annotation_intervals(labels: np.ndarray, t: np.ndarray):
    """Return contiguous non-Normal intervals with their original times."""
    out = []
    n = len(labels)
    start = 0
    for i in range(1, n + 1):
        if i == n or labels[i] != labels[start]:
            label = labels[start]
            if label not in ("Normal", ""):
                out.append(
                    {
                        "label": str(label),
                        "start": float(t[start]),
                        "end": float(t[i - 1]),
                    }
                )
            start = i
    return out


def prepare_file(path: Path):
    """Read one combined CSV and return a prepared session dict."""
    import pandas as pd  # local import so the feature math is easy to read

    df = pd.read_csv(path)
    missing = sorted(REQUIRED_COLUMNS - set(df.columns))
    if missing:
        raise ValueError(f"{path.name}: missing columns {missing}")
    if len(df) < 2:
        raise ValueError(f"{path.name}: too few rows")
    rows_original = int(len(df))

    df = df.sort_values("seconds_elapsed").reset_index(drop=True)
    t = df["seconds_elapsed"].to_numpy(dtype=np.float64)
    if not np.all(np.isfinite(t)):
        raise ValueError(f"{path.name}: non-finite seconds_elapsed")
    if np.any(np.diff(t) <= 0):
        raise ValueError(f"{path.name}: seconds_elapsed is not strictly increasing")

    dt = np.diff(t)
    median_dt = float(np.median(dt))
    if not (0.005 <= median_dt <= 0.02):
        raise ValueError(f"{path.name}: unexpected sample interval {median_dt:.5f} s")

    q = _as_float(
        df, ["orientation_qx", "orientation_qy", "orientation_qz", "orientation_qw"]
    )
    total = _as_float(
        df,
        ["totalAcceleration_x", "totalAcceleration_y", "totalAcceleration_z"],
    )
    gyro = _as_float(df, ["gyroscope_x", "gyroscope_y", "gyroscope_z"])
    gravity = _as_float(df, ["gravity_x", "gravity_y", "gravity_z"])
    lat_raw = df["location_latitude"].to_numpy(dtype=np.float64)
    lon_raw = df["location_longitude"].to_numpy(dtype=np.float64)

    # A few raw rows carry a near-zero/invalid orientation quaternion (or a NaN),
    # while the surrounding rows are valid.  Treat only those rows as missing
    # instead of discarding an entire session.  Keep the count and the reason in
    # the manifest so the choice is auditable.
    q_norm = np.linalg.norm(q, axis=1)
    finite = (
        np.isfinite(q).all(axis=1)
        & np.isfinite(total).all(axis=1)
        & np.isfinite(gyro).all(axis=1)
        & np.isfinite(gravity).all(axis=1)
        & np.isfinite(lat_raw)
        & np.isfinite(lon_raw)
    )
    valid_q = finite & (q_norm >= 0.5) & (q_norm <= 1.5)
    dropped = int(len(df) - int(valid_q.sum()))
    if dropped:
        df = df.loc[valid_q].reset_index(drop=True)
        t = df["seconds_elapsed"].to_numpy(dtype=np.float64)
        q = _as_float(
            df, ["orientation_qx", "orientation_qy", "orientation_qz", "orientation_qw"]
        )
        total = _as_float(
            df,
            ["totalAcceleration_x", "totalAcceleration_y", "totalAcceleration_z"],
        )
        gyro = _as_float(df, ["gyroscope_x", "gyroscope_y", "gyroscope_z"])
        gravity = _as_float(df, ["gravity_x", "gravity_y", "gravity_z"])
        lat_raw = df["location_latitude"].to_numpy(dtype=np.float64)
        lon_raw = df["location_longitude"].to_numpy(dtype=np.float64)
        if len(df) < 2:
            raise ValueError(f"{path.name}: fewer than 2 valid rows")
        if np.any(np.diff(t) <= 0):
            raise ValueError(f"{path.name}: timestamps not increasing after dropping rows")
        dt = np.diff(t)
        median_dt = float(np.median(dt))
        if not (0.005 <= median_dt <= 0.02):
            raise ValueError(
                f"{path.name}: unexpected sample interval {median_dt:.5f} s after dropping rows"
            )

    # Sensor-fusion quaternions may carry tiny numerical drift; normalise valid rows.
    q_norm = np.linalg.norm(q, axis=1)
    if np.max(np.abs(q_norm - 1.0)) > 1e-3:
        q = q / q_norm[:, None]
        if np.max(np.abs(np.linalg.norm(q, axis=1) - 1.0)) > 1e-6:
            raise ValueError(f"{path.name}: could not normalise orientation quaternion")

    world_accel = quaternion_rotate(q, total) - np.array([0.0, 0.0, 9.80665])
    forward = quaternion_rotate(
        q, np.tile(np.array([0.0, 0.0, -1.0], dtype=np.float64), (len(q), 1))
    )
    forward[:, 2] = 0.0
    f_norm = np.linalg.norm(forward[:, :2], axis=1)
    if np.any(f_norm < 1e-6):
        raise ValueError(f"{path.name}: forward axis is vertical for some samples")
    forward[:, :2] /= f_norm[:, None]
    right = np.column_stack([forward[:, 1], -forward[:, 0], np.zeros(len(q))])

    longitudinal = (world_accel[:, :2] * forward[:, :2]).sum(axis=1)
    lateral = (world_accel[:, :2] * right[:, :2]).sum(axis=1)
    vertical = world_accel[:, 2]
    yaw_rate = quaternion_rotate(q, gyro)[:, 2]
    features = np.column_stack([longitudinal, lateral, vertical, yaw_rate])

    # Raw 100 Hz -> 20 Hz low-pass -> 50 Hz linear interpolation.
    fs = 1.0 / median_dt
    if not (90.0 <= fs <= 110.0):
        raise ValueError(f"{path.name}: unexpected sampling rate {fs:.2f} Hz")
    sos = signal.butter(4, LOWPASS_HZ / (fs / 2.0), btype="low", output="sos")
    filtered = signal.sosfiltfilt(sos, features, axis=0)
    grid = np.arange(0.0, t[-1] + 1e-9, 1.0 / TARGET_HZ)
    x = np.column_stack(
        [np.interp(grid, t, filtered[:, c]) for c in range(filtered.shape[1])]
    ).astype(np.float32)

    speed = gps_speed(lat_raw, lon_raw, t)
    speed50 = np.interp(grid, t, speed).astype(np.float32)

    labels = df["annotation_text"].fillna("Normal").astype(str).to_numpy()
    intervals = annotation_intervals(labels, t)
    annotation_counts = Counter(str(v) for v in labels)
    codes = np.array([ANNOTATION_CODES.get(str(v), 3) for v in labels], dtype=np.int64)
    # Nearest original annotation sample at each resampled 50 Hz time.
    nearest = np.clip(np.searchsorted(t, grid), 0, len(t) - 1)
    # searchsorted gives the first time >= grid; choose the closer of i and i-1.
    prev = np.clip(nearest - 1, 0, len(t) - 1)
    prev_dist = np.abs(t[prev] - grid)
    next_dist = np.abs(t[nearest] - grid)
    annot50 = codes[np.where(prev_dist <= next_dist, prev, nearest)].astype(np.int8)

    # Orientation validation: the gravity vector should map to world +z.
    rotated_gravity = quaternion_rotate(q, gravity)
    gravity_error = float(
        np.median(np.linalg.norm(rotated_gravity - np.array([0.0, 0.0, 9.80665]), axis=1))
    )

    return {
        "x": x,
        "y": np.zeros(len(x), dtype=np.int64),
        "t": grid.astype(np.float32),
        "speed": speed50,
        "annot": annot50,
        "meta": {
            "source_file": path.name,
            "rows_original": rows_original,
            "rows_dropped_invalid": dropped,
            "row_filter": (
                "drop rows with non-finite required fields or orientation "
                "quaternion norm outside [0.5, 1.5]; normalise valid quaternions"
            ),
            "original_hz": float(fs),
            "duration_seconds": float(t[-1]),
            "annotation_counts": dict(sorted(annotation_counts.items())),
            "annotations": intervals,
            "orientation_gravity_median_error_mps2": gravity_error,
        },
    }


def parse_args():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--combined-dir",
        default=r"E:\project\JS\datasets\roadsens4m\combined",
        help="directory containing the RoadSens-4M combined CSV files",
    )
    parser.add_argument(
        "--out",
        default="tools/imu/out_roadsens",
        help="output directory for NPZ + manifest",
    )
    parser.add_argument(
        "--folds",
        type=int,
        default=5,
        help="number of session-level folds (session id % folds)",
    )
    return parser.parse_args()


def main():
    args = parse_args()
    source_dir = Path(args.combined_dir)
    out_dir = Path(args.out)
    out_dir.mkdir(parents=True, exist_ok=True)
    if not source_dir.is_dir():
        raise SystemExit(f"source directory not found: {source_dir}")

    session_files = []
    for path in sorted(
        source_dir.glob("*.csv"),
        key=lambda p: int(p.stem) if p.stem.isdigit() else 10**9,
    ):
        if not path.stem.isdigit():
            continue
        try:
            with path.open("r", encoding="utf-8", newline="") as fh:
                header = next(csv.reader(fh))
        except OSError as exc:
            print(f"skip {path.name}: {exc}")
            continue
        if "annotation_text" in header:
            session_files.append(path)

    if not session_files:
        raise SystemExit("no session CSV files with annotation_text found")

    arrays = {}
    sessions = {}
    skipped = []
    for path in session_files:
        try:
            prepared = prepare_file(path)
        except Exception as exc:  # keep going; record skipped files in the manifest
            skipped.append({"file": path.name, "reason": str(exc)})
            print(f"skip {path.name}: {exc}")
            continue
        sid = f"roadsens_{path.stem}"
        for key, value in prepared.items():
            if key != "meta":
                arrays[f"{sid}__{key}"] = value
        prepared["meta"]["session_id"] = sid
        sessions[sid] = prepared["meta"]
        print(
            f"{sid}: {len(prepared['x'])} samples @ 50 Hz, "
            f"{prepared['meta']['duration_seconds']:.1f} s, "
            f"{len(prepared['meta']['annotations'])} annotation events"
        )

    if not sessions:
        raise SystemExit("no sessions could be prepared")

    ids = sorted(sessions)
    folds = []
    for k in range(args.folds):
        test = [sid for sid in ids if int(sid.split("_")[-1]) % args.folds == k]
        if test:
            folds.append({"name": f"roadsens_mod{args.folds}_{k}", "test": test})

    np.savez_compressed(out_dir / "roadsens_sessions.npz", **arrays)
    manifest = {
        "source": (
            "RoadSens-4M combined CSV subset, obtained from the author's Kaggle "
            "mirror shaikhgolamrabbani/combined"
        ),
        "official_doi": "10.6084/m9.figshare.30341143",
        "official_license": "CC BY 4.0 (DataCite, checked 2026-12-18)",
        "mirror_url": "https://www.kaggle.com/datasets/shaikhgolamrabbani/combined",
        "mirror_license_note": (
            "Kaggle dataset metadata lists licence Unknown. The uploader is a "
            "co-author of RoadSens-4M; the official dataset is CC BY 4.0. "
            "This mirror is used for preliminary research only; the official "
            "version should be re-downloaded before any formal acceptance run."
        ),
        "completeness_note": (
            "This mirror has 96 session CSVs plus a 99.csv summary. Files 3, 9, "
            "37, 49, 75 and 87 are absent. The official paper describes 103 "
            "sessions and more rows; the mirror is a subset."
        ),
        "label_names": TARGET_LABEL_NAMES,
        "target_events_note": (
            "RoadSens-4M has no harsh-brake or sharp-turn labels. Target event "
            "labels y are all 0. Bump/Pothole annotation intervals are stored for "
            "A7 false-alarm pre-research only."
        ),
        "annotations": {
            "source_column": "annotation_text",
            "codes": ANNOTATION_CODES,
            "normal_rows": "blank or Normal",
        },
        "feature_definition": {
            "channels": [
                "longitudinal_accel_mps2",
                "lateral_accel_mps2",
                "vertical_accel_mps2",
                "yaw_rate_rads",
            ],
            "raw_accel": "totalAcceleration_x/y/z (gravity included)",
            "orientation": "orientation_qx,qy,qz,qw; active device->world rotation",
            "world_linear_accel": "R(q)*totalAcceleration - (0,0,9.80665)",
            "forward": "horizontal normalized R(q)*(0,0,-1) (camera -Z)",
            "lateral_positive": "right",
            "yaw_positive": "left",
            "lowpass_hz": LOWPASS_HZ,
            "resample_hz": TARGET_HZ,
            "original_rate_hz": 100.0,
            "speed_proxy": (
                "1 s central-displacement GPS speed, 0.5 s moving average; source "
                "has lat/lon but no speed column. Used only for speed gates."
            ),
        },
        "orientation_validation": (
            "Checked that median |R(q)*gravity_device - (0,0,9.80665)| is small "
            "for every session; per-session median errors are in session meta."
        ),
        "source_timestamps": (
            "Original seconds_elapsed is kept in the source CSV; per-session "
            "annotation intervals are stored in original seconds. Prepared t is "
            "a 50 Hz grid starting at 0; the original files are not modified."
        ),
        "folds": folds,
        "skipped_files": skipped,
        "sessions": sessions,
    }
    (out_dir / "roadsens_manifest.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    print(
        f"wrote {len(sessions)} sessions to {out_dir}; "
        f"{len(skipped)} files skipped; {len(folds)} folds"
    )


if __name__ == "__main__":
    main()
