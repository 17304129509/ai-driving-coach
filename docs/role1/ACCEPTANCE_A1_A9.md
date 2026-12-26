# 角色1 验收记录（A1 / A9 与回归）

日期：2026-12-25 ～ 2026-12-26
基线：`master@4b21e4b` + 角色1迭代工作区改动（未提交）
设备环境：MuMu 模拟器 Android 15（设备型号 SM-S9260，配置 1080×1920，运行横屏 1920×1080；另测竖屏 1080×1920、系统字号 1.3、浅色/深色）。无已连接真机，未安装 TalkBack。
构建环境：Windows，JDK 17.0.12，Gradle 8.13，compileSdk/targetSdk 35，minSdk 26。

## 1. 检查命令结果

| 命令 | 结果 | 证据 |
|---|---|---|
| `.\gradlew.bat :core:domain:test` | 48 tests / 10 suites，0 失败 | `core/domain/build/test-results/test/TEST-*.xml` |
| `.\gradlew.bat :app:testDebugUnitTest` | 7 tests / 2 suites，0 失败 | `app/build/test-results/testDebugUnitTest/TEST-*.xml` |
| `.\gradlew.bat :app:assembleDebug` | BUILD SUCCESSFUL | `app/build/outputs/apk/debug/app-debug.apk` |
| `.\gradlew.bat :app:lintDebug` | BUILD SUCCESSFUL；0 errors / 25 warnings（25 项均为既有/依赖/目标版本类 warning） | `app/build/reports/lint-results-debug.*` |
| `ANDROID_SERIAL=127.0.0.1:16416 .\gradlew.bat :core:data:connectedDebugAndroidTest` | 6 tests，0 失败（MuMu） | `build-data-androidtest.log` |
| `ANDROID_SERIAL=127.0.0.1:16416 .\gradlew.bat :app:connectedDebugAndroidTest` | 4 tests，0 失败（MuMu） | `build-app-androidtest-final.log` |
| `.\gradlew.bat :app:assembleRelease` | BUILD SUCCESSFUL；签名校验为 v2，同一项目签名证书 | `dist/yujian-1.0.0-role1-iteration-release.apk` |

最终 APK：

- Release：`dist/yujian-1.0.0-role1-iteration-release.apk`，51,056,355 bytes，SHA-256 `67f9b1aa449cf0178be17abc2332154adbed466f81392fedef22681db5e68fae`。
- Debug：`dist/yujian-1.0.0-role1-iteration-debug.apk`，59,319,949 bytes，SHA-256 `d9c63adddb9c79162afae21bd0f2bf2672e90ab3723f522a7008357adee3f86f`。
- 证据摘要：`docs/role1/evidence/final-build.txt`。

新增测试：

- `app/src/test/.../SourceLabelsTest.kt`：来源标签映射、预览标注、非真实来源判定。
- `app/src/test/.../TripUiTest.kt`：有效行程口径、采集缺项、搜索、本地日期。
- `core/data/src/androidTest/.../Role1OwnershipTest.kt`：owner 隔离；重复导入保留反馈；不同驾驶员同文件独立 ID；非法导入字段级错误。
- `app/src/androidTest/.../Role1NavigationTest.kt`：五入口切换；概览 → 开始驾驶 → 模拟驾驶两次点击；行程来源筛选跨 Tab 保留。
- `MainActivitySmokeTest.kt`：兼容首次安装引导与升级后概览首屏。

## 2. A1 验收

| 编号/场景 | 输入与操作 | 实际结果 | 状态 | 证据 |
|---|---|---|---|---|
| A1 五入口 | 从概览逐个进入五个底栏入口 | 概览/行程/习惯/周报/我的均可进入，标题与内容正确；测试断言通过 | 通过 | `evidence/01-overview.png`、`Role1NavigationTest.fiveRootEntriesRenderAndSwitch` |
| A1 两次点击（真实） | 概览点“开始驾驶”→开始页点“开始真实行程” | 第 1 击进入开始页（当前驾驶员默认选中）；第 2 击进入权限/设备检查后开始记录，权限授权不计入点击 | 通过 | `evidence/03-start-drive.png`、`evidence/17-recording-no-camera.png` |
| A1 两次点击（模拟） | 概览“开始驾驶”→开始页“模拟驾驶” | 进入模拟驾驶场景页，两次点击内；“预览，不计入统计”可见 | 通过 | `evidence/04-demo.png`、`Role1NavigationTest.overviewToStartDriveThenDemoWithinTwoTaps` |
| A1 两次点击（导入） | 概览“开始驾驶”→开始页“导入回放”→选 JSON | 打开文件选择器（文件选择不计点击）；导入成功进入行程详情 | 通过 | `evidence/05-imported-trip.png` |
| A1 返回保留筛选 | 行程筛选“导入回放”→打开详情→返回；切到概览再回行程 | 仍为“导入回放”筛选，仍为 1 条 KITTI 行程 | 通过 | `evidence/08-trip-list-filter-preserved.png`（及切 tab 后 UI 树） |
| A1 双驾驶员隔离 | 创建 DriverB 并切换；DriverB 打开行程 | DriverB 的行程列表无默认驾驶员的真实/导入记录；切回后默认驾驶员数据仍在 | 通过 | `evidence/10-profile-switched-driverb.png`、`Role1OwnershipTest` |
| A1 重复导入 | 同一文件对同一驾驶员导入两次 | 第二次返回 `Existing`，打开旧记录，原反馈保留；不同驾驶员同文件得到不同 ID | 通过 | `Role1OwnershipTest.duplicateImportKeepsFeedbackAndDifferentOwnersGetSeparateIds` |
| A1 导入失败 | 非法 JSON | 返回 `Invalid(field, reason)`；不写入；UI 字段级错误弹窗 | 通过 | `Role1OwnershipTest`；`StartDriveViewModel` 分支；未做人工损坏文件点击（逻辑/测试覆盖） |
| A1 无档案恢复 | 删除最后一名驾驶员；或清空后从概览点创建档案 | 清空后进入“我的”并自动打开新建表单（新建后不再自动弹）；从概览也可进入创建，填写后恢复可用 | 通过 | `evidence/29-no-driver-create.png` |
| A1 记录中禁止切换 | 记录中（前台服务） | 记录页全屏无底栏/无切换入口；`BackHandler` 打开结束确认；`ProfileViewModel`/`StartDriveViewModel` 在非 IDLE 拒绝切换/改档 | 通过（UI 路径 + 代码/VM 校验；未做横向并发注入） | `evidence/17-recording-no-camera.png` |
| A1 删除确认与取消 | 打开档案删除对话框，点取消 | 显示行程/媒体/练习数量与不可恢复提示；取消后档案和数据保留；删除其他档案自动切换 | 通过 | `evidence/16-delete-profile-dialog.png`；实测删除 3 个档案后自动新建页 |
| A1 导出 | 我的→导出数据 | Documents 目录写入 42,614 bytes JSON（含 7 段模拟数据）；MuMu 下载 provider 不可写时回退到 MediaStore Downloads 并提示实际文件名 | 通过（MuMu 的 DownloadStorageProvider 有系统 URI 授权问题，已回退） | 本次实测；`ProfileScreen.saveJsonToDownloads` 回退分支；未在真机复测 |
| A1 无主按键旧入口 | 概览检查 | 无最近列表、无导入按钮、无问候/主攻卡；仅三块 | 通过 | `evidence/02-overview-tip-dismissed.png` |
| 迁移 | 旧 `yujian-1.0.0-debug.apk` 首启完成引导并生成 7 段模拟数据 → 覆盖安装新 debug | 新版本正常启动；默认档案“本机驾驶员”；“行程 7 段 · 模拟数据 7 段”保留；无崩溃 | 通过 | `evidence/27-old-version-before-migration.png`、`evidence/28-migrated-after.png`、实测“我的”计数 |

## 3. A9 验收

| 项目 | 实际结果 | 状态 | 证据 |
|---|---|---|---|
| 七处文案替换 | 旧句检索为空；旧版首页对照见迁移截图；新句在概览/空态/我的出现 | 通过 | `COPY_AUDIT.md`、`27-old-version-before-migration.png`、`28-migrated-after.png` |
| 安静模式副标题条件 | 切到“安静”后 Home 显示“安静模式 · 只提示高风险”；切回“正常”后消失 | 通过 | `23-home-quiet-mode.png`、切换正常后的 UI 树 |
| 有效进度 0/3、1/3、3/3 | 空档案/3 次无摄像头有效行程/模拟数据视图分别显示 N/3；未满 3 单列 | 通过 | `13-habits-empty-driverb.png`、`evidence/20-habits-missing-types.png` |
| 缺摄像头证据 | 关闭相机权限、只留定位；录制并保存 35 秒以上；习惯页显示“本次未采集前车画面”与“设备检查” | 通过 | `17-recording-no-camera.png`、`18-habits-missing-camera.png` |
| 满 3 段但某类无样本 | 3 段无相机有效行程：仅“跟车过近/车道偏离”显示“无法判断”；不把其他类别写成 0 或统一无法判断 | 通过 | `20-habits-missing-types.png`（只列两行） |
| 周报空态 | 无真实行程的 DriverB：显示“本期暂无数据，完成一次行程后开始统计” | 通过 | `11-report-empty-driverb.png` |
| 周报来源隔离 | 切到“模拟数据”无数据 likewise 空态；切回真实来源不混合；来源 chips 标签为真实采集/模拟数据/导入回放 | 通过 | `12-report-demo-driverb.png`、`Role1NavigationTest` |
| 周报加载/失败/0 分流 | 加载使用 LoadingState；异常 ErrorState+重试；无有效观测列出缺项；只有有效观测才渲染报告/0 | 通过（代码路径与 UI 空态/缺项验证；异常注入未在设备上人工构造） | `ReportViewModel.kt`、`ReportScreen.kt` |
| 周报定位事件 | 周报“导入回放”下“本期事件”6 条；点第一条进入行程详情并自动打开第 372 帧事件卡 | 通过 | `21-report-replay-events.png`、`22-report-to-event.png` |
| 来源统一 | 行程/详情/周报/模拟/我的计数全部使用新标签；旧标签字符串 grep 为空 | 通过 | `SourceLabels.kt`、`COPY_AUDIT.md` |
| 首次提示关闭/帮助重看 | 概览首次提示点“知道了”后消失；帮助页固定展示四条首次提示 | 通过 | `02-overview-tip-dismissed.png`、`15-help.png` |
| 帮助/设置 AI 状态 | 帮助页说明本地模型与 AI 生成服务未接入；我的设置中 AI 开关为 disabled，副标题标注“保存值”和“未生效” | 通过 | `15-help.png`、UI 树 `enabled=false` |
| 浅色/深色/大字/竖屏 | 深色主流程、浅色首页、1.3 系统字号首页、竖屏 1080×1920 首页均正常可读 | 通过（只验证首页；详情表单逐页 TalkBack 待测） | `24-home-light.png`、`25-home-large-font.png`、`26-home-portrait-large-font.png` |
| 读屏 | 可访问文本/按钮、heading、Tab role、禁用状态在 UI 树/语义测试中可查；TalkBack 包未安装 | **部分通过/待测** | `ACCESSIBILITY.md` |

## 4. 回归检查

- 重复导入同一文件：保留首次反馈；重复 ID 全局检查已修复（`containsAnyTrip`）。
- 清除模拟数据：只删当前 owner 的 DEMO/PREVIEW，真实记录保留（`DemoViewModel.clearSamples`、`ProfileViewModel.clearDemoData`）。
- 记录中锁定档案：`ProfileScreen` UI 禁用 + `ProfileViewModel.rejectIfLocked` + `StartDriveViewModel` 检查 + 记录页全屏无底栏。
- 删除最后一名驾驶员：自动进入新建表单；新建后不会二次弹出（已实测）。
- 切换驾驶员：`key(activeDriverId)` 重建 NavHost，旧列表/旧详情/筛选/返回栈清空；五个页签跟随 active driver 重新取数。
- 导出回退：MuMu 的 Downloads provider 写入失败后自动使用 MediaStore Downloads 并提示实际文件名。
- 旧文案/旧标签检索：见 `COPY_AUDIT.md`，最终应为空。

## 5. 待测与边界

- TalkBack 实测（当前模拟器无 TalkBack，且无真机）——待测，需真机/带 TalkBack 模拟器复核 8 条读屏路径。
- 报告周期 1–30 天的完整“近 N 天”重算仍依赖 3 号报告接口；角色1已按驾驶员持久化并展示设置，当前周报保持自然周并在页面说明，不伪造近 N 天指标。
- AI 生成服务、百度导航 SDK 限速/路型、高德 Adapter 未接入，按角色边界显示禁用/本地模板；恢复入口与接口字段已在 `DATA_CONTRACT.md` 固定。
- Q01/Q02/Q06/Q08/Q11/Q12/Q13/Q15/Q17/Q18/Q19/Q24 原始问题描述未在仓库提供；未编造通过结果，待清单提供后逐项补充。
