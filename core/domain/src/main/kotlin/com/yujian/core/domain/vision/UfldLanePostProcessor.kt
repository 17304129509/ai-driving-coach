package com.yujian.core.domain.vision

import com.yujian.core.domain.model.LaneDetectionSource
import com.yujian.core.domain.model.LaneObservation
import com.yujian.core.domain.model.VisionConfig
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.tan

/**
 * Row-anchor specification and post-processor for LiteRT Ultra-Fast-Lane-Detection (UFLD).
 *
 * Output layout: flat float array representing `[numGrid + 1, numRowAnchors, numLanes]`
 * or `[numLanes, numRowAnchors, numGrid + 1]` (configurable via [UfldConfig]).
 * Channel indices 1 and 2 correspond to ego-left and ego-right boundaries.
 */
data class UfldConfig(
    val inputWidth: Int = 320,
    val inputHeight: Int = 160,
    val numGridCells: Int = 100,
    val rowAnchorsNorm: DoubleArray = DoubleArray(18) { idx -> 0.42 + idx * (0.54 / 17.0) },
    val numLanes: Int = 4,
    val egoLeftLaneIndex: Int = 1,
    val egoRightLaneIndex: Int = 2,
    val minRowProb: Double = 0.35,
    val minValidPointsPerBoundary: Int = 4,
    val modelVersion: String = "ufld-lite-int8-v1",
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is UfldConfig) return false
        return inputWidth == other.inputWidth &&
            inputHeight == other.inputHeight &&
            numGridCells == other.numGridCells &&
            rowAnchorsNorm.contentEquals(other.rowAnchorsNorm) &&
            numLanes == other.numLanes &&
            egoLeftLaneIndex == other.egoLeftLaneIndex &&
            egoRightLaneIndex == other.egoRightLaneIndex &&
            minRowProb == other.minRowProb &&
            minValidPointsPerBoundary == other.minValidPointsPerBoundary &&
            modelVersion == other.modelVersion
    }

    override fun hashCode(): Int {
        var result = inputWidth
        result = 31 * result + inputHeight
        result = 31 * result + numGridCells
        result = 31 * result + rowAnchorsNorm.contentHashCode()
        result = 31 * result + numLanes
        result = 31 * result + modelVersion.hashCode()
        return result
    }
}

data class UfldDecodeResult(
    val observation: LaneObservation?,
    val validLeftPoints: Int,
    val validRightPoints: Int,
    val invalidReason: String? = null,
)

class UfldLanePostProcessor(
    private val ufldConfig: UfldConfig = UfldConfig(),
    private val visionConfig: VisionConfig = VisionConfig(),
) {
    private data class NormPoint(val x: Double, val y: Double, val prob: Double)
    private data class Quad(val a: Double, val b: Double, val c: Double) {
        fun eval(u: Double): Double = a * u * u + b * u + c
    }

    /**
     * Decode logits shaped `[numLanes][numRowAnchors][numGridCells + 1]` into a [LaneObservation].
     * Returns `observation = null` with an explicit [UfldDecodeResult.invalidReason] when the
     * neural prediction is unreliable, signalling the caller to fall back to [LaneDetector].
     */
    fun decode(
        logitsPerLane: Array<Array<FloatArray>>,
        timestampMillis: Long,
        imageWidth: Int = ufldConfig.inputWidth,
        imageHeight: Int = ufldConfig.inputHeight,
    ): UfldDecodeResult {
        if (logitsPerLane.size <= max(ufldConfig.egoLeftLaneIndex, ufldConfig.egoRightLaneIndex)) {
            return UfldDecodeResult(null, 0, 0, "车道模型输出通道数不足")
        }
        val leftPts = decodeLanePoints(logitsPerLane[ufldConfig.egoLeftLaneIndex])
        val rightPts = decodeLanePoints(logitsPerLane[ufldConfig.egoRightLaneIndex])

        if (leftPts.size < ufldConfig.minValidPointsPerBoundary &&
            rightPts.size < ufldConfig.minValidPointsPerBoundary
        ) {
            return UfldDecodeResult(
                observation = null,
                validLeftPoints = leftPts.size,
                validRightPoints = rightPts.size,
                invalidReason = "有效车道锚点不足 (左 ${leftPts.size}, 右 ${rightPts.size})",
            )
        }

        val focalPx = (imageWidth / 2.0) / tan(visionConfig.cameraHorizontalFovDegrees * PI / 360.0)
        val horizonY = imageHeight * visionConfig.horizonRatio
        val bottomY = imageHeight * ufldConfig.rowAnchorsNorm.last()
        val topY = imageHeight * ufldConfig.rowAnchorsNorm.first()
        val span = (topY - bottomY).coerceAtMost(-1.0)
        val bottomDistance = focalPx * visionConfig.cameraHeightMeters / max(1.0, bottomY - horizonY)

        val leftFit = if (leftPts.size >= ufldConfig.minValidPointsPerBoundary) {
            fitQuad(leftPts, imageWidth, imageHeight, bottomY, span)
        } else null
        val rightFit = if (rightPts.size >= ufldConfig.minValidPointsPerBoundary) {
            fitQuad(rightPts, imageWidth, imageHeight, bottomY, span)
        } else null

        if (leftFit == null && rightFit == null) {
            return UfldDecodeResult(null, leftPts.size, rightPts.size, "车道二次拟合失败")
        }

        val expectedWidthPx = visionConfig.assumedLaneWidthMeters * focalPx / bottomDistance
        val leftBottomX = leftFit?.eval(0.0) ?: (rightFit!!.eval(0.0) - expectedWidthPx)
        val rightBottomX = rightFit?.eval(0.0) ?: (leftFit!!.eval(0.0) + expectedWidthPx)
        val laneWidthPx = rightBottomX - leftBottomX
        if (!laneWidthPx.isFinite() || laneWidthPx < 12.0 || laneWidthPx > imageWidth * 1.65) {
            return UfldDecodeResult(null, leftPts.size, rightPts.size, "车道宽度几何异常")
        }

        val laneWidthMeters = (laneWidthPx * bottomDistance / focalPx).coerceIn(2.2, 5.2)
        val centreX = imageWidth / 2.0
        val laneCentreBottomX = (leftBottomX + rightBottomX) / 2.0
        val offsetMeters = -(laneCentreBottomX - centreX) * bottomDistance / focalPx

        val farY = imageHeight * ufldConfig.rowAnchorsNorm[ufldConfig.rowAnchorsNorm.size / 2]
        val uFar = (farY - bottomY) / span
        val farDistance = focalPx * visionConfig.cameraHeightMeters / max(1.0, farY - horizonY)
        val expectedFarWidthPx = visionConfig.assumedLaneWidthMeters * focalPx / farDistance
        val leftFarX = leftFit?.eval(uFar) ?: (rightFit!!.eval(uFar) - expectedFarWidthPx)
        val rightFarX = rightFit?.eval(uFar) ?: (leftFit!!.eval(uFar) + expectedFarWidthPx)
        val farCentreX = (leftFarX + rightFarX) / 2.0

        val nearWorld = (laneCentreBottomX - centreX) * bottomDistance / focalPx
        val farWorld = (farCentreX - centreX) * farDistance / focalPx
        val headingErrorRad = atan2(-(farWorld - nearWorld), (farDistance - bottomDistance).coerceAtLeast(1.0))

        // Estimate curvature from quadratic second derivative (dx^2/dz^2)
        val quadA = when {
            leftFit != null && rightFit != null -> (leftFit.a + rightFit.a) * 0.5
            leftFit != null -> leftFit.a
            else -> rightFit!!.a
        }
        val dz = (farDistance - bottomDistance).coerceAtLeast(2.0)
        val midY = (bottomY + farY) * 0.5
        val uMid = (midY - bottomY) / span
        val midWorldX = (
            ((leftFit?.eval(uMid) ?: (rightFit!!.eval(uMid) - expectedFarWidthPx)) +
                (rightFit?.eval(uMid) ?: (leftFit!!.eval(uMid) + expectedFarWidthPx))) * 0.5 - centreX
            ) * ((bottomDistance + farDistance) * 0.5) / focalPx
        val chordMidX = (nearWorld + farWorld) * 0.5
        val curvaturePerMeter = (2.0 * (midWorldX - chordMidX) / (dz * dz))
            .takeIf { it.isFinite() }?.coerceIn(-0.05, 0.05) ?: (quadA * 1e-4).coerceIn(-0.05, 0.05)

        val leftProb = if (leftPts.isEmpty()) 0.0 else leftPts.map { it.prob }.average()
        val rightProb = if (rightPts.isEmpty()) 0.0 else rightPts.map { it.prob }.average()
        val anchorCount = ufldConfig.rowAnchorsNorm.size.coerceAtLeast(1)
        val coverage = ((leftPts.size + rightPts.size).toDouble() / (2.0 * anchorCount)).coerceIn(0.0, 1.0)
        val probScore = ((leftProb + rightProb) / (if (leftFit != null && rightFit != null) 2.0 else 1.0)).coerceIn(0.0, 1.0)
        val singleSidePenalty = if (leftFit == null || rightFit == null) 0.12 else 0.0
        val confidence = (0.20 + 0.45 * probScore + 0.35 * coverage - singleSidePenalty).coerceIn(0.05, 0.97)

        if (confidence < 0.32) {
            return UfldDecodeResult(null, leftPts.size, rightPts.size, "车道模型置信度过低")
        }

        val obs = LaneObservation(
            timestampMillis = timestampMillis,
            connected = true,
            offsetMeters = offsetMeters,
            laneWidthMeters = laneWidthMeters,
            headingErrorRad = headingErrorRad,
            curvaturePerMeter = curvaturePerMeter,
            confidence = confidence,
            leftConfidence = leftProb.coerceIn(0.0, 1.0),
            rightConfidence = rightProb.coerceIn(0.0, 1.0),
            source = LaneDetectionSource.LITERT_UFLD,
            modelVersion = ufldConfig.modelVersion,
            fallbackReason = null,
            leftBoundaryNorm = leftPts.map { it.x to it.y },
            rightBoundaryNorm = rightPts.map { it.x to it.y },
        )
        return UfldDecodeResult(obs, leftPts.size, rightPts.size, null)
    }

    private fun decodeLanePoints(rowLogits: Array<FloatArray>): List<NormPoint> {
        val g = ufldConfig.numGridCells
        val points = ArrayList<NormPoint>(rowLogits.size)
        val numRows = minOf(rowLogits.size, ufldConfig.rowAnchorsNorm.size)
        for (r in 0 until numRows) {
            val logits = rowLogits[r]
            if (logits.size < g + 1) continue
            var maxLogit = Float.NEGATIVE_INFINITY
            var argmax = 0
            for (k in 0..g) {
                if (logits[k] > maxLogit) {
                    maxLogit = logits[k]
                    argmax = k
                }
            }
            if (argmax == g) continue // background bin ("no lane at this row")

            var sumExp = 0.0
            val probs = DoubleArray(g + 1)
            for (k in 0..g) {
                val e = exp((logits[k] - maxLogit).toDouble())
                probs[k] = e
                sumExp += e
            }
            if (sumExp <= 1e-12) continue
            val existProb = 1.0 - probs[g] / sumExp
            if (existProb < ufldConfig.minRowProb) continue

            // Expected grid index over non-background bins
            var gridSum = 0.0
            var expectedK = 0.0
            for (k in 0 until g) {
                gridSum += probs[k]
                expectedK += probs[k] * (k + 0.5)
            }
            if (gridSum <= 1e-12) continue
            val xNorm = (expectedK / gridSum / g.toDouble()).coerceIn(0.0, 1.0)
            points += NormPoint(xNorm, ufldConfig.rowAnchorsNorm[r], existProb)
        }
        return points
    }

    private fun fitQuad(
        pts: List<NormPoint>,
        imageWidth: Int,
        imageHeight: Int,
        bottomY: Double,
        span: Double,
    ): Quad? {
        if (pts.size < 3) return null
        var n = 0.0
        var s1 = 0.0
        var s2 = 0.0
        var s3 = 0.0
        var s4 = 0.0
        var t0 = 0.0
        var t1 = 0.0
        var t2 = 0.0
        for (p in pts) {
            val px = p.x * imageWidth
            val py = p.y * imageHeight
            val u = (py - bottomY) / span
            val w = p.prob.coerceIn(0.2, 1.0)
            val u2 = u * u
            n += w
            s1 += w * u
            s2 += w * u2
            s3 += w * u2 * u
            s4 += w * u2 * u2
            t0 += w * px
            t1 += w * u * px
            t2 += w * u2 * px
        }
        val m = arrayOf(
            doubleArrayOf(s4, s3, s2, t2),
            doubleArrayOf(s3, s2, s1, t1),
            doubleArrayOf(s2, s1, n, t0),
        )
        val sol = solve3x3(m) ?: return null
        return Quad(sol[0], sol[1], sol[2])
    }

    private fun solve3x3(matrix: Array<DoubleArray>): DoubleArray? {
        for (col in 0 until 3) {
            var pivot = col
            for (row in col + 1 until 3) {
                if (abs(matrix[row][col]) > abs(matrix[pivot][col])) pivot = row
            }
            if (abs(matrix[pivot][col]) < 1e-9) return null
            if (pivot != col) {
                val tmp = matrix[col]
                matrix[col] = matrix[pivot]
                matrix[pivot] = tmp
            }
            for (row in col + 1 until 3) {
                val factor = matrix[row][col] / matrix[col][col]
                for (k in col..3) matrix[row][k] -= factor * matrix[col][k]
            }
        }
        val sol = DoubleArray(3)
        for (row in 2 downTo 0) {
            var sum = matrix[row][3]
            for (col in row + 1 until 3) sum -= matrix[row][col] * sol[col]
            sol[row] = sum / matrix[row][row]
        }
        return sol
    }
}
