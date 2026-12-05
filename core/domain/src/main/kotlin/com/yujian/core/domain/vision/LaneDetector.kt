package com.yujian.core.domain.vision

import com.yujian.core.domain.model.LaneObservation
import com.yujian.core.domain.model.LumaImage
import com.yujian.core.domain.model.VisionConfig
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/**
 * Classical lane detector, implemented directly on the luminance plane.
 *
 * No OpenCV means no 40 MB native payload, no NDK build and — more importantly — the
 * same code can run in unit tests on a desktop JVM. The pipeline is:
 *
 *   row-wise horizontal gradients → paired edge tracking with a width prior
 *   → robust quadratic fit → ground-plane inverse projection for metres.
 *
 * Dashed lines are handled by prediction through gaps; a missing side is reconstructed
 * from the 3.5 m lane-width prior and lowers confidence instead of failing the frame.
 */
class LaneDetector(
    private val config: VisionConfig = VisionConfig(),
) {
    private data class EdgePoint(val y: Int, val x: Double, val strength: Double)
    private data class Quad(val a: Double, val b: Double, val c: Double) {
        fun evalNormalized(u: Double): Double = a * u * u + b * u + c
    }

    private var previousOffset: Double? = null
    private var previousTimestamp = 0L
    private var smoothedOffset = 0.0
    private var smoothedConfidence = 0.0

    fun detect(image: LumaImage, timestampMillis: Long): LaneObservation {
        val width = image.width
        val height = image.height
        if (width < 80 || height < 60) return LaneObservation.UNAVAILABLE.copy(timestampMillis = timestampMillis)

        val horizon = (height * config.horizonRatio).toInt()
        val bottom = height - 6
        val top = horizon + max(24, (height * 0.16).toInt())
        if (top >= bottom - 10) return LaneObservation.UNAVAILABLE.copy(timestampMillis = timestampMillis)

        val focalPx = (width / 2.0) / tan(config.cameraHorizontalFovDegrees * PI / 360.0)
        val centreX = width / 2.0
        val span = (top - bottom).toDouble()
        val bottomDistance = focalPx * config.cameraHeightMeters / max(1, bottom - horizon)

        val leftPoints = mutableListOf<EdgePoint>()
        val rightPoints = mutableListOf<EdgePoint>()
        var leftReal = 0
        var rightReal = 0

        // Initial fit from the bottom band, where lane edges are widest and strongest.
        val initialRows = (bottom downTo max(top, bottom - 30))
        for (y in initialRows) {
            val distance = focalPx * config.cameraHeightMeters / max(1, y - horizon)
            val expectedWidth = config.assumedLaneWidthMeters * focalPx / distance
            val halfLine = 0.5 * config.laneLineWidthMeters * focalPx / distance
            val leftEdge = strongestEdge(image, y, (centreX - width * 0.42).toInt(), (centreX + 24).toInt(), positive = true)
            val rightEdge = strongestEdge(image, y, (centreX - 24).toInt(), (centreX + width * 0.46).toInt(), positive = false)
            // Turn the outer edges of the white line into the line centre, otherwise a
            // one-sided reconstruction is biased by half a line width.
            val left = leftEdge?.let { (it + halfLine).toInt() }
            val right = rightEdge?.let { (it - halfLine).toInt() }
            var leftX = left?.toDouble()
            var rightX = right?.toDouble()
            val strengthL = leftEdge?.let { gradientAt(image, it, y, positive = true) } ?: 0.0
            val strengthR = rightEdge?.let { gradientAt(image, it, y, positive = false) } ?: 0.0

            // When one side is outside the frame, reconstruct it from the 3.5 m prior.
            // When both candidates are really the two edges of the same white line
            // (width far below the expected lane width), keep the stronger side only.
            if (leftX != null && rightX != null) {
                val measured = rightX!! - leftX!!
                val ratio = measured / expectedWidth
                val weakSide = minOf(strengthL, strengthR) < 0.5 * maxOf(strengthL, strengthR)
                val implausible = ratio !in 0.78..1.28 || (weakSide && ratio !in 0.90..1.12)
                if (implausible) {
                    // Rain streaks, shadows and the opposite edge of the same white line
                    // can create a second candidate. Trust the stronger side and rebuild
                    // the other one from the lane-width prior.
                    if (strengthL >= strengthR) {
                        rightX = leftX!! + expectedWidth
                    } else {
                        leftX = rightX!! - expectedWidth
                    }
                }
            } else if (leftX != null) {
                rightX = leftX!! + expectedWidth
            } else if (rightX != null) {
                leftX = rightX!! - expectedWidth
            }
            if (leftX == null || rightX == null) continue
            val laneWidth = rightX!! - leftX!!
            if (laneWidth < 12.0 || laneWidth > width * 1.65) continue
            val leftRealHere = left != null && abs((leftX - (left?.toDouble() ?: -999.0))) < 0.1
            val rightRealHere = right != null && abs((rightX - (right?.toDouble() ?: -999.0))) < 0.1
            if (leftRealHere) {
                leftPoints += EdgePoint(y, leftX, strengthL)
                leftReal++
            }
            if (rightRealHere) {
                rightPoints += EdgePoint(y, rightX, strengthR)
                rightReal++
            }
            if (!leftRealHere) leftPoints += EdgePoint(y, leftX, config.laneEdgeThreshold * 0.5)
            if (!rightRealHere) rightPoints += EdgePoint(y, rightX, config.laneEdgeThreshold * 0.5)
        }

        if (leftPoints.size < 6 && rightPoints.size < 6) {
            return LaneObservation.UNAVAILABLE.copy(timestampMillis = timestampMillis)
        }

        var leftFit = fitQuadratic(leftPoints, bottom, span)
        var rightFit = fitQuadratic(rightPoints, bottom, span)
        if (leftFit == null && rightFit == null) {
            return LaneObservation.UNAVAILABLE.copy(timestampMillis = timestampMillis)
        }

        // Track upward from the bottom, using the current fit as prediction.
        val scanBottom = bottom - 1
        val scanTop = top
        for (y in scanBottom downTo scanTop) {
            val distance = focalPx * config.cameraHeightMeters / max(1, y - horizon)
            val expectedWidth = config.assumedLaneWidthMeters * focalPx / distance
            val halfLine = 0.5 * config.laneLineWidthMeters * focalPx / distance
            val u = (y - bottom) / span

            var predictedLeft = leftFit?.evalNormalized(u)
            var predictedRight = rightFit?.evalNormalized(u)
            if (predictedLeft == null && predictedRight != null) predictedLeft = predictedRight - expectedWidth
            if (predictedRight == null && predictedLeft != null) predictedRight = predictedLeft + expectedWidth
            if (predictedLeft == null || predictedRight == null) break

            if (predictedRight - predictedLeft < 7.0) break

            val searchRadius = if (expectedWidth > 40) 14 else 24
            val foundLeftEdge = strongestEdge(
                image, y,
                (predictedLeft - searchRadius - halfLine).toInt(),
                (predictedLeft + searchRadius + halfLine).toInt(),
                positive = true,
            )
            val foundRightEdge = strongestEdge(
                image, y,
                (predictedRight - searchRadius - halfLine).toInt(),
                (predictedRight + searchRadius + halfLine).toInt(),
                positive = false,
            )
            val foundLeft = foundLeftEdge?.let { (it + halfLine).toInt() }
            val foundRight = foundRightEdge?.let { (it - halfLine).toInt() }

            if (foundLeft != null) {
                leftPoints += EdgePoint(y, foundLeft.toDouble(), gradientAt(image, foundLeftEdge, y, true))
                leftReal++
                predictedLeft = foundLeft.toDouble()
            }
            if (foundRight != null) {
                rightPoints += EdgePoint(y, foundRight.toDouble(), gradientAt(image, foundRightEdge, y, false))
                rightReal++
                predictedRight = foundRight.toDouble()
            }
            if (foundLeft == null) {
                leftPoints += EdgePoint(y, predictedLeft, config.laneEdgeThreshold * 0.5)
            }
            if (foundRight == null) {
                rightPoints += EdgePoint(y, predictedRight, config.laneEdgeThreshold * 0.5)
            }

            if ((scanBottom - y) % 8 == 0) {
                fitQuadratic(leftPoints, bottom, span)?.let { leftFit = it }
                fitQuadratic(rightPoints, bottom, span)?.let { rightFit = it }
            }
        }

        leftFit = fitQuadratic(leftPoints, bottom, span) ?: leftFit
        rightFit = fitQuadratic(rightPoints, bottom, span) ?: rightFit
        if (leftFit == null || rightFit == null) {
            return LaneObservation.UNAVAILABLE.copy(timestampMillis = timestampMillis)
        }

        val uBottom = 0.0
        var leftX = leftFit.evalNormalized(uBottom)
        var rightX = rightFit.evalNormalized(uBottom)
        var laneWidthPx = rightX - leftX
        if (laneWidthPx < 10.0 || laneWidthPx > width * 1.4) {
            val expected = config.assumedLaneWidthMeters * focalPx / bottomDistance
            val centre = (leftX + rightX) / 2.0
            leftX = centre - expected / 2.0
            rightX = centre + expected / 2.0
            laneWidthPx = expected
        }

        val centrePx = (leftX + rightX) / 2.0
        val rawOffset = -(centrePx - centreX) * bottomDistance / focalPx
        val laneWidthMeters = (laneWidthPx * bottomDistance / focalPx).coerceIn(2.2, 5.2)

        val totalRows = (scanBottom - scanTop + 1).coerceAtLeast(1)
        val coverage = ((leftReal + rightReal).toDouble() / (2.0 * totalRows)).coerceIn(0.0, 1.0)
        val gradientScore = (
            leftPoints.filter { it.strength > config.laneEdgeThreshold }
                .map { it.strength } + rightPoints.filter { it.strength > config.laneEdgeThreshold }.map { it.strength }
            ).let { strengths ->
            if (strengths.isEmpty()) 0.0 else (strengths.average() / 90.0).coerceIn(0.0, 1.0)
        }
        val residual = fitResidual(leftPoints, leftFit, bottom, span) +
            fitResidual(rightPoints, rightFit, bottom, span)
        val residualScore = (1.0 - residual / 8.0).coerceIn(0.0, 1.0)
        val widthScore = (1.0 - abs(laneWidthMeters - config.assumedLaneWidthMeters) / 1.2).coerceIn(0.0, 1.0)
        val sidePenalty = when {
            leftReal < 8 && rightReal < 8 -> 0.18
            leftReal < 8 || rightReal < 8 -> 0.07
            else -> 0.0
        }

        var confidence = 0.24 + 0.30 * coverage + 0.20 * gradientScore +
            0.14 * residualScore + 0.12 * widthScore - sidePenalty
        confidence = confidence.coerceIn(0.05, 0.95)

        // Temporal smoothing: lane edges flutter by a few centimetres frame to frame.
        val now = timestampMillis
        val gap = now - previousTimestamp
        val hadPrevious = previousOffset != null
        val smoothed = if (hadPrevious && gap in 1..1500 && confidence > 0.3) {
            rawOffset * 0.65 + previousOffset!! * 0.35
        } else {
            rawOffset
        }
        previousOffset = smoothed
        previousTimestamp = now
        smoothedOffset = smoothed
        smoothedConfidence = if (hadPrevious && gap in 1..1500) {
            smoothedConfidence * 0.6 + confidence * 0.4
        } else {
            confidence
        }

        val uFar = ((bottom - 36) - bottom) / span
        val farX = (leftFit.evalNormalized(uFar) + rightFit.evalNormalized(uFar)) / 2.0
        val nearDistance = bottomDistance
        val farDistance = focalPx * config.cameraHeightMeters / max(1, (bottom - 36) - horizon)
        val nearWorld = (centrePx - centreX) * nearDistance / focalPx
        val farWorld = (farX - centreX) * farDistance / focalPx
        val heading = atan2(-(farWorld - nearWorld), (farDistance - nearDistance).coerceAtLeast(1.0))

        val headingConfidence = if (leftReal > 10 && rightReal > 10) confidence else confidence * 0.7
        return LaneObservation(
            timestampMillis = timestampMillis,
            connected = confidence > 0.28,
            offsetMeters = smoothed,
            laneWidthMeters = laneWidthMeters,
            headingErrorRad = heading,
            curvaturePerMeter = 0.0,
            confidence = smoothedConfidence,
            leftConfidence = confidence,
            rightConfidence = headingConfidence,
        )
    }

    fun reset() {
        previousOffset = null
        previousTimestamp = 0L
        smoothedOffset = 0.0
        smoothedConfidence = 0.0
    }

    private fun strongestEdge(
        image: LumaImage,
        y: Int,
        from: Int,
        to: Int,
        positive: Boolean,
    ): Int? {
        val start = max(2, from)
        val end = min(image.width - 3, to)
        if (start > end) return null
        var bestX = -1
        var best = 0.0
        for (x in start..end) {
            val g = image.at(x + 1, y) - image.at(x - 1, y)
            val v = if (positive) g.toDouble() else -g.toDouble()
            if (v > best) {
                best = v
                bestX = x
            }
        }
        return if (best >= config.laneEdgeThreshold) bestX else null
    }

    private fun gradientAt(image: LumaImage, x: Int, y: Int, positive: Boolean): Double {
        val g = (image.at(x + 1, y) - image.at(x - 1, y)).toDouble()
        return if (positive) g else -g
    }

    private fun fitQuadratic(points: List<EdgePoint>, bottom: Int, span: Double): Quad? {
        if (points.size < 4) return null
        var current = points
        var fit = solveQuadratic(current, bottom, span) ?: return null
        repeat(2) {
            val filtered = current.filter {
                val u = (it.y - bottom) / span
                abs(fit.evalNormalized(u) - it.x) < 4.0
            }
            if (filtered.size >= 4) {
                current = filtered
                solveQuadratic(current, bottom, span)?.let { fit = it }
            }
        }
        return fit
    }

    private fun solveQuadratic(points: List<EdgePoint>, bottom: Int, span: Double): Quad? {
        // Weighted least squares with normalized u in [-1, 0].
        var n = 0.0
        var s1 = 0.0
        var s2 = 0.0
        var s3 = 0.0
        var s4 = 0.0
        var t0 = 0.0
        var t1 = 0.0
        var t2 = 0.0
        points.forEach { point ->
            val u = (point.y - bottom) / span
            val w = (point.strength / 60.0).coerceIn(0.15, 2.0)
            val u2 = u * u
            n += w
            s1 += w * u
            s2 += w * u2
            s3 += w * u2 * u
            s4 += w * u2 * u2
            t0 += w * point.x
            t1 += w * u * point.x
            t2 += w * u2 * point.x
        }
        if (n < 3.5) return null

        // Normal equations for [a, b, c].
        val m = arrayOf(
            doubleArrayOf(s4, s3, s2, t2),
            doubleArrayOf(s3, s2, s1, t1),
            doubleArrayOf(s2, s1, n, t0),
        )
        return gaussianSolve(m)?.let { Quad(it[0], it[1], it[2]) }
    }

    private fun gaussianSolve(matrix: Array<DoubleArray>): DoubleArray? {
        val n = 3
        for (col in 0 until n) {
            var pivot = col
            for (row in col + 1 until n) {
                if (abs(matrix[row][col]) > abs(matrix[pivot][col])) pivot = row
            }
            if (abs(matrix[pivot][col]) < 1e-9) return null
            if (pivot != col) {
                val tmp = matrix[col]
                matrix[col] = matrix[pivot]
                matrix[pivot] = tmp
            }
            for (row in col + 1 until n) {
                val factor = matrix[row][col] / matrix[col][col]
                for (k in col..n) matrix[row][k] -= factor * matrix[col][k]
            }
        }
        val solution = DoubleArray(n)
        for (row in n - 1 downTo 0) {
            var sum = matrix[row][n]
            for (col in row + 1 until n) sum -= matrix[row][col] * solution[col]
            solution[row] = sum / matrix[row][row]
        }
        return solution
    }

    private fun fitResidual(points: List<EdgePoint>, fit: Quad, bottom: Int, span: Double): Double {
        if (points.isEmpty()) return 0.0
        var sum = 0.0
        points.forEach {
            val u = (it.y - bottom) / span
            sum += abs(fit.evalNormalized(u) - it.x)
        }
        return sum / points.size
    }
}
