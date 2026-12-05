# 设计系统与界面

## 1. 设计立场

驭见不是仪表盘，也不是「驾驶评分」App。它更像一个坐在副驾、但很懂分寸的教练：

- **行车中**：只给速度、场景、一个风险提示；不要求看屏幕；
- **停车后**：用事件卡把事情讲清楚；
- **长期**：用一张习惯卡和周报证明「有没有变好」。

因此视觉上刻意：

- 默认深色 cockpit，但首页/周报在浅色系统下也能成立；
- 大量留白，信息分层，而不是堆指标；
- 只用一种暖色（琥珀）表示「值得注意」，一种青绿色表示「在变好」；
- 不使用排名、红黑榜、羞辱性文案。

## 2. 品牌

- **名字**：驭见（驭 = 驾车，见 = 看见/遇见）
- **Tagline**：少说一句，改掉一个习惯。
- **Logo**：两条收束的车道线 + 一个青绿色点。点代表「一次只改的一件事」。
- **图形语言**：地平线、车道线、网格、仪表刻度；全部用 Canvas 绘制，不依赖图片素材。

## 3. 色彩

| Token | Dark | Light | 用途 |
|---|---|---|---|
| background | `#0B0E13` | `#F6F3EC` | 页面底色 |
| surface | `#161D27` | `#FFFFFF` | 卡片 |
| surfaceElevated | `#1E2733` | `#FFFCF5` | 浮层/按钮 |
| textPrimary | `#F3F5F7` | `#171A1F` | 主文字 |
| textSecondary | `#9AA6B5` | `#6B7280` | 次要 |
| accent | `#F2B544` | `#B07412` | 提醒、主 CTA |
| positive | `#5BD6AE` | `#1C7A5E` | 恢复、成功、趋势改善 |
| negative | `#FF6F61` | `#B94335` | 风险、删除 |
| hairline | `#2A3442` | `#DED7C9` | 分割线 |

首页 Hero 卡片固定使用深色 cockpit（即使在浅色主题下），因为它承载「本周主攻」的核心叙事，需要与页面形成对比。

## 4. 字体与排版

- 系统无衬线（Android 默认 Noto Sans CJK）。
- Display / Headline 使用 Light/SemiBold 对比，字距收紧；数字用大字号（行车速度、周报指标）。
- 正文 14–16sp、行高 22–26sp；中文不强行加字距。
- 事件卡的「下次怎么做」是唯一使用强调色的正文，保证一眼看到行动。

## 5. 组件

| 组件 | 说明 |
|---|---|
| `BrandMark` | 两条车道线 + 青绿点 |
| `RoadBackdrop` | 地平线、太阳、车道线、网格；全部 Canvas |
| `YujianCard` | 24dp 圆角、1dp hairline、可选点击 |
| `PrimaryActionButton` | 琥珀渐变、黑色文字、56dp 高 |
| `GhostActionButton` | 低对比度次级操作 |
| `Pill` / `SceneChip` | 场景、状态、标签 |
| `ProgressRing` | 强度/主攻进度 |
| `Sparkline` / `MiniBars` | 趋势 |
| `RouteCanvas` | 无地图 SDK 的轨迹可视化；事件点用统一颜色语言 |
| `SceneTimeline` | 场景占比条 |
| `ConfidenceMeter` | 强度/置信度分离 |
| `NoticeBanner` | 降级、示例数据、权限提示 |
| `EventRow` / `EventSheetContent` | 事件列表与四段式卡片 |

## 6. 信息架构

```
引导（3 页 + 同意 + 权限）
└── 今日
    ├── 本周主攻 / 开始行程 / 模拟一次
    ├── 正在记录（返回）
    ├── 周报摘要
    ├── 最近行程 → 行程详情 → 事件卡
    └── 底部导航：今日 / 习惯 / 周报 / 我的
        ├── 习惯 → 习惯卡
        ├── 周报 → 往期
        ├── 我的 → 设置 → 隐私 / 关于
        └── 模拟场景 → 行车回放 → 行程详情
```

## 7. 页面设计要点

### 首页

- 顶部品牌 + 问候 + 「今天只改一件事」；
- 深色 Hero：主攻习惯、强度、每百公里、四周目标、置信度；
- 主按钮「开始一段行程」，次按钮「模拟一次」；
- 示例数据横幅可隐藏；权限降级横幅可跳设置；
- 周报摘要 + 最近行程 + 「没有车也能看完整流程」入口。

### 行车页

- 全屏深色，速度最大，场景/距离/事件数一行；
- 中区：默认安静时显示「现在不需要提醒 / 正在观察车距与场景」；风险出现时替换为风险卡与提醒卡；
- 底部：极简轨迹 + 「按住结束并保存」；
- 页面保持常亮，但提示「行车中请勿操作屏幕」；
- 长按 900ms 才结束，避免误触；返回键弹确认。

### 行程详情

- 轨迹图：无地图依赖，事件点颜色与事件卡一致；
- 统计：里程/用时/平均速度/事件计数/完整度；
- 场景时间条；
- 本程解读：一段自然语言，不是指标堆；
- 事件卡列表：类型、时间、场景、置信度、一句话结论；
- 数据缺口说明（没有相机/定位时）。

### 事件卡

四段式，固定顺序：

1. 发生了什么（数字、时间、场景）
2. 为什么（机制，不指责）
3. 你做了什么（只写有证据的事；没有数据就明说）
4. 下次怎么做（一个动作）

底部四键 + 「这不是我的习惯」。反馈会改变时机与画像。

### 习惯页

- 主攻习惯 Hero：强度环、每百公里、目标、练习；
- 所有习惯列表：强度、频率、置信度、趋势；
- 主攻之外标注「只记录，不打扰」；
- 习惯卡：触发、旧 routine、替换行为、if-then、练习。

### 周报

- 一个习惯，一次成功，下周一个动作；
- 指标卡用 2×2 网格；
- 趋势图只显示关注习惯的次数；
- 不排名、不羞辱；数据不足时明确「基线周」；
- 可分享为文本。

### 设置 / 隐私 / 关于

- 「提醒音量」三档，直接解释每档的额度；
- 权限状态 + 去系统设置；
- 数据导出/删除；
- 隐私页写清「存什么/不存什么/辅助边界」；
- 关于页写清技术栈与原型性质。

## 8. 文案规范

- 第二人称、短句、具体数字；
- 不评价人格，只描述行为与场景；
- 不使用「危险驾驶」「路怒症」等标签；
- 建议必须是**一个动作**，不是清单；
- 置信度低时主动说明「只记录」；
- 周报不写「你退步了」，写「这周车距偏紧，先看原因」。

## 9. 响应式与可达性

- 手机横屏（车机/支架）与竖屏都可用；首页 Hero 在宽度 ≥620dp 时改为横向布局，保证 CTA 首屏可见；
- 触控目标 ≥44dp；
- 正文对比度满足 WCAG AA（深色/浅色分别校验）；
- 所有图标有 contentDescription；
- 动效克制：只用于提醒出现、进度环、页面切换；
- 行车中不出现需要阅读的长文本。

## 10. 已知视觉问题

- MuMu 模拟器状态栏图标由模拟器覆盖层绘制，浅色页面仍显示白色图标；框架层 `mLastAppearance=LIGHT_STATUS_BARS` 已确认。真机不受影响。
- 横屏时事件卡是居中大卡片（Material3 底部弹层在宽屏的默认行为），不是全宽；这是有意的可读性选择。
- 示例行程的轨迹是合成路线（含一个匝道 U 弯），不是真实地图。

## 11. 截图

| 页面 | 截图 |
|---|---|
| 引导 | [01-onboarding.png](screenshots/01-onboarding.png) |
| 隐私说明 | [02-onboarding-privacy.png](screenshots/02-onboarding-privacy.png) |
| 首页 | [03-home.png](screenshots/03-home.png) |
| 模拟场景 | [04-demo-scenarios.png](screenshots/04-demo-scenarios.png) |
| 行车：安静 | [05-recording-quiet.png](screenshots/05-recording-quiet.png) |
| 行车：提醒 | [06-recording-prompt.png](screenshots/06-recording-prompt.png) |
| 行程详情 | [07-trip-detail.png](screenshots/07-trip-detail.png) |
| 事件列表 | [08-trip-events.png](screenshots/08-trip-events.png) |
| 事件卡 | [09-event-card.png](screenshots/09-event-card.png) |
| 反馈 | [10-event-feedback.png](screenshots/10-event-feedback.png) |
| 结束确认 | [11-stop-dialog.png](screenshots/11-stop-dialog.png) |
| 习惯 | [12-habits.png](screenshots/12-habits.png) |
| 周报 | [13-report.png](screenshots/13-report.png) |
| 下周计划 | [14-report-plan.png](screenshots/14-report-plan.png) |
| 设置 | [15-settings.png](screenshots/15-settings.png) |
| 数据与隐私 | [16-settings-data.png](screenshots/16-settings-data.png) |
| 真实采集 | [17-real-recording.png](screenshots/17-real-recording.png) |
| 真实行程 | [18-real-trip.png](screenshots/18-real-trip.png) |
| 习惯详情 | [19-habit-detail.png](screenshots/19-habit-detail.png) |
| 隐私页 | [20-privacy.png](screenshots/20-privacy.png) |
| 关于 | [21-about.png](screenshots/21-about.png) |
