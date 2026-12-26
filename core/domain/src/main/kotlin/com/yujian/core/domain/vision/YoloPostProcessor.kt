package com.yujian.core.domain.vision

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-Kotlin LetterBox geometry and YOLO11n / YOLO26n output decoders.
 *
 * Lives in `:core:domain` so coordinate transforms, class filtering, and NMS can be
 * exhaustively unit-tested on the desktop JVM with zero Android dependency.
 */
data class LetterBoxTransform(
    val sourceWidth: Int,
    val sourceHeight: Int,
    val inputWidth: Int,
    val inputHeight: Int,
    val scale: Double,
    val padLeft: Int,
    val padTop: Int,
    val resizedWidth: Int,
    val resizedHeight: Int,
) {
    fun toSourceX(xInModel: Double): Double =
        ((xInModel - padLeft) / scale).coerceIn(0.0, sourceWidth.toDouble())

    fun toSourceY(yInModel: Double): Double =
        ((yInModel - padTop) / scale).coerceIn(0.0, sourceHeight.toDouble())

    companion object {
        fun compute(sourceWidth: Int, sourceHeight: Int, inputWidth: Int, inputHeight: Int): LetterBoxTransform {
            require(sourceWidth > 0 && sourceHeight > 0 && inputWidth > 0 && inputHeight > 0)
            val scale = min(inputWidth.toDouble() / sourceWidth, inputHeight.toDouble() / sourceHeight)
            val resizedW = (sourceWidth * scale).roundToInt().coerceIn(1, inputWidth)
            val resizedH = (sourceHeight * scale).roundToInt().coerceIn(1, inputHeight)
            val padLeft = ((inputWidth - resizedW) / 2.0 - 0.1).roundToInt().coerceAtLeast(0)
            val padTop = ((inputHeight - resizedH) / 2.0 - 0.1).roundToInt().coerceAtLeast(0)
            return LetterBoxTransform(
                sourceWidth = sourceWidth,
                sourceHeight = sourceHeight,
                inputWidth = inputWidth,
                inputHeight = inputHeight,
                scale = scale,
                padLeft = padLeft,
                padTop = padTop,
                resizedWidth = resizedW,
                resizedHeight = resizedH,
            )
        }
    }
}

object YoloPostProcessor {
    /** Unified road_8cls taxonomy retained vehicle classes (excluding walking Person / Bike / Tricycle for lead car). */
    val ROAD8_VEHICLE_CLASSES: Map<Int, String> = mapOf(
        1 to "car",
        2 to "van",
        3 to "bus",
        4 to "truck",
        5 to "motorcycle",
    )

    /** Standard COCO 80-class vehicle indices. */
    val COCO_VEHICLE_CLASSES: Map<Int, String> = mapOf(
        2 to "car",
        3 to "motorcycle",
        5 to "bus",
        7 to "truck",
    )

    /**
     * Decode YOLO11 output tensor in `[channels][anchors]` layout (`channels = 4 + numClasses`),
     * where rows 0..3 are `[cx, cy, w, h]` (either normalized `[0,1]` or pixel-space `[0,inputSize]`),
     * apply vehicle class filtering + greedy IoU NMS, and invert LetterBox to source pixels.
     */
    fun decodeYolo11(
        channelsFirst: Array<FloatArray>,
        transform: LetterBoxTransform,
        classMap: Map<Int, String> = ROAD8_VEHICLE_CLASSES,
        scoreThreshold: Double = 0.25,
        nmsIouThreshold: Double = 0.45,
        maxResults: Int = 20,
    ): List<ObjectDetection> {
        if (channelsFirst.size < 5) return emptyList()
        val numAnchors = channelsFirst[0].size
        if (numAnchors == 0) return emptyList()
        val numClasses = channelsFirst.size - 4

        var maxWh = 0f
        for (a in 0 until numAnchors) {
            val w = channelsFirst[2][a]
            val h = channelsFirst[3][a]
            if (w > maxWh) maxWh = w
            if (h > maxWh) maxWh = h
        }
        val normalized = maxWh <= 2.0f
        val xScale = if (normalized) transform.inputWidth.toDouble() else 1.0
        val yScale = if (normalized) transform.inputHeight.toDouble() else 1.0

        val candidates = ArrayList<ObjectDetection>(32)
        for (a in 0 until numAnchors) {
            var bestScore = scoreThreshold.toFloat()
            var bestClass = -1
            for (c in 0 until numClasses) {
                val sc = channelsFirst[4 + c][a]
                if (sc >= bestScore) {
                    bestScore = sc
                    bestClass = c
                }
            }
            if (bestClass < 0) continue
            val label = classMap[bestClass] ?: continue

            val cx = channelsFirst[0][a] * xScale
            val cy = channelsFirst[1][a] * yScale
            val bw = channelsFirst[2][a] * xScale
            val bh = channelsFirst[3][a] * yScale

            val left = transform.toSourceX(cx - bw * 0.5)
            val top = transform.toSourceY(cy - bh * 0.5)
            val right = transform.toSourceX(cx + bw * 0.5)
            val bottom = transform.toSourceY(cy + bh * 0.5)
            if (right - left > 1.0 && bottom - top > 1.0) {
                candidates += ObjectDetection(
                    label = label,
                    confidence = bestScore.toDouble(),
                    left = left,
                    top = top,
                    right = right,
                    bottom = bottom,
                    classId = bestClass,
                )
            }
        }
        return nms(candidates, nmsIouThreshold, maxResults)
    }

    /**
     * Decode YOLO26 native NMS-free end-to-end output `[numDets][6]`,
     * where each row is `[x1, y1, x2, y2, score, classId]`.
     */
    fun decodeYolo26EndToEnd(
        detections: Array<FloatArray>,
        transform: LetterBoxTransform,
        classMap: Map<Int, String> = ROAD8_VEHICLE_CLASSES,
        scoreThreshold: Double = 0.25,
        maxResults: Int = 20,
    ): List<ObjectDetection> {
        if (detections.isEmpty() || detections[0].size < 6) return emptyList()
        var maxCoord = 0f
        for (row in detections) {
            for (k in 0..3) {
                if (row[k] > maxCoord) maxCoord = row[k]
            }
        }
        val normalized = maxCoord <= 2.0f
        val xScale = if (normalized) transform.inputWidth.toDouble() else 1.0
        val yScale = if (normalized) transform.inputHeight.toDouble() else 1.0

        val out = ArrayList<ObjectDetection>(min(detections.size, maxResults))
        for (row in detections) {
            val score = row[4].toDouble()
            if (score < scoreThreshold) continue
            val classId = row[5].roundToInt()
            val label = classMap[classId] ?: continue

            val left = transform.toSourceX(row[0] * xScale)
            val top = transform.toSourceY(row[1] * yScale)
            val right = transform.toSourceX(row[2] * xScale)
            val bottom = transform.toSourceY(row[3] * yScale)
            if (right - left > 1.0 && bottom - top > 1.0) {
                out += ObjectDetection(
                    label = label,
                    confidence = score,
                    left = left,
                    top = top,
                    right = right,
                    bottom = bottom,
                    classId = classId,
                )
            }
        }
        return out.sortedByDescending { it.confidence }.take(maxResults)
    }

    fun nms(
        detections: List<ObjectDetection>,
        iouThreshold: Double = 0.45,
        maxResults: Int = 20,
    ): List<ObjectDetection> {
        if (detections.isEmpty()) return emptyList()
        val sorted = detections.sortedByDescending { it.confidence }
        val kept = ArrayList<ObjectDetection>(min(sorted.size, maxResults))
        for (candidate in sorted) {
            var suppressed = false
            for (existing in kept) {
                if (candidate.iou(existing) > iouThreshold) {
                    suppressed = true
                    break
                }
            }
            if (!suppressed) {
                kept += candidate
                if (kept.size >= maxResults) break
            }
        }
        return kept
    }
}
