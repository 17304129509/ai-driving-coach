package com.yujian.core.domain.explain

import com.yujian.core.domain.model.DrivingEvent
import com.yujian.core.domain.model.EventEvidence
import com.yujian.core.domain.model.EventSeverity
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.RoadScene
import com.yujian.core.domain.model.TripSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiCoachingServiceTest {

    private fun sampleEventContext(laneStable: Boolean? = null): ExplanationContext {
        val event = DrivingEvent(
            id = "evt-1",
            type = EventType.TAILGATING,
            startMillis = 10_000L,
            endMillis = 12_400L,
            durationSeconds = 2.4,
            peakValue = 0.68,
            severity = EventSeverity.MODERATE,
            confidence = 0.84,
            scene = RoadScene.HIGHWAY,
            speedMps = 21.33,
            evidence = EventEvidence(
                peakValue = 0.68,
                durationSeconds = 2.4,
                speedMps = 21.33,
                distanceMeters = 14.5,
                timeHeadwaySeconds = 0.68,
                timeToCollisionSeconds = 3.4,
            ),
        )
        return ExplanationContext(
            event = event,
            scene = RoadScene.HIGHWAY,
            timeLabel = "18:20",
            laneStable = laneStable,
            repeatedThisWeek = 2,
        )
    }

    private fun sampleReportPayload(
        driverKey: String = "drv-a",
        periodDays: Int = 7,
        correctionVersion: Int = 1,
    ) = WeeklyReportFactPayload(
        driverKey = driverKey,
        source = TripSource.REAL,
        periodDays = periodDays,
        periodEndDate = "2026-12-15",
        correctionVersion = correctionVersion,
        currentStats = PeriodStatsFact(
            tripCount = 5,
            distanceKm = 68.4,
            totalEvents = 4,
            relapseCount = 1,
            resolvedCount = 1,
        ),
        previousStats = PeriodStatsFact(
            tripCount = 4,
            distanceKm = 52.0,
            totalEvents = 6,
            relapseCount = 3,
            resolvedCount = 0,
        ),
        eventSamples = emptyList(),
        resolvedHabits = listOf("匝道并线跟车过近"),
        driverGoal = "高速看到前车尾灯先松油",
    )

    @Test
    fun masterOff_makesZeroRequestsAndHidesCachedWeeklyText() {
        var calls = 0
        val fakeProxy = object : AiProxyTransport {
            override fun requestEventExplanation(payload: EventExplanationFactPayload): ProxyEventResponse {
                calls++
                return ProxyEventResponse(
                    ok = true,
                    whatHappened = "18:20 高速以 76.8 km/h 行驶时，与前车约 14.5 米，车距 0.68 秒持续 2.4 秒。",
                    why = "高速跟车过近会压缩反应余量，这是本周第 2 次出现同类记录。",
                    whatYouDid = "当前证据不足，无法确认当时反应，仅作停车后复盘记录。",
                    nextAction = "看到前车尾灯先松油，保留 2 秒安全车距。",
                    modelVersion = "deepseek-chat",
                )
            }

            override fun requestWeeklyReportSummary(payload: WeeklyReportFactPayload): ProxyWeeklyReportResponse {
                calls++
                return ProxyWeeklyReportResponse(
                    ok = true,
                    summary = WeeklyReportSummary(
                        periodFacts = "近 7 天完成 5 次行程共 68.4 公里，记录 4 次事件，复发 1 次，已改正 1 项。",
                        comparisonToPrevious = "相比上期 6 次事件减少 2 次，复发次数同步回落。",
                        nextPeriodAction = "下期在高速看到前车尾灯先松油，保持 2 秒安全车距。",
                    ),
                    modelVersion = "deepseek-chat",
                )
            }
        }
        val service = AiCoachingService(transport = fakeProxy)

        // 1. Master OFF -> zero requests
        val offEvt = service.explainEvent(sampleEventContext(), "drv-a", TripSource.REAL, 1, AiFeatureFlags(masterEnabled = false))
        assertEquals(AiGenerationSource.LOCAL_TEMPLATE, offEvt.generationSource)
        assertEquals(AiFallbackReason.MASTER_DISABLED, offEvt.fallbackReason)
        val offRep = service.summarizeWeeklyReport(sampleReportPayload(), AiFeatureFlags(masterEnabled = false))
        assertEquals(AiGenerationSource.DISABLED_BY_USER, offRep.generationSource)
        assertNull(offRep.summary)
        assertEquals(0, calls)

        // 2. Enable -> populates cache
        val onFlags = AiFeatureFlags(masterEnabled = true, eventExplanationEnabled = true, weeklyReportSummaryEnabled = true)
        val onRep = service.summarizeWeeklyReport(sampleReportPayload(), onFlags)
        assertEquals(AiGenerationSource.ONLINE_DEEPSEEK, onRep.generationSource)
        assertNotNull(onRep.summary)
        assertEquals(1, calls)

        // 3. Turn weekly summary OFF -> MUST NOT display old cached text
        val offAgain = service.summarizeWeeklyReport(
            sampleReportPayload(),
            AiFeatureFlags(masterEnabled = true, eventExplanationEnabled = true, weeklyReportSummaryEnabled = false),
        )
        assertEquals(AiGenerationSource.DISABLED_BY_USER, offAgain.generationSource)
        assertNull(offAgain.summary)
        assertEquals(1, calls)
    }

    @Test
    fun fabricatedNumbersAndUnknownReaction_areRejectedAndFallBackToTemplate() {
        val hallucinatingProxy = object : AiProxyTransport {
            override fun requestEventExplanation(payload: EventExplanationFactPayload): ProxyEventResponse =
                ProxyEventResponse(
                    ok = true,
                    whatHappened = "18:20 高速以 188 km/h 行驶时，与前车约 14.5 米，车距 0.68 秒持续 2.4 秒。",
                    why = "高速跟车过近会压缩反应余量，这是本周第 2 次出现同类记录。",
                    whatYouDid = "当前证据不足，无法确认当时反应，仅作停车后复盘记录。",
                    nextAction = "看到前车尾灯先松油，保留 2 秒安全车距。",
                )

            override fun requestWeeklyReportSummary(payload: WeeklyReportFactPayload): ProxyWeeklyReportResponse =
                ProxyWeeklyReportResponse(
                    ok = true,
                    summary = WeeklyReportSummary(
                        periodFacts = "近 7 天完成 99 次行程，记录 77 次事件。",
                        comparisonToPrevious = "相比上期减少 42 次。",
                        nextPeriodAction = "提前松油。",
                    ),
                )
        }
        val service = AiCoachingService(transport = hallucinatingProxy)
        val onFlags = AiFeatureFlags(masterEnabled = true, eventExplanationEnabled = true, weeklyReportSummaryEnabled = true)

        val evtRes = service.explainEvent(sampleEventContext(), "drv-a", TripSource.REAL, 1, onFlags)
        assertEquals(AiGenerationSource.LOCAL_TEMPLATE, evtRes.generationSource)
        assertEquals(AiFallbackReason.FABRICATED_NUMBER, evtRes.fallbackReason)

        val repRes = service.summarizeWeeklyReport(sampleReportPayload(), onFlags)
        assertEquals(AiGenerationSource.LOCAL_TEMPLATE, repRes.generationSource)
        assertEquals(AiFallbackReason.FABRICATED_NUMBER, repRes.fallbackReason)
        assertNotNull(repRes.summary)
    }

    @Test
    fun weeklyQuotaAndPeriodChange_enforcedAndDriverIsolated() {
        var calls = 0
        val okProxy = object : AiProxyTransport {
            override fun requestEventExplanation(payload: EventExplanationFactPayload) = ProxyEventResponse(ok = false)
            override fun requestWeeklyReportSummary(payload: WeeklyReportFactPayload): ProxyWeeklyReportResponse {
                calls++
                return ProxyWeeklyReportResponse(
                    ok = true,
                    summary = WeeklyReportSummary(
                        periodFacts = "近 ${payload.periodDays} 天完成 5 次行程共 68.4 公里，记录 4 次事件，复发 1 次，已改正 1 项。",
                        comparisonToPrevious = "相比上期 6 次事件减少 2 次，复发次数同步回落。",
                        nextPeriodAction = "下期在高速看到前车尾灯先松油，保持 2 秒安全车距。",
                    ),
                )
            }
        }
        val service = AiCoachingService(transport = okProxy)
        val onFlags = AiFeatureFlags(masterEnabled = true, weeklyReportSummaryEnabled = true)

        // First call for drv-a (7d) succeeds
        val r1 = service.summarizeWeeklyReport(sampleReportPayload("drv-a", 7), onFlags)
        assertEquals(AiGenerationSource.ONLINE_DEEPSEEK, r1.generationSource)
        assertFalse(r1.cacheHit)
        assertEquals(1, calls)

        // Identical input hits 24h cache
        val r2 = service.summarizeWeeklyReport(sampleReportPayload("drv-a", 7), onFlags)
        assertEquals(AiGenerationSource.ONLINE_DEEPSEEK, r2.generationSource)
        assertTrue(r2.cacheHit)
        assertEquals(1, calls)

        // Period changed to 30d -> must NOT show old 7d cached text; hits weekly quota & falls back to local 30d template!
        val r3 = service.summarizeWeeklyReport(sampleReportPayload("drv-a", 30), onFlags)
        assertEquals(AiGenerationSource.LOCAL_TEMPLATE, r3.generationSource)
        assertEquals(AiFallbackReason.WEEKLY_QUOTA_EXHAUSTED, r3.fallbackReason)
        assertTrue(r3.summary!!.periodFacts.contains("近 30 天"))

        // Second driver drv-b is completely isolated and has its own weekly quota
        val r4 = service.summarizeWeeklyReport(sampleReportPayload("drv-b", 7), onFlags)
        assertEquals(AiGenerationSource.ONLINE_DEEPSEEK, r4.generationSource)
        assertFalse(r4.cacheHit)
        assertEquals(2, calls)
    }
}
