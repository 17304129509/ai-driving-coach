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

- 文件：`app/src/main/assets/efficientdet_lite0.tflite`
- 来源：TensorFlow 官方 Task Library 示例模型（EfficientDet-Lite0，COCO 80 类，metadata 版本）
- 用途：只保留 car / truck / bus / motorcycle 类别，用于前车检测；不用于人脸、车牌或身份识别。
- 模型随 APK 打包，不联网下载。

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
