package com.yujian.core.domain.vision

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class VisionPipelineTest {

    @Test
    fun laneDetector_recoversKnownLateralOffset() {
        val renderer = SyntheticRoadRenderer()
        val detector = LaneDetector()
        val failures = mutableListOf<String>()
        for (offset in listOf(-1.2, -0.8, -0.4, 0.0, 0.4, 0.8, 1.2)) {
            detector.reset()
            val image = renderer.render(
                SyntheticRoadRenderer.Scene(egoOffsetMeters = offset, seed = 11),
            )
            val observation = detector.detect(image, 1_000L + (offset * 100).toLong())
            if (observation.offsetMeters == null || abs(observation.offsetMeters - offset) > 0.3) {
                failures += "offset=$offset estimated=${observation.offsetMeters}"
            }
            if (observation.confidence < 0.35) {
                failures += "low confidence at offset=$offset: ${observation.confidence}"
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun laneDetector_worksAtNightAndWithRain() {
        val renderer = SyntheticRoadRenderer()
        val detector = LaneDetector()
        val observation = detector.detect(
            renderer.render(
                SyntheticRoadRenderer.Scene(
                    egoOffsetMeters = 0.3,
                    night = true,
                    rain = true,
                    seed = 7,
                ),
            ),
            2_000L,
        )
        assertTrue(observation.offsetMeters != null)
        assertTrue(abs(observation.offsetMeters!! - 0.3) < 0.45)
    }

    @Test
    fun laneDetector_keepsTrackingThroughDashedLineGapsAndCurvature() {
        val renderer = SyntheticRoadRenderer()
        val detector = LaneDetector()
        var timestamp = 3_000L
        for (i in 0 until 8) {
            val offset = 0.2 + i * 0.05
            val image = renderer.render(
                SyntheticRoadRenderer.Scene(
                    egoOffsetMeters = offset,
                    headingErrorRad = 0.01,
                    curvaturePerMeter = 0.0005,
                    seed = 21,
                ),
            )
            timestamp += 200
            val observation = detector.detect(image, timestamp)
            assertTrue("frame $i conf=${observation.confidence}", observation.confidence > 0.3)
            assertTrue("frame $i offset=${observation.offsetMeters}", observation.offsetMeters != null)
        }
    }
}
