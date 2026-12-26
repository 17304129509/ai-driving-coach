# 驭见（Yujian）CI/CD 验证与 APK 自动构建指南

本仓库通过 GitHub Actions 提供两套自动化流水线，覆盖 `master`、`main`、`dev` 分支以及所有 Pull Request：

## 1. 日常 CI 验证与 Debug APK 自动构建（`.github/workflows/ci-android.yml`）

- **触发条件**：
  - `push` 到 `master`、`main` 或 `dev`
  - 面向 `master`、`main`、`dev` 的 `pull_request`
  - 手动触发（`Actions → Android CI & Debug APK → Run workflow`，可选顺带构建未签名 Release 包）
- **并行执行的两组校验**：
  1. **`repo-checks`（仓库规范、模型完整性与代理测试）**
     - 拦截误提交的敏感文件（`local.properties`、`.env`、`*.jks`、`*.keystore` 等）与代码中的 API Key / 本机绝对路径；
     - 校验 `app/src/main/assets/*.tflite` 为有效 `TFL3` FlatBuffer 且 `app/build.gradle.kts` 保持 `noCompress += "tflite"`；
     - 若当前分支包含 `proxy/`，自动执行 `pytest -v` 校验脱敏白名单、限额缓存与代理接口。
  2. **`android-ci`（单测、Lint、APK 构建与打包校验）**
     - 运行全部模块 JVM 单元测试：`:core:domain:test`、`:core:data:testDebugUnitTest`、`:app:testDebugUnitTest`；
     - 运行 Android 静态检查：`:app:lintDebug`；
     - 构建 `:app:assembleDebug` 与 `:app:assembleDebugAndroidTest`（确保端侧测试代码始终可编译）；
     - 校验生成 APK 内的 `assets/*.tflite` 以 `ZIP_STORED`（未压缩）形式打包，计算 `SHA256SUMS.txt` 并写入 Job Summary；
     - 自动上传可直接安装的 **Debug APK Artifact**（保留 30 天）与测试/Lint 报告（保留 14 天）。

## 2. 版本发布与签名 Release APK（`.github/workflows/release-apk.yml`）

- **触发条件**：
  - 推送 `v*` 标签（例如 `git tag v1.0.0 && git push origin v1.0.0`，含 `alpha`/`beta`/`rc` 自动标记为 Pre-release）
  - 手动触发（`Actions → Release APK → Run workflow`，填写 `release_tag`）
- **流程**：先跑完所有单元测试与 Lint 门禁，再构建并发布 GitHub Release（附 APK 与 `SHA256SUMS.txt`）。

### 固定签名与覆盖更新机制（Secrets 配置）

为支持手机端**不卸载直接覆盖更新**（保留本地 Room 历史行程、习惯与驾驶员数据），流水线同时保证两点：
1. **固定签名证书**：通过 GitHub Secrets 持久化 Release 与 Debug 签名证书，避免 GitHub Runner 每次生成随机临时证书导致签名冲突；
2. **单调递增 `versionCode`**：`release-apk.yml` 按 SemVer 自动计算递增 `versionCode`（如 `v0.0.4` → `1400`、`v0.0.5` → `1500`、`v1.0.0` → `1001000`），`ci-android.yml` 按 `10 + run_number` 自动递增。

| Secret 名称 | 说明 |
|---|---|
| `RELEASE_KEYSTORE_BASE64` | 固定正式 `.jks`/`.keystore` 的 Base64 编码（用于签发 `release-signed.apk`） |
| `RELEASE_STORE_PASSWORD` | Release Keystore 密码 |
| `RELEASE_KEY_ALIAS` | Release 签名 Key 别名 |
| `RELEASE_KEY_PASSWORD` | Release 签名 Key 密码 |
| `DEBUG_KEYSTORE_BASE64` | 固定 CI 调试 `.jks` 的 Base64 编码（恢复至 `~/.android/debug.keystore`，确保 CI Debug 包之间也可覆盖升级） |
| `BAIDU_AK` | （可选）百度定位 SDK AK；未配置时自动以空值编译，不影响构建 |

> **升级提示**：从 `v0.0.4` 起正式启用固定签名与递增 `versionCode`（推荐安装 `yujian-vX.Y.Z-release-signed.apk`）。若手机此前装过 `v0.0.1–v0.0.3`（临时随机证书签名），首次切换需卸载一次旧包；此后所有正式版之间均可直接覆盖更新（`release-signed` 覆盖 `release-signed`，`debug` 覆盖 `debug`）。

## 3. 团队下载最新 APK 的方式

1. 打开 GitHub 仓库的 **Actions** 页签，点击最新一次绿色的 **Android CI & Debug APK** 运行记录；
2. 在页面底部 **Artifacts** 区域下载 `yujian-debug-apk-<branch>-<sha>`，解压后即可安装到 Android 设备或模拟器；
3. 正式里程碑版本请直接在仓库右侧 **Releases** 页面下载对应 `v*` 版本的 APK 并核对 `SHA256SUMS.txt`。
