# 驭见（Yujian）行车视频存储与极密压缩三阶段规划

> 背景：早期 CameraX 默认 `Quality.HD` 硬件编码未限制码率（约 12–15 Mbps），26 分钟行车视频即达 ~2.5 GB。本规划在不丢失关键事件细节、不引入生成式车牌幻觉的前提下，分三阶段将视频体积降至 **1/20 – 1/30**（目标：26 分钟 ~80–150 MB），并为未来轻后端按需增强与神经视频编码预留统一归档契约。

---

## 一、三阶段演进路线

| 阶段 | 核心方案 | 预期体积（26 分钟） | 算力位置 | 细节保真度 |
|---|---|---:|---|---|
| **Phase 1（已落地）** | **录制期可控码率** + **停车后 Jetpack Media3 Transformer 硬件 HEVC 事件分级归档**（全程 480p@15fps ~320 kbps 预览 + 事件前后 ±8s 720p ~1.8 Mbps 高清切片 + 峰值 WebP 关键帧） | **~80 – 150 MB**（相对 2.5 GB 压缩 **17×–30×**） | 100% 手机端侧（硬件 MediaCodec，零后端成本） | 事件窗口 100% 真实原画质，零 AI 幻觉 |
| **Phase 2（轻后端辅助 · 规划）** | 延迟算力分摊：① Wi-Fi 离线 CPU `SVT-AV1` 进一步压低 `overview.mp4` 至 ~150 kbps；② **按需多帧 VSR**（仅用户点「增强此事件 3 秒」时上传该 1–2 MB 事件片段至轻后端/Serverless GPU 跑多帧亚像素超分） | **~45 – 90 MB** | 端侧为主 + 偶发 3 秒轻后端按需算力 | 99% 无事路段零后端开销；查细节时多帧真实增强 |
| **Phase 3（前沿探索 · 规划）** | 复用现有 YOLO 框做 **ROI 差异化编码**（Android 15 `KEY_QP_OFFSET_MAP` / x265 ROI）；并基于 `VideoArchiveManifest.archiveTier` 插拔 **`DCVC-RT`（CVPR 2025，对称前向编解码）** 或 **`NeRV-Enc`（ECCV 2024，超网络摊销 INR）** 做科研对照 | **~30 – 60 MB** | 端云协同 / GPU 离线对照 | 与 HEVC/AV1 同口径对比 PSNR / 车牌 OCR 可读率 |

---

## 二、Phase 1 详细策略

### 1. 录制期码率档位（`VideoRecordingProfile`，在「我的 → 记录与性能」可选）
- **`BALANCED`（默认均衡）**：`720p @ 1.8 Mbps`（约 **13.5 MB/分钟**，相比原 13 Mbps 直接立省 **86%**）
- **`COMPACT`（极省空间）**：`480p @ 800 kbps`（约 **6.0 MB/分钟**）
- **`HIGH`（高清原画）**：`720p @ 3.5 Mbps`（约 **26.0 MB/分钟**）

### 2. 停车后事件分级归档（`EVENT_TIERED_HEVC_V1`）
- 入口：
  1. 行程结束后若开启 **「停车后自动极密归档」**（默认开启），自动在低优先级后台队列运行，绝不阻塞保存行程；
  2. 历史未压缩大视频可在 **行程详情页「行车视频 → 极密压缩」** 手动一键压缩。
- 处理流程（安全原子替换，失败绝不删原片）：
  1. **事件窗口规划（`EventClipWindowPlanner`）**：取全部未纠错事件 `[start - 8s, end + 8s]` 合并重叠区间（最多 12 段），用 `Media3 Transformer` 剪辑并硬件 HEVC 编码为 **720p @ ~1.8 Mbps** 高清切片存入 `videos/archives/<tripId>/clips/`，同时抽取事件峰值 **WebP 高清关键帧**；
  2. **全程极密总览**：整段视频经 `Media3 Transformer` 硬件 HEVC（不支持 HEVC 时自动回退 H.264）缩放至 **480p @ 15 fps、~320 kbps**（无音轨），输出 `overview.mp4`；
  3. **原子切换**：仅当所有切片与 `overview.mp4` 均成功且总归档体积严格小于原片时，写入 `manifest.json`、将数据库 `trips.videoPath` 更新指向 `overview.mp4`，并清理原超大临时文件。

---

## 三、跨阶段统一契约：`VideoArchiveManifest`

保存路径：`Android/data/com.yujian.drive/files/videos/archives/<tripId>/manifest.json`

```json
{
  "schemaVersion": 1,
  "tripId": "trip-1735230000000",
  "archiveTier": "EVENT_TIERED_HEVC_V1",
  "codec": "video/hevc",
  "archivedAtMillis": 1735231600000,
  "originalBytes": 1250000000,
  "archivedBytes": 62000000,
  "overviewVideoPath": ".../videos/archives/trip-.../overview.mp4",
  "overviewBitrateKbps": 320,
  "overviewFps": 15,
  "eventClips": [
    {
      "clipId": "clip-01",
      "eventIds": ["evt-1"],
      "label": "急刹",
      "startOffsetMs": 12000,
      "endOffsetMs": 29000,
      "videoPath": ".../videos/archives/trip-.../clips/clip-01.mp4",
      "keyframePath": ".../videos/archives/trip-.../clips/clip-01.webp",
      "sizeBytes": 3800000
    }
  ],
  "backendEnhanced": false
}
```

> 后续 Phase 2/3 接入轻后端 `SVT-AV1`、按需多帧 VSR 或 `DCVC-RT` 时，只需扩展 `archiveTier` 枚举并回填 `backendEnhanced` / 增强切片路径，无需改动数据库表结构或详情页 UI 协议。
