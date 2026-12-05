package com.yujian.core.domain.profile

import com.yujian.core.domain.model.AnalyzedTrip
import com.yujian.core.domain.model.DataQuality
import com.yujian.core.domain.model.DrivingEvent
import com.yujian.core.domain.model.EventEvidence
import com.yujian.core.domain.model.EventSeverity
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.FeedbackVerdict
import com.yujian.core.domain.model.HabitType
import com.yujian.core.domain.model.PromptAction
import com.yujian.core.domain.model.PromptChannel
import com.yujian.core.domain.model.PromptRecord
import com.yujian.core.domain.model.RoadScene
import com.yujian.core.domain.model.SceneSegment
import com.yujian.core.domain.model.TelemetryPoint
import com.yujian.core.domain.model.TimingLevel
import com.yujian.core.domain.model.TrendDirection
import com.yujian.core.domain.model.TripSource
import com.yujian.core.domain.model.VisionSummary
import com.yujian.core.domain.model.WeeklyReport
import com.yujian.core.domain.report.WeeklyReportGenerator
import com.yujian.core.domain.report.WeeklyReportInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class HabitAndReportTest {

    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = LocalDate.of(2026, 12, 5).atTime(10, 0).atZone(zone).toInstant().toEpochMilli()

    private fun makeTrip(
        id: String,
        startLocal: java.time.LocalDateTime,
        km: Double,
        tailgatingCount: Int,
        brakeCount: Int = 0,
        withGoodFollowing: Boolean = false,
    ): AnalyzedTrip {
        val start = startLocal.atZone(zone).toInstant().toEpochMilli()
        val durationSeconds = 40 * 60.0
        val events = buildList {
            repeat(tailgatingCount) { index ->
                val eventStart = start + index * 60_000L
                add(
                    DrivingEvent(
                        id = "$id-tail-$index",
                        type = EventType.TAILGATING,
                        startMillis = eventStart,
                        endMillis = eventStart + 5_000L,
                        durationSeconds = 5.0,
                        peakValue = 0.75,
                        severity = EventSeverity.MODERATE,
                        confidence = 0.82,
                        scene = RoadScene.RAMP,
                        speedMps = 10.0,
                        evidence = EventEvidence(
                            peakValue = 0.75,
                            durationSeconds = 5.0,
                            speedMps = 10.0,
                            distanceMeters = 7.5,
                            timeHeadwaySeconds = 0.75,
                            reasons = listOf("最小车距 0.75 秒"),
                        ),
                    ),
                )
            }
            repeat(brakeCount) { index ->
                val eventStart = start + (index + 5) * 60_000L
                add(
                    DrivingEvent(
                        id = "$id-brake-$index",
                        type = EventType.HARSH_BRAKE,
                        startMillis = eventStart,
                        endMillis = eventStart + 800L,
                        durationSeconds = 0.8,
                        peakValue = -3.8,
                        severity = EventSeverity.MODERATE,
                        confidence = 0.8,
                        scene = RoadScene.URBAN,
                        speedMps = 12.0,
                        evidence = EventEvidence(
                            peakValue = -3.8,
                            durationSeconds = 0.8,
                            speedMps = 12.0,
                            reasons = listOf("纵向减速度峰值 -3.8"),
                        ),
                    ),
                )
            }
        }
        val telemetry = (0 until 2400).map { second ->
            TelemetryPoint(
                timestampMillis = start + second * 1000L,
                elapsedSeconds = second.toDouble(),
                speedMps = 10.0,
                longitudinalAccel = 0.0,
                lateralAccel = 0.0,
                timeHeadwaySeconds = if (withGoodFollowing) 1.8 else 0.9,
                leadDistanceMeters = if (withGoodFollowing) 18.0 else 9.0,
                laneOffsetMeters = 0.1,
                scene = RoadScene.RAMP,
            )
        }
        return AnalyzedTrip(
            id = id,
            startedAtMillis = start,
            endedAtMillis = start + (durationSeconds * 1000).toLong(),
            source = TripSource.REAL,
            distanceMeters = km * 1000.0,
            durationSeconds = durationSeconds,
            avgSpeedMps = km * 1000.0 / durationSeconds,
            maxSpeedMps = 16.0,
            events = events,
            telemetry = telemetry,
            route = emptyList(),
            sceneSegments = listOf(
                SceneSegment(start, start + (durationSeconds * 1000).toLong(), RoadScene.RAMP, 0.85, false),
            ),
            visionSummary = VisionSummary(
                laneFrameRatio = 0.85,
                leadFrameRatio = 0.90,
                medianTimeHeadwaySeconds = 1.6,
                p10TimeHeadwaySeconds = 0.8,
                minTimeHeadwaySeconds = 0.7,
                secondsBelowOneSecond = 60.0,
                secondsBelowSevenTenths = 10.0,
                maxLaneOffsetMeters = 0.5,
                meanLaneConfidence = 0.8,
                framesAnalyzed = 1200,
            ),
            dataQuality = DataQuality(
                imuAvailable = true,
                gpsAvailable = true,
                cameraAvailable = true,
                attitudeAvailable = true,
                gpsCoverage = 0.95,
                cameraCoverage = 0.9,
                score = 0.88,
                degradations = emptyList(),
            ),
        )
    }

    private fun promptRecord(id: String, tripId: String, action: PromptAction): PromptRecord =
        PromptRecord(
            id = id,
            tripId = tripId,
            eventId = null,
            eventType = EventType.TAILGATING,
            level = TimingLevel.L0,
            action = action,
            channel = PromptChannel.CARD,
            message = "测试",
            decidedAtMillis = now,
            reason = "test",
        )

    @Test
    fun portfolio_findsFocusAndImprovingTrend() {
        val today = LocalDate.of(2026, 12, 5)
        val trips = listOf(
            makeTrip("w3", today.minusDays(21).atTime(18, 0), 30.0, 10),
            makeTrip("w2", today.minusDays(14).atTime(18, 0), 30.0, 8),
            makeTrip("w1", today.minusDays(7).atTime(18, 0), 30.0, 5),
            makeTrip("w0", today.atTime(18, 0), 30.0, 3),
        )
        val portfolio = HabitProfiler(zoneId = zone).build(
            HabitBuildInput(trips = trips, nowMillis = now),
        )
        assertTrue(portfolio.tripCount == 4)
        assertEquals(HabitType.TAILGATING, portfolio.focus?.type)
        val habit = portfolio.habit(HabitType.TAILGATING)!!
        assertTrue(habit.strength > 40.0)
        assertTrue(habit.confidence > 0.6)
        assertEquals(TrendDirection.IMPROVING, habit.trend.direction)
        assertTrue(habit.triggers.isNotEmpty())
        assertNotNull(portfolio.focus!!.targetText)
        assertTrue(portfolio.focus!!.targetRatePer100Km < portfolio.focus!!.baselineRatePer100Km)
    }

    @Test
    fun singleShortTrip_hasLowConfidenceAndNoFocus() {
        val trip = makeTrip("only", LocalDate.of(2026, 12, 5).atTime(18, 0), 2.0, 1)
        val portfolio = HabitProfiler(zoneId = zone).build(
            HabitBuildInput(trips = listOf(trip), nowMillis = now),
        )
        val habit = portfolio.habit(HabitType.TAILGATING)
        assertNotNull(habit)
        assertTrue(habit!!.confidence < 0.3)
        assertTrue(portfolio.focus == null)
        assertTrue(habit.oneLiner.contains("样本"))
    }

    @Test
    fun weeklyReport_hasOneHabitOneWinAndNextPlan() {
        val thisWeekStart = LocalDate.of(2026, 11, 30)
        val weekTrips = listOf(
            makeTrip("mon", thisWeekStart.atTime(18, 0), 30.0, 3, withGoodFollowing = true),
            makeTrip("wed", thisWeekStart.plusDays(2).atTime(18, 0), 30.0, 2, withGoodFollowing = true),
            makeTrip("fri", thisWeekStart.plusDays(4).atTime(18, 0), 30.0, 1, withGoodFollowing = true),
        )
        val previousTrips = listOf(
            makeTrip("prev1", thisWeekStart.minusDays(7).atTime(18, 0), 30.0, 6),
            makeTrip("prev2", thisWeekStart.minusDays(4).atTime(18, 0), 30.0, 5),
        )
        val portfolio = HabitProfiler(zoneId = zone).build(
            HabitBuildInput(trips = weekTrips + previousTrips, nowMillis = now),
        )
        val prompts = listOf(
            promptRecord("p1", "mon", PromptAction.DEFER),
            promptRecord("p2", "wed", PromptAction.SILENT),
        )
        val generator = WeeklyReportGenerator(zone)
        val weekStart = generator.weekStartEpochDay(now)
        val report: WeeklyReport = generator.generate(
            WeeklyReportInput(
                weekStartEpochDay = weekStart,
                nowMillis = now,
                trips = weekTrips,
                previousTrips = previousTrips,
                portfolio = portfolio,
                prompts = prompts,
            ),
        )
        assertEquals(3, report.tripCount)
        assertEquals(2, report.quietPromptCount)
        assertTrue(report.headline.isNotBlank())
        assertTrue(report.summary.contains("公里"))
        assertTrue(report.win.detail.isNotBlank())
        assertTrue(report.nextPlan.ifThen.contains("如果"))
        assertTrue(report.shareText.contains("驭见"))
        assertTrue(report.trend.direction == TrendDirection.IMPROVING || report.trend.direction == TrendDirection.STABLE)
    }

    @Test
    fun emptyWeek_isBaselineAndStillFriendly() {
        val generator = WeeklyReportGenerator(zone)
        val report = generator.generate(
            WeeklyReportInput(
                weekStartEpochDay = generator.weekStartEpochDay(now),
                nowMillis = now,
                trips = emptyList(),
                previousTrips = emptyList(),
                portfolio = com.yujian.core.domain.model.HabitPortfolio.EMPTY,
            ),
        )
        assertTrue(report.isBaseline)
        assertTrue(report.headline.contains("基线"))
        assertTrue(report.summary.contains("还没有行程"))
        assertTrue(report.metrics.isNotEmpty())
    }
}
