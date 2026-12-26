# 角色1 数据与界面契约

本契约对应 Room v3 和迭代中已落地的接口，供 2/3/4 号平行实现时对齐。

## 1. 驾驶员与归属

```kotlin
data class DriverProfile(
    val id: String,               // 默认: driver-local；新建: driver-<uuid>
    val nickname: String,         // 必填，trim 后非空
    val drivingYears: Int?,       // 可空，0..60
    val vehicle: String?,         // 可空；空白归一为 null
    val routeAlias: String?,      // 可空；空白归一为 null
    val createdAt: Long,
    val updatedAt: Long,
)
```

- `SettingsRepository.activeDriverId: Flow<String>`；空串表示“本机没有驾驶员档案”，不要当默认驾驶员。
- `DriverRepository`：
  - `profiles: Flow<List<DriverProfile>>`、`activeProfile: Flow<DriverProfile?>`
  - `create(...)` / `update(id, ...)` / `switchTo(id)` / `delete(id)`
  - `deleteImpact(id)` → `DriverDeleteImpact(tripCount, mediaCount, practiceCount=0)`
- 删除档案级联：该 owner 的 trips（级联 events/prompts/telemetry/route/scenes）、weekly_reports、focus_habit、profile；若删除当前档案切到剩余第一名，否则 active 置空；不自动重建默认档案。
- 迁移：旧行程/事件/反馈和旧周报/焦点归 `driver-local`；默认档案名为“本机驾驶员”。

## 2. 行程与来源

| 枚举 | 显示名 | 说明 |
|---|---|---|
| `REAL` | 真实采集 | 真实设备记录，计入真实统计 |
| `PREVIEW` | 模拟驾驶 | 6× 实时模拟回放；带“预览，不计入统计” |
| `DEMO` | 模拟数据 | 首次生成的演示数据 |
| `IMPORTED` | 导入回放 | 导入而非公开样例的回放 |
| `PUBLIC_REPLAY` | 导入回放 · 公开回放 | 独立周报区 |

- `TripSummary` 追加：`ownerId`、`imuAvailable`、`gpsAvailable`、`cameraAvailable`、`eventTypes: Set<EventType>`、`notes: String?`，原有 `hasVideo` 保留。
- `TripRepository`：`observeTrips(ownerId)`、`getAllTrips(ownerId)`、`getTripWithPrompts(tripId, ownerId)`、`todaySummary(ownerId, now)`、`saveTrip(trip, prompts, ownerId)`、`exportJson(now, ownerId = null)`。
- `ownerId = null` 在导出接口是一个兼容例外（导出全部）；其余查询必须传具体 active id。
- 今日摘要只统计 owner 的 `REAL` + 本地自然日 `endedAt`。
- 有效进度口径（1 号页面）：真实/所选来源行程 `durationSeconds >= 30` 且 `imuAvailable || gpsAvailable`；摄像头缺失单独提示，不把该行程直接剔除。

## 3. 导入

```kotlin
sealed interface RoadReplayImportResult {
    data class Imported(val tripId: String) : RoadReplayImportResult
    data class Existing(val tripId: String) : RoadReplayImportResult
    data class Invalid(val field: String, val reason: String) : RoadReplayImportResult
}
```

- `TripRepository.importRoadReplayResult(stream, now, ownerId)`。
- 沿用 24 MiB 上限、`format=yujian-road-replay`、`rule=THW-demo-0.1` 与版本 1/2 校验。
- 校验失败 field 示例：`file`、`json`、`format`、`rule`、`duration_ms`、`version`、`frames`、`events`、`preview_jpeg`、`frame_number`、`timestamp_ms`、`decision`、`timing`、`speed_mps`、`gap_m`、`headway_s`、`same_lane_confirmed`、`track_id`、`lane_id`。
- 解析在写入前完成；失败不写入。重复导入返回 `Existing`，保留原反馈。
- 去重 ID：默认驾驶员兼容旧格式 `road-<sha256>`；其他驾驶员 `road-<ownerId>-<sha256>`。

## 4. 偏好与范围

- 按驾驶员：`quietMode`、`voiceEnabled`、`hapticsEnabled`、`reportPeriodDays`（1..30）、`aiSummaryEnabled`、`aiExplanationEnabled`。
- 全局设备：`videoEnabled`、`economyMode`、`consentGiven`、`onboardingDone`、`showDemoData`、`demoSeeded`、`baiduEnabled`。
- `ReportRepository.generate(now, source, persist, ownerId)`、`history(source, now, ownerId)`、`publicReplaySummary(now, ownerId)`。
- `HabitRepository.loadPortfolio(..., ownerId)`；焦点习惯按 owner 持久化。

## 5. 页面与组件接口

- `HomeScreen(container, onOpenStartDrive, onOpenReport, onOpenProfile, onOpenRecord)`
- `StartDriveScreen(container, onOpenRecord, onOpenDemo, onOpenTrip, onOpenProfile)`
- `TripListScreen(container, onOpenTrip, onOpenProfile)`
- `ProfileScreen(container, onOpenPrivacy, onOpenAbout, onOpenHelp, openNewProfileForm = false)`；`openNewProfileForm` 仅由导航在 `activeDriverId` 为空时传入，确保删除最后一名驾驶员后直接进入新建表单。
- `HelpScreen(onBack, onOpenPrivacy, onOpenAbout)`
- `ReportScreen(container, onOpenTripEvent)`
- `TripDetailScreen(container, tripId, initialEventId, onBack)`
- `DemoScreen(container, onBack, onStarted)`
- `HabitsScreen(container, onOpenHabit)`
- 公共状态：`LoadingState`、`LoadingCard`、`ErrorState`、`PermissionState`、`NonCountingBadge`（`ui/components/StateViews.kt`）。
- 来源标签：`sourceLabel()`、`sourceDetailLabel()`、`nonCountingNote`、`isImport()`、`isSimulation()`、`statsSourceOptions`（`ui/SourceLabels.kt`）。

## 6. 未接入/待联调项

| 项 | 状态 |
|---|---|
| 真实百度导航 SDK（限速/路型/路口/匝道）、高德 | 依赖 2/3/4 号与外部 Key，未在本次实现，UI 以“未接入/降级”方式呈现 |
| AI 生成服务与代理 | 未接入；开关显示关闭态与原因，只使用本地模板 |
| 1/7/30 天任意周期报告重算 | `reportPeriodDays` 已按驾驶员持久化并展示，完整周期报告生成待 3 号接口；当前报告页保持自然周口径并明示，不伪造近 N 天 |
| TalkBack 实机朗读 | 模拟器可做布局/字号/横屏/深色；未安装 TalkBack 或没有真机时单列待测 |
| Q01–Q26 原始问题描述 | 仓库缺该清单；逐项占位，不写未验证的通过结论 |
