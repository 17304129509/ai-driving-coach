package com.yujian.drive.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import com.yujian.core.domain.model.LaneDetectionSource
import com.yujian.core.domain.model.LaneObservation
import com.yujian.core.domain.model.LumaImage
import com.yujian.core.domain.model.VisionConfig
import com.yujian.core.domain.model.VisionModelState
import com.yujian.core.domain.vision.LaneDetector
import com.yujian.core.domain.vision.UfldConfig
import com.yujian.core.domain.vision.UfldLanePostProcessor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

data class LaneDetectorStatus(
    val state: VisionModelState = VisionModelState.UNINITIALIZED,
    val neuralEnabled: Boolean = true,
    val activeSource: LaneDetectionSource = LaneDetectionSource.GEOMETRIC,
    val modelVersion: String = "lane-geom-1.0",
    val fallbackReason: String? = null,
    val lastInferenceMs: Double? = null,
    val p50InferenceMs: Double? = null,
    val p95InferenceMs: Double? = null,
    val neuralSuccessFrames: Long = 0L,
    val fallbackFrames: Long = 0L,
    val unknownFrames: Long = 0L,
)

/**
 * M16 Hybrid lane detector: LiteRT Ultra-Fast-Lane-Detection (UFLD-Lite) primary path
 * with automatic fallback to pure-Kotlin geometric [LaneDetector], and explicit
 * [LaneDetectionSource.UNKNOWN] reporting when neither path is reliable.
 */
class HybridLaneDetector(
    private val context: Context,
    private val ufldConfig: UfldConfig = UfldConfig(),
    private val visionConfig: VisionConfig = VisionConfig(),
    private val assetFile: String = DEFAULT_ASSET_FILE,
    private val numThreads: Int = 2,
) {
    private val lock = Any()
    private val loaderExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "yujian-lane-loader").apply { isDaemon = true }
    }
    private val closed = AtomicBoolean(false)
    private val loading = AtomicBoolean(false)

    private val geometricFallback = LaneDetector(visionConfig)
    private val postProcessor = UfldLanePostProcessor(ufldConfig, visionConfig)

    private var interpreter: Interpreter? = null
    private var inputDataType: DataType = DataType.FLOAT32
    private var inputQuantScale: Float = 0f
    private var inputQuantZeroPoint: Int = 0
    private var neuralEnabled: Boolean = true
    private var loadError: String? = null

    private var resizedBitmap: Bitmap? = null
    private var resizedCanvas: Canvas? = null
    private var pixels: IntArray = IntArray(0)
    private var inputBuffer: ByteBuffer? = null
    private val latencyWindow = ArrayDeque<Double>(64)

    private val _status = MutableStateFlow(LaneDetectorStatus())
    val status: StateFlow<LaneDetectorStatus> = _status.asStateFlow()

    val neuralAvailable: Boolean
        get() = synchronized(lock) { interpreter != null && neuralEnabled }

    fun initialize() {
        if (closed.get()) return
        synchronized(lock) {
            if (interpreter != null) return
            loadModelLocked()
        }
    }

    fun initializeAsync(onComplete: ((LaneDetectorStatus) -> Unit)? = null) {
        if (closed.get()) return
        if (neuralAvailable) {
            onComplete?.invoke(_status.value)
            return
        }
        if (!loading.compareAndSet(false, true)) return
        _status.value = _status.value.copy(
            state = VisionModelState.PREPARING,
            modelVersion = "模型准备中 (${ufldConfig.modelVersion})",
        )
        loaderExecutor.execute {
            try {
                val res = synchronized(lock) {
                    if (closed.get()) _status.value else loadModelLocked()
                }
                onComplete?.invoke(res)
            } finally {
                loading.set(false)
            }
        }
    }

    fun setNeuralEnabled(enabled: Boolean) {
        synchronized(lock) {
            neuralEnabled = enabled
            _status.value = _status.value.copy(
                neuralEnabled = enabled,
                activeSource = if (enabled && interpreter != null) {
                    LaneDetectionSource.LITERT_UFLD
                } else {
                    LaneDetectionSource.GEOMETRIC
                },
                modelVersion = if (enabled && interpreter != null) {
                    ufldConfig.modelVersion
                } else {
                    GEOMETRIC_VERSION
                },
                fallbackReason = if (!enabled) "已手动切换为几何基线对照" else loadError,
            )
        }
    }

    fun reset() {
        geometricFallback.reset()
    }

    /**
     * Run UFLD-Lite on [rgbBitmap] first; automatically fall back to geometric [LaneDetector]
     * on [lumaImage] whenever weights are missing, inference throws, or neural lane anchors are invalid.
     */
    fun detect(rgbBitmap: Bitmap, lumaImage: LumaImage, timestampMillis: Long): LaneObservation {
        val t0 = SystemClock.elapsedRealtimeNanos()
        var neuralFallbackReason: String? = null

        val neuralObs = synchronized(lock) {
            val interp = interpreter
            if (!neuralEnabled) {
                neuralFallbackReason = "已切换几何基线模式"
                null
            } else if (interp == null || closed.get()) {
                neuralFallbackReason = loadError ?: "UFLD 车道模型未就绪"
                null
            } else {
                runCatching {
                    val logits = runUfldInferenceLocked(interp, rgbBitmap)
                    val decoded = postProcessor.decode(logits, timestampMillis)
                    if (decoded.observation == null) {
                        neuralFallbackReason = decoded.invalidReason ?: "UFLD 未输出有效车道"
                    }
                    decoded.observation
                }.getOrElse { err ->
                    neuralFallbackReason = "UFLD 推理异常: ${err.message ?: err.javaClass.simpleName}"
                    null
                }
            }
        }

        val latencyMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0
        if (neuralObs != null && neuralObs.connected) {
            updateMetrics(latencyMs, LaneDetectionSource.LITERT_UFLD, null)
            return neuralObs
        }

        // Automatic fallback to geometric algorithm
        val geom = geometricFallback.detect(lumaImage, timestampMillis)
        if (geom.connected) {
            updateMetrics(latencyMs, LaneDetectionSource.GEOMETRIC, neuralFallbackReason)
            return geom.copy(
                source = LaneDetectionSource.GEOMETRIC,
                modelVersion = GEOMETRIC_VERSION,
                fallbackReason = neuralFallbackReason,
            )
        }

        // Both neural and geometric paths unreliable -> explicit UNKNOWN (recording continues)
        val combinedReason = buildString {
            if (!neuralFallbackReason.isNullOrBlank()) append(neuralFallbackReason).append("；")
            append("几何车道检测也不可靠，当前帧标记未知")
        }
        updateMetrics(latencyMs, LaneDetectionSource.UNKNOWN, combinedReason)
        return LaneObservation.UNAVAILABLE.copy(
            timestampMillis = timestampMillis,
            source = LaneDetectionSource.UNKNOWN,
            modelVersion = if (neuralAvailable) "${ufldConfig.modelVersion}+geom" else GEOMETRIC_VERSION,
            fallbackReason = combinedReason,
        )
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(lock) {
            runCatching { interpreter?.close() }
            interpreter = null
            resizedBitmap?.recycle()
            resizedBitmap = null
            resizedCanvas = null
            pixels = IntArray(0)
            inputBuffer = null
        }
        runCatching { loaderExecutor.shutdownNow() }
    }

    private fun loadModelLocked(): LaneDetectorStatus {
        return try {
            val mapped = loadAssetMappedBuffer(assetFile)
            val opts = Interpreter.Options().apply {
                setNumThreads(numThreads)
                setUseXNNPACK(true)
            }
            val interp = Interpreter(mapped, opts)
            interp.allocateTensors()
            val inTensor = interp.getInputTensor(0)
            inputDataType = inTensor.dataType()
            val qp = inTensor.quantizationParams()
            inputQuantScale = qp.scale
            inputQuantZeroPoint = qp.zeroPoint
            allocateBuffersLocked(ufldConfig.inputWidth, ufldConfig.inputHeight, inputDataType)
            interpreter = interp
            loadError = null
            val st = LaneDetectorStatus(
                state = VisionModelState.READY,
                neuralEnabled = neuralEnabled,
                activeSource = LaneDetectionSource.LITERT_UFLD,
                modelVersion = ufldConfig.modelVersion,
                fallbackReason = null,
            )
            _status.value = st
            st
        } catch (e: Exception) {
            loadError = "UFLD 权重加载失败 (${e.message ?: e.javaClass.simpleName})，自动回退几何算法"
            interpreter = null
            val st = LaneDetectorStatus(
                state = VisionModelState.FALLBACK,
                neuralEnabled = neuralEnabled,
                activeSource = LaneDetectionSource.GEOMETRIC,
                modelVersion = GEOMETRIC_VERSION,
                fallbackReason = loadError,
            )
            _status.value = st
            st
        }
    }

    private fun allocateBuffersLocked(w: Int, h: Int, dataType: DataType) {
        if (resizedBitmap?.width != w || resizedBitmap?.height != h) {
            resizedBitmap?.recycle()
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            resizedBitmap = bmp
            resizedCanvas = Canvas(bmp)
        }
        val numPixels = w * h
        if (pixels.size != numPixels) pixels = IntArray(numPixels)
        val bpc = if (dataType == DataType.FLOAT32) 4 else 1
        val needed = numPixels * 3 * bpc
        if (inputBuffer == null || inputBuffer!!.capacity() != needed) {
            inputBuffer = ByteBuffer.allocateDirect(needed).order(ByteOrder.nativeOrder())
        }
    }

    private fun runUfldInferenceLocked(interp: Interpreter, source: Bitmap): Array<Array<FloatArray>> {
        val canvas = resizedCanvas!!
        val bmp = resizedBitmap!!
        val buf = inputBuffer!!
        val w = ufldConfig.inputWidth
        val h = ufldConfig.inputHeight
        canvas.drawBitmap(source, Rect(0, 0, source.width, source.height), Rect(0, 0, w, h), null)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        buf.rewind()
        when (inputDataType) {
            DataType.FLOAT32 -> {
                for (px in pixels) {
                    buf.putFloat(((px shr 16) and 0xFF) / 255f)
                    buf.putFloat(((px shr 8) and 0xFF) / 255f)
                    buf.putFloat((px and 0xFF) / 255f)
                }
            }
            DataType.INT8 -> {
                val invScale = if (inputQuantScale > 0f) 1f / (255f * inputQuantScale) else 1f
                val zp = inputQuantZeroPoint
                for (px in pixels) {
                    buf.put((((px shr 16) and 0xFF) * invScale + zp).roundToInt().coerceIn(-128, 127).toByte())
                    buf.put((((px shr 8) and 0xFF) * invScale + zp).roundToInt().coerceIn(-128, 127).toByte())
                    buf.put(((px and 0xFF) * invScale + zp).roundToInt().coerceIn(-128, 127).toByte())
                }
            }
            DataType.UINT8 -> {
                val invScale = if (inputQuantScale > 0f) 1f / (255f * inputQuantScale) else 1f
                val zp = inputQuantZeroPoint
                for (px in pixels) {
                    buf.put((((px shr 16) and 0xFF) * invScale + zp).roundToInt().coerceIn(0, 255).toByte())
                    buf.put((((px shr 8) and 0xFF) * invScale + zp).roundToInt().coerceIn(0, 255).toByte())
                    buf.put(((px and 0xFF) * invScale + zp).roundToInt().coerceIn(0, 255).toByte())
                }
            }
            else -> throw IllegalStateException("Unsupported UFLD input type $inputDataType")
        }
        buf.rewind()

        val outTensor = interp.getOutputTensor(0)
        val lanes = ufldConfig.numLanes
        val rows = ufldConfig.rowAnchorsNorm.size
        val bins = ufldConfig.numGridCells + 1
        val qp = outTensor.quantizationParams()
        val scale = qp.scale
        val zp = qp.zeroPoint

        return when (outTensor.dataType()) {
            DataType.FLOAT32 -> {
                val out = Array(1) { Array(lanes) { Array(rows) { FloatArray(bins) } } }
                interp.run(buf, out)
                out[0]
            }
            DataType.INT8 -> {
                val out = Array(1) { Array(lanes) { Array(rows) { ByteArray(bins) } } }
                interp.run(buf, out)
                Array(lanes) { l ->
                    Array(rows) { r ->
                        FloatArray(bins) { k -> (out[0][l][r][k].toInt() - zp) * scale }
                    }
                }
            }
            DataType.UINT8 -> {
                val out = Array(1) { Array(lanes) { Array(rows) { ByteArray(bins) } } }
                interp.run(buf, out)
                Array(lanes) { l ->
                    Array(rows) { r ->
                        FloatArray(bins) { k -> ((out[0][l][r][k].toInt() and 0xFF) - zp) * scale }
                    }
                }
            }
            else -> throw IllegalStateException("Unsupported UFLD output type ${outTensor.dataType()}")
        }
    }

    private fun loadAssetMappedBuffer(assetFile: String): MappedByteBuffer {
        context.assets.openFd(assetFile).use { fd ->
            FileInputStream(fd.fileDescriptor).use { fis ->
                return fis.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
            }
        }
    }

    private fun updateMetrics(ms: Double, source: LaneDetectionSource, fbReason: String?) {
        synchronized(latencyWindow) {
            if (latencyWindow.size >= 60) latencyWindow.removeFirst()
            latencyWindow.addLast(ms)
            val sorted = latencyWindow.sorted()
            val p50 = sorted[sorted.size / 2]
            val p95 = sorted[((sorted.size - 1) * 0.95).toInt().coerceIn(0, sorted.lastIndex)]
            val cur = _status.value
            _status.value = cur.copy(
                state = when {
                    source == LaneDetectionSource.LITERT_UFLD -> VisionModelState.READY
                    interpreter == null -> VisionModelState.FALLBACK
                    else -> VisionModelState.FALLBACK
                },
                activeSource = source,
                modelVersion = if (source == LaneDetectionSource.LITERT_UFLD) ufldConfig.modelVersion else GEOMETRIC_VERSION,
                fallbackReason = fbReason,
                lastInferenceMs = ms,
                p50InferenceMs = p50,
                p95InferenceMs = p95,
                neuralSuccessFrames = cur.neuralSuccessFrames + if (source == LaneDetectionSource.LITERT_UFLD) 1 else 0,
                fallbackFrames = cur.fallbackFrames + if (source == LaneDetectionSource.GEOMETRIC) 1 else 0,
                unknownFrames = cur.unknownFrames + if (source == LaneDetectionSource.UNKNOWN) 1 else 0,
            )
        }
    }

    companion object {
        const val DEFAULT_ASSET_FILE = "ufld_lite_int8.tflite"
        const val GEOMETRIC_VERSION = "lane-geom-1.0"
    }
}
