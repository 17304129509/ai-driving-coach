import base64
import csv
from dataclasses import dataclass
import hashlib
import io
import json
import math
from pathlib import Path
import re
from tempfile import TemporaryDirectory

import numpy as np
import onnxruntime as ort
from PIL import Image, ImageDraw

from front_tracker import Box, FrontTracker

REASONS = {
    "corridor_unknown": "缺少相机标定，无法确认前车",
    "no_corridor_candidate": "行驶区域中没有可靠候选",
    "multiple_plausible_candidates": "多个候选接近，无法确认前车",
    "waiting_for_stability": "正在确认候选前车",
    "stable_corridor_candidate": "几何候选已连续确认",
}
MODEL_PATH = Path(__file__).parent / "models"
RULE = "THW-demo-0.1"


@dataclass
class Clip:
    frames: object
    numbers: list
    fps: float
    title: str
    calibration: tuple | None
    public_source: str


class ImageSequence:
    def __init__(self, paths, temporary=None):
        self.paths = paths
        self.temporary = temporary

    def __len__(self):
        return len(self.paths)

    def __getitem__(self, index):
        with Image.open(self.paths[index]) as image:
            return image.convert("RGB")


def load_clip(path, fps=10., calibration=None, bounds=None):
    path = Path(path)
    if not math.isfinite(fps) or not 0 < fps <= 240:
        raise ValueError("帧率须在 0 到 240 之间")
    if path.is_dir():
        def natural(p):
            return [int(x) if x.isdigit() else x.lower() for x in re.split(r"(\d+)", p.name)]
        paths = sorted((p for p in path.iterdir() if p.suffix.lower() in (".png", ".jpg", ".jpeg", ".bmp")), key=natural)
        if bounds:
            paths = [p for p in paths if p.stem.isdigit() and bounds[0] <= int(p.stem) <= bounds[1]]
        sizes = set()
        for p in paths:
            with Image.open(p) as img:
                sizes.add(img.size)
        if len(sizes) > 1:
            raise ValueError("连续图片需要使用相同的画面尺寸")
        frames = ImageSequence(paths)
        nums = [int(p.stem) for p in paths] if all(p.stem.isdigit() for p in paths) else list(range(len(paths)))
    else:
        import imageio_ffmpeg
        reader = imageio_ffmpeg.read_frames(str(path), pix_fmt="rgb24")
        temporary = TemporaryDirectory(prefix="yujian-frames-")
        paths = []
        try:
            meta = next(reader)
            fps = float(meta["fps"])
            for index, frame in enumerate(reader):
                output = Path(temporary.name) / f"{index}.png"
                Image.frombytes("RGB", meta["size"], frame).save(output, compress_level=1)
                paths.append(output)
        except BaseException:
            temporary.cleanup()
            raise
        finally:
            reader.close()
        frames = ImageSequence(paths, temporary)
        nums = list(range(len(frames)))
    if not frames or not math.isfinite(fps) or fps <= 0:
        raise ValueError("没有读到可播放的画面或有效帧率")
    return Clip(frames, nums, fps, path.name, calibration, "用户导入道路片段")


def kitti_sample(root, sequence="0007"):
    from zipfile import ZipFile
    manifest = json.loads((root / "clips-manifest.json").read_text(encoding="utf-8"))
    chosen = [r["frame"] for r in manifest["frames"] if r["sequence"] == sequence]
    if not chosen:
        raise ValueError("找不到该 KITTI 片段")
    with ZipFile(root / "calib.zip") as z:
        for line in z.read(f"training/calib/{sequence}.txt").decode().splitlines():
            if line.startswith("P2:"):
                p = list(map(float, line.split()[1:]))
                cal = (p[0], p[5], p[2], p[6])
                break
        else:
            raise ValueError("缺少相机标定 P2")
    clip = load_clip(root / "rgb" / sequence, 10., cal, (min(chosen), max(chosen)))
    clip.title = f"KITTI Tracking {sequence}"
    clip.public_source = "KITTI Tracking 官方道路画面"
    return clip


def overlap(left, right):
    enclosed = np.maximum(np.minimum(left[2:], right[:, 2:]) - np.maximum(left[:2], right[:, :2]), 0).prod(1)
    denom = np.prod(left[2:] - left[:2]) + (right[:, 2:] - right[:, :2]).prod(1) - enclosed
    return enclosed / np.maximum(denom, 1e-8)


def suppress(boxes, scores, threshold, nms):
    order = np.flatnonzero(scores >= threshold)
    order = order[np.argsort(-scores[order], kind="stable")][:250]
    keep = []
    for i in order:
        if np.any(boxes[i, 2:] <= boxes[i, :2]):
            continue
        if keep and (overlap(boxes[i], boxes[keep]) > nms).any():
            continue
        keep.append(int(i))
    return [{"box": list(map(float, boxes[i])), "score": float(scores[i])} for i in keep]


class Detector:
    def __init__(self, legacy=False):
        filename = "old.onnx" if legacy else "ssd-selected-car.onnx"
        options = ort.SessionOptions()
        options.intra_op_num_threads = 3
        file = MODEL_PATH / filename
        self.version = hashlib.sha256(file.read_bytes()).hexdigest()[:12]
        self.session = ort.InferenceSession(str(file), sess_options=options, providers=["CPUExecutionProvider"])
        self.legacy = legacy
        self.size = (416,128) if legacy else (320,320)

    def predict(self, image):
        array = np.asarray(image.resize(self.size, Image.Resampling.BILINEAR), dtype=np.float32)
        tensor = np.ascontiguousarray(array.transpose(2,0,1)[None] / 255)
        outputs = self.session.run(None, {"image": tensor})
        width, height = self.size
        if self.legacy:
            head = outputs[0][0]
            scores = 1 / (1 + np.exp(-np.clip(head[0], -50, 50)))
            padded = np.pad(scores, 1, constant_values=-1)
            peaks = np.lib.stride_tricks.sliding_window_view(padded, (3,3)).max(axis=(2,3)) == scores
            indexes = np.argsort(-np.where(peaks, scores, 0).ravel())[:40]
            y, x = np.divmod(indexes, scores.shape[1])
            cx, cy = (np.stack([x,y]) + 1 / (1 + np.exp(-np.clip(head[3:5,y,x], -50, 50)))) * 4
            dx, dy = np.exp(np.clip(head[1:3,y,x], -3, 6)) * 2
            boxes = np.stack([cx-dx,cy-dy,cx+dx,cy+dy], axis=1)
            scores = np.where(peaks[y,x], scores[y,x], 0)
        else:
            boxes, scores = outputs
        boxes = np.clip(boxes / [width,height,width,height], 0, 1)
        return suppress(boxes, scores, .30 if self.legacy else .25, .45 if self.legacy else .55)


def load_evidence(path):
    if not path:
        return {}
    result = {}
    with open(path, encoding="utf-8-sig", newline="") as f:
        for row in csv.DictReader(f):
            stamp = int(row["timestamp_ms"])
            if stamp < 0 or stamp in result:
                raise ValueError("证据时间戳需要唯一且非负")
            item = {}
            for key in ("speed_mps", "gap_m", "gap_error_m", "speed_error_mps"):
                value = float(row[key]) if row.get(key) else None
                if value is not None and (not math.isfinite(value) or value < 0):
                    raise ValueError("速度、距离和误差必须为有限非负数")
                item[key] = value
            item["confirmed"] = row.get("same_lane_confirmed","").strip().lower() in ("1","true","yes")
            result[stamp] = item
    return result


def assess(decision, row, timestamp, previous):
    reason = REASONS[decision.reason]
    if not decision.box:
        return "review", reason, None, None
    if not row or row["speed_mps"] is None:
        return "review", "缺少对齐车速，无法判断时距", None, None
    if not row["confirmed"] or row["gap_m"] is None:
        return "review", "缺少同车道核验或有效净车距，无法判断时距", None, None
    speed, gap = row["speed_mps"], row["gap_m"]
    vs, ds = row["speed_error_mps"], row["gap_error_m"]
    if vs is None or ds is None or vs > 1 or ds > 2 or speed - vs <= 2 or gap <= ds:
        return "review", "车速、净车距或误差范围不满足研究规则", None, None
    thw = gap / speed
    lower, upper = (gap-ds)/(speed+vs), (gap+ds)/(speed-vs)
    if lower > 1.35:
        return "outside", "估计区间未达到疑似条件", thw, None
    if upper >= 1.05:
        return "review", "时距误差区间接近规则阈值", thw, None
    began = previous[1] if previous and previous[0] == decision.track_id else timestamp
    state = (decision.track_id, began)
    if timestamp - began < 1500:
        return "review", "短时距持续时间不足", thw, state
    return "suspected", "同车道复核成立，短时距区间持续达到研究规则", thw, state


def analyse(clip, evidence=None, compare=False, progress=lambda n,t: None):
    supplied = evidence or {}
    model = Detector()
    old = Detector(True) if compare else None
    tracker = FrontTracker(center=clip.calibration[2] / clip.frames[0].width if clip.calibration else .5)
    weights = json.loads((MODEL_PATH/"depth-weights.json").read_text())
    results, events, previous, last_key = [], [], None, None
    for i, (num, image) in enumerate(zip(clip.numbers, clip.frames)):
        stamp = round(i * 1000 / clip.fps)
        if i and num != clip.numbers[i-1] + 1:
            previous = None
        detections = model.predict(image)
        decision = tracker.update(num, [Box(*d["box"]) for d in detections], corridor_known=clip.calibration is not None)
        box = decision.box
        estimate = None
        if box and clip.calibration:
            fx, fy, cx, cy = clip.calibration
            x1,y1,x2,y2 = box.left*image.width,box.top*image.height,box.right*image.width,box.bottom*image.height
            w,h = x2-x1,y2-y1
            features = [fy/h,fx/w,abs(((x1+x2)/2-cx)/fx),min(2,h/w),((y1+y2)/2-cy)/fy,(y2-cy)/fy]
            raw = features[:weights["dimensions"]]
            if weights["degree"] == 2:
                raw += [features[a]*features[b] for a in range(weights["dimensions"]) for b in range(a,weights["dimensions"])]
            value = float(((np.array(raw)-weights["mean"])/weights["scale"]) @ weights["coef"] + weights["bias"])
            estimate = round(value,3) if 6 <= value < 50 and w >= 20 and h >= 20 else None
        row = supplied.get(stamp)
        state, reason, headway, previous = assess(decision, row, stamp, previous)
        frame = {"index":i,"frame_number":num,"timestamp_ms":stamp,"detections":detections,
                 "lead_box":list(vars(box).values()) if box else None,"track_id":decision.track_id,
                 "depth_m":estimate,"speed_mps":row["speed_mps"] if row else None,
                 "gap_m":row["gap_m"] if row and row["confirmed"] else None,"headway_s":headway,
                 "gap_error_m":row["gap_error_m"] if row else None,
                 "speed_error_mps":row["speed_error_mps"] if row else None,
                 "same_lane_confirmed":bool(row and row["confirmed"]),
                 "sustained_ms":stamp-previous[1] if previous else 0,
                 "evidence_source":"随回放导入的对齐证据 CSV" if row else "画面和模型输出",
                 "decision":state,"reason":reason,"tracking_reason":REASONS[decision.reason],
                 "timing":"defer" if state == "suspected" else "silent"}
        if old:
            frame["old_detections"] = old.predict(image)
        results.append(frame)
        key = (state, reason, decision.track_id)
        if key != last_key and state != "outside":
            events.append(frame)
        last_key = key
        progress(i+1,len(clip.frames))
    return {"format":"yujian-road-replay","version":1,"title":clip.title,
            "source":clip.public_source,"model":f"SSDLite {model.version}","baseline_model":old.version if old else None,
            "rule":RULE,"duration_ms":round(len(results)*1000/clip.fps),"frames":results,"events":events}


def overlay(img, frame, old=False):
    output = img.copy()
    draw = ImageDraw.Draw(output)
    h, w = output.height, output.width
    for d in frame.get("old_detections" if old else "detections", []):
        coords = [float(a)*b for a,b in zip(d["box"],[w,h,w,h])]
        draw.rectangle(coords, outline="#52c7fa", width=max(2,w//470))
        draw.text((coords[0]+3,max(0,coords[1]-13)),f'{d["score"]:.2f}',fill="#ecfaff",stroke_width=1,stroke_fill="#123243")
    if frame.get("lead_box") and not old:
        coords = [a*b for a,b in zip(frame["lead_box"],[w,h,w,h])]
        draw.rectangle(coords,outline="#d6ff72",width=max(3,w//270))
        draw.text((coords[0]+4,coords[1]+4),f'ID {frame["track_id"]}',fill="#d6ff72",stroke_width=1,stroke_fill="#173a29")
    return output


def export_bytes(clip, report):
    previews = []
    for event in report["events"]:
        img = overlay(clip.frames[event["index"]],event)
        img.thumbnail((640,220))
        jpeg=io.BytesIO()
        img.save(jpeg,format="JPEG",quality=73)
        previews.append({**event,"preview_jpeg":base64.b64encode(jpeg.getvalue()).decode("ascii")})
    payload = {**report,"events":previews}
    encoded = json.dumps(payload,ensure_ascii=False,allow_nan=False,separators=(",",":")).encode()
    if len(encoded) > 24*1024*1024:
        raise ValueError("当前回放结果超过 Android 的 24 MiB 导入限制，请缩短片段")
    return encoded


def save(clip, report, path):
    encoded = export_bytes(clip, report)
    temp = path.with_suffix(path.suffix+".tmp")
    temp.write_bytes(encoded)
    temp.replace(path)
