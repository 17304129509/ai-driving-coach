package com.yujian.drive.sensors

import android.content.Context
import android.os.SystemClock
import com.yujian.core.domain.detect.ImuEventModel
import com.yujian.core.domain.detect.ImuModelClass
import com.yujian.core.domain.detect.ImuModelVote
import com.yujian.core.domain.model.VehicleSample
import org.json.JSONObject
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque

/**
 * M17 on-device IMU classifier (1D-CNN, TFLite). It is an additive second opinion:
 * whenever the model is missing, still warming up, uncertain, slow or throwing,
 * [onSample] returns null and the threshold detector keeps working alone.
 *
 * Input window matches the shipped training window: 2.0 s @ 50 Hz, channels
 * [longitudinal accel, lateral accel, vertical accel, yaw rate]. The class list,
 * normalization and version are read from imu_event_model.json so the same APK can run
 * the 3-class BYD model or the 5-class mixed public-data model.
 */
class ImuEventClassifier(context: Context) : ImuEventModel {

    private val appContext = context.applicationContext

    private var interpreter: Interpreter? = null
    private var metadata: Metadata? = null
    private val window = ArrayDeque<FloatArray>()
    private val timestamps = ArrayDeque<Long>()
    private var samplesSinceEval = 0
    private var evaluatedOnce = false
    private var backoffUntilElapsedMs = 0L

    var modelVersion: String = ""
        private set

    var loadError: String? = null
        private set

    val isAvailable: Boolean get() = interpreter != null && metadata != null

    private data class Metadata(
        val version: String,
        val windowSamples: Int,
        val mean: FloatArray,
        val std: FloatArray,
        val labelCount: Int,
        val classesByIndex: List<ImuModelClass?>,
        val pThreshold: Double,
        val thresholds: Map<ImuModelClass, Double>,
    )

    init {
        runCatching {
            val modelBytes = appContext.assets.open(MODEL_ASSET).use { it.readBytes() }
            val meta = JSONObject(
                appContext.assets.open(METADATA_ASSET).use { it.readBytes().toString(Charsets.UTF_8) },
            )
            val labels = meta.getJSONArray("labels")
            val classes = mutableListOf<ImuModelClass?>()
            for (i in 0 until labels.length()) {
                classes.add(classOf(labels.getString(i)))
            }
            if (classes.isEmpty() || classes[0] != ImuModelClass.NORMAL) {
                error("metadata labels must start with normal")
            }
            if (classes.drop(1).all { it == null }) {
                error("metadata has no recognized event labels")
            }
            val classesByName = classes.mapIndexedNotNull { index, cls ->
                if (cls != null && index < labels.length()) labels.getString(index) to (index to cls) else null
            }.toMap()
            val thresholds = mutableMapOf<ImuModelClass, Double>()
            meta.optJSONObject("thresholds")?.let { obj ->
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val pair = classesByName[key] ?: continue
                    thresholds[pair.second] = obj.optDouble(key, P_THRESHOLD_FALLBACK)
                }
            }
            metadata = Metadata(
                version = meta.optString("version", "imu-event-cnn"),
                windowSamples = meta.optInt("window_samples", 100),
                mean = meta.getJSONArray("mean").toFloatArray(),
                std = meta.getJSONArray("std").toFloatArray(),
                labelCount = labels.length(),
                classesByIndex = classes,
                pThreshold = meta.optDouble(
                    "p_threshold",
                    meta.optDouble("p_threshold_brake", 0.7),
                ),
                thresholds = thresholds,
            ).also { modelVersion = it.version }
            val buffer = ByteBuffer.allocateDirect(modelBytes.size).order(ByteOrder.nativeOrder())
            buffer.put(modelBytes)
            buffer.rewind()
            interpreter = Interpreter(
                buffer,
                Interpreter.Options().apply { numThreads = 2 },
            )
        }.onFailure { error ->
            loadError = "IMU 模型未加载：${error.message ?: error.javaClass.simpleName}"
            interpreter = null
            metadata = null
        }
    }

    @Synchronized
    override fun onSample(sample: VehicleSample): ImuModelVote? {
        val model = metadata ?: return null
        val runtime = interpreter ?: return null
        window.addLast(
            floatArrayOf(
                sample.longitudinalAccel.toFloat(),
                sample.lateralAccel.toFloat(),
                sample.verticalAccel.toFloat(),
                sample.yawRate.toFloat(),
            ),
        )
        timestamps.addLast(sample.timestampMillis)
        while (window.size > model.windowSamples) {
            window.removeFirst()
            timestamps.removeFirst()
        }
        samplesSinceEval++
        if (window.size < model.windowSamples) return null
        if (evaluatedOnce && samplesSinceEval < STRIDE_SAMPLES) return null
        samplesSinceEval = 0
        evaluatedOnce = true
        val now = SystemClock.elapsedRealtime()
        if (now < backoffUntilElapsedMs) return null
        val startedAt = SystemClock.elapsedRealtime()
        val vote = runCatching { infer(runtime, model) }.getOrNull()
        val cost = SystemClock.elapsedRealtime() - startedAt
        if (cost > MAX_INFERENCE_MS) {
            // Do not block the sensor loop: pause model votes and let the threshold
            // detector drive detection until later windows.
            backoffUntilElapsedMs = now + TIMEOUT_BACKOFF_MS
            return null
        }
        return vote
    }

    private fun infer(runtime: Interpreter, model: Metadata): ImuModelVote? {
        val windowSamples = model.windowSamples
        val input = FloatArray(windowSamples * CHANNELS)
        var i = 0
        var startTs = 0L
        var endTs = 0L
        val windowTimestamps = timestamps.toList()
        for (point in window) {
            if (i == 0) startTs = windowTimestamps[0]
            endTs = windowTimestamps.getOrElse(i) { endTs }
            for (c in 0 until CHANNELS) {
                input[i * CHANNELS + c] = (point[c] - model.mean[c]) / model.std[c]
            }
            i++
        }
        if (i != windowSamples) return null
        val inputBuffer = ByteBuffer.allocateDirect(input.size * 4)
            .order(ByteOrder.nativeOrder())
            .also {
                it.asFloatBuffer().put(input)
                it.rewind()
            }
        val output = Array(1) { FloatArray(model.labelCount) }
        runtime.run(inputBuffer, output)
        // The exported TFLite model ends with a Dense(softmax) layer, so
        // output[0] is already a probability distribution.  Do not apply
        // softmax again here: doing so flattens confidence (max becomes about
        // 0.58 for three classes) and makes every 0.7 event threshold
        // unreachable, silently disabling the model path.
        val probs = output[0]
        if (probs.any { !it.isFinite() }) return null
        // Contract with the export pipeline: the TFLite output is already a
        // probability distribution. If a future asset emits logits, fall back
        // to the threshold detector instead of treating logits as confidence.
        val probSum = probs.sum()
        if (probSum < 0.99f || probSum > 1.01f) return null
        var bestIndex = 0
        for (index in probs.indices) {
            if (probs[index] > probs[bestIndex]) bestIndex = index
        }
        val className = model.classesByIndex.getOrNull(bestIndex) ?: return null
        val confidence = probs[bestIndex].toDouble()
        if (className == ImuModelClass.NORMAL) return null
        val threshold = model.thresholds[className] ?: model.pThreshold
        if (confidence < threshold) return null
        return ImuModelVote(
            className = className,
            confidence = confidence,
            timestampMillis = endTs,
            windowStartMillis = startTs,
            windowEndMillis = endTs,
            modelVersion = model.version,
        )
    }

    @Synchronized
    override fun reset() {
        window.clear()
        timestamps.clear()
        samplesSinceEval = 0
        evaluatedOnce = false
        backoffUntilElapsedMs = 0L
    }

    @Synchronized
    fun close() {
        runCatching { interpreter?.close() }
        interpreter = null
    }

    private fun org.json.JSONArray.toFloatArray(): FloatArray =
        FloatArray(length()) { getDouble(it).toFloat() }

    private fun classOf(label: String): ImuModelClass? = when (label) {
        "normal" -> ImuModelClass.NORMAL
        "harsh_brake" -> ImuModelClass.HARSH_BRAKE
        "sharp_turn" -> ImuModelClass.HARSH_CORNER
        "lane_change", "lateral" -> ImuModelClass.LATERAL
        "harsh_accel" -> ImuModelClass.HARSH_ACCEL
        else -> null
    }

    companion object {
        private const val MODEL_ASSET = "imu_event_cnn.tflite"
        private const val METADATA_ASSET = "imu_event_model.json"
        private const val CHANNELS = 4
        private const val STRIDE_SAMPLES = 25 // evaluate every 0.5 s @ 50 Hz
        private const val MAX_INFERENCE_MS = 100L
        private const val TIMEOUT_BACKOFF_MS = 5_000L
        private const val P_THRESHOLD_FALLBACK = 0.7
    }
}
