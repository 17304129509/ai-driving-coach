package com.yujian.drive.vision

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import com.yujian.core.domain.model.LumaImage
import com.yujian.core.domain.model.VisionModelState
import com.yujian.core.domain.vision.HybridVerificationStats
import com.yujian.core.domain.vision.HybridVerifierConfig
import com.yujian.core.domain.vision.HybridVisionVerifier
import com.yujian.core.domain.vision.LetterBoxTransform
import com.yujian.core.domain.vision.ObjectDetection
import com.yujian.core.domain.vision.YoloPostProcessor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.Tensor
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToInt

enum class VehicleDetectorBackend(
    val id: String,
    val displayName: String,
    val assetFile: String,
    val modelVersion: String,
    val nativeClasses: Int,
    val nmsLocation: String,
    val licenseNote: String,
    val defaultScoreThreshold: Double,
) {
    YOLO26N(
        id = "yolo26n",
        displayName = "YOLO26n (端到端 INT8)",
        assetFile = "yolo26n_road8_int8.tflite",
        modelVersion = "yolo26n-road8-int8-v1",
        nativeClasses = 8,
        nmsLocation = "端到端免 NMS",
        licenseNote = "Ultralytics AGPL-3.0 / 道路 8 类微调",
        defaultScoreThreshold = 0.18,
    ),
    YOLO11N(
        id = "yolo11n",
        displayName = "YOLO11n (INT8 推荐默认)",
        assetFile = "yolo11n_road8_int8.tflite",
        modelVersion = "yolo11n-road8-int8-v1",
        nativeClasses = 8,
        nmsLocation = "端侧后处理 NMS",
        licenseNote = "Ultralytics AGPL-3.0 / 道路 8 类微调",
        defaultScoreThreshold = 0.18,
    ),
    EFFICIENTDET_LITE0(
        id = "efficientdet_lite0",
        displayName = "EfficientDet-Lite0 (基线)",
        assetFile = "efficientdet_lite0.tflite",
        modelVersion = "efficientdet-lite0-coco-2020",
        nativeClasses = 80,
        nmsLocation = "图内 DetectionPostProcess",
        licenseNote = "Apache-2.0 (TensorFlow 官方示例)",
        defaultScoreThreshold = 0.35,
    ),
    ;

    fun fallbackChain(): List<VehicleDetectorBackend> = when (this) {
        YOLO11N -> listOf(YOLO11N, YOLO26N, EFFICIENTDET_LITE0)
        YOLO26N -> listOf(YOLO26N, YOLO11N, EFFICIENTDET_LITE0)
        EFFICIENTDET_LITE0 -> listOf(EFFICIENTDET_LITE0)
    }
}

data class VehicleDetectorStatus(
    val state: VisionModelState = VisionModelState.UNINITIALIZED,
    val requestedBackend: VehicleDetectorBackend = VehicleDetectorBackend.YOLO11N,
    val activeBackend: VehicleDetectorBackend? = null,
    val modelVersion: String = "未加载",
    val fallbackReason: String? = null,
    val error: String? = null,
    val coldStartMillis: Long? = null,
    val warmStartMillis: Long? = null,
    val lastInferenceMs: Double? = null,
    val p50InferenceMs: Double? = null,
    val p95InferenceMs: Double? = null,
    val framesProcessed: Long = 0L,
    val nativeClasses: Int = 0,
    val retainedClasses: List<String> = listOf("car", "van", "bus", "truck", "motorcycle"),
    val lastHybridActive: Boolean = false,
)

data class VehicleDetectionResult(
    val detections: List<ObjectDetection>,
    val latencyMs: Double,
    val backend: VehicleDetectorBackend?,
    val modelVersion: String,
    val state: VisionModelState,
    val fallbackReason: String?,
    val hybridStats: HybridVerificationStats? = null,
)

/**
 * Multi-backend switchable vehicle detector (YOLO26n INT8 -> YOLO11n INT8 -> EfficientDet-Lite0).
 *
 * Uses TFLite [Interpreter] with XNNPACK uniformly across all backends, supports non-blocking
 * asynchronous initialization (reporting [VisionModelState.PREPARING]), idempotent lifecycle
 * management, and automatic fallback when weights are missing or fail to load.
 */
class VehicleDetector(
    private val context: Context,
    private var preferredBackend: VehicleDetectorBackend = VehicleDetectorBackend.YOLO11N,
    private val numThreads: Int = 2,
) {
    private val lock = Any()
    private val loaderExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "yujian-detector-loader").apply { isDaemon = true }
    }
    private val closed = AtomicBoolean(false)
    private val loading = AtomicBoolean(false)

    private var interpreter: Interpreter? = null
    private var activeBackend: VehicleDetectorBackend? = null
    private var inputWidth: Int = 640
    private var inputHeight: Int = 640
    private var inputDataType: DataType = DataType.FLOAT32
    private var inputQuantScale: Float = 0f
    private var inputQuantZeroPoint: Int = 0

    // Reusable buffers to avoid per-frame GC churn
    private var letterBoxBitmap: Bitmap? = null
    private var letterBoxCanvas: Canvas? = null
    private var pixelBuffer: IntArray = IntArray(0)
    private var inputBuffer: ByteBuffer? = null

    private var firstLoadDone = false
    private val latencyWindow = ArrayDeque<Double>(64)
    private val hybridConfig = HybridVerifierConfig()
    private val hybridVerifier = HybridVisionVerifier(config = hybridConfig)
    private val transformerAuditor = TransformerAuditor(context, numThreads = numThreads)
    @Volatile
    var hybridVerifierEnabled: Boolean = true
    @Volatile
    var transformerAuditorEnabled: Boolean = true

    private val _status = MutableStateFlow(
        VehicleDetectorStatus(
            state = VisionModelState.UNINITIALIZED,
            requestedBackend = preferredBackend,
        ),
    )
    val status: StateFlow<VehicleDetectorStatus> = _status.asStateFlow()
    val auditorStatus: StateFlow<TransformerAuditorStatus> = transformerAuditor.status

    val available: Boolean
        get() = synchronized(lock) { interpreter != null && activeBackend != null }

    val error: String?
        get() = _status.value.error

    val modelVersion: String
        get() = _status.value.modelVersion

    val fallbackReason: String?
        get() = _status.value.fallbackReason

    /** Synchronous initialization (backwards-compatible with existing CameraAnalyser calls). */
    fun initialize() {
        if (closed.get()) return
        synchronized(lock) {
            if (interpreter != null) return
            loadWithFallbackLocked(preferredBackend)
        }
    }

    /** Non-blocking async initialization; UI observes [VisionModelState.PREPARING] immediately. */
    fun initializeAsync(onComplete: ((VehicleDetectorStatus) -> Unit)? = null) {
        if (closed.get()) return
        if (available) {
            onComplete?.invoke(_status.value)
            return
        }
        if (!loading.compareAndSet(false, true)) return
        _status.value = _status.value.copy(
            state = VisionModelState.PREPARING,
            requestedBackend = preferredBackend,
            modelVersion = "模型准备中 (${preferredBackend.displayName})",
            error = null,
        )
        loaderExecutor.execute {
            try {
                val result = synchronized(lock) {
                    if (closed.get()) _status.value else loadWithFallbackLocked(preferredBackend)
                }
                onComplete?.invoke(result)
            } finally {
                loading.set(false)
            }
        }
    }

    /** Runtime A/B switch between YOLO26n, YOLO11n, and EfficientDet-Lite0. */
    fun switchBackend(target: VehicleDetectorBackend): VehicleDetectorStatus {
        if (closed.get()) return _status.value
        return synchronized(lock) {
            preferredBackend = target
            hybridVerifier.resetTemporalState()
            synchronized(latencyWindow) { latencyWindow.clear() }
            releaseInterpreterLocked()
            loadWithFallbackLocked(target)
        }
    }

    fun detect(bitmap: Bitmap): List<ObjectDetection> = detectWithMeta(bitmap).detections

    private fun hasSystemResourceHeadroom(): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return true
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        return !memInfo.lowMemory && memInfo.availMem >= 384L * 1024L * 1024L
    }

    fun detectWithMeta(
        bitmap: Bitmap,
        lumaImage: LumaImage? = null,
        lowResourceAvailable: Boolean = true,
    ): VehicleDetectionResult {
        val t0 = SystemClock.elapsedRealtimeNanos()
        val snap = _status.value
        val budgetOk = hybridVerifierEnabled &&
            lowResourceAvailable &&
            hasSystemResourceHeadroom() &&
            (snap.p50InferenceMs == null || snap.p50InferenceMs <= hybridConfig.maxLatencyBudgetMs)

        var hybridStats: HybridVerificationStats? = null
        val detections = synchronized(lock) {
            val interp = interpreter
            val backend = activeBackend
            if (interp == null || backend == null || closed.get()) {
                emptyList()
            } else {
                runCatching {
                    val fetchThreshold = if (budgetOk && backend != VehicleDetectorBackend.EFFICIENTDET_LITE0) {
                        hybridConfig.softConfThreshold
                    } else {
                        backend.defaultScoreThreshold
                    }
                    val raw = runInferenceLocked(interp, backend, bitmap, fetchThreshold)
                    if (backend != VehicleDetectorBackend.EFFICIENTDET_LITE0 && hybridVerifierEnabled) {
                        val auditSnapshot = if (budgetOk && transformerAuditorEnabled) {
                            if (!transformerAuditor.ready) {
                                transformerAuditor.initializeAsync()
                            } else {
                                transformerAuditor.submitFrameAsync(bitmap)
                            }
                            transformerAuditor.freshAuditSnapshot()
                        } else {
                            null
                        }
                        val verified = hybridVerifier.verify(
                            rawDetections = raw,
                            imageWidth = bitmap.width,
                            imageHeight = bitmap.height,
                            lumaImage = lumaImage,
                            lowResourceAvailable = budgetOk,
                            extraAuditDetections = auditSnapshot.orEmpty(),
                            auditAvailable = auditSnapshot != null,
                        )
                        hybridStats = verified.stats
                        verified.detections
                    } else {
                        raw
                    }
                }.onFailure { err ->
                    _status.value = _status.value.copy(error = err.message ?: err.javaClass.simpleName)
                }.getOrDefault(emptyList())
            }
        }
        val latencyMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0
        if (available) {
            recordLatency(latencyMs, hybridActive = budgetOk && activeBackend != VehicleDetectorBackend.EFFICIENTDET_LITE0)
        }
        val latest = _status.value
        return VehicleDetectionResult(
            detections = detections,
            latencyMs = latencyMs,
            backend = latest.activeBackend,
            modelVersion = latest.modelVersion,
            state = latest.state,
            fallbackReason = latest.fallbackReason ?: snap.fallbackReason,
            hybridStats = hybridStats,
        )
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        transformerAuditor.close()
        synchronized(lock) {
            releaseInterpreterLocked()
            letterBoxBitmap?.recycle()
            letterBoxBitmap = null
            letterBoxCanvas = null
            inputBuffer = null
            pixelBuffer = IntArray(0)
        }
        runCatching { loaderExecutor.shutdownNow() }
    }

    private fun loadWithFallbackLocked(requested: VehicleDetectorBackend): VehicleDetectorStatus {
        val startMs = SystemClock.elapsedRealtime()
        val errors = mutableListOf<String>()

        for (candidate in requested.fallbackChain()) {
            try {
                val modelBuffer = loadAssetMappedBuffer(candidate.assetFile)
                val options = Interpreter.Options().apply {
                    setNumThreads(numThreads)
                    setUseXNNPACK(true)
                }
                val interp = Interpreter(modelBuffer, options)
                interp.allocateTensors()
                val inTensor = interp.getInputTensor(0)
                val shape = inTensor.shape() // [1, H, W, 3]
                val h = shape.getOrElse(1) { 640 }
                val w = shape.getOrElse(2) { 640 }
                val qp = inTensor.quantizationParams()

                interpreter = interp
                activeBackend = candidate
                inputHeight = h
                inputWidth = w
                inputDataType = inTensor.dataType()
                inputQuantScale = qp.scale
                inputQuantZeroPoint = qp.zeroPoint
                allocateBuffersLocked(w, h, inputDataType)

                val elapsed = SystemClock.elapsedRealtime() - startMs
                val isFallback = candidate != requested
                val fbReason = if (isFallback) {
                    "${requested.displayName} 不可用 (${errors.joinToString("; ")})，已自动回退至 ${candidate.displayName}"
                } else {
                    null
                }
                val newStatus = VehicleDetectorStatus(
                    state = if (isFallback) VisionModelState.FALLBACK else VisionModelState.READY,
                    requestedBackend = requested,
                    activeBackend = candidate,
                    modelVersion = candidate.modelVersion,
                    fallbackReason = fbReason,
                    error = if (isFallback) errors.joinToString("; ") else null,
                    coldStartMillis = if (!firstLoadDone) elapsed else _status.value.coldStartMillis,
                    warmStartMillis = if (firstLoadDone) elapsed else null,
                    nativeClasses = candidate.nativeClasses,
                    retainedClasses = if (candidate == VehicleDetectorBackend.EFFICIENTDET_LITE0) {
                        listOf("car", "bus", "truck", "motorcycle")
                    } else {
                        listOf("car", "van", "bus", "truck", "motorcycle")
                    },
                )
                firstLoadDone = true
                _status.value = newStatus
                if (candidate != VehicleDetectorBackend.EFFICIENTDET_LITE0 &&
                    transformerAuditorEnabled &&
                    hasSystemResourceHeadroom()
                ) {
                    // Lazy-load Slow-Fast D-FINE-Nano auditor strictly AFTER fast YOLO is ready (0 cold-start impact)
                    transformerAuditor.initializeAsync()
                }
                return newStatus
            } catch (e: Exception) {
                errors += "${candidate.id}: ${e.message ?: e.javaClass.simpleName}"
            }
        }

        val failStatus = VehicleDetectorStatus(
            state = VisionModelState.UNAVAILABLE,
            requestedBackend = requested,
            activeBackend = null,
            modelVersion = "不可用",
            fallbackReason = "所有车辆检测权重均不可用",
            error = errors.joinToString("; "),
        )
        _status.value = failStatus
        return failStatus
    }

    private fun allocateBuffersLocked(w: Int, h: Int, dataType: DataType) {
        if (letterBoxBitmap?.width != w || letterBoxBitmap?.height != h) {
            letterBoxBitmap?.recycle()
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            letterBoxBitmap = bmp
            letterBoxCanvas = Canvas(bmp)
        }
        val numPixels = w * h
        if (pixelBuffer.size != numPixels) {
            pixelBuffer = IntArray(numPixels)
        }
        val bytesPerChannel = if (dataType == DataType.FLOAT32) 4 else 1
        val neededBytes = numPixels * 3 * bytesPerChannel
        if (inputBuffer == null || inputBuffer!!.capacity() != neededBytes) {
            inputBuffer = ByteBuffer.allocateDirect(neededBytes).order(ByteOrder.nativeOrder())
        }
    }

    private fun runInferenceLocked(
        interp: Interpreter,
        backend: VehicleDetectorBackend,
        source: Bitmap,
        scoreThreshold: Double = backend.defaultScoreThreshold,
    ): List<ObjectDetection> {
        val buf = inputBuffer ?: return emptyList()
        val canvas = letterBoxCanvas ?: return emptyList()
        val lbBmp = letterBoxBitmap ?: return emptyList()

        val transform = if (backend == VehicleDetectorBackend.EFFICIENTDET_LITE0) {
            canvas.drawBitmap(
                source,
                Rect(0, 0, source.width, source.height),
                Rect(0, 0, inputWidth, inputHeight),
                null,
            )
            null
        } else {
            val tf = LetterBoxTransform.compute(source.width, source.height, inputWidth, inputHeight)
            canvas.drawColor(Color.rgb(114, 114, 114))
            canvas.drawBitmap(
                source,
                Rect(0, 0, source.width, source.height),
                Rect(tf.padLeft, tf.padTop, tf.padLeft + tf.resizedWidth, tf.padTop + tf.resizedHeight),
                null,
            )
            tf
        }

        lbBmp.getPixels(pixelBuffer, 0, inputWidth, 0, 0, inputWidth, inputHeight)
        fillInputBuffer(buf, pixelBuffer, backend)

        return when (backend) {
            VehicleDetectorBackend.EFFICIENTDET_LITE0 ->
                runEfficientDetLocked(interp, buf, source.width, source.height, scoreThreshold)
            VehicleDetectorBackend.YOLO11N ->
                runYolo11Locked(interp, buf, transform!!, scoreThreshold)
            VehicleDetectorBackend.YOLO26N ->
                runYolo26Locked(interp, buf, transform!!, scoreThreshold)
        }
    }

    private fun fillInputBuffer(buf: ByteBuffer, pixels: IntArray, backend: VehicleDetectorBackend) {
        buf.rewind()
        when (inputDataType) {
            DataType.FLOAT32 -> {
                for (px in pixels) {
                    buf.putFloat(((px shr 16) and 0xFF) / 255f)
                    buf.putFloat(((px shr 8) and 0xFF) / 255f)
                    buf.putFloat((px and 0xFF) / 255f)
                }
            }
            DataType.UINT8 -> {
                if (backend == VehicleDetectorBackend.EFFICIENTDET_LITE0 || inputQuantScale <= 0f) {
                    for (px in pixels) {
                        buf.put(((px shr 16) and 0xFF).toByte())
                        buf.put(((px shr 8) and 0xFF).toByte())
                        buf.put((px and 0xFF).toByte())
                    }
                } else {
                    val invScale = 1f / (255f * inputQuantScale)
                    val zp = inputQuantZeroPoint
                    for (px in pixels) {
                        val r = (((px shr 16) and 0xFF) * invScale + zp).roundToInt().coerceIn(0, 255)
                        val g = (((px shr 8) and 0xFF) * invScale + zp).roundToInt().coerceIn(0, 255)
                        val b = ((px and 0xFF) * invScale + zp).roundToInt().coerceIn(0, 255)
                        buf.put(r.toByte())
                        buf.put(g.toByte())
                        buf.put(b.toByte())
                    }
                }
            }
            DataType.INT8 -> {
                val invScale = if (inputQuantScale > 0f) 1f / (255f * inputQuantScale) else 1f
                val zp = inputQuantZeroPoint
                for (px in pixels) {
                    val r = (((px shr 16) and 0xFF) * invScale + zp).roundToInt().coerceIn(-128, 127)
                    val g = (((px shr 8) and 0xFF) * invScale + zp).roundToInt().coerceIn(-128, 127)
                    val b = ((px and 0xFF) * invScale + zp).roundToInt().coerceIn(-128, 127)
                    buf.put(r.toByte())
                    buf.put(g.toByte())
                    buf.put(b.toByte())
                }
            }
            else -> throw IllegalStateException("Unsupported input DataType: $inputDataType")
        }
        buf.rewind()
    }

    private fun runEfficientDetLocked(
        interp: Interpreter,
        input: ByteBuffer,
        sourceWidth: Int,
        sourceHeight: Int,
        scoreThreshold: Double,
    ): List<ObjectDetection> {
        val outputCount = interp.outputTensorCount
        val outputs = HashMap<Int, Any>(outputCount)
        var boxesArr: Array<Array<FloatArray>>? = null
        val twoDArrs = mutableListOf<Array<FloatArray>>()
        var countArr: FloatArray? = null

        for (i in 0 until outputCount) {
            val shape = interp.getOutputTensor(i).shape()
            when {
                shape.size == 3 && shape[2] == 4 -> {
                    val arr = Array(shape[0]) { Array(shape[1]) { FloatArray(4) } }
                    boxesArr = arr
                    outputs[i] = arr
                }
                shape.size == 2 -> {
                    val arr = Array(shape[0]) { FloatArray(shape[1]) }
                    twoDArrs += arr
                    outputs[i] = arr
                }
                shape.size == 1 && shape[0] == 1 -> {
                    val arr = FloatArray(1)
                    countArr = arr
                    outputs[i] = arr
                }
            }
        }
        interp.runForMultipleInputsOutputs(arrayOf(input), outputs)
        val boxes = boxesArr?.firstOrNull() ?: return emptyList()
        if (twoDArrs.size < 2) return emptyList()

        val a = twoDArrs[0][0]
        val b = twoDArrs[1][0]
        val aLooksLikeClasses = a.all { abs(it - it.roundToInt()) < 1e-4f } && (a.maxOrNull() ?: 0f) > 1f
        val bLooksLikeClasses = b.all { abs(it - it.roundToInt()) < 1e-4f } && (b.maxOrNull() ?: 0f) > 1f
        val (classes, scores) = when {
            aLooksLikeClasses && !bLooksLikeClasses -> a to b
            bLooksLikeClasses && !aLooksLikeClasses -> b to a
            else -> a to b
        }

        val n = minOf(scores.size, countArr?.firstOrNull()?.roundToInt() ?: scores.size)
        val result = ArrayList<ObjectDetection>(n)
        for (i in 0 until n) {
            val sc = scores[i].toDouble()
            if (sc < scoreThreshold) continue
            val cid = classes[i].roundToInt()
            val label = YoloPostProcessor.COCO_VEHICLE_CLASSES[cid] ?: continue
            val box = boxes[i] // [ymin, xmin, ymax, xmax]
            val left = (box[1] * sourceWidth).toDouble().coerceIn(0.0, sourceWidth.toDouble())
            val top = (box[0] * sourceHeight).toDouble().coerceIn(0.0, sourceHeight.toDouble())
            val right = (box[3] * sourceWidth).toDouble().coerceIn(0.0, sourceWidth.toDouble())
            val bottom = (box[2] * sourceHeight).toDouble().coerceIn(0.0, sourceHeight.toDouble())
            if (right - left > 1.0 && bottom - top > 1.0) {
                result += ObjectDetection(label, sc, left, top, right, bottom, classId = cid)
            }
        }
        return result
    }

    private fun runYolo11Locked(
        interp: Interpreter,
        input: ByteBuffer,
        transform: LetterBoxTransform,
        scoreThreshold: Double,
    ): List<ObjectDetection> {
        val outTensor = interp.getOutputTensor(0)
        val shape = outTensor.shape() // [1, 4+nc, N] or [1, N, 4+nc]
        val d1 = shape[1]
        val d2 = shape[2]
        val raw = read2DFloatTensor(interp, input, outTensor, d1, d2)
        val channelsFirst = if (d1 > d2 && d2 <= 128) {
            Array(d2) { c -> FloatArray(d1) { a -> raw[a][c] } }
        } else {
            raw
        }
        val classMap = if (channelsFirst.size - 4 == 8) {
            YoloPostProcessor.ROAD8_VEHICLE_CLASSES
        } else {
            YoloPostProcessor.COCO_VEHICLE_CLASSES
        }
        return YoloPostProcessor.decodeYolo11(
            channelsFirst = channelsFirst,
            transform = transform,
            classMap = classMap,
            scoreThreshold = scoreThreshold,
        )
    }

    private fun runYolo26Locked(
        interp: Interpreter,
        input: ByteBuffer,
        transform: LetterBoxTransform,
        scoreThreshold: Double,
    ): List<ObjectDetection> {
        val outTensor = interp.getOutputTensor(0)
        val shape = outTensor.shape() // [1, 300, 6]
        val d1 = shape[1]
        val d2 = shape[2]
        val raw = read2DFloatTensor(interp, input, outTensor, d1, d2)
        if (d2 != 6) {
            val channelsFirst = if (d1 > d2 && d2 <= 128) {
                Array(d2) { c -> FloatArray(d1) { a -> raw[a][c] } }
            } else {
                raw
            }
            return YoloPostProcessor.decodeYolo11(
                channelsFirst = channelsFirst,
                transform = transform,
                classMap = YoloPostProcessor.ROAD8_VEHICLE_CLASSES,
                scoreThreshold = scoreThreshold,
            )
        }
        return YoloPostProcessor.decodeYolo26EndToEnd(
            detections = raw,
            transform = transform,
            classMap = YoloPostProcessor.ROAD8_VEHICLE_CLASSES,
            scoreThreshold = scoreThreshold,
        )
    }

    private fun read2DFloatTensor(
        interp: Interpreter,
        input: ByteBuffer,
        outTensor: Tensor,
        d1: Int,
        d2: Int,
    ): Array<FloatArray> {
        val qp = outTensor.quantizationParams()
        val scale = qp.scale
        val zp = qp.zeroPoint
        return when (outTensor.dataType()) {
            DataType.FLOAT32 -> {
                val out = Array(1) { Array(d1) { FloatArray(d2) } }
                interp.run(input, out)
                out[0]
            }
            DataType.INT8 -> {
                val out = Array(1) { Array(d1) { ByteArray(d2) } }
                interp.run(input, out)
                Array(d1) { i -> FloatArray(d2) { j -> (out[0][i][j].toInt() - zp) * scale } }
            }
            DataType.UINT8 -> {
                val out = Array(1) { Array(d1) { ByteArray(d2) } }
                interp.run(input, out)
                Array(d1) { i -> FloatArray(d2) { j -> ((out[0][i][j].toInt() and 0xFF) - zp) * scale } }
            }
            else -> throw IllegalStateException("Unsupported output DataType: ${outTensor.dataType()}")
        }
    }

    private fun loadAssetMappedBuffer(assetFile: String): MappedByteBuffer {
        context.assets.openFd(assetFile).use { fd ->
            FileInputStream(fd.fileDescriptor).use { fis ->
                return fis.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
            }
        }
    }

    private fun releaseInterpreterLocked() {
        runCatching { interpreter?.close() }
        interpreter = null
        activeBackend = null
    }

    private fun recordLatency(ms: Double, hybridActive: Boolean = false) {
        synchronized(latencyWindow) {
            if (latencyWindow.size >= 60) latencyWindow.removeFirst()
            latencyWindow.addLast(ms)
            val sorted = latencyWindow.sorted()
            val p50 = sorted[sorted.size / 2]
            val p95 = sorted[((sorted.size - 1) * 0.95).toInt().coerceIn(0, sorted.lastIndex)]
            val cur = _status.value
            _status.value = cur.copy(
                lastInferenceMs = ms,
                p50InferenceMs = p50,
                p95InferenceMs = p95,
                framesProcessed = cur.framesProcessed + 1,
                lastHybridActive = hybridActive,
            )
        }
    }
}
