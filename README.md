# 驭见 · Yujian

## 合并版怎么体验

这一版以组员的 Android 工程为主体，保留原有界面、采集、模拟驾驶、事件卡和周报。新增公开道路回放、车距证据核验、分类反馈和法规案例入口。以下步骤全程可在电脑完成。

1. 按下文的构建说明生成调试 APK，然后安装到 Android 模拟器。把 `samples/Yujian-NGSIM-reminders.json` 放进模拟器的 Downloads。从驭见首页点击「导入道路回放」。
2. 在行程详情打开第 12.7 秒的事件。可以核对第 901 帧、前车 102、净间距约 3.29 米和时距约 0.26 秒。向下滑动提交「前车选错了」。同一文件重复导入会保留反馈。
3. 从底部打开「周报」，选择「公开回放」。这一栏只统计公开回放。真实采集和演示分别取数。样本不足时显示记录数和有效跟车时长，满两段且三分钟后才进入同口径比较。
4. 打开「我的 → 导出数据」，保存 Android 的数据文件。在电脑双击 `desktop/启动驭见回放.bat`，点击「载入 Android 反馈」并选择导出的文件。按纠正原因筛选，可回到原始帧。首次使用桌面工具需要安装 `desktop/requirements.txt` 中的依赖。

`samples` 还包含 NGSIM 短时距、正常跟车和 KITTI 道路画面样例。NGSIM 原始轨迹和来源在 `desktop/trajectories`，跟车净距及时间轴在导入时重新核验。KITTI 无法确认车速或车距的记录显示待复核。事件卡内可在停车后查看法规和案例候选。公开轨迹、合成演示和真实采集会标注来源。

合并版暂以回放验证提醒策略。真实采集继续记录设备数据和辅助事件，跟车主动提醒须经测距标定和证据检查。由旧版升级时，Room 保留行程、事件和反馈，重新生成旧画像目标及周报。这两个汇总曾可能使用混合来源。

以下是组员版的原项目介绍。其中测试数字对应当时的版本。

> 别人提醒你「开得怎么样」，我们帮你「改掉一个习惯」。

驭见是一个面向年轻驾驶人的 **Android 驾驶习惯教练**。它不控制车，也不做导航：用手机后摄看路、IMU 看车、定位看场景，判断一次急刹是路口预防性减速、匝道并线还是危险操作；再把重复出现的行为整理成习惯画像，在合适的时间用一句话或一次轻震提醒，并在停车后用事件卡与周报证明有没有变好。

**第一版只做 Android。相机/IMU/事件/画像/时机/周报都在端侧完成；百度定位增强默认开启，可一键关闭，关闭后完全离线。**

![首页](docs/screenshots/03-home.png)

---

## 目录

- [为什么做这个](#为什么做这个)
- [产品亮点](#产品亮点)
- [截图与演示](#截图与演示)
- [技术架构](#技术架构)
- [算法内核](#算法内核)
- [工程与验证](#工程与验证)
- [快速开始](#快速开始)
- [使用方式](#使用方式)
- [项目结构](#项目结构)
- [已知边界](#已知边界)
- [文档索引](#文档索引)

---

## 为什么做这个

大多数驾驶 App 止步于「检测 + 评分」：

- 减速带、井盖、变道都可能被当成急刹/急转，误报逼用户关掉；
- 一个 62 分告诉用户「不好」，却不说哪一脚、为什么、下次怎么办；
- 实时报警打断驾驶，事后报告又记不住；
- 一次给十个指标，用户不知道先改哪个，最后什么都不改。

驭见把链路补全为：

> **感知 → 解释 → 画像 → 时机 → 干预 → 反馈 → 周报 → 下一次行程**

并且刻意做三件事：

1. **默认安静**：先决定什么时候闭嘴，再决定什么时候提醒；
2. **一次只改一个习惯**：初赛只主攻「跟车过近」，其他只记录、不打扰；
3. **可解释、可纠正**：每条事件卡都能点「不准」，纠正会进入下一轮画像。

## 产品亮点

| 能力 | 实现 |
|---|---|
| 行程采集 | CameraX 后摄分析 + 50Hz IMU + GPS，前台服务，锁屏继续 |
| 事件检测 | 急刹 / 急加速 / 急转 / 跟车过近 / 车道偏离，带置信度与颠簸抑制 |
| 场景理解 | 6 状态 HMM（高速 / 城市 / 匝道 / 路口 / 拥堵 / 停车）+ 可选导航上下文覆盖 |
| 视觉 | 纯 Kotlin 车道线检测、地平面/车高融合测距、1D 卡尔曼跟踪、THW/TTC |
| 驾驶行为画像 | 频率、触发场景、个人基线、习惯强度、置信度、趋势、习惯卡 |
| 时机引擎 | 安全内核 + 接受度效用模型；now / prepare / defer / silent，L0–L4 |
| 事件卡 | 发生了什么 / 为什么 / 你做了什么 / 下次怎么做，四键反馈 |
| 周报 | 一个习惯、一次成功、下周一个 if-then；不排名、不羞辱 |
| 隐私 | 原始视频默认不落盘；百度定位增强可关闭；可导出、可删除 |
| 无车演示 | 合成驾驶数据 + 6× 回放，走同一套分析内核 |

## 截图与演示

| 行车中：默认安静 | 风险出现：一句话 | 事件卡：可解释 |
|---|---|---|
| ![](docs/screenshots/05-recording-quiet.png) | ![](docs/screenshots/06-recording-prompt.png) | ![](docs/screenshots/09-event-card.png) |

| 习惯画像 | 周报 | 真机/模拟器采集 |
|---|---|---|
| ![](docs/screenshots/12-habits.png) | ![](docs/screenshots/13-report.png) | ![](docs/screenshots/17-real-recording.png) |

**演示视频（56 秒，6× 回放）：** [docs/demo.mp4](docs/demo.mp4)

更多截图：[docs/screenshots](docs/screenshots)

## 技术架构

```mermaid
flowchart LR
    subgraph Phone["Android 手机"]
        CAM["CameraX 后摄<br/>640×480 @ 5fps"] --> VISION["纯 Kotlin 视觉<br/>车道线 / 前车 / 测距"]
        IMU["IMU 50Hz<br/>加速度 + 陀螺仪"] --> FUSION["姿态融合 + 车辆轴投影"]
        GPS["GPS 1Hz"] --> FUSION
        VISION --> FUSION
        FUSION --> DETECT["事件检测<br/>阈值 + 持续 + 场景 + 置信度"]
        DETECT --> SCENE["场景 HMM<br/>高速/城市/匝道/路口/拥堵"]
        DETECT --> TIMING["时机引擎<br/>安全内核 + 接受度"]
        SCENE --> TIMING
        TIMING --> PROMPT["语音 / 震动"]
        DETECT --> PROFILE["习惯画像"]
        PROFILE --> REPORT["周报"]
        PROFILE --> CARD["事件卡"]
        FUSION --> ROOM[("Room 本地库")]
        PROFILE --> ROOM
        REPORT --> ROOM
    end
    subgraph Optional["可选：百度定位增强"]
        MAP["百度 Location SDK<br/>位置 / 路名 / 道路上下文"] -.-> SCENE
    end
```

### 模块

| 模块 | 职责 | 依赖 |
|---|---|---|
| `:core:domain` | 纯 Kotlin 分析内核：信号、事件、场景、视觉、画像、时机、周报、合成数据 | 无 Android 依赖 |
| `:core:data` | Room 表、DAO、DataStore、仓库、JSON 导出 | Android + `core:domain` |
| `:app` | Compose UI、前台服务、CameraX、TFLite、TTS/震动、演示回放 | 两个 core |

> 关键决策：**把「算法」和「Android」拆开**。`core:domain` 可以在桌面 JVM 上以 47 个单元测试验证，包括合成路面图像上的车道线检测。没有真车时，这是唯一能把算法讲清楚、验证清楚的方式。

## 算法内核

- **姿态与车辆轴**：Android Rotation Vector 优先，Mahony 互补滤波兜底；用 GPS 纵向加速度做最小二乘，自动学习手机安装方向（竖屏、横屏、支架倾斜都行）。
- **事件检测**：幅值 + 持续时间 + GPS 佐证 + 垂向冲击抑制 + 2–4 秒去抖；每个事件带显式置信度。
- **场景 HMM**：6 状态、手工转移矩阵、基于速度/停车占比/曲率/方向变化/坡度的发射模型；在线前向滤波，离线 Viterbi 平滑。
- **视觉**：行级梯度 → 成对边缘跟踪 + 3.5m 车道宽先验 → 鲁棒二次拟合 → 地平面反投影；前车距离由地平面与车高融合，1D 卡尔曼给相对速度、THW、TTC。
- **画像**：每百公里频率、Wilson 下界一致性、时间衰减、场景/时段触发、个人基线；强度与置信度分开。
- **时机**：安全内核（TTC）永远可越级；其余用「风险 × 接受度 − 打扰成本」的效用模型，Beta 后验随四键反馈更新。
- **周报**：只讲主攻习惯，按每百公里比例做趋势，找一次具体成功，给一个 if-then。

详细公式、阈值与验证结果见 [docs/ALGORITHMS.md](docs/ALGORITHMS.md)。

## 工程与验证

| 项目 | 结果 |
|---|---|
| 构建 | `assembleDebug` 成功，APK ≈ 55 MB（含 TFLite 模型） |
| 单元测试 | **47 项全部通过**（信号、事件、场景、视觉、画像、时机、周报、合成端到端） |
| 数据层仪器测试 | **4 项全部通过**（Room 往返、反馈持久化、级联删除、JSON 导出） |
| UI 冒烟测试 | **1 项通过**（MainActivity 首屏渲染） |
| 模拟器 | MuMu Android 15 / API 35，1080×1920，完整走通引导、首页、模拟行程、事件卡、习惯、周报、设置 |
| 真实采集 | 同一模拟器上启动前台服务 → CameraX + IMU + GPS → 50 秒后保存 → 行程详情可读，无崩溃 |
| Demo 视频 | 56 秒完整回放，见 [docs/demo.mp4](docs/demo.mp4) |

复现命令：

```bash
./gradlew :core:domain:test
./gradlew :app:assembleDebug
ANDROID_SERIAL=127.0.0.1:16416 ./gradlew :core:data:connectedDebugAndroidTest
ANDROID_SERIAL=127.0.0.1:16416 ./gradlew :app:connectedDebugAndroidTest
```

## 快速开始

### 环境

- JDK 17
- Android SDK Platform 35、Build-Tools 35+
- Gradle 8.13（仓库自带 wrapper）
- Android 8.0 (API 26) 及以上设备/模拟器

### 构建

```bash
# 指向本机 SDK
echo "sdk.dir=/path/to/Android/Sdk" > local.properties

./gradlew :app:assembleDebug
# 输出：app/build/outputs/apk/debug/app-debug.apk
```

### 安装

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

首次启动会请求定位、相机、通知权限。拒绝相机仍可记录，但事件解释会明确降级。

### 百度定位增强

百度 Location SDK 已接入，AK 通过 `local.properties` 的 `baidu.ak` 注入，**不会提交到仓库**。

- 默认开启，可在设置 → 记录与性能 → 百度定位增强关闭；
- 关闭后完全离线，系统 GPS + 离线场景 HMM 照常工作；
- 目前使用百度定位提升位置、速度、路名与道路上下文；百度导航 SDK 的限速/路口/匝道路型可作为 1.1 增强；
- AK 校验失败、无网络、无对应 ABI 时自动回退系统 GPS，不阻塞行程；
- 隐私说明见 [docs/PRIVACY.md](docs/PRIVACY.md)，AK 申请见 [docs/BAIDU_SETUP.md](docs/BAIDU_SETUP.md)。

## 使用方式

1. **首次引导**：三页说明 → 本地处理同意 → 权限；
2. **首页**：本周主攻习惯、开始真实行程、模拟一次；
3. **模拟一次**：选场景 → 6× 回放 → 看提醒 → 停车后事件卡 → 周报；
4. **真实行程**：开始后锁屏即可，行车中只有语音/震动；长按或返回键结束并保存；
5. **事件卡**：点任意事件，看四段解释，给四键反馈或标记「不准」；
6. **周报**：只看自己的变化，一次成功 + 下周 if-then；
7. **设置**：安静/正常/积极、语音/震动、视频、省电、权限、导出、删除。

## 项目结构

```text
.
├── app/                     # Compose UI、前台服务、CameraX、TFLite、演示
├── core/
│   ├── domain/              # 纯 Kotlin 分析内核 + 合成驾驶 + 47 个测试
│   └── data/                # Room / DataStore / 仓库 / 导出 + 4 个仪器测试
├── docs/
│   ├── ARCHITECTURE.md
│   ├── ALGORITHMS.md
│   ├── DESIGN.md
│   ├── TESTING.md
│   ├── DEMO_SCRIPT.md
│   ├── PRIVACY.md
│   ├── ROADMAP.md
│   ├── EVALUATION.md
│   ├── demo.mp4
│   └── screenshots/
├── dist/                    # 本地构建产物（不入库，见「交付物」）
└── gradle/                  # version catalog + wrapper
```

## 已知边界

- **没有真车路测**：算法在合成数据 + 模拟器上验证；真实道路阈值需要上车标定（见 `docs/TESTING.md` 的真机清单）。
- **单目测距是估计值**：事件卡会写「约 X 米」「估计距离」，并给视觉置信度；低置信度事件只记录、不提醒。
- **场景是离线推断**：没有地图 Key 时，匝道/路口识别会有误差，界面会标注「路型未知」。
- **百度定位已接入，导航 SDK 未接入**：位置/路名/道路上下文已接；限速、路口、匝道等导航 SDK 数据留到 1.1。AK 申请材料见 `docs/BAIDU_SETUP.md`。
- **高德未接入**：Adapter 预留。
- **MuMu 模拟器状态栏图标**：框架层已确认 `LIGHT_STATUS_BARS` 生效，MuMu 覆盖层仍显示白色图标；真机不受影响。
- **视频录制**：代码支持 CameraX VideoCapture，视频默认关闭；模拟器上未做稳定性验证。

## 交付物

| 文件 | 说明 |
|---|---|
| 源码 | 本仓库；`./gradlew assembleRelease` 可复现构建 |
| [`docs/demo.mp4`](docs/demo.mp4) | 56 秒 6× 回放演示 |
| [`docs/screenshots`](docs/screenshots) | 22 张最终截图 |

安装包（Release APK 约 50 MB）体积过大，不随仓库分发：请本地构建，或从 Releases 页面下载。

1.0.0 构建产物的 SHA-256（用于校验本地构建结果）：

```text
Release: 8B5E542881115B95DCA0694D6A536E130AADC0CA9CBC3242C11EC0336C4F1552
Debug  : E8ED7F0FFAA46D964901291C02340EDE61E1396F2C96EC462AA30F26C089E087
```

> Release 包使用项目专用 `keystore/yujian-release.jks` 签名（本地文件，不入库）。请备份 keystore 和密码；丢失后无法用同一 SHA1 更新已上架应用。签名信息见 [docs/BAIDU_SETUP.md](docs/BAIDU_SETUP.md)。

## 百度地图 AK 申请

直接填写：

| 字段 | 值 |
|---|---|
| PackageName | `com.yujian.drive` |
| 开发版 SHA1 | `71:54:DC:D4:25:1E:69:60:65:5A:A8:03:F7:A2:27:5A:CC:76:D7:8B` |
| 发布版 SHA1 | `51:89:76:AE:5B:46:E4:4D:4D:4D:27:26:28:F2:12:4A:32:48:A2:C6` |

完整步骤、SDK 选择、AK 写入位置见 [docs/BAIDU_SETUP.md](docs/BAIDU_SETUP.md)。拿到 AK 后发给开发者，或写入 `local.properties` 的 `baidu.ak=`。

## 文档索引

- [架构与工程](docs/ARCHITECTURE.md)
- [算法与验证](docs/ALGORITHMS.md)
- [设计系统与界面](docs/DESIGN.md)
- [测试报告](docs/TESTING.md)
- [90 秒演示脚本](docs/DEMO_SCRIPT.md)
- [隐私与安全边界](docs/PRIVACY.md)
- [百度 AK 申请与接入](docs/BAIDU_SETUP.md)
- [路线图](docs/ROADMAP.md)
- [与方案书/里程碑的对应](docs/EVALUATION.md)

---

**驭见不是自动驾驶，也不替代你的注意力。行车中只看路，不要看屏幕。**
