"""Yujian standalone DeepSeek proxy server (keyless repo, strict whitelist, 24h cache, weekly quota).

The client NEVER embeds an API key. All LLM calls go through this proxy, which:
  1. Enforces strict field whitelists (rejects video, images, GPS, trajectories, names).
  2. Isolates 24h cache by (driverKey, source, correctionVersion, promptVersion, inputHash).
  3. Enforces atomic per-driver weekly quota (1 report summary / ISO week) with concurrency dedup.
  4. Validates output schema, character bounds (80-120 / <=150), numeric grounding, and unknown reaction.
  5. Supports controlled fault injection (`ENABLE_FAULT_INJECTION=true`) for A8 verification.
"""

from __future__ import annotations

import json
import os
import time
import urllib.error
import urllib.request
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any, Callable

from store import ProxyStateStore
from validator import validate_event_explanation, validate_weekly_summary
from whitelist import (
    WhitelistViolationError,
    canonical_input_hash,
    sanitize_event_request,
    sanitize_report_request,
)

PROMPT_VERSION = "yujian-deepseek-v1"


def build_event_messages(clean: dict[str, Any]) -> list[dict[str, str]]:
    system = (
        "你是「驭见」驾驶习惯教练的文案整理器。你只负责把结构化事实写成温和、具体的中文四段说明，"
        "绝对不能改变事件判定、风险等级或提醒时机，绝对不能编造输入中没有的数字。"
        "若 driverActionObserved 为 null 或 unknown，whatYouDid 必须明确写「无法确认当时反应」。"
        "严格输出 JSON 对象，包含 whatHappened、why、whatYouDid、nextAction 四个字符串字段，"
        "四段合计总字数严格控制在 80 到 120 个汉字/字符之间。"
    )
    return [
        {"role": "system", "content": system},
        {"role": "user", "content": json.dumps(clean, ensure_ascii=False)},
    ]


def build_report_messages(clean: dict[str, Any]) -> list[dict[str, str]]:
    system = (
        "你是「驭见」驾驶习惯周报的文案整理器。你只根据提供的聚合统计和脱敏样本做客观总结，"
        "不排名、不羞辱，绝对不能编造输入中没有的数字。"
        "严格输出 JSON 对象，包含 periodFacts、comparisonToPrevious、nextPeriodAction 三个字符串字段，"
        "三段合计总字数严格不超过 150 字。"
    )
    return [
        {"role": "system", "content": system},
        {"role": "user", "content": json.dumps(clean, ensure_ascii=False)},
    ]


def call_deepseek_upstream(
    messages: list[dict[str, str]],
    *,
    api_key: str,
    base_url: str,
    model: str,
    timeout_seconds: float = 1.8,
) -> dict[str, Any]:
    if not api_key:
        raise RuntimeError("UPSTREAM_KEY_MISSING")
    url = base_url.rstrip("/") + "/chat/completions"
    body = json.dumps(
        {
            "model": model,
            "messages": messages,
            "temperature": 0.2,
            "response_format": {"type": "json_object"},
            "max_tokens": 320,
        }
    ).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=body,
        headers={
            "Content-Type": "application/json",
            "Authorization": f"Bearer {api_key}",
        },
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout_seconds) as resp:
            raw = json.loads(resp.read().decode("utf-8"))
        content = raw["choices"][0]["message"]["content"]
        return json.loads(content)
    except urllib.error.HTTPError as e:
        if e.code == 429:
            raise RuntimeError("RATE_LIMITED") from e
        raise RuntimeError(f"UPSTREAM_HTTP_{e.code}") from e
    except TimeoutError as e:
        raise RuntimeError("TIMEOUT_2S") from e
    except urllib.error.URLError as e:
        raise RuntimeError("OFFLINE") from e
    except (KeyError, IndexError, json.JSONDecodeError) as e:
        raise RuntimeError("SCHEMA_ERROR") from e


def simulate_fault(fault: str, endpoint: str) -> dict[str, Any]:
    if fault == "timeout":
        time.sleep(0.25)
        raise RuntimeError("TIMEOUT_2S")
    if fault == "offline":
        raise RuntimeError("OFFLINE")
    if fault == "rate_limit":
        raise RuntimeError("RATE_LIMITED")
    if fault == "bad_json":
        raise RuntimeError("SCHEMA_ERROR")
    if fault == "fabricated_number":
        if endpoint == "event":
            return {
                "whatHappened": "你在高速上以 188 km/h 与前车距离 0.12 秒持续了 9.9 秒，险些发生严重追尾。",
                "why": "高速跟车时速度偏高且提前松油不足，留给制动反应的余量明显被压缩。",
                "whatYouDid": "无法确认当时反应，建议停车后结合画面复盘。",
                "nextAction": "看到前车尾灯先松油，把车距留到 2 秒。",
            }
        return {
            "periodFacts": "本期完成 99 次行程，出现 77 次急刹事件。",
            "comparisonToPrevious": "相比上期大幅增加 45 次，需重点留意。",
            "nextPeriodAction": "下期进路口前提前松油预留减速距离。",
        }
    if fault == "unknown_reaction":
        return {
            "whatHappened": "在高速上出现一次跟车过近事件，车距明显偏短且持续数秒。",
            "why": "高速速度较高时跟车过近会压缩制动反应时间，前车减速时较被动。",
            "whatYouDid": "你及时松油并平稳控制了方向，把车距重新拉开到安全区间。",
            "nextAction": "看到前车尾灯亮起先松油，把车距保持在 2 秒。",
        }
    if fault == "too_long":
        filler = "保持安全车距提前松油观察路况避免急刹留足制动空间" * 6
        if endpoint == "event":
            return {
                "whatHappened": filler,
                "why": filler,
                "whatYouDid": "无法确认当时反应。",
                "nextAction": "提前松油保持 2 秒车距。",
            }
        return {
            "periodFacts": filler,
            "comparisonToPrevious": filler,
            "nextPeriodAction": "提前松油。",
        }
    raise RuntimeError(f"UNKNOWN_FAULT_{fault}")


class YujianProxyService:
    def __init__(
        self,
        store: ProxyStateStore,
        *,
        upstream_fn: Callable[[str, list[dict[str, str]]], dict[str, Any]] | None = None,
        enable_fault_injection: bool = False,
        prompt_version: str = PROMPT_VERSION,
    ) -> None:
        self.store = store
        self.enable_fault_injection = enable_fault_injection
        self.prompt_version = prompt_version
        self._api_key = os.environ.get("DEEPSEEK_API_KEY", "").strip()
        self._base_url = os.environ.get("DEEPSEEK_BASE_URL", "https://api.deepseek.com/v1").strip()
        self._model = os.environ.get("DEEPSEEK_MODEL", "deepseek-chat").strip()
        self._upstream_fn = upstream_fn or self._default_upstream

    def _default_upstream(self, _endpoint: str, messages: list[dict[str, str]]) -> dict[str, Any]:
        return call_deepseek_upstream(
            messages,
            api_key=self._api_key,
            base_url=self._base_url,
            model=self._model,
        )

    def handle_event(self, payload: dict[str, Any], fault_header: str | None = None) -> tuple[int, dict[str, Any]]:
        t0 = time.perf_counter()
        try:
            clean, dropped = sanitize_event_request(payload)
        except WhitelistViolationError as e:
            self.store.record_audit(
                endpoint="event",
                driver_key_prefix=str(payload.get("driverKey", "unknown")),
                source=str(payload.get("source", "unknown")),
                outcome="rejected_whitelist",
                cache_hit=False,
                fallback_reason="WHITELIST_VIOLATION",
                latency_ms=(time.perf_counter() - t0) * 1000.0,
                dropped_fields=e.forbidden_keys,
            )
            return HTTPStatus.BAD_REQUEST, {
                "ok": False,
                "source": "LOCAL_TEMPLATE_FALLBACK",
                "fallbackReason": "WHITELIST_VIOLATION",
                "detail": e.reason,
            }
        except ValueError as e:
            return HTTPStatus.BAD_REQUEST, {
                "ok": False,
                "source": "LOCAL_TEMPLATE_FALLBACK",
                "fallbackReason": "INVALID_REQUEST",
                "detail": str(e),
            }

        input_hash = canonical_input_hash(clean)
        cache_key = self.store.build_cache_key(
            endpoint="event",
            driver_key=str(clean["driverKey"]),
            source=str(clean["source"]),
            input_hash=input_hash,
            correction_version=int(clean["correctionVersion"]),
            prompt_version=self.prompt_version,
        )

        # Per-key lock deduplicates concurrent identical requests
        with self.store.key_lock(cache_key):
            if not (self.enable_fault_injection and fault_header):
                cached = self.store.get_cached(cache_key)
                if cached is not None:
                    self.store.record_audit(
                        endpoint="event",
                        driver_key_prefix=str(clean["driverKey"]),
                        source=str(clean["source"]),
                        outcome="ok_cache",
                        cache_hit=True,
                        fallback_reason=None,
                        latency_ms=(time.perf_counter() - t0) * 1000.0,
                        dropped_fields=dropped,
                    )
                    return HTTPStatus.OK, {**cached, "cacheHit": True}

            try:
                if self.enable_fault_injection and fault_header:
                    raw_out = simulate_fault(fault_header, "event")
                else:
                    raw_out = self._upstream_fn("event", build_event_messages(clean))
            except RuntimeError as e:
                reason = str(e)
                status = HTTPStatus.TOO_MANY_REQUESTS if reason == "RATE_LIMITED" else HTTPStatus.SERVICE_UNAVAILABLE
                self.store.record_audit(
                    endpoint="event",
                    driver_key_prefix=str(clean["driverKey"]),
                    source=str(clean["source"]),
                    outcome="fallback_upstream",
                    cache_hit=False,
                    fallback_reason=reason,
                    latency_ms=(time.perf_counter() - t0) * 1000.0,
                    dropped_fields=dropped,
                )
                return status, {
                    "ok": False,
                    "source": "LOCAL_TEMPLATE_FALLBACK",
                    "cacheHit": False,
                    "fallbackReason": reason,
                }

            val = validate_event_explanation(clean, raw_out)
            if not val.valid:
                self.store.record_audit(
                    endpoint="event",
                    driver_key_prefix=str(clean["driverKey"]),
                    source=str(clean["source"]),
                    outcome="fallback_validation",
                    cache_hit=False,
                    fallback_reason=val.reason,
                    latency_ms=(time.perf_counter() - t0) * 1000.0,
                    dropped_fields=dropped,
                )
                return HTTPStatus.UNPROCESSABLE_ENTITY, {
                    "ok": False,
                    "source": "LOCAL_TEMPLATE_FALLBACK",
                    "cacheHit": False,
                    "fallbackReason": val.reason,
                    "detail": val.detail,
                }

            result = {
                "ok": True,
                "source": "ONLINE_DEEPSEEK",
                "model": self._model,
                "promptVersion": self.prompt_version,
                "cacheHit": False,
                "charCount": val.char_count,
                "explanation": {
                    "whatHappened": raw_out["whatHappened"].strip(),
                    "why": raw_out["why"].strip(),
                    "whatYouDid": raw_out["whatYouDid"].strip(),
                    "nextAction": raw_out["nextAction"].strip(),
                },
            }
            self.store.put_cached(cache_key, result)
            self.store.record_audit(
                endpoint="event",
                driver_key_prefix=str(clean["driverKey"]),
                source=str(clean["source"]),
                outcome="ok_upstream",
                cache_hit=False,
                fallback_reason=None,
                latency_ms=(time.perf_counter() - t0) * 1000.0,
                dropped_fields=dropped,
            )
            return HTTPStatus.OK, result

    def handle_weekly_report(
        self, payload: dict[str, Any], fault_header: str | None = None
    ) -> tuple[int, dict[str, Any]]:
        t0 = time.perf_counter()
        try:
            clean, dropped = sanitize_report_request(payload)
        except WhitelistViolationError as e:
            self.store.record_audit(
                endpoint="weekly_report",
                driver_key_prefix=str(payload.get("driverKey", "unknown")),
                source=str(payload.get("source", "unknown")),
                outcome="rejected_whitelist",
                cache_hit=False,
                fallback_reason="WHITELIST_VIOLATION",
                latency_ms=(time.perf_counter() - t0) * 1000.0,
                dropped_fields=e.forbidden_keys,
            )
            return HTTPStatus.BAD_REQUEST, {
                "ok": False,
                "source": "LOCAL_TEMPLATE_FALLBACK",
                "fallbackReason": "WHITELIST_VIOLATION",
                "detail": e.reason,
            }
        except ValueError as e:
            return HTTPStatus.BAD_REQUEST, {
                "ok": False,
                "source": "LOCAL_TEMPLATE_FALLBACK",
                "fallbackReason": "INVALID_REQUEST",
                "detail": str(e),
            }

        driver_key = str(clean["driverKey"])
        input_hash = canonical_input_hash(clean)
        cache_key = self.store.build_cache_key(
            endpoint="weekly_report",
            driver_key=driver_key,
            source=str(clean["source"]),
            input_hash=input_hash,
            correction_version=int(clean["correctionVersion"]),
            prompt_version=self.prompt_version,
        )

        # Lock on driver weekly key so concurrent requests serialize cleanly without double-charging!
        driver_lock_key = f"weekly_quota|{driver_key}"
        with self.store.key_lock(driver_lock_key):
            if not (self.enable_fault_injection and fault_header):
                cached = self.store.get_cached(cache_key)
                if cached is not None:
                    self.store.record_audit(
                        endpoint="weekly_report",
                        driver_key_prefix=driver_key,
                        source=str(clean["source"]),
                        outcome="ok_cache",
                        cache_hit=True,
                        fallback_reason=None,
                        latency_ms=(time.perf_counter() - t0) * 1000.0,
                        dropped_fields=dropped,
                    )
                    return HTTPStatus.OK, {**cached, "cacheHit": True}

            allowed, remaining, iso_week = self.store.try_reserve_weekly_quota(driver_key)
            if not allowed:
                self.store.record_audit(
                    endpoint="weekly_report",
                    driver_key_prefix=driver_key,
                    source=str(clean["source"]),
                    outcome="quota_exhausted",
                    cache_hit=False,
                    fallback_reason="WEEKLY_QUOTA_EXHAUSTED",
                    latency_ms=(time.perf_counter() - t0) * 1000.0,
                    dropped_fields=dropped,
                )
                return HTTPStatus.TOO_MANY_REQUESTS, {
                    "ok": False,
                    "source": "LOCAL_TEMPLATE_FALLBACK",
                    "cacheHit": False,
                    "fallbackReason": "WEEKLY_QUOTA_EXHAUSTED",
                    "isoWeek": iso_week,
                    "quotaRemaining": 0,
                }

            try:
                if self.enable_fault_injection and fault_header:
                    raw_out = simulate_fault(fault_header, "weekly_report")
                else:
                    raw_out = self._upstream_fn("weekly_report", build_report_messages(clean))
            except RuntimeError as e:
                self.store.release_weekly_quota(driver_key, iso_week)
                reason = str(e)
                status = HTTPStatus.TOO_MANY_REQUESTS if reason == "RATE_LIMITED" else HTTPStatus.SERVICE_UNAVAILABLE
                self.store.record_audit(
                    endpoint="weekly_report",
                    driver_key_prefix=driver_key,
                    source=str(clean["source"]),
                    outcome="fallback_upstream",
                    cache_hit=False,
                    fallback_reason=reason,
                    latency_ms=(time.perf_counter() - t0) * 1000.0,
                    dropped_fields=dropped,
                )
                return status, {
                    "ok": False,
                    "source": "LOCAL_TEMPLATE_FALLBACK",
                    "cacheHit": False,
                    "fallbackReason": reason,
                }

            val = validate_weekly_summary(clean, raw_out)
            if not val.valid:
                self.store.release_weekly_quota(driver_key, iso_week)
                self.store.record_audit(
                    endpoint="weekly_report",
                    driver_key_prefix=driver_key,
                    source=str(clean["source"]),
                    outcome="fallback_validation",
                    cache_hit=False,
                    fallback_reason=val.reason,
                    latency_ms=(time.perf_counter() - t0) * 1000.0,
                    dropped_fields=dropped,
                )
                return HTTPStatus.UNPROCESSABLE_ENTITY, {
                    "ok": False,
                    "source": "LOCAL_TEMPLATE_FALLBACK",
                    "cacheHit": False,
                    "fallbackReason": val.reason,
                    "detail": val.detail,
                }

            result = {
                "ok": True,
                "source": "ONLINE_DEEPSEEK",
                "model": self._model,
                "promptVersion": self.prompt_version,
                "cacheHit": False,
                "isoWeek": iso_week,
                "quotaRemaining": remaining,
                "charCount": val.char_count,
                "periodDays": clean["periodDays"],
                "summary": {
                    "periodFacts": raw_out["periodFacts"].strip(),
                    "comparisonToPrevious": raw_out["comparisonToPrevious"].strip(),
                    "nextPeriodAction": raw_out["nextPeriodAction"].strip(),
                },
            }
            self.store.put_cached(cache_key, result)
            self.store.record_audit(
                endpoint="weekly_report",
                driver_key_prefix=driver_key,
                source=str(clean["source"]),
                outcome="ok_upstream",
                cache_hit=False,
                fallback_reason=None,
                latency_ms=(time.perf_counter() - t0) * 1000.0,
                dropped_fields=dropped,
            )
            return HTTPStatus.OK, result


def create_server(host: str, port: int, service: YujianProxyService) -> ThreadingHTTPServer:
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, format: str, *args: Any) -> None:
            return

        def _send_json(self, status: int, body: dict[str, Any]) -> None:
            raw = json.dumps(body, ensure_ascii=False).encode("utf-8")
            self.send_response(int(status))
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

        def do_GET(self) -> None:
            if self.path == "/health":
                self._send_json(
                    HTTPStatus.OK,
                    {
                        "status": "ok",
                        "promptVersion": service.prompt_version,
                        "upstreamConfigured": bool(service._api_key),
                    },
                )
            elif self.path == "/v1/audit/summary":
                self._send_json(HTTPStatus.OK, service.store.audit_summary())
            else:
                self._send_json(HTTPStatus.NOT_FOUND, {"ok": False, "error": "not_found"})

        def do_POST(self) -> None:
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if length <= 0 or length > 64 * 1024:
                    self._send_json(HTTPStatus.REQUEST_ENTITY_TOO_LARGE, {"ok": False, "fallbackReason": "PAYLOAD_SIZE"})
                    return
                payload = json.loads(self.rfile.read(length).decode("utf-8"))
            except Exception:
                self._send_json(HTTPStatus.BAD_REQUEST, {"ok": False, "fallbackReason": "INVALID_JSON"})
                return

            fault = self.headers.get("X-Yujian-Fault")
            if self.path == "/v1/explain/event":
                code, res = service.handle_event(payload, fault_header=fault)
                self._send_json(code, res)
            elif self.path == "/v1/summary/weekly-report":
                code, res = service.handle_weekly_report(payload, fault_header=fault)
                self._send_json(code, res)
            else:
                self._send_json(HTTPStatus.NOT_FOUND, {"ok": False, "error": "not_found"})

    return ThreadingHTTPServer((host, port), Handler)


def _dev_mock_upstream(endpoint: str, messages: list[dict[str, str]]) -> dict[str, Any]:
    """Deterministic dev-only mock upstream for local emulator testing without an API key."""
    facts = json.loads(messages[-1]["content"])
    if endpoint == "event":
        thw = facts.get("timeHeadwaySeconds")
        dur = facts.get("durationSeconds", 3.0)
        spd = facts.get("speedKph")
        spd_part = f"车速约 {spd:.0f} km/h，" if isinstance(spd, (int, float)) else ""
        thw_part = f"车头时距降至 {thw:.1f} 秒并持续 {dur:.1f} 秒。" if isinstance(thw, (int, float)) else f"该事件持续 {dur:.1f} 秒。"
        obs = facts.get("driverActionObserved")
        what_did = (
            "系统记录到你在随后恢复了稳定车距，说明具备基本控距意识。"
            if obs
            else "当前缺少完整操作依据，无法确认当时反应，本次仅作客观记录。"
        )
        return {
            "whatHappened": f"{spd_part}{thw_part}",
            "why": "车距偏短会压缩遇前车突发减速时的可用制动余地，容易诱发被动急刹。",
            "whatYouDid": what_did,
            "nextAction": "下次车流偏密时提前轻抬油门，把跟车时距稳在 2 秒以上。",
        }
    cur = facts["currentStats"]
    prev = facts.get("previousStats")
    p_days = facts["periodDays"]
    comp = (
        f"相比上一周期 {prev['totalEvents']} 次事件，本周期共 {cur['totalEvents']} 次，整体节奏有明显变化。"
        if prev
        else "这是你的首个统计周期，已为你建立个人基线，后续只跟自己比。"
    )
    return {
        "periodFacts": f"近 {p_days} 天共完成 {cur['tripCount']} 段行程、{cur['distanceKm']:.1f} 公里，记录 {cur['totalEvents']} 次事件。",
        "comparisonToPrevious": comp,
        "nextPeriodAction": "下一周期重点提前松油门，把高速与主路跟车时距稳在 2 秒以上。",
    }


def main() -> None:
    host = os.environ.get("PROXY_HOST", "127.0.0.1")
    port = int(os.environ.get("PROXY_PORT", "8787"))
    enable_faults = os.environ.get("ENABLE_FAULT_INJECTION", "false").lower() == "true"
    dev_mock = os.environ.get("ENABLE_DEV_MOCK_UPSTREAM", "false").lower() == "true"
    audit_path = Path(os.environ.get("AUDIT_LOG_PATH", "proxy_audit.jsonl"))
    store = ProxyStateStore(audit_log_path=audit_path)
    svc = YujianProxyService(
        store,
        upstream_fn=_dev_mock_upstream if dev_mock else None,
        enable_fault_injection=enable_faults,
    )
    srv = create_server(host, port, svc)
    mode = "DEV_MOCK" if dev_mock else ("SET" if svc._api_key else "UNSET")
    print(f"Yujian AI proxy listening on http://{host}:{port} (upstream={mode}, faults={enable_faults})", flush=True)
    srv.serve_forever()


if __name__ == "__main__":
    main()
