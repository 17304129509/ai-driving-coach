# 百度地图 AK 申请 / 接入说明

## 1. 直接填写的值

| 字段 | 值 |
|---|---|
| **PackageName** | `com.yujian.drive` |
| **开发版 SHA1** | `71:54:DC:D4:25:1E:69:60:65:5A:A8:03:F7:A2:27:5A:CC:76:D7:8B` |
| **发布版 SHA1** | `51:89:76:AE:5B:46:E4:4D:4D:4D:27:26:28:F2:12:4A:32:48:A2:C6` |

> 百度页面上的「安全码」由 SHA1 + 包名自动生成，不需要手动填。

## 2. 这两个 SHA1 来自哪里

### 开发版

- Keystore：`C:\Users\<你的用户>\.android\debug.keystore`
- Alias：`androiddebugkey`
- 密码：`android`
- SHA1：`71:54:DC:D4:25:1E:69:60:65:5A:A8:03:F7:A2:27:5A:CC:76:D7:8B`

注意：**debug keystore 是每台开发机独立的**。如果队友在另一台电脑上打 debug 包，SHA1 会不同；届时把新的开发版 SHA1 加到百度控制台即可（一个应用可以配置多个 SHA1）。

### 发布版

- Keystore：`keystore/yujian-release.jks`（本地文件，已被 `.gitignore` 排除，不会进仓库）
- Alias：`yujian`
- Store password / Key password：见本地 `keystore/yujian-release.credentials.txt`（不入库）
- 有效期：10,000 天
- SHA1：`51:89:76:AE:5B:46:E4:4D:4D:4D:27:26:28:F2:12:4A:32:48:A2:C6`

> **务必备份 `keystore/yujian-release.jks` 和密码。** 发布版 SHA1 与这个 keystore 绑定；丢失后无法用同一个 SHA1 更新已上架应用，只能换新包名或联系平台。正式商用前建议换成企业自己的 keystore 并妥善保管。
>
> 密码也写在 `keystore/yujian-release.credentials.txt`（本地文件，已忽略）。

## 3. 百度控制台怎么填

1. 登录百度地图开放平台 → 控制台 → 应用管理 → 创建应用；
2. 应用类型选择 **Android SDK**；
3. 填写：
   - PackageName：`com.yujian.drive`
   - 开发版 SHA1：上面的开发版值
   - 发布版 SHA1：上面的发布版值
4. 提交后生成 **AK**；
5. 把 AK 发给我，或自行写入 `local.properties`：

```properties
baidu.ak=你的AK
```

`local.properties` 已被 `.gitignore` 排除，不会提交 AK。

## 4. 我们需要哪个百度 SDK？

第一版不依赖地图显示，场景层需要的是**道路上下文**：

| 能力 | 推荐 SDK | 用途 |
|---|---|---|
| 高精度定位 / 道路名 | **Android 定位 SDK** | 替换系统 GPS，提供更稳的速度、方位、路名 |
| 路型 / 限速 / 路口 / 匝道 / 拥堵 | **Android 导航 SDK** | 注入 `NavigationContext`，提升匝道/路口识别 |
| 地图显示 | 地图 SDK | **不需要**；我们刻意用 Canvas 画轨迹，避免地图 Key 依赖 |

建议先申请 **Android 定位 SDK** 的 AK；如果控制台允许同时勾选导航 SDK，一并勾选。地图 SDK 不是必需。

## 5. 拿到 AK 后的接入点

代码里已经留好接口与覆盖逻辑：

```kotlin
data class NavigationContext(
    val timestampMillis: Long,
    val roadName: String? = null,
    val roadClass: RoadClass = RoadClass.UNKNOWN,
    val speedLimitKph: Int? = null,
    val isIntersection: Boolean = false,
    val isRamp: Boolean = false,
    val congestion: CongestionLevel = CongestionLevel.UNKNOWN,
    val source: ContextSource = ContextSource.OFFLINE_INFERENCE,
)
```

`SceneEngine.applyNavigation()` 已经支持：

- `isRamp` → RAMP；
- `isIntersection` → INTERSECTION；
- `roadClass` → HIGHWAY / URBAN / RAMP；
- 限速/拥堵透传；
- 置信度提升到 ≥0.82；
- `source = BAIDU`，UI 可标注来源。

接入步骤见 [ROADMAP.md](ROADMAP.md) §3。

## 6. 当前接入状态

- 已接入 **Baidu Location SDK 9.7.0**（Maven Central：`com.baidu.lbsyun:BaiduMapSDK_Location`）。
- 已在 `AndroidManifest.xml` 声明：
  - `INTERNET`、`ACCESS_NETWORK_STATE`、`ACCESS_WIFI_STATE`、`CHANGE_WIFI_STATE`；
  - 百度定位远程 service `com.baidu.location.f`；
  - AK meta-data `com.baidu.lbsapi.API_KEY`（由 `local.properties` 的 `baidu.ak` 注入）。
- 默认开启「百度定位增强」，可在 **设置 → 记录与性能** 关闭；关闭后完全离线。
- 百度定位只提供位置/速度/路名/道路上下文；事件检测、场景 HMM、画像、时机、周报仍在端侧。
- 当前未接百度 **导航 SDK**，因此限速、路口、匝道等导航数据仍由离线 HMM 推断；1.1 可补。
- AK 校验失败 / 无网络 / 无对应 ABI 时，自动回退系统 GPS，不影响行程。
- 隐私说明已更新：[PRIVACY.md](PRIVACY.md)。

> 百度 SDK 会处理设备与位置信息；应用商店的数据安全表单需要勾选“位置信息”，隐私政策需要链接百度地图开放平台隐私条款。

## 7. 验证签名（可复现）

```bash
keytool -list -v -keystore keystore/yujian-release.jks -alias yujian
apksigner verify --print-certs dist/yujian-1.0.0-release.apk
```

输出中的 `SHA-1 digest` 应与上面的发布版 SHA1 一致。
