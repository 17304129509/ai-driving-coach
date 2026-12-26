# 角色1 文案对照与检索结果

检索范围：`app/src/main/java`、`core/domain/src/main/kotlin`。使用 `grep -RIn --include='*.kt'` 逐项检索旧句。

## 1. 七处指定文案

| 位置 | 旧文案 | 现状 | 代码位置 |
|---|---|---|---|
| 首页标题 | 早上好，今天只改一件事 | 已改为“今天开得怎么样”；删除未使用的 `timeOfDayGreeting` 问候助手 | `HomeScreen.kt` |
| 首页副标题 | 默认安静，只有该说的时候说 | 仅在当前驾驶员 `QuietMode.QUIET` 时显示“安静模式 · 只提示高风险”；正常/积极模式不显示 | `HomeScreen.kt` |
| 习惯空态 | 先建立基线 | 空态正文“完成 3 次行程后，这里会生成习惯分布”，并单列“有效行程 N/3” | `HabitsScreens.kt` |
| 周报空态 | 先给这一周留个基线 | 空态“本期暂无数据，完成一次行程后开始统计”；周报基线标题改为“这周先记录，下一周再比较” | `ReportScreen.kt`、`WeeklyReportGenerator.kt` |
| 模拟入口说明 | 不需要真车 · 同一套分析内核 | 整句删除；标题“模拟驾驶”，卡片展示模拟输入/预计现象/来源与预览徽标 | `DemoScreen.kt` |
| 最近行程说明 | 只看自己的变化，不做排名 | 概览的最近行程区已删除；列表/周报改用中性文案“只与自己比较”/“只跟自己比” | `HomeScreen.kt`、`TripListScreen.kt`、`ReportScreen.kt` |
| 我的副标题 | 设置 | “账号与偏好”；旧 `SettingsScreen` 页面函数已重构为可复用设置区块，不再作为第二层“我的/设置”页面 | `ProfileScreen.kt`、`SettingsScreen.kt` |

## 2. 附加旧话术清理

- `core/domain/.../WeeklyReportGenerator.kt`：基线标题由“先给这一周留个基线”改为“这周先记录，下一周再比较”，同步更新 `HabitAndReportTest` 断言。
- `app/.../Format.kt`：删除已无调用方的 `timeOfDayGreeting`（含“早上好/中午好/下午好/晚上好”旧问候）。
- 旧来源标签 `"示例"` / `"演示"` / `"公开回放"` / `"真实行程"`：从 UI 代码中清除，统一使用 `SourceLabels.kt` 的“真实采集 / 模拟驾驶 / 模拟数据 / 导入回放（公开回放子标签）”。
- 典型页面实际文案（模拟器截图）：
  - 概览：`今天开得怎么样` → `安静模式 · 只提示高风险`（仅 Quiet）→ `今日摘要` → `开始驾驶` → `本周进度` → `有效行程 1/3`。
  - 行程：`当前驾驶员：…。默认只看真实采集…`；来源 chips 为“全部 / 真实采集 / 模拟驾驶 / 模拟数据 / 导入回放”。
  - 周报空态：`本期暂无数据，完成一次行程后开始统计`。
  - 习惯空态：`完成 3 次行程后，这里会生成习惯分布`。
  - 我的：标题 `我的`，副标题 `账号与偏好`，分组 `个人信息 / 数据与隐私 / 设置 / 关于`。
  - 模拟：`模拟驾驶`、`合成输入 · 6× 回放 · 预览不计入真实统计`、`预览，不计入统计`。

## 3. 复现检索

```powershell
grep -RIn --include='*.kt' '早上好，今天只改一件事\|今天只改一件事\|默认安静，只有该说的时候说\|先建立基线\|先给这一周留个基线\|不需要真车\|同一套分析内核\|只看自己的变化\|不做排名\|还没有周报。先完成一段行程' app/src/main/java core/domain/src/main/kotlin
grep -RInE --include='*.kt' '"示例"|"演示"|"公开回放"|"真实行程"' app/src/main/java
```

在最终代码上两条检索均应返回空；若 `timeOfDayGreeting` 残留则在第一条出现“早上好”。

## 4. 证据

| 文件 | 内容 |
|---|---|
| [27-old-version-before-migration.png](evidence/27-old-version-before-migration.png) | 旧版首页含旧问候/副标题/示例横幅 |
| [28-migrated-after.png](evidence/28-migrated-after.png) | 升级后新首页与新文案 |
| [23-home-quiet-mode.png](evidence/23-home-quiet-mode.png) | 安静模式副标题条件显示 |
| [11-report-empty-driverb.png](evidence/11-report-empty-driverb.png) | 周报空态新文案 |
| [13-habits-empty-driverb.png](evidence/13-habits-empty-driverb.png) | 习惯空态新文案 |
| [04-demo.png](evidence/04-demo.png) | 模拟页新文案/场景 |
| [copy-scan.txt](evidence/copy-scan.txt) | 最终旧句/旧标签检索为空、目标句命中统计 |
