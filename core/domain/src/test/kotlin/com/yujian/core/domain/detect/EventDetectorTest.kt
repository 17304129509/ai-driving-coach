package com.yujian.core.domain.detect

import com.yujian.core.domain.model.DrivingEvent
import com.yujian.core.domain.model.EventSeverity
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.LaneObservation
import com.yujian.core.domain.model.LeadVehicleObservation
import com.yujian.core.domain.model.VehicleSample
import com.yujian.core.domain.model.VisionSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EventDetectorTest {

    private fun sample(
        t: Long,
        speed: Double = 20.0,
        aLong: Double = 0.0,
        aLat: Double = 0.0,
        vertical: Double = 0.0,
        yawRate: Double = 0.0,
        gps: Boolean = true,
        forwardConfidence: Double = 0.9,
    ) = VehicleSample(
        timestampMillis = t,
        longitudinalAccel = aLong,
        lateralAccel = aLat,
        verticalAccel = vertical,
        yawRate = yawRate,
        speedMps = speed,
        distanceMeters = t / 1000.0 * speed,
        forwardAxisConfidence = forwardConfidence,
        gpsCorroborated = gps,
        attitudeAbsolute = true,
        verticalRms = kotlin.math.abs(vertical),
        isStationary = speed < 0.7,
    )

    @Test
    fun harshBrake_isDetectedWithDurationAndConfidence() {
        val detector = EventDetector()
        val events = mutableListOf<DrivingEvent>()
        var t = 0L
        var speed = 20.0
        repeat(200) { index ->
            t += 20
            val aLong = when {
                index in 50..89 -> -3.6
                else -> 0.0
            }
            speed = (speed + aLong * 0.02).coerceAtLeast(0.0)
            events += detector.onSample(sample(t, speed, aLong), null)
        }
        events += detector.flush()
        val brakes = events.filter { it.type == EventType.HARSH_BRAKE }
        assertEquals(1, brakes.size)
        val event = brakes.first()
        assertTrue(event.durationSeconds in 0.7..1.2)
        assertTrue(event.peakValue < -3.4)
        assertTrue("confidence=${event.confidence}", event.confidence > 0.6)
        assertTrue(event.severity == EventSeverity.MODERATE || event.severity == EventSeverity.SEVERE)
    }

    @Test
    fun shortPotholeSpike_isNotABrakeEvent() {
        val detector = EventDetector()
        val events = mutableListOf<DrivingEvent>()
        var t = 0L
        repeat(100) { index ->
            t += 20
            val aLong = if (index in 40..52) -4.2 else 0.0
            val vertical = if (index in 40..52) 8.0 else 0.0
            events += detector.onSample(sample(t, 20.0, aLong, vertical = vertical), null)
        }
        events += detector.flush()
        assertTrue(events.none { it.type == EventType.HARSH_BRAKE })
    }

    @Test
    fun bumpyRoad_lowersConfidenceComparedWithCleanBrake() {
        fun run(vertical: Double): DrivingEvent {
            val detector = EventDetector()
            val events = mutableListOf<DrivingEvent>()
            var t = 0L
            repeat(120) { index ->
                t += 20
                val aLong = if (index in 30..69) -3.8 else 0.0
                events += detector.onSample(sample(t, 18.0, aLong, vertical = vertical), null)
            }
            events += detector.flush()
            return events.first { it.type == EventType.HARSH_BRAKE }
        }
        val clean = run(0.4)
        val bumpy = run(8.0)
        assertTrue("bumpy=${bumpy.confidence} clean=${clean.confidence}", bumpy.confidence < clean.confidence)
    }

    @Test
    fun tailgating_isDetectedAndActiveWhileUnfolding() {
        val detector = EventDetector()
        val events = mutableListOf<DrivingEvent>()
        var t = 0L
        repeat(60) { index ->
            t += 100
            val risk = if (index in 10..45) 0.8 else 1.6
            val vision = VisionSample(
                timestampMillis = t,
                lane = null,
                lead = LeadVehicleObservation(
                    timestampMillis = t,
                    distanceMeters = risk * 15.0,
                    relativeSpeedMps = 0.0,
                    timeHeadwaySeconds = risk,
                    timeToCollisionSeconds = null,
                    laneOverlap = 0.9,
                    confidence = 0.8,
                ),
                frameQuality = 0.8,
            )
            events += detector.onSample(sample(t, speed = 15.0), vision)
            if (index == 30) {
                val active = detector.activeRisk()
                assertNotNull(active)
                assertEquals(EventType.TAILGATING, active!!.type)
            }
        }
        events += detector.flush()
        val tailgating = events.filter { it.type == EventType.TAILGATING }
        assertEquals(1, tailgating.size)
        assertTrue(tailgating.first().peakValue < 0.9)
        assertTrue(tailgating.first().confidence > 0.6)
    }

    @Test
    fun laneDeparture_isRecordedButCappedInConfidence() {
        val detector = EventDetector()
        val events = mutableListOf<DrivingEvent>()
        var t = 0L
        repeat(50) { index ->
            t += 100
            val offset = if (index in 10..35) 1.8 else 0.4
            val vision = VisionSample(
                timestampMillis = t,
                lane = LaneObservation(
                    timestampMillis = t,
                    connected = true,
                    offsetMeters = offset,
                    laneWidthMeters = 3.5,
                    headingErrorRad = 0.05,
                    curvaturePerMeter = 0.001,
                    confidence = 0.8,
                ),
                lead = null,
                frameQuality = 0.8,
            )
            events += detector.onSample(sample(t, 22.0), vision)
        }
        events += detector.flush()
        val lane = events.filter { it.type == EventType.LANE_DEPARTURE }
        assertEquals(1, lane.size)
        assertTrue(lane.first().peakValue > 1.5)
        assertTrue(lane.first().confidence <= 0.72)
    }

    @Test
    fun lowSpeedManeuvers_doNotProduceHarshEvents() {
        val detector = EventDetector()
        val events = mutableListOf<DrivingEvent>()
        var t = 0L
        repeat(100) { index ->
            t += 20
            val aLong = if (index in 20..60) -4.0 else 0.0
            events += detector.onSample(sample(t, 0.8, aLong), null)
        }
        events += detector.flush()
        assertTrue(events.none { it.type == EventType.HARSH_BRAKE })
        assertNull(detector.activeRisk())
    }
}
