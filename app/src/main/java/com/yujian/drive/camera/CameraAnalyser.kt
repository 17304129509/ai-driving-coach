package com.yujian.drive.camera

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.UseCase
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.VideoRecordEvent
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.yujian.core.domain.model.VisionModelState
import com.yujian.core.domain.model.VisionSample
import com.yujian.core.domain.vision.LeadVehicleTracker
import com.yujian.drive.vision.HybridLaneDetector
import com.yujian.drive.vision.LumaConverter
import com.yujian.drive.vision.VehicleDetector
import com.yujian.drive.vision.VehicleDetectorBackend
import com.yujian.drive.sensors.SessionClock
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Frame counters published to the record page. Only real analysed frames move these. */
data class CameraFrameStats(
    val fps: Double?,
    val lastFrameElapsedRealtimeMs: Long,
    val inferenceLatencyMs: Double?,
)

/**
 * CameraX analysis pipeline: YUV frame -> Hybrid LiteRT/geometric lane detection ->
 * switchable TFLite vehicle detector (YOLO26n / YOLO11n / EfficientDet-Lite0) ->
 * tracked following distance. VideoCapture is optional and falls back to analysis-only
 * if the device cannot bind both use cases.
 */
class CameraAnalyser(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val onVision: (VisionSample) -> Unit,
    private val speedProvider: () -> Double,
    private val onStatus: (String?) -> Unit,
    preferredVehicleBackend: VehicleDetectorBackend = VehicleDetectorBackend.YOLO11N,
    private val videoProfile: VideoRecordingProfile = VideoRecordingProfile.BALANCED,
    private val lowResourceProvider: () -> Boolean = { true },
    private val onFrameStats: (CameraFrameStats) -> Unit = {},
    private val clock: SessionClock = SessionClock.start(),
) {
    private val mainExecutor = ContextCompat.getMainExecutor(context)
    private val analyserExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "yujian-vision").apply { priority = Thread.NORM_PRIORITY - 1 }
    }
    private val laneDetector = HybridLaneDetector(context)
    private val tracker = LeadVehicleTracker()
    private val vehicleDetector = VehicleDetector(context, preferredBackend = preferredVehicleBackend)

    private var cameraProvider: ProcessCameraProvider? = null
    private var imageAnalysis: ImageAnalysis? = null
    private var recorder: Recorder? = null
    private var recording: Recording? = null
    private var videoFile: File? = null
    private var frameCounter = 0
    private var lastAnalysedAt = 0L
    private var lastStatsEmitAt = 0L
    private var fpsWindowStart = 0L
    private var fpsWindowFrames = 0
    private var measuredFps: Double? = null
    @Volatile
    private var bindError: String? = null
    @Volatile
    private var videoError: String? = null
    @Volatile
    private var videoFinalizeLatch: CountDownLatch? = null
    private val running = AtomicBoolean(false)
    private val stopped = AtomicBoolean(false)
    private var lastStatus: String? = null

    fun vehicleStatus() = vehicleDetector.status.value

    fun auditorStatus() = vehicleDetector.auditorStatus.value

    fun laneStatus() = laneDetector.status.value

    fun currentBindError(): String? = bindError

    fun currentVideoError(): String? = videoError

    fun isVideoActive(): Boolean = recording != null

    fun switchVehicleBackend(backend: VehicleDetectorBackend) = vehicleDetector.switchBackend(backend)

    fun setNeuralLaneEnabled(enabled: Boolean) = laneDetector.setNeuralEnabled(enabled)

    fun start(videoEnabled: Boolean): Boolean {
        if (stopped.get()) return false
        if (running.get()) return true
        lastStatus = "模型准备中..."
        onStatus(lastStatus)
        vehicleDetector.initializeAsync { status ->
            if (stopped.get()) return@initializeAsync
            lastStatus = when (status.state) {
                VisionModelState.READY -> null
                VisionModelState.FALLBACK -> status.fallbackReason ?: "已回退至 ${status.modelVersion}"
                VisionModelState.UNAVAILABLE -> "车辆识别模型未就绪，仅保留车道与 IMU"
                else -> lastStatus
            }
            onStatus(lastStatus)
        }
        laneDetector.initializeAsync()
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (stopped.get()) return@addListener
            try {
                val provider = future.get()
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(640, 480))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                imageAnalysis = analysis
                analysis.setAnalyzer(analyserExecutor) { image -> analyse(image) }

                var boundWithVideo = false
                if (videoEnabled) {
                    runCatching {
                        val record = Recorder.Builder()
                            .setQualitySelector(videoProfile.qualitySelector())
                            .setTargetVideoEncodingBitRate(videoProfile.targetBitrateBps)
                            .build()
                        val capture = VideoCapture.withOutput(record)
                        provider.bindToLifecycle(
                            lifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            capture,
                            analysis,
                        )
                        val directory = context.getExternalFilesDir("videos") ?: context.filesDir
                        directory.mkdirs()
                        val file = File(directory, "yujian-${System.currentTimeMillis()}.mp4")
                        videoFile = file
                        val pending = record.prepareRecording(
                            context,
                            FileOutputOptions.Builder(file).build(),
                        )
                        val latch = CountDownLatch(1)
                        videoFinalizeLatch = latch
                        recording = pending.start(analyserExecutor) { event ->
                            if (event is VideoRecordEvent.Finalize) {
                                if (event.hasError()) {
                                    videoError = "录像收尾失败（错误码 ${event.error}）"
                                }
                                latch.countDown()
                            }
                        }
                        recorder = record
                        boundWithVideo = true
                    }.onFailure {
                        videoError = "视频录制不可用：${it.message ?: it.javaClass.simpleName}"
                        lastStatus = "视频录制不可用，继续分析画面"
                    }
                }
                if (!boundWithVideo) {
                    provider.unbindAll()
                    provider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        analysis,
                    )
                }
                cameraProvider = provider
                running.set(true)
                bindError = null
                onStatus(lastStatus)
            } catch (error: Exception) {
                bindError = "后摄不可用：${error.message ?: error.javaClass.simpleName}"
                lastStatus = bindError
                onStatus(lastStatus)
            }
        }, mainExecutor)
        return true
    }

    fun stop(): String? {
        if (stopped.compareAndSet(false, true)) {
            running.set(false)
            imageAnalysis?.clearAnalyzer()
            imageAnalysis = null
            runCatching { recording?.stop() }
            recording = null
            recorder = null
            videoFinalizeLatch?.let { latch ->
                if (!latch.await(2, TimeUnit.SECONDS)) {
                    videoError = "录像未在 2 秒内完成收尾"
                }
            }
            videoFinalizeLatch = null
            runCatching { cameraProvider?.unbindAll() }
            cameraProvider = null
            // The native detectors must outlive any inference already on the frame executor.
            analyserExecutor.execute {
                vehicleDetector.close()
                laneDetector.close()
            }
            analyserExecutor.shutdown()
        }
        return videoFile?.takeIf { it.exists() && it.length() > 0 }?.absolutePath
    }

    fun currentStatus(): String? = lastStatus

    private fun analyse(image: ImageProxy) {
        if (!running.get()) {
            image.close()
            return
        }
        val nowElapsed = SystemClock.elapsedRealtime()
        // The analysis core is designed for ~5 fps. CameraX may deliver 30 fps; skipping
        // frames keeps the phone cool and the battery target realistic.
        if (nowElapsed - lastAnalysedAt < ANALYSIS_INTERVAL_MS) {
            image.close()
            return
        }
        lastAnalysedAt = nowElapsed
        val timestamp = clock.wallMillisNow()
        var bitmap: Bitmap? = null
        var prepared: Bitmap? = null
        try {
            bitmap = image.toBitmap()
            prepared = LumaConverter.prepare(bitmap, 320, 180)
            val luma = LumaConverter.toLuma(prepared)
            val lane = laneDetector.detect(prepared, luma, timestamp)
            frameCounter++
            val detMeta = if (frameCounter % 2 == 0 || !vehicleDetector.available) {
                vehicleDetector.detectWithMeta(
                    bitmap,
                    lumaImage = luma,
                    lowResourceAvailable = lowResourceProvider(),
                )
            } else {
                null
            }
            val detections = detMeta?.detections.orEmpty()
            val vStatus = vehicleDetector.status.value
            val lead = tracker.update(
                timestampMillis = timestamp,
                detections = detections,
                lane = lane,
                speedMps = speedProvider(),
                imageWidth = bitmap.width,
                imageHeight = bitmap.height,
                modelVersion = detMeta?.modelVersion ?: vStatus.modelVersion,
                fallbackReason = detMeta?.fallbackReason ?: vStatus.fallbackReason,
            )
            val vision = VisionSample(
                timestampMillis = timestamp,
                lane = lane.takeIf { it.connected },
                lead = lead,
                frameQuality = when (vStatus.state) {
                    VisionModelState.READY -> 0.85
                    VisionModelState.FALLBACK -> 0.72
                    VisionModelState.PREPARING -> 0.60
                    else -> 0.50
                },
                detectorModelVersion = vStatus.modelVersion,
                laneModelVersion = lane.modelVersion,
                detectorState = vStatus.state,
                fallbackReason = vStatus.fallbackReason ?: lane.fallbackReason,
                inferenceLatencyMs = detMeta?.latencyMs ?: vStatus.lastInferenceMs,
            )
            if (running.get()) onVision(vision)
            emitFrameStats(detMeta?.latencyMs ?: vStatus.lastInferenceMs)
        } catch (_: Exception) {
            // A single bad frame must never stop the camera pipeline.
        } finally {
            runCatching { image.close() }
            prepared?.let { if (it != bitmap) it.recycle() }
            bitmap?.recycle()
        }
    }

    companion object {
        private const val ANALYSIS_INTERVAL_MS = 180L
        private const val FPS_WINDOW_MS = 2_000L
        private const val STATS_EMIT_INTERVAL_MS = 500L
    }

    private fun emitFrameStats(latencyMs: Double?) {
        val now = SystemClock.elapsedRealtime()
        if (fpsWindowStart == 0L) fpsWindowStart = now
        fpsWindowFrames++
        val window = now - fpsWindowStart
        if (window >= FPS_WINDOW_MS) {
            measuredFps = fpsWindowFrames * 1000.0 / window
            fpsWindowFrames = 0
            fpsWindowStart = now
        }
        if (lastStatsEmitAt == 0L || now - lastStatsEmitAt >= STATS_EMIT_INTERVAL_MS) {
            lastStatsEmitAt = now
            onFrameStats(
                CameraFrameStats(
                    fps = measuredFps,
                    lastFrameElapsedRealtimeMs = now,
                    inferenceLatencyMs = latencyMs,
                ),
            )
        }
    }
}
