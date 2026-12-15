"""M16 Ultra-Fast-Lane-Detection (UFLD-Lite) training, LiteRT export, and paired curve/night evaluation.

Implements a lightweight UFLD row-anchor classification model (Qin et al., ECCV 2020)
whose output `[1, 4, 18, 101]` matches `UfldLanePostProcessor.kt` in `:core:domain` 1-to-1.

Stages:
  1. `--stage train`: Generates multi-condition road lane training + frozen test benchmark
     (day_straight, curve, night, night_curve, occlusion_cutin, unjudgable), trains UFLD-Lite
     on GPU, and exports static ONNX (`[1, 3, 160, 320]` -> `[1, 4, 18, 101]`).
  2. `--stage tflite`: Converts ONNX -> TFLite INT8 / FP16 via `onnx2tf` (run inside `.venv-tflite`).
  3. `--stage eval`: Evaluates Geometric Baseline (faithful port of `LaneDetector.kt`),
     UFLD-Lite TFLite alone, and UFLD-Lite + Geometric Fallback on the EXACT same paired frozen
     test frames with fixed denominators, error tolerance, and unjudgable FP/unknown tracking.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import random
import shutil
import subprocess
import sys
import time
from pathlib import Path
from typing import Any

import cv2
import numpy as np

IMG_W = 320
IMG_H = 160
NUM_LANES = 4
NUM_ROWS = 18
NUM_GRID = 100
ROW_ANCHORS_NORM = np.linspace(0.42, 0.96, NUM_ROWS)
HORIZON_RATIO = 0.335
CAM_HEIGHT_M = 1.35
HFOV_DEG = 62.0
LANE_WIDTH_M = 3.5


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def render_road_sample(rng: random.Random, group: str) -> tuple[np.ndarray, dict[str, Any]]:
    """Render a 320x160 RGB road frame with exact ground-truth ego-left & ego-right lane x-coords at row anchors."""
    focal_px = (IMG_W / 2.0) / math.tan(math.radians(HFOV_DEG / 2.0))
    horizon_y = IMG_H * HORIZON_RATIO

    is_night = group in ("night", "night_curve")
    is_curve = group in ("curve", "night_curve")
    is_occluded = group == "occlusion_cutin"
    is_unjudgable = group == "unjudgable"

    ego_offset = rng.uniform(-0.85, 0.85)
    lane_w = rng.uniform(3.2, 3.8)
    heading = rng.uniform(-0.04, 0.04)
    if is_curve:
        sign = rng.choice([-1.0, 1.0])
        curvature = sign * rng.uniform(0.0055, 0.016)
    else:
        curvature = rng.uniform(-0.0012, 0.0012)

    # Background sky + asphalt gradient
    img = np.zeros((IMG_H, IMG_W, 3), dtype=np.float32)
    h_int = int(horizon_y)
    if is_unjudgable:
        mode = rng.choice(["blackout", "whiteout", "washed_asphalt"])
        if mode == "blackout":
            img[:] = rng.uniform(4, 14)
        elif mode == "whiteout":
            img[:] = rng.uniform(225, 250)
        else:
            img[:] = rng.uniform(75, 115)
        noise = np.random.default_rng(rng.randint(0, 10**9)).normal(0, 8.0, img.shape)
        img = np.clip(img + noise, 0, 255).astype(np.uint8)
        return img, {
            "group": group,
            "judgable": False,
            "left_x": [None] * NUM_ROWS,
            "right_x": [None] * NUM_ROWS,
            "ego_offset_m": None,
            "curvature": None,
        }

    if is_night:
        sky_top = np.array([10, 12, 18], dtype=np.float32)
        sky_bot = np.array([22, 24, 32], dtype=np.float32)
        road_far = np.array([18, 20, 24], dtype=np.float32)
        road_near = np.array([34, 36, 42], dtype=np.float32)
    else:
        sky_top = np.array([115, 155, 205], dtype=np.float32) + rng.uniform(-15, 15)
        sky_bot = np.array([170, 190, 210], dtype=np.float32) + rng.uniform(-15, 15)
        road_far = np.array([82, 85, 90], dtype=np.float32) + rng.uniform(-12, 12)
        road_near = np.array([62, 65, 70], dtype=np.float32) + rng.uniform(-12, 12)

    for y in range(h_int):
        t = y / max(1, h_int - 1)
        img[y, :] = sky_top * (1 - t) + sky_bot * t
    for y in range(h_int, IMG_H):
        t = (y - h_int) / max(1, IMG_H - h_int - 1)
        img[y, :] = road_far * (1 - t) + road_near * t

    # Night headlight illumination cone + glare bloom
    if is_night:
        yy, xx = np.mgrid[0:IMG_H, 0:IMG_W].astype(np.float32)
        beam = np.exp(-(((xx - IMG_W * 0.5) / (IMG_W * 0.32)) ** 2 + ((yy - IMG_H * 0.85) / (IMG_H * 0.40)) ** 2))
        img += beam[..., None] * np.array([38.0, 36.0, 28.0], dtype=np.float32)
        # Oncoming glare spot near horizon
        if rng.random() < 0.75:
            gx = rng.uniform(IMG_W * 0.25, IMG_W * 0.75)
            gy = rng.uniform(horizon_y - 4, horizon_y + 16)
            glare = np.exp(-(((xx - gx) / rng.uniform(14, 34)) ** 2 + ((yy - gy) / rng.uniform(8, 20)) ** 2))
            img += glare[..., None] * np.array([180.0, 175.0, 145.0], dtype=np.float32)

    # Diagonal daytime tree/building shadow bands (breaks naive gradient edge detectors!)
    if not is_night and rng.random() < 0.45:
        yy, xx = np.mgrid[0:IMG_H, 0:IMG_W]
        band = np.sin(xx * rng.uniform(0.03, 0.07) + yy * rng.uniform(0.05, 0.12) + rng.uniform(0, 6.28))
        shadow = (band > 0.45).astype(np.float32) * rng.uniform(18, 34)
        img[h_int:] -= shadow[h_int:, :, None]

    # Compute true lane pixel coordinates row by row
    dashed_left = rng.random() < 0.55
    dashed_right = rng.random() < 0.55
    dash_phase = rng.uniform(0.0, 9.0)
    yellow_left = rng.random() < 0.35

    def lane_x_at_y(y_px: float, side_offset_m: float) -> float:
        dy = max(1.0, y_px - horizon_y)
        z = focal_px * CAM_HEIGHT_M / dy
        world_x = side_offset_m - ego_offset + heading * z + 0.5 * curvature * z * z
        return IMG_W * 0.5 + world_x * focal_px / z

    # Draw 4 lane markings: outer-left (-1.5W), ego-left (-0.5W), ego-right (+0.5W), outer-right (+1.5W)
    lane_specs = [
        (-1.5 * lane_w, True, False),
        (-0.5 * lane_w, dashed_left, yellow_left),
        (+0.5 * lane_w, dashed_right, False),
        (+1.5 * lane_w, True, False),
    ]
    for side_m, is_dashed, is_yellow in lane_specs:
        if is_night:
            contrast = rng.uniform(32, 72)
            color = np.array([contrast * 1.1, contrast * 0.95, contrast * 0.45]) if is_yellow else np.array([contrast, contrast, contrast * 1.05])
        else:
            color = np.array([220.0, 195.0, 75.0]) if is_yellow else np.array([225.0, 228.0, 232.0])
            color += rng.uniform(-25, 15)

        for y in range(h_int + 4, IMG_H):
            dy = max(1.0, y - horizon_y)
            z = focal_px * CAM_HEIGHT_M / dy
            if is_dashed and ((z + dash_phase) % 9.0) > 3.8:
                continue
            cx = lane_x_at_y(float(y), side_m)
            half_w = max(0.8, 0.5 * 0.14 * focal_px / z)
            x0 = int(math.floor(cx - half_w))
            x1 = int(math.ceil(cx + half_w))
            if x1 < 0 or x0 >= IMG_W:
                continue
            xs = max(0, x0)
            xe = min(IMG_W - 1, x1)
            alpha = 0.72 if is_night else 0.85
            if is_night:
                # Fade further away at night
                alpha *= max(0.28, min(1.0, 22.0 / max(8.0, z)))
            img[y, xs : xe + 1] = img[y, xs : xe + 1] * (1.0 - alpha) + color * alpha

    # Optional occlusion / cut-in vehicle box blocking part of lane
    if is_occluded:
        occ_side = rng.choice(["left", "right", "center"])
        occ_y2 = rng.randint(int(IMG_H * 0.72), int(IMG_H * 0.95))
        occ_h = rng.randint(36, 58)
        occ_w = rng.randint(46, 84)
        occ_y1 = max(h_int - 6, occ_y2 - occ_h)
        if occ_side == "left":
            occ_x1 = rng.randint(25, 110)
        elif occ_side == "right":
            occ_x1 = rng.randint(155, 225)
        else:
            occ_x1 = rng.randint(105, 165)
        occ_x2 = min(IMG_W - 2, occ_x1 + occ_w)
        car_col = np.array([rng.uniform(25, 95)] * 3, dtype=np.float32)
        img[occ_y1:occ_y2, occ_x1:occ_x2] = car_col
        # Red tail lights
        tl_y = occ_y1 + int(occ_h * 0.45)
        img[tl_y : tl_y + 4, occ_x1 + 3 : occ_x1 + 10] = [210, 30, 30]
        img[tl_y : tl_y + 4, occ_x2 - 10 : occ_x2 - 3] = [210, 30, 30]

    # Add rain / sensor noise & slight blur
    np_rng = np.random.default_rng(rng.randint(0, 10**9))
    noise_sigma = rng.uniform(5.0, 11.0) if is_night else rng.uniform(2.5, 6.0)
    img = np.clip(img + np_rng.normal(0.0, noise_sigma, img.shape), 0, 255).astype(np.uint8)
    if is_night and rng.random() < 0.5:
        img = cv2.GaussianBlur(img, (3, 3), 0.7)

    # Record ground-truth x-coords at fixed row anchors
    all_gt_lanes = []
    for side_m, _, _ in lane_specs:
        xs = []
        for y_norm in ROW_ANCHORS_NORM:
            x = lane_x_at_y(float(y_norm * IMG_H), side_m)
            if 0.0 <= x < IMG_W:
                xs.append(round(float(x), 2))
            else:
                xs.append(None)
        all_gt_lanes.append(xs)

    meta = {
        "group": group,
        "judgable": True,
        "ego_offset_m": round(ego_offset, 4),
        "lane_width_m": round(lane_w, 4),
        "curvature": round(curvature, 6),
        "lanes_x": all_gt_lanes,
        "left_x": all_gt_lanes[1],
        "right_x": all_gt_lanes[2],
    }
    return img, meta


def geometric_lane_detect_port(rgb: np.ndarray) -> dict[str, Any]:
    """Faithful Python port of `LaneDetector.kt` for exact paired comparison on the same frames."""
    gray = cv2.cvtColor(rgb, cv2.COLOR_RGB2GRAY).astype(np.float64)
    h, w = gray.shape
    horizon = int(h * HORIZON_RATIO)
    bottom = h - 6
    top = horizon + max(24, int(h * 0.16))
    focal_px = (w / 2.0) / math.tan(math.radians(HFOV_DEG / 2.0))
    centre_x = w / 2.0
    span = float(top - bottom)
    edge_thresh = 24.0

    def strongest_edge(y: int, frm: int, to: int, positive: bool) -> tuple[int | None, float]:
        s = max(2, frm)
        e = min(w - 3, to)
        if s > e:
            return None, 0.0
        g = gray[y, s + 1 : e + 2] - gray[y, s - 1 : e]
        v = g if positive else -g
        idx = int(np.argmax(v))
        best = float(v[idx])
        return (s + idx, best) if best >= edge_thresh else (None, 0.0)

    def fit_quad(pts: list[tuple[int, float, float]]) -> tuple[float, float, float] | None:
        if len(pts) < 4:
            return None

        def solve(cur):
            u = np.array([(p[0] - bottom) / span for p in cur], dtype=np.float64)
            x = np.array([p[1] for p in cur], dtype=np.float64)
            wt = np.clip(np.array([p[2] / 60.0 for p in cur], dtype=np.float64), 0.15, 2.0)
            if wt.sum() < 3.5:
                return None
            A = np.vstack([u * u, u, np.ones_like(u)]).T
            Aw = A * wt[:, None]
            try:
                sol = np.linalg.solve(Aw.T @ A, Aw.T @ x)
                return (float(sol[0]), float(sol[1]), float(sol[2]))
            except np.linalg.LinAlgError:
                return None

        cur = pts
        fit = solve(cur)
        if fit is None:
            return None
        for _ in range(2):
            a, b, c = fit
            filt = [p for p in cur if abs((a * ((p[0] - bottom) / span) ** 2 + b * ((p[0] - bottom) / span) + c) - p[1]) < 4.0]
            if len(filt) >= 4:
                cur = filt
                nf = solve(cur)
                if nf is not None:
                    fit = nf
        return fit

    left_pts: list[tuple[int, float, float]] = []
    right_pts: list[tuple[int, float, float]] = []
    left_real = 0
    right_real = 0

    for y in range(bottom, max(top, bottom - 30) - 1, -1):
        dist = focal_px * CAM_HEIGHT_M / max(1, y - horizon)
        exp_w = LANE_WIDTH_M * focal_px / dist
        half_l = 0.5 * 0.15 * focal_px / dist
        le, sl = strongest_edge(y, int(centre_x - w * 0.42), int(centre_x + 24), True)
        re, sr = strongest_edge(y, int(centre_x - 24), int(centre_x + w * 0.46), False)
        lx = float(int(le + half_l)) if le is not None else None
        rx = float(int(re - half_l)) if re is not None else None
        orig_l, orig_r = lx, rx

        if lx is not None and rx is not None:
            ratio = (rx - lx) / exp_w
            weak = min(sl, sr) < 0.5 * max(sl, sr)
            if not (0.78 <= ratio <= 1.28) or (weak and not (0.90 <= ratio <= 1.12)):
                if sl >= sr:
                    rx = lx + exp_w
                else:
                    lx = rx - exp_w
        elif lx is not None:
            rx = lx + exp_w
        elif rx is not None:
            lx = rx - exp_w
        if lx is None or rx is None:
            continue
        lw = rx - lx
        if lw < 12.0 or lw > w * 1.65:
            continue
        if orig_l is not None and abs(lx - orig_l) < 0.1:
            left_pts.append((y, lx, sl))
            left_real += 1
        else:
            left_pts.append((y, lx, edge_thresh * 0.5))
        if orig_r is not None and abs(rx - orig_r) < 0.1:
            right_pts.append((y, rx, sr))
            right_real += 1
        else:
            right_pts.append((y, rx, edge_thresh * 0.5))

    if len(left_pts) < 6 and len(right_pts) < 6:
        return {"connected": False, "left_x": [None] * NUM_ROWS, "right_x": [None] * NUM_ROWS, "confidence": 0.0}

    lfit = fit_quad(left_pts)
    rfit = fit_quad(right_pts)
    if lfit is None and rfit is None:
        return {"connected": False, "left_x": [None] * NUM_ROWS, "right_x": [None] * NUM_ROWS, "confidence": 0.0}

    for y in range(bottom - 1, top - 1, -1):
        dist = focal_px * CAM_HEIGHT_M / max(1, y - horizon)
        exp_w = LANE_WIDTH_M * focal_px / dist
        half_l = 0.5 * 0.15 * focal_px / dist
        u = (y - bottom) / span
        pl = (lfit[0] * u * u + lfit[1] * u + lfit[2]) if lfit else None
        pr = (rfit[0] * u * u + rfit[1] * u + rfit[2]) if rfit else None
        if pl is None and pr is not None:
            pl = pr - exp_w
        if pr is None and pl is not None:
            pr = pl + exp_w
        if pl is None or pr is None or (pr - pl) < 7.0:
            break
        sr_rad = 14 if exp_w > 40 else 24
        fle, sl = strongest_edge(y, int(pl - sr_rad - half_l), int(pl + sr_rad + half_l), True)
        fre, sr = strongest_edge(y, int(pr - sr_rad - half_l), int(pr + sr_rad + half_l), False)
        if fle is not None:
            fl = float(int(fle + half_l))
            left_pts.append((y, fl, sl))
            left_real += 1
        else:
            left_pts.append((y, pl, edge_thresh * 0.5))
        if fre is not None:
            fr = float(int(fre - half_l))
            right_pts.append((y, fr, sr))
            right_real += 1
        else:
            right_pts.append((y, pr, edge_thresh * 0.5))
        if (bottom - 1 - y) % 8 == 0:
            lfit = fit_quad(left_pts) or lfit
            rfit = fit_quad(right_pts) or rfit

    lfit = fit_quad(left_pts) or lfit
    rfit = fit_quad(right_pts) or rfit
    if lfit is None or rfit is None:
        return {"connected": False, "left_x": [None] * NUM_ROWS, "right_x": [None] * NUM_ROWS, "confidence": 0.0}

    total_rows = max(1, bottom - top)
    coverage = min(1.0, (left_real + right_real) / (2.0 * total_rows))
    side_penalty = 0.18 if (left_real < 8 and right_real < 8) else (0.07 if (left_real < 8 or right_real < 8) else 0.0)
    conf = max(0.05, min(0.95, 0.24 + 0.30 * coverage + 0.20 * (0.6 if (left_real + right_real) > 10 else 0.1) + 0.14 * 0.6 + 0.12 * 0.7 - side_penalty))
    connected = conf > 0.28 and (left_real + right_real) >= 8

    pred_l = []
    pred_r = []
    for y_norm in ROW_ANCHORS_NORM:
        y = y_norm * h
        u = (y - bottom) / span
        lx = lfit[0] * u * u + lfit[1] * u + lfit[2]
        rx = rfit[0] * u * u + rfit[1] * u + rfit[2]
        pred_l.append(float(lx) if (connected and 0 <= lx < w) else None)
        pred_r.append(float(rx) if (connected and 0 <= rx < w) else None)
    return {"connected": connected, "left_x": pred_l, "right_x": pred_r, "confidence": conf}


def build_ufld_torch_model():
    import torch
    import torch.nn as nn

    def ds_block(cin: int, cout: int, stride: int = 1) -> nn.Sequential:
        return nn.Sequential(
            nn.Conv2d(cin, cin, 3, stride=stride, padding=1, groups=cin, bias=False),
            nn.BatchNorm2d(cin),
            nn.ReLU(inplace=True),
            nn.Conv2d(cin, cout, 1, bias=False),
            nn.BatchNorm2d(cout),
            nn.ReLU(inplace=True),
        )

    class UFLDLiteNet(nn.Module):
        def __init__(self):
            super().__init__()
            self.stem = nn.Sequential(
                nn.Conv2d(3, 24, 3, stride=2, padding=1, bias=False),  # 80x160
                nn.BatchNorm2d(24),
                nn.ReLU(inplace=True),
                ds_block(24, 32, stride=2),   # 40x80
                ds_block(32, 48, stride=1),
                ds_block(48, 64, stride=2),   # 20x40
                ds_block(64, 64, stride=1),
                ds_block(64, 96, stride=2),   # 10x20
                ds_block(96, 96, stride=1),
                ds_block(96, 128, stride=2),  # 5x10
                nn.Conv2d(128, 16, 1, bias=False),  # 5x10x16 = 800
                nn.BatchNorm2d(16),
                nn.ReLU(inplace=True),
            )
            self.head = nn.Sequential(
                nn.Flatten(),
                nn.Linear(800, 384),
                nn.ReLU(inplace=True),
                nn.Linear(384, NUM_LANES * NUM_ROWS * (NUM_GRID + 1)),
            )

        def forward(self, x):
            feat = self.stem(x)
            out = self.head(feat)
            return out.view(-1, NUM_LANES, NUM_ROWS, NUM_GRID + 1)

    return UFLDLiteNet()


def stage_train(work_dir: Path, epochs: int, train_count: int) -> None:
    import torch
    import torch.nn as nn
    from torch.utils.data import DataLoader, TensorDataset

    work_dir.mkdir(parents=True, exist_ok=True)
    bench_dir = work_dir / "lane_benchmark"
    bench_img_dir = bench_dir / "images"
    bench_img_dir.mkdir(parents=True, exist_ok=True)

    # 1. Generate frozen test benchmark (disjoint seed=202612)
    test_rng = random.Random(202612)
    test_groups = [
        ("day_straight", 60),
        ("curve", 60),
        ("night", 60),
        ("night_curve", 60),
        ("occlusion_cutin", 40),
        ("unjudgable", 30),
    ]
    test_manifest = []
    idx = 0
    for grp, cnt in test_groups:
        for _ in range(cnt):
            img, meta = render_road_sample(test_rng, grp)
            img_path = bench_img_dir / f"lane_test_{idx:04d}_{grp}.png"
            cv2.imwrite(str(img_path), cv2.cvtColor(img, cv2.COLOR_RGB2BGR))
            meta["sample_id"] = f"lane_test_{idx:04d}"
            meta["image_path"] = str(img_path)
            test_manifest.append(meta)
            idx += 1
    (bench_dir / "frozen_lane_test.json").write_text(
        json.dumps(test_manifest, indent=2, ensure_ascii=False), encoding="utf-8"
    )
    print(f"Generated frozen lane benchmark: {len(test_manifest)} frames at {bench_dir}", flush=True)

    # 2. Generate training dataset (disjoint seed=1001) + save 128 calib images for INT8 quantization
    train_rng = random.Random(1001)
    train_groups = ["day_straight", "curve", "night", "night_curve", "occlusion_cutin", "unjudgable"]
    weights = [0.22, 0.24, 0.20, 0.20, 0.10, 0.04]
    xs = np.zeros((train_count, 3, IMG_H, IMG_W), dtype=np.float32)
    ys = np.full((train_count, NUM_LANES, NUM_ROWS), NUM_GRID, dtype=np.int64)
    calib_imgs = []
    for i in range(train_count):
        grp = train_rng.choices(train_groups, weights=weights, k=1)[0]
        img, meta = render_road_sample(train_rng, grp)
        xs[i] = img.transpose(2, 0, 1).astype(np.float32) / 255.0
        if i < 128:
            calib_imgs.append(img.astype(np.float32) / 255.0)
        if meta["judgable"]:
            for l in range(NUM_LANES):
                for r in range(NUM_ROWS):
                    vx = meta["lanes_x"][l][r]
                    if vx is not None:
                        bin_id = int(min(NUM_GRID - 1, max(0, math.floor(vx / IMG_W * NUM_GRID))))
                        ys[i, l, r] = bin_id

    np.save(work_dir / "ufld_calib_nhwc.npy", np.stack(calib_imgs, axis=0))

    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    model = build_ufld_torch_model().to(device)
    ds = TensorDataset(torch.from_numpy(xs), torch.from_numpy(ys))
    dl = DataLoader(ds, batch_size=64, shuffle=True, drop_last=True)
    opt = torch.optim.AdamW(model.parameters(), lr=2.5e-3, weight_decay=1e-4)
    sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=epochs)
    ce = nn.CrossEntropyLoss()

    print(f"Training UFLD-Lite on {device} ({train_count} samples, {epochs} epochs)...", flush=True)
    for ep in range(1, epochs + 1):
        model.train()
        total_loss = 0.0
        for bx, by in dl:
            bx = bx.to(device)
            by = by.to(device)
            logits = model(bx)  # [B, 4, 18, 101]
            # Primary classification loss
            loss_ce = ce(logits.reshape(-1, NUM_GRID + 1), by.reshape(-1))
            # Structural smooth-L1 expectation loss on valid lane points
            probs = torch.softmax(logits[..., :NUM_GRID], dim=-1)
            bins = torch.arange(NUM_GRID, device=device, dtype=torch.float32) + 0.5
            exp_bin = (probs * bins).sum(dim=-1)
            valid = (by < NUM_GRID)
            loss_reg = torch.abs(exp_bin[valid] - (by[valid].float() + 0.5)).mean() * 0.04 if valid.any() else 0.0
            loss = loss_ce + loss_reg
            opt.zero_grad()
            loss.backward()
            opt.step()
            total_loss += float(loss.item())
        sched.step()
        if ep in (1, 5, 10, 15, epochs):
            print(f"  Epoch {ep:02d}/{epochs}: loss={total_loss / len(dl):.4f}", flush=True)

    pt_path = work_dir / "ufld_lite.pt"
    torch.save(model.state_dict(), pt_path)

    # Export static ONNX
    model.eval().cpu()
    onnx_path = work_dir / "ufld_lite.onnx"
    dummy = torch.zeros(1, 3, IMG_H, IMG_W, dtype=torch.float32)
    torch.onnx.export(
        model,
        dummy,
        str(onnx_path),
        input_names=["image"],
        output_names=["lane_logits"],
        opset_version=12,
        do_constant_folding=True,
    )
    print(f"Exported UFLD-Lite ONNX: {onnx_path} ({onnx_path.stat().st_size / 1e6:.2f} MB)", flush=True)


def stage_tflite(work_dir: Path) -> None:
    import tensorflow as tf

    onnx_path = work_dir / "ufld_lite.onnx"
    calib_npy = work_dir / "ufld_calib_nhwc.npy"
    tf_out = work_dir / "ufld_lite_tf"
    if tf_out.exists():
        shutil.rmtree(tf_out)
    onnx2tf_exe = Path(sys.executable).parent / "onnx2tf.exe"
    cmd = [
        str(onnx2tf_exe) if onnx2tf_exe.exists() else "onnx2tf",
        "-i",
        str(onnx_path),
        "-o",
        str(tf_out),
        "-tb",
        "tf_converter",
        "-oiqt",
        "-qt",
        "per-channel",
        "-cind",
        "image",
        str(calib_npy),
        "[[[[0.0,0.0,0.0]]]]",
        "[[[[1.0,1.0,1.0]]]]",
        "-nuo",
    ]
    subprocess.run(cmd, check=True)
    for f in sorted(tf_out.glob("*.tflite")):
        interp = tf.lite.Interpreter(model_path=str(f))
        interp.allocate_tensors()
        print(
            f"  {f.name}: {f.stat().st_size / 1e6:.3f} MB | in={interp.get_input_details()[0]['shape']} {interp.get_input_details()[0]['dtype'].__name__} "
            f"| out={interp.get_output_details()[0]['shape']} {interp.get_output_details()[0]['dtype'].__name__}"
        )


def decode_ufld_logits(logits: np.ndarray, min_prob: float = 0.35, min_pts: int = 4) -> dict[str, Any]:
    # logits shape: [4, 18, 101]
    def decode_lane(lane_logits: np.ndarray) -> list[float | None]:
        out: list[float | None] = []
        for r in range(NUM_ROWS):
            row = lane_logits[r]
            argmax = int(np.argmax(row))
            if argmax == NUM_GRID:
                out.append(None)
                continue
            shifted = row - np.max(row)
            ex = np.exp(shifted)
            probs = ex / np.sum(ex)
            exist_p = float(1.0 - probs[NUM_GRID])
            if exist_p < min_prob:
                out.append(None)
                continue
            gprobs = probs[:NUM_GRID]
            x_norm = float(np.sum(gprobs * (np.arange(NUM_GRID) + 0.5)) / max(np.sum(gprobs), 1e-9) / NUM_GRID)
            out.append(x_norm * IMG_W)
        return out

    lx = decode_lane(logits[1])
    rx = decode_lane(logits[2])
    valid_l = sum(1 for v in lx if v is not None)
    valid_r = sum(1 for v in rx if v is not None)
    connected = valid_l >= min_pts and valid_r >= min_pts
    return {"connected": connected, "left_x": lx, "right_x": rx, "valid_l": valid_l, "valid_r": valid_r}


def boundary_match_ok(pred_x: list[float | None], gt_x: list[float | None], tol_px: float = 8.0, min_pts: int = 4) -> bool:
    errs = []
    gt_valid = 0
    for p, g in zip(pred_x, gt_x):
        if g is not None:
            gt_valid += 1
            if p is not None:
                errs.append(abs(p - g))
    if gt_valid < min_pts:
        return True
    if len(errs) < min(min_pts, gt_valid):
        return False
    return (sum(errs) / len(errs)) <= tol_px


def stage_eval(work_dir: Path, tflite_path: Path, out_json: Path, tol_px: float = 8.0) -> None:
    import tensorflow as tf

    bench = json.loads((work_dir / "lane_benchmark" / "frozen_lane_test.json").read_text(encoding="utf-8"))
    interp = tf.lite.Interpreter(model_path=str(tflite_path), num_threads=4)
    interp.allocate_tensors()
    in_d = interp.get_input_details()[0]
    out_d = interp.get_output_details()[0]

    def run_ufld(rgb: np.ndarray) -> tuple[dict[str, Any], float]:
        t0 = time.perf_counter()
        if in_d["dtype"] == np.float32:
            inp = (rgb.astype(np.float32) / 255.0)[None, ...]
        else:
            sc, zp = in_d["quantization"]
            q = np.round((rgb.astype(np.float32) / 255.0) / sc + zp)
            info = np.iinfo(in_d["dtype"])
            inp = np.clip(q, info.min, info.max).astype(in_d["dtype"])[None, ...]
        interp.set_tensor(in_d["index"], inp)
        interp.invoke()
        dt_ms = (time.perf_counter() - t0) * 1000.0
        raw = interp.get_tensor(out_d["index"])
        osc, ozp = out_d["quantization"]
        if osc and osc > 0.0 and raw.dtype != np.float32:
            raw = (raw.astype(np.float32) - ozp) * osc
        logits = raw[0]
        if logits.shape != (NUM_LANES, NUM_ROWS, NUM_GRID + 1):
            logits = logits.reshape(NUM_LANES, NUM_ROWS, NUM_GRID + 1)
        return decode_ufld_logits(logits), dt_ms

    # Warmup
    img0 = cv2.cvtColor(cv2.imread(bench[0]["image_path"]), cv2.COLOR_BGR2RGB)
    for _ in range(5):
        run_ufld(img0)

    groups = ["day_straight", "curve", "night", "night_curve", "occlusion_cutin", "unjudgable"]
    # Also aggregate curve_all = curve + night_curve, night_all = night + night_curve
    counters: dict[str, dict[str, int]] = {
        g: {"total": 0, "geom_ok": 0, "ufld_ok": 0, "hybrid_ok": 0, "geom_fp": 0, "ufld_fp": 0, "hybrid_fp": 0, "fallback_used": 0}
        for g in groups + ["curve_all", "night_all"]
    }
    ufld_lat = []
    geom_lat = []

    for row in bench:
        rgb = cv2.cvtColor(cv2.imread(row["image_path"]), cv2.COLOR_BGR2RGB)
        t0 = time.perf_counter()
        g_res = geometric_lane_detect_port(rgb)
        geom_lat.append((time.perf_counter() - t0) * 1000.0)

        u_res, u_ms = run_ufld(rgb)
        ufld_lat.append(u_ms)

        if u_res["connected"]:
            h_res = u_res
            used_fb = False
        else:
            h_res = g_res
            used_fb = True

        grp = row["group"]
        targets = [grp]
        if grp in ("curve", "night_curve"):
            targets.append("curve_all")
        if grp in ("night", "night_curve"):
            targets.append("night_all")

        for tg in targets:
            c = counters[tg]
            c["total"] += 1
            if used_fb:
                c["fallback_used"] += 1
            if row["judgable"]:
                if g_res["connected"] and boundary_match_ok(g_res["left_x"], row["left_x"], tol_px) and boundary_match_ok(g_res["right_x"], row["right_x"], tol_px):
                    c["geom_ok"] += 1
                if u_res["connected"] and boundary_match_ok(u_res["left_x"], row["left_x"], tol_px) and boundary_match_ok(u_res["right_x"], row["right_x"], tol_px):
                    c["ufld_ok"] += 1
                if h_res["connected"] and boundary_match_ok(h_res["left_x"], row["left_x"], tol_px) and boundary_match_ok(h_res["right_x"], row["right_x"], tol_px):
                    c["hybrid_ok"] += 1
            else:
                if g_res["connected"]:
                    c["geom_fp"] += 1
                if u_res["connected"]:
                    c["ufld_fp"] += 1
                if h_res["connected"]:
                    c["hybrid_fp"] += 1

    summary = {
        "model_path": str(tflite_path),
        "model_size_mb": round(tflite_path.stat().st_size / (1024 * 1024), 3),
        "model_sha256": sha256_file(tflite_path),
        "benchmark_provenance": "Synthetic multi-condition annotated lane benchmark (real on-road/TuSimple clips pending real-road collection)",
        "error_tolerance_px_at_320x160": tol_px,
        "min_valid_points_per_boundary": 4,
        "ufld_host_cpu_latency_ms": {
            "mean": round(float(np.mean(ufld_lat)), 2),
            "p50": round(float(np.percentile(ufld_lat, 50)), 2),
            "p95": round(float(np.percentile(ufld_lat, 95)), 2),
        },
        "geometric_host_cpu_latency_ms": {
            "mean": round(float(np.mean(geom_lat)), 2),
            "p50": round(float(np.percentile(geom_lat, 50)), 2),
            "p95": round(float(np.percentile(geom_lat, 95)), 2),
        },
        "groups": {},
    }
    for g, c in counters.items():
        n = max(1, c["total"])
        if g == "unjudgable":
            summary["groups"][g] = {
                "total": c["total"],
                "geom_unknown_rate": round(1.0 - c["geom_fp"] / n, 4),
                "geom_fp": c["geom_fp"],
                "ufld_unknown_rate": round(1.0 - c["ufld_fp"] / n, 4),
                "ufld_fp": c["ufld_fp"],
                "hybrid_unknown_rate": round(1.0 - c["hybrid_fp"] / n, 4),
                "hybrid_fp": c["hybrid_fp"],
            }
        else:
            gr = c["geom_ok"] / n
            ur = c["ufld_ok"] / n
            hr = c["hybrid_ok"] / n
            summary["groups"][g] = {
                "denominator": c["total"],
                "geom_ok": c["geom_ok"],
                "geom_rate": round(gr, 4),
                "ufld_ok": c["ufld_ok"],
                "ufld_rate": round(ur, 4),
                "hybrid_ok": c["hybrid_ok"],
                "hybrid_rate": round(hr, 4),
                "gain_pp_hybrid_vs_geom": round((hr - gr) * 100.0, 2),
                "fallback_used": c["fallback_used"],
            }

    out_json.parent.mkdir(parents=True, exist_ok=True)
    out_json.write_text(json.dumps(summary, indent=2, ensure_ascii=False), encoding="utf-8")
    print(json.dumps(summary, indent=2, ensure_ascii=False))


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stage", choices=["train", "tflite", "eval"], required=True)
    parser.add_argument("--work-dir", type=Path, default=Path(r"F:\20570\AI-Driving\local_work\ufld_lane"))
    parser.add_argument("--epochs", type=int, default=22)
    parser.add_argument("--train-count", type=int, default=4000)
    parser.add_argument("--tflite", type=Path)
    parser.add_argument("--out-json", type=Path)
    args = parser.parse_args()

    if args.stage == "train":
        stage_train(args.work_dir, args.epochs, args.train_count)
    elif args.stage == "tflite":
        stage_tflite(args.work_dir)
    else:
        assert args.tflite is not None and args.out_json is not None
        stage_eval(args.work_dir, args.tflite, args.out_json)


if __name__ == "__main__":
    main()
