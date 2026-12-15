"""Strict field whitelists and PII/media/location guards for Yujian AI proxy.

Guarantees that raw video, images, GPS coordinates, trajectories, and personal
identifiers can NEVER reach the upstream LLM provider.
"""

from __future__ import annotations

import hashlib
import json
from typing import Any

BANNED_KEYS = frozenset(
    {
        "video",
        "videopath",
        "image",
        "frame",
        "previewjpeg",
        "jpeg",
        "photo",
        "latitude",
        "longitude",
        "lat",
        "lng",
        "lon",
        "gps",
        "location",
        "trajectory",
        "route",
        "routepoints",
        "name",
        "drivername",
        "nickname",
        "phone",
        "email",
        "plate",
        "licenseplate",
        "address",
    }
)

EVENT_ALLOWED_KEYS = frozenset(
    {
        "driverKey",
        "source",
        "correctionVersion",
        "eventType",
        "timeHeadwaySeconds",
        "timeToCollisionSeconds",
        "distanceMeters",
        "scene",
        "speedKph",
        "durationSeconds",
        "peakValue",
        "timeLabel",
        "driverActionObserved",
        "repeatedThisWeek",
        "confidence",
    }
)

REPORT_ALLOWED_KEYS = frozenset(
    {
        "driverKey",
        "source",
        "periodDays",
        "periodEndDate",
        "correctionVersion",
        "currentStats",
        "previousStats",
        "eventSamples",
        "resolvedHabits",
        "driverGoal",
    }
)

REPORT_STATS_KEYS = frozenset(
    {
        "tripCount",
        "distanceKm",
        "totalEvents",
        "relapseCount",
        "resolvedCount",
        "eventCountsByType",
        "sceneCounts",
        "validFollowingMinutes",
    }
)

REPORT_SAMPLE_KEYS = frozenset(
    {
        "eventType",
        "scene",
        "timeLabel",
        "speedKph",
        "timeHeadwaySeconds",
        "durationSeconds",
    }
)

MAX_EVENT_SAMPLES = 20
MAX_REPORT_TOKEN_BUDGET = 1500


class WhitelistViolationError(ValueError):
    def __init__(self, reason: str, forbidden_keys: list[str]):
        super().__init__(reason)
        self.reason = reason
        self.forbidden_keys = forbidden_keys


def _scan_banned_keys(obj: Any, path: str = "") -> list[str]:
    found: list[str] = []
    if isinstance(obj, dict):
        for k, v in obj.items():
            kl = str(k).lower()
            full = f"{path}.{k}" if path else str(k)
            if kl in BANNED_KEYS:
                found.append(full)
            found.extend(_scan_banned_keys(v, full))
    elif isinstance(obj, list):
        for i, item in enumerate(obj):
            found.extend(_scan_banned_keys(item, f"{path}[{i}]"))
    return found


def sanitize_event_request(payload: dict[str, Any]) -> tuple[dict[str, Any], list[str]]:
    if not isinstance(payload, dict):
        raise ValueError("Payload must be a JSON object")
    banned = _scan_banned_keys(payload)
    if banned:
        raise WhitelistViolationError(
            f"Forbidden privacy/media/location fields rejected: {', '.join(banned)}",
            banned,
        )
    dropped = [k for k in payload.keys() if k not in EVENT_ALLOWED_KEYS]
    clean = {k: payload[k] for k in sorted(EVENT_ALLOWED_KEYS) if k in payload}
    for req in ("driverKey", "source", "eventType", "scene"):
        if not clean.get(req):
            raise ValueError(f"Missing required field: {req}")
    clean.setdefault("correctionVersion", 0)
    clean.setdefault("driverActionObserved", None)
    clean.setdefault("repeatedThisWeek", 1)
    return clean, dropped


def sanitize_report_request(payload: dict[str, Any]) -> tuple[dict[str, Any], list[str]]:
    if not isinstance(payload, dict):
        raise ValueError("Payload must be a JSON object")
    banned = _scan_banned_keys(payload)
    if banned:
        raise WhitelistViolationError(
            f"Forbidden privacy/media/location fields rejected: {', '.join(banned)}",
            banned,
        )
    dropped = [k for k in payload.keys() if k not in REPORT_ALLOWED_KEYS]
    clean = {k: payload[k] for k in sorted(REPORT_ALLOWED_KEYS) if k in payload}
    for req in ("driverKey", "source", "periodDays", "currentStats"):
        if req not in clean or clean[req] is None:
            raise ValueError(f"Missing required field: {req}")
    period_days = int(clean["periodDays"])
    if not (1 <= period_days <= 30):
        raise ValueError("periodDays must be within 1..30")
    clean["periodDays"] = period_days
    clean.setdefault("correctionVersion", 0)
    clean.setdefault("periodEndDate", "")

    for stats_key in ("currentStats", "previousStats"):
        if stats_key in clean and isinstance(clean[stats_key], dict):
            clean[stats_key] = {
                k: clean[stats_key][k] for k in sorted(REPORT_STATS_KEYS) if k in clean[stats_key]
            }

    samples = clean.get("eventSamples") or []
    if not isinstance(samples, list):
        raise ValueError("eventSamples must be a list")
    clean_samples = []
    for item in samples[:MAX_EVENT_SAMPLES]:
        if isinstance(item, dict):
            clean_samples.append({k: item[k] for k in sorted(REPORT_SAMPLE_KEYS) if k in item})
    clean["eventSamples"] = clean_samples

    # Rough conservative token budget guard (~1500 tokens max)
    est_tokens = len(json.dumps(clean, ensure_ascii=False)) // 2
    if est_tokens > MAX_REPORT_TOKEN_BUDGET:
        raise ValueError(f"Estimated prompt payload {est_tokens} exceeds token budget {MAX_REPORT_TOKEN_BUDGET}")
    return clean, dropped


def canonical_input_hash(clean_payload: dict[str, Any]) -> str:
    raw = json.dumps(clean_payload, sort_keys=True, ensure_ascii=False, separators=(",", ":"))
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()
