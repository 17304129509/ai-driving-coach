"""Strict output schema, length, numeric grounding, and unknown-reaction validators."""

from __future__ import annotations

import re
from dataclasses import dataclass
from typing import Any

NUMBER_RE = re.compile(r"(?<![A-Za-z_])\d+(?:\.\d+)?")

# Standard safe-driving rule-of-thumb constants allowed in coaching advice (e.g., "2 秒车距", "100 米松油", "1 次")
ALLOWED_ADVICE_NUMBERS = {
    0.0,
    1.0,
    2.0,
    3.0,
    5.0,
    10.0,
    20.0,
    30.0,
    40.0,
    50.0,
    60.0,
    100.0,
    120.0,
}

# Phrases indicating the model hallucinated an unconfirmed driver reaction when driverActionObserved is None
UNCONFIRMED_REACTION_CLAIMS = (
    "你及时松油",
    "你稳住了方向",
    "你随后减速",
    "你立刻踩了刹车",
    "你迅速修正了方向",
    "你平稳避让",
)

UNCERTAINTY_MARKERS = (
    "无法确认",
    "未确认",
    "未知",
    "数据不足",
    "仅作记录",
    "无法判断",
)


@dataclass
class ValidationResult:
    valid: bool
    reason: str | None = None
    detail: str | None = None
    char_count: int = 0


def _collect_input_numbers(obj: Any, out: set[float]) -> None:
    if isinstance(obj, bool):
        return
    if isinstance(obj, (int, float)):
        out.add(float(obj))
        out.add(round(float(obj), 1))
        out.add(round(float(obj), 2))
        out.add(float(round(float(obj))))
    elif isinstance(obj, str):
        for m in NUMBER_RE.findall(obj):
            out.add(float(m))
    elif isinstance(obj, dict):
        for v in obj.values():
            _collect_input_numbers(v, out)
    elif isinstance(obj, list):
        for item in obj:
            _collect_input_numbers(item, out)


def _find_ungrounded_numbers(text: str, allowed_input_nums: set[float]) -> list[float]:
    ungrounded: list[float] = []
    for token in NUMBER_RE.findall(text):
        val = float(token)
        if val in ALLOWED_ADVICE_NUMBERS:
            continue
        if any(abs(val - ref) <= max(0.06, abs(ref) * 0.03) for ref in allowed_input_nums):
            continue
        ungrounded.append(val)
    return ungrounded


def _count_visible_chars(text: str) -> int:
    return len(re.sub(r"\s+", "", text))


def validate_event_explanation(
    clean_input: dict[str, Any],
    output: dict[str, Any],
    *,
    min_chars: int = 80,
    max_chars: int = 120,
) -> ValidationResult:
    required = ("whatHappened", "why", "whatYouDid", "nextAction")
    if not isinstance(output, dict):
        return ValidationResult(False, "SCHEMA_ERROR", "Output is not a JSON object")
    for k in required:
        val = output.get(k)
        if not isinstance(val, str) or not val.strip():
            return ValidationResult(False, "SCHEMA_ERROR", f"Missing or empty field '{k}'")

    combined = "".join(output[k].strip() for k in required)
    char_count = _count_visible_chars(combined)
    if char_count < min_chars or char_count > max_chars:
        return ValidationResult(
            False,
            "LENGTH_OUT_OF_RANGE",
            f"Event explanation length {char_count} outside [{min_chars}, {max_chars}]",
            char_count=char_count,
        )

    # Numeric hallucination check across factual sections (whatHappened, why, whatYouDid)
    allowed_nums: set[float] = set()
    _collect_input_numbers(clean_input, allowed_nums)
    factual_text = output["whatHappened"] + " " + output["why"] + " " + output["whatYouDid"]
    bad_nums = _find_ungrounded_numbers(factual_text, allowed_nums)
    if bad_nums:
        return ValidationResult(
            False,
            "FABRICATED_NUMBER",
            f"Ungrounded numeric values in factual explanation: {bad_nums}",
            char_count=char_count,
        )

    # Unknown driver reaction check: when driverActionObserved is None/unknown, must explicitly acknowledge uncertainty
    observed = clean_input.get("driverActionObserved")
    if observed in (None, "", "unknown", "UNKNOWN"):
        did_text = output["whatYouDid"]
        if any(claim in did_text for claim in UNCONFIRMED_REACTION_CLAIMS):
            return ValidationResult(
                False,
                "UNCONFIRMED_REACTION",
                "Claimed unconfirmed driver reaction when driverActionObserved is unknown",
                char_count=char_count,
            )
        if not any(marker in did_text for marker in UNCERTAINTY_MARKERS):
            return ValidationResult(
                False,
                "UNCONFIRMED_REACTION",
                "Missing explicit uncertainty note in whatYouDid when driverActionObserved is unknown",
                char_count=char_count,
            )

    return ValidationResult(True, None, None, char_count=char_count)


def validate_weekly_summary(
    clean_input: dict[str, Any],
    output: dict[str, Any],
    *,
    max_chars: int = 150,
) -> ValidationResult:
    required = ("periodFacts", "comparisonToPrevious", "nextPeriodAction")
    if not isinstance(output, dict):
        return ValidationResult(False, "SCHEMA_ERROR", "Output is not a JSON object")
    for k in required:
        val = output.get(k)
        if not isinstance(val, str) or not val.strip():
            return ValidationResult(False, "SCHEMA_ERROR", f"Missing or empty field '{k}'")

    combined = "".join(output[k].strip() for k in required)
    char_count = _count_visible_chars(combined)
    if char_count > max_chars:
        return ValidationResult(
            False,
            "LENGTH_OUT_OF_RANGE",
            f"Weekly summary length {char_count} exceeds {max_chars}",
            char_count=char_count,
        )

    allowed_nums: set[float] = set()
    _collect_input_numbers(clean_input, allowed_nums)
    # Also allow simple difference between current & previous counts (e.g. "减少 2 次")
    cur = clean_input.get("currentStats") or {}
    prev = clean_input.get("previousStats") or {}
    for k in ("tripCount", "totalEvents", "relapseCount", "resolvedCount"):
        if isinstance(cur.get(k), (int, float)) and isinstance(prev.get(k), (int, float)):
            allowed_nums.add(abs(float(cur[k]) - float(prev[k])))

    factual_text = output["periodFacts"] + " " + output["comparisonToPrevious"]
    bad_nums = _find_ungrounded_numbers(factual_text, allowed_nums)
    if bad_nums:
        return ValidationResult(
            False,
            "FABRICATED_NUMBER",
            f"Ungrounded numeric values in weekly report summary: {bad_nums}",
            char_count=char_count,
        )

    return ValidationResult(True, None, None, char_count=char_count)
