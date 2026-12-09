"""US-101 NGSIM road trajectories and offline coaching replay."""
import csv
from dataclasses import dataclass
import math
from pathlib import Path
from types import SimpleNamespace

from PIL import Image, ImageDraw

from replay import RULE, assess

SOURCE = "FHWA NGSIM US-101 公开轨迹"
EVIDENCE = "NGSIM 同帧车道、车头位置与前车车长"
FEET_TO_METERS = 0.3048
GAP_MARGIN_M = 2.0
SPEED_MARGIN_MPS = 1.0
STEP_MS = 100


@dataclass(frozen=True)
class Vehicle:
    id: int
    frame: int
    x: float
    y: float
    length: float
    width: float
    speed: float
    lane: int
    lead: int
    headway: float


@dataclass
class Trajectory:
    title: str
    ego: int
    stamps: list
    samples: list
    public_source: str = SOURCE
    fps: int = 10

    @property
    def frames(self):
        return self

    def __len__(self):
        return len(self.samples)

    def __getitem__(self, index):
        return draw_frame(self.ego, self.samples[index])


def load_trajectory(path, ego):
    by_time = {}
    with Path(path).open(encoding="utf-8-sig", newline="") as source:
        for row in csv.DictReader(source):
            if row["location"].lower() != "us-101":
                continue
            values = [float(row[name]) for name in
                      ("local_x", "local_y", "v_length", "v_width", "v_vel", "space_headway")]
            if not all(map(math.isfinite, values)) or min(values[2:]) < 0:
                raise ValueError("轨迹含无效位置、尺寸、车速或车头间距")
            car = Vehicle(int(row["vehicle_id"]), int(row["frame_id"]), *values[:5],
                          int(row["lane_id"]), int(row["preceding"]), values[5])
            cars = by_time.setdefault(int(row["global_time"]), {})
            if car.id in cars and cars[car.id] != car:
                raise ValueError("同一时间的车辆记录有冲突")
            cars[car.id] = car
    stamps = sorted(t for t, cars in by_time.items() if ego in cars)
    if not stamps or stamps[-1] - stamps[0] > 90_000:
        raise ValueError("请选择包含该车、且单段跨度不超过 90 秒的 US-101 CSV")
    if any((stamp - stamps[0]) % STEP_MS for stamp in stamps):
        raise ValueError("US-101 轨迹需要对齐到 100 毫秒时间轴")
    times = list(range(stamps[0], stamps[-1] + STEP_MS, STEP_MS))
    return Trajectory(f"NGSIM US-101 · 车辆 {ego}", ego, times,
                      [by_time.get(t, {}) for t in times])


def draw_frame(ego_id, cars):
    img = Image.new("RGB", (960, 300), "#142d29")
    draw = ImageDraw.Draw(img)
    ego = cars.get(ego_id)
    draw.rectangle((0, 46, 960, 254), fill="#29423d")
    for y in (46, 88, 129, 171, 212, 253):
        for x in range(0, 960, 47):
            draw.line((x, y, x+27, y), fill="#628179", width=2)
    draw.text((18, 16), "FHWA NGSIM US-101  |  TRAJECTORY VIEW", fill="#edf9ee")
    if not ego:
        draw.text((380, 145), "EGO SAMPLE MISSING", fill="#ffc273")
        return img
    lead = cars.get(ego.lead)
    for car in cars.values():
        x = 340 + (car.y - ego.y) * 4
        y = 46 + car.x * 3.45
        if x < 4 or x > 1040 or y < 50 or y > 285:
            continue
        color = "#74d7ef" if car.id == ego.id else "#d6ff72" if car == lead else "#668881"
        draw.rounded_rectangle((x - car.length * 4, y - car.width * 1.7, x, y + car.width * 1.7),
                               radius=3, fill=color)
        draw.text((x - 27, y - 5), str(car.id), fill="#142d29")
    draw.line((24, 271, 24+40/FEET_TO_METERS, 271), fill="#bfe5d8", width=2)
    draw.text((24, 277), "10 m", fill="#bfe5d8")
    draw.text((285, 274), f"EGO {ego.id}  |  REPORTED LEAD {ego.lead or '-'}  |  LANE {ego.lane}",
              fill="#edf9ee")
    return img


def aligned_gap(ego, lead):
    if not ego or not lead or lead.lane != ego.lane or lead.frame != ego.frame or ego.lane <= 0:
        return None
    front_to_front = lead.y - ego.y
    if abs(front_to_front - ego.headway) > .2 or lead.length <= 0:
        return None
    net = (front_to_front - lead.length) * FEET_TO_METERS
    return net if net > 0 else None


def analyse_trajectory(clip):
    results, events = [], []
    short_since = None
    episode = None
    prev_key = None
    stable_since = 0
    last_now = None
    for index, cars in enumerate(clip.samples):
        stamp = index * STEP_MS
        ego = cars.get(clip.ego)
        lead = cars.get(ego.lead) if ego else None
        gap = aligned_gap(ego, lead)
        speed = ego.speed * FEET_TO_METERS if ego else None
        key = (ego.lane, lead.id) if gap is not None else None
        if key != prev_key:
            short_since = episode = None
            stable_since = stamp
        previous = (lead.id, short_since) if short_since is not None else None
        observation = dict(speed_mps=speed, gap_m=gap, speed_error_mps=SPEED_MARGIN_MPS,
                           gap_error_m=GAP_MARGIN_M, confirmed=key is not None)
        decision = SimpleNamespace(box=key is not None, reason="stable_corridor_candidate",
                                   track_id=lead.id if key else None)
        state, reason, headway, running = assess(decision, observation, stamp, previous)
        short_since = running[1] if running else None
        if not key:
            reason = "缺少可核验的同帧前车或净车距"
        complexity = "simple" if key and ego.lane in range(1, 6) and stamp-stable_since >= 2000 else "unknown"
        frame = dict(index=index, frame_number=ego.frame if ego else clip.stamps[index] % 1000000,
                     global_time_ms=clip.stamps[index], timestamp_ms=stamp, depth_m=None,
                     speed_mps=speed, gap_m=gap, headway_s=headway, track_id=decision.track_id,
                     same_lane_confirmed=observation["confirmed"], gap_error_m=GAP_MARGIN_M,
                     speed_error_mps=SPEED_MARGIN_MPS, evidence_source=EVIDENCE, lane_id=ego.lane if ego else None,
                     ego_y_ft=ego.y if ego else None, lead_y_ft=lead.y if lead else None,
                     lead_length_ft=lead.length if lead else None, ego_speed_ft_s=ego.speed if ego else None,
                     reported_headway_ft=ego.headway if ego else None, lead_lane_id=lead.lane if lead else None,
                     lead_frame_number=lead.frame if lead else None,
                     sustained_ms=stamp-short_since if running else 0, decision=state, reason=reason,
                     complexity=complexity)
        results.append(frame)
        if state == "suspected":
            if episode is None:
                if last_now is not None and stamp-last_now < 20_000:
                    timing, why = "silent", "距上次即时提示不足 20 秒"
                elif complexity == "unknown":
                    timing, why = "defer", "当前路段或同车道关系的稳定性不足，行程后复盘"
                else:
                    timing, why = "now", "主线同车道前车连续稳定，回放中即时提示一次"
                    last_now = stamp
                episode = dict(frame, start_index=index-frame["sustained_ms"]//STEP_MS,
                               end_index=index, timing=timing, timing_reason=why)
                events.append(episode)
            episode["end_index"] = index
        else:
            episode = None
        prev_key = key
    return dict(format="yujian-road-replay", version=2, title=clip.title, source=SOURCE,
                source_url="https://data.transportation.gov/d/8ect-6jqj", model="NGSIM 同帧车辆轨迹",
                ego_id=clip.ego, rule=RULE, frames=results, events=events, duration_ms=len(results)*STEP_MS)
