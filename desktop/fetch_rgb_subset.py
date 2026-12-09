"""Fetch a reproducible subset of unmodified KITTI RGB frames using HTTP ranges."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import io
import json
from pathlib import Path
import re
import struct
import time
from urllib.request import Request, urlopen
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile
import zlib

from kitti_data import IMAGES_URL, SPLIT_SEED, sequence_split

PREFIX = re.compile(r"training/image_02/(\d{4})/(\d{6})\.png")
ARCHIVE_SIZE = 15813146295


def fetch(start, end):
    for attempt in range(5):
        try:
            request = Request(f"{IMAGES_URL}?range={start}-{end}", headers={"Range": f"bytes={start}-{end}"})
            with urlopen(request, timeout=30) as response:
                expected = f"bytes {start}-{end}/{ARCHIVE_SIZE}"
                if response.status != 206 or response.headers.get("Content-Range") != expected:
                    raise ValueError("The source did not return the requested archive region.")
                data = response.read()
            if len(data) != end - start + 1:
                raise ValueError("Partial data")
            return data
        except (OSError, ValueError):
            if attempt == 4:
                raise
            time.sleep(attempt + 1)


class RemoteArchive(io.RawIOBase):
    def __init__(self):
        self.pos = 0

    def seekable(self):
        return True

    def tell(self):
        return self.pos

    def seek(self, offset, whence=0):
        base = (0, self.pos, ARCHIVE_SIZE)[whence]
        self.pos = base + offset
        if self.pos < 0:
            raise OSError("Invalid archive offset")
        return self.pos

    def read(self, amount=-1):
        finish = ARCHIVE_SIZE if amount == -1 else min(self.pos + amount, ARCHIVE_SIZE)
        if finish <= self.pos:
            return b""
        data = fetch(self.pos, finish - 1)
        self.pos = finish
        return data


def load_frame(data_path, sequence, frame, entry):
    dst = data_path / "rgb" / sequence / f"{frame:06}.png"
    dst.parent.mkdir(parents=True, exist_ok=True)
    if dst.exists():
        data = dst.read_bytes()
        if len(data) == entry.file_size and zlib.crc32(data) == entry.CRC:
            return dst
    start = entry.header_offset
    chunk = fetch(start, min(ARCHIVE_SIZE - 1, start + entry.compress_size + 1024))
    mark, _, _, method, _, _, _, _, _, nname, nextra = struct.unpack_from("<4s5H3I2H", chunk)
    if mark != b"PK\x03\x04" or method != entry.compress_type:
        raise ValueError("Invalid local archive header")
    start_at = 30 + nname + nextra
    packed = chunk[start_at:start_at + entry.compress_size]
    if method == ZIP_DEFLATED:
        data = zlib.decompress(packed, -15)
    elif method == ZIP_STORED:
        data = packed
    else:
        raise ValueError("Unknown compression method")
    if len(data) != entry.file_size or zlib.crc32(data) != entry.CRC:
        raise ValueError(f"Bad file CRC: {entry.filename}")
    temp = dst.with_suffix(".part")
    temp.write_bytes(data)
    temp.replace(dst)
    return dst


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--data", required=True, type=Path)
    parser.add_argument("--train-per-sequence", default=12, type=int)
    parser.add_argument("--holdout-per-sequence", default=10, type=int)
    parser.add_argument("--workers", default=10, type=int)
    ns = parser.parse_args()
    archive = RemoteArchive()
    with ZipFile(archive) as zf:
        sequences = {}
        for entry in zf.infolist():
            match = PREFIX.fullmatch(entry.filename)
            if match:
                seq, frame = match.groups()
                sequences.setdefault(seq, []).append((int(frame), entry))
    jobs = []
    for split, groups in sequence_split().items():
        desired = ns.train_per_sequence if split == "train" else ns.holdout_per_sequence
        for sequence in groups:
            entries = sorted(sequences[sequence], key=lambda e: e[0])
            for idx in range(min(desired, len(entries))):
                frame, entry = entries[int((idx + .5) * len(entries) / min(desired, len(entries)))]
                jobs.append((split, sequence, frame, entry))
    print(f"Selected {len(jobs)} frames, compressed bytes {sum(j[3].compress_size for j in jobs)}.", flush=True)
    manifest = []
    with ThreadPoolExecutor(ns.workers) as pool:
        futures = [pool.submit(load_frame, ns.data, seq, frame, entry) for _, seq, frame, entry in jobs]
        for i, ((split, sequence, frame, entry), future) in enumerate(zip(jobs, futures), 1):
            path = future.result()
            manifest.append({"split": split, "sequence": sequence, "frame": frame, "official_member": entry.filename,
                             "sha256": hashlib.sha256(path.read_bytes()).hexdigest()})
            if i % 20 == 0:
                print(f"Fetched/verified {i}/{len(jobs)} frames.", flush=True)
    (ns.data / "rgb-manifest.json").write_text(json.dumps({"url": IMAGES_URL, "seed": SPLIT_SEED, "frames": manifest},
                                                        indent=2), encoding="utf-8")
    print(f"Verified {len(jobs)} frames.", flush=True)


if __name__ == "__main__":
    main()
