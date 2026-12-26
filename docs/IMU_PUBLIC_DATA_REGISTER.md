# M17/A7 公开 IMU 数据登记与筛选记录

核对日期：2026-12-19。目的：按项目文档要求（手机 IMU、许可可核对、保留时间、
事件起止、按整段行程划分、只报告数据支持的类别、视频/轨迹不能替代手机 IMU 真值）
筛选可公开使用的数据。**本表不把公开数据或合成数据写成自采验收结果。**

## 结论摘要

- 目前真正有**手机 IMU 事件级标签**（急刹/急转）的可用数据仍只有 **Zenodo 6570972**（1 名驾驶员、3 段行程、169 事件；CC BY 4.0）。
- **BYD**（CC BY 4.0）继续作为车规急刹/变道补充，但不是手机数据。
- 没有发现新的、许可清晰的**手机事件级急刹/急转 + normal** 公开数据。
- 减速带/坑洼方面，**RoadSens-4M**（事件起止、normal/bump/pothole，官方 CC BY 4.0）已通过作者本人的 Kaggle 镜像取得 96 个 session 的 combined 子集，并完成第一轮 A7 刹车误报预研：Bump 区间急刹事件阈值法 2 次、Zenodo 手机 3 类候选模型单独 5 次、阈值+候选模型并行 2 次，未下降。Kaggle 镜像许可字段 Unknown、且不是官方 103 session 完整版，正式验收前必须用官方数据核对/重跑。**CRAWDAD jiit/accelerometer** 已于 2026-12-19 下载 4 个压缩包（免费 IEEE 账号）并解压体检：40 traces，但只有加速度计、无陀螺仪/姿态，采样率因 trace 而异，缺少官方逐条行程的车辆/安装元数据，Marker 表头/字段数不一致且部分 Marker 文件重复；**不能用于 M17 四通道模型或 A7 主验收，只能留作辅助路况/流程研究**。**RoadSense** 虽为 CC BY 4.0，但 IEEE DataPort 页面标为 **Standard Dataset**，登录后可能还需要订阅/机构权限；未取得。
- **STRIDE**（CC BY 4.0）已下载核验，但原始发布只有**会话级标签**（Aggressive/Standard/Slow/Bump/Pothole），**没有逐事件起止时间**；不能直接作为 A7 事件级证据，只能做辅助/流程研究。
- 最终仍建议等条件允许时补 3–5 人手机实采（可以坐亲友或网约车，不一定自己开车）；
  没有实采时，A7 的自采项按文档保持“待测”。

## 已采用/已下载

| 数据 | 许可（核对来源） | 传感器/采样/驾驶员 | 标签粒度 | 当前用途与边界 |
|---|---|---|---|---|
| [BYD BMI160](https://doi.org/10.5281/zenodo.20807506) | CC BY 4.0（Zenodo） | 车规 BMI160；约 20 Hz；10 段行程 | 急刹 56、变道 48，事件区间 | 已发版资产 BYD v2；车规域，不能替代手机 |
| [Zenodo Driving Events Dataset](https://doi.org/10.5281/zenodo.6570972) | CC BY 4.0（Zenodo） | 小米 Redmi Note 8 Pro，仪表台横屏；约 400 Hz → 50 Hz；1 名驾驶员、3 段行程 | 169 个事件起止：急刹 22、急转 48、变道 52、急加速 21、非激烈 26 | 手机 3 类预研；急刹召回 86.4%（未到 90%），精确率 15.6%；无减速带/坑洼 |
| [STRIDE Telemachus](https://doi.org/10.5281/zenodo.19609053)（原始：[Figshare 25460755](https://figshare.com/articles/dataset/25460755)） | CC BY 4.0（Zenodo，继承原始）；本机已下载 Parquet 并核对 SHA256 | Xiaomi POCO X2，仪表台中央；100 Hz 加速度/陀螺仪/磁力计，1 Hz GPS；23 段（6 驾驶风格 + 17 道路异常），原始元数据 3 名驾驶员 | **会话级**：Aggressive/Standard/Slow、Bump/Pothole；无逐事件 start/end | 仅作道路异常辅助/流程研究，**不能作 A7 事件级证据** |
| [RoadSens-4M](https://doi.org/10.6084/m9.figshare.30341143)（作者 Kaggle 镜像：[combined](https://www.kaggle.com/datasets/shaikhgolamrabbani/combined)） | 官方数据许可 **CC BY 4.0**（DataCite，2026-12-18 核对）；Kaggle 镜像许可字段 **Unknown**；Figshare 对当前环境 403 | Samsung Galaxy S24，挡风玻璃安装；100 Hz 加速度/陀螺仪/姿态/GPS；镜像 96 个 session（缺 3/9/37/49/75/87），原始 572,820 行、约 5,735.7 s；官方论文描述 103 sessions / 1,034,526 行，完整版未取得 | **事件级**：Bump 199、Pothole 149、normal；无急刹/急转标签 | A7 减速带/坑洼刹车误报公开预研；结果 `docs/imu_roadsens_report.json`，**未进入发版模型** |
| [CRAWDAD jiit/accelerometer](https://doi.org/10.15783/C76K58) | CC BY 4.0（IEEE DataPort Open Access，免费 IEEE 账号）；本机已下载 4 个 tar.gz（约 46 MB） | Android 加速度计（**无陀螺仪/姿态**）；40 traces；论文汇总 22 名驾驶员、5 类车辆、678 km、4 部手机；Marker 约 12.7–90.9 Hz，Measurer 约 15.2–50 Hz，各 trace 不同 | Marker.csv 事件标记：早期 5 个 trace 为 Speedbreaker/Pothole，其余为 Event1/Event2；只有时间点/按键段，**不是连续事件起止区间**；仅早期 trace 有少量 Pothole | 2026-12-19 已下载体检；无官方逐条车辆/安装元数据，不能用于 A7 主验收/当前四通道模型；见下节，仅辅助 |

## 下载状态与补下载说明（优先顺序）

### 1. RoadSens-4M 官方版（已用作者镜像做预研，官方版仍待补）

- 数据 DOI：[10.6084/m9.figshare.30341143](https://doi.org/10.6084/m9.figshare.30341143)
  - **数据集许可 CC BY 4.0**（2026-12-18 用 DataCite 的 rightsList 核对）。
    对应论文的 CC BY-NC-ND 是**论文许可**，不等同于数据集许可；数据使用以数据 DOI 为准。
- 文章：RoadSens-4M: A Multimodal Smartphone & Camera Dataset for Holistic Road-way Analysis.
- 手机：Samsung Galaxy S24，挡风玻璃安装；传感器含加速度、陀螺仪、磁力计、重力、姿态、GPS、气压；
  约 >100 Hz，同步到 100 Hz；103 个 session、8 天、375.5 km（具体驾驶员数公开元数据未标注）。
- 标签：每个 session 的注释 CSV，含 normal / bump / pothole 的**起止时间**；
  标注由观察者现场按钮 + 4K 视频核对；没有急刹/急转标签。
- 访问：Figshare 数据页 [RoadSens-4M Dataset](https://figshare.com/articles/dataset/RoadSens-4M_Dataset/30341143)（DOI 会指向最新版本）；Figshare 对当前运行环境返回 403，需在浏览器打开（必要时换网络）。**我们只需要其中 `Combined CSV with GIS and Weather Data.zip`**（搜索结果中该文件约 108.44 MB，以页面当前版本为准），不需要 Raw Data/视频（数据量很大）。如果页面要求登录，用免费 Figshare 账号；Figshare 账号与 IEEE DataPort 账号不通用。
- 本机已取得：作者本人在 Kaggle 上传的 `combined` 镜像（`shaikhgolamrabbani/combined`）。
  本地 `E:\project\JS\datasets\roadsens4m\combined_kaggle.zip` 与解压目录
  `E:\project\JS\datasets\roadsens4m\combined\`（96 个 session CSV + `99.csv` 汇总）。
  **Kaggle 许可字段是 Unknown，且缺官方 103 session 完整版**；因此只能作为第一轮公开预研，
  正式 A7 使用前应从官方渠道下载 CC BY 4.0 版本并复核。
- 第一轮预研（2026-12-19）：用手机姿态把 totalAcceleration 转到 App 车辆坐标，Bump/Pothole
  用原始起止时间按整段 session 评估；模型按 App 的 0.5 s 推理节拍。结果：Bump 区间急刹事件
  阈值法 2 次、Zenodo 手机候选模型单独 5 次、阈值+候选模型并行 2 次；Pothole 分别为 3、1、3。
  **A7 减速带误报没有下降**。结果文件 `docs/imu_roadsens_report.json`，脚本
  `tools/imu/prepare_roadsens4m.py`、`tools/imu/evaluate_roadsens4m.py`。
- 边界：RoadSens 没有急刹/急转标签，Bump/Pothole 是路面标签而非急刹真值；该数据不能测
  急刹召回，也不能替代自采 3–5 人 × 15 分钟的手机数据。短片段、速度偏低，阈值基线很小，
  不能把 2 次 Bump 误报的对照外推为自然驾驶结论。combined CSV 没有驾驶员/原始行程 ID，
  只能按 session 给出临时 fold；本轮未用于训练，也不能直接充当正式验收集。

### 2. CRAWDAD jiit/accelerometer（2026-12-19 已下载体检；辅助，不用于 A7）

- DOI：[10.15783/C76K58](https://doi.org/10.15783/C76K58)
- 许可：**CC BY 4.0**（IEEE DataPort 页面与 DataCite）。
- 内容：Android 手机加速度计；22 名驾驶员、5 种车辆（含汽车、公交、自动/三轮人力车、摩托）、
  678 km、40 traces；Marker.csv 提供 speed breaker 类型 1/2 的时间标记（部分早期 trace 还有 Pothole）。
- 访问：IEEE DataPort 标为 Open Access，**要免费 IEEE 账号并登录**；四个 tar.gz 合计约 46 MB；已下载到 `E:\project\JS\datasets\crawdad_jiit\`，解压到其 `extracted\` 下，另存了 IEEE README 和 NSDR 2012 论文 PDF。
- 页面：[CRAWDAD jiit/accelerometer](https://ieee-dataport.org/open-access/crawdad-jiitaccelerometer)；四个文件为 `accelerometer-1.tar.gz`（4.64 MB）、`accelerometer-2.tar.gz`（10.58 MB）、`accelerometer-3.tar.gz`（14.78 MB）、`accelerometer-4.tar.gz`（16.35 MB）。
- 体检结果：4 个压缩包解出 40 个 trace，每个 trace 有 `Marker.csv` 与 1–3 个 `Measurer*.csv`。Marker 约 12.7–90.9 Hz、Measurer 约 15.2–50 Hz；Marker 字段格式多变（有的表头 7 列、数据 8 列，末两列为 GPS；末尾还有 `notes` 行），部分 Marker 文件在多个 trace 编号中重复（如 20/21、22/23、25/26）。Marker 事件语义也分两套：早期 5 个 trace 为 `Speedbreaker`/`Pothole`，其余为 `Event1`/`Event2`；没有急刹/急转标签。
- 决定性局限：**只有加速度计，无陀螺仪和姿态；GPS 只在部分 trace/部分 measurer 中有效；官方没有逐条 trace 的车辆类型、驾驶员和手机安装位置元数据**，只有文件末尾的自由文本备注（可能含驾驶员姓名、路线、手机放置位置等个人信息，不应再分发/提交）。不同 measurer 的安装位置从口袋、包里到仪表台都有，且车辆混有公交、汽车、自动/人力三轮车、摩托；因此无法稳定还原 App 的四通道车辆坐标，也无法按车辆类型做可靠的汽车子集。
- 结论：数据许可和事件标记可用，但**不满足 M17/A7 同一流水线对比的条件**，不能替代 RoadSens、Zenodo 或自采；本轮仅完成下载、解压、字段与事件格式体检，不训练、不计入 A7。后续若做独立的“速度带检测”辅助研究，可按 trace 分组再整理，但不应冒称 App/A7 证据。

### 3. RoadSense（事件级路况标签）

- DOI：[10.21227/3j8p-dc32](https://doi.org/10.21227/3j8p-dc32)
- 许可：**CC BY 4.0**（IEEE DataPort 页面）。
- 内容：手机 IMU（加速度/陀螺仪/GPS）+ OBD-II CAN + 前向视频；车辆 2017 Mitsubishi Pajero，
  手机 Samsung Galaxy S20 FE；`events.csv` 为人工路况事件标签（lsb 长减速带、sb 减速带、
  line 减速标线、rampdown 坡道过渡），与日志同时间戳；42.1 MB zip。
- 访问：页面：[RoadSense: Mapping road surface using crowdsource data](https://ieee-dataport.org/documents/roadsense-mapping-road-surface-using-crowdsource-data)。**Standard Dataset**，登录后可能要求 IEEE DataPort 订阅或机构权限；免费账号不一定能下载。文件为 `RoadSense_0.zip`（42.1 MB）。
- 说明：视频用于人工标注，手机 IMU 才是检测输入；这符合“视频不能替代手机 IMU 真值”的要求。
  但它同样没有急刹/急转标签，本数据集内的事件也不一定是自然的城市驾驶路况。
- 计划用途：补充减速带/坑洼误报测试；具体 session 数和驾驶员数待下载后核对。

## 已核对但不采用

| 数据 | 原因 |
|---|---|
| [4TU “Using mobile devices for driving test assessment”](https://doi.org/10.4121/3bb2f535-59ec-426c-b69a-e113810543b2) | CC BY 4.0，但只有 9 次驾驶测试的**驾驶风格级**标签（cautious/normal/aggressive），没有事件起止；不适合事件模型 |
| Mendeley “Driver Behavior Detection Using Smartphone” | CC BY 4.0；约 50 Hz、3 名驾驶员，但标签只到行程/驾驶风格级，无事件时间 |
| [Harvard Dataverse Driving Events](https://doi.org/10.7910/DVN/F5JZHF) | CC0；约 10 Hz，机动段/无 normal 类别；已试过弱标签事件化，效果差，不用于 3 类模型 |
| PVS Datasets（UFSC，100 Hz，含减速带/转弯） | CC BY-NC-ND 4.0，禁止改编/非商用；不用于训练/发版 |
| DriverBehaviorDataset (GitHub) | 仓库无明确 LICENSE（论文 CC BY 4.0 不等同于数据许可）；排除 |
| UAH-DriveSet | 自定义学术/非商用许可；排除 |
| [RSC Dataset](https://doi.org/10.21227/4483-3484) | CC BY 4.0 但 IEEE DataPort **Standard Dataset** 需要订阅；当前不可取 |
| [RSC-IoT](https://doi.org/10.21227/jk8r-sx32) | 是 MPU-6050 + ESP32，不是手机；且需订阅 |
| SafeDrive-Sim / 其他合成数据 | 合成数据；按文档只能做流程/回放，不能作 A7 验收 |

> 注：上表只排除“已明确不允许/不可下载/粒度不匹配”的来源；论文许可与数据许可分开核对。

## 本地位置与下一步

- 已有本地数据：
  - `E:\project\JS\datasets\byd`
  - `E:\project\JS\datasets\driving_events_zenodo`
  - `E:\project\JS\datasets\stride`（含 `stride-telemachus.parquet`、`manifest.yaml`、README、SHA256SUMS）
  - `E:\project\JS\datasets\roadsens4m\combined_kaggle.zip`、`combined\` 与 `PROVENANCE.txt`（作者 Kaggle 镜像；zip SHA256 `05d3c8...7837`；96 sessions，缺 3/9/37/49/75/87；**不是官方完整版**）
  - `E:\project\JS\datasets\crawdad_jiit\accelerometer-1..4.tar.gz`、`extracted\trace1..trace40\`、`jiit-accelerometer-readme.txt`、`nsdr12-final11.pdf`、`PROVENANCE.txt`
- 目标下载位置：
  - RoadSens-4M 官方完整版：`E:\project\JS\datasets\roadsens4m\`
  - RoadSense：`E:\project\JS\datasets\roadsense\`
- RoadSens-4M 官方版仍需补下载/核对，用于替代 Kaggle 镜像重跑；CRAWDAD 已完成下载和体检，但因缺少四通道条件只作辅助，不进入 A7 主验收。
  RoadSense 的 Standard Dataset 访问受限（可能要订阅/机构权限），当前未取得。STRIDE 只有会话级标签，不能冒充 A7 事件级真值；合成数据也不能替代。
- A7 仍未通过：手机公开数据急刹召回 86.4% <90%，RoadSens Bump 刹车误报没有下降，且没有自采的
  急刹/减速带同集真值；“模型+回退”组尚未实现。下一步见 1. 中的预研结果与 `docs/MODULE2_CAPTURE.md` 第 5.8 节。

## 来源链接

- RoadSens-4M: https://doi.org/10.6084/m9.figshare.30341143
- RoadSens-4M 作者 Kaggle 镜像（combined）: https://www.kaggle.com/datasets/shaikhgolamrabbani/combined
- CRAWDAD jiit/accelerometer: https://doi.org/10.15783/C76K58
- RoadSense: https://doi.org/10.21227/3j8p-dc32
- STRIDE Telemachus: https://doi.org/10.5281/zenodo.19609053
- STRIDE original: https://doi.org/10.6084/m9.figshare.25460755
- Zenodo Driving Events: https://doi.org/10.5281/zenodo.6570972
- BYD: https://doi.org/10.5281/zenodo.20807506
