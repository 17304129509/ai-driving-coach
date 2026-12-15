"""Thread-safe 24-hour isolated cache, atomic weekly quota ledger, and desensitized audit log."""

from __future__ import annotations

import datetime as dt
import json
import threading
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Any


@dataclass
class CacheEntry:
    value: dict[str, Any]
    created_at: float
    expires_at: float


class ProxyStateStore:
    """Manages isolated 24h response cache, per-driver ISO-week quota, and desensitized audit logs."""

    def __init__(
        self,
        *,
        cache_ttl_seconds: int = 86_400,
        weekly_report_limit: int = 1,
        audit_log_path: Path | None = None,
        clock=time.time,
    ) -> None:
        self.cache_ttl_seconds = cache_ttl_seconds
        self.weekly_report_limit = weekly_report_limit
        self.audit_log_path = audit_log_path
        self._clock = clock
        self._lock = threading.RLock()
        self._key_locks: dict[str, threading.Lock] = {}
        self._cache: dict[str, CacheEntry] = {}
        # (driverKey, isoYearWeek) -> used count
        self._weekly_usage: dict[tuple[str, str], int] = {}
        self._audit_records: list[dict[str, Any]] = []

    def key_lock(self, key: str) -> threading.Lock:
        with self._lock:
            lk = self._key_locks.get(key)
            if lk is None:
                lk = threading.Lock()
                self._key_locks[key] = lk
            return lk

    def build_cache_key(
        self,
        *,
        endpoint: str,
        driver_key: str,
        source: str,
        input_hash: str,
        correction_version: int,
        prompt_version: str,
    ) -> str:
        return f"{endpoint}|{driver_key}|{source}|cv{correction_version}|{prompt_version}|{input_hash}"

    def get_cached(self, cache_key: str) -> dict[str, Any] | None:
        now = self._clock()
        with self._lock:
            entry = self._cache.get(cache_key)
            if entry is None:
                return None
            if now >= entry.expires_at:
                del self._cache[cache_key]
                return None
            return dict(entry.value)

    def put_cached(self, cache_key: str, value: dict[str, Any]) -> None:
        now = self._clock()
        with self._lock:
            self._cache[cache_key] = CacheEntry(
                value=dict(value),
                created_at=now,
                expires_at=now + self.cache_ttl_seconds,
            )

    def current_iso_week(self) -> str:
        now_dt = dt.datetime.fromtimestamp(self._clock(), tz=dt.timezone.utc)
        iso = now_dt.isocalendar()
        return f"{iso.year}-W{iso.week:02d}"

    def try_reserve_weekly_quota(self, driver_key: str) -> tuple[bool, int, str]:
        """Atomically check and reserve 1 weekly report slot for `driver_key`.

        Returns `(allowed, remaining_after, iso_week)`. Must be paired with
        `release_weekly_quota` if the upstream call fails so transient errors do not
        burn the driver's weekly quota.
        """
        week = self.current_iso_week()
        with self._lock:
            used = self._weekly_usage.get((driver_key, week), 0)
            if used >= self.weekly_report_limit:
                return False, 0, week
            self._weekly_usage[(driver_key, week)] = used + 1
            return True, self.weekly_report_limit - (used + 1), week

    def release_weekly_quota(self, driver_key: str, iso_week: str) -> None:
        with self._lock:
            used = self._weekly_usage.get((driver_key, iso_week), 0)
            if used > 0:
                self._weekly_usage[(driver_key, iso_week)] = used - 1

    def weekly_usage_count(self, driver_key: str) -> int:
        week = self.current_iso_week()
        with self._lock:
            return self._weekly_usage.get((driver_key, week), 0)

    def record_audit(
        self,
        *,
        endpoint: str,
        driver_key_prefix: str,
        source: str,
        outcome: str,
        cache_hit: bool,
        fallback_reason: str | None,
        latency_ms: float,
        dropped_fields: list[str],
    ) -> None:
        rec = {
            "ts_utc": dt.datetime.fromtimestamp(self._clock(), tz=dt.timezone.utc).isoformat(),
            "endpoint": endpoint,
            "driver_prefix": driver_key_prefix[:8],
            "source": source,
            "outcome": outcome,
            "cache_hit": cache_hit,
            "fallback_reason": fallback_reason,
            "latency_ms": round(latency_ms, 2),
            "dropped_fields_count": len(dropped_fields),
        }
        with self._lock:
            self._audit_records.append(rec)
            if len(self._audit_records) > 500:
                self._audit_records = self._audit_records[-500:]
            if self.audit_log_path is not None:
                self.audit_log_path.parent.mkdir(parents=True, exist_ok=True)
                with self.audit_log_path.open("a", encoding="utf-8") as f:
                    f.write(json.dumps(rec, ensure_ascii=False) + "\n")

    def audit_summary(self) -> dict[str, Any]:
        with self._lock:
            total = len(self._audit_records)
            cache_hits = sum(1 for r in self._audit_records if r["cache_hit"])
            outcomes: dict[str, int] = {}
            fallbacks: dict[str, int] = {}
            for r in self._audit_records:
                outcomes[r["outcome"]] = outcomes.get(r["outcome"], 0) + 1
                if r["fallback_reason"]:
                    fallbacks[r["fallback_reason"]] = fallbacks.get(r["fallback_reason"], 0) + 1
            return {
                "total_requests": total,
                "cache_hits": cache_hits,
                "outcomes": outcomes,
                "fallback_reasons": fallbacks,
                "recent": self._audit_records[-10:],
            }
