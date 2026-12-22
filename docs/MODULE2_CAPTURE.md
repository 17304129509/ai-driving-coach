# 模块 2 · 驾驶采集与 IMU 自训（2 号）交付说明

> 分支：`zou`（基于 `dev@6cdd6d4`，未合入 master）。  
> 范围：M11–M14、记录页 M26、M17、A4、A7。  
> 本文所有“已通过”都指本机自动化检查；真机项单独标注。

## 1. 现在做到哪了

| 项 | 状态 | 证据 |
|---|---|---|
| M11 横屏全屏、退出恢复 | 代码完成 | `RecordScreen.kt` 锁 `SENSOR_LANDSCAPE`（可切跟随系统），退出/配置变更不反复抢方向 |
| M12 相机三态与诊断面板 | 代码修复，待真机回归 | `CaptureStatusResolver` + 诊断面板（帧率、末帧、IMU Hz、GPS 年龄、模型版本、中断、预览/录像、IMU 模型、重试）。2026-12-22 修复：记录中不再创建第二个 CameraX 预览会话；相机由录制服务独占 |
| M13 记录页信息重排 | 代码完成 | 只保留速度、时长、里程、事件数 + 状态入口；速度未知显示 `—` |
| M14 省电/拒权提示 | 代码完成 | 状态机优先级：省电 → 拒权 → 绑定失败 → 无帧 → 模型未就绪；面板给出原因 |
| 记录页 M26 | 语义已加，待真机 TalkBack 走查 | 长按按钮有 `role/onClick` 语义，状态徽标、摘要、预览按钮均有 `contentDescription` |
| 准备态取景 | 代码完成；首页入口已接入，待真机回归 | 首页“开始一段行程”先进入 `Routes.RECORD` 的准备态，显示预览、权限行、“开始记录”；点开始先释放 UI 预览再启动服务 |
| 保存可靠性 | 部分完成 | 统一 `SessionClock`、录像完成回调等待、单会话保护；时钟/重试仍待真机压测 |
| M17 IMU 自训 | 公开数据初步；修复模型概率 bug | BYD v2 发版模型在车规公开数据上急刹召回 92.9%；Zenodo 手机 3 类模型召回 86.4%（未达 90%）；RoadSens 减速带误报预研未显示收益。另：TFLite 输出层已有 softmax，分类器此前又做一次 softmax，置信度上限约 0.58、0.7 门槛永不满足，模型路径实际不产出事件；现改为直接使用概率（待真机回归）。 |
| A4 | 待真机回归 | 2026-12-19 首测发现入口绕过准备页、记录中预览抢相机；2026-12-22 已修，需重新安装后在真机走完正常/省电/拒权/相机占用/定位中断/重复结束/横竖屏/TalkBack |
| A7 | **未通过，整体待测** | 急刹召回：BYD 车规 92.9%，手机 3 类 86.4%（未达 90%）；RoadSens Bump 急刹误报：阈值 2、Zenodo 手机候选模型单独 5、阈值+候选模型并行 2，未下降；自采、急刹/减速带同集真值和“模型+回退”组仍缺 |

> 对照《驭见·体验与 AI 能力改进方案》三轮排期：模块 2 的 M11–M14 属于第一轮，代码已完成但 A4 未做；M17 与记录页 M26 属于第三轮，M17 已完成公开数据预研、采集/标注/训练链路和模型概率 bug 修复，但正式自训缺实采数据，M26 语义已完成、待 A4/读屏。M15 的视觉模型分支已合入当前开发线，真机复测和验收以 4 号交付为准。

## 2. 采集状态机

### 2.1 阶段

```
IDLE ──(进入记录页)──▶ PREPARE ──(开始记录)──▶ RECORDING ──(结束)──▶ FINISHING ──▶ IDLE
                            ▲                        │
                            └──── 取消结束/返回 ◀────┘
```

- `IDLE` 与 `PREPARE` 由记录页本地判断：`phase == IDLE` 时显示准备态；
- 当前 1 号首页仍是“先启动服务再跳转”，所以会直接进入 `RECORDING`；接口已经准备好，1 号把真实行驶入口改为先导航到 `Routes.RECORD` 即可走到准备态。
- `FINISHING` 期间重复 `ACTION_STOP` 无效（服务里 `finishing` 保护）。

### 2.2 相机三态判定（`CaptureStatusResolver.resolveCamera`）

按优先级：

1. 省电模式 → 降级，原因“省电模式已关闭相机分析”
2. 无相机权限 → 降级，原因“未授予相机权限，仅记录 IMU 与定位”
3. 相机未请求 → 降级
4. 绑定失败（含设备被占用） → **不可用**，原因带平台异常文本
5. 无首帧 → 降级，原因“相机准备中”
6. 末帧超过 5 秒 → **不可用**“相机超过 5 秒无画面”
7. 视觉模型 `UNINITIALIZED/PREPARING` → 降级“视觉模型加载中”
8. `FALLBACK` → 降级，带 4 号给出的回退原因
9. `UNAVAILABLE` → 降级“车辆识别模型未就绪”
10. 其余 → 正常

**只有权限不判正常**：正常态必须同时满足“已经收到新帧 + 模型 READY”。

### 2.3 运行模式

| 模式 | 判定 |
|---|---|
| 仅预览 | `phase == IDLE`（准备态） |
| 分析中 | `RECORDING` 且未录像 |
| 分析中 · 录像中 | `videoActive` |
| 模拟回放 | `isDemo`（不启用相机，不显示采集诊断） |

资源冲突：预览绑定失败只影响预览，分析继续；录像启动失败退回“仅分析”，并把原因写入诊断；任一失败都不阻断 IMU/GPS。

## 3. 记录页交互

- **方向**：默认锁 `sensorLandscape`（可 180° 翻转）；“跟随系统旋转”开关在采集诊断里，持久化在 `AppSettings.recordFollowSystemRotation`。退出记录页恢复进入前的方向与系统栏（配置变更时不回写，避免自己和自己抢方向）。
- **预览**：准备态默认展开，可展开/收起以核对取景；开始记录前会先释放 UI 预览 use case，再让录制服务独占相机。记录中预览栏显示“记录中”且不可再展开，避免第二个 CameraX 会话抢相机。
- **结束**：长按 900 ms 显示进度，松开取消；无障碍双击直接弹出确认；通知栏“结束行程”沿用既有 action；三者都进同一个只保存一次的服务保护。
- **信息**：速度（无样本时 `—`）、计时、距离、事件数；风险/提醒卡沿用原动画。
- **诊断**（点状态徽标或“采集”摘要）：相机状态与原因、不可用起始时间、分析帧率、末帧年龄、相机中断、推理延迟、IMU 实测 Hz、IMU 中断、GPS 可用性/年龄/原因、检测与车道模型版本、IMU 模型状态、视觉回退、预览状态、录像状态、跟随系统旋转开关、重试相机。
- **重试**：`ACTION_RETRY_CAMERA` 重建 `CameraAnalyser`，不清行程；直接结束仍走正常保存。

## 4. 保存可靠性

| 文档要求 | 实现 |
|---|---|
| 统一单调时钟、保留墙钟映射 | `SessionClock`：会话开始时记录 `System.currentTimeMillis()` 与 `elapsedRealtimeNanos`；IMU 用 `SensorEvent.timestamp`、GPS 用 `Location.elapsedRealtimeNanos`、相机与百度用同一映射，墙钟中途被改不会造成乱序 |
| 采样间隔与缺口 | 相机：分析回调间隔 > 1.5 s 记一次中断；IMU：> 500 ms 记一次；GPS：> 10 s 视为无更新。全部写入诊断，不伪造正常 |
| 切后台/重绑/旋转不重复开会话 | 会话阶段 + 服务 `recording/finishing` 双重保护；旋转只重建界面与预览，不重启服务；`TripCoordinator` 在非 `IDLE` 时拒绝第二次开始 |
| 等待录像完成回调 | `CameraAnalyser` 使用 `VideoRecordEvent.Finalize` + `CountDownLatch`，最多等待 2 秒；失败保留行程并写 `videoReason`，不删数据 |
| 拒权仍保存可用传感器 | 只要定位或相机之一有权即启动；缺相机 → 降级且 IMU/GPS 继续；缺定位 → `gpsReason` 可见且 IMU/相机继续 |
| 重复结束只保存一条 | 服务层 `finishing` 互斥 + 关闭状态机；末次保存使用同一个 `tripId` |
| 原始采样导出（2.3 / M17 后续实采） | 诊断面板开关默认关；开启后下一次行程写 `capture/trip-<id>.csv`，同时写 `.meta.json`（时钟起点、机型、版本、开关）；只写应用私有目录，不上传 |

## 5. M17 IMU 自训（公开数据初步）

### 5.1 数据与许可

- 当前发版模型训练数据：**BYD Vehicle BMI160 IMU Dataset**（Zenodo `10.5281/zenodo.20807506`，**CC BY 4.0**）。
- 车规 BMI160、约 20 Hz、10 段行程、56 段急刹 + 48 段变道事件。
- 已下载并仅用于预研的手机数据：**Zenodo Driving Events Dataset**（`10.5281/zenodo.6570972`，CC BY 4.0，3 段行程，169 个事件，约 400 Hz）。
- 已排除 PVS（CC BY-NC-ND）、未声明许可的 DriverBehaviorDataset、10 Hz 的 UAH-DriveSet、合成数据（详见 `tools/imu/README.md`）。
- **该数据不是手机采集**，且采样只有 20 Hz；重采样到 50 Hz 只为与 App 窗口对齐，不增加信息。

### 5.2 训练与导出

- 输入：2.0 s × 4 通道，50 Hz；逐通道标准化写进 metadata；
- 模型：1D-CNN（Conv32×2 → MaxPool → Conv64×2 → GAP → Dense3），**TFLite 98.2 KB**；
- 3 折会话级留出：每折留 1 段急刹 + 1 段变道，训练集不包含该会话任何窗口；
- 超参/阈值训练前固定，不按测试折调参；Keras↔TFLite 输出最大差 `1.2e-7`。

### 5.3 结果（同一留出集，事件级）

| 方法 | 急刹 TP/FP/FN | 召回 | 精确率 |
|---|---|---|---|
| 阈值法（复刻 App：-2.7 / -1.0 / 0.45 s / 4 s 去抖） | 52 / 14 / 4 | 92.9% | 78.8% |
| **IMU 模型（P≥0.70）** | **52 / 2 / 4** | **92.9%** | **96.3%** |
| 阈值法 ∪ 模型（App 当前并行记录方式） | 52 / 13 / 4 | 92.9% | 80.0% |

- 匹配规则：预测窗口覆盖 ≥50% 真实事件即算命中；一个预测最多匹配一个 GT；未匹配预测计误报。窗口长 2 s 而事件约 1 s，所以不用 IoU。
- 3 折窗口级准确率 84.3% / 90.0% / 87.0%（多数类为背景，仅作参考）。
- **不能写成 A7 通过**：这里的 FP 不是“减速带误报”，数据里没有减速带/坑洼标签；急转在源数据里是变道（lateral），不能等同于“急转”。这两项按文档保持待测。

### 5.4 App 侧接入

- 资源：`app/src/main/assets/imu_event_cnn.tflite` + `imu_event_model.json`（版本、均值/方差、阈值、来源、许可、局限）。
- `ImuEventClassifier`（2 线程 TFLite，每 0.5 s 评一次 2 s 窗口）实现 `ImuEventModel`；现在从 metadata 动态读取类别列表与每类阈值，兼容 3 类（BYD）与 5 类（未来手机数据）模型。
- `EventDetector` 只在通过以下检查时**追加**模型事件：
  - 置信度 ≥ 0.65；
  - 车速 ≥ 2 m/s 且非静止；
  - 阈值检测器当前不在制动、本样本没有阈值事件、4 s 去抖内无事件；
  - 模型缺失/加载失败/异常/预热不足 → 返回 null，阈值法继续。
- **只加不减**：当前版本不会让模型否决阈值事件；因此评估里的精确率提升不会自动在 App 生效，A7 的“减速带误报下降”需要后续用减速带数据做“模型否决”或重新训练后才能验证。
- 诊断面板显示 IMU 模型版本/加载失败原因。
- 模型接口已支持急刹、急转、急加速（`ImuModelClass` 与 `EventDetector` 的模型分支），但当前发版模型是 BYD 3 类（normal / harsh_brake / lateral），所以现在只有急刹会由模型追加；换用含 `sharp_turn` 的手机模型后，急转分支才会生效。
- **2026-12-19 修复模型概率 bug**：训练导出的 TFLite 最后一层已是 softmax（Keras↔TFLite 校验和本次 TFLite 实测均确认输出和为 1），`ImuEventClassifier` 之前又对输出调用了一次 `softmax`，使 3 类模型的最大置信度只有约 0.575，永远达不到 0.7，模型事件实际不会产生。现已改为直接使用 TFLite 输出概率，并检查 NaN 与输出和是否约为 1（不满足则按模型不可用处理，回退阈值法）。该修复改变了 App 模型路径的实际行为，仍需真机回归。

### 5.5 手机实采闭环（已提供，等真实数据）

- 开关：**我的 → 记录与性能 → “保存原始采样（训练用）”**（记录页“采集诊断”里也能看到/切换），默认关闭，下次行程生效。开启后 `TripRecorderService` 额外实例化一个 `VehicleProjector`，把与实时引擎**完全相同的 IMU/姿态/GPS 输入**投影成纵向/横向/垂向加速度与横摆角速度，连同原始六轴、旋转向量、GPS、速度写入 CSV；`SessionClock` 起点写入 meta。
- 文件：`Android/data/com.yujian.drive/files/capture/trip-<tripId>.csv` + `.meta.json`；无网络上传。
- 标注：`python tools\imu\annotate_capture.py --capture capture\trip-xxx.csv`（交互式；或 `--events "harsh_brake:12.5:13.3;sharp_turn:40.1:42.0"`）；训练标签是 `harsh_brake` / `sharp_turn`，`bump` / `pothole` / `phone_move` / `normal` 只存档、不进三分类训练。旧 `lateral` 作为 `sharp_turn` 的别名保留。
- 合并：`python tools\imu\prepare_phone_captures.py --capture-dir capture --labels-dir capture --out tools\imu\out_phone`，生成与 BYD 流水线同格式的 npz/manifest，folds 为**留一整段行程**。
- 训练：`python tools\imu\train_imu_cnn.py --out tools\imu\out_phone --sessions-file tools\imu\out_phone\phone_sessions.npz --manifest-file tools\imu\out_phone\phone_manifest.json --asset-dir app\src\main\assets`。
- 已用 BYD 会话伪造 capture 验证过两条脚本与训练入口（仅验证格式/可运行，不作为指标）。
- 真机采集步骤、视频方案、登记表与 ADB 导出命令见 `docs/IMU_DATA_COLLECTION.md`。

### 5.6 Zenodo 手机公开数据预研（未替换发版模型）

- 数据：`10.5281/zenodo.6570972`，CC BY 4.0；Xiaomi Redmi Note 8 Pro 仪表台横屏；线性加速度+陀螺仪约 400 Hz；3 段行程（25.7/10.8/25.9 分钟），169 个事件：急刹 22、急转 48、变道 52、急加速 21、非激烈 26。单驾驶员、受控激烈操作、无车速/GPS、无减速带/坑洼/手机移动标签。
- 预处理：按标签统计核准轴向 `纵向=raw accel x, 横向=-raw accel y, 垂向=raw accel z, 横摆=raw gyro z`；陀螺仪对齐加速度时间戳；20 Hz 低通后线性插值到 50 Hz；标签按原始 `Time(s)` 对齐；按整段行程留出（3 折）。
- 项目三分类映射：急刹→harsh_brake，左右急转→sharp_turn；变道与急加速作为负样本归入 normal（避免误报为急刹/急转）。命令与细节见 `tools/imu/README.md`。

| 模型（固定 P≥0.7） | 急刹 TP/FP/FN | 急刹召回 | 急刹精确率 | 急转 TP/FP/FN | 急转召回 | 急转精确率 |
|---|---|---|---|---|---|---|
| Zenodo 手机 3 类 | 19/103/3 | **86.4%** | 15.6% | 46/67/2 | **95.8%** | 40.7% |
| Zenodo 5 类（变道/急加速独立） | 17/47/5 | 77.3% | 26.6% | 46/66/2 | 95.8% | 41.1% |
| Zenodo + BYD 训练（手机留出） | 16/44/6 | 72.7% | 26.7% | 46/92/2 | 95.8% | 33.3% |

- 同一手机留出集上，阈值法急刹召回 12/22=54.5%，精确率 30.8%。手机 3 类模型把召回从 54.5% 提到 86.4%，但**未达到 A7 的 90%**，且误报多；无急刹的 trip3 上仍有 49 次急刹误报。
- 把现有 BYD v2 模型直接跑在 Zenodo 手机留出集上，急刹召回 0/22，说明车规域模型不能直接迁移到手机。
- 5 类与 BYD 混合都没有改善急刹召回，所以**没有替换发版模型**；手机 3 类模型保留为下一步实采训练的起点。完整折结果见 `docs/imu_zenodo_phone_report.json`。
- Zenodo 没有减速带标签，不能在这个数据上计算 A7 的减速带误报降幅；RoadSens 的公开预研见 5.8，A7 仍不能判定通过。

### 5.7 其他公开数据评估（均未进入发版模型）

完整许可/传感器/标签粒度/访问状态登记在 `docs/IMU_PUBLIC_DATA_REGISTER.md`。本轮状态：

- **RoadSens-4M**：官方数据许可 CC BY 4.0（DataCite，Figshare 对当前环境 403）。已通过作者本人在 Kaggle 的 `combined` 镜像取得 96 个 session 的 normal/bump/pothole 事件级子集；Kaggle 的许可字段是 Unknown，且不是官方 103 session 完整版，只能用于公开预研。详见 5.8。
- **CRAWDAD jiit/accelerometer**（CC BY 4.0，22 名驾驶员速度带 marker）已于 2026-12-19 下载 4 个 tar.gz 并解压体检，40 个 trace；但只有加速度计，无陀螺仪/姿态，Marker 格式不统一且部分重复，没有官方逐条车辆/安装元数据，不能用于 M17 四通道模型或 A7 主验收，仅留作辅助研究。**RoadSense**（CC BY 4.0，事件级路况标签）页面标为 **Standard Dataset**，登录后可能还需订阅/机构权限，当前未取得。
- **STRIDE** 已下载但只有会话级标签，不能用作 A7 事件级证据。

这些数据均没有急刹/急转标签；手机事件级急刹标签仍只有 Zenodo 6570972。

| 候选 | 许可 | 评估结论 |
|---|---|---|
| 哈佛 Dataverse *Driving Events*（手机，约 8.8 Hz，9 段受控活动，CC0 1.0） | 明确可用 | 活动段标签用弱事件标注提取（`prepare_combined.py`）。混训 5 类模型在 CC0 上的窗口级召回看似不错，但事件级几乎不命中，且把 BYD 急刹精确率从 96.3% 拉到 71.2%，**不采用**；脚本保留为实验。 |
| Zenodo *Driving Events Dataset*（手机，CC BY 4.0，169 事件，3 段行程） | 明确可用 | 已下载并完成预研（见 5.6）；急刹召回未达 A7，且无减速带标签，未替换发版模型。 |
| *DriverBehaviorDataset*（GitHub，手机，69 事件） | 仓库未声明许可证（论文 CC BY 4.0） | 内容贴合（急刹/急转/变道/急加速），但为避免许可风险**未用于训练/发版**，待团队确认。 |
| PVS（UFSC，100 Hz，含减速带） | CC BY-NC-ND 4.0 | 非商用/禁止改编，**不采用**。 |
| Livorno pothole IMU | CC BY 4.0 | 解压后是 V2X/OneM2M 车辆遥测，不是连续原始 IMU，**不采用**。 |

### 5.8 RoadSens-4M 减速带误报公开数据预研（2026-12-19）

- 本机数据：`E:\project\JS\datasets\roadsens4m\combined\*.csv`，来自作者 Kaggle 镜像 `shaikhgolamrabbani/combined`（96 个 session + `99.csv` 汇总；原始 572,820 行、约 5,735.7 s；Bump 199 段、Pothole 149 段；缺文件 3/9/37/49/75/87）。官方数据集描述的 103 session 完整版未取得；正式使用前必须从官方渠道下载 CC BY 4.0 版本核对并重跑。
- 该数据**没有急刹/急转标签**。Bump/Pothole 是路面事件标签，不是急刹真值，所以这里只能测“在 Bump/Pothole 区间内发生的急刹事件数”，不能测急刹召回。37 行因非有限字段或四元数范数异常按行丢弃并在 manifest 记录，其余保留。
- 预处理：`tools\imu\prepare_roadsens4m.py`。用 orientation 四元数做设备→世界旋转（已验证 `R(q)×gravity` 指向世界 z 轴）；按与 App 相同的投影生成纵向/横向/垂向加速度与横摆角速度：`R(q)×totalAcceleration`（含重力）减去世界重力，相机 -Z 作前向；20 Hz 低通后重采样到 50 Hz。**速度是 GPS 经纬度 1 s 中心位移的近似，不是 App 的融合速度**（combined CSV 没有速度列），只用于速度门限。
- 该 combined CSV 没有驾驶员或原始行程 ID，脚本只能按 session 给出 5 个临时 fold。本轮**没有用 RoadSens 训练任何模型**；阈值法和 Zenodo 预研模型均未见过这些 session。按文档“先按驾驶员或整段行程划分”的要求还没有满足，因此这些 session 不能直接作为正式训练/验收集。
- 评估（离线仿真，不是真机实测）：`tools\imu\evaluate_roadsens4m.py`。按 App 0.5 s 模型推理节拍（不是训练脚本的 0.1 s eval stride）、只取 top class、按 metadata 类别阈值；速度 ≥2 m/s、4 s 去抖；阈值法复刻 App（-2.7/-1.0 m/s²、0.45 s 最短、4 s 去抖）。Bump/Pothole 标签用原始 `seconds_elapsed` 的连续段，不跨 session 切窗。**模型组使用 Zenodo 手机 3 类候选模型（`out_zenodo`），不是发版 BYD 资产**；并行组按 App 当前的“阈值 + 模型追加”方式模拟。评估按修复后的分类器逻辑（直接使用模型概率）进行。

| 方法 | Bump 区间内急刹事件 | Pothole 区间内急刹事件 | 全部急刹事件 |
|---|---:|---:|---:|
| 阈值法（复刻 App，含速度门限/去抖） | 2 | 3 | 5 |
| 手机 3 类模型单独运行（0.5 s 节拍） | 5 | 1 | 13 |
| 阈值 + Zenodo 手机候选模型（按 App 追加方式模拟） | 2 | 3 | 8 |

- 结论：A7 的减速带误报**没有下降**（Bump 阈值基线 2，阈值+候选模型并行仍 2；候选模型单独运行反而 5）。模型单独运行的全部 13 个急刹事件都没有真值可匹配，不能算召回。A7 保持**未通过、待测**。
- 样本是围绕路况异常的短片段、速度偏低，阈值法基线本身就很小；这组数字不能外推成自然驾驶结论。RoadSens 也没有急刹标签，无法在同一集上验证急刹召回。
- 当前 App 集成方式仍是“并行追加”，不是文档要求的“模型 + 回退”组（低置信度、加载失败、超时回退阈值）；且上表模型是 Zenodo 候选，不是发版 BYD。在实现并验证该组之前，不能拿本表声称 A7 三组对照完成。
- 完整结果：`docs/imu_roadsens_report.json`。下一步：[1] 官方 RoadSens 版本核对；[2] 手机实采 3–5 人 × 15 分钟，标急刹/急转/减速带/坑洼/手机移动起止；[3] 在同一留出集上验证减速带否决/抑制逻辑、并实现模型+回退；[4] 真机回归本次模型概率修复。

因此发版模型仍为 BYD 单源、3 类版本（`imu-event-cnn-byd-v2`）。RoadSens 预研显示当前手机 3 类模型没有降低 Bump/Pothole 区间急刹误报，加上手机急刹召回仅 86.4%、模型路径刚修复需真机回归，**A7 不能判定通过**。要满足 A7，必须补齐手机实采（3–5 人、每人约 15 分钟）与急刹/减速带同集真值，并完成“阈值法/模型单独/模型+回退”三组留出集验证。

## 6. 自动化检查

| 命令 | 结果 |
|---|---|
| `gradlew :core:domain:test` | 通过；70 项（含 `ImuModelEventTest` 10 项） |
| `gradlew :app:testDebugUnitTest` | 通过；10 项（`CaptureStatusResolverTest` 9、`SessionClockTest` 1）；总计 80 项 |
| `gradlew :app:assembleDebug` | 通过 |
| `gradlew :app:lintDebug` | 通过 |
| `python tools/imu/prepare_dataset.py` / `train_imu_cnn.py` | 退出码 0；BYD 指标见 `tools/imu/out/imu_event_model.json` |
| `python tools/imu/prepare_zenodo.py` / `prepare_zenodo_byd.py` | 退出码 0；Zenodo 指标见 `docs/imu_zenodo_phone_report.json` |
| `python tools/imu/prepare_roadsens4m.py` | 退出码 0；96 sessions、Bump 199 / Pothole 149、5 个 session 级 fold；输出在 `tools/imu/out_roadsens/`（被 `.gitignore` 忽略） |
| `python tools/imu/evaluate_roadsens4m.py` | 退出码 0；A7 误报预研结果见 `docs/imu_roadsens_report.json`（阈值 / Zenodo 手机候选模型单独 / 阈值+候选模型并行分别为 2/5/2 个 Bump 区间急刹事件） |
| TFLite 输出检查（手工） | `tools/imu/out_zenodo/imu_event_cnn.tflite` 输出和为 1（已含 softmax）；此前分类器二次 softmax 的 bug 已修复；真机回归待 A4 |

## 7. A4 / A7 验收操作单（待真机执行）

### A4（荣耀 Magic7 Pro，Android 17）

1. **正常**：进入记录 → 横屏、三态徽标“正常”、诊断显示分析帧率 / IMU Hz / GPS 年龄 / 模型版本；长按结束保存一次。
2. **准备态**：首页点“开始一段行程” → 看到预览与权限行；点“开始记录”后预览自动收起、服务开始分析。
3. **省电**：设置开省电模式 → 重新开始 → 徽标“降级”，原因“省电模式已关闭相机分析”，IMU/GPS 仍有数据。
4. **拒权**：系统撤销相机权限 → 降级原因“未授予相机权限”；撤销定位权限 → GPS 原因可见；两者都撤销时服务拒绝启动并提示。
5. **相机占用**：记录中打开系统相机/微信视频 → 分析停止 → 徽标变红（绑定失败/无帧），IMU 继续；点“重试相机”。
6. **定位中断**：记录中关闭定位/进室内 10 s → GPS 不可用，年龄变“无更新”，IMU 继续。
7. **重复结束**：长按结束（确认前连点两次）+ 通知栏再点一次 → 只生成一条行程。
8. **方向**：诊断里切“跟随系统旋转” → 竖屏布局可用；退出后恢复原方向与系统栏。
9. **读屏**：TalkBack 走查准备态、状态徽标、长按结束、诊断；记录 `device/Android/字号/方向/焦点/朗读`。

### A7

- 现有发版资产：BYD 车规 3 类模型，车规公开数据急刹召回 92.9%（56 段 GT 中 52 段命中），**不能当作手机数据 A7**。见 `imu_event_model.json`。
- 手机公开数据：Zenodo 3 类模型急刹召回 86.4%（低于 90%）；RoadSens 上 Bump 区间急刹误报阈值 2、候选模型单独 5、阈值+候选模型并行 2，未下降；无急刹标签因此不能测 RoadSens 急刹召回。A7 未通过/待测。
- 模型回退组：当前 App 仍是“阈值 + 模型追加”；文档要求的“模型+回退”三组对照尚未实现。需要实现低置信度/加载失败/超时回退，并做卸载模型后回退阈值法的验证。
- 真机回归：本次模型输出概率修复改变 App 模型路径实际行为，需要在真机上确认模型事件、阈值回退和端侧耗时。
- 待办：手机实采（3–5 人 × 15 分钟，含急刹/急转/减速带/坑洼/手机移动起止）与两位复核；按整段行程留出；重跑阈值法/模型单独/模型+回退三组；补 A7 验收证据。
- 真机端侧耗时（模型加载、单次推理、内存）待测。

## 8. 给其他模块的接口

| 对象 | 我提供 | 我需要 |
|---|---|---|
| 1 号 | 记录页（准备/记录/结束）、诊断面板、跟随系统旋转设置；真实行驶入口请先导航到 `Routes.RECORD` | 启动前权限检查、`onBack` 返回；准备态入口 |
| 3 号 | 行程/事件（含模型追加事件）、`CaptureStatus`（传感器频率/缺项/原因）、统一时钟值 | 不截断模型事件；事件去重仍以事件 ID 为准 |
| 4 号 | 相机/IMU 模型的状态来源（状态、版本、回退原因进入诊断） | 换模型后真机资源数据；模型状态字段不要改名 |

## 9. 风险与未完成

- 真机尚未连接，因此 A4 的实拍截图/录屏、TalkBack、方向恢复还没留证；
- 预览与录制服务的相机移交（准备态 UI 预览释放后再启动服务）尚未真机回归；目前记录中不提供取景预览，若以后要恢复，需要把 Preview 和 ImageAnalysis 合并到同一个 CameraX 会话；
- 公共数据 20 Hz / 车载安装，模型域偏移大；不能替代手机实采；
- 当前只加不减，A7 的减速带误报下降尚未实现/验证；RoadSens 公开数据预研上模型单独运行反而比阈值法多报；
- 模型分类器的重复 softmax 已修复，但 App 模型路径此前实际没有产生事件，真机回归前不能把旧端侧行为当作模型效果；
- A4 真机首测发现取景预览与录制分析各建了一个 CameraX 会话；真实记录中展开预览会抢走相机，随后录制服务报“相机超过 5 秒无画面”。2026-12-22 已做代码修复：首页先进入准备页、准备页预览释放后再启动服务、记录中禁用独立预览；仍待真机回归确认。
- 原始采样 CSV 尚未在真机上实拍验证（待 A4 设备连接）；标注目前是命令行，没有图形标注界面。

## 10. 修改文件清单（分支 `zou`，本轮提交）

修改：

- `app/src/main/java/com/yujian/drive/camera/CameraAnalyser.kt`
- `app/src/main/java/com/yujian/drive/sensors/BaiduLocationProvider.kt`
- `app/src/main/java/com/yujian/drive/sensors/LocationCollector.kt`
- `app/src/main/java/com/yujian/drive/sensors/SensorCollector.kt`
- `app/src/main/java/com/yujian/drive/service/TripRecorderService.kt`
- `app/src/main/java/com/yujian/drive/session/TripCoordinator.kt`
- `app/src/main/java/com/yujian/drive/session/TripSessionStore.kt`
- `app/src/main/java/com/yujian/drive/ui/screens/home/HomeScreen.kt`（开始行程入口改为先进入准备态）
- `app/src/main/java/com/yujian/drive/ui/screens/record/RecordScreen.kt`
- `app/src/main/java/com/yujian/drive/ui/vm/RecordViewModel.kt`
- `core/data/src/main/kotlin/com/yujian/core/data/settings/AppSettings.kt`
- `core/data/src/main/kotlin/com/yujian/core/data/settings/SettingsRepository.kt`
- `core/domain/src/main/kotlin/com/yujian/core/domain/detect/EventDetector.kt`
- `core/domain/src/main/kotlin/com/yujian/core/domain/pipeline/LiveTripEngine.kt`

新增：

- `app/src/main/java/com/yujian/drive/session/CaptureStatus.kt`
- `app/src/main/java/com/yujian/drive/sensors/CaptureLogger.kt`
- `app/src/main/java/com/yujian/drive/sensors/ImuEventClassifier.kt`
- `app/src/main/java/com/yujian/drive/sensors/SessionClock.kt`
- `app/src/test/java/com/yujian/drive/session/CaptureStatusResolverTest.kt`
- `app/src/test/java/com/yujian/drive/sensors/SessionClockTest.kt`
- `core/domain/src/main/kotlin/com/yujian/core/domain/detect/ImuEventModel.kt`
- `core/domain/src/test/kotlin/com/yujian/core/domain/detect/ImuModelEventTest.kt`
- `app/src/main/assets/imu_event_cnn.tflite`
- `app/src/main/assets/imu_event_model.json`
- `docs/IMU_DATA_COLLECTION.md`
- `docs/IMU_PUBLIC_DATA_REGISTER.md`
- `docs/MODULE2_CAPTURE.md`
- `docs/imu_event_model_report.json`
- `docs/imu_roadsens_report.json`
- `docs/imu_zenodo_phone_report.json`
- `tools/imu/README.md`
- `tools/imu/annotate_capture.py`
- `tools/imu/evaluate_roadsens4m.py`
- `tools/imu/prepare_roadsens4m.py`
- `tools/imu/prepare_phone_captures.py`
- `tools/imu/prepare_dataset.py`
- `tools/imu/train_imu_cnn.py`

未纳入版本库（`tools/imu/out/` 被 `.gitignore` 的 `out/` 规则忽略）：

- `tools/imu/out/byd_sessions.npz`、`byd_manifest.json`
- `tools/imu/out/imu_event_cnn.keras`、`imu_event_cnn.tflite`、`imu_event_model.json`
- `tools/imu/out_zenodo/`、`tools/imu/out_byd_v2/`、`tools/imu/out_roadsens/`（被 `out*/` 规则忽略）
- 外部数据：`E:\project\JS\datasets\roadsens4m\`（作者 Kaggle 镜像 zip 与解压的 96 个 combined CSV；官方 103 session 版本仍待补）
- 外部数据：`E:\project\JS\datasets\crawdad_jiit\`（4 个 tar.gz + 解压 40 traces + PROVENANCE；已体检，仅辅助）

复现命令：

```powershell
$env:JAVA_HOME = "E:\JDK\jdk-17.0.21.1"
cd E:\project\JS\ai-driving-coach
.\gradlew.bat :core:domain:test :core:data:test :app:testDebugUnitTest `
  :app:assembleDebug :app:lintDebug

python tools\imu\prepare_dataset.py
python tools\imu\train_imu_cnn.py --asset-dir app\src\main\assets

python tools\imu\prepare_roadsens4m.py `
  --combined-dir E:\project\JS\datasets\roadsens4m\combined `
  --out tools\imu\out_roadsens
python tools\imu\evaluate_roadsens4m.py `
  --out-dir tools\imu\out_roadsens `
  --model-dir tools\imu\out_zenodo `
  --report docs\imu_roadsens_report.json
```
