package com.yujian.core.domain.detect

import com.yujian.core.domain.model.DrivingEvent
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.VehicleSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImuModelEventTest {

    private class FakeModel(
        private val voteEvery: Int = 1,
        private val confidence: Double = 0.9,
        private val fail: Boolean = false,
        private val voteOnlyAt: Int? = null,
        private val className: ImuModelClass = ImuModelClass.HARSH_BRAKE,
    ) : ImuEventModel {
        var fed = 0
        var resets = 0

        override fun onSample(sample: VehicleSample): ImuModelVote? {
            if (fail) error("model unavailable")
            fed++
            if (voteOnlyAt != null) {
                if (fed != voteOnlyAt) return null
            }
            if (voteEvery <= 0 || fed % voteEvery != 0) return null
            return ImuModelVote(
                className = className,
                confidence = confidence,
                timestampMillis = sample.timestampMillis,
                windowStartMillis = sample.timestampMillis - 1_500L,
                windowEndMillis = sample.timestampMillis,
                modelVersion = "test-imu-v1",
            )
        }

        override fun reset() {
            resets++
        }
    }

    private fun sample(
        t: Long,
        aLong: Double = -0.4,
        speed: Double = 20.0,
        vertical: Double = 0.2,
        yawRate: Double = 0.0,
    ) = VehicleSample(
        timestampMillis = t,
        longitudinalAccel = aLong,
        lateralAccel = 0.0,
        verticalAccel = vertical,
        yawRate = yawRate,
        speedMps = speed,
        distanceMeters = t / 1000.0 * speed,
        forwardAxisConfidence = 0.9,
        gpsCorroborated = true,
        attitudeAbsolute = true,
        verticalRms = kotlin.math.abs(vertical),
        isStationary = speed < 0.7,
    )

    @Test
    fun modelVote_addsBrakeEventWhenThresholdIsSilent() {
        val model = FakeModel()
        val detector = EventDetector(imuModel = model)
        val events = detector.onSample(sample(1_000L), null)
        assertEquals(1, events.size)
        assertEquals(EventType.HARSH_BRAKE, events.first().type)
        assertTrue(events.first().evidence.reasons.any { it.contains("IMU 模型") })
        assertTrue(events.first().evidence.reasons.any { it.contains("test-imu-v1") })
    }

    @Test
    fun repeatedVotesWithinDebounce_areMergedIntoOneEvent() {
        val detector = EventDetector(imuModel = FakeModel())
        val events = mutableListOf<DrivingEvent>()
        var t = 1_000L
        repeat(20) {
            events += detector.onSample(sample(t), null)
            t += 100L
        }
        assertEquals(1, events.count { it.type == EventType.HARSH_BRAKE })
    }

    @Test
    fun separateVotesAfterDebounce_areIndependentEvents() {
        val detector = EventDetector(imuModel = FakeModel())
        val events = mutableListOf<DrivingEvent>()
        events += detector.onSample(sample(1_000L), null)
        events += detector.onSample(sample(6_000L), null)
        events += detector.onSample(sample(11_000L), null)
        assertEquals(3, events.count { it.type == EventType.HARSH_BRAKE })
        assertEquals(3, events.map { it.id }.toSet().size)
    }

    @Test
    fun lowConfidenceVote_isIgnored() {
        val detector = EventDetector(imuModel = FakeModel(confidence = 0.6))
        val events = detector.onSample(sample(1_000L), null)
        assertTrue(events.isEmpty())
    }

    @Test
    fun modelFailure_neverBlocksThresholdDetection() {
        val detector = EventDetector(imuModel = FakeModel(fail = true))
        val events = mutableListOf<DrivingEvent>()
        var t = 0L
        var speed = 20.0
        repeat(200) { index ->
            t += 20
            val aLong = if (index in 50..89) -3.6 else 0.0
            speed = (speed + aLong * 0.02).coerceAtLeast(0.0)
            events += detector.onSample(sample(t, aLong, speed), null)
        }
        events += detector.flush()
        assertEquals(1, events.count { it.type == EventType.HARSH_BRAKE })
    }

    @Test
    fun thresholdAndModelVoteForSameBrake_produceOneEvent() {
        // The model votes exactly once, while the threshold brake is still unfolding.
        val detector = EventDetector(imuModel = FakeModel(voteOnlyAt = 60))
        val events = mutableListOf<DrivingEvent>()
        var t = 0L
        var speed = 20.0
        repeat(200) { index ->
            t += 20
            val aLong = if (index in 50..89) -3.6 else 0.0
            speed = (speed + aLong * 0.02).coerceAtLeast(0.0)
            events += detector.onSample(sample(t, aLong, speed), null)
        }
        events += detector.flush()
        assertEquals(1, events.count { it.type == EventType.HARSH_BRAKE })
    }

    @Test
    fun reset_forwardsToModel() {
        val model = FakeModel()
        val detector = EventDetector(imuModel = model)
        detector.onSample(sample(1_000L), null)
        detector.reset()
        assertEquals(1, model.resets)
    }

    @Test
    fun modelVote_addsCornerEventWhenThresholdIsSilent() {
        val detector = EventDetector(
            imuModel = FakeModel(className = ImuModelClass.HARSH_CORNER),
        )
        val events = detector.onSample(sample(1_000L, aLong = 0.0, speed = 20.0), null)
        assertEquals(1, events.count { it.type == EventType.HARSH_CORNER })
        assertTrue(events.first().evidence.reasons.any { it.contains("急转") })
    }

    @Test
    fun modelVote_addsAccelEventWhenThresholdIsSilent() {
        val detector = EventDetector(
            imuModel = FakeModel(className = ImuModelClass.HARSH_ACCEL),
        )
        val events = detector.onSample(sample(1_000L, aLong = 0.0, speed = 20.0), null)
        assertEquals(1, events.count { it.type == EventType.HARSH_ACCEL })
        assertTrue(events.first().evidence.reasons.any { it.contains("急加速") })
    }

    @Test
    fun modelIsCalledExactlyOncePerSample() {
        val model = FakeModel(voteEvery = 0)
        val detector = EventDetector(imuModel = model)
        repeat(10) { detector.onSample(sample(1_000L + it * 20L), null) }
        assertEquals(10, model.fed)
    }
}
