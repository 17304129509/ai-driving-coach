"""Offline candidate tracker for a fixed forward camera and an estimated corridor."""
from dataclasses import dataclass
import math


@dataclass(frozen=True)
class Box:
    left: float
    top: float
    right: float
    bottom: float

    @property
    def x(self):
        return (self.left + self.right) / 2

    def area(self):
        return max(0, self.right - self.left) * max(0, self.bottom - self.top)

    def iou(self, other):
        common = max(0, min(self.right, other.right) - max(self.left, other.left)) * max(
            0, min(self.bottom, other.bottom) - max(self.top, other.top))
        return common / max(1e-8, self.area() + other.area() - common)


@dataclass
class Track:
    id: int
    box: Box
    last_frame: int
    contiguous: int


@dataclass(frozen=True)
class Decision:
    reason: str
    track_id: int | None = None
    box: Box | None = None


class FrontTracker:
    def __init__(self, stable_frames=3, minimum_iou=.25, match_gap=2, horizon=.42,
                 center=.5, bottom_half_width=.21, ambiguity_in_y=.025):
        self.stable_frames = stable_frames
        self.minimum_iou = minimum_iou
        self.match_gap = match_gap
        self.horizon = horizon
        self.center = center
        self.bottom_half_width = bottom_half_width
        self.ambiguity_in_y = ambiguity_in_y
        self.tracks = []
        self.last_frame = None
        self.next_id = 1
        self.candidate = None
        self.streak = 0

    def reset_candidate(self, reason):
        self.candidate, self.streak = None, 0
        return Decision(reason)

    def in_corridor(self, box):
        if not self.horizon < box.bottom < .98:
            return False
        uniform_height = (box.bottom - self.horizon) / (1 - self.horizon)
        return abs(box.x - self.center) <= max(.025, self.bottom_half_width * uniform_height)

    def update(self, frame, boxes, *, corridor_known=True):
        if self.last_frame is not None and frame != self.last_frame + 1:
            self.tracks.clear()
            self.reset_candidate("frame_discontinuity")
        self.last_frame = frame
        boxes = [b for b in boxes if b.area() > 0 and all(map(math.isfinite, (b.left, b.top, b.right, b.bottom)))]
        self.tracks = [t for t in self.tracks if frame - t.last_frame <= self.match_gap]
        pairs = sorted([(t.box.iou(b), ti, bi) for ti, t in enumerate(self.tracks) for bi, b in enumerate(boxes)], reverse=True)
        used_tracks, used_boxes = set(), set()
        for iou, ti, bi in pairs:
            if iou < self.minimum_iou:
                break
            if ti in used_tracks or bi in used_boxes:
                continue
            t = self.tracks[ti]
            t.contiguous = t.contiguous + 1 if frame - t.last_frame == 1 else 1
            t.last_frame, t.box = frame, boxes[bi]
            used_tracks.add(ti)
            used_boxes.add(bi)
        for i, b in enumerate(boxes):
            if i not in used_boxes:
                self.tracks.append(Track(self.next_id, b, frame, 1))
                self.next_id += 1
        if not corridor_known:
            return self.reset_candidate("corridor_unknown")
        candidates = sorted((t for t in self.tracks if t.last_frame == frame and self.in_corridor(t.box)),
                            key=lambda t: t.box.bottom, reverse=True)
        if not candidates:
            return self.reset_candidate("no_corridor_candidate")
        if len(candidates) > 1 and candidates[0].box.bottom - candidates[1].box.bottom <= self.ambiguity_in_y:
            return self.reset_candidate("multiple_plausible_candidates")
        first = candidates[0]
        self.streak = self.streak + 1 if self.candidate == first.id else 1
        self.candidate = first.id
        if min(self.streak, first.contiguous) < self.stable_frames:
            return Decision("waiting_for_stability")
        return Decision("stable_corridor_candidate", first.id, first.box)
