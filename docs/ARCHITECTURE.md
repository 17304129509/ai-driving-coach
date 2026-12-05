# 架构与工程

## 1. 设计目标

驭见的第一版有三个硬约束：

1. **手机端优先**：后摄、IMU、GPS、语音都在一台 Android 手机上完成，不依赖云端；
2. **可测试**：没有真车也要能验证算法，因此分析内核必须脱离 Android；
3. **可降级**：没有相机、没有定位、没有网络时，仍然能记录，并明确告诉用户「现在缺什么」。

由此得到的分层：

```
┌──────────────────────────────────────────────────────────────┐
│ :app                                                        │
│  Compose UI · 前台服务 · CameraX · TFLite · TTS/震动 · Demo │
├──────────────────────────────────────────────────────────────┤
│ :core:data                                                  │
│  Room 实体/DAO · DataStore · Trip/Habit/Report 仓库 · JSON  │
├──────────────────────────────────────────────────────────────┤
│ :core:domain                       纯 Kotlin，无 Android 依赖 │
│  signal · detect · scene · vision · profile · timing ·        │
│  report · pipeline · sim                                     │
└──────────────────────────────────────────────────────────────┘
```

**为什么把算法拆成纯 JVM 模块？**

- 车道线检测、事件检测、HMM、画像、时机策略都能用 JUnit 在几秒内回归；
- 合成驾驶数据可以精确构造「匝道并线 + 0.76 秒车距 + 一次重刹」，测试知道 ground truth；
- 真机只负责采样与展示，算法 bug 不会和 CameraX/权限问题混在一起。

## 2. 模块职责

### `:core:domain`

| 包 | 职责 | 关键类 |
|---|---|---|
| `model` | 领域模型、数学、配置 | `VehicleSample`, `DrivingEvent`, `AnalyzedTrip`, `TimingDecision`, `MathUtils` |
| `signal` | 滤波、姿态、车辆轴、速度融合 | `Biquad`, `MahonyAttitudeFilter`, `ForwardAxisEstimator`, `VehicleProjector`, `SpeedEstimator` |
| `detect` | 事件状态机 | `EventDetector` |
| `scene` | 场景特征、HMM、离线/在线 | `SceneFeatureExtractor`, `SceneHmm`, `SceneEngine` |
| `vision` | 纯 Kotlin 视觉、几何、跟踪 | `LaneDetector`, `LeadVehicleTracker`, `SyntheticRoadRenderer` |
| `profile` | 习惯画像 | `HabitProfiler` |
| `timing` | 接受度、时机、卡片规划 | `AcceptanceModel`, `TimingEngine`, `PromptPlanner`, `CoachCopy` |
| `report` | 周报 | `WeeklyReportGenerator` |
| `pipeline` | 批量与实时编排 | `TripAnalyzer`, `LiveTripEngine` |
| `sim` | 合成驾驶数据与演示脚本 | `SyntheticDriveGenerator`, `DemoScripts` |

### `:core:data`

- **Room**：`trips`, `trip_telemetry`, `trip_route`, `trip_scenes`, `events`, `prompts`, `weekly_reports`, `focus_habit`。
- **DataStore**：提醒音量、语音/震动、视频、省电、隐私同意、引导完成、示例数据标记。
- **仓库**：
  - `TripRepository`：保存/加载/反馈/删除/JSON 导出；
  - `HabitRepository`：加载 28 天行程，构建画像，持久化主攻习惯；
  - `ReportRepository`：生成本周/上周周报，持久化；
  - `SettingsRepository`：类型化设置。
- **映射**：`Mappers.kt` 把领域对象与实体互转；事件解释、证据、因子用轻量编码，周报的嵌套结构用 `kotlinx.serialization` DTO。

### `:app`

| 包 | 职责 |
|---|---|
| `ui/theme` | 品牌色、字体、Compose 主题、状态栏明暗 |
| `ui/components` | 卡片、按钮、图表、路线、场景条、事件视觉 |
| `ui/screens` | 引导 / 首页 / 行车 / 行程 / 事件 / 习惯 / 周报 / 设置 / 演示 / 隐私 / 关于 |
| `ui/vm` | 各屏 ViewModel，StateFlow |
| `session` | `TripSessionStore`、`TripCoordinator` |
| `service` | `TripRecorderService` 前台服务 |
| `sensors` | 50Hz IMU、系统 GPS、可选百度定位（`BaiduLocationProvider`） |
| `camera` | CameraX ImageAnalysis、可选 VideoCapture |
| `vision` | TFLite EfficientDet-Lite0 封装、亮度转换 |
| `audio` / `feedback` | TTS、震动 |
| `demo` | `DemoRunner` 6× 回放、`DemoSeeder` 三周示例数据 |
| `navigation` | 路由与底部导航 |

## 3. 数据流

### 真实行程

```mermaid
sequenceDiagram
    participant UI as RecordScreen
    participant S as TripRecorderService
    participant IMU as SensorCollector
    participant GPS as LocationCollector
    participant CAM as CameraAnalyser
    participant E as LiveTripEngine
    participant DB as Room
    UI->>S: ACTION_START
    S->>S: startForeground(location|camera)
    S->>E: start(tripId, settings)
    S->>IMU: register 50Hz
    S->>GPS: request 1Hz
    S->>GPS: 可选：启动百度 Location SDK 1Hz（失败回退系统 GPS）
    S->>CAM: bind ImageAnalysis (+VideoCapture)
    loop 每 20ms
        IMU-->>E: ImuSample
        E->>E: projector → detector → scene → timing
        E-->>S: LiveSampleResult
        S->>S: 10Hz 更新 StateFlow / 20s 更新通知
    end
    CAM-->>E: VisionSample @5Hz
    E-->>S: 语音/震动 PromptRecord
    UI->>S: ACTION_STOP
    S->>E: finish(now)
    E-->>S: AnalyzedTrip + prompts
    S->>DB: saveTrip()
    S->>UI: sessionStore.finish(tripId)
```

### 批量分析与演示

`TripAnalyzer` 接收完整的 `TripRecording`：

1. 按 50Hz 遍历 IMU，取最近姿态/定位/视觉；
2. `VehicleProjector` 产生车辆坐标系样本；
3. `EventDetector` 产生事件；
4. `SceneFeatureExtractor` 产生 5s 窗口特征，`SceneHmm.decode()` 做 Viterbi；
5. 事件附带场景 → `EventExplainer` 生成四段式解释；
6. 视觉摘要、数据质量、场景分段、提示卡；
7. 返回 `TripAnalysisResult`。

`DemoRunner` 不另写逻辑：它把 `SyntheticDrive` 的样本按虚拟时间喂给 `LiveTripEngine`，只是以 6× 速度播放。

## 4. 线程与生命周期

| 线程 | 工作 |
|---|---|
| Main | Service 控制、CameraX 绑定、通知、TTS 调用 |
| `yujian-imu` HandlerThread | 50Hz 传感器回调 → `LiveTripEngine.onSample`（synchronized） |
| Main Looper | LocationListener → `latestLocation` |
| `yujian-vision` single thread | 帧节流（≈5fps）→ 车道线 → TFLite（隔帧）→ 跟踪 |
| IO | Room、DataStore、示例数据生成 |
| Default | 合成数据生成、Demo 回放协程 |

- `TripSessionStore` 是 UI/服务/演示共享的单一状态源：`snapshot: StateFlow<LiveTripSnapshot?>`、`phase`、`promptPulse`、`lastFinishedTripId`。
- 服务每 100ms 更新一次 snapshot，避免 Compose 以 50Hz 重组。
- `LiveTripEngine` 的所有入口 `@Synchronized`；传感器、定位、相机三个线程不会同时改状态。
- 服务在 `onDestroy` 时若仍在记录，会尝试 salvage 保存，避免系统回收导致整段丢失。

### 前台服务类型

```xml
<service
    android:name=".service.TripRecorderService"
    android:foregroundServiceType="location|camera" />
```

- 有定位权限 → `FOREGROUND_SERVICE_TYPE_LOCATION`；
- 有相机权限且非省电模式 → `FOREGROUND_SERVICE_TYPE_CAMERA`；
- `startForeground` 使用 `ServiceCompat`，兼容 Android 8–15；
- 通知常驻、低重要性、带「结束行程」动作；
- 结束时发一条可点击的结果通知，携带 `trip_id`，MainActivity 直接打开行程详情。

## 5. 本地数据模型

```
trips 1 ── n trip_telemetry   (tripId, elapsedSeconds)
      1 ── n trip_route       (tripId, sequence)
      1 ── n trip_scenes      (tripId, startMillis)
      1 ── n events           (tripId)
      1 ── n prompts          (tripId)
weekly_reports                 (weekStartEpochDay)
focus_habit                    (id = 1)
```

- 子表使用 `ForeignKey(CASCADE)`；删除行程会级联删除事件/遥测/提醒；
- 原始 50Hz IMU 不落库；只存 1Hz 遥测、事件、视觉摘要、场景分段。
- 示例数据 `source = DEMO`；演示回放 `source = PREVIEW`，不进入画像/周报统计，但可在最近行程里查看。
- Room schema 导出在 `core/data/schemas/`，version 1。

## 6. 降级矩阵

| 缺失 | 行为 | 用户可见 |
|---|---|---|
| 相机 | IMU + GPS 继续；无跟车/车道事件 | 首页/行程/设置明确标注「事件解释降级」 |
| 定位 | IMU + 相机继续；距离由速度积分，场景为「路型未知」 | 数据质量下降；行程卡显示缺口 |
| 姿态传感器 | 使用 Mahony 估计 | `dataQuality.attitudeAvailable=false` |
| 网络 | 不依赖网络；TFLite 模型随包 | 无影响 |
| 通知权限 | 前台服务仍可运行；完成通知不发 | 设置里显示「去开启」 |
| 视频 | 默认关闭；绑定失败时自动回退到仅分析 | 「视频录制不可用，继续分析画面」 |
| 低置信度事件 | 只记录、不提醒 | 事件卡标注「置信度偏低」 |

## 7. 关键工程决策

### ADR-1 不引入 OpenCV

- 车道线检测只需要行级梯度、边缘跟踪、二次拟合；
- 纯 Kotlin 版本 APK 少 ~40MB，无需 NDK，且能在 JVM 上用合成图像测试；
- 代价：极端光照/遮挡下鲁棒性不如成熟 CV 库，第一版用置信度和降级兜底。

### ADR-2 场景离线推断，百度定位作为可选增强

- 没有 Key / 没有网络 / 模拟器里都能完整演示；
- 用 HMM + 运动学特征能区分高速、匝道、路口、拥堵；
- 百度 **Location SDK** 已接入：提供更稳的位置、速度、路名与道路上下文，通过 `NavigationContext` 注入 `SceneEngine`；
- 百度定位可在设置关闭；关闭后完全离线，事件/画像/时机/周报不依赖网络；
- 百度 **导航 SDK**（限速/路口/匝道数据）留到 1.1，不在第一版硬依赖。

### ADR-3 算法内核不依赖 Android

- 测试即文档：事件检测、HMM、车道线、时机、周报都有可执行示例；
- 合成数据生成器同时服务测试与 Demo，避免「测试一套、演示另一套」。

### ADR-4 时机引擎先规则、后个性化

- 冷启动没有用户反馈，规则可解释、可审计；
- Beta 后验按 (事件类型, 通道, 场景) 更新接受度；
- 安全内核（TTC）不受安静模式影响，永远可越级。

### ADR-5 一次只改一个习惯

- 画像仍然计算所有习惯，但只选一个主攻；
- 主攻有 28 天冷却期；
- 其他习惯标注「只记录，不打扰」。

## 8. 性能预算

| 项 | 目标 | 实现 |
|---|---|---|
| 分析帧率 | 5 fps | CameraX 帧节流 180ms |
| 分析分辨率 | 320×180 | 640×480 中心裁剪后缩放 |
| TFLite | 隔帧、2 线程 | EfficientDet-Lite0 int8/float16 模型 |
| 30 分钟掉电 | <15% | 后摄 5fps + 传感器 50Hz + 百度定位 1Hz；省电模式可关相机 |
| 机身温度 | <42℃ | 单线程视觉、帧节流、无云端 |
| 存储 | 1Hz 遥测 + 事件 | 30 分钟约数十 KB，不含视频 |

> 注：掉电/温度是目标值，尚未在真车上做 30 分钟实测；模拟器只验证功能与稳定性。

## 9. 目录速查

```text
core/domain/src/main/kotlin/com/yujian/core/domain/
├── model/      Mathe, Sensor, Vehicle, Vision, Scene, Event, Trip, Habit, Timing, Report, Config
├── signal/     Biquad, Mahony, ForwardAxis, Speed, VehicleProjector
├── detect/     EventDetector
├── scene/      SceneFeatureExtractor, SceneHmm, SceneEngine
├── vision/     LaneDetector, LeadVehicleTracker, SyntheticRoadRenderer
├── profile/    HabitProfiler
├── timing/     AcceptanceModel, TimingEngine, PromptPlanner, CoachCopy
├── report/     WeeklyReportGenerator
├── pipeline/   TripAnalyzer, LiveTripEngine
└── sim/        SyntheticDrive, DemoScripts
```
