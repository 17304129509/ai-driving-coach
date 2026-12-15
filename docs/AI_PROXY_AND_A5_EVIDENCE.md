# 驭见（Role #4）AI 解释与周报代理、M19 能力透明与 A5/A8 验收证据

本文档对应 `feature/ai-explainer-proxy` 分支（基于 `master` 基线 `4b21e4b`），覆盖 **M18（事件解释 DeepSeek 代理）**、**M20（周报近 N 天 AI 总结）**、**M19（AI 能力透明与证据条）** 及对应验收项 **A5 / A8 / 横屏与 TalkBack**。

> **核心安全与架构红线**
> 1. **零内置密钥**：客户端 APK、仓库代码、配置文件均不含 DeepSeek API Key；代理仅从服务端环境变量 `DEEPSEEK_API_KEY` 读取密钥。
> 2. **只写文案、不作判定**：AI 代理仅负责把端侧已生成的结构化事件/统计事实整理为中文说明，绝不参与事件检测、风险分级、提醒时机或习惯毕业判定。
> 3. **严格字段白名单**：服务端与客户端双重拦截原始视频、图片、JPEG、原始 GPS 经纬度、轨迹点、姓名、手机号与车牌。
> 4. **默认关闭、用户主动授权**：`aiMasterEnabled`、`aiEventExplainEnabled`、`aiWeeklySummaryEnabled` 默认全部 `false`；总开关关闭时零网络请求且不展示旧缓存 AI 文案。

---

## 1. 模块与文件索引

| 模块 | 关键文件 | 职责 |
|---|---|---|
| 自建无密钥代理（M18/M20） | `proxy/server.py`, `proxy/whitelist.py`, `proxy/validator.py`, `proxy/store.py`, `proxy/README.md`, `proxy/.env.example` | `/v1/explain/event`、`/v1/summary/weekly-report`、`/v1/audit/summary`、`/health`；白名单拦截、1.8s 上游超时、字数/幻觉校验、24h 隔离缓存、每人每周 1 次原子限额、脱敏 JSONL 审计日志、开发故障注入头 `X-Yujian-Fault` |
| 代理自动化测试（A8） | `proxy/tests/test_proxy.py`, `proxy/samples/*.json` | 12 项端到端 HTTP 代理测试（白名单拦截、字数边界、数字幻觉、未知反应臆断、24h 缓存隔离、并发原子限额与失败回滚、超时/限流故障注入、脱敏审计） |
| 领域层 AI 编排与双重校验 | `core/domain/.../explain/AiCoachingService.kt` | `AiFeatureFlags`、`AiOutputValidator`、`AiCoachingService`（客户端 24h 隔离缓存、总开关关闭零请求+不展示旧缓存、周报 1 次/周限额、100% 本地回退） |
| 领域层单元测试 | `core/domain/src/test/.../explain/AiCoachingServiceTest.kt` | 验证默认关闭零请求、关闭隐藏旧缓存、幻觉数字/未知反应拒绝、周报限额与周期/驾驶员隔离 |
| 设置与授权持久化 | `core/data/.../settings/AppSettings.kt`, `SettingsRepository.kt` | DataStore 持久化 3 个默认关闭开关及可选代理地址；关闭总开关自动连带关闭子开关 |
| 客户端无密钥代理传输 | `app/.../ai/HttpAiProxyClient.kt`, `data/AppContainer.kt` | `HttpURLConnection` 1.5s 连接 / 2.0s 读取硬超时；仅序列化白名单 JSON 字段 |
| M19 可复用 UI 组件 | `app/.../ui/components/EventEvidenceBar.kt`, `AiCapabilitiesSheet.kt` | 固定事件证据栏（展开展示传感器/得分/估距误差/HMM 场景/时机/规则/版本/文案来源）、AI 授权开关组、5 大模块 AI 透明说明弹窗 |
| 页面挂载与横屏/无障碍 | `app/.../ui/screens/settings/SettingsScreen.kt`, `ui/vm/SettingsViewModel.kt`, `ui/screens/trip/TripDetailScreen.kt` | 设置页接入「AI 能力与隐私」授权区与能力说明弹窗；行程详情事件卡接入 `EventEvidenceBar`、可选代理文案、横屏双栏防裁切布局与 TalkBack 语义 |

---

## 2. A5 逐屏 AI 透明与禁用/降级状态矩阵

| 页面 / 入口 | AI 作用与能力边界 | 证据 / 版本 / 置信度展示 | 禁用、缺失或降级表现 | 本分支交付状态 |
|---|---|---|---|---|
| **概览与开始驾驶** | 仅展示统计范围（真实 / 模拟 / 公开回放），不混淆来源 | 通过 `AiCapabilitiesCatalog.screenTransparencyDirectory` 统一规范口径 | 无行程时提示暂无分析；模拟/回放不显示“真机检测中” | 已提供公共文案目录，供 1 号在首页复用 |
| **记录页** | 端侧视觉（YOLO11n/26n + UFLD-Lite）与 6 状态 HMM 因果前向滤波 | 状态面板展示模型版本、推理延迟与通道状态（分支 1 `VisionModelState` 已输出完整元数据） | 省电/拒权/弱光/断流时显式输出 `fallbackReason` 与 `UNKNOWN`，不显示虚构置信度 | 元数据由分支 1 提供，UI 面板归 2 号集成 |
| **行程详情与事件卡** | 端侧规则 + HMM 生成事件；可选 DeepSeek 代理整理四段说明（80–120 字） | 每张事件卡内置 `EventEvidenceBar`：展示传感器依据、综合置信度、模型/规则版本；点击展开分项明细（数据来源、视觉得分、估距误差、场景推断、时机接受度、命中规则、文案来源）及能力说明跳转 | 关闭开关、断网、2 秒超时或校验失败时 100% 回退本地模板并标明来源；无数据项明写“未提供” | **已完整接入 `TripDetailScreen.kt`** |
| **习惯与训练** | 端侧统计有效样本、复发对比与自动毕业判定（AI 文案不介入判定） | 明确有效观测进度与历史变化，缺失标“待复查/无法判断” | 有效观测不足 3 段时不给结论，不以 0 代替缺失 | 规范写入 `AiCapabilitiesCatalog`，页面归 1/3 号 |
| **周报** | 端侧生成近 N 天聚合事实；可选 DeepSeek 代理整理 ≤150 字三段总结（1 次/人/周） | `WeeklyReportSummaryResult` 明确携带 `generationSource`（`ONLINE_DEEPSEEK` / `LOCAL_TEMPLATE` / `DISABLED_BY_USER`）、`periodDays`、`modelVersion`、`fallbackReason` | 关闭周报 AI 总结开关后 `summary == null` 且 `generationSource == DISABLED_BY_USER`，页面仅保留数字与图表，**绝不展示旧缓存 AI 文字** | 领域服务与代理 API 已就绪，供 1/3 号在 `ReportScreen` 直接调用 `AppContainer.aiCoachingService.summarizeWeeklyReport(...)` |
| **我的 / 设置页** | 本页不运行推理；集中控制在线 AI 授权并披露 5 大模块能力与数据去向 | 「AI 能力与隐私」卡片 + 「查看 AI 能力说明、模型版本与数据去向」弹窗（逐项列明运行方式、输入输出、自研/开源版本、已知限制与逐屏目录） | 总开关默认关闭（零网络请求）；关闭总开关时两项子开关自动禁用并置灰 | **已完整接入 `SettingsScreen.kt`** |

---

## 3. A8 代理故障注入与验收检查表

以下 10 项核心验收条件已通过自动化测试验证（`proxy/tests/test_proxy.py` 12/12 + `AiCoachingServiceTest.kt`）：

| 编号 | 验收场景 | 验证方式 | 实测结果 |
|---|---|---|---|
| A8-1 | **隐私白名单强制拦截**（视频/图片/JPEG/GPS/轨迹/姓名/车牌） | `pytest` 发送含 `latitude`/`videoPath`/`imageBase64`/`driverName` 请求 | **PASS** — 服务端返回 `422 WHITELIST_VIOLATION` 并记录脱敏审计 |
| A8-2 | **事件文案字数与四段结构约束（80–120 字）** | `pytest` + `AiCoachingServiceTest` 测试正常/过短/过长/缺段输出 | **PASS** — 合法输出返回 `ok=true`；越界或缺失触发 `LENGTH_OUT_OF_RANGE` / `SCHEMA_ERROR` 回退 |
| A8-3 | **数字幻觉校验**（编造输入中不存在的车速/距离/次数） | `pytest`（`X-Yujian-Fault: fabricated_number`）+ `AiCoachingServiceTest` | **PASS** — 服务端与客户端双重拦截 `FABRICATED_NUMBER`，回退本地模板 |
| A8-4 | **未知反应臆断拦截**（`driverActionObserved = null` 时出现“你及时松油”） | `pytest`（`X-Yujian-Fault: unconfirmed_reaction`）+ `AiCoachingServiceTest` | **PASS** — 拦截 `UNCONFIRMED_REACTION`，回退本地模板 |
| A8-5 | **2 秒硬超时与限流降级** | `pytest`（`X-Yujian-Fault: timeout` / `rate_limit`）+ `HttpAiProxyClient`（connect 1.5s / read 2.0s） | **PASS** — 返回 `TIMEOUT_2S` / `RATE_LIMITED`，端侧不阻塞、回退本地模板 |
| A8-6 | **24 小时缓存与维度隔离**（驾驶员 / 来源 / 纠正版本 / 周期） | `pytest` + `AiCoachingServiceTest` 验证同键命中缓存、改 `source` / `driverKey` / `correctionVersion` / `periodDays` 重新计算 | **PASS** — `cacheHit=true` 仅在完全同维度下生效，跨维度零串用 |
| A8-7 | **周报 1 次/人/周限额与并发原子性** | `pytest` 5 线程并发请求同一周报 + 失败回滚测试 + `AiCoachingServiceTest` | **PASS** — 并发下恰好 1 次通过其余 `WEEKLY_QUOTA_EXHAUSTED`；上游/校验失败时不扣减额度 |
| A8-8 | **周报三段 ≤150 字 + 样本上限 20 条** | `pytest` 验证超 20 条样本被截断/拒绝、>150 字被拦截 | **PASS** — 严格受控于约 1500 Token 输入预算 |
| A8-9 | **总开关关闭零请求 & 关闭隐藏旧缓存** | `AiCoachingServiceTest` 先开启写入缓存再关闭开关 | **PASS** — 请求计数保持 0，周报 `summary == null`（不展示旧缓存文字），事件回退本地模板 |
| A8-10 | **脱敏审计日志** | `pytest` 检查 `/v1/audit/summary` 与 JSONL 审计文件 | **PASS** — 仅记录哈希 `driverHash`、接口、状态、延迟与回退原因，不存明文驾驶内容 |

> **说明（与真机/公网联调区分）**：上述 A8-1 ~ A8-10 已在本地代理进程 + 单元测试 + **Android 12 模拟器端到端联调**（见第 7 节）全部自动通过；**公网线上部署 + 真实 DeepSeek API Key 端到端压测**需在团队部署服务器并配置环境变量后补跑验收记录。

---

## 4. DeepSeek 官方 API 与第三方中转对比（部署建议）

详见 [`proxy/README.md`](../proxy/README.md)：
- **推荐生产方案**：直连 DeepSeek 官方 API（`https://api.deepseek.com/v1/chat/completions`，`deepseek-chat`），合规链路最短、TLS 证书与隐私边界清晰、支持 JSON Mode 与上下文缓存。
- **备选容灾方案**：OpenAI 兼容中转（如 OpenRouter / SiliconFlow），仅需修改代理服务端 `DEEPSEEK_BASE_URL` 与 `DEEPSEEK_MODEL`，**无需重新打包客户端 APK**；注意避免将含敏感标识数据发往不可信中转（本代理已强制只发白名单匿名统计数字）。

---

## 5. 横屏与 TalkBack 无障碍检查说明

### 已在代码中实现
1. **事件卡横屏防裁切（`TripDetailScreen.kt`）**：`EventSheetContent` 通过 `LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE` 自动切换为左右双栏布局（左栏 `weight(1.15f)` 展示四段解释与 `EventEvidenceBar`，右栏 `weight(0.85f)` 展示反馈按钮与操作项），外层保持 `verticalScroll`，避免横屏下按钮被裁切或需长距离滚动。
2. **TalkBack 语义朗读**：
   - `EventEvidenceBar` 使用 `semantics(mergeDescendants = true)` 朗读完整判定依据、置信度、模型版本及当前展开/收起状态。
   - `AiToggleRow`（设置页 AI 开关组）使用 `semantics(mergeDescendants = true)` 合并播报开关名称、开启/关闭状态与功能说明。
   - 事件卡四键反馈按钮（说得对 / 太早 / 太吵 / 不合时宜）设置 `selected` 状态与 `contentDescription`，选中态可被屏幕阅读器明确播报。

### 待真机实测项
- **真机 TalkBack 实操走查**：在目标 Android 实机开启 TalkBack 逐屏滑动核验焦点顺序与双击响应（当前 Windows 无物理 Android 真机连接）。
- **真机横竖屏切换与字体缩放（1.3x）目视复检**：需在真机验证不同屏幕纵横比下的 ModalBottomSheet 高度与键盘/导航栏避让。

---

## 6. 给 1 / 2 / 3 号的无缝接入接口

- **1 号（体验与交互）**：
  - 直接在 `ReportScreen` 调用 `container.aiCoachingService.summarizeWeeklyReport(payload, flags)`；当 `result.generationSource == AiGenerationSource.DISABLED_BY_USER` 时仅展示数字和图表，否则按 `result.summary` 与 `result.generationSource.labelZh` 展示三段总结与来源标签。
  - 任意新事件详情卡片可直接复用 `EventEvidenceBar(...)`，任意二级页面可直接调用 `AiCapabilitiesDetailContent(...)`。
- **2 号（端侧记录与视觉接线）**：
  - 本分支未改动 `CameraAnalyser` / `TripRecorderService`，可与分支 1（`feature/vision-models`）零冲突并行合入；合入后 `EventEvidenceBar` 可直接透传 `LeadVehicleObservation.modelVersion` 替代默认展示字符串。
- **3 号（Room 数据层与多源隔离）**：
  - 本分支未修改任何 Room Entity / DAO / Migration；`WeeklyReportFactPayload` 与 `EventExplanationFactPayload` 已预留 `driverKey`、`source: TripSource`、`correctionVersion`、`periodDays` 字段，可直接对接 3 号的驾驶员隔离与纠正版本号。

---

## 7. Android 12 本地模拟器端到端联调与 Compose UI 实测结果

在本地 Android 模拟器（`emulator-5554`，设备型号 `PGT-AN00`，Android 12 / API 32，`1080×1920`，`x86_64`）上通过 `adb reverse tcp:8787 tcp:8787` 桥接本机运行的 `proxy/server.py`（`ENABLE_DEV_MOCK_UPSTREAM=true`, `ENABLE_FAULT_INJECTION=true`），执行 `app/src/androidTest/java/com/yujian/drive/ai/AiProxyAndUiEmulatorTest.kt`（3/3 PASSED）：

| 测试用例 | 验证范围 | 模拟器实测结果 |
|---|---|---|
| `proxyEndToEnd_onEmulatorWithCacheFaultsQuotaAndMasterOff` | 真 Android 网络栈 `HttpAiProxyClient` → 本机代理：默认总开关关闭零请求、事件解释 80–120 字直出、24h 缓存命中、`timeout`/`fabricated_number`/`unknown_reaction` 故障注入安全回退、周报 ≤150 字与 1 次/周限额、关闭总开关立即隐藏旧缓存 | **PASS**（服务端 `/v1/audit/summary` 实录 `total_requests=5`，`ok_upstream=2`，`fallback_upstream=1 (TIMEOUT_2S)`，`fallback_validation=2 (FABRICATED_NUMBER, UNCONFIRMED_REACTION)`；总开关关闭与缓存/限额拦截均 0 外发） |
| `settingsAiAuthorizationAndCapabilitiesSheet_renderAndToggleOnEmulator` | M19 设置页 `AiAuthorizationSection` 默认关闭文案与 `AiCapabilitiesDetailContent` 5 大能力模块弹窗渲染与点击交互 | **PASS** |
| `eventEvidenceBar_displaysBasisAndExpandsDetailsOnEmulator` | M19 事件卡底部 `EventEvidenceBar` 传感器依据/模型版本渲染、点击展开明细（来源/视觉得分/文案来源）与能力说明回调 | **PASS** |

- **Debug/Release 网络安全隔离**：仅在 `app/src/debug/res/xml/network_security_config.xml` 放行本地调试回环地址（`127.0.0.1` / `localhost` / `10.0.2.2`），`main` / `release` 构建继续保持全站 HTTPS-only。
