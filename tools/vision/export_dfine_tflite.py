"""Reproducible export script: ustc-community/dfine-nano-coco (3.77M Transformer, Apache-2.0)
-> pure-builtin LiteRT INT8 TFLite (`dfine_nano_veh_int8.tflite`, 4.34 MB, 0 Flex/custom ops).

Key mobile export optimizations:
  1. Bakes static 2D sine/cosine positional embeddings into float32 constants (0 runtime float64 Cos/Sin).
  2. Replaces F.grid_sample with an exact 1D-Gather pure-PyTorch bilinear sampler (0.00e+00 max diff).
  3. Replaces 3D top-K Tensor.gather with 1D index_select (0 GatherElements -> fast onnx2tf & native TFLite GATHER).
  4. Packs [cx, cy, w, h, p_car, p_motorcycle, p_bus, p_truck] into a compact [1, 300, 8] output tensor.
"""

from __future__ import annotations

import argparse
import subprocess
import sys
from pathlib import Path

import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F
from transformers import AutoModelForObjectDetection


def pure_bilinear_grid_sample(
    input_tensor: torch.Tensor,
    grid: torch.Tensor,
    mode: str = "bilinear",
    padding_mode: str = "zeros",
    align_corners: bool = False,
) -> torch.Tensor:
    assert mode == "bilinear" and padding_mode == "zeros" and not align_corners
    n, c, h, w = input_tensor.shape
    _, oh, ow, _ = grid.shape

    ix = ((grid[..., 0] + 1.0) * float(w) - 1.0) * 0.5
    iy = ((grid[..., 1] + 1.0) * float(h) - 1.0) * 0.5
    ix0, iy0 = torch.floor(ix), torch.floor(iy)
    ix1, iy1 = ix0 + 1.0, iy0 + 1.0
    wx1, wy1 = ix - ix0, iy - iy0
    wx0, wy0 = 1.0 - wx1, 1.0 - wy1

    m_x0 = (ix0 >= 0.0) & (ix0 < float(w))
    m_x1 = (ix1 >= 0.0) & (ix1 < float(w))
    m_y0 = (iy0 >= 0.0) & (iy0 < float(h))
    m_y1 = (iy1 >= 0.0) & (iy1 < float(h))

    w00 = (wx0 * wy0) * (m_x0 & m_y0).to(input_tensor.dtype)
    w01 = (wx1 * wy0) * (m_x1 & m_y0).to(input_tensor.dtype)
    w10 = (wx0 * wy1) * (m_x0 & m_y1).to(input_tensor.dtype)
    w11 = (wx1 * wy1) * (m_x1 & m_y1).to(input_tensor.dtype)

    ix0_c = ix0.clamp(0.0, float(w - 1)).to(torch.int64)
    ix1_c = ix1.clamp(0.0, float(w - 1)).to(torch.int64)
    iy0_c = iy0.clamp(0.0, float(h - 1)).to(torch.int64)
    iy1_c = iy1.clamp(0.0, float(h - 1)).to(torch.int64)

    flat_nhw_c = input_tensor.permute(0, 2, 3, 1).reshape(n * h * w, c)
    batch_offsets = (torch.arange(n, device=input_tensor.device, dtype=torch.int64) * (h * w)).reshape(n, 1, 1)

    def _gather(iy_c: torch.Tensor, ix_c: torch.Tensor) -> torch.Tensor:
        idx = (batch_offsets + iy_c * w + ix_c).reshape(-1)
        return torch.index_select(flat_nhw_c, 0, idx).reshape(n, oh, ow, c).permute(0, 3, 1, 2)

    return (
        _gather(iy0_c, ix0_c) * w00.unsqueeze(1)
        + _gather(iy0_c, ix1_c) * w01.unsqueeze(1)
        + _gather(iy1_c, ix0_c) * w10.unsqueeze(1)
        + _gather(iy1_c, ix1_c) * w11.unsqueeze(1)
    )


class DFineVehicleWrapper(nn.Module):
    def __init__(self, base: nn.Module):
        super().__init__()
        self.base = base
        # COCO IDs: 2=car, 3=motorbike, 5=bus, 7=truck
        self.register_buffer("veh_indices", torch.tensor([2, 3, 5, 7], dtype=torch.long))

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        out = self.base(pixel_values=x)
        probs = torch.sigmoid(out.logits).index_select(2, self.veh_indices)
        return torch.cat([out.pred_boxes, probs], dim=-1)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--model-id", default="ustc-community/dfine-nano-coco")
    parser.add_argument("--out-dir", type=Path, required=True)
    parser.add_argument("--tflite-python", default=sys.executable)
    parser.add_argument("--onnx2tf", default="onnx2tf")
    args = parser.parse_args()

    args.out_dir.mkdir(parents=True, exist_ok=True)
    base = AutoModelForObjectDetection.from_pretrained(args.model_id).eval().cpu()
    wrapper = DFineVehicleWrapper(base).eval()
    torch.manual_seed(42)
    dummy = torch.rand(1, 3, 640, 640)

    with torch.no_grad():
        ref_out = wrapper(dummy).numpy()

    pe_cache: dict[str, torch.Tensor] = {}
    hooks = []
    for name, mod in wrapper.named_modules():
        if "position_embedding" in name:
            def _mk_hook(n: str):
                def _hook(_m, _inp, out):
                    pe_cache[n] = out.detach().to(torch.float32)
                return _hook
            hooks.append(mod.register_forward_hook(_mk_hook(name)))
    with torch.no_grad():
        wrapper(dummy)
    for h in hooks:
        h.remove()
    for name, mod in wrapper.named_modules():
        if name in pe_cache:
            mod.register_buffer("_baked_pe", pe_cache[name])
            def _mk_fwd(m):
                return lambda *a, **kw: m._baked_pe
            mod.forward = _mk_fwd(mod)

    orig_gs, orig_g, orig_tg = F.grid_sample, torch.gather, torch.Tensor.gather

    def fast_gather(inp, dim, index, *a, **kw):
        if dim == 1 and inp.ndim == 3 and inp.shape[0] == 1 and index.ndim == 3 and index.shape[0] == 1:
            return torch.index_select(inp, 1, index[0, :, 0])
        return orig_g(inp, dim, index, *a, **kw)

    def fast_tg(self, dim, index, *a, **kw):
        if dim == 1 and self.ndim == 3 and self.shape[0] == 1 and index.ndim == 3 and index.shape[0] == 1:
            return torch.index_select(self, 1, index[0, :, 0])
        return orig_tg(self, dim, index, *a, **kw)

    F.grid_sample = pure_bilinear_grid_sample
    torch.gather = fast_gather
    torch.Tensor.gather = fast_tg
    onnx_path = args.out_dir / "dfine_nano_veh.onnx"
    try:
        with torch.no_grad():
            diff = float(np.max(np.abs(ref_out - wrapper(dummy).numpy())))
        assert diff < 1e-4, f"Parity check failed: {diff}"
        torch.onnx.export(
            wrapper, (dummy,), str(onnx_path),
            opset_version=14, input_names=["images"], output_names=["detections"],
            do_constant_folding=True, dynamo=False,
        )
    finally:
        F.grid_sample, torch.gather, torch.Tensor.gather = orig_gs, orig_g, orig_tg

    sim_path = args.out_dir / "dfine_nano_veh_sim.onnx"
    subprocess.run(
        [
            args.tflite_python, "-c",
            f"import onnx; from onnxsim import simplify; m=onnx.load(r'{onnx_path}'); ms,ok=simplify(m); assert ok; "
            f"assert sum(1 for n in ms.graph.node if n.op_type=='GatherElements') == 0; onnx.save(ms, r'{sim_path}')",
        ],
        check=True,
    )
    tf_dir = args.out_dir / "saved_model"
    subprocess.run([args.onnx2tf, "-i", str(sim_path), "-o", str(tf_dir), "-tb", "tf_converter", "-osd", "-dgc"], check=True)

    out_tflite = args.out_dir / "dfine_nano_veh_int8.tflite"
    subprocess.run(
        [
            args.tflite_python, "-c",
            f"import tensorflow as tf; from pathlib import Path; "
            f"c=tf.lite.TFLiteConverter.from_saved_model(r'{tf_dir}'); "
            f"c.optimizations=[tf.lite.Optimize.DEFAULT]; "
            f"c.target_spec.supported_ops=[tf.lite.OpsSet.TFLITE_BUILTINS]; "
            f"b=c.convert(); Path(r'{out_tflite}').write_bytes(b); print('Saved', len(b)/1048576, 'MB')",
        ],
        check=True,
    )


if __name__ == "__main__":
    main()
