# 角色1 路由与状态图

实现基线：`master` + 角色1迭代改动；入口 `MainActivity` → `YujianApp`。

## 1. 入口与底栏

```mermaid
flowchart LR
    Splash --> Onboarding
    Splash --> Home
    Onboarding -->|onboardingDone=true| Home

    subgraph Tabs["五个固定底栏入口（Role.Tab）"]
        Home["概览\n今天开得怎么样"]
        Trips["行程"]
        Habits["习惯"]
        Report["周报"]
        Profile["我的\n账号与偏好"]
    end

    Home --> StartDrive
    Home -->|navigateTab| Report
    Home -->|navigateTab| Profile
    Trips --> TripDetail
    Trips -->|无档案| Profile
    Habits --> HabitDetail
    Profile --> Privacy
    Profile --> Help
    Profile --> About
    StartDrive -->|真实行驶| Record
    StartDrive -->|模拟驾驶| Demo
    StartDrive -->|导入回放| FilePicker
    FilePicker -->|成功/重复| TripDetail
    FilePicker -->|失败| ImportErrorDialog
    StartDrive -->|切换驾驶员| DriverSwitchDialog
    Demo -->|开始回放| Record
    Record -->|保存成功| TripDetail
    Report -->|本期事件| TripDetail
    TripDetail -->|反馈| EventSheet
    TripDetail -->|法规案例| RoadCasesDialog
    Help --> Privacy
    Help --> About
```

- 底栏仅在五个根路由且 `SessionPhase.IDLE` 时显示；记录、开始驾驶、详情、帮助、隐私、关于隐藏底栏。
- 切换 Tab 使用 `popUpTo(start) { saveState = true } + launchSingleTop + restoreState`；重复点击当前 Tab 是 no-op。
- `Routes.TRIP = "trip/{tripId}?eventId={eventId}"`；`Routes.trip(id, eventId = null)` 兼容旧调用。
- 记录中 `RecordScreen` 的 `BackHandler` 打开停止确认，不提供切换驾驶员的入口；`ProfileViewModel` 与 `StartDriveViewModel` 也在操作层拦截切换/改档。

## 2. 驾驶员切换与新建

```mermaid
flowchart TD
    A["profile switch / delete / create changes activeDriverId"] --> B{"activeDriverId 是否变化"}
    B -->|否| Keep["保持当前 NavHost"]
    B -->|是| Rebuild["key(activeDriverId) 重建 NavController/NavHost"]
    Rebuild --> C{"activeDriverId 为空？"}
    C -->|是| P["起始 PROFILE，并传 openNewProfileForm=true\n显示新建档案表单"]
    C -->|否| D["起始 PROFILE，清空旧过滤/详情/返回栈"]
```

- 切换驾驶员成功后停在“我的”根页，五个页签的旧状态、旧详情和返回栈全部销毁。
- 删除最后一名驾驶员：`activeDriverId` 置空，`ProfileScreen` 自动打开新建档案表单；新建成功后 active id 非空，新 NavHost 以 PROFILE 为起点且不再自动弹表单。
- 无驾驶员时：概览/行程/开始驾驶/习惯/周报显示明确空态或禁用态，并给出到“我的”创建档案的入口。

## 3. 页面状态

### 概览（Home）
- 三块：今日摘要（当前驾驶员 REAL、本地自然日）、开始驾驶（唯一主操作）、本周进度（真实行程摘要/周报摘要/有效行程 N/3/查看周报）。
- `HomeBlock`: `Loading` / `NoDriver` / `Ready(T)` / `Failed`；失败可使用 `ErrorState` 重试，不显示零占位。
- 首次使用提示可关闭（`yujian_first_run / home_tip_dismissed`），帮助页可重看。
- 安静模式副标题仅在当前驾驶员 `QuietMode.QUIET` 时显示。

### 开始驾驶（StartDrive）
- 当前驾驶员卡（昵称/驾龄/车型/常用路线），可切换驾驶员；记录中禁用。
- 真实行程：定位/相机权限状态明确显示；两项均未授权时发起系统授权，任一授权后开始；调用 `TripCoordinator.startRealTrip(settings)`。
- 模拟驾驶：直接进入 `DemoScreen`。
- 导入回放：`OpenDocument` → `importRoadReplayResult(stream, now, ownerId)`：
  - `Imported/Existing` → 打开/定位已有行程（保留反馈）
  - `Invalid(field, reason)` → 字段级错误弹窗；不部分写入

### 行程列表（Trips）
- 默认来源 `真实采集`；默认只显示当前 active driver 的行。
- 来源筛选：全部 / 真实采集 / 模拟驾驶 / 模拟数据 / 导入回放（IMPORTED+PUBLIC_REPLAY）。
- 日期筛选：全部 / 今天 / 近7天 / 近30天；事件类型筛选：全部 / 跟车过近 / 急刹 / 急加速 / 急转 / 车道偏离；搜索命中备注、来源、事件类型与 ID。
- 状态保存在 `SavedStateHandle`；命名空间切换/详情返回不丢筛选；无匹配有“清空筛选”。
- 显示日期分组、时间、时长、距离、事件数、来源、采集缺项、视频标记与预览徽标。

### 行程详情（TripDetail）
- 按 activeDriverId 做 owner 二次校验；加载/错误/无行程状态。
- `initialEventId` 自动滚动并打开事件底部弹层。
- 来源标签统一：真实采集 / 模拟驾驶 / 模拟数据 / 导入回放 · 公开回放；模拟驾驶带“预览，不计入统计”。
- 视频文件缺失、回放图片无法解码时保留文字依据；分享仅真实来源可见。

### 模拟驾驶（Demo）
- 三场景：通勤匝道（并线与间距）、周末高速（速度与车头时距）、雨夜（偏移与低能见度）。
- 每卡展示模拟输入、预计现象、来源和预览不计统计徽标。
- 重放上一段、清除样例（仅当前 driver 的 DEMO+PREVIEW，保留真实数据）、中止由 RecordScreen 承担。

### 周报（Report）与习惯（Habits）
- 默认将真实采集作为首个来源，可切换模拟数据 / 导入回放；来源统计互不混合。
- 周报：加载中占位、失败可重试、本期无行程空态（“本期暂无数据，完成一次行程后开始统计”）、有行程无有效观测的缺项说明、有有效观测才渲染报告与真实 0；本期事件最多 6 条可点击跳到事件详情。
- 习惯：有效行程 N/3（<3 单列）；缺前车画面提示并链接设备检查；有效行程≥3 且缺少摄像头/IMU 时，仅受影响类别显示“无法判断”；未满 3 的空态为“完成 3 次行程后，这里会生成习惯分布”。
- `reportPeriodDays` 按驾驶员持久化并显示 1–30 天设置，页面注明当前周报仍为自然周口径、不伪造未生成的近 N 天统计（完整周期重算待 3 号接口）。

### 我的与帮助
- `我的` 副标题“账号与偏好”；分组顺序：个人信息 → 数据与隐私 → 设置 → 关于。
- 档案摘要和管理（新建/改名/编辑/切换/删除）；删除确认加载影响数量并保留取消、导出。
- 数据与隐私：权限状态、当前 driver 导出 JSON、当前 driver 清除模拟数据、全局删除所有行程数据（保留档案）、隐私入口。
- 设置：提醒模式/语音/震动（当前 driver）、报告周期 Slider、AI 开关禁用态与原因、录像/省电/百度定位；AI 服务未接入时不发请求。
- 关于：帮助与能力说明、关于驭见、版本与辅助边界。
- 导出优先写入系统文件选择器返回的 URI；若系统 provider 未授予可写权限（MuMu DownloadStorageProvider 实测），删除空白目标并回退到 MediaStore Downloads（API 29+），提示实际文件名。

## 4. 数据归属

```mermaid
erDiagram
    DRIVER_PROFILES ||--o{ TRIPS : owns
    DRIVER_PROFILES ||--o{ WEEKLY_REPORTS : owns
    DRIVER_PROFILES ||--o{ FOCUS_HABIT : owns
    TRIPS ||--o{ EVENTS : contains
    TRIPS ||--o{ PROMPTS : contains
    TRIPS ||--o{ TRIP_TELEMETRY : contains
    TRIPS ||--o{ TRIP_ROUTE : contains
    TRIPS ||--o{ TRIP_SCENES : contains
```

- Room v3 迁移：`trips.ownerId` 默认 `driver-local`；`weekly_reports`、`focus_habit` 改为按 `ownerId` 主键；默认档案“本机驾驶员”。
- 偏好：提醒模式、语音、震动、报告周期、AI 开关按 `driver_<id>_*` 隔离；录像/省电/百度/onboarding 等为设备级。
- 回放去重 ID：默认 driver 兼容 `road-<sha256>`；其他 driver `road-<ownerId>-<sha256>`；`insertReplayIfAbsent` 做全局存在性检查，重复导入不覆盖反馈。
