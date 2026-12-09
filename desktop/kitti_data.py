"""Read KITTI Tracking annotations and calibration without moving raw archives."""
from pathlib import Path
from random import Random
from zipfile import ZipFile

LABELS_URL = "https://s3.eu-central-1.amazonaws.com/avg-kitti/data_tracking_label_2.zip"
CALIB_URL = "https://s3.eu-central-1.amazonaws.com/avg-kitti/data_tracking_calib.zip"
IMAGES_URL = "https://s3.eu-central-1.amazonaws.com/avg-kitti/data_tracking_image_2.zip"
SPLIT_SEED = 2317


def sequence_split():
    sequences = [f"{i:04d}" for i in range(21)]
    Random(SPLIT_SEED).shuffle(sequences)
    return {"train": sorted(sequences[:13]), "validation": sorted(sequences[13:17]), "test": sorted(sequences[17:])}


def read_annotations(path: Path):
    with ZipFile(path / "labels.zip") as archive:
        return {
            sequence: [
                line.split() for line in archive.read(f"training/label_02/{sequence}.txt").decode().splitlines()
                if line.strip()
            ]
            for sequences in sequence_split().values() for sequence in sequences
        }


def read_calibration(path: Path):
    with ZipFile(path / "calib.zip") as archive:
        calibrations = {}
        for sequences in sequence_split().values():
            for seq in sequences:
                content = archive.read(f"training/calib/{seq}.txt").decode()
                values = next(line.split()[1:] for line in content.splitlines() if line.startswith("P2:"))
                p = list(map(float, values))
                calibrations[seq] = (p[0], p[5], p[2], p[6])
        return calibrations
