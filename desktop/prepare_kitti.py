"""Download the manifest frames and matching calibration into a local folder."""
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
from pathlib import Path
import sys
from urllib.request import urlretrieve
from zipfile import ZipFile

from fetch_rgb_subset import RemoteArchive, load_frame

HERE = Path(__file__).resolve().parent
CALIB = "https://s3.eu-central-1.amazonaws.com/avg-kitti/data_tracking_calib.zip"
target = Path(sys.argv[1]) if len(sys.argv) > 1 else HERE/"kitti-sample"
target.mkdir(parents=True, exist_ok=True)
manifest = (HERE/"clips-manifest.json").read_bytes()
rows = json.loads(manifest)["frames"]
calib = target/"calib.zip"
if not calib.exists():
    temporary = calib.with_suffix(".tmp")
    urlretrieve(CALIB, temporary)
    with ZipFile(temporary) as z:
        assert z.testzip() is None
    temporary.replace(calib)
with ZipFile(RemoteArchive()) as z:
    jobs = [(row, z.getinfo(row["official_member"])) for row in rows]

def acquire(job):
    row, entry = job
    image = load_frame(target,row["sequence"],row["frame"],entry)
    if hashlib.sha256(image.read_bytes()).hexdigest() != row["sha256"]:
        raise ValueError(f"Image does not match published sample manifest: {row['official_member']}")
    return image

with ThreadPoolExecutor(max_workers=10) as pool:
    for index, _ in enumerate(pool.map(acquire,jobs), 1):
        if index % 24 == 0:
            print(f"{index}/{len(jobs)} frames")
(target/"clips-manifest.json").write_bytes(manifest)
print(target.resolve())
