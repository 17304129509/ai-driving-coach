package com.yujian.drive.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import com.yujian.core.domain.model.VisionModelState
import com.yujian.core.domain.vision.DfinePostProcessor
import com.yujian.core.domain.vision.ObjectDetection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class TransformerAuditorStatus(
    val state: VisionModelState = VisionModelState.UNINITIALIZED,
    val modelVersion: String = TransformerAuditor.MODEL_VERSION,
    val lazyLoadMillis: Long? = null,
    val lastInferenceMs: Double? = null,
    val p50InferenceMs: Double? = null,
    val p95InferenceMs: Double? = null,
    val auditsCompleted: Long = 0L,
    val error: String? = null,
)

/**
 * Slow-Fast low-frequency mobile Transformer auditor (`dfine_nano_veh_int8.tflite`, 4.34 MB, Apache-2.0).
 *
 * Designed specifically for mobile zero-cold-start overhead:
 *   1. Loaded LAZILY on a low-priority background thread ONLY AFTER the fast YOLO detector is READY.
 *   2. Runs asynchronously at low frequency (~1 Hz, `intervalMillis = 900ms`) on a scaled copy of the
 *      latest frame when device CPU/RAM headroom is available, NEVER blocking the fast YOLO loop.
 *   3. Caches recent detections with a short TTL (`ttlMillis = 1200ms`) so [HybridVisionVerifier] can
 *      both confirm weak YOLO detections (preventing false positives) and rescue occluded/distant >=50m
 *      vehicles missed by YOLO (preventing false negatives).
 */
class TransformerAuditor(
    private val context: Context,
    private val assetFile: String = DEFAULT_ASSET_FILE,
    private val numThreads: Int = 2,
    private val intervalMillis: Long = 900L,
    private val ttlMillis: Long = 1_200L,
    private val scoreThreshold: Double = 0.25,
) {
    private val lock = Any()
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "yujian-transformer-auditor").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY + 1
        }
    }
    private val closed = AtomicBoolean(false)
    private val loading = AtomicBoolean(false)
    private val auditInFlight = AtomicBoolean(false)

    private var interpreter: Interpreter? = null
    private var inputWidth = 640
    private var inputHeight = 640
    private var resizedBitmap: Bitmap? = null
    private var resizedCanvas: Canvas? = null
    private var pixels: IntArray = IntArray(0)
    private var inputBuffer: ByteBuffer? = null

    @Volatile
    private var lastSubmitElapsedMs: Long = 0L

    @Volatile
    private var latestDetections: List<ObjectDetection> = emptyList()

    @Volatile
    private var latestDetectionsElapsedMs: Long = 0L

    private val latencyWindow = ArrayDeque<Double>(32)
    private val _status = MutableStateFlow(TransformerAuditorStatus())
    val status: StateFlow<TransformerAuditorStatus> = _status.asStateFlow()

    val ready: Boolean
        get() = synchronized(lock) { interpreter != null && !closed.get() }

    /** Lazy non-blocking initialization called AFTER fast YOLO is already running. */
    fun initializeAsync(onComplete: ((TransformerAuditorStatus) -> Unit)? = null) {
        if (closed.get()) return
        if (ready) {
            onComplete?.invoke(_status.value)
            return
        }
        if (!loading.compareAndSet(false, true)) return
        _status.value = _status.value.copy(state = VisionModelState.PREPARING)
        executor.execute {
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

    /** Blocking initialization helper for deterministic benchmarks/tests. */
    fun initializeBlocking(): TransformerAuditorStatus {
        if (closed.get()) return _status.value
        return synchronized(lock) {
            if (interpreter != null) _status.value else loadModelLocked()
        }
    }

    /**
     * Non-blocking frame submission from the fast YOLO loop.
     * Drops immediately with ~0 ms overhead if auditor is not ready, busy, or within [intervalMillis].
     */
    fun submitFrameAsync(bitmap: Bitmap): Boolean {
        if (closed.get() || !ready) return false
        val now = SystemClock.elapsedRealtime()
        if (now - lastSubmitElapsedMs < intervalMillis) return false
        if (!auditInFlight.compareAndSet(false, true)) return false
        lastSubmitElapsedMs = now

        val srcW = bitmap.width
        val srcH = bitmap.height
        val snapshot = runCatching {
            Bitmap.createScaledBitmap(bitmap, inputWidth, inputHeight, true)
        }.getOrNull()
        if (snapshot == null) {
            auditInFlight.set(false)
            return false
        }

        executor.execute {
            try {
                val dets = synchronized(lock) {
                    if (closed.get()) emptyList() else runInferenceLocked(snapshot, srcW, srcH)
                }
                latestDetections = dets
                latestDetectionsElapsedMs = SystemClock.elapsedRealtime()
            } finally {
                if (snapshot !== bitmap) runCatching { snapshot.recycle() }
                auditInFlight.set(false)
            }
        }
        return true
    }

    /** Synchronous audit call used by deterministic benchmarks/tests. */
    fun auditBlocking(bitmap: Bitmap): List<ObjectDetection> {
        if (closed.get() || !ready) return emptyList()
        val dets = synchronized(lock) {
            if (closed.get()) emptyList() else runInferenceLocked(bitmap, bitmap.width, bitmap.height)
        }
        latestDetections = dets
        latestDetectionsElapsedMs = SystemClock.elapsedRealtime()
        return dets
    }

    /** Returns latest Transformer audit detections if within TTL, else null when no fresh audit exists. */
    fun freshAuditSnapshot(): List<ObjectDetection>? {
        if (closed.get() || latestDetectionsElapsedMs == 0L) return null
        val age = SystemClock.elapsedRealtime() - latestDetectionsElapsedMs
        return if (age in 0..ttlMillis) latestDetections else null
    }

    /** Returns latest Transformer audit detections if within TTL, else empty. */
    fun freshDetections(): List<ObjectDetection> = freshAuditSnapshot().orEmpty()

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(lock) {
            runCatching { interpreter?.close() }
            interpreter = null
            resizedBitmap?.recycle()
            resizedBitmap = null
            resizedCanvas = null
            inputBuffer = null
            pixels = IntArray(0)
            latestDetections = emptyList()
        }
        runCatching { executor.shutdownNow() }
    }

    private fun loadModelLocked(): TransformerAuditorStatus {
        val t0 = SystemClock.elapsedRealtime()
        return try {
            val buffer = loadAssetMappedBuffer(assetFile)
            val opts = Interpreter.Options().apply {
                setNumThreads(numThreads)
                setUseXNNPACK(true)
            }
            val interp = Interpreter(buffer, opts)
            interp.allocateTensors()
            val shape = interp.getInputTensor(0).shape() // [1, 640, 640, 3]
            inputHeight = shape.getOrElse(1) { 640 }
            inputWidth = shape.getOrElse(2) { 640 }
            resizedBitmap = Bitmap.createBitmap(inputWidth, inputHeight, Bitmap.Config.ARGB_8888)
            resizedCanvas = Canvas(resizedBitmap!!)
            pixels = IntArray(inputWidth * inputHeight)
            inputBuffer = ByteBuffer.allocateDirect(inputWidth * inputHeight * 3 * 4).order(ByteOrder.nativeOrder())
            interpreter = interp
            val loadMs = SystemClock.elapsedRealtime() - t0
            val s = TransformerAuditorStatus(
                state = VisionModelState.READY,
                modelVersion = MODEL_VERSION,
                lazyLoadMillis = loadMs,
            )
            _status.value = s
            s
        } catch (err: Throwable) {
            val s = TransformerAuditorStatus(
                state = VisionModelState.UNAVAILABLE,
                modelVersion = MODEL_VERSION,
                error = err.message ?: err.javaClass.simpleName,
            )
            _status.value = s
            s
        }
    }

    private fun runInferenceLocked(bitmap: Bitmap, sourceWidth: Int, sourceHeight: Int): List<ObjectDetection> {
        val interp = interpreter ?: return emptyList()
        val buf = inputBuffer ?: return emptyList()
        val target = resizedBitmap ?: return emptyList()
        val canvas = resizedCanvas ?: return emptyList()

        val t0 = SystemClock.elapsedRealtimeNanos()
        if (bitmap.width == inputWidth && bitmap.height == inputHeight) {
            bitmap.getPixels(pixels, 0, inputWidth, 0, 0, inputWidth, inputHeight)
        } else {
            canvas.drawBitmap(
                bitmap,
                Rect(0, 0, bitmap.width, bitmap.height),
                Rect(0, 0, inputWidth, inputHeight),
                null,
            )
            target.getPixels(pixels, 0, inputWidth, 0, 0, inputWidth, inputHeight)
        }

        buf.rewind()
        for (px in pixels) {
            buf.putFloat(((px shr 16) and 0xFF) / 255f)
            buf.putFloat(((px shr 8) and 0xFF) / 255f)
            buf.putFloat((px and 0xFF) / 255f)
        }
        buf.rewind()

        val outShape = interp.getOutputTensor(0).shape() // [1, 300, 8]
        val numQueries = outShape.getOrElse(1) { 300 }
        val numCols = outShape.getOrElse(2) { 8 }
        val output = Array(1) { Array(numQueries) { FloatArray(numCols) } }
        interp.run(buf, output)

        val dets = DfinePostProcessor.decode(
            rows = output[0],
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            scoreThreshold = scoreThreshold,
        )
        val elapsedMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0
        recordLatency(elapsedMs)
        return dets
    }

    private fun recordLatency(ms: Double) {
        synchronized(latencyWindow) {
            if (latencyWindow.size >= 30) latencyWindow.removeFirst()
            latencyWindow.addLast(ms)
            val sorted = latencyWindow.sorted()
            val p50 = sorted[sorted.size / 2]
            val p95 = sorted[((sorted.size - 1) * 0.95).toInt().coerceIn(0, sorted.lastIndex)]
            val cur = _status.value
            _status.value = cur.copy(
                lastInferenceMs = ms,
                p50InferenceMs = p50,
                p95InferenceMs = p95,
                auditsCompleted = cur.auditsCompleted + 1,
            )
        }
    }

    private fun loadAssetMappedBuffer(assetFile: String): MappedByteBuffer {
        context.assets.openFd(assetFile).use { fd ->
            FileInputStream(fd.fileDescriptor).use { fis ->
                return fis.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
            }
        }
    }

    companion object {
        const val DEFAULT_ASSET_FILE = "dfine_nano_veh_int8.tflite"
        const val MODEL_VERSION = "dfine-nano-veh-int8-v1"
    }
}
