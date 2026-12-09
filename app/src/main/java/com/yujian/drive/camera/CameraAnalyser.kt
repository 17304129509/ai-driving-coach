package com.yujian.drive.camera

import android.content.Context
import android.graphics.Bitmap
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.UseCase
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.yujian.core.domain.model.VisionSample
import com.yujian.core.domain.vision.LaneDetector
import com.yujian.core.domain.vision.LeadVehicleTracker
import com.yujian.drive.vision.LumaConverter
import com.yujian.drive.vision.VehicleDetector
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * CameraX analysis pipeline: YUV frame -> luminance/lane detection -> TFLite car
 * boxes -> tracked following distance. VideoCapture is optional and falls back to
 * analysis-only if the device cannot bind both use cases.
 */
class CameraAnalyser(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val onVision: (VisionSample) -> Unit,
    private val speedProvider: () -> Double,
    private val onStatus: (String?) -> Unit,
) {
    private val mainExecutor = ContextCompat.getMainExecutor(context)
    private val analyserExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "yujian-vision").apply { priority = Thread.NORM_PRIORITY - 1 }
    }
    private val laneDetector = LaneDetector()
    private val tracker = LeadVehicleTracker()
    private val vehicleDetector = VehicleDetector(context)

    private var cameraProvider: ProcessCameraProvider? = null
    private var imageAnalysis: ImageAnalysis? = null
    private var recorder: Recorder? = null
    private var recording: Recording? = null
    private var videoFile: File? = null
    private var frameCounter = 0
    private var lastAnalysedAt = 0L
    private val running = AtomicBoolean(false)
    private val stopped = AtomicBoolean(false)
    private var lastStatus: String? = null

    fun start(videoEnabled: Boolean): Boolean {
        if (stopped.get()) return false
        if (running.get()) return true
        vehicleDetector.initialize()
        if (!vehicleDetector.available) {
            lastStatus = "车辆识别模型未就绪，仅保留车道与 IMU"
        }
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
                            .setQualitySelector(QualitySelector.from(Quality.HD))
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
                        recording = pending.start(ContextCompat.getMainExecutor(context)) { }
                        recorder = record
                        boundWithVideo = true
                    }.onFailure {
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
                onStatus(lastStatus)
            } catch (error: Exception) {
                lastStatus = "后摄分析不可用：${error.message ?: error.javaClass.simpleName}"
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
            runCatching { cameraProvider?.unbindAll() }
            cameraProvider = null
            // The native detector must outlive any inference already on the frame executor.
            analyserExecutor.execute(vehicleDetector::close)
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
        val timestamp = System.currentTimeMillis()
        // The analysis core is designed for ~5 fps. CameraX may deliver 30 fps; skipping
        // frames keeps the phone cool and the battery target realistic.
        if (timestamp - lastAnalysedAt < ANALYSIS_INTERVAL_MS) {
            image.close()
            return
        }
        lastAnalysedAt = timestamp
        var bitmap: Bitmap? = null
        var prepared: Bitmap? = null
        try {
            bitmap = image.toBitmap()
            prepared = LumaConverter.prepare(bitmap, 320, 180)
            val luma = LumaConverter.toLuma(prepared)
            val lane = laneDetector.detect(luma, timestamp)
            frameCounter++
            val detections = if (frameCounter % 2 == 0 || !vehicleDetector.available) {
                vehicleDetector.detect(prepared)
            } else {
                emptyList()
            }
            val lead = tracker.update(
                timestampMillis = timestamp,
                detections = detections,
                lane = lane,
                speedMps = speedProvider(),
                imageWidth = prepared.width,
                imageHeight = prepared.height,
            )
            val vision = VisionSample(
                timestampMillis = timestamp,
                lane = lane.takeIf { it.connected },
                lead = lead,
                frameQuality = if (vehicleDetector.available) 0.8 else 0.55,
            )
            if (running.get()) onVision(vision)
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
    }
}
