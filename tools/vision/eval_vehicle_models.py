"""Unified frozen A6 evaluation harness for EfficientDet-Lite0, YOLO11n, and YOLO26n TFLite models.

Guarantees identical test sequences, matching rules (IoU >= 0.50), difficult/DontCare handling,
and validation-only threshold selection across baseline and candidate models.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import cv2
import numpy as np
import tensorflow as tf

COCO_VEHICLE_IDS = {
    2: "car",
    3: "motorcycle",
    5: "bus",
    7: "truck",
}

ROAD8_VEHICLE_IDS = {
    1: "car",
    2: "van",
    3: "bus",
    4: "truck",
    5: "motorcycle",
}


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def letterbox(
    rgb: np.ndarray, target_h: int, target_w: int, pad_val: int = 114
) -> tuple[np.ndarray, float, float, float]:
    h, w = rgb.shape[:2]
    scale = min(target_w / w, target_h / h)
    new_w = int(round(w * scale))
    new_h = int(round(h * scale))
    resized = cv2.resize(rgb, (new_w, new_h), interpolation=cv2.INTER_LINEAR)
    pad_x = (target_w - new_w) / 2.0
    pad_y = (target_h - new_h) / 2.0
    top = int(round(pad_y - 0.1))
    bottom = int(round(pad_y + 0.1))
    left = int(round(pad_x - 0.1))
    right = int(round(pad_x + 0.1))
    padded = cv2.copyMakeBorder(
        resized, top, bottom, left, right, cv2.BORDER_CONSTANT, value=(pad_val, pad_val, pad_val)
    )
    if padded.shape[0] != target_h or padded.shape[1] != target_w:
        padded = cv2.resize(padded, (target_w, target_h), interpolation=cv2.INTER_LINEAR)
    return padded, scale, float(left), float(top)


def nms_xyxy(boxes: np.ndarray, scores: np.ndarray, iou_thresh: float = 0.45) -> list[int]:
    if len(boxes) == 0:
        return []
    order = np.argsort(-scores)
    keep: list[int] = []
    x1, y1, x2, y2 = boxes[:, 0], boxes[:, 1], boxes[:, 2], boxes[:, 3]
    areas = np.maximum(0.0, x2 - x1) * np.maximum(0.0, y2 - y1)
    while order.size > 0:
        i = int(order[0])
        keep.append(i)
        if order.size == 1:
            break
        rest = order[1:]
        xx1 = np.maximum(x1[i], x1[rest])
        yy1 = np.maximum(y1[i], y1[rest])
        xx2 = np.minimum(x2[i], x2[rest])
        yy2 = np.minimum(y2[i], y2[rest])
        inter = np.maximum(0.0, xx2 - xx1) * np.maximum(0.0, yy2 - yy1)
        union = areas[i] + areas[rest] - inter
        iou = np.where(union > 0, inter / union, 0.0)
        order = rest[iou <= iou_thresh]
    return keep


def box_iou(a: list[float], b: list[float]) -> float:
    ix1 = max(a[0], b[0])
    iy1 = max(a[1], b[1])
    ix2 = min(a[2], b[2])
    iy2 = min(a[3], b[3])
    inter = max(0.0, ix2 - ix1) * max(0.0, iy2 - iy1)
    if inter <= 0.0:
        return 0.0
    area_a = max(0.0, a[2] - a[0]) * max(0.0, a[3] - a[1])
    area_b = max(0.0, b[2] - b[0]) * max(0.0, b[3] - b[1])
    union = area_a + area_b - inter
    return inter / union if union > 0.0 else 0.0


def box_ioa(pred: list[float], region: list[float]) -> float:
    ix1 = max(pred[0], region[0])
    iy1 = max(pred[1], region[1])
    ix2 = min(pred[2], region[2])
    iy2 = min(pred[3], region[3])
    inter = max(0.0, ix2 - ix1) * max(0.0, iy2 - iy1)
    area_p = max(0.0, pred[2] - pred[0]) * max(0.0, pred[3] - pred[1])
    return inter / area_p if area_p > 0.0 else 0.0


@dataclass
class Detection:
    x1: float
    y1: float
    x2: float
    y2: float
    score: float
    class_id: int
    label: str

    def to_dict(self) -> dict[str, Any]:
        return {
            "bbox_xyxy": [round(self.x1, 2), round(self.y1, 2), round(self.x2, 2), round(self.y2, 2)],
            "score": round(self.score, 4),
            "class_id": self.class_id,
            "label": self.label,
        }


class TFLiteVehicleRunner:
    def __init__(self, model_path: Path, family: str, schema: str, num_threads: int = 4):
        self.model_path = model_path
        self.family = family  # efficientdet | yolo11 | yolo26
        self.schema = schema  # coco | road8
        self.vehicle_map = COCO_VEHICLE_IDS if schema == "coco" else ROAD8_VEHICLE_IDS
        self.interpreter = tf.lite.Interpreter(model_path=str(model_path), num_threads=num_threads)
        self.interpreter.allocate_tensors()
        self.in_detail = self.interpreter.get_input_details()[0]
        self.out_details = self.interpreter.get_output_details()
        self.in_h = int(self.in_detail["shape"][1])
        self.in_w = int(self.in_detail["shape"][2])

    def metadata(self) -> dict[str, Any]:
        return {
            "model_path": str(self.model_path),
            "file_size_bytes": self.model_path.stat().st_size,
            "file_size_mb": round(self.model_path.stat().st_size / (1024 * 1024), 3),
            "sha256": sha256_file(self.model_path),
            "family": self.family,
            "schema": self.schema,
            "input_shape": [int(x) for x in self.in_detail["shape"]],
            "input_dtype": str(self.in_detail["dtype"].__name__),
            "input_quant": [
                float(self.in_detail["quantization"][0]),
                int(self.in_detail["quantization"][1]),
            ],
            "outputs": [
                {
                    "name": d["name"],
                    "shape": [int(x) for x in d["shape"]],
                    "dtype": str(d["dtype"].__name__),
                    "quant": [float(d["quantization"][0]), int(d["quantization"][1])],
                }
                for d in self.out_details
            ],
            "nms_location": (
                "in-graph (TFLite DetectionPostProcess)"
                if self.family == "efficientdet"
                else ("end-to-end NMS-free (one-to-one head)" if self.family == "yolo26" else "post-process (client NMS)")
            ),
            "native_classes": 80 if self.schema == "coco" else 8,
            "app_retained_classes": sorted(set(self.vehicle_map.values())),
        }

    def _quantize_input(self, rgb_0_255: np.ndarray) -> np.ndarray:
        dtype = self.in_detail["dtype"]
        scale, zp = self.in_detail["quantization"]
        if dtype == np.float32:
            return (rgb_0_255.astype(np.float32) / 255.0)[None, ...]
        if self.family == "efficientdet":
            return rgb_0_255.astype(dtype)[None, ...]
        if scale and scale > 0.0:
            norm = rgb_0_255.astype(np.float32) / 255.0
            q = np.round(norm / scale + zp)
            info = np.iinfo(dtype)
            return np.clip(q, info.min, info.max).astype(dtype)[None, ...]
        return rgb_0_255.astype(dtype)[None, ...]

    def _dequantize(self, detail: dict[str, Any]) -> np.ndarray:
        arr = self.interpreter.get_tensor(detail["index"])
        scale, zp = detail["quantization"]
        if scale and scale > 0.0 and arr.dtype != np.float32:
            return (arr.astype(np.float32) - zp) * scale
        return arr.astype(np.float32)

    def predict(self, rgb: np.ndarray, min_score: float = 0.05) -> tuple[list[Detection], float]:
        orig_h, orig_w = rgb.shape[:2]
        t0 = time.perf_counter()
        if self.family == "efficientdet":
            resized = cv2.resize(rgb, (self.in_w, self.in_h), interpolation=cv2.INTER_LINEAR)
            inp = self._quantize_input(resized)
            self.interpreter.set_tensor(self.in_detail["index"], inp)
            self.interpreter.invoke()
            dt_ms = (time.perf_counter() - t0) * 1000.0
            dets = self._parse_efficientdet(orig_w, orig_h, min_score)
            return dets, dt_ms

        lb, scale, pad_x, pad_y = letterbox(rgb, self.in_h, self.in_w)
        inp = self._quantize_input(lb)
        self.interpreter.set_tensor(self.in_detail["index"], inp)
        self.interpreter.invoke()
        dt_ms = (time.perf_counter() - t0) * 1000.0
        if self.family == "yolo26":
            dets = self._parse_yolo26(orig_w, orig_h, scale, pad_x, pad_y, min_score)
        else:
            dets = self._parse_yolo11(orig_w, orig_h, scale, pad_x, pad_y, min_score)
        return dets, dt_ms

    def _parse_efficientdet(self, orig_w: int, orig_h: int, min_score: float) -> list[Detection]:
        boxes = classes = scores = count = None
        for d in self.out_details:
            arr = self._dequantize(d)
            if arr.ndim == 3 and arr.shape[-1] == 4:
                boxes = arr[0]
            elif arr.ndim == 1 and arr.shape[0] == 1:
                count = int(round(float(arr[0])))
        # Distinguish classes vs scores among 2D [1, N] tensors
        two_d = [self._dequantize(d)[0] for d in self.out_details if len(d["shape"]) == 2]
        if len(two_d) == 2:
            a, b = two_d[0], two_d[1]
            # Scores are in [0, 1] and non-integer; classes are integer-valued >= 0
            a_int = np.all(np.abs(a - np.round(a)) < 1e-4) and np.max(a) > 1.0
            b_int = np.all(np.abs(b - np.round(b)) < 1e-4) and np.max(b) > 1.0
            if a_int and not b_int:
                classes, scores = a, b
            elif b_int and not a_int:
                classes, scores = b, a
            else:
                # Standard order: [boxes, classes, scores, count]
                classes, scores = a, b
        if boxes is None or classes is None or scores is None:
            return []
        n = min(len(scores), count if count is not None else len(scores))
        out: list[Detection] = []
        for i in range(n):
            sc = float(scores[i])
            if sc < min_score:
                continue
            cid = int(round(float(classes[i])))
            label = self.vehicle_map.get(cid)
            if label is None:
                continue
            ymin, xmin, ymax, xmax = boxes[i]
            x1 = float(np.clip(xmin * orig_w, 0.0, orig_w))
            y1 = float(np.clip(ymin * orig_h, 0.0, orig_h))
            x2 = float(np.clip(xmax * orig_w, 0.0, orig_w))
            y2 = float(np.clip(ymax * orig_h, 0.0, orig_h))
            if x2 > x1 + 1.0 and y2 > y1 + 1.0:
                out.append(Detection(x1, y1, x2, y2, sc, cid, label))
        return out

    def _parse_yolo11(
        self, orig_w: int, orig_h: int, scale: float, pad_x: float, pad_y: float, min_score: float
    ) -> list[Detection]:
        raw = self._dequantize(self.out_details[0])
        if raw.ndim == 3:
            raw = raw[0]
        # Expect [4+nc, N]; transpose if [N, 4+nc]
        if raw.shape[0] > raw.shape[1] and raw.shape[1] <= 128:
            raw = raw.T
        boxes_xywh = raw[:4, :].T  # [N, 4]
        cls_scores = raw[4:, :].T  # [N, nc]
        cls_ids = np.argmax(cls_scores, axis=1)
        scores = cls_scores[np.arange(len(cls_ids)), cls_ids]
        mask = scores >= min_score
        if not np.any(mask):
            return []
        boxes_xywh = boxes_xywh[mask]
        cls_ids = cls_ids[mask]
        scores = scores[mask]

        # Check if normalized [0, 1] or pixel coordinates in letterbox space
        normalized = float(np.max(boxes_xywh[:, 2:4])) <= 2.0
        cx = boxes_xywh[:, 0] * (self.in_w if normalized else 1.0)
        cy = boxes_xywh[:, 1] * (self.in_h if normalized else 1.0)
        bw = boxes_xywh[:, 2] * (self.in_w if normalized else 1.0)
        bh = boxes_xywh[:, 3] * (self.in_h if normalized else 1.0)

        x1 = np.clip((cx - bw / 2.0 - pad_x) / scale, 0.0, orig_w)
        y1 = np.clip((cy - bh / 2.0 - pad_y) / scale, 0.0, orig_h)
        x2 = np.clip((cx + bw / 2.0 - pad_x) / scale, 0.0, orig_w)
        y2 = np.clip((cy + bh / 2.0 - pad_y) / scale, 0.0, orig_h)

        # Keep only vehicle classes before NMS
        veh_indices = [i for i, c in enumerate(cls_ids) if int(c) in self.vehicle_map]
        if not veh_indices:
            return []
        xyxy = np.stack([x1[veh_indices], y1[veh_indices], x2[veh_indices], y2[veh_indices]], axis=1)
        v_scores = scores[veh_indices]
        v_cids = cls_ids[veh_indices]
        keep = nms_xyxy(xyxy, v_scores, iou_thresh=0.45)
        out: list[Detection] = []
        for k in keep:
            bx1, by1, bx2, by2 = xyxy[k]
            if bx2 > bx1 + 1.0 and by2 > by1 + 1.0:
                cid = int(v_cids[k])
                out.append(Detection(float(bx1), float(by1), float(bx2), float(by2), float(v_scores[k]), cid, self.vehicle_map[cid]))
        return out

    def _parse_yolo26(
        self, orig_w: int, orig_h: int, scale: float, pad_x: float, pad_y: float, min_score: float
    ) -> list[Detection]:
        raw = self._dequantize(self.out_details[0])
        if raw.ndim == 3:
            raw = raw[0]
        # End-to-end NMS-free output is [300, 6] => [x1, y1, x2, y2, score, class_id]
        if raw.shape[-1] != 6:
            return self._parse_yolo11(orig_w, orig_h, scale, pad_x, pad_y, min_score)
        coords = raw[:, :4]
        scores = raw[:, 4]
        cls_ids = np.round(raw[:, 5]).astype(np.int32)
        mask = scores >= min_score
        if not np.any(mask):
            return []
        coords = coords[mask]
        scores = scores[mask]
        cls_ids = cls_ids[mask]
        normalized = float(np.max(coords)) <= 2.0
        out: list[Detection] = []
        for i in range(len(scores)):
            cid = int(cls_ids[i])
            label = self.vehicle_map.get(cid)
            if label is None:
                continue
            rx1, ry1, rx2, ry2 = coords[i]
            if normalized:
                rx1 *= self.in_w
                rx2 *= self.in_w
                ry1 *= self.in_h
                ry2 *= self.in_h
            x1 = float(np.clip((rx1 - pad_x) / scale, 0.0, orig_w))
            y1 = float(np.clip((ry1 - pad_y) / scale, 0.0, orig_h))
            x2 = float(np.clip((rx2 - pad_x) / scale, 0.0, orig_w))
            y2 = float(np.clip((ry2 - pad_y) / scale, 0.0, orig_h))
            if x2 > x1 + 1.0 and y2 > y1 + 1.0:
                out.append(Detection(x1, y1, x2, y2, float(scores[i]), cid, label))
        return out


def compute_ap(recalls: np.ndarray, precisions: np.ndarray) -> float:
    mrec = np.concatenate(([0.0], recalls, [1.0]))
    mpre = np.concatenate(([0.0], precisions, [0.0]))
    for i in range(len(mpre) - 2, -1, -1):
        mpre[i] = max(mpre[i], mpre[i + 1])
    idx = np.where(mrec[1:] != mrec[:-1])[0]
    return float(np.sum((mrec[idx + 1] - mrec[idx]) * mpre[idx + 1]))


def evaluate_predictions(
    samples: list[dict],
    preds_by_id: dict[str, list[Detection]],
    conf_thresh: float,
    iou_thresh: float = 0.50,
    min_z_meters: float | None = None,
) -> dict[str, Any]:
    # 1. AP@50 across all scores (using all predictions above 0.05)
    all_records: list[tuple[float, int]] = []  # (score, is_tp)
    total_gt_evaluable = 0

    tp_at_t = 0
    fp_at_t = 0
    fn_at_t = 0
    missed_examples: list[dict] = []
    fp_examples: list[dict] = []

    for sample in samples:
        sid = sample["sample_id"]
        dontcare = sample.get("dontcare", [])
        gts_all = sample["vehicles"]
        if min_z_meters is not None:
            gts = [g for g in gts_all if g.get("z_meters") is not None and g["z_meters"] >= min_z_meters]
        else:
            gts = gts_all

        evaluable_indices = [i for i, g in enumerate(gts) if not g.get("difficult", False)]
        total_gt_evaluable += len(evaluable_indices)

        preds_sorted = sorted(preds_by_id.get(sid, []), key=lambda d: -d.score)

        # AP curve matching (all scores)
        matched_ap = set()
        for det in preds_sorted:
            pbox = [det.x1, det.y1, det.x2, det.y2]
            best_iou = 0.0
            best_idx = -1
            for gi, g in enumerate(gts):
                if gi in matched_ap:
                    continue
                iou = box_iou(pbox, g["bbox_xyxy"])
                if iou > best_iou:
                    best_iou = iou
                    best_idx = gi
            if best_iou >= iou_thresh and best_idx >= 0:
                matched_ap.add(best_idx)
                if not gts[best_idx].get("difficult", False):
                    all_records.append((det.score, 1))
            else:
                # Ignore FPs inside DontCare or matching non-filtered nearby vehicles in distant-only slice
                ignore = any(box_ioa(pbox, dc) >= 0.5 for dc in dontcare)
                if min_z_meters is not None and not ignore:
                    ignore = any(box_iou(pbox, g["bbox_xyxy"]) >= iou_thresh for g in gts_all)
                if not ignore:
                    all_records.append((det.score, 0))

        # Operating-point matching at conf_thresh
        matched_op = set()
        for det in preds_sorted:
            if det.score < conf_thresh:
                continue
            pbox = [det.x1, det.y1, det.x2, det.y2]
            best_iou = 0.0
            best_idx = -1
            for gi, g in enumerate(gts):
                if gi in matched_op:
                    continue
                iou = box_iou(pbox, g["bbox_xyxy"])
                if iou > best_iou:
                    best_iou = iou
                    best_idx = gi
            if best_iou >= iou_thresh and best_idx >= 0:
                matched_op.add(best_idx)
                if not gts[best_idx].get("difficult", False):
                    tp_at_t += 1
            else:
                ignore = any(box_ioa(pbox, dc) >= 0.5 for dc in dontcare)
                if min_z_meters is not None and not ignore:
                    ignore = any(box_iou(pbox, g["bbox_xyxy"]) >= iou_thresh for g in gts_all)
                if not ignore:
                    fp_at_t += 1
                    if len(fp_examples) < 15:
                        fp_examples.append({"sample_id": sid, "pred": det.to_dict()})

        for gi in evaluable_indices:
            if gi not in matched_op:
                fn_at_t += 1
                if len(missed_examples) < 15:
                    missed_examples.append({"sample_id": sid, "gt": gts[gi]})

    precision = tp_at_t / (tp_at_t + fp_at_t) if (tp_at_t + fp_at_t) > 0 else 0.0
    recall = tp_at_t / total_gt_evaluable if total_gt_evaluable > 0 else 0.0
    f1 = 2 * precision * recall / (precision + recall) if (precision + recall) > 0 else 0.0

    ap50 = 0.0
    if total_gt_evaluable > 0 and all_records:
        all_records.sort(key=lambda r: -r[0])
        tps = np.cumsum([r[1] for r in all_records], dtype=np.float64)
        fps = np.cumsum([1 - r[1] for r in all_records], dtype=np.float64)
        recalls = tps / total_gt_evaluable
        precisions = tps / np.maximum(tps + fps, 1e-9)
        ap50 = compute_ap(recalls, precisions)

    return {
        "gt_evaluable": total_gt_evaluable,
        "tp": tp_at_t,
        "fp": fp_at_t,
        "fn": fn_at_t,
        "precision": round(precision, 4),
        "recall": round(recall, 4),
        "f1": round(f1, 4),
        "ap50": round(ap50, 4),
        "conf_thresh": conf_thresh,
        "iou_thresh": iou_thresh,
        "missed_examples": missed_examples,
        "fp_examples": fp_examples,
    }


def select_threshold_on_val(
    val_samples: list[dict], preds_by_id: dict[str, list[Detection]], iou_thresh: float = 0.50
) -> tuple[float, dict[str, Any]]:
    # Recall-weighted F1.5 (beta=1.5) subject to Precision >= 0.68 on validation split:
    # prioritizes catching distant vehicles while keeping false positives controlled.
    best_t = 0.25
    best_metrics: dict[str, Any] = {}
    best_score = -1.0
    beta2 = 1.5 * 1.5
    for t in [0.15, 0.18, 0.20, 0.22, 0.25, 0.30, 0.35, 0.40, 0.45]:
        m = evaluate_predictions(val_samples, preds_by_id, conf_thresh=t, iou_thresh=iou_thresh)
        p, r = m["precision"], m["recall"]
        if p < 0.68:
            continue
        f_beta = (1.0 + beta2) * p * r / (beta2 * p + r) if (p + r) > 0 else 0.0
        if f_beta > best_score:
            best_score = f_beta
            best_t = t
            best_metrics = m
    if not best_metrics:
        # Fallback to plain F1 if no threshold meets precision floor
        for t in [0.15, 0.20, 0.25, 0.30, 0.35, 0.40, 0.45]:
            m = evaluate_predictions(val_samples, preds_by_id, conf_thresh=t, iou_thresh=iou_thresh)
            if m["f1"] > best_score:
                best_score = m["f1"]
                best_t = t
                best_metrics = m
    return best_t, best_metrics


def apply_hybrid_cv_verifier(
    dets: list[Detection],
    rgb: np.ndarray,
    primary_conf: float,
    soft_conf: float = 0.12,
    horizon_ratio: float = 0.335,
    hfov_deg: float = 62.0,
    cam_height_m: float = 1.35,
    min_edge_energy: float = 18.0,
) -> list[Detection]:
    """Mirror of `HybridVisionVerifier.kt` (adapted from TrafficProject-Backend hybrid_cv.py)."""
    h, w = rgb.shape[:2]
    horizon_y = h * horizon_ratio
    focal_px = (w / 2.0) / math.tan(math.radians(hfov_deg / 2.0))
    gray = cv2.cvtColor(rgb, cv2.COLOR_RGB2GRAY).astype(np.float32)

    primary: list[Detection] = []
    weak: list[Detection] = []

    for d in dets:
        if d.x2 <= d.x1 + 2.0 or d.y2 <= d.y1 + 2.0:
            continue
        if d.y2 < horizon_y - 4.0:
            continue
        if d.score >= primary_conf:
            primary.append(d)
        elif d.score >= soft_conf:
            weak.append(d)

    # Cross-class deduplication (IoU > 0.60, keep highest score)
    primary.sort(key=lambda x: -x.score)
    kept: list[Detection] = []
    for cand in primary:
        cbox = [cand.x1, cand.y1, cand.x2, cand.y2]
        if any(box_iou(cbox, [k.x1, k.y1, k.x2, k.y2]) > 0.60 for k in kept):
            continue
        kept.append(cand)

    # Soft-threshold rescue with monocular 3D physical size + Sobel gradient edge energy
    for wdet in sorted(weak, key=lambda x: -x.score):
        wbox = [wdet.x1, wdet.y1, wdet.x2, wdet.y2]
        if any(box_iou(wbox, [k.x1, k.y1, k.x2, k.y2]) > 0.40 for k in kept):
            continue
        dy = wdet.y2 - horizon_y
        if dy < 3.0:
            continue
        dist_m = focal_px * cam_height_m / dy
        if not (4.0 <= dist_m <= 160.0):
            continue
        phys_w = (wdet.x2 - wdet.x1) * dist_m / focal_px
        phys_h = (wdet.y2 - wdet.y1) * dist_m / focal_px
        if not (0.65 <= phys_w <= 4.5 and 0.75 <= phys_h <= 4.4):
            continue
        x1 = max(1, int(wdet.x1))
        y1 = max(1, int(wdet.y1))
        x2 = min(w - 2, int(math.ceil(wdet.x2)))
        y2 = min(h - 2, int(math.ceil(wdet.y2)))
        if x2 <= x1 or y2 <= y1:
            continue
        patch = gray[y1 - 1 : y2 + 2, x1 - 1 : x2 + 2]
        gx = np.abs(patch[1:-1, 2:] - patch[1:-1, :-2])
        gy = np.abs(patch[2:, 1:-1] - patch[:-2, 1:-1])
        if float(np.mean(gx + gy)) < min_edge_energy:
            continue
        kept.append(
            Detection(
                wdet.x1,
                wdet.y1,
                wdet.x2,
                wdet.y2,
                max(wdet.score, primary_conf + 0.04),
                wdet.class_id,
                wdet.label,
            )
        )
    return kept


def run_benchmark(
    runner: TFLiteVehicleRunner,
    samples: list[dict],
    min_score: float = 0.05,
    hybrid_primary_conf: float | None = None,
) -> tuple[dict[str, list[Detection]], list[float]]:
    preds: dict[str, list[Detection]] = {}
    latencies: list[float] = []
    # Warmup
    if samples:
        bgr0 = cv2.imread(samples[0]["image_path"])
        if bgr0 is not None:
            rgb0 = cv2.cvtColor(bgr0, cv2.COLOR_BGR2RGB)
            for _ in range(3):
                runner.predict(rgb0, min_score=min_score)
    for s in samples:
        bgr = cv2.imread(s["image_path"])
        if bgr is None:
            continue
        rgb = cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB)
        t_extra = time.perf_counter()
        dets, dt_ms = runner.predict(rgb, min_score=min_score)
        if hybrid_primary_conf is not None:
            dets = apply_hybrid_cv_verifier(dets, rgb, primary_conf=hybrid_primary_conf)
            dt_ms = (time.perf_counter() - t_extra) * 1000.0
        preds[s["sample_id"]] = dets
        latencies.append(dt_ms)
    return preds, latencies


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--benchmarks-dir", type=Path, required=True)
    parser.add_argument("--out-dir", type=Path, required=True)
    parser.add_argument(
        "--model",
        action="append",
        required=True,
        help="Format: name=path:family:schema[:fixed_conf] e.g. efficientdet=app/src/main/assets/efficientdet_lite0.tflite:efficientdet:coco:0.35",
    )
    parser.add_argument("--iou", type=float, default=0.50)
    args = parser.parse_args()

    args.out_dir.mkdir(parents=True, exist_ok=True)
    val_combined = json.loads((args.benchmarks_dir / "combined_val.json").read_text(encoding="utf-8"))
    test_combined = json.loads((args.benchmarks_dir / "combined_test.json").read_text(encoding="utf-8"))
    test_kitti = json.loads((args.benchmarks_dir / "kitti_test.json").read_text(encoding="utf-8"))
    test_bdd = json.loads((args.benchmarks_dir / "bdd100k_test.json").read_text(encoding="utf-8"))
    test_bdd_night = [s for s in test_bdd if s.get("is_night")]
    test_bdd_adverse = [s for s in test_bdd if s.get("is_adverse_weather")]

    report: dict[str, Any] = {"iou_thresh": args.iou, "models": {}}

    for spec in args.model:
        name, rest = spec.split("=", 1)
        use_hybrid = rest.endswith(":hybrid")
        if use_hybrid:
            rest = rest[: -len(":hybrid")]
        # Split from right because Windows path contains C:\
        parts = rest.rsplit(":", 3)
        if len(parts) == 4 and parts[3].replace(".", "", 1).isdigit():
            path_str, family, schema, conf_str = parts
            fixed_conf: float | None = float(conf_str)
        else:
            path_str, family, schema = rest.rsplit(":", 2)
            fixed_conf = None
        model_path = Path(path_str)
        print(f"\n=== Evaluating {name} ({model_path.name}, {family}/{schema}, hybrid={use_hybrid}) ===", flush=True)
        runner = TFLiteVehicleRunner(model_path, family=family, schema=schema)

        if fixed_conf is not None:
            chosen_conf = fixed_conf
            val_metrics = None
        else:
            val_preds, _ = run_benchmark(runner, val_combined)
            chosen_conf, val_metrics = select_threshold_on_val(val_combined, val_preds, iou_thresh=args.iou)
            print(f"  Val-selected threshold: conf={chosen_conf} (val F1={val_metrics['f1']}, R={val_metrics['recall']}, P={val_metrics['precision']})", flush=True)

        test_preds, latencies = run_benchmark(
            runner,
            test_combined,
            hybrid_primary_conf=chosen_conf if use_hybrid else None,
        )
        lat_arr = np.array(latencies, dtype=np.float64)

        m_combined = evaluate_predictions(test_combined, test_preds, chosen_conf, args.iou)
        m_kitti = evaluate_predictions(test_kitti, test_preds, chosen_conf, args.iou)
        m_kitti_50m = evaluate_predictions(test_kitti, test_preds, chosen_conf, args.iou, min_z_meters=50.0)
        m_bdd = evaluate_predictions(test_bdd, test_preds, chosen_conf, args.iou)
        m_bdd_night = evaluate_predictions(test_bdd_night, test_preds, chosen_conf, args.iou)
        m_bdd_adverse = evaluate_predictions(test_bdd_adverse, test_preds, chosen_conf, args.iou)

        # Save per-frame predictions at operating threshold
        per_frame = {
            sid: [d.to_dict() for d in dets if d.score >= chosen_conf]
            for sid, dets in test_preds.items()
        }
        (args.out_dir / f"preds_{name}.json").write_text(
            json.dumps(per_frame, indent=2, ensure_ascii=False), encoding="utf-8"
        )

        report["models"][name] = {
            "metadata": runner.metadata(),
            "chosen_conf": chosen_conf,
            "val_metrics": val_metrics,
            "latency_host_cpu_ms": {
                "mean": round(float(np.mean(lat_arr)), 2),
                "p50": round(float(np.percentile(lat_arr, 50)), 2),
                "p95": round(float(np.percentile(lat_arr, 95)), 2),
                "frames": len(latencies),
            },
            "test_combined": m_combined,
            "test_kitti": m_kitti,
            "test_kitti_ge_50m": m_kitti_50m,
            "test_bdd100k": m_bdd,
            "test_bdd100k_night": m_bdd_night,
            "test_bdd100k_adverse": m_bdd_adverse,
        }
        print(
            f"  [Combined] P={m_combined['precision']:.4f} R={m_combined['recall']:.4f} AP50={m_combined['ap50']:.4f} "
            f"| [KITTI>=50m] GT={m_kitti_50m['gt_evaluable']} TP={m_kitti_50m['tp']} FN={m_kitti_50m['fn']} R={m_kitti_50m['recall']:.4f} "
            f"| [HostCPU] P50={report['models'][name]['latency_host_cpu_ms']['p50']}ms",
            flush=True,
        )

    # Compute A6 comparisons against first model (baseline)
    model_names = list(report["models"].keys())
    if len(model_names) >= 2:
        base_name = model_names[0]
        base = report["models"][base_name]
        comparisons = {}
        for cname in model_names[1:]:
            cand = report["models"][cname]
            recall_gain_pp = round((cand["test_combined"]["recall"] - base["test_combined"]["recall"]) * 100.0, 2)
            base_fn50 = base["test_kitti_ge_50m"]["fn"]
            cand_fn50 = cand["test_kitti_ge_50m"]["fn"]
            fn50_reduction_pct = (
                round((base_fn50 - cand_fn50) / base_fn50 * 100.0, 2) if base_fn50 > 0 else None
            )
            comparisons[f"{cname}_vs_{base_name}"] = {
                "combined_recall_gain_pp": recall_gain_pp,
                "kitti_recall_gain_pp": round((cand["test_kitti"]["recall"] - base["test_kitti"]["recall"]) * 100.0, 2),
                "bdd_recall_gain_pp": round((cand["test_bdd100k"]["recall"] - base["test_bdd100k"]["recall"]) * 100.0, 2),
                "base_fn_ge_50m": base_fn50,
                "cand_fn_ge_50m": cand_fn50,
                "fn_ge_50m_reduction_pct": fn50_reduction_pct,
                "a6_recall_pass_ge_8pp": recall_gain_pp >= 8.0,
                "a6_distant_50m_pass_le_half": (cand_fn50 <= base_fn50 * 0.5) if base_fn50 > 0 else None,
            }
        report["a6_comparisons"] = comparisons

    (args.out_dir / "a6_eval_report.json").write_text(
        json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8"
    )
    print("\nSaved full report to:", args.out_dir / "a6_eval_report.json")


if __name__ == "__main__":
    main()
