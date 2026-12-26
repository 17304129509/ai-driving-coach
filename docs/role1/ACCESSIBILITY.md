# 角色1 可访问性与显示检查

环境：MuMu 模拟器，Android 15（SM-S9260 设备配置），横屏 1920×1080、竖屏 1080×1920；深色/浅色；系统字号 1.0 与 1.3。未安装 TalkBack，未连接真机。

## 1. 已验证内容

| 项目 | 结果 | 证据/做法 |
|---|---|---|
| 五底栏可达且可识别 | 通过 | `MainActivitySmokeTest`、`Role1NavigationTest.fiveRootEntriesRenderAndSwitch`；UIAutomator 文本层级包含“概览/行程/习惯/周报/我的” |
| 底栏选中语义 | 通过（代码 + 测试） | `Modifier.selectable(selected, role = Role.Tab)`；重复点击当前 tab 在 `navigateTab` 中直接 return，不新建页面 |
| 标题/分组语义 | 通过（代码 + UI 树） | 页面标题、节标题、用户档案分组使用 `semantics { heading() }` |
| 图标/操作名称 | 通过（UI 树） | 返回、分享、设置、报告周期滑动条、AI 开关、保存视频等均暴露可读名称；AI 开关在 UI 树中 `enabled=false` |
| 大字布局 | 通过（首页） | 系统字号 1.3，横屏与竖屏首页截图：`25-home-large-font.png`、`26-home-portrait-large-font.png`；无横向遮挡/文字裁切 |
| 深色与浅色 | 通过（首页/主要流程） | 深色主截图；浅色首页 `24-home-light.png`；切换 `cmd uimode night no/yes` 后重新渲染 |
| 横屏与竖屏 | 通过（首页；页面使用可滚动 LazyColumn） | `26-home-portrait-large-font.png`；实践路径在竖屏下仍可滚动；所有详情/表单为纵向滚动容器 |
| 来源与预览区分 | 通过 | 真实采集/模拟驾驶/模拟数据/导入回放标签；PREVIEW 徽标“预览，不计入统计”；无颜色单一依赖（文字+颜色） |
| 失败/空态可读 | 通过（语义与流程） | `ErrorState` 含标题、原因与“重试”按钮；空态不再用 0 冒充无数据 |
| 首次提示可关闭/帮助可重看 | 通过 | Home `首次使用提示` + “知道了” 写入 `yujian_first_run`；HelpScreen 提供同组提示 |
| 记录页无底栏/无切换入口 | 通过 | `YujianNavHost` 在非 IDLE/非根路由隐藏底栏；`RecordScreen` 返回触发停止确认；`ProfileViewModel`/`StartDriveViewModel` 在操作层拒绝记录中切换 |

## 2. 屏幕层级检查（UIAutomator）

- 概览：`今天开得怎么样`、`安静模式 · 只提示高风险`（仅安静模式）、`今日摘要`、`开始驾驶`（按钮）、`本周进度`、`有效行程 N/3`。
- 我的：`我的`、`账号与偏好`、`个人信息`、“数据与隐私”、“设置”、“关于”；档案摘要/列表按钮均有文字名称；删除对话框中数量可读。
- 开始驾驶：`开始驾驶`、`选择驾驶方式…`、定位/相机“已授权/未授权”、`开始真实行程`、`模拟驾驶`、`导入回放`。
- 行程：来源、日期、事件 chips 及搜索框可读；PREVIEW 徽标、采集缺项文字存在。
- 周报：`真实采集/模拟数据/导入回放` 来源 chips；空态/缺项/加载/错误替换整块内容，不会在失败后留下 0 指标。
- 习惯：`有效行程 N/3`、`本次未采集前车画面`（带“设备检查”按钮）、`无法判断的类型` 及其类别行。

## 3. 尚未完成/待测

| 项目 | 状态 | 原因 |
|---|---|---|
| TalkBack 逐页朗读顺序与焦点恢复 | **待测** | 当前模拟器未安装 TalkBack 包；仅用 UIAutomator 验证可访问名称/状态，并用 Compose 语义测试验证入口/可点性。需要安装 TalkBack 的模拟器或真机复核 8 条读屏路径 |
| 真机横屏/竖屏 | **待测** | 本轮环境只有 MuMu 模拟器；模拟器结果与真机结果分开记录 |
| 读屏下的 200% 系统字号 | 部分验证 | 已验证 1.3 倍系统字号首页/竖屏；TalkBack 同时启用的大字号朗读顺序待测 |
| 公共组件替代 default 语义的补充 | 待复核 | 按钮文字可读，但个别装饰性图标未提供内容描述（如卡片内场景图标），不承载唯一信息 |

## 4. 复现命令

```powershell
# 模拟器上的角色1导航/入口测试
$env:ANDROID_SERIAL='127.0.0.1:16416'
.\gradlew.bat :app:connectedDebugAndroidTest --console=plain
# 静态检查
.\gradlew.bat :core:domain:test :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

截图：`evidence/24-home-light.png`、`evidence/25-home-large-font.png`、`evidence/26-home-portrait-large-font.png`、`evidence/23-home-quiet-mode.png`。
