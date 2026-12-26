package com.yujian.drive.session

import com.yujian.core.domain.model.VisionModelState

/** Three observable states for the camera pipeline. Never inferred from permission alone. */
enum class CameraAvailability(val labelZh: String) {
    NORMAL("正常"),
    DEGRADED("降级"),
    UNAVAILABLE("不可用"),
}

data class CameraResolution(
    val availability: CameraAvailability,
    val reason: String?,
)

/**
 * Facts about the current capture pipeline, refreshed from real callbacks (camera
 * binding, analysed frames, IMU samples, GPS fixes). The record page renders this
 * state and never guesses it from permissions or settings.
 */
data class CaptureStatus(
    val camera: CameraResolution = CameraResolution(CameraAvailability.UNAVAILABLE, "尚未开始采集"),
    val cameraUnavailableSinceWallMillis: Long? = null,
    val analysisFps: Double? = null,
    val lastFrameElapsedRealtimeMs: Long? = null,
    val lastFrameAgeMs: Long? = null,
    val cameraGapCount: Int = 0,
    val lastCameraGapMs: Long? = null,
    val videoActive: Boolean = false,
    val videoReason: String? = null,
    val imuHz: Double? = null,
    val imuGapCount: Int = 0,
    val lastImuGapMs: Long? = null,
    val imuModelVersion: String? = null,
    val imuModelAvailable: Boolean = false,
    val imuModelError: String? = null,
    val rawCaptureActive: Boolean = false,
    val rawCapturePath: String? = null,
    val gpsAvailable: Boolean = false,
    val gpsAgeMs: Long? = null,
    val gpsReason: String? = null,
    val detectorModelVersion: String? = null,
    val laneModelVersion: String? = null,
    val auditorModelVersion: String? = null,
    val auditorState: VisionModelState? = null,
    val auditorLatencyMs: Double? = null,
    val fallbackReason: String? = null,
    val inferenceLatencyMs: Double? = null,
    val refreshedAtElapsedRealtimeMs: Long? = null,
)

object CaptureStatusResolver {
    const val FRAME_TIMEOUT_MS = 5_000L

    /**
     * Order matters: it encodes the user-visible priority. Missing permission or
     * economy mode explains why there is no camera; a binding failure is red; a
     * camera with no fresh frames is red; a running camera whose vision model is
     * still loading is yellow so the UI never claims "normal" before inference works.
     */
    fun resolveCamera(
        economyMode: Boolean,
        cameraPermission: Boolean,
        cameraRequested: Boolean,
        bindError: String?,
        lastFrameAgeMs: Long?,
        modelState: VisionModelState?,
        modelFallbackReason: String?,
    ): CameraResolution = when {
        economyMode -> CameraResolution(CameraAvailability.DEGRADED, "省电模式已关闭相机分析")
        !cameraPermission -> CameraResolution(
            CameraAvailability.DEGRADED,
            "未授予相机权限，仅记录 IMU 与定位",
        )
        !cameraRequested -> CameraResolution(CameraAvailability.DEGRADED, "相机未启用")
        bindError != null -> CameraResolution(CameraAvailability.UNAVAILABLE, bindError)
        lastFrameAgeMs == null -> CameraResolution(
            CameraAvailability.DEGRADED,
            "相机准备中，尚未收到画面",
        )
        lastFrameAgeMs > FRAME_TIMEOUT_MS -> CameraResolution(
            CameraAvailability.UNAVAILABLE,
            "相机超过 ${FRAME_TIMEOUT_MS / 1000} 秒无画面",
        )
        modelState == VisionModelState.UNINITIALIZED || modelState == VisionModelState.PREPARING ->
            CameraResolution(CameraAvailability.DEGRADED, "视觉模型加载中，暂不能判定")
        modelState == VisionModelState.FALLBACK ->
            CameraResolution(CameraAvailability.DEGRADED, modelFallbackReason ?: "视觉模型降级运行")
        modelState == VisionModelState.UNAVAILABLE -> CameraResolution(
            CameraAvailability.DEGRADED,
            "车辆识别模型未就绪，仅保留车道与 IMU",
        )
        else -> CameraResolution(CameraAvailability.NORMAL, null)
    }
}
