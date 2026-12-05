package com.yujian.core.domain.vision

import com.yujian.core.domain.model.LumaImage
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/**
 * Renders a synthetic dash-camera road frame.
 *
 * This exists for two reasons:
 * - the lane detector and the following-distance geometry can be tested with known
 *   ground truth on plain JVMs, without a phone or a car;
 * - the in-app demo can show a real analysis overlay over a synthetic road instead
 *   of claiming that a virtual camera is a real drive.
 */
class SyntheticRoadRenderer(
    private val width: Int = 320,
    private val height: Int = 180,
    private val cameraHeightMeters: Double = 1.35,
    private val horizontalFovDegrees: Double = 62.0,
) {
    private val focalPx = (width / 2.0) / tan(horizontalFovDegrees * PI / 360.0)
    private val horizonY = (height * 0.335).toInt()
    private val centreX = width / 2.0

    data class Scene(
        val egoOffsetMeters: Double = 0.0,
        val headingErrorRad: Double = 0.0,
        val curvaturePerMeter: Double = 0.0,
        val leadDistanceMeters: Double? = null,
        val leadLateralMeters: Double = 0.0,
        val night: Boolean = false,
        val rain: Boolean = false,
        val seed: Int = 1,
    )

    fun render(scene: Scene): LumaImage {
        val pixels = ByteArray(width * height)
        val roadBase = if (scene.night) 18 else 44
        val skyTop = if (scene.night) 8 else 96
        val skyBottom = if (scene.night) 22 else 72

        for (y in 0 until height) {
            if (y < horizonY) {
                val t = y.toDouble() / horizonY
                val sky = lerp(skyTop, skyBottom, t).toInt()
                for (x in 0 until width) {
                    pixels[y * width + x] = (sky + noise(x, y, scene.seed) * 2).toByte()
                }
                continue
            }

            val distance = distanceForRow(y)
            val laneCentre = laneCentreAt(distance, scene)
            val laneHalfWidth = 1.75
            val leftWorld = laneCentre - laneHalfWidth
            val rightWorld = laneCentre + laneHalfWidth
            val leftX = projectX(leftWorld, distance)
            val rightX = projectX(rightWorld, distance)
            val lineWidthPx = max(1.0, 0.14 * focalPx / distance)

            for (x in 0 until width) {
                var value = roadBase
                // Slight lane texture and shoulder shading.
                value += (noise(x, y, scene.seed) * 3)
                if (x < leftX - 3 || x > rightX + 3) value -= 7
                if (scene.night && y > horizonY + 40) value += 4
                pixels[y * width + x] = value.toByte()
            }

            drawLaneLine(pixels, y, leftX, lineWidthPx, if (scene.night) 205 else 224)
            drawLaneLine(pixels, y, rightX, lineWidthPx, if (scene.night) 205 else 224)
        }

        if (scene.rain) {
            drawRain(pixels, scene.seed)
        }
        scene.leadDistanceMeters?.let { drawLeadVehicle(pixels, it, scene.leadLateralMeters, scene.night) }
        drawVignette(pixels)
        return LumaImage(width, height, pixels)
    }

    private fun laneCentreAt(distance: Double, scene: Scene): Double {
        // Positive heading error means the lane heads to the right in the scene.
        return -scene.egoOffsetMeters +
            tan(scene.headingErrorRad) * distance +
            0.5 * scene.curvaturePerMeter * distance * distance
    }

    private fun distanceForRow(y: Int): Double {
        val dy = max(1, y - horizonY)
        return focalPx * cameraHeightMeters / dy
    }

    private fun projectX(worldX: Double, distance: Double): Double =
        centreX + worldX * focalPx / distance

    private fun drawLaneLine(pixels: ByteArray, y: Int, centre: Double, widthPx: Double, value: Int) {
        val half = widthPx / 2.0
        val start = (centre - half).toInt()
        val end = (centre + half).toInt()
        for (x in start..end) {
            if (x in 0 until width) {
                val current = pixels[y * width + x].toInt() and 0xFF
                pixels[y * width + x] = max(current, value).toByte()
            }
        }
    }

    private fun drawLeadVehicle(
        pixels: ByteArray,
        distance: Double,
        lateral: Double,
        night: Boolean,
    ) {
        if (distance < 2.0 || distance > 120.0) return
        val bottomY = horizonY + focalPx * cameraHeightMeters / distance
        val topY = bottomY - focalPx * 1.45 / distance
        val centre = projectX(lateral, distance)
        val halfWidth = 0.9 * focalPx / distance
        if (bottomY < 0 || topY > height) return

        val body = if (night) 9 else 24
        val window = if (night) 20 else 62
        for (y in topY.toInt().coerceAtLeast(0)..bottomY.toInt().coerceAtMost(height - 1)) {
            for (x in (centre - halfWidth).toInt()..(centre + halfWidth).toInt()) {
                if (x !in 0 until width) continue
                val relativeY = (y - topY) / max(1.0, bottomY - topY)
                val value = when {
                    relativeY < 0.35 -> window
                    relativeY > 0.80 -> body
                    else -> body + 6
                }
                pixels[y * width + x] = value.toByte()
            }
        }
        // Two tail lights: useful visual anchor in the demo, not used by the detector.
        val lightY = (bottomY - (bottomY - topY) * 0.22).toInt()
        val lightRadius = max(1, (0.08 * focalPx / distance).toInt())
        for (side in listOf(-1, 1)) {
            val lx = (centre + side * halfWidth * 0.62).toInt()
            for (dy in -lightRadius..lightRadius) {
                for (dx in -lightRadius..lightRadius) {
                    val x = lx + dx
                    val y = lightY + dy
                    if (x in 0 until width && y in 0 until height) {
                        pixels[y * width + x] = (if (night) 190 else 120).toByte()
                    }
                }
            }
        }
    }

    private fun drawRain(pixels: ByteArray, seed: Int) {
        var state = seed * 1664525 + 1013904223
        repeat(70) {
            state = state * 1664525 + 1013904223
            val x0 = (state ushr 8) % width
            val y0 = ((state ushr 16) % (height - horizonY)) + horizonY
            val length = 6 + ((state ushr 5) % 10)
            for (i in 0 until length) {
                val x = x0 + i / 3
                val y = y0 + i
                if (x in 0 until width && y in 0 until height) {
                    val current = pixels[y * width + x].toInt() and 0xFF
                    pixels[y * width + x] = min(255, current + 24).toByte()
                }
            }
        }
    }

    private fun drawVignette(pixels: ByteArray) {
        for (y in 0 until height) {
            for (x in 0 until width) {
                val dx = (x - centreX) / width
                val dy = (y - height / 2.0) / height
                val factor = 1.0 - 0.22 * (dx * dx + dy * dy) * 4.0
                val value = (pixels[y * width + x].toInt() and 0xFF) * factor
                pixels[y * width + x] = value.toInt().coerceIn(0, 255).toByte()
            }
        }
    }

    private fun noise(x: Int, y: Int, seed: Int): Int {
        var h = x * 374761393 + y * 668265263 + seed * 1442695041
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return (h and 0xFF) % 9 - 4
    }

    private fun lerp(a: Int, b: Int, t: Double): Double = a + (b - a) * t
}
