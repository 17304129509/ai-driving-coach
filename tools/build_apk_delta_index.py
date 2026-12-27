#!/usr/bin/env python3
"""
Generate a compact binary span index (`<apk>.delta.json`) for an Android APK.

Each span records the exact byte offset, byte length, and 128-bit SHA-256 prefix
of an entry's raw payload inside the signed APK (reading Local File Header lengths
so zipalign padding is accounted for byte-accurately).

Clients scan their installed base.apk with the identical ZIP Central Directory +
Local File Header logic, reuse matching byte spans locally, and fetch only the
missing/changed byte ranges from GitHub Releases via HTTP Range requests,
reconstructing a bit-for-bit identical APK whose v1/v2/v3 signatures and full
SHA-256 remain 100% valid.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import struct
import sys
import zipfile


LFH_SIGNATURE = 0x04034B50


def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while True:
            chunk = f.read(1024 * 1024)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def build_delta_index(apk_path: str, min_span_bytes: int = 1024) -> dict:
    apk_size = os.path.getsize(apk_path)
    apk_sha256 = sha256_file(apk_path)
    raw_spans: list[tuple[int, int, str]] = []

    with open(apk_path, "rb") as f:
        with zipfile.ZipFile(f, "r") as zf:
            for info in zf.infolist():
                comp_size = int(info.compress_size)
                if comp_size < min_span_bytes:
                    continue
                f.seek(info.header_offset)
                lfh = f.read(30)
                if len(lfh) < 30:
                    continue
                sig, _, _, _, _, _, _, _, _, fn_len, ex_len = struct.unpack("<IHHHHHIIIHH", lfh)
                if sig != LFH_SIGNATURE:
                    raise ValueError(
                        f"Invalid Local File Header signature at offset {info.header_offset} for {info.filename}"
                    )
                data_start = info.header_offset + 30 + fn_len + ex_len
                if data_start < 0 or data_start + comp_size > apk_size:
                    continue
                f.seek(data_start)
                remaining = comp_size
                h = hashlib.sha256()
                while remaining > 0:
                    buf = f.read(min(remaining, 256 * 1024))
                    if not buf:
                        break
                    h.update(buf)
                    remaining -= len(buf)
                if remaining != 0:
                    continue
                raw_spans.append((data_start, comp_size, h.hexdigest()[:32]))

    raw_spans.sort(key=lambda item: item[0])
    spans: list[dict] = []
    last_end = 0
    for offset, length, digest in raw_spans:
        if offset < last_end:
            continue
        spans.append({"o": offset, "l": length, "h": digest})
        last_end = offset + length

    return {
        "schemaVersion": 1,
        "apkName": os.path.basename(apk_path),
        "apkSize": apk_size,
        "apkSha256": apk_sha256,
        "minSpanBytes": min_span_bytes,
        "spans": spans,
    }


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description="Build APK binary delta span index JSON.")
    parser.add_argument("apk_path", help="Path to signed APK file")
    parser.add_argument(
        "output_path",
        nargs="?",
        default=None,
        help="Output JSON path (defaults to <apk_path>.delta.json)",
    )
    parser.add_argument(
        "--min-span-bytes",
        type=int,
        default=1024,
        help="Minimum raw entry payload size in bytes to index (default: 1024)",
    )
    args = parser.parse_args(argv)

    out_path = args.output_path or f"{args.apk_path}.delta.json"
    index = build_delta_index(args.apk_path, min_span_bytes=args.min_span_bytes)
    with open(out_path, "w", encoding="utf-8", newline="\n") as out:
        json.dump(index, out, separators=(",", ":"), ensure_ascii=True)
        out.write("\n")

    indexed_bytes = sum(s["l"] for s in index["spans"])
    print(
        f"Built {out_path}: {len(index['spans'])} spans covering "
        f"{indexed_bytes / 1e6:.2f} / {index['apkSize'] / 1e6:.2f} MB "
        f"({indexed_bytes / max(index['apkSize'], 1) * 100:.1f}%), "
        f"index={os.path.getsize(out_path) / 1024:.1f} KB"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
