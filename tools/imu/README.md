# M17 · IMU 自训模型工具（2 号）

公开数据优先的 IMU 事件分类实验。项目文档要求的模型目标是三分类：
**正常 / 急刹 / 急转**。当前发版资产仍是 BYD 数据训练的
normal / harsh_brake / lateral 版本；Zenodo 手机数据的 3 类模型已完成预研，
**未替换发版资产**（原因见下文结果）。

## 数据源与许可

**发版资产训练数据（当前 App 使用）**：

- BYD Vehicle BMI160 IMU Dataset for Harsh Braking and Lane Change Events on Sri Lankan Urban Roads
- Zenodo：`10.5281/zenodo.20807506`（原始包：`datasets/byd/byd-atto-imu-driving-events.zip`）
- 许可：**CC BY 4.0**（可再分发、可改编，需署名）
- 传感器：车内的 BMI160 六轴（非手机），**约 20 Hz**，10 段行程、约 50 分钟
- 标签：`harsh_braking`（56 段）与 `lane_change`（48 段）事件区间，`event_class` 标注
- 局限（数据方自己也写了）：
  - 不是手机传感器，安装位置/采样率与 App 不一致；
  - 无 GPS / 车速，无法复现阈值法里的车速门限；
  - 事件驱动采集，不是自然驾驶长程数据；
  - 20 Hz 重采样到 50 Hz 仅为与 Android 窗口对齐，**没有增加信息量**。

> 结论：这是 BYD 数据的初步证据，不能替代文档要求的 3–5 人 × 15 分钟手机实采。
> BYD 数据没有急转与减速带标签，A7 中这两项不能用它判定通过。

**Zenodo 手机公开数据（已下载，已用于预研，未发版）**：

- Driving Events Dataset: a smartphone inertial measurement unit for driving events
- Zenodo：`10.5281/zenodo.6570972`，本地 `E:\project\JS\datasets\driving_events_zenodo`
- 许可：**CC BY 4.0**
- Xiaomi Redmi Note 8 Pro，仪表台横屏固定；线性加速度 + 陀螺仪，约 **400 Hz**
- 3 段行程（25.7 / 10.8 / 25.9 分钟），169 个事件：急刹 22、急转 48、
  变道 52、急加速 21、非激烈 26
- 局限：单驾驶员、受控激烈操作、没有车速/GPS、没有减速带/坑洼/手机移动标签

映射到项目三分类：normal（背景 + 非激烈事件 + 变道 + 急加速）、
harsh_brake（急刹）、sharp_turn（急转左右合并）。变道/急加速作为负样本，
避免被误报为急刹/急转。行程序列按**整段行程留出**。

**RoadSens-4M（作者 Kaggle 镜像 combined；A7 误报预研，未发版）**：

- 官方数据 DOI `10.6084/m9.figshare.30341143`，官方许可 **CC BY 4.0**；
  本机从作者本人的 Kaggle 镜像 `shaikhgolamrabbani/combined` 取得 96 个 session 的 combined 子集，
  本地 `E:\project\JS\datasets\roadsens4m\combined\`。Kaggle 镜像的许可字段是 Unknown，
  且不是官方 103 session 完整版，只能作预研。官方 Figshare 版本仍待补下载/核对。
- Samsung Galaxy S24，100 Hz 加速度/陀螺仪/姿态/GPS；事件级 **Bump 199、Pothole 149**，
  另有 normal；没有急刹/急转标签。Bump/Pothole 是路面标签，不是急刹真值。
- 预处理在 `prepare_roadsens4m.py`：四元数设备→世界旋转（已验证重力方向），
  生成 App 车辆坐标系的纵向/横向/垂向加速度与横摆角速度，20 Hz 低通 → 50 Hz；
  速度由 GPS 经纬度 1 s 中心位移近似（combined CSV 无速度列，只用于速度门限）。

排除了以下候选：

| 数据 | 不用的原因 |
|---|---|
| PVS Datasets（UFSC） | CC BY-NC-ND 4.0，非商用/禁止改编，训练模型存在授权风险 |
| DriverBehaviorDataset（GitHub） | 仓库未声明许可证，只有 2 人 4 趟 |
| UAH-DriveSet | 手机 IMU 仅 10 Hz，且只有行程级行为标签 |
| SafeDrive-Sim | 合成数据；保留为后续补齐减速带/坑洼的候选，未下载 |

## 流水线

```powershell
# 0) 解压公开数据（若还没解压）
Expand-Archive E:\project\JS\datasets\byd\byd-atto-imu-driving-events.zip `
  -DestinationPath E:\project\JS\datasets\byd -Force

# 1) 解析、去重力基线、重采样到 50 Hz、生成会话级 fold 清单
python tools\imu\prepare_dataset.py

# 2) 3 折会话级训练/评估 + 最终模型导出（输出 .tflite 和 metadata JSON）
python tools\imu\train_imu_cnn.py --asset-dir app\src\main\assets

# 3) [Zenodo 手机公开数据预研] 400 Hz -> 50 Hz，三分类（normal/brake/turn）
python tools\imu\prepare_zenodo.py
python tools\imu\train_imu_cnn.py --out tools\imu\out_zenodo `
  --sessions-file tools\imu\out_zenodo\zenodo_sessions.npz `
  --manifest-file tools\imu\out_zenodo\zenodo_manifest.json `
  --version imu-event-cnn-zenodo-v1 --threshold 0.7

# 4) [可选实验] 5 类（额外保留变道/急加速）；BYD 只作为训练支撑
python tools\imu\prepare_zenodo.py --label-mode 5class --out tools\imu\out_zenodo5
python tools\imu\prepare_zenodo_byd.py

# 5) [A7 减速带误报公开预研] 需要先把 RoadSens-4M combined CSV 放到本地
python tools\imu\prepare_roadsens4m.py `
  --combined-dir E:\project\JS\datasets\roadsens4m\combined `
  --out tools\imu\out_roadsens
python tools\imu\evaluate_roadsens4m.py `
  --out-dir tools\imu\out_roadsens `
  --model-dir tools\imu\out_zenodo `
  --report docs\imu_roadsens_report.json
```

## 训练设置

| 项 | 值 |
|---|---|
| 输入 | 2.0 s × 4 通道（纵向加速度、横向加速度、垂向加速度、横摆角速度）@ 50 Hz |
| 归一化 | 训练集 per-channel 均值/标准差（写入 metadata JSON） |
| 模型 | 1D-CNN：Conv32-5 → Conv32-3 → MaxPool → Conv64-3 → Conv64-3 → GAP → Dropout → Dense3 |
| 训练 | 25 epoch，BatchNorm，类别加权，固定随机种子 20261217 |
| 测试 | 按**整段行程**留出，每次留 1 段刹车 + 1 段变道，3 折 |
| 模型选择 | 不按测试集调参；epoch/阈值在训练前固定 |
| 事件评估 | 预测窗口覆盖 ≥50% 真实事件即命中；与 App 现有阈值法（进入 -2.7、退出 -1.0、最短 0.45 s、去抖 4 s）在同一留出集比较 TP/FP/FN |

## 接入 App

- `app/src/main/assets/imu_event_cnn.tflite` + `imu_event_model.json`
- `com.yujian.drive.sensors.ImuEventClassifier` 实现 `ImuEventModel`
- `EventDetector` 中模型只**追加**事件：
  - 与阈值事件重叠（已制动中/已产出/4 s 去抖内）不重复；
  - 置信度低于 0.65 忽略；
- 模型缺失、加载失败、推理异常 → 自动只用阈值法；
- 预热不足 2 s 不输出。
- TFLite 输出层已经包含 softmax；分类器直接使用输出概率，不再次 softmax（2026-12-19 修复）。
  之前重复 softmax 会让 3 类模型最大置信度只有约 0.575，0.7 阈值永远达不到。
- 诊断面板显示模型版本与回退状态。

## 手机实采（App 内开关 + 标注 + 复用同一训练脚本）

App 设置里打开 **我的 → 记录与性能 → “保存原始采样（训练用）”**（记录页“采集诊断”
里也能切换），下一次行程会把原始
设备坐标系 IMU、旋转向量、GPS 以及 **与实时引擎同输入的 VehicleProjector 车辆坐标系
加速度/横摆角速度** 写入应用私有目录：

```
Android/data/com.yujian.drive/files/capture/trip-<tripId>.csv
Android/data/com.yujian.drive/files/capture/trip-<tripId>.meta.json
```

开关默认关闭，仅本机、不上传。CSV 字段：`wall_ms, ax, ay, az, gx, gy, gz,
qx, qy, qz, qw, attitude_source, longitudinal, lateral, vertical, yaw_rate,
speed_mps, gps_corroborated, forward_confidence, stationary, lat, lon,
accuracy_m, has_speed, provider`。

标注：

```powershell
python tools\imu\annotate_capture.py --capture capture\trip-xxx.csv
# 或非交互
python tools\imu\annotate_capture.py --capture capture\trip-xxx.csv `
  --events "harsh_brake:12.5:13.3;sharp_turn:40.1:42.0"
```

合并为训练集：

```powershell
python tools\imu\prepare_phone_captures.py --capture-dir capture --labels-dir capture
python tools\imu\train_imu_cnn.py --out tools\imu\out_phone `
  --sessions-file tools\imu\out_phone\phone_sessions.npz `
  --manifest-file tools\imu\out_phone\phone_manifest.json `
  --asset-dir app\src\main\assets
```

- 每段行程是独立 session，folds 采用“留一段行程”（`foldN.test = [一段行程]`），不会跨折切窗口；
- 标注事件格式：训练类 `harsh_brake`、`sharp_turn`；`bump`、`pothole`、`phone_move`、`normal` 只记录、不参与三分类训练（旧 `lateral` 作为 `sharp_turn` 别名）；
- 没有 `labels.json` 的行程会被跳过并列出；若想采样“全是正常”的行程，请写空 `events` 的 labels 文件。
- 完整操作见 `docs/IMU_DATA_COLLECTION.md`。

## 复现与验收边界

- 端侧输出一致性：`train_imu_cnn.py` 最后会对比 Keras 与 TFLite interpreter 对 32 个窗口的输出误差。
- 端侧耗时：真机实测列为待办（与 A4 一起走一遍）。
- 手机实采数据到位后：替换 `--csv` / 按 `sets` 修改 fold 清单，用同一脚本重跑即可，**不要改 App 侧窗口/归一化之外的参数**。

## 当前结果（`out/imu_event_model.json`）

| 方法 | 急刹 TP / FP / FN | 召回 | 精确率 |
|---|---|---|---|
| 阈值法（App 同参数复刻，无车速门限） | 52 / 14 / 4 | 92.9% | 78.8% |
| **IMU 模型（P ≥ 0.70）** | **52 / 2 / 4** | **92.9%** | **96.3%** |
| 阈值法 ∪ 模型（App 当前并行记录方式） | 52 / 13 / 4 | 92.9% | 80.0% |

- 56 段急刹 GT；3 折窗口级准确率 84.3% / 90.0% / 87.0%。
- 模型 TFLite **98.2 KB**；Keras↔TFLite 最大输出差 **1.19e-7**。
- **不是 A7 通过**：这里的 FP 不是减速带误报，源数据没有减速带/坑洼标签；急转在源数据中只有变道标签。这两项保持待测。
- 当前 App 接入只“追加”模型事件、不否决阈值事件，所以离线评估里的精确率提升不会自动出现在 App 中。
- 发版资产现为 `imu-event-cnn-byd-v2`（BYD 数据训练）；`tools/imu/out_mix` 的混合实验没有进入 App。

## Zenodo 手机数据预研结果（`out_zenodo/imu_event_model.json`）

按整段行程留出（3 折，测试行程从未参与训练），固定阈值 0.7：

| 模型 | 急刹召回 | 急刹精确率 | 急转召回 | 急转精确率 |
|---|---|---|---|---|
| Zenodo 手机 3 类（项目目标） | 19/22 = **86.4%** | 19/122 = **15.6%** | 46/48 = **95.8%** | 46/113 = **40.7%** |
| Zenodo 5 类（变道/急加速为独立类） | 17/22 = 77.3% | 26.6% | 95.8% | 41.1% |
| Zenodo + BYD 训练（手机留出测试） | 16/22 = 72.7% | 26.7% | 95.8% | 33.3% |

- Zenodo 手机 3 类模型在同样留出集上的阈值法（复刻 App，无车速门限）：
  急刹召回 12/22 = 54.5%，精确率 30.8%（27 FP）。
- 手机模型把急刹召回从阈值法的 54.5% 提高到 86.4%，但 **没有达到 A7 的 ≥90%**，
  且精确率低（误报 103 次）；在无急刹的 trip3 上仍有 49 次急刹误报。
- **反例检查**：把现有 BYD v2 模型直接跑在 Zenodo 手机留出集上，急刹召回 0/22，
  说明车规传感器训练出来的模型不能直接用于手机。
- Zenodo 没有减速带标签，无法在 Zenodo 上计算 A7 的减速带误报降幅；RoadSens 的减速带误报预研见下一节，但 A7 仍不能判定通过。
- 5 类与 BYD 混合都没有改善急刹召回，因此**没有替换发版资产**；手机 3 类模型
  只作为下一步实采数据训练的起点。
- 3 折窗口级准确率 84.8% / 90.0% / 87.5%；TFLite 98.2 KB，
  Keras↔TFLite 最大输出差 1.19e-7。完整折结果和混淆矩阵见
  `docs/imu_zenodo_phone_report.json`。

## RoadSens-4M A7 误报公开预研（`docs/imu_roadsens_report.json`）

- 数据：作者 Kaggle 镜像 `shaikhgolamrabbani/combined`（96 sessions；官方 103 session 的 CC BY 4.0 版本仍未取得；镜像许可字段 Unknown，且缺 3/9/37/49/75/87）。本地 combined CSV 位于 `E:\project\JS\datasets\roadsens4m\combined\`。
- Bump 199 段、Pothole 149 段；没有急刹/急转标签，因此只能做误报预研，不能测急刹召回。
- combined CSV 没有驾驶员/原始行程 ID；`prepare_roadsens4m.py` 只给出 5 个按 session 的临时 fold，本轮未用于训练，不能满足文档的“按驾驶员或整段行程划分”正式训练/验收要求。
- 评估按 App 的 0.5 s 模型推理节拍、速度 ≥2 m/s、4 s 去抖；阈值法按 App 的 -2.7/-1.0 m/s²、0.45 s、4 s。会话是短片段、速度偏低，阈值基线本身很小。
- 结果（区间重叠计数）：

| 方法 | Bump 区间急刹事件 | Pothole 区间急刹事件 | 全部急刹事件 |
|---|---:|---:|---:|
| 阈值法（复刻 App） | 2 | 3 | 5 |
| 手机 3 类模型单独运行 | 5 | 1 | 13 |
| 阈值 + Zenodo 手机候选模型（按 App 追加方式模拟） | 2 | 3 | 8 |

- A7 减速带误报没有下降：阈值 2 → 阈值+候选模型并行 2；候选模型单独运行反而 5 次。A7 仍未通过。
- 表中的模型组是 Zenodo 手机 3 类候选模型，不是发版 BYD 资产。当前 App 只追加模型、不否决阈值；“模型+回退”组尚未实现。完整报告见 `docs/imu_roadsens_report.json`。

## 公开数据登记与筛选

完整的许可、传感器、标签粒度、访问方式和取舍见
[docs/IMU_PUBLIC_DATA_REGISTER.md](../../docs/IMU_PUBLIC_DATA_REGISTER.md)。

- 有新事件级标签的来源：RoadSens-4M（normal/bump/pothole，已用作者 Kaggle 镜像做过 A7 误报预研，官方版本待补）、
  CRAWDAD jiit/accelerometer（速度带 marker，22 名驾驶员；Open Access，需免费 IEEE 账号；2026-12-19 已下载体检，但只有加速度计、无陀螺仪/姿态，Marker 格式不统一且部分重复，无官方逐条车辆/安装元数据，不能用于 M17 四通道模型/A7 主验收）、
  RoadSense（事件级路况标签；页面标为 Standard Dataset，可能需要订阅/机构权限）。RoadSense 本机未取得。它们都没有急刹/急转标签。
- 已下载的 STRIDE 只有会话级标签，不能冒充 A7 事件级证据。
- 未找到新的、许可清晰的手机事件级急刹/急转 + normal 公开数据；当前三分类训练仍用
  Zenodo 手机数据和 BYD 车规数据。A7 的自采项仍需等实采；RoadSens 公开预研尚未显示模型收益。
