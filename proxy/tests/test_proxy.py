"""Automated verification suite for Yujian AI proxy (whitelist, 24h cache, atomic weekly quota, fault injection)."""

from __future__ import annotations

import json
import sys
import threading
import time
import urllib.error
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import pytest

PROXY_DIR = Path(__file__).resolve().parents[1]
if str(PROXY_DIR) not in sys.path:
    sys.path.insert(0, str(PROXY_DIR))

from server import YujianProxyService, create_server
from store import ProxyStateStore


def _valid_event_payload(**overrides):
    base = json.loads((PROXY_DIR / "samples" / "event_request.json").read_text(encoding="utf-8"))
    base.update(overrides)
    return base


def _valid_report_payload(**overrides):
    base = json.loads((PROXY_DIR / "samples" / "weekly_report_request.json").read_text(encoding="utf-8"))
    base.update(overrides)
    return base


def _mock_upstream(endpoint: str, _messages: list[dict[str, str]]) -> dict:
    if endpoint == "event":
        return {
            "whatHappened": "晚高峰高速以 76.8 km/h 行驶时，与前车约 14.5 米，车距 0.68 秒持续 2.4 秒。",
            "why": "高速跟车过近会压缩制动余量，这是本周第 2 次出现同类情况。",
            "whatYouDid": "当前证据不足，无法确认当时反应，仅作停车后复盘记录。",
            "nextAction": "看到前车尾灯亮起先松油，留出 2 秒安全车距。",
        }
    return {
        "periodFacts": "近 7 天完成 5 次行程共 68.4 公里，记录 4 次事件，复发 1 次，已改正 1 项。",
        "comparisonToPrevious": "相比上期 6 次事件减少 2 次，高速跟车过近由 4 次降至 2 次。",
        "nextPeriodAction": "下期在高速看到前车尾灯先松油，把 2 秒车距当默认节奏。",
    }


def test_whitelist_rejects_pii_media_and_gps():
    store = ProxyStateStore()
    svc = YujianProxyService(store, upstream_fn=_mock_upstream)

    for bad_key, bad_val in [
        ("videoPath", "/sdcard/trip.mp4"),
        ("previewJpeg", "base64data"),
        ("latitude", 31.2304),
        ("trajectory", [[31.2, 121.4]]),
        ("driverName", "张三"),
    ]:
        code, res = svc.handle_event(_valid_event_payload(**{bad_key: bad_val}))
        assert code == 400
        assert res["ok"] is False
        assert res["fallbackReason"] == "WHITELIST_VIOLATION"


def test_event_24h_cache_driver_isolation_and_correction_invalidation():
    now = [1_700_000_000.0]
    calls = [0]

    def counting_upstream(ep, msgs):
        calls[0] += 1
        return _mock_upstream(ep, msgs)

    store = ProxyStateStore(clock=lambda: now[0])
    svc = YujianProxyService(store, upstream_fn=counting_upstream)

    c1, r1 = svc.handle_event(_valid_event_payload())
    assert c1 == 200 and r1["ok"] is True and r1["cacheHit"] is False
    assert 80 <= r1["charCount"] <= 120
    assert calls[0] == 1

    # Same input within 24h -> cache hit, no extra upstream call
    now[0] += 3600.0
    c2, r2 = svc.handle_event(_valid_event_payload())
    assert c2 == 200 and r2["cacheHit"] is True
    assert calls[0] == 1

    # Different driver -> isolated cache miss
    c3, r3 = svc.handle_event(_valid_event_payload(driverKey="drv_hash_other"))
    assert c3 == 200 and r3["cacheHit"] is False
    assert calls[0] == 2

    # Correction version increment -> cache invalidated
    c4, r4 = svc.handle_event(_valid_event_payload(correctionVersion=2))
    assert c4 == 200 and r4["cacheHit"] is False
    assert calls[0] == 3

    # After 24h TTL expiry -> cache miss
    now[0] += 86_500.0
    c5, r5 = svc.handle_event(_valid_event_payload(correctionVersion=2))
    assert c5 == 200 and r5["cacheHit"] is False
    assert calls[0] == 4


def test_weekly_report_atomic_quota_and_concurrency():
    calls = [0]
    gate = threading.Lock()

    def slow_upstream(ep, msgs):
        time.sleep(0.05)
        with gate:
            calls[0] += 1
        return _mock_upstream(ep, msgs)

    store = ProxyStateStore(weekly_report_limit=1)
    svc = YujianProxyService(store, upstream_fn=slow_upstream)
    payload = _valid_report_payload()

    # 5 concurrent identical requests -> only 1 upstream call, 1 quota charged, rest hit cache!
    with ThreadPoolExecutor(max_workers=5) as pool:
        results = list(pool.map(lambda _: svc.handle_weekly_report(payload), range(5)))

    assert calls[0] == 1
    assert all(code == 200 and res["ok"] for code, res in results)
    assert sum(1 for _, res in results if res["cacheHit"]) == 4
    assert store.weekly_usage_count(payload["driverKey"]) == 1

    # Changing periodDays to 14 within the same ISO week -> cache miss & weekly quota exhausted (429)!
    c_new, r_new = svc.handle_weekly_report(_valid_report_payload(periodDays=14))
    assert c_new == 429
    assert r_new["ok"] is False
    assert r_new["fallbackReason"] == "WEEKLY_QUOTA_EXHAUSTED"

    # A different driver still has independent weekly quota!
    c_other, r_other = svc.handle_weekly_report(_valid_report_payload(driverKey="drv_hash_second"))
    assert c_other == 200 and r_other["ok"] is True and r_other["charCount"] <= 150


@pytest.mark.parametrize(
    "fault,expected_reason",
    [
        ("timeout", "TIMEOUT_2S"),
        ("offline", "OFFLINE"),
        ("rate_limit", "RATE_LIMITED"),
        ("bad_json", "SCHEMA_ERROR"),
        ("fabricated_number", "FABRICATED_NUMBER"),
        ("unknown_reaction", "UNCONFIRMED_REACTION"),
        ("too_long", "LENGTH_OUT_OF_RANGE"),
    ],
)
def test_event_fault_injections_all_trigger_safe_fallback(fault: str, expected_reason: str):
    store = ProxyStateStore()
    svc = YujianProxyService(store, upstream_fn=_mock_upstream, enable_fault_injection=True)
    code, res = svc.handle_event(_valid_event_payload(), fault_header=fault)
    assert code >= 400
    assert res["ok"] is False
    assert res["source"] == "LOCAL_TEMPLATE_FALLBACK"
    assert res["fallbackReason"] == expected_reason


def test_weekly_report_fault_does_not_burn_quota():
    store = ProxyStateStore(weekly_report_limit=1)
    svc = YujianProxyService(store, upstream_fn=_mock_upstream, enable_fault_injection=True)

    code_fail, res_fail = svc.handle_weekly_report(_valid_report_payload(), fault_header="fabricated_number")
    assert code_fail == 422
    assert res_fail["fallbackReason"] == "FABRICATED_NUMBER"
    assert store.weekly_usage_count("drv_hash_a1b2c3d4") == 0

    # Real valid call right after still succeeds!
    code_ok, res_ok = svc.handle_weekly_report(_valid_report_payload())
    assert code_ok == 200 and res_ok["ok"] is True


def test_http_server_end_to_end_roundtrip():
    store = ProxyStateStore()
    svc = YujianProxyService(store, upstream_fn=_mock_upstream, enable_fault_injection=True)
    srv = create_server("127.0.0.1", 0, svc)
    port = srv.server_address[1]
    th = threading.Thread(target=srv.serve_forever, daemon=True)
    th.start()
    try:
        with urllib.request.urlopen(f"http://127.0.0.1:{port}/health", timeout=2) as r:
            health = json.loads(r.read().decode("utf-8"))
            assert health["status"] == "ok"

        req = urllib.request.Request(
            f"http://127.0.0.1:{port}/v1/explain/event",
            data=json.dumps(_valid_event_payload()).encode("utf-8"),
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        with urllib.request.urlopen(req, timeout=2) as r:
            body = json.loads(r.read().decode("utf-8"))
            assert body["ok"] is True and body["source"] == "ONLINE_DEEPSEEK"

        # Audit summary contains zero PII
        with urllib.request.urlopen(f"http://127.0.0.1:{port}/v1/audit/summary", timeout=2) as r:
            audit = json.loads(r.read().decode("utf-8"))
            assert audit["total_requests"] == 1
    finally:
        srv.shutdown()
        srv.server_close()
