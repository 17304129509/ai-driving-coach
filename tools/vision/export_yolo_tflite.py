"""Export trained YOLO11n / YOLO26n PyTorch checkpoints to TFLite INT8 (train-only calibration).

Two-stage deterministic pipeline:
  Stage 1 (`--stage onnx`): Uses Ultralytics/PyTorch to export static ONNX (`opset=12`, simplified).
  Stage 2 (`--stage tflite`): Uses `onnx2tf` + TensorFlow to convert ONNX to full-integer/dynamic
  TFLite INT8 using a train-only LetterBoxed calibration tensor (`calib_train_only.txt`).
"""

from __future__ import annotations

import argparse
import hashlib
import json
import shutil
import subprocess
import sys
from pathlib import Path

import cv2
import numpy as np


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def letterbox_rgb(rgb: np.ndarray, size: int) -> np.ndarray:
    h, w = rgb.shape[:2]
    scale = min(size / w, size / h)
    nw, nh = int(round(w * scale)), int(round(h * scale))
    resized = cv2.resize(rgb, (nw, nh), interpolation=cv2.INTER_LINEAR)
    px = (size - nw) / 2.0
    py = (size - nh) / 2.0
    top, bottom = int(round(py - 0.1)), int(round(py + 0.1))
    left, right = int(round(px - 0.1)), int(round(px + 0.1))
    out = cv2.copyMakeBorder(resized, top, bottom, left, right, cv2.BORDER_CONSTANT, value=(114, 114, 114))
    if out.shape[0] != size or out.shape[1] != size:
        out = cv2.resize(out, (size, size), interpolation=cv2.INTER_LINEAR)
    return out


def stage_onnx(weights: Path, out_onnx: Path, imgsz: int) -> None:
    import onnx
    from onnx import helper, numpy_helper
    from ultralytics import YOLO

    yolo = YOLO(str(weights))
    exported = Path(
        yolo.export(
            format="onnx",
            imgsz=imgsz,
            opset=12,
            dynamic=False,
            simplify=True,
        )
    )

    # Append a single Mul node to normalize box coords by 1/imgsz while leaving scores/class_ids untouched.
    # This prevents [0, imgsz] box values from crushing [0, 1] class scores during INT8 activation quantization.
    model = onnx.load(str(exported))
    out_vi = model.graph.output[0]
    dims = [d.dim_value for d in out_vi.type.tensor_type.shape.dim]
    orig_out_name = out_vi.name
    if len(dims) == 3 and dims[1] >= 5 and dims[2] != 6:
        # YOLO11 layout: [1, 4+nc, N]
        scale = np.ones((1, dims[1], 1), dtype=np.float32)
        scale[0, :4, 0] = 1.0 / float(imgsz)
        need_norm = True
    elif len(dims) == 3 and dims[2] == 6:
        # YOLO26 end-to-end layout: [1, 300, 6] => [x1, y1, x2, y2, score, cls]
        scale = np.ones((1, 1, 6), dtype=np.float32)
        scale[0, 0, :4] = 1.0 / float(imgsz)
        need_norm = True
    else:
        need_norm = False

    if need_norm:
        raw_name = orig_out_name + "_px"
        for node in model.graph.node:
            for idx, o in enumerate(node.output):
                if o == orig_out_name:
                    node.output[idx] = raw_name
        scale_init = numpy_helper.from_array(scale, name="yujian_box_norm_scale")
        model.graph.initializer.append(scale_init)
        mul_node = helper.make_node(
            "Mul",
            inputs=[raw_name, "yujian_box_norm_scale"],
            outputs=[orig_out_name],
            name="yujian_box_norm_mul",
        )
        model.graph.node.append(mul_node)
        onnx.checker.check_model(model)
        print(f"Appended box-normalization Mul (1/{imgsz}) for output shape {dims}")

    out_onnx.parent.mkdir(parents=True, exist_ok=True)
    onnx.save(model, str(out_onnx))
    print(f"Exported ONNX: {out_onnx} ({out_onnx.stat().st_size / 1e6:.2f} MB)")


def build_calib_npy(calib_list: Path, out_npy: Path, imgsz: int, max_samples: int) -> Path:
    paths = [Path(line.strip()) for line in calib_list.read_text(encoding="utf-8").splitlines() if line.strip()]
    imgs = []
    for p in paths[:max_samples]:
        bgr = cv2.imread(str(p))
        if bgr is None:
            continue
        rgb = cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB)
        lb = letterbox_rgb(rgb, imgsz)
        imgs.append(lb.astype(np.float32) / 255.0)
    arr = np.stack(imgs, axis=0)  # [N, H, W, 3] NHWC float32 in [0, 1]
    out_npy.parent.mkdir(parents=True, exist_ok=True)
    np.save(out_npy, arr)
    print(f"Built train-only calibration array: {out_npy} shape={arr.shape} dtype={arr.dtype}")
    return out_npy


def stage_tflite(onnx_path: Path, calib_list: Path, out_dir: Path, imgsz: int, calib_samples: int) -> None:
    import onnx
    import tensorflow as tf

    out_dir.mkdir(parents=True, exist_ok=True)
    calib_npy = build_calib_npy(calib_list, out_dir / f"calib_{imgsz}.npy", imgsz, calib_samples)

    # Read exact input name from ONNX graph
    m = onnx.load(str(onnx_path))
    input_name = m.graph.input[0].name
    print(f"ONNX input name: {input_name}")

    tf_work_dir = out_dir / f"{onnx_path.stem}_tf"
    if tf_work_dir.exists():
        shutil.rmtree(tf_work_dir)

    # Run onnx2tf with SavedModel + integer quantized TFLite (float32 fallback I/O or int8 I/O)
    onnx2tf_exe = Path(sys.executable).parent / "onnx2tf.exe"
    cmd = [
        str(onnx2tf_exe) if onnx2tf_exe.exists() else "onnx2tf",
        "-i",
        str(onnx_path),
        "-o",
        str(tf_work_dir),
        "-tb",
        "tf_converter",
        "-oiqt",
        "-qt",
        "per-channel",
        "-cind",
        input_name,
        str(calib_npy),
        "[[[[0.0,0.0,0.0]]]]",
        "[[[[1.0,1.0,1.0]]]]",
        "-nuo",
    ]
    print("Running:", " ".join(cmd), flush=True)
    subprocess.run(cmd, check=True)

    # Inspect exported tflite files
    tflites = sorted(tf_work_dir.glob("*.tflite"))
    summary = []
    for tf_file in tflites:
        interp = tf.lite.Interpreter(model_path=str(tf_file))
        interp.allocate_tensors()
        in_d = interp.get_input_details()[0]
        out_ds = interp.get_output_details()
        summary.append(
            {
                "file": tf_file.name,
                "path": str(tf_file),
                "size_mb": round(tf_file.stat().st_size / (1024 * 1024), 3),
                "sha256": sha256_file(tf_file),
                "input_shape": [int(x) for x in in_d["shape"]],
                "input_dtype": in_d["dtype"].__name__,
                "outputs": [
                    {
                        "shape": [int(x) for x in d["shape"]],
                        "dtype": d["dtype"].__name__,
                        "quant": [float(d["quantization"][0]), int(d["quantization"][1])],
                    }
                    for d in out_ds
                ],
            }
        )
    (out_dir / f"{onnx_path.stem}_export_summary.json").write_text(
        json.dumps(summary, indent=2, ensure_ascii=False), encoding="utf-8"
    )
    print(json.dumps(summary, indent=2, ensure_ascii=False))


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stage", choices=["onnx", "tflite"], required=True)
    parser.add_argument("--weights", type=Path)
    parser.add_argument("--onnx", type=Path, required=True)
    parser.add_argument("--calib-list", type=Path)
    parser.add_argument("--out-dir", type=Path)
    parser.add_argument("--imgsz", type=int, default=640)
    parser.add_argument("--calib-samples", type=int, default=128)
    args = parser.parse_args()

    if args.stage == "onnx":
        assert args.weights is not None
        stage_onnx(args.weights, args.onnx, args.imgsz)
    else:
        assert args.calib_list is not None and args.out_dir is not None
        stage_tflite(args.onnx, args.calib_list, args.out_dir, args.imgsz, args.calib_samples)


if __name__ == "__main__":
    main()
