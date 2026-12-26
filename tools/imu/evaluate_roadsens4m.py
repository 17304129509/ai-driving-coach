#!/usr/bin/env python
"""Evaluate brake false alarms on RoadSens-4M Bump/Pothole event intervals.

This is the public-data A7 false-alarm pre-research companion to
``prepare_roadsens4m.py``. It deliberately models the app's behaviour rather
than the offline 0.1 s evaluation stride used for the Zenodo/BYD event recall:

* model inference runs every 0.5 s (25 samples at 50 Hz) after a 2 s window;
* the model vote uses the top class only, with the per-class metadata threshold;
* speed gate: the app requires >= 2 m/s for the model brake branch;
* debounce: 4 s for both the threshold brake path and the model brake branch;
* the app's detector is additive (threshold events plus model events), so the
  "threshold_plus_model_additive" group simulates both.  This is an offline
  simulation using the supplied model, not a claim about the shipping BYD
  asset.  A model-primary fallback group still has to be defined and is NOT
  claimed here;
* threshold brake path uses the app defaults: -2.7/-1.0 m/s², 0.45 s minimum,
  4 s debounce, and speed >= 2 m/s.

Because RoadSens-4M has no harsh-brake labels, this script can only measure
brake events that overlap Bump/Pothole annotation intervals.  It cannot
measure brake recall, and Bump/Pothole event labels are road-surface labels,
not brake ground truth.  Treat the result as pre-research, not A7 acceptance.

Usage:
    python tools/imu/evaluate_roadsens4m.py \
        --out-dir tools/imu/out_roadsens \
        --model-dir tools/imu/out_zenodo \
        --report docs/imu_roadsens_report.json
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path

import numpy as np

WINDOW = 100              # 2.0 s at 50 Hz
MODEL_STRIDE = 25         # app's 0.5 s inference cadence
MODEL_MIN_SPEED_BRAKE = 2.0
TH_BRAKE_ENTER = -2.7
TH_BRAKE_EXIT = -1.0
TH_BRAKE_MIN_S = 0.45
TH_BRAKE_DEBOUNCE_S = 4.0
MODEL_BRAKE_DEBOUNCE_S = 4.0


def simulate_threshold_brake(x: np.ndarray, speed: np.ndarray):
    """Replicate the app's threshold brake path (without bump confidence demotion)."""
    events = []
    active = False
    start = 0.0
    last_end = -1.0e9
    for i in range(len(x)):
        tm = i / 50.0
        a = float(x[i, 0])
        spd = float(speed[i])
        if spd < MODEL_MIN_SPEED_BRAKE:
            if active:
                if tm - start >= TH_BRAKE_MIN_S:
                    events.append((start, tm))
                active = False
                last_end = tm
            continue
        if not active:
            if a <= TH_BRAKE_ENTER and tm - last_end >= TH_BRAKE_DEBOUNCE_S:
                active = True
                start = tm
        else:
            if a >= TH_BRAKE_EXIT:
                if tm - start >= TH_BRAKE_MIN_S:
                    events.append((start, tm))
                active = False
                last_end = tm
    if active and (len(x) - 1) / 50.0 - start >= TH_BRAKE_MIN_S:
        events.append((start, (len(x) - 1) / 50.0))
    return events


def model_windows(model, x: np.ndarray, mean, std, starts):
    if not starts:
        return np.empty((0, 3))
    xs = np.stack([x[s : s + WINDOW] for s in starts]).astype(np.float32)
    xn = (xs - mean) / std
    return model.predict(xn, batch_size=256, verbose=0)


def simulate_model_brake(
    x: np.ndarray,
    speed: np.ndarray,
    probs: np.ndarray,
    starts,
    labels,
    thresholds,
    threshold_state=None,
):
    """Simulate the app's model brake branch.

    threshold_state, when supplied, contains the threshold path's state as
    functions/arrays: active at each evaluation time and threshold events at
    each evaluation time.  It is used for the current additive app.  When it is
    None the threshold path is absent (the "model only" comparison).

    Returns (model_events, model_events_added_to_threshold_path).
    """
    brake_i = labels.index("harsh_brake")
    if probs.size == 0:
        return [], []
    top_idx = np.argmax(probs, axis=1)
    top_conf = probs[np.arange(len(probs)), top_idx]
    # The app only returns a vote when the top class is an event class and
    # clears its per-class threshold.
    per_class = []
    for j in range(len(probs)):
        if int(top_idx[j]) == brake_i:
            threshold = thresholds.get(labels[int(top_idx[j])], 0.7)
            if float(top_conf[j]) >= float(threshold):
                per_class.append((starts[j] + WINDOW - 1, starts[j]))
            else:
                per_class.append(None)
        else:
            per_class.append(None)

    model_only = []
    model_added = []
    last_end_model_only = -1.0e9
    last_end_model_add = -1.0e9
    for pair in per_class:
        if pair is None:
            continue
        end_i, start_i = pair
        if speed[end_i] < MODEL_MIN_SPEED_BRAKE:
            continue
        now = end_i / 50.0
        if now - last_end_model_only >= MODEL_BRAKE_DEBOUNCE_S:
            model_only.append((start_i / 50.0, now))
            last_end_model_only = now
        if threshold_state is None:
            continue
        th_active = threshold_state["active"][end_i]
        th_event = threshold_state["event_at"][end_i]
        if th_active or th_event:
            continue
        if now - threshold_state["last_end"][end_i] < 4.0:
            continue
        if now - last_end_model_add >= MODEL_BRAKE_DEBOUNCE_S:
            model_added.append((start_i / 50.0, now))
            last_end_model_add = now
    return model_only, model_added


def threshold_state_per_sample(x, speed, threshold_events):
    """Return active/event/last_end arrays aligned to the 50 Hz samples."""
    n = len(x)
    active = np.zeros(n, dtype=bool)
    event_at = np.zeros(n, dtype=bool)
    last_end = np.full(n, -1.0e9)
    # Build state by replaying the threshold path (same logic as the app).
    state_active = False
    state_last_end = -1.0e9
    event_by_end = {round(e, 6) for _, e in threshold_events}
    for i in range(n):
        tm = i / 50.0
        a = float(x[i, 0])
        spd = float(speed[i])
        if spd < MODEL_MIN_SPEED_BRAKE:
            if state_active:
                state_active = False
                state_last_end = tm
            active[i] = state_active
            last_end[i] = state_last_end
            continue
        if not state_active:
            if a <= TH_BRAKE_ENTER and tm - state_last_end >= TH_BRAKE_DEBOUNCE_S:
                state_active = True
        else:
            if a >= TH_BRAKE_EXIT:
                state_active = False
                state_last_end = tm
        active[i] = state_active
        last_end[i] = state_last_end
        if round(tm, 6) in event_by_end:
            event_at[i] = True
    return {"active": active, "event_at": event_at, "last_end": last_end}


def count_overlap(events, intervals):
    count = 0
    for a, b in events:
        if any(a < e and b > s for s, e in intervals):
            count += 1
    return count


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--out-dir",
        default="tools/imu/out_roadsens",
        help="prepared RoadSens directory",
    )
    parser.add_argument(
        "--model-dir",
        default="tools/imu/out_zenodo",
        help="directory with imu_event_cnn.keras and imu_event_model.json",
    )
    parser.add_argument(
        "--report",
        default="docs/imu_roadsens_report.json",
        help="optional JSON report path",
    )
    args = parser.parse_args()

    import tensorflow as tf  # keep CLI helpful even if TF is absent

    out_dir = Path(args.out_dir)
    model_dir = Path(args.model_dir)
    manifest = json.loads((out_dir / "roadsens_manifest.json").read_text(encoding="utf-8"))
    metadata = json.loads((model_dir / "imu_event_model.json").read_text(encoding="utf-8"))
    model = tf.keras.models.load_model(str(model_dir / "imu_event_cnn.keras"))
    labels = metadata["labels"]
    if "harsh_brake" not in labels:
        raise SystemExit("model has no harsh_brake class")
    thresholds = metadata.get("thresholds", {})
    mean = np.asarray(metadata["mean"], dtype=np.float32)
    std = np.asarray(metadata["std"], dtype=np.float32)
    if labels[0] != "normal":
        raise SystemExit("metadata labels must start with normal")

    arrays = np.load(out_dir / "roadsens_sessions.npz")
    totals = {
        "sessions": 0,
        "duration_seconds": 0.0,
        "bump_events": 0,
        "pothole_events": 0,
        "threshold_brake_total": 0,
        "model_only_brake_total": 0,
        "threshold_plus_model_additive_total": 0,
        "threshold_brake_bump": 0,
        "threshold_brake_pothole": 0,
        "model_only_brake_bump": 0,
        "model_only_brake_pothole": 0,
        "threshold_plus_model_additive_bump": 0,
        "threshold_plus_model_additive_pothole": 0,
        "model_added_additive_total": 0,
        "model_added_additive_bump": 0,
        "model_added_additive_pothole": 0,
    }

    for sid, meta in manifest["sessions"].items():
        x = arrays[f"{sid}__x"]
        speed = arrays[f"{sid}__speed"]
        annot = {
            "Bump": [
                (a["start"], a["end"])
                for a in meta["annotations"]
                if a["label"] == "Bump"
            ],
            "Pothole": [
                (a["start"], a["end"])
                for a in meta["annotations"]
                if a["label"] == "Pothole"
            ],
        }
        threshold_events = simulate_threshold_brake(x, speed)
        starts = list(range(0, len(x) - WINDOW + 1, MODEL_STRIDE))
        probs = model_windows(model, x, mean, std, starts)
        state = threshold_state_per_sample(x, speed, threshold_events)
        model_only, model_added = simulate_model_brake(
            x,
            speed,
            probs,
            starts,
            labels,
            thresholds,
            threshold_state=state,
        )
        current_app = threshold_events + model_added
        totals["sessions"] += 1
        totals["duration_seconds"] += float(meta["duration_seconds"])
        totals["bump_events"] += len(annot["Bump"])
        totals["pothole_events"] += len(annot["Pothole"])
        totals["threshold_brake_total"] += len(threshold_events)
        totals["model_only_brake_total"] += len(model_only)
        totals["threshold_plus_model_additive_total"] += len(current_app)
        totals["threshold_brake_bump"] += count_overlap(threshold_events, annot["Bump"])
        totals["threshold_brake_pothole"] += count_overlap(
            threshold_events, annot["Pothole"]
        )
        totals["model_only_brake_bump"] += count_overlap(model_only, annot["Bump"])
        totals["model_only_brake_pothole"] += count_overlap(
            model_only, annot["Pothole"]
        )
        totals["threshold_plus_model_additive_bump"] += count_overlap(current_app, annot["Bump"])
        totals["threshold_plus_model_additive_pothole"] += count_overlap(
            current_app, annot["Pothole"]
        )
        totals["model_added_additive_total"] += len(model_added)
        totals["model_added_additive_bump"] += count_overlap(
            model_added, annot["Bump"]
        )
        totals["model_added_additive_pothole"] += count_overlap(
            model_added, annot["Pothole"]
        )

    report = {
        "experiment": "RoadSens-4M brake false alarms on Bump/Pothole intervals",
        "source": manifest["source"],
        "official_doi": manifest["official_doi"],
        "official_license": manifest["official_license"],
        "mirror_license_note": manifest["mirror_license_note"],
        "completeness_note": manifest["completeness_note"],
        "model": {
            "dir": str(model_dir),
            "version": metadata.get("version"),
            "labels": labels,
            "thresholds": thresholds,
            "source": metadata.get("source"),
        },
        "protocol": {
            "model_inference_stride_samples": MODEL_STRIDE,
            "model_window_samples": WINDOW,
            "sample_rate_hz": 50,
            "threshold_brake": "(app defaults) enter -2.7, exit -1.0, min 0.45 s, debounce 4 s, speed >= 2 m/s",
            "model_brake": "top class harsh_brake >= class threshold, speed >= 2 m/s, mode/app-branch debounce 4 s",
            "parallel_additive_sim": "threshold brake events plus model events added by the app's additive EventDetector pattern, evaluated with the supplied model; not a claim about the shipping BYD asset",
            "overlap_rule": "an event counts when its interval overlaps a Bump/Pothole annotation interval",
            "speed": "GPS position proxy from prepare_roadsens4m.py, not app fused speed",
            "limitations": [
                "The offline evaluator consumes TFLite/Keras probability outputs directly; the app classifier had a duplicate-softmax bug (confidence ceiling about 0.58) that made every 0.7 threshold unreachable. That bug was fixed on 2026-12-19 and still needs a real-device regression.",
                "This is an offline simulation of the app's detector branches, not an instrumented on-device measurement; it uses a GPS speed proxy and models only the brake branches.",
                "The supplied model is the Zenodo phone 3-class candidate, not the shipping BYD v2 asset. The additive totals are not a measurement of the current APK's model path.",
                "The combined CSV has no driver or original-trip IDs; only session-level provisional folds are possible. No model was trained on this mirror and it cannot replace the required driver/trip-grouped A7 training and acceptance set.",
                "RoadSens-4M has no harsh-brake/sharp-turn labels; this is false-alarm pre-research, not brake recall.",
                "Bump/Pothole are road-surface labels, not brake ground truth; a real brake during an anomaly cannot be distinguished here.",
                "Session clips are short and centered on road anomalies and low-speed; threshold baseline is very small, so a 50% relative reduction target cannot be meaningfully evaluated.",
                "The current app is additive, not a model-primary fallback; the separate model+fallback group still has to be implemented.",
                "Speed gates use a GPS proxy because the combined CSV has no speed column.",
                "Corner/lateral model outputs and threshold corner events are not part of this brake-focused table.",
                "The Kaggle mirror's licence field is Unknown and it is a subset; formal A7 use should re-run on the official RoadSens-4M version.",
            ],
        },
        "totals": totals,
        "per_session_fields": {
            "threshold_brake_total": "threshold brake events in the whole session",
            "model_only_brake_total": "model brake events when the threshold path is absent",
            "threshold_plus_model_additive_total": "threshold events + model events added by the app's additive pattern (simulation with the supplied model)",
            "note": "per-session counts are available in the input manifest/arrays; this report intentionally stores totals only",
        },
    }
    text = json.dumps(report, ensure_ascii=False, indent=2)
    if args.report:
        report_path = Path(args.report)
        report_path.parent.mkdir(parents=True, exist_ok=True)
        report_path.write_text(text, encoding="utf-8")
    print(text)
    print()
    print(
        "A7 note: this is public-data false-alarm pre-research only. "
        "Brake recall is not measurable here, and A7 remains pending."
    )


if __name__ == "__main__":
    main()
