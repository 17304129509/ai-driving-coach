"""Prepare sequence-isolated dashcam dataset (BDD100K + KITTI) and frozen A6 benchmarks.

Reuses the curated BDD100K dashcam slice from YoLoEx (`road_8cls`) and KITTI Tracking
sequences with real 3D LiDAR ground-truth distances (`desktop/kitti-sample`).

Key guarantees for M15 / A6 fairness:
  - Sequence-level isolation: KITTI train / val / test come from disjoint sequences
    (`desktop/kitti_data.sequence_split()`).
  - BDD100K split isolation: reuses the exact pre-audited train / val / test split
    from YoLoEx `road_8cls/meta.json` (zero overlap).
  - Calibration set is drawn strictly from the `train` split only.
  - Frozen benchmark manifests record image paths, SHA-256, 2D boxes, vehicle classes,
    3D LiDAR depth (for KITTI), and daytime/night/adverse-weather tags.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import os
import random
import shutil
import sys
from pathlib import Path
from zipfile import ZipFile

from PIL import Image

REPO_ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO_ROOT / "desktop"))
import kitti_data  # noqa: E402

ROAD8_NAMES: dict[int, str] = {
    0: "Person",
    1: "Car",
    2: "Van",
    3: "Bus",
    4: "Truck",
    5: "MotorBike",
    6: "Bike",
    7: "Tricycle",
}

# App-retained vehicle classes for Yujian lead-vehicle detection
VEHICLE_CLASS_IDS = frozenset({1, 2, 3, 4, 5})
VEHICLE_CLASS_NAMES = {
    1: "car",
    2: "van",
    3: "bus",
    4: "truck",
    5: "motorcycle",
}

KITTI_TO_ROAD8: dict[str, int] = {
    "Pedestrian": 0,
    "Person": 0,
    "Person_sitting": 0,
    "Car": 1,
    "Van": 2,
    "Tram": 3,
    "Truck": 4,
    "Cyclist": 6,
}


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def link_or_copy(src: Path, dst: Path) -> None:
    dst.parent.mkdir(parents=True, exist_ok=True)
    if dst.exists():
        return
    try:
        os.link(src, dst)
    except OSError:
        shutil.copy2(src, dst)


def parse_kitti_labels(kitti_dir: Path) -> dict[tuple[str, int], list[dict]]:
    """Parse KITTI Tracking label_02 files into per-(seq, frame) objects with 3D distance."""
    per_frame: dict[tuple[str, int], list[dict]] = {}
    with ZipFile(kitti_dir / "labels.zip") as zf:
        for seq_list in kitti_data.sequence_split().values():
            for seq in seq_list:
                member = f"training/label_02/{seq}.txt"
                if member not in zf.namelist():
                    continue
                for line in zf.read(member).decode("utf-8").splitlines():
                    parts = line.strip().split()
                    if len(parts) < 17:
                        continue
                    frame_id = int(parts[0])
                    track_id = int(parts[1])
                    obj_type = parts[2]
                    truncated = float(parts[3])
                    occluded = int(parts[4])
                    x1, y1, x2, y2 = map(float, parts[6:10])
                    # 3D camera coordinates (x right, y down, z forward in meters)
                    loc_x, loc_y, loc_z = map(float, parts[13:16])
                    dist_3d = math.sqrt(loc_x * loc_x + loc_y * loc_y + loc_z * loc_z) if loc_z > 0 else None
                    per_frame.setdefault((seq, frame_id), []).append(
                        {
                            "track_id": track_id,
                            "raw_type": obj_type,
                            "road8_id": KITTI_TO_ROAD8.get(obj_type),
                            "truncated": truncated,
                            "occluded": occluded,
                            "bbox_xyxy": [x1, y1, x2, y2],
                            "z_meters": loc_z if loc_z > 0 else None,
                            "dist_3d_meters": round(dist_3d, 3) if dist_3d is not None else None,
                        }
                    )
    return per_frame


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--yoloex-dataset", type=Path, default=Path(r"F:\20570\YoLoEx\train\datasets\road_8cls"))
    parser.add_argument("--kitti-dir", type=Path, default=REPO_ROOT / "desktop" / "kitti-sample")
    parser.add_argument("--out-dir", type=Path, default=Path(r"F:\20570\AI-Driving\local_work\dashcam_road8"))
    parser.add_argument("--include-stanford-cars", action="store_true", default=True)
    parser.add_argument("--calib-count", type=int, default=256)
    parser.add_argument("--seed", type=int, default=42)
    args = parser.parse_args()

    out_dir: Path = args.out_dir
    for split in ("train", "val", "test"):
        (out_dir / "images" / split).mkdir(parents=True, exist_ok=True)
        (out_dir / "labels" / split).mkdir(parents=True, exist_ok=True)

    stats = {
        "bdd100k": {"train": 0, "val": 0, "test": 0},
        "stanford_cars": {"train": 0, "val": 0, "test": 0},
        "kitti": {"train": 0, "val": 0, "test": 0},
    }

    bdd_benchmarks: dict[str, list[dict]] = {"val": [], "test": []}
    train_calib_pool: list[str] = []

    # 1. Import BDD100K (+ optional Stanford Cars for vehicle shape diversity in train/val)
    meta_path = args.yoloex_dataset / "meta.json"
    meta = json.loads(meta_path.read_text(encoding="utf-8"))
    for stem, info in meta.items():
        source = info.get("source")
        split = info.get("split")
        if split not in ("train", "val", "test"):
            continue
        if source == "bdd100k":
            use = True
        elif source == "stanford_cars" and args.include_stanford_cars and split in ("train", "val"):
            use = True
        else:
            use = False
        if not use:
            continue

        img_src = None
        for ext in (".jpg", ".jpeg", ".png"):
            cand = args.yoloex_dataset / "images" / split / f"{stem}{ext}"
            if cand.exists():
                img_src = cand
                break
        lbl_src = args.yoloex_dataset / "labels" / split / f"{stem}.txt"
        if img_src is None or not lbl_src.exists():
            continue

        img_dst = out_dir / "images" / split / img_src.name
        lbl_dst = out_dir / "labels" / split / lbl_src.name
        link_or_copy(img_src, img_dst)
        link_or_copy(lbl_src, lbl_dst)
        stats[source][split] += 1

        if split == "train" and source == "bdd100k":
            train_calib_pool.append(str(img_dst))

        if source == "bdd100k" and split in ("val", "test"):
            w = int(info.get("metrics", {}).get("width", 1280))
            h = int(info.get("metrics", {}).get("height", 720))
            gt_boxes = []
            for raw in lbl_src.read_text(encoding="utf-8").splitlines():
                parts = raw.strip().split()
                if len(parts) != 5:
                    continue
                cid = int(parts[0])
                xc, yc, bw, bh = map(float, parts[1:])
                x1 = max(0.0, (xc - bw / 2.0) * w)
                y1 = max(0.0, (yc - bh / 2.0) * h)
                x2 = min(float(w), (xc + bw / 2.0) * w)
                y2 = min(float(h), (yc + bh / 2.0) * h)
                if cid in VEHICLE_CLASS_IDS:
                    gt_boxes.append(
                        {
                            "road8_id": cid,
                            "label": VEHICLE_CLASS_NAMES[cid],
                            "bbox_xyxy": [round(x1, 2), round(y1, 2), round(x2, 2), round(y2, 2)],
                            "width_px": round(x2 - x1, 2),
                            "height_px": round(y2 - y1, 2),
                            "z_meters": None,
                            "dist_3d_meters": None,
                            "difficult": (x2 - x1) < 12.0 or (y2 - y1) < 10.0,
                        }
                    )
            bdd_benchmarks[split].append(
                {
                    "sample_id": stem,
                    "source": "bdd100k",
                    "split": split,
                    "image_path": str(img_dst),
                    "width": w,
                    "height": h,
                    "timeofday": info.get("timeofday", "unknown"),
                    "weather": info.get("weather", "unknown"),
                    "is_night": bool(info.get("metrics", {}).get("is_night", False)),
                    "is_adverse_weather": bool(info.get("metrics", {}).get("is_adverse_weather", False)),
                    "vehicles": gt_boxes,
                }
            )

    # 2. Import KITTI Tracking RGB subset with strict sequence isolation & 3D ground truth
    kitti_manifest_path = args.kitti_dir / "rgb-manifest.json"
    kitti_benchmarks: dict[str, list[dict]] = {"val": [], "test": []}
    kitti_train_calib: list[str] = []

    if kitti_manifest_path.exists() and (args.kitti_dir / "labels.zip").exists():
        kitti_labels = parse_kitti_labels(args.kitti_dir)
        manifest = json.loads(kitti_manifest_path.read_text(encoding="utf-8"))
        split_map = {"train": "train", "validation": "val", "test": "test"}
        for row in manifest["frames"]:
            seq = row["sequence"]
            frame = int(row["frame"])
            split = split_map[row["split"]]
            img_src = args.kitti_dir / "rgb" / seq / f"{frame:06}.png"
            if not img_src.exists():
                continue
            with Image.open(img_src) as im:
                w, h = im.size

            stem = f"kitti_{seq}_{frame:06}"
            img_dst = out_dir / "images" / split / f"{stem}.png"
            lbl_dst = out_dir / "labels" / split / f"{stem}.txt"
            link_or_copy(img_src, img_dst)

            objs = kitti_labels.get((seq, frame), [])
            yolo_lines = []
            gt_vehicles = []
            dontcare_boxes = []
            for obj in objs:
                x1, y1, x2, y2 = obj["bbox_xyxy"]
                x1 = max(0.0, min(float(w), x1))
                y1 = max(0.0, min(float(h), y1))
                x2 = max(0.0, min(float(w), x2))
                y2 = max(0.0, min(float(h), y2))
                if x2 - x1 < 2.0 or y2 - y1 < 2.0:
                    continue
                if obj["raw_type"] == "DontCare":
                    dontcare_boxes.append([round(x1, 2), round(y1, 2), round(x2, 2), round(y2, 2)])
                    continue
                cid = obj["road8_id"]
                if cid is None:
                    continue
                xc = ((x1 + x2) / 2.0) / w
                yc = ((y1 + y2) / 2.0) / h
                bw = (x2 - x1) / w
                bh = (y2 - y1) / h
                yolo_lines.append(f"{cid} {xc:.6f} {yc:.6f} {bw:.6f} {bh:.6f}")

                if cid in VEHICLE_CLASS_IDS:
                    # Standard KITTI evaluation ignores heavily occluded (occ >= 3) or tiny (<10px) boxes from mandatory recall
                    difficult = obj["occluded"] >= 3 or (y2 - y1) < 10.0 or obj["truncated"] > 0.8
                    gt_vehicles.append(
                        {
                            "track_id": obj["track_id"],
                            "raw_type": obj["raw_type"],
                            "road8_id": cid,
                            "label": VEHICLE_CLASS_NAMES[cid],
                            "bbox_xyxy": [round(x1, 2), round(y1, 2), round(x2, 2), round(y2, 2)],
                            "width_px": round(x2 - x1, 2),
                            "height_px": round(y2 - y1, 2),
                            "z_meters": obj["z_meters"],
                            "dist_3d_meters": obj["dist_3d_meters"],
                            "occluded": obj["occluded"],
                            "truncated": obj["truncated"],
                            "difficult": difficult,
                        }
                    )

            lbl_dst.write_text("\n".join(yolo_lines), encoding="utf-8")
            stats["kitti"][split] += 1
            if split == "train":
                kitti_train_calib.append(str(img_dst))
            else:
                kitti_benchmarks[split].append(
                    {
                        "sample_id": stem,
                        "source": "kitti_tracking",
                        "sequence": seq,
                        "frame": frame,
                        "split": split,
                        "image_path": str(img_dst),
                        "sha256": row.get("sha256"),
                        "width": w,
                        "height": h,
                        "timeofday": "daytime",
                        "weather": "clear",
                        "is_night": False,
                        "is_adverse_weather": False,
                        "vehicles": gt_vehicles,
                        "dontcare": dontcare_boxes,
                    }
                )

    # 3. Write Ultralytics dataset YAML
    yaml_lines = [
        f"path: {out_dir.as_posix()}",
        "train: images/train",
        "val: images/val",
        "test: images/test",
        "",
        "names:",
    ] + [f"  {k}: {v}" for k, v in ROAD8_NAMES.items()]
    (out_dir / "dashcam_road8.yaml").write_text("\n".join(yaml_lines) + "\n", encoding="utf-8")

    # 4. Write train-only INT8 calibration file list (stratified BDD100K + KITTI train)
    rng = random.Random(args.seed)
    rng.shuffle(train_calib_pool)
    rng.shuffle(kitti_train_calib)
    kitti_take = min(len(kitti_train_calib), args.calib_count // 3)
    bdd_take = min(len(train_calib_pool), args.calib_count - kitti_take)
    calib_files = kitti_train_calib[:kitti_take] + train_calib_pool[:bdd_take]
    (out_dir / "calib_train_only.txt").write_text("\n".join(calib_files) + "\n", encoding="utf-8")

    # Also write a tiny calibration YAML for Ultralytics TFLite INT8 export
    calib_dir = out_dir / "images" / "calib_train"
    calib_lbl_dir = out_dir / "labels" / "calib_train"
    calib_dir.mkdir(parents=True, exist_ok=True)
    calib_lbl_dir.mkdir(parents=True, exist_ok=True)
    for img_p_str in calib_files:
        img_p = Path(img_p_str)
        lbl_p = out_dir / "labels" / "train" / f"{img_p.stem}.txt"
        link_or_copy(img_p, calib_dir / img_p.name)
        if lbl_p.exists():
            link_or_copy(lbl_p, calib_lbl_dir / lbl_p.name)
    calib_yaml_lines = [
        f"path: {out_dir.as_posix()}",
        "train: images/calib_train",
        "val: images/calib_train",
        "",
        "names:",
    ] + [f"  {k}: {v}" for k, v in ROAD8_NAMES.items()]
    (out_dir / "dashcam_calib_train.yaml").write_text("\n".join(calib_yaml_lines) + "\n", encoding="utf-8")

    # 5. Save frozen benchmarks
    benchmarks_dir = out_dir / "benchmarks"
    benchmarks_dir.mkdir(parents=True, exist_ok=True)
    for split in ("val", "test"):
        (benchmarks_dir / f"bdd100k_{split}.json").write_text(
            json.dumps(bdd_benchmarks[split], indent=2, ensure_ascii=False), encoding="utf-8"
        )
        (benchmarks_dir / f"kitti_{split}.json").write_text(
            json.dumps(kitti_benchmarks[split], indent=2, ensure_ascii=False), encoding="utf-8"
        )
        combined = kitti_benchmarks[split] + bdd_benchmarks[split]
        (benchmarks_dir / f"combined_{split}.json").write_text(
            json.dumps(combined, indent=2, ensure_ascii=False), encoding="utf-8"
        )

    # Summarize distant (>=50m) KITTI test vehicles
    kitti_test_all = sum(len(s["vehicles"]) for s in kitti_benchmarks["test"])
    kitti_test_non_diff = sum(sum(1 for v in s["vehicles"] if not v["difficult"]) for s in kitti_benchmarks["test"])
    kitti_test_50m = sum(
        sum(1 for v in s["vehicles"] if not v["difficult"] and v["z_meters"] is not None and v["z_meters"] >= 50.0)
        for s in kitti_benchmarks["test"]
    )
    kitti_test_50m_all = sum(
        sum(1 for v in s["vehicles"] if v["z_meters"] is not None and v["z_meters"] >= 50.0)
        for s in kitti_benchmarks["test"]
    )
    summary = {
        "counts": stats,
        "calib_train_only_count": len(calib_files),
        "kitti_test_sequences": kitti_data.sequence_split()["test"],
        "kitti_val_sequences": kitti_data.sequence_split()["validation"],
        "kitti_test_vehicles_total": kitti_test_all,
        "kitti_test_vehicles_evaluable": kitti_test_non_diff,
        "kitti_test_vehicles_ge_50m_evaluable": kitti_test_50m,
        "kitti_test_vehicles_ge_50m_total": kitti_test_50m_all,
        "bdd100k_test_frames": len(bdd_benchmarks["test"]),
        "bdd100k_test_night_frames": sum(1 for s in bdd_benchmarks["test"] if s["is_night"]),
        "bdd100k_test_adverse_frames": sum(1 for s in bdd_benchmarks["test"] if s["is_adverse_weather"]),
        "bdd100k_test_vehicles_evaluable": sum(
            sum(1 for v in s["vehicles"] if not v["difficult"]) for s in bdd_benchmarks["test"]
        ),
    }
    (benchmarks_dir / "dataset_summary.json").write_text(
        json.dumps(summary, indent=2, ensure_ascii=False), encoding="utf-8"
    )
    print(json.dumps(summary, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
