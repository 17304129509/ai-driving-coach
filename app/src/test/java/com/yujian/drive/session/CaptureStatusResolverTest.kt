package com.yujian.drive.session

import com.yujian.core.domain.model.VisionModelState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureStatusResolverTest {

    @Test
    fun economyMode_isDegradedBeforeAnythingElse() {
        val result = CaptureStatusResolver.resolveCamera(
            economyMode = true,
            cameraPermission = true,
            cameraRequested = false,
            bindError = null,
            lastFrameAgeMs = 100,
            modelState = VisionModelState.READY,
            modelFallbackReason = null,
        )
        assertEquals(CameraAvailability.DEGRADED, result.availability)
        assertTrue(result.reason!!.contains("省电"))
    }

    @Test
    fun permissionMissing_isDegradedAndExplainsSensorFallback() {
        val result = CaptureStatusResolver.resolveCamera(
            economyMode = false,
            cameraPermission = false,
            cameraRequested = false,
            bindError = null,
            lastFrameAgeMs = null,
            modelState = null,
            modelFallbackReason = null,
        )
        assertEquals(CameraAvailability.DEGRADED, result.availability)
        assertTrue(result.reason!!.contains("权限"))
    }

    @Test
    fun bindError_isUnavailable() {
        val result = CaptureStatusResolver.resolveCamera(
            economyMode = false,
            cameraPermission = true,
            cameraRequested = true,
            bindError = "后摄不可用：设备被占用",
            lastFrameAgeMs = null,
            modelState = VisionModelState.READY,
            modelFallbackReason = null,
        )
        assertEquals(CameraAvailability.UNAVAILABLE, result.availability)
        assertEquals("后摄不可用：设备被占用", result.reason)
    }

    @Test
    fun noFrameYet_isDegradedNotNormal() {
        val result = CaptureStatusResolver.resolveCamera(
            economyMode = false,
            cameraPermission = true,
            cameraRequested = true,
            bindError = null,
            lastFrameAgeMs = null,
            modelState = VisionModelState.READY,
            modelFallbackReason = null,
        )
        assertEquals(CameraAvailability.DEGRADED, result.availability)
        assertTrue(result.reason!!.contains("准备"))
    }

    @Test
    fun staleFrames_becomeUnavailableAfterTimeout() {
        val fresh = CaptureStatusResolver.resolveCamera(
            economyMode = false,
            cameraPermission = true,
            cameraRequested = true,
            bindError = null,
            lastFrameAgeMs = CaptureStatusResolver.FRAME_TIMEOUT_MS,
            modelState = VisionModelState.READY,
            modelFallbackReason = null,
        )
        assertEquals(CameraAvailability.NORMAL, fresh.availability)

        val stale = CaptureStatusResolver.resolveCamera(
            economyMode = false,
            cameraPermission = true,
            cameraRequested = true,
            bindError = null,
            lastFrameAgeMs = CaptureStatusResolver.FRAME_TIMEOUT_MS + 1,
            modelState = VisionModelState.READY,
            modelFallbackReason = null,
        )
        assertEquals(CameraAvailability.UNAVAILABLE, stale.availability)
        assertTrue(stale.reason!!.contains("无画面"))
    }

    @Test
    fun modelPreparing_isDegradedEvenWithFreshFrames() {
        val result = CaptureStatusResolver.resolveCamera(
            economyMode = false,
            cameraPermission = true,
            cameraRequested = true,
            bindError = null,
            lastFrameAgeMs = 120,
            modelState = VisionModelState.PREPARING,
            modelFallbackReason = null,
        )
        assertEquals(CameraAvailability.DEGRADED, result.availability)
        assertTrue(result.reason!!.contains("模型"))
    }

    @Test
    fun modelFallback_surfacesReason() {
        val result = CaptureStatusResolver.resolveCamera(
            economyMode = false,
            cameraPermission = true,
            cameraRequested = true,
            bindError = null,
            lastFrameAgeMs = 120,
            modelState = VisionModelState.FALLBACK,
            modelFallbackReason = "yolo 加载失败，已回退几何",
        )
        assertEquals(CameraAvailability.DEGRADED, result.availability)
        assertEquals("yolo 加载失败，已回退几何", result.reason)
    }

    @Test
    fun modelUnavailable_isDegradedNotUnavailable() {
        val result = CaptureStatusResolver.resolveCamera(
            economyMode = false,
            cameraPermission = true,
            cameraRequested = true,
            bindError = null,
            lastFrameAgeMs = 120,
            modelState = VisionModelState.UNAVAILABLE,
            modelFallbackReason = null,
        )
        assertEquals(CameraAvailability.DEGRADED, result.availability)
        assertTrue(result.reason!!.contains("车辆识别模型"))
    }

    @Test
    fun readyWithFreshFrames_isNormalWithoutReason() {
        val result = CaptureStatusResolver.resolveCamera(
            economyMode = false,
            cameraPermission = true,
            cameraRequested = true,
            bindError = null,
            lastFrameAgeMs = 120,
            modelState = VisionModelState.READY,
            modelFallbackReason = null,
        )
        assertEquals(CameraAvailability.NORMAL, result.availability)
        assertNull(result.reason)
    }
}
