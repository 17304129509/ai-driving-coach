package com.yujian.core.domain.vision

import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin post-processor for the bundled D-FINE-Nano mobile Transformer auditor
 * (`dfine_nano_veh_int8.tflite`, output tensor `[1, 300, 8]` = `[cx, cy, w, h, p_car, p_motorcycle, p_bus, p_truck]`).
 */
object DfinePostProcessor {

    private val VEHICLE_LABELS = arrayOf("car", "motorcycle", "bus", "truck")
    private val VEHICLE_CLASS_IDS = intArrayOf(1, 5, 3, 4) // align with ROAD8 vehicle IDs

    fun decode(
        rows: Array<FloatArray>,
        sourceWidth: Int,
        sourceHeight: Int,
        scoreThreshold: Double = 0.35,
        dedupIouThreshold: Double = 0.55,
    ): List<ObjectDetection> {
        if (rows.isEmpty() || sourceWidth <= 0 || sourceHeight <= 0) return emptyList()
        val raw = ArrayList<ObjectDetection>(32)
        val w = sourceWidth.toDouble()
        val h = sourceHeight.toDouble()

        for (row in rows) {
            if (row.size < 8) continue
            var bestIdx = 0
            var bestScore = row[4].toDouble()
            for (c in 1..3) {
                val sc = row[4 + c].toDouble()
                if (sc > bestScore) {
                    bestScore = sc
                    bestIdx = c
                }
            }
            if (!bestScore.isFinite() || bestScore < scoreThreshold) continue

            val cx = row[0].toDouble() * w
            val cy = row[1].toDouble() * h
            val bw = row[2].toDouble() * w
            val bh = row[3].toDouble() * h
            val left = (cx - bw * 0.5).coerceIn(0.0, w)
            val top = (cy - bh * 0.5).coerceIn(0.0, h)
            val right = (cx + bw * 0.5).coerceIn(0.0, w)
            val bottom = (cy + bh * 0.5).coerceIn(0.0, h)
            if (right - left < 3.0 || bottom - top < 3.0) continue

            raw += ObjectDetection(
                label = VEHICLE_LABELS[bestIdx],
                confidence = bestScore.coerceIn(0.0, 1.0),
                left = left,
                top = top,
                right = right,
                bottom = bottom,
                classId = VEHICLE_CLASS_IDS[bestIdx],
            )
        }

        if (raw.size <= 1) return raw
        raw.sortByDescending { it.confidence }
        val kept = ArrayList<ObjectDetection>(raw.size)
        for (cand in raw) {
            if (kept.none { cand.iou(it) > dedupIouThreshold }) {
                kept += cand
            }
        }
        return kept
    }
}
