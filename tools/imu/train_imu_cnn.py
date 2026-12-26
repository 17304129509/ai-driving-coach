#!/usr/bin/env python
"""Train / export the M17 IMU event classifier (1D-CNN, TFLite < 500 KB).

Works on either:
- the original BYD-only prepared set (3 classes: normal, harsh_brake, lateral), or
- the mixed BYD + CC0 set from prepare_combined.py (5 classes: normal, harsh_brake,
  sharp_turn, lane_change, harsh_accel).

The class names, folds and event labels all come from the manifest, so the same script
can also consume future phone captures (prepare_phone_captures.py).

Method
------
- 2.0 s windows @ 50 Hz, 0.2 s training stride, 0.1 s evaluation stride;
- 1D-CNN (Conv32-5, Conv32-3, MaxPool, Conv64-3, Conv64-3, GAP, Dropout, Dense);
- class-weighted sparse categorical cross-entropy, fixed seeds, fixed epochs;
- session-level folds: no window of a held-out session appears in training;
- window confusion matrix + event-level TP/FP/FN per event class (a prediction matches
  when it covers >= 50% of the ground-truth event; one prediction matches at most one
  event; unmatched predictions are false positives);
- for harsh braking also runs the app's threshold path on the same held-out sessions;
- trains the shipping model on every session and exports TFLite + metadata.

Public-data labels are not all equal: BYD event labels are original; CC0 event intervals
are weak kinematic labels derived from activity-run metadata (see prepare_combined.py).
This is preliminary evidence, not the final A7 acceptance run.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path

import numpy as np
import tensorflow as tf

SEED = 20261217
WINDOW = 100          # 2.0 s @ 50 Hz
TRAIN_STRIDE = 10     # 0.2 s
EVAL_STRIDE = 5       # 0.1 s
LABEL_THRESHOLD = 0.20
BATCH = 64
P_THRESHOLD = 0.70
EVENT_OVERLAP = 0.50  # prediction matches when it covers >= 50% of the GT event

# Mirrors DetectionConfig defaults in core/domain (no GPS speed is used in the offline
# baseline because the public sources lack a reliable speed channel; stated in report).
TH_BRAKE_ENTER = -2.7
TH_BRAKE_EXIT = -1.0
TH_BRAKE_MIN_S = 0.45
TH_BRAKE_DEBOUNCE_S = 4.0


def build_model(n_classes: int):
    inputs = tf.keras.Input(shape=(WINDOW, 4), name="imu_window")
    x = tf.keras.layers.Conv1D(32, 5, padding="same", activation="relu")(inputs)
    x = tf.keras.layers.BatchNormalization()(x)
    x = tf.keras.layers.Conv1D(32, 3, padding="same", activation="relu")(x)
    x = tf.keras.layers.MaxPooling1D(2)(x)
    x = tf.keras.layers.Conv1D(64, 3, padding="same", activation="relu")(x)
    x = tf.keras.layers.BatchNormalization()(x)
    x = tf.keras.layers.Conv1D(64, 3, padding="same", activation="relu")(x)
    x = tf.keras.layers.GlobalAveragePooling1D()(x)
    x = tf.keras.layers.Dropout(0.2)(x)
    outputs = tf.keras.layers.Dense(n_classes, activation="softmax", name="class_probs")(x)
    model = tf.keras.Model(inputs, outputs)
    model.compile(
        optimizer=tf.keras.optimizers.Adam(1e-3),
        loss="sparse_categorical_crossentropy",
        metrics=["accuracy"],
    )
    return model


def make_windows(x: np.ndarray, y: np.ndarray, stride: int, n_classes: int):
    xs, ys = [], []
    for s in range(0, len(x) - WINDOW + 1, stride):
        window_labels = y[s:s + WINDOW]
        event_counts = np.bincount(window_labels, minlength=n_classes)[1:].astype(np.float64)
        if event_counts.size and event_counts.max() / WINDOW >= LABEL_THRESHOLD:
            label = int(np.argmax(event_counts)) + 1
        else:
            label = 0
        xs.append(x[s:s + WINDOW])
        ys.append(label)
    if not xs:
        return np.empty((0, WINDOW, 4), np.float32), np.empty((0,), np.int64)
    return np.stack(xs).astype(np.float32), np.asarray(ys, dtype=np.int64)


def normalize(x: np.ndarray, mean: np.ndarray, std: np.ndarray):
    return (x - mean) / std


def channel_stats(x: np.ndarray):
    mean = x.mean(axis=0).astype(np.float32)
    std = (x.std(axis=0) + 1e-6).astype(np.float32)
    return mean, std


def class_weights(y: np.ndarray, n_classes: int):
    counts = np.bincount(y, minlength=n_classes).astype(np.float64)
    total = counts.sum()
    weights = {}
    for c in range(n_classes):
        weights[c] = float(total / (n_classes * max(counts[c], 1.0)))
    return counts.tolist(), weights


def merge_intervals(intervals, gap=0.5):
    if not intervals:
        return []
    intervals = sorted(intervals)
    merged = [list(intervals[0])]
    for start, end in intervals[1:]:
        if start - merged[-1][1] <= gap:
            merged[-1][1] = max(merged[-1][1], end)
        else:
            merged.append([start, end])
    return [tuple(m) for m in merged]


def union_events(first, second, gap=1.0):
    """Union used by 'threshold + model' (the app's additive integration)."""
    return merge_intervals(list(first) + list(second), gap=gap)


def match_events(preds, gts, overlap_fraction=EVENT_OVERLAP):
    """Event matching: one GT event may match one prediction at most.

    Predictions are 2 s windows while labeled events last ~1 s, so IoU would penalise
    a correct detection purely because the fixed window is longer than the event.
    Fixed rule: a prediction matches when it covers at least half of the ground-truth
    event; unmatched predictions are false positives.
    """
    used = set()
    tp = 0
    for g_start, g_end in gts:
        best_j, best_overlap = None, 0.0
        need = overlap_fraction * (g_end - g_start)
        for j, (p_start, p_end) in enumerate(preds):
            if j in used:
                continue
            inter = max(0.0, min(g_end, p_end) - max(g_start, p_start))
            if inter >= need and inter > best_overlap:
                best_j, best_overlap = j, inter
        if best_j is not None:
            used.add(best_j)
            tp += 1
    return tp, len(preds) - tp, len(gts) - tp


def predict_proba(model, x: np.ndarray, mean, std, stride=EVAL_STRIDE, batch=256):
    xs, starts = [], []
    for s in range(0, len(x) - WINDOW + 1, stride):
        xs.append(x[s:s + WINDOW])
        starts.append(s)
    if not xs:
        return np.empty((0, model.output_shape[-1])), np.empty((0,), np.int64)
    xn = normalize(np.stack(xs).astype(np.float32), mean, std)
    probs = model.predict(xn, batch_size=batch, verbose=0)
    return probs, np.asarray(starts, dtype=np.int64)


def events_from_probs(probs, starts, class_index, threshold=P_THRESHOLD):
    intervals = []
    for i, s in enumerate(starts):
        if probs[i, class_index] >= threshold:
            intervals.append((s / 50.0, (s + WINDOW - 1) / 50.0))
    return merge_intervals(intervals, gap=0.5)


def model_events(model, x, mean, std, class_index, threshold=P_THRESHOLD):
    probs, starts = predict_proba(model, x, mean, std)
    return events_from_probs(probs, starts, class_index, threshold)


def threshold_brake_events(x, debounce_s=TH_BRAKE_DEBOUNCE_S):
    """Approximation of EventDetector's threshold brake path without GPS speed."""
    a = x[:, 0]
    events = []
    active = False
    start = 0
    end_t = -1e9
    for i, value in enumerate(a):
        t = i / 50.0
        if not active:
            if value <= TH_BRAKE_ENTER and t - end_t >= debounce_s:
                active = True
                start = t
        else:
            if value >= TH_BRAKE_EXIT:
                if t - start >= TH_BRAKE_MIN_S:
                    events.append((start, t))
                active = False
                end_t = t
    if active and (len(a) - 1) / 50.0 - start >= TH_BRAKE_MIN_S:
        events.append((start, (len(a) - 1) / 50.0))
    return merge_intervals(events, gap=0.5)


def gt_events(manifest, session_id, label):
    events = manifest["sessions"][session_id]["events"]
    return [(e["start"], e["end"]) for e in events if e["label"] == label]


def source_of(manifest, session_id: str) -> str:
    group = manifest.get("sessions", {}).get(session_id, {}).get("source_group")
    if group:
        return str(group)
    return "byd" if session_id.startswith(("harsh_braking_", "lane_change_")) else "cc0"


def ratio(tot, key):
    tp, fp, fn = tot["tp"], tot["fp"], tot["fn"]
    if key == "recall":
        return tp / (tp + fn) if tp + fn else None
    if key == "precision":
        return tp / (tp + fp) if tp + fp else None
    return None


def with_ratios(tot):
    return {**tot, "recall": ratio(tot, "recall"), "precision": ratio(tot, "precision")}


def build_dataset(arrays, train_sessions, test_sessions, n_classes: int, train_stride: int):
    x_train, y_train, train_raw = [], [], []
    x_test, y_test = [], []
    for sid in train_sessions:
        x = arrays[f"{sid}__x"]
        y = arrays[f"{sid}__y"]
        wx, wy = make_windows(x, y, train_stride, n_classes)
        x_train.append(wx)
        y_train.append(wy)
        train_raw.append(x)
    for sid in test_sessions:
        x = arrays[f"{sid}__x"]
        y = arrays[f"{sid}__y"]
        wx, wy = make_windows(x, y, train_stride, n_classes)
        x_test.append(wx)
        y_test.append(wy)
    return (
        np.concatenate(x_train) if x_train else np.empty((0, WINDOW, 4), np.float32),
        np.concatenate(y_train) if y_train else np.empty((0,), np.int64),
        np.concatenate(train_raw, axis=0) if train_raw else np.empty((0, 4), np.float32),
        np.concatenate(x_test) if x_test else np.empty((0, WINDOW, 4), np.float32),
        np.concatenate(y_test) if y_test else np.empty((0,), np.int64),
    )


def confusion_matrix(y_true, y_pred, n_classes: int):
    matrix = np.zeros((n_classes, n_classes), dtype=int)
    for t, p in zip(y_true, y_pred):
        matrix[int(t), int(p)] += 1
    return matrix.tolist()


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", type=Path, default=Path(__file__).resolve().parent / "out")
    parser.add_argument("--sessions-file", type=Path, default=None,
                        help="npz with <session>__x / <session>__y; default <out>/byd_sessions.npz")
    parser.add_argument("--manifest-file", type=Path, default=None,
                        help="manifest json; default <out>/byd_manifest.json")
    parser.add_argument("--asset-dir", type=Path, default=None,
                        help="copy TFLite model + metadata next to the Android assets")
    parser.add_argument("--epochs", type=int, default=25)
    parser.add_argument("--train-stride", type=int, default=TRAIN_STRIDE,
                        help="samples between training windows (10 = 0.2 s @ 50 Hz)")
    parser.add_argument("--threshold", type=float, default=P_THRESHOLD,
                        help="fixed probability threshold for every event class")
    parser.add_argument("--version", default="imu-event-cnn-v2")
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    np.random.seed(SEED)
    tf.random.set_seed(SEED)
    tf.keras.utils.set_random_seed(SEED)

    sessions_npz = np.load(args.sessions_file or (args.out / "byd_sessions.npz"))
    manifest = json.loads(
        (args.manifest_file or (args.out / "byd_manifest.json")).read_text(encoding="utf-8")
    )
    label_names = manifest.get("label_names", ["normal", "harsh_brake", "lateral"])
    n_classes = len(label_names)
    all_sessions = sorted(manifest["sessions"].keys())
    event_classes = list(range(1, n_classes))
    brake_class = label_names.index("harsh_brake") if "harsh_brake" in label_names else 1

    fold_results = []
    oof_y_true, oof_y_pred = [], []
    totals_model = {ci: {"tp": 0, "fp": 0, "fn": 0} for ci in event_classes}
    totals_threshold = {"tp": 0, "fp": 0, "fn": 0}
    gt_totals = {ci: 0 for ci in event_classes}
    source_names = tuple(sorted({source_of(manifest, sid) for sid in all_sessions}))
    source_totals_model = {
        src: {ci: {"tp": 0, "fp": 0, "fn": 0} for ci in event_classes}
        for src in source_names
    }
    source_gt_totals = {src: {ci: 0 for ci in event_classes} for src in source_names}
    source_totals_threshold = {src: {"tp": 0, "fp": 0, "fn": 0} for src in source_names}
    totals_union = {"tp": 0, "fp": 0, "fn": 0}
    source_totals_union = {src: {"tp": 0, "fp": 0, "fn": 0} for src in source_names}

    for fold in manifest["folds"]:
        test_sessions = fold["test"]
        train_sessions = [s for s in all_sessions if s not in test_sessions]
        x_train, y_train, raw_train, x_test, y_test = build_dataset(
            sessions_npz, train_sessions, test_sessions, n_classes, args.train_stride
        )
        mean, std = channel_stats(raw_train)
        x_train_n = normalize(x_train, mean, std)
        x_test_n = normalize(x_test, mean, std)
        counts, weights = class_weights(y_train, n_classes)
        b = np.bincount(y_test, minlength=n_classes).tolist()

        model = build_model(n_classes)
        model.fit(
            x_train_n, y_train,
            batch_size=BATCH, epochs=args.epochs, class_weight=weights,
            verbose=0, shuffle=True,
        )
        pred = np.argmax(model.predict(x_test_n, batch_size=256, verbose=0), axis=1)
        matrix = confusion_matrix(y_test, pred, n_classes)
        oof_y_true.extend(y_test.tolist())
        oof_y_pred.extend(pred.tolist())

        # ---- event-level metrics per class over the held-out sessions ----
        fold_by_class = {ci: {"tp": 0, "fp": 0, "fn": 0} for ci in event_classes}
        fold_by_source = {
            src: {ci: {"tp": 0, "fp": 0, "fn": 0} for ci in event_classes}
            for src in source_names
        }
        fold_source_gt = {src: {ci: 0 for ci in event_classes} for src in source_names}
        fold_source_threshold = {src: {"tp": 0, "fp": 0, "fn": 0} for src in source_names}
        fold_union = {"tp": 0, "fp": 0, "fn": 0}
        fold_source_union = {src: {"tp": 0, "fp": 0, "fn": 0} for src in source_names}
        fold_threshold = {"tp": 0, "fp": 0, "fn": 0}
        fold_gt = {ci: 0 for ci in event_classes}
        for sid in test_sessions:
            x = sessions_npz[f"{sid}__x"]
            src = source_of(manifest, sid)
            probs, starts = predict_proba(model, x, mean, std)
            gts_by_class = {ci: gt_events(manifest, sid, ci) for ci in event_classes}
            threshold_preds = threshold_brake_events(x)
            for ci in event_classes:
                gts = gts_by_class[ci]
                preds = events_from_probs(probs, starts, ci, threshold=args.threshold)
                tp, fp, fn = match_events(preds, gts)
                fold_by_class[ci]["tp"] += tp
                fold_by_class[ci]["fp"] += fp
                fold_by_class[ci]["fn"] += fn
                fold_gt[ci] += len(gts)
                fold_by_source[src][ci]["tp"] += tp
                fold_by_source[src][ci]["fp"] += fp
                fold_by_source[src][ci]["fn"] += fn
                fold_source_gt[src][ci] += len(gts)
                if ci == brake_class:
                    utp, ufp, ufn = match_events(union_events(preds, threshold_preds), gts)
                    fold_union["tp"] += utp
                    fold_union["fp"] += ufp
                    fold_union["fn"] += ufn
                    fold_source_union[src]["tp"] += utp
                    fold_source_union[src]["fp"] += ufp
                    fold_source_union[src]["fn"] += ufn
            # threshold baseline only makes sense for braking
            ttp, tfp, tfn = match_events(threshold_preds, gts_by_class.get(brake_class, []))
            fold_threshold["tp"] += ttp
            fold_threshold["fp"] += tfp
            fold_threshold["fn"] += tfn
            fold_source_threshold[src]["tp"] += ttp
            fold_source_threshold[src]["fp"] += tfp
            fold_source_threshold[src]["fn"] += tfn

        for ci in event_classes:
            totals_model[ci]["tp"] += fold_by_class[ci]["tp"]
            totals_model[ci]["fp"] += fold_by_class[ci]["fp"]
            totals_model[ci]["fn"] += fold_by_class[ci]["fn"]
            gt_totals[ci] += fold_gt[ci]
            for src in source_names:
                source_totals_model[src][ci]["tp"] += fold_by_source[src][ci]["tp"]
                source_totals_model[src][ci]["fp"] += fold_by_source[src][ci]["fp"]
                source_totals_model[src][ci]["fn"] += fold_by_source[src][ci]["fn"]
                source_gt_totals[src][ci] += fold_source_gt[src][ci]
        for src in source_names:
            source_totals_threshold[src]["tp"] += fold_source_threshold[src]["tp"]
            source_totals_threshold[src]["fp"] += fold_source_threshold[src]["fp"]
            source_totals_threshold[src]["fn"] += fold_source_threshold[src]["fn"]
            source_totals_union[src]["tp"] += fold_source_union[src]["tp"]
            source_totals_union[src]["fp"] += fold_source_union[src]["fp"]
            source_totals_union[src]["fn"] += fold_source_union[src]["fn"]
        totals_union["tp"] += fold_union["tp"]
        totals_union["fp"] += fold_union["fp"]
        totals_union["fn"] += fold_union["fn"]
        totals_threshold["tp"] += fold_threshold["tp"]
        totals_threshold["fp"] += fold_threshold["fp"]
        totals_threshold["fn"] += fold_threshold["fn"]

        fold_results.append({
            "fold": fold["name"],
            "test_sessions": test_sessions,
            "train_windows": int(len(y_train)),
            "test_windows": int(len(y_test)),
            "train_class_counts": counts,
            "test_class_counts": b,
            "window_confusion_matrix": matrix,
            "window_accuracy": float((pred == y_test).mean()) if len(y_test) else None,
            "event_level": {
                label_names[ci]: {**fold_by_class[ci], "gt_events": int(fold_gt[ci])}
                for ci in event_classes
            },
            "event_level_by_source": {
                src: {
                    label_names[ci]: {
                        **fold_by_source[src][ci],
                        "gt_events": int(fold_source_gt[src][ci]),
                    }
                    for ci in event_classes
                }
                for src in source_names
            },
            "threshold_plus_model_harsh_brake": fold_union,
            "threshold_baseline_harsh_brake": fold_threshold,
            "mean": mean.tolist(),
            "std": std.tolist(),
        })
        print(
            f"{fold['name']}: windows {len(y_test)}, acc "
            f"{fold_results[-1]['window_accuracy']:.3f}, "
            + ", ".join(
                f"{label_names[ci]} GT {fold_gt[ci]} TP/FP/FN "
                f"{fold_by_class[ci]['tp']}/{fold_by_class[ci]['fp']}/{fold_by_class[ci]['fn']}"
                for ci in event_classes
            )
            + " | brake by source "
            + ", ".join(
                f"{src} "
                f"{fold_by_source[src][brake_class]['tp']}/"
                f"{fold_by_source[src][brake_class]['fp']}/"
                f"{fold_by_source[src][brake_class]['fn']}"
                for src in source_names
            )
        )

    aggregate = {
        "by_class": {
            label_names[ci]: {
                **with_ratios(totals_model[ci]),
                "gt_events": int(gt_totals[ci]),
            }
            for ci in event_classes
        },
        "threshold_baseline_harsh_brake": with_ratios(totals_threshold),
        "threshold_plus_model_harsh_brake": with_ratios(totals_union),
        "by_source": {
            src: {
                "by_class": {
                    label_names[ci]: {
                        **with_ratios(source_totals_model[src][ci]),
                        "gt_events": int(source_gt_totals[src][ci]),
                    }
                    for ci in event_classes
                },
                "threshold_baseline_harsh_brake": with_ratios(source_totals_threshold[src]),
                "threshold_plus_model_harsh_brake": with_ratios(source_totals_union[src]),
            }
            for src in source_names
        },
    }

    # ---- final model on every session (shipping weights) ----
    x_all, y_all, raw_all = [], [], []
    for sid in all_sessions:
        x = sessions_npz[f"{sid}__x"]
        y = sessions_npz[f"{sid}__y"]
        wx, wy = make_windows(x, y, args.train_stride, n_classes)
        x_all.append(wx)
        y_all.append(wy)
        raw_all.append(x)
    x_all = np.concatenate(x_all)
    y_all = np.concatenate(y_all)
    raw_all = np.concatenate(raw_all, axis=0)
    mean_all, std_all = channel_stats(raw_all)
    counts_all, weights_all = class_weights(y_all, n_classes)
    final_model = build_model(n_classes)
    final_model.fit(
        normalize(x_all, mean_all, std_all), y_all,
        batch_size=BATCH, epochs=args.epochs, class_weight=weights_all,
        verbose=0, shuffle=True,
    )
    final_model.save(args.out / "imu_event_cnn.keras")

    converter = tf.lite.TFLiteConverter.from_keras_model(final_model)
    tflite_model = converter.convert()
    tflite_path = args.out / "imu_event_cnn.tflite"
    tflite_path.write_bytes(tflite_model)

    # parity check: Keras vs TFLite on up to 32 held-out windows
    interpreter = tf.lite.Interpreter(model_content=tflite_model)
    interpreter.allocate_tensors()
    in_detail = interpreter.get_input_details()[0]
    out_detail = interpreter.get_output_details()[0]
    sample = normalize(x_test[:32], mean_all, std_all).astype(np.float32)
    max_delta = 0.0
    for row in sample:
        interpreter.set_tensor(in_detail["index"], row[None, ...])
        interpreter.invoke()
        tflite_out = interpreter.get_tensor(out_detail["index"])[0]
        keras_out = final_model.predict(row[None, ...], verbose=0)[0]
        max_delta = max(max_delta, float(np.max(np.abs(tflite_out - keras_out))))

    metadata = {
        "version": args.version,
        "window_samples": WINDOW,
        "sample_rate_hz": 50,
        "channels": ["longitudinal_accel_mps2", "lateral_accel_mps2", "vertical_accel_mps2", "yaw_rate_rads"],
        "labels": label_names,
        "mean": mean_all.tolist(),
        "std": std_all.tolist(),
        "p_threshold": args.threshold,
        "p_threshold_brake": args.threshold,
        "thresholds": {label_names[ci]: args.threshold for ci in event_classes},
        "model_bytes": len(tflite_model),
        "source": manifest["source"],
        "source_license": manifest["license"],
        "note": manifest.get("note", ""),
        "weak_supervision": manifest.get("weak_supervision"),
        "limitations": [
            "Public sources are not phone-recording sessions from this team; treat as preliminary.",
            "CC0 (Harvard Driving Events) event intervals are weak kinematic labels derived from activity-run metadata.",
            "BYD is car-mounted ~20 Hz; CC0 is phone-mounted ~8.8 Hz. Both resampled to 50 Hz; no new information.",
            "No speed/GPS speed gate in the offline threshold baseline.",
            "Sharp-turn, accel and lane-change classes have fewer independent events than braking.",
            "A7 speed-bump false-alarm criterion remains untested without labelled bump/pothole data.",
        ],
        "training_windows": int(len(y_all)),
        "training_class_counts": counts_all,
        "cv_window_accuracy": float(
            (np.asarray(oof_y_true) == np.asarray(oof_y_pred)).mean()
        ),
        "cv_event_level": aggregate,
        "folds": fold_results,
        "keras_vs_tflite_max_abs_delta": max_delta,
    }
    (args.out / "imu_event_model.json").write_text(
        json.dumps(metadata, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    if args.asset_dir:
        args.asset_dir.mkdir(parents=True, exist_ok=True)
        (args.asset_dir / "imu_event_cnn.tflite").write_bytes(tflite_model)
        (args.asset_dir / "imu_event_model.json").write_text(
            json.dumps(metadata, ensure_ascii=False, indent=2), encoding="utf-8"
        )
    print(f"wrote {tflite_path} ({len(tflite_model)/1024:.1f} KB)")
    print(json.dumps(aggregate, ensure_ascii=False, indent=2))
    print(f"keras vs tflite max abs delta: {max_delta:.6g}")


if __name__ == "__main__":
    main()
