package com.yujian.core.domain.vision

import com.yujian.core.domain.model.VisionConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class LeadVehicleTrackerTest {

    private val config = VisionConfig()
    private val focal = LeadVehicleGeometry.focalLengthPx(320, config.cameraHorizontalFovDegrees)
    private val horizon = 180 * config.horizonRatio

    private fun boxAt(distance: Double, label: String = "car", confidence: Double = 0.9): ObjectDetection {
        val bottom = horizon + focal * config.cameraHeightMeters / distance
        val height = focal * 1.52 / distance
        val width = 1.8 * focal / distance
        return ObjectDetection(
            label = label,
            confidence = confidence,
            left = 160 - width / 2,
            top = bottom - height,
            right = 160 + width / 2,
            bottom = bottom,
        )
    }

    @Test
    fun groundPlaneDistance_isCorrectAtKnownRows() {
        val distance = LeadVehicleGeometry.distanceFromGround(
            bottomY = 150.0,
            imageHeight = 180,
            focalPx = focal,
            cameraHeightMeters = 1.35,
            horizonRatio = 0.335,
        )
        assertNotNull(distance)
        assertEquals(1.35 * focal / (150.0 - horizon), distance!!, 0.05)
    }

    @Test
    fun fusedDistance_isCloseToGroundTruth() {
        val detection = boxAt(20.0)
        val estimate = LeadVehicleGeometry.estimateDistance(detection, 180, focal, config)
        assertNotNull(estimate)
        assertTrue("distance=${estimate!!.first}", abs(estimate.first - 20.0) < 2.5)
        assertTrue(estimate.second > 0.5)
    }

    @Test
    fun tracker_smoothsDistanceAndProducesHeadway() {
        val tracker = LeadVehicleTracker(config)
        var last = 0.0
        var lastHeadway: Double? = null
        for (index in 0 until 12) {
            val distance = 20.0 - index * 0.15
            val observation = tracker.update(
                timestampMillis = 1_000L + index * 100L,
                detections = listOf(boxAt(distance)),
                lane = null,
                speedMps = 15.0,
                imageWidth = 320,
                imageHeight = 180,
            )
            assertNotNull(observation)
            last = observation!!.distanceMeters!!
            lastHeadway = observation.timeHeadwaySeconds
            if (index > 4) {
                assertTrue("distance $last vs $distance", abs(last - distance) < 3.0)
                assertTrue(observation.timeHeadwaySeconds != null)
            }
        }
        assertEquals(last / 15.0, lastHeadway!!, 0.15)
    }

    @Test
    fun tracker_estimatesClosingSpeedAndTtc() {
        val tracker = LeadVehicleTracker(config)
        var ttcSeen = false
        for (index in 0 until 8) {
            val distance = 30.0 - index * 2.0
            val observation = tracker.update(
                timestampMillis = 5_000L + index * 500L,
                detections = listOf(boxAt(distance)),
                lane = null,
                speedMps = 20.0,
                imageWidth = 320,
                imageHeight = 180,
            )
            if (observation?.relativeSpeedMps != null && observation.relativeSpeedMps < -0.2 &&
                observation.distanceMeters != null
            ) {
                val approximateTtc = observation.distanceMeters!! / -observation.relativeSpeedMps
                if (approximateTtc < 30.0) {
                    assertNotNull(observation.timeToCollisionSeconds)
                    ttcSeen = true
                }
            }
        }
        assertTrue("closing speed should be detected", ttcSeen)
    }

    @Test
    fun tracker_dropsStaleTrack() {
        val tracker = LeadVehicleTracker(config)
        val observation = tracker.update(1_000L, listOf(boxAt(20.0)), null, 12.0, 320, 180)
        assertNotNull(observation)
        val stale = tracker.update(4_000L, emptyList(), null, 12.0, 320, 180)
        assertNull(stale)
    }

    @Test
    fun nonVehicleDetections_areIgnored() {
        val tracker = LeadVehicleTracker(config)
        val observation = tracker.update(
            1_000L,
            listOf(boxAt(20.0, label = "person")),
            null,
            12.0,
            320,
            180,
        )
        assertNull(observation)
    }

    @Test
    fun tracker_recordsTrackIdTargetSwitchAndEvidenceBreakdown() {
        val tracker = LeadVehicleTracker(config)
        val first = tracker.update(
            timestampMillis = 1_000L,
            detections = listOf(boxAt(25.0, label = "van", confidence = 0.88)),
            lane = null,
            speedMps = 18.0,
            imageWidth = 320,
            imageHeight = 180,
            modelVersion = "yolo26n-road8-int8-v1",
        )
        assertNotNull(first)
        assertEquals(1L, first!!.trackId)
        assertEquals("van", first.detectorLabel)
        assertEquals(0.88, first.detectorScore!!, 1e-4)
        assertNotNull(first.distanceErrorMeters)
        assertTrue(first.distanceErrorMeters!! >= 1.2)
        assertEquals("yolo26n-road8-int8-v1", first.modelVersion)
        assertNotNull(first.sameLaneBasis)
        assertNotNull(first.calibrationCondition)

        val continued = tracker.update(
            timestampMillis = 1_400L,
            detections = listOf(boxAt(24.5, label = "van", confidence = 0.90)),
            lane = null,
            speedMps = 18.0,
            imageWidth = 320,
            imageHeight = 180,
            modelVersion = "yolo26n-road8-int8-v1",
        )
        assertNotNull(continued)
        assertEquals(1L, continued!!.trackId)
        assertTrue(!continued.targetSwitched)
        assertEquals(400L, continued.validDurationMillis)

        // Sudden cut-in at 10 m triggers a target switch and new trackId
        val cutIn = tracker.update(
            timestampMillis = 1_800L,
            detections = listOf(boxAt(10.0, label = "car", confidence = 0.92)),
            lane = null,
            speedMps = 18.0,
            imageWidth = 320,
            imageHeight = 180,
            modelVersion = "yolo26n-road8-int8-v1",
        )
        assertNotNull(cutIn)
        assertEquals(2L, cutIn!!.trackId)
        assertTrue(cutIn.targetSwitched)
        assertEquals(0L, cutIn.validDurationMillis)
    }
}
