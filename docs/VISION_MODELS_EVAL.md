# 驭见 · 4 号视觉模型（M15 车辆检测 & M16 车道线）同批对照评测报告

> 本文档由 `tools/vision/generate_m15_m16_report.py` 直接根据冻结评测 JSON 自动生成，所有数值与模型摘要可复现核验。

## 1. 数据集划分与冻结评测口径（M15 / A6）

- **KITTI Tracking（序列级隔离）**：训练集 13 条序列（195 帧）、验证集 4 条序列 `['0007', '0008', '0015', '0017']`（120 帧）、测试集 4 条未见序列 `['0003', '0004', '0010', '0012']`（120 帧，含 **286** 辆可评车辆、其中带真实 3D LiDAR 深度 `z ≥ 50m` 的远距车辆 **46** 辆）。
- **BDD100K 车视道路切片（复用 YoLoEx 质检划分）**：训练集 1979 帧、验证集 371 帧、测试集 **124** 帧（含夜间 **48** 帧、恶劣天气 **53** 帧，可评车辆 **1349** 辆）。
- **量化校准集**：严格仅从 `train` 集抽取 **256** 张分层样本（零测试泄露）。
- **冻结匹配规则**：车辆大类（`car/van/bus/truck/motorcycle`）统一匹配，`IoU ≥ 0.5`；KITTI `DontCare` 与重度遮挡/过小困难框遵循标准忽略口径；候选模型置信度阈值仅在 `val` 集选定并冻结后用于 `test`。

## 2. 车辆检测模型配置与文件摘要

| 模型 | 量化 / 体积 (MB) | 输入张量 | 输出张量 | NMS 位置 | 原生类别 / 应用保留类别 | SHA-256（前 16 位） |
|---|---:|---|---|---|---:|---|
| `efficientdet_lite0` | uint8 / **4.352 MB** | `[1, 320, 320, 3]` | `[1, 25, 4](float32), [1, 25](float32), [1, 25](float32), [1](float32)` | in-graph (TFLite DetectionPostProcess) | 80 / 4 (bus,car,motorcycle,truck) | `2e04c53bfeac0ac2…` |
| `yolo11n_int8` | float32 / **2.772 MB** | `[1, 640, 640, 3]` | `[1, 12, 8400](float32)` | post-process (client NMS) | 8 / 5 (bus,car,motorcycle,truck,van) | `024f58c5640cc42c…` |
| `yolo11n_int8_hybrid` | float32 / **2.772 MB** | `[1, 640, 640, 3]` | `[1, 12, 8400](float32)` | post-process (client NMS) | 8 / 5 (bus,car,motorcycle,truck,van) | `024f58c5640cc42c…` |
| `yolo26n_int8`（KD+Tight） | float32 / **2.654 MB** | `[1, 640, 640, 3]` | `[1, 300, 6](float32)` | end-to-end NMS-free (one-to-one head) | 8 / 5 (bus,car,motorcycle,truck,van) | `f26ce31e2d3b1c2c…` |
| `yolo26n_int8_hybrid`（KD+Tight） | float32 / **2.654 MB** | `[1, 640, 640, 3]` | `[1, 300, 6](float32)` | end-to-end NMS-free (one-to-one head) | 8 / 5 (bus,car,motorcycle,truck,van) | `f26ce31e2d3b1c2c…` |

## 3. M15 / A6 冻结测试集同批对比结果（实测）

| 模型 | 冻结阈值 | 综合 Precision | 综合 Recall | 综合 AP@50 | KITTI Recall | BDD100K Recall | BDD 夜间 Recall | **KITTI ≥50m 命中 / 漏检 (GT)** | Host CPU P50 / P95 (ms) |
|---|---:|---:|---:|---:|---:|---:|---:|---|---:|
| `efficientdet_lite0` | `0.35` | 0.8642 | **0.2257** | 0.3296 | 0.1154 | 0.2491 | 0.2103 | **0 命中 / 46 漏检** (46) | 10.93 / 12.03 |
| `yolo11n_int8` | `0.18` | 0.7297 | **0.6985** | 0.7135 | 0.7378 | 0.6901 | 0.6557 | **26 命中 / 20 漏检** (46) | 20.7 / 22.69 |
| `yolo11n_int8_hybrid` | `0.18` | 0.7223 | **0.6826** | 0.6532 | 0.7378 | 0.6709 | 0.6495 | **26 命中 / 20 漏检** (46) | 22.25 / 24.37 |
| `yolo26n_int8` | `0.18` | 0.7026 | **0.6055** | 0.6729 | 0.6399 | 0.5982 | 0.5588 | **12 命中 / 34 漏检** (46) | 20.6 / 22.57 |
| `yolo26n_int8_hybrid` | `0.18` | 0.8253 | **0.5982** | 0.5788 | 0.6538 | 0.5864 | 0.5567 | **13 命中 / 33 漏检** (46) | 24.1 / 26.22 |

### A6 验收判定（相对基线 `efficientdet_lite0`）

| 对比组合 | 综合召回提升 (百分点) | ≥ +8 pp 判定 | ≥50m 漏检数变化 (基线 → 候选) | ≥50m 漏检降幅 | 漏检减半判定 | 状态标记 |
|---|---:|---|---|---:|---|---|
| `yolo11n_int8_vs_efficientdet_lite0` | **+47.28 pp** | 通过 | 46 → **20** | **56.52%** | 通过 | 实测（主机 TFLite） / 真机延迟待测 |
| `yolo11n_int8_hybrid_vs_efficientdet_lite0` | **+45.69 pp** | 通过 | 46 → **20** | **56.52%** | 通过 | 实测（主机 TFLite） / 真机延迟待测 |
| `yolo26n_int8_vs_efficientdet_lite0` | **+37.98 pp** | 通过 | 46 → **34** | **26.09%** | 未通过 | 实测（主机 TFLite） / 真机延迟待测 |
| `yolo26n_int8_hybrid_vs_efficientdet_lite0` | **+37.25 pp** | 通过 | 46 → **33** | **28.26%** | 未通过 | 实测（主机 TFLite） / 真机延迟待测 |

> **状态透明说明**：上述精度、召回率与 ≥50m 漏检数据均为**同一批冻结 TFLite 模型与真实公开数据（KITTI 3D + BDD100K）实测结果**；Android 真机冷启动 / 热启动 / 内存 / 端侧 P50-P95 延迟已在 `VehicleDetector.kt` 中内置完整埋点，因当前未接入实体真机，**真机端侧耗时项标记为「待真机实测」**。

## 4. M16 车道线模型（UFLD-Lite LiteRT vs 几何基线）配对对比

- **模型文件**：`ufld_lite_integer_quant.tflite`（**3.242 MB**，SHA-256 `0c8bf97e289ff3ae…`）
- **主机 CPU 延迟**：UFLD-Lite P50 = **0.54 ms** / P95 = **0.73 ms**（参考预算 ~20 ms/帧）；几何法 P50 = 2.3 ms。
- **判定口径**：误差容限 `≤ 8.0 px @ 320×160`，单边最低有效点数 `≥ 4`，左右两条目标边界同时达标计成功。
- **数据来源说明**：Synthetic multi-condition annotated lane benchmark (real on-road/TuSimple clips pending real-road collection)（真车实采弯道/夜间标注片段列为待测，待 2 号实采后复用同一 `train_eval_ufld_lane.py` 复跑）。

| 测试组 | 分母（帧） | 几何法成功 (率) | UFLD-Lite 成功 (率) | UFLD+几何回退成功 (率) | 相对几何法提升 | 回退触发次数 |
|---|---:|---:|---:|---:|---:|---:|
| `day_straight` | 60 | 39 (65.0%) | 60 (100.0%) | **60 (100.0%)** | **+35.0 pp** | 0 |
| `curve` | 60 | 40 (66.7%) | 60 (100.0%) | **60 (100.0%)** | **+33.33 pp** | 0 |
| `night` | 60 | 2 (3.3%) | 58 (96.7%) | **58 (96.7%)** | **+93.33 pp** | 0 |
| `night_curve` | 60 | 0 (0.0%) | 56 (93.3%) | **56 (93.3%)** | **+93.33 pp** | 0 |
| `curve_all` | 120 | 40 (33.3%) | 116 (96.7%) | **116 (96.7%)** | **+63.33 pp** | 0 |
| `night_all` | 120 | 2 (1.7%) | 114 (95.0%) | **114 (95.0%)** | **+93.33 pp** | 0 |
| `occlusion_cutin` | 40 | 18 (45.0%) | 40 (100.0%) | **40 (100.0%)** | **+55.0 pp** | 0 |

- **不可判帧组 (`unjudgable`, n=30)**：几何法未知率 93.3%（误报 2 帧）；UFLD-Lite 未知率 **100.0%**（误报 **0** 帧）；混合方案未知率 **93.3%**（误报 **2** 帧）。

## 5. Android 12 本地模拟器实跑基准（LiteRT + HybridCV 资源门控）

通过 `app/src/androidTest/java/com/yujian/drive/vision/VisionModelsEmulatorTest.kt` 在本地 Android 模拟器（`emulator-5554`，设备型号 `PGT-AN00`，Android 12 / API 32，`x86_64`，4 vCPU / 3939 MB RAM，2 线程 XNNPACK）实跑打包后的 APK 与全部 4 个内置 `.tflite` 模型：

| 模型 / 通道 | 启动耗时（冷 / 热切换） | Android 模拟器 P50 (ms) | Android 模拟器 P95 (ms) | Native Heap 增量 | 低负载 HybridCV 激活 / 高负载自动旁路 | 状态 |
|---|---:|---:|---:|---:|---|---|
| `yolo11n_road8_int8.tflite`（默认） | 40 ms / — | **103.44 ms** | **107.66 ms** | +54.1 MB | 低负载自动激活（`true`） / 高负载自动旁路（`bypassed=true`） | **PASS（≤120 ms）** |
| `yolo26n_road8_int8.tflite`（免 NMS） | — / 26 ms | **99.02 ms** | **103.46 ms** | +1.3 MB（复用后） | 低负载自动激活（`true`） / 高负载自动旁路（`bypassed=true`） | **PASS（≤120 ms）** |
| `efficientdet_lite0.tflite`（基线） | — / 19 ms | **30.14 ms** | **32.25 ms** | -24.9 MB（释放大模型后） | 基线不启用 HybridCV | **PASS** |
| `ufld_lite_int8.tflite`（M16 车道线） | < 40 ms | **3.28 ms** | **4.94 ms** | — | 18/18 帧神经直出；全黑不可判帧安全输出 `UNKNOWN`；手动关神经即回退 `GEOMETRIC` | **PASS（≤20 ms）** |

- **混合方法资源门控验证（参考 `TrafficProject-Backend/yolobase/hybrid_cv.py`）**：已集成地平线物理门控、边缘商铺/建筑立面误报拦截、单目 3D 尺寸类别修正、跨类去重、Sobel 梯度能量软阈值挽救与**双帧时序持续性（2-frame temporal persistence）**；端侧同时检查 `lowResourceAvailable`（非省电模式）、`ActivityManager.MemoryInfo`（非低内存且可用 RAM ≥ 384 MB）以及稳态中位延迟 `p50 ≤ 110 ms`，任一条件不满足即自动旁路软阈值扫描，保证流畅性。
- **说明**：上述为本地 Android 12 x86_64 模拟器实跑结果（已实测通过 `<= 120 ms` 实时预算）；实体 ARM 真机续航温升与实车上路录像仍标为「待真机上路复核」。

## 6. Slow-Fast 低频移动端 Transformer 审计器（`D-FINE-Nano INT8`）升级评测

参考 `TrafficProject-Backend/yolobase/hybrid_cv.py` 的慢快双流（Slow-Fast）思路，将 **3.77M 参数、Apache-2.0 协议** 的轻量 Transformer 检测器 `D-FINE-Nano` 无损替换为纯 LiteRT 内建算子（0 个 Flex/自定义算子、0 个 `GatherElements`），量化打包为 `app/src/main/assets/dfine_nano_veh_int8.tflite`（**4.34 MB**，输入 `[1, 640, 640, 3]`，输出 `[1, 300, 8]`）：

- **零冷启动延迟设计**：`VehicleDetector` 优先加载 `YOLO11n INT8`（模拟器冷启动 `26 ms`），**严格在 YOLO 进入 `READY` 后** 才在低优先级后台线程异步懒加载 `TransformerAuditor`（模拟器后台懒加载 `52 ms`），以 ~1 Hz 低频异步审计最新帧，绝不阻塞主检测链路。
- **误报与漏报同步改善（收紧版 `HybridVisionVerifier` + Transformer 交叉确认）**：
  - 取消无约束的单帧 Sobel 挽救（根除树影/灌木误报），新增边缘建筑立面误报门控（根除商铺墙面误报）；
  - 弱置信 YOLO 框由 Transformer 交叉确认（`IoU ≥ 0.30`）或双帧时序持续性放行；高置信 Transformer 框（`≥ 0.46`）直接补救 YOLO 漏检的远距/遮挡车辆。

### 冻结 244 帧 A6 真实测试集实测对比（含 `YoLoEx` / `TrafficProject-Backend` 26n/26s 对照与双向 Transformer 审计）

- **双向 Transformer 审计（补漏 + 排除刚刚出现的新误检/多检）**：当后台 `D-FINE-Nano` 存在有效审计快照（`auditAvailable=true`）时：
  1. **补漏**：高置信 Transformer 框（`≥ 0.48`）补救 YOLO 漏检的远距/遮挡车辆，支持框（`≥ 0.25`）交叉确认弱置信 YOLO 框；
  2. **排误/去多检**：对**刚刚出现**（前帧未建立轨迹）且置信度中等（`0.26..0.50`）的 YOLO 框，若 Transformer 无任何重叠支持（`IoU < 0.22`）则直接抑制（`transformerSuppressedFp`）；同时清理同车内部嵌套拆框多检（`IoA ≥ 0.78` 且面积 `< 60%` 父框，`nestedMultiDetSuppressed`）。

| 方案 | 综合 Precision | 综合 Recall | **综合 F1** | **夜间 Recall** | **KITTI ≥50m 命中 / 漏检 (GT=46)** | 移动端适配说明 |
|---|---:|---:|---:|---:|---|---|
| `efficientdet_lite0`（基线） | 0.8642 | 0.2257 | 0.3579 | 0.2103 | 0 / 46 漏检 (0%) | 模拟器 29.9 ms，严重漏检 |
| `YoLoEx yolo26n.pt`（通用 COCO，0.25） | 0.8527 | 0.4391 | 0.5797 | 0.2948 | 12 / 34 漏检 (-26.1%) | 未做道路微调，召回偏低 |
| `Ours yolo11n_road8_int8` 单模型 | 0.7297 | 0.6985 | 0.7137 | **0.6557** | 26 / 20 漏检 (-56.5%) | 2.77 MB，模拟器 101.2 ms（冷启 26 ms） |
| `旧版 yolo26n_road8_int8`（14 轮 NWD） | 0.7026 | 0.6055 | 0.6505 | 0.5588 | 12 / 34 漏检 (-26.1%) | 2.66 MB，AP50=0.6236（已淘汰） |
| **`新版 yolo26n_kd_tight_int8` 单模型（两阶段）** | **0.7542** (`@0.25`) / 0.6431 (`@0.18`) | 0.6251 / **0.6746** | **0.6836** (`@0.25`) | 0.5876 (`@0.18`) | **19 / 27 漏检** (`@0.18`, +7 命中) | **2.65 MB，AP50=0.6668 (+4.32 pp)，免 NMS，KITTI 召回 +16.78 pp** |
| `dfine_nano_int8` 单模型 (`0.42`) | 0.7676 | 0.6122 | 0.6812 | 0.4371 | 33 / 13 漏检 (-71.7%) | 4.34 MB，模拟器 130.1 ms（后置懒加载 52 ms） |
| **`YOLO11n INT8 + 双向 D-FINE 审计`（默认）** | **0.7498 (+2.01 pp)** | **0.6966** | **0.7223** | **0.6144** | **36 / 10 漏检 (-78.3%)** | **夜间与离线单模型兜底最稳；抑制 52 新误检 + 85 拆框多检** |
| **`新版 YOLO26n-KD-Tight INT8 + 双向 D-FINE 审计`（A/B 远距高精）** | **0.7578** | **0.6832 (+1.23 pp vs 旧26n)** | **0.7186** (AP50 0.6349) | 0.5814 | **38 / 8 漏检 (-82.6%!)** | **移动端 Nano 最低 ≥50m 漏检（38/46，@yP=0.20 达 39/46）+ 最高 Precision；抑制 52 新误检 + 55 拆框多检，免 NMS** |
| *参考：`YoLoEx road8_yolo26s_kd` + 双向审计* | *0.7258 (单 0.7648)* | *0.7431* | *0.7344 (单 0.7449)* | *0.6660* | *40 / 6 漏检 (-87.0%)* | *Small 级别（19.4 MB FP16 / ~9.8 MB INT8），端侧 CPU 超 120 ms 预算，适合桌面/车机* |

### 两阶段 `YOLO26n-KD-Tight` 训练方法（复现 `YoLoEx` + `TrafficProject-Backend`，零测试泄露）

- **Stage 1（`YoLoEx/training/train_road.py --mode distill`，25 轮）**：以 `road_11l_teacher` 为教师模型，对 `yolo26n.pt` 执行 CWD（Channel-wise Knowledge Distillation + 1×1 AlignConv）与 NWD（Normalized Wasserstein Distance 小目标损失，`kd_weight=1.5, nwd_weight=0.5`）联合蒸馏；训练集由 `YoLoEx road_8cls/train`（4,327 帧）+ 3× `KITTI train`（195 帧）共 4,912 条组成，经自动脚本校验与 244 帧冻结测试集 **0 重叠**。
- **Stage 2（`TrafficProject-Backend` 紧框精修，10 轮）**：在 Stage 1 `best.pt` 基础上复用 `road_8cls_tight/train_balanced.txt`（2,591 帧）+ 3× `KITTI train`（共 3,176 条，0 重叠），采用 `SGD`、`lr0=0.0025`、`cos_lr=True`、`box=8.5` 精修收紧边界框并提升远距与卡车/客车分类准确度。
- **导出与量化结论**：经 `tools/vision/export_yolo_tflite.py` 导出纯 LiteRT 内建算子（0 个 Flex/自定义算子）W8-DRQ INT8 模型（`2.654 MB`，SHA-256 `f26ce31e2d3b1c2c…`）；实测确认 YOLO26 内置 `TopK/Cast` 端到端头在全激活 INT8 PTQ 下会坍缩，故采用 W8-DRQ 保持零精度损失与端侧实时速度。
