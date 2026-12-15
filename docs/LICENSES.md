# 第三方组件与许可

驭见第一版使用以下开源组件。所有组件通过 Gradle 依赖或随包资源引入；具体版本见 `gradle/libs.versions.toml`。

| 组件 | 用途 | 许可 |
|---|---|---|
| Kotlin / Kotlin Coroutines | 语言与并发 | Apache-2.0 |
| Jetpack Compose / Material 3 / Material Icons Extended | UI | Apache-2.0 |
| AndroidX Activity / Lifecycle / Navigation | Android 基础 | Apache-2.0 |
| CameraX (core/camera2/lifecycle/video/view) | 后摄预览、分析、视频 | Apache-2.0 |
| Room | 本地数据库 | Apache-2.0 |
| DataStore | 设置 | Apache-2.0 |
| Kotlinx Serialization | JSON 导出/周报持久化 | Apache-2.0 |
| TensorFlow Lite Task Library (Vision) | 端侧目标检测 | Apache-2.0 |
| TensorFlow Lite | 推理运行时 | Apache-2.0 |
| BaiduMapSDK_Location 9.7.0 | 可选定位增强 | Apache-2.0（Maven POM） |
| EfficientDet-Lite0 (COCO, metadata) | 前车检测模型 | Apache-2.0（模型卡） |
| JUnit 4 | 单元测试 | EPL-1.0 |
| AndroidX Test / Espresso / Compose UI Test | 仪器测试 | Apache-2.0 |

## 模型

- `app/src/main/assets/yolo11n_road8_int8.tflite`（默认首选，2.77 MB，INT8 权重量化）
  - 基础架构：Ultralytics YOLO11n（AGPL-3.0，参赛非商业研究复现）
  - 微调数据：BDD100K（BSD-3-Clause）车视切片 + KITTI Tracking 训练集 13 条序列（CC BY-NC-SA 3.0）+ Stanford Cars（非商业研究），统一 8 类（`Person/Car/Van/Bus/Truck/MotorBike/Bike/Tricycle`），应用端保留 5 类机动车（`car/van/bus/truck/motorcycle`）。
- `app/src/main/assets/yolo26n_road8_int8.tflite`（A/B 可切换候选，2.66 MB，端到端免 NMS）
  - 基础架构：Ultralytics YOLO26n（AGPL-3.0，参赛非商业研究复现），同源道路 8 类微调。
- `app/src/main/assets/efficientdet_lite0.tflite`（基线与降级回退，4.4 MB）
  - 来源：TensorFlow 官方 Task Library 示例模型（EfficientDet-Lite0，COCO 80 类，Apache-2.0），保留 `car/truck/bus/motorcycle`。
- `app/src/main/assets/ufld_lite_int8.tflite`（M16 车道线模型，3.24 MB，全 INT8 量化）
  - 架构参考：Ultra-Fast-Lane-Detection 行锚分类框架（Qin et al., ECCV 2020, MIT License），轻量深度可分离卷积骨干自训，失败自动回退纯 Kotlin 几何车道检测。
- `app/src/main/assets/dfine_nano_veh_int8.tflite`（Slow-Fast 低频移动端 Transformer 审计器，4.34 MB，W8-DRQ INT8 纯 LiteRT 内建算子）
  - 来源：D-FINE-Nano (`ustc-community/dfine-nano-coco`, 3.77M 参数, **Apache-2.0 License**)，导出时将 `F.grid_sample` 与编码器 Top-300 `gather` 替换为纯内建双线性 1D `GATHER` 并冻结静态 2D 位置编码，保留 4 类机动车（`car/motorcycle/bus/truck`），严格在快速 YOLO 就绪后异步低频（~1 Hz）懒加载，零冷启动影响。
- 所有模型均随 APK 离线打包，不联网下载，不用于人脸、车牌或身份识别。

## 字体

- 使用 Android 系统默认无衬线字体（Noto Sans CJK），未打包第三方字体。

## 图像与图标

- 所有插图、Logo、车道线、地图轨迹均由 Compose Canvas 绘制，未使用第三方图片素材。
- 图标来自 Material Icons Extended（Apache-2.0）。

## 数据

- 示例行程由 `SyntheticDriveGenerator` 生成，不含真实个人信息。
- 截图与演示视频来自开发模拟器，不含人脸/车牌。

## 声明

百度 Location SDK 已接入，仅用于可关闭的定位增强；其数据处理说明见 [PRIVACY.md](PRIVACY.md)。本项目为参赛原型，不用于商业运营。若后续接入百度导航 SDK、高德、云端服务或第三方模型，需要在此文件与隐私政策中补充相应许可与数据处理说明。
