package com.yujian.core.domain.scene

import com.yujian.core.domain.model.CongestionLevel
import com.yujian.core.domain.model.ContextSource
import com.yujian.core.domain.model.NavigationContext
import com.yujian.core.domain.model.RoadClass
import com.yujian.core.domain.model.RoadScene
import com.yujian.core.domain.model.SceneFeatures
import com.yujian.core.domain.model.SceneSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneHmmTest {

    private fun features(
        t: Long,
        speed: Double,
        stop: Double,
        curvature: Double,
        heading: Double,
        elevation: Double = 0.0,
        lane: Double = 0.6,
        night: Boolean = false,
    ) = SceneFeatures(
        timestampMillis = t,
        speedMps = speed,
        medianSpeedMps = speed,
        speedStdMps = 1.0,
        stopRatio = stop,
        curvaturePerMeter = curvature,
        headingChangeDeg = heading,
        elevationRateMps = elevation,
        timeHeadwaySeconds = 1.5,
        laneConfidence = lane,
        isNight = night,
        windowSeconds = 5.0,
    )

    private fun decode(vararg blocks: Pair<RoadScene, List<SceneFeatures>>): List<SceneSnapshot> {
        val features = blocks.flatMap { it.second }
        return SceneHmm().decode(features)
    }

    @Test
    fun highway_isRecognisedFromSpeedAndLowCurvature() {
        val list = (0 until 8).map {
            features(it * 5000L, speed = 30.0, stop = 0.0, curvature = 0.001, heading = 5.0)
        }
        val decoded = SceneHmm().decode(list)
        assertTrue(decoded.drop(2).all { it.scene == RoadScene.HIGHWAY })
    }

    @Test
    fun ramp_isSeparatedFromHighwayBySustainedCurvature() {
        val highway = (0 until 5).map {
            features(it * 5000L, 28.0, 0.0, 0.001, 5.0)
        }
        val ramp = (5 until 11).map {
            features(it * 5000L, 17.0, 0.05, 0.014, 40.0, elevation = 0.03, lane = 0.8)
        }
        val exit = (11 until 16).map {
            features(it * 5000L, 27.0, 0.0, 0.001, 8.0)
        }
        val decoded = decode(RoadScene.HIGHWAY to highway, RoadScene.RAMP to ramp, RoadScene.HIGHWAY to exit)
        assertEquals(RoadScene.HIGHWAY, decoded[2].scene)
        assertEquals(RoadScene.RAMP, decoded[7].scene)
        assertEquals(RoadScene.HIGHWAY, decoded[14].scene)
    }

    @Test
    fun intersectionAndCongestion_areDistinguished() {
        val intersection = (0 until 8).map {
            features(it * 5000L, 5.0, 0.45, 0.02, 85.0)
        }
        val congestion = (8 until 16).map {
            features(it * 5000L, 4.0, 0.7, 0.002, 8.0)
        }
        val parking = (16 until 22).map {
            features(it * 5000L, 1.0, 0.95, 0.001, 2.0)
        }
        val decoded = decode(
            RoadScene.INTERSECTION to intersection,
            RoadScene.CONGESTION to congestion,
            RoadScene.PARKING to parking,
        )
        assertEquals(RoadScene.INTERSECTION, decoded[3].scene)
        assertEquals(RoadScene.CONGESTION, decoded[11].scene)
        assertEquals(RoadScene.PARKING, decoded[19].scene)
    }

    @Test
    fun nightFlag_isCarriedThrough() {
        val list = (0 until 5).map {
            features(it * 5000L, 12.0, 0.2, 0.004, 10.0, night = true)
        }
        val decoded = SceneHmm().decode(list)
        assertTrue(decoded.all { it.isNight })
    }

    @Test
    fun navigationContext_overridesInferenceAndRaisesConfidence() {
        val engine = SceneEngine()
        val list = (0 until 4).map {
            features(it * 5000L, 25.0, 0.0, 0.001, 5.0)
        }
        val navigation = listOf(
            NavigationContext(
                timestampMillis = 5000L,
                roadName = "延安高架",
                roadClass = RoadClass.RAMP,
                isRamp = true,
                speedLimitKph = 40,
                congestion = CongestionLevel.SLOW,
                source = ContextSource.BAIDU,
            ),
        )
        val decoded = engine.analyze(list, navigation)
        val middle = decoded[1]
        assertEquals(RoadScene.RAMP, middle.scene)
        assertEquals(40, middle.speedLimitKph)
        assertEquals(CongestionLevel.SLOW, middle.congestion)
        assertEquals(ContextSource.BAIDU, middle.source)
        assertTrue(middle.confidence >= 0.82)
    }

    @Test
    fun segments_mergeConsecutiveScenes() {
        val engine = SceneEngine()
        val snapshots = listOf(
            SceneSnapshot(1000L, RoadScene.URBAN, 0.8, false, reasons = emptyList()),
            SceneSnapshot(6000L, RoadScene.URBAN, 0.8, false, reasons = emptyList()),
            SceneSnapshot(11000L, RoadScene.RAMP, 0.8, false, reasons = emptyList()),
            SceneSnapshot(16000L, RoadScene.RAMP, 0.8, false, reasons = emptyList()),
        )
        val segments = engine.toSegments(snapshots, 0L, 21000L)
        assertEquals(2, segments.size)
        assertEquals(RoadScene.URBAN, segments[0].scene)
        assertEquals(RoadScene.RAMP, segments[1].scene)
        assertEquals(21000L, segments[1].endMillis)
    }

    @Test
    fun onlineAndOfflineModes_produceSeparateModesPosteriorsAndConfusionMatrix() {
        val hmm = SceneHmm()
        val highway = (0 until 5).map { features(it * 5000L, 28.0, 0.0, 0.001, 5.0) }
        val congestion = (5 until 10).map { features(it * 5000L, 4.0, 0.7, 0.002, 8.0) }
        val allFeatures = highway + congestion
        val gt = List(5) { RoadScene.HIGHWAY } + List(5) { RoadScene.CONGESTION }

        val online = allFeatures.map { hmm.update(it) }
        assertTrue(online.all { it.inferenceMode == com.yujian.core.domain.model.SceneInferenceMode.ONLINE_FORWARD })
        assertTrue(online.all { it.posteriorDistribution.size == 6 })
        assertTrue(online.all { kotlin.math.abs(it.posteriorDistribution.values.sum() - 1.0) < 1e-4 })

        val offline = SceneHmm().decode(allFeatures)
        assertTrue(offline.all { it.inferenceMode == com.yujian.core.domain.model.SceneInferenceMode.OFFLINE_VITERBI })
        val summary = hmm.evaluateConfusion(gt, offline)
        assertEquals(10, summary.totalWindows)
        assertTrue("offline accuracy=${summary.accuracy}", summary.accuracy >= 0.8)
        assertTrue(summary.confusionMatrix.containsKey(RoadScene.HIGHWAY))
    }
}
