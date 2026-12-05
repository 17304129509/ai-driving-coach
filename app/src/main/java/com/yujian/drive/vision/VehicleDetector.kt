package com.yujian.drive.vision

import android.content.Context
import android.graphics.Bitmap
import com.yujian.core.domain.vision.ObjectDetection
import org.tensorflow.lite.support.common.FileUtil
import org.tensorflow.lite.support.image.TensorImage
import org.tensorflow.lite.task.core.BaseOptions
import org.tensorflow.lite.task.vision.detector.ObjectDetector

/**
 * TFLite EfficientDet-Lite0 (COCO) wrapper. Only vehicle classes are kept.
 * The model lives in assets; if it cannot be loaded the lane pipeline keeps working
 * and the UI explicitly says following distance is unavailable.
 */
class VehicleDetector(private val context: Context) {
    private var detector: ObjectDetector? = null
    private var lastError: String? = null

    val available: Boolean get() = detector != null
    val error: String? get() = lastError

    fun initialize() {
        if (detector != null) return
        runCatching {
            val options = ObjectDetector.ObjectDetectorOptions.builder()
                .setBaseOptions(BaseOptions.builder().setNumThreads(2).build())
                .setScoreThreshold(0.35f)
                .setMaxResults(12)
                .build()
            detector = ObjectDetector.createFromFileAndOptions(
                context,
                MODEL_FILE,
                options,
            )
        }.onFailure {
            lastError = it.message
            detector = null
        }
    }

    fun detect(bitmap: Bitmap): List<ObjectDetection> {
        val model = detector ?: return emptyList()
        return runCatching {
            val tensor = TensorImage.fromBitmap(bitmap)
            model.detect(tensor).mapNotNull { detection ->
                val category = detection.categories.maxByOrNull { it.score } ?: return@mapNotNull null
                val label = category.label.lowercase()
                if (label !in VEHICLE_LABELS) return@mapNotNull null
                val box = detection.boundingBox
                ObjectDetection(
                    label = label,
                    confidence = category.score.toDouble(),
                    left = box.left.toDouble(),
                    top = box.top.toDouble(),
                    right = box.right.toDouble(),
                    bottom = box.bottom.toDouble(),
                )
            }
        }.getOrDefault(emptyList())
    }

    fun close() {
        runCatching { detector?.close() }
        detector = null
    }

    companion object {
        private const val MODEL_FILE = "efficientdet_lite0.tflite"
        private val VEHICLE_LABELS = setOf("car", "truck", "bus", "motorcycle", "vehicle")
    }
}
