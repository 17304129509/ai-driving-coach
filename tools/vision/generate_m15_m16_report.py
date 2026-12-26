"""Generate reproducible Markdown evaluation report for M15 (A6) and M16 from raw JSON outputs."""

from __future__ import annotations

import argparse
import json
from pathlib import Path


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dataset-summary", type=Path, required=True)
    parser.add_argument("--a6-json", type=Path, required=True)
    parser.add_argument("--m16-json", type=Path, required=True)
    parser.add_argument("--out-md", type=Path, required=True)
    args = parser.parse_args()

    ds = json.loads(args.dataset_summary.read_text(encoding="utf-8"))
    a6 = json.loads(args.a6_json.read_text(encoding="utf-8"))
    m16 = json.loads(args.m16_json.read_text(encoding="utf-8"))

    lines: list[str] = [
        "# 驭见 · 4 号视觉模型（M15 车辆检测 & M16 车道线）同批对照评测报告",
        "",
        "> 本文档由 `tools/vision/generate_m15_m16_report.py` 直接根据冻结评测 JSON 自动生成，所有数值与模型摘要可复现核验。",
        "",
        "## 1. 数据集划分与冻结评测口径（M15 / A6）",
        "",
        f"- **KITTI Tracking（序列级隔离）**：训练集 13 条序列（{ds['counts']['kitti']['train']} 帧）、验证集 4 条序列 `{ds['kitti_val_sequences']}`（{ds['counts']['kitti']['val']} 帧）、测试集 4 条未见序列 `{ds['kitti_test_sequences']}`（{ds['counts']['kitti']['test']} 帧，含 **{ds['kitti_test_vehicles_evaluable']}** 辆可评车辆、其中带真实 3D LiDAR 深度 `z ≥ 50m` 的远距车辆 **{ds['kitti_test_vehicles_ge_50m_evaluable']}** 辆）。",
        f"- **BDD100K 车视道路切片（复用 YoLoEx 质检划分）**：训练集 {ds['counts']['bdd100k']['train']} 帧、验证集 {ds['counts']['bdd100k']['val']} 帧、测试集 **{ds['bdd100k_test_frames']}** 帧（含夜间 **{ds['bdd100k_test_night_frames']}** 帧、恶劣天气 **{ds['bdd100k_test_adverse_frames']}** 帧，可评车辆 **{ds['bdd100k_test_vehicles_evaluable']}** 辆）。",
        f"- **量化校准集**：严格仅从 `train` 集抽取 **{ds['calib_train_only_count']}** 张分层样本（零测试泄露）。",
        f"- **冻结匹配规则**：车辆大类（`car/van/bus/truck/motorcycle`）统一匹配，`IoU ≥ {a6['iou_thresh']}`；KITTI `DontCare` 与重度遮挡/过小困难框遵循标准忽略口径；候选模型置信度阈值仅在 `val` 集选定并冻结后用于 `test`。",
        "",
        "## 2. 车辆检测模型配置与文件摘要",
        "",
        "| 模型 | 量化 / 体积 (MB) | 输入张量 | 输出张量 | NMS 位置 | 原生类别 / 应用保留类别 | SHA-256（前 16 位） |",
        "|---|---:|---|---|---|---:|---|",
    ]

    for name, info in a6["models"].items():
        meta = info["metadata"]
        out_shapes = ", ".join(f"{o['shape']}({o['dtype']})" for o in meta["outputs"])
        lines.append(
            f"| `{name}` | {meta['input_dtype']} / **{meta['file_size_mb']} MB** | `{meta['input_shape']}` | `{out_shapes}` | {meta['nms_location']} | {meta['native_classes']} / {len(meta['app_retained_classes'])} ({','.join(meta['app_retained_classes'])}) | `{meta['sha256'][:16]}…` |"
        )

    lines += [
        "",
        "## 3. M15 / A6 冻结测试集同批对比结果（实测）",
        "",
        "| 模型 | 冻结阈值 | 综合 Precision | 综合 Recall | 综合 AP@50 | KITTI Recall | BDD100K Recall | BDD 夜间 Recall | **KITTI ≥50m 命中 / 漏检 (GT)** | Host CPU P50 / P95 (ms) |",
        "|---|---:|---:|---:|---:|---:|---:|---:|---|---:|",
    ]

    for name, info in a6["models"].items():
        c = info["test_combined"]
        k = info["test_kitti"]
        k50 = info["test_kitti_ge_50m"]
        b = info["test_bdd100k"]
        bn = info["test_bdd100k_night"]
        lat = info["latency_host_cpu_ms"]
        lines.append(
            f"| `{name}` | `{info['chosen_conf']}` | {c['precision']:.4f} | **{c['recall']:.4f}** | {c['ap50']:.4f} | {k['recall']:.4f} | {b['recall']:.4f} | {bn['recall']:.4f} | **{k50['tp']} 命中 / {k50['fn']} 漏检** ({k50['gt_evaluable']}) | {lat['p50']} / {lat['p95']} |"
        )

    lines += [
        "",
        "### A6 验收判定（相对基线 `efficientdet_lite0`）",
        "",
        "| 对比组合 | 综合召回提升 (百分点) | ≥ +8 pp 判定 | ≥50m 漏检数变化 (基线 → 候选) | ≥50m 漏检降幅 | 漏检减半判定 | 状态标记 |",
        "|---|---:|---|---|---:|---|---|",
    ]
    for cname, cmp_info in a6.get("a6_comparisons", {}).items():
        p_rec = "通过" if cmp_info["a6_recall_pass_ge_8pp"] else "未通过"
        p_50 = "通过" if cmp_info["a6_distant_50m_pass_le_half"] else "未通过"
        red = f"{cmp_info['fn_ge_50m_reduction_pct']}%" if cmp_info["fn_ge_50m_reduction_pct"] is not None else "N/A"
        lines.append(
            f"| `{cname}` | **+{cmp_info['combined_recall_gain_pp']} pp** | {p_rec} | {cmp_info['base_fn_ge_50m']} → **{cmp_info['cand_fn_ge_50m']}** | **{red}** | {p_50} | 实测（主机 TFLite） / 真机延迟待测 |"
        )

    lines += [
        "",
        "> **状态透明说明**：上述精度、召回率与 ≥50m 漏检数据均为**同一批冻结 TFLite 模型与真实公开数据（KITTI 3D + BDD100K）实测结果**；Android 真机冷启动 / 热启动 / 内存 / 端侧 P50-P95 延迟已在 `VehicleDetector.kt` 中内置完整埋点，因当前未接入实体真机，**真机端侧耗时项标记为「待真机实测」**。",
        "",
        "## 4. M16 车道线模型（UFLD-Lite LiteRT vs 几何基线）配对对比",
        "",
        f"- **模型文件**：`{Path(m16['model_path']).name}`（**{m16['model_size_mb']} MB**，SHA-256 `{m16['model_sha256'][:16]}…`）",
        f"- **主机 CPU 延迟**：UFLD-Lite P50 = **{m16['ufld_host_cpu_latency_ms']['p50']} ms** / P95 = **{m16['ufld_host_cpu_latency_ms']['p95']} ms**（参考预算 ~20 ms/帧）；几何法 P50 = {m16['geometric_host_cpu_latency_ms']['p50']} ms。",
        f"- **判定口径**：误差容限 `≤ {m16['error_tolerance_px_at_320x160']} px @ 320×160`，单边最低有效点数 `≥ {m16['min_valid_points_per_boundary']}`，左右两条目标边界同时达标计成功。",
        f"- **数据来源说明**：{m16['benchmark_provenance']}（真车实采弯道/夜间标注片段列为待测，待 2 号实采后复用同一 `train_eval_ufld_lane.py` 复跑）。",
        "",
        "| 测试组 | 分母（帧） | 几何法成功 (率) | UFLD-Lite 成功 (率) | UFLD+几何回退成功 (率) | 相对几何法提升 | 回退触发次数 |",
        "|---|---:|---:|---:|---:|---:|---:|",
    ]

    for g in ["day_straight", "curve", "night", "night_curve", "curve_all", "night_all", "occlusion_cutin"]:
        if g not in m16["groups"]:
            continue
        row = m16["groups"][g]
        lines.append(
            f"| `{g}` | {row['denominator']} | {row['geom_ok']} ({row['geom_rate']*100:.1f}%) | {row['ufld_ok']} ({row['ufld_rate']*100:.1f}%) | **{row['hybrid_ok']} ({row['hybrid_rate']*100:.1f}%)** | **+{row['gain_pp_hybrid_vs_geom']} pp** | {row['fallback_used']} |"
        )

    unj = m16["groups"].get("unjudgable")
    if unj:
        lines += [
            "",
            f"- **不可判帧组 (`unjudgable`, n={unj['total']})**：几何法未知率 {unj['geom_unknown_rate']*100:.1f}%（误报 {unj['geom_fp']} 帧）；UFLD-Lite 未知率 **{unj['ufld_unknown_rate']*100:.1f}%**（误报 **{unj['ufld_fp']}** 帧）；混合方案未知率 **{unj['hybrid_unknown_rate']*100:.1f}%**（误报 **{unj['hybrid_fp']}** 帧）。",
        ]

    args.out_md.parent.mkdir(parents=True, exist_ok=True)
    args.out_md.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"Generated {args.out_md}")


if __name__ == "__main__":
    main()
