package com.yujian.drive.ai

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yujian.core.data.settings.AppSettings
import com.yujian.core.domain.explain.AiCoachingService
import com.yujian.core.domain.explain.AiFallbackReason
import com.yujian.core.domain.explain.AiFeatureFlags
import com.yujian.core.domain.explain.AiGenerationSource
import com.yujian.core.domain.explain.DesensitizedEventSample
import com.yujian.core.domain.explain.ExplanationContext
import com.yujian.core.domain.explain.PeriodStatsFact
import com.yujian.core.domain.explain.WeeklyReportFactPayload
import com.yujian.core.domain.model.DrivingEvent
import com.yujian.core.domain.model.EventEvidence
import com.yujian.core.domain.model.EventSeverity
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.RoadScene
import com.yujian.core.domain.model.TripSource
import com.yujian.drive.ui.components.AiAuthorizationSection
import com.yujian.drive.ui.components.AiCapabilitiesDetailContent
import com.yujian.drive.ui.components.EventEvidenceBar
import com.yujian.drive.ui.theme.YujianTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AiProxyAndUiEmulatorTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun proxyEndToEnd_onEmulatorWithCacheFaultsQuotaAndMasterOff() {
        var injectedFault: String? = null
        val client = HttpAiProxyClient(
            baseUrlProvider = { "http://127.0.0.1:8787" },
            faultHeaderProvider = { injectedFault },
        )
        val service = AiCoachingService(transport = client)
        val driverKey = "emu-driver-${UUID.randomUUID().toString().take(8)}"

        val event = sampleEvent()
        val ctx = ExplanationContext(
            event = event,
            scene = RoadScene.HIGHWAY,
            timeLabel = "08:30",
            repeatedThisWeek = 2,
        )

        // 1. Master OFF -> zero network call, local template for event, null for report
        val offEvent = service.explainEvent(ctx, driverKey, TripSource.REAL, 0, AiFeatureFlags())
        assertEquals(AiGenerationSource.LOCAL_TEMPLATE, offEvent.generationSource)
        assertEquals(AiFallbackReason.MASTER_DISABLED, offEvent.fallbackReason)

        // 2. Master ON + Event ON -> real HTTP roundtrip to local proxy/server.py via adb reverse
        val onFlags = AiFeatureFlags(masterEnabled = true, eventExplanationEnabled = true, weeklyReportSummaryEnabled = true)
        val online1 = service.explainEvent(ctx, driverKey, TripSource.REAL, 0, onFlags)
        assertEquals("Expected ONLINE_DEEPSEEK, fallback=${online1.fallbackReason}", AiGenerationSource.ONLINE_DEEPSEEK, online1.generationSource)
        assertFalse(online1.cacheHit)
        val totalLen = (
            online1.explanation.whatHappened +
                online1.explanation.why +
                online1.explanation.whatYouDid +
                online1.explanation.nextAction
            ).replace(Regex("\\s+"), "").length
        assertTrue("Event explanation must be 80..120 chars, got $totalLen", totalLen in 80..120)

        // 3. Second identical call -> cache hit
        val online2 = service.explainEvent(ctx, driverKey, TripSource.REAL, 0, onFlags)
        assertEquals(AiGenerationSource.ONLINE_DEEPSEEK, online2.generationSource)
        assertTrue(online2.cacheHit)

        // 4. Controlled fault injections -> safe fallback to LOCAL_TEMPLATE
        for ((fault, expectedReason) in listOf(
            "timeout" to AiFallbackReason.TIMEOUT_2S,
            "fabricated_number" to AiFallbackReason.FABRICATED_NUMBER,
            "unknown_reaction" to AiFallbackReason.UNCONFIRMED_REACTION,
        )) {
            injectedFault = fault
            val res = service.explainEvent(ctx, driverKey, TripSource.REAL, correctionVersion = fault.hashCode() and 0xFF, flags = onFlags)
            assertEquals("Fault $fault must fall back to LOCAL_TEMPLATE", AiGenerationSource.LOCAL_TEMPLATE, res.generationSource)
            assertEquals(expectedReason, res.fallbackReason)
        }
        injectedFault = null

        // 5. Weekly report: 1st call succeeds, 2nd distinct period exhausts weekly quota
        val reportPayload1 = sampleWeeklyPayload(driverKey, periodDays = 7)
        val reportRes1 = service.summarizeWeeklyReport(reportPayload1, onFlags)
        assertEquals("Expected ONLINE_DEEPSEEK report, fallback=${reportRes1.fallbackReason}", AiGenerationSource.ONLINE_DEEPSEEK, reportRes1.generationSource)
        assertNotNull(reportRes1.summary)
        assertTrue(reportRes1.summary!!.combinedVisibleLength() <= 150)

        val reportPayload2 = sampleWeeklyPayload(driverKey, periodDays = 14)
        val reportRes2 = service.summarizeWeeklyReport(reportPayload2, onFlags)
        assertEquals(AiGenerationSource.LOCAL_TEMPLATE, reportRes2.generationSource)
        assertEquals(AiFallbackReason.WEEKLY_QUOTA_EXHAUSTED, reportRes2.fallbackReason)

        // 6. Turning master OFF hides cached weekly report text completely
        val reportAfterOff = service.summarizeWeeklyReport(reportPayload1, AiFeatureFlags(masterEnabled = false))
        assertEquals(AiGenerationSource.DISABLED_BY_USER, reportAfterOff.generationSource)
        assertNull(reportAfterOff.summary)
    }

    @Test
    fun settingsAiAuthorizationAndCapabilitiesSheet_renderAndToggleOnEmulator() {
        var settings by mutableStateOf(AppSettings())
        var showDetails by mutableStateOf(false)

        composeRule.setContent {
            YujianTheme {
                if (!showDetails) {
                    AiAuthorizationSection(
                        settings = settings,
                        onMasterChange = { enabled ->
                            settings = if (enabled) {
                                settings.copy(aiMasterEnabled = true)
                            } else {
                                settings.copy(aiMasterEnabled = false, aiEventExplainEnabled = false, aiWeeklySummaryEnabled = false)
                            }
                        },
                        onEventExplainChange = { settings = settings.copy(aiEventExplainEnabled = it) },
                        onWeeklySummaryChange = { settings = settings.copy(aiWeeklySummaryEnabled = it) },
                        onOpenDetails = { showDetails = true },
                    )
                } else {
                    AiCapabilitiesDetailContent(
                        settings = settings,
                        onClose = { showDetails = false },
                    )
                }
            }
        }

        // Default OFF state
        composeRule.onNodeWithText("AI 能力与生成授权").assertIsDisplayed()
        composeRule.onNodeWithText("已关闭：零网络请求，完全离线运行").assertIsDisplayed()

        // Open full capability disclosure sheet
        composeRule.onNodeWithText("查看 AI 能力说明、模型版本与数据去向 →").performClick()
        composeRule.onNodeWithText("AI 能力与隐私边界说明").assertIsDisplayed()
        composeRule.onNodeWithText("1. 车辆与车道视觉识别（端侧 LiteRT）").assertIsDisplayed()
        composeRule.onNodeWithText("5. AI 文案整理（DeepSeek 自建代理，可选）").assertIsDisplayed()
    }

    @Test
    fun eventEvidenceBar_displaysBasisAndExpandsDetailsOnEmulator() {
        var openedCapabilities = false
        composeRule.setContent {
            YujianTheme {
                EventEvidenceBar(
                    event = sampleEvent(),
                    tripSource = TripSource.REAL,
                    prompt = null,
                    explanationSource = AiGenerationSource.LOCAL_TEMPLATE,
                    onOpenAiCapabilities = { openedCapabilities = true },
                )
            }
        }

        composeRule.onNodeWithText("判定依据与模型版本").assertIsDisplayed()
        composeRule.onNodeWithText("依据：相机视觉 + GPS 车速（真实采集）").assertIsDisplayed()

        // Tap to expand detailed breakdown
        composeRule.onNodeWithText("判定依据与模型版本").performClick()
        composeRule.onNodeWithText("数据来源").assertIsDisplayed()
        composeRule.onNodeWithText("目标框 / 视觉得分").assertIsDisplayed()
        composeRule.onNodeWithText("解释文案来源").assertIsDisplayed()

        // Tap capability disclosure link
        composeRule.onNodeWithText("查看完整 AI 能力与隐私边界说明 →").performClick()
        assertTrue(openedCapabilities)
    }

    private fun sampleEvent(): DrivingEvent = DrivingEvent(
        id = "evt-emu-1",
        type = EventType.TAILGATING,
        severity = EventSeverity.SEVERE,
        startMillis = 1_700_000_000_000L,
        endMillis = 1_700_000_004_000L,
        durationSeconds = 4.0,
        peakValue = 0.85,
        speedMps = 22.2,
        scene = RoadScene.HIGHWAY,
        confidence = 0.86,
        evidence = EventEvidence(
            peakValue = 0.85,
            durationSeconds = 4.0,
            speedMps = 22.2,
            timeHeadwaySeconds = 0.85,
            timeToCollisionSeconds = 2.6,
            distanceMeters = 18.8,
            reasons = listOf("单目融合估距 18.8m", "持续 4.0 秒低于 1.0 秒阈值"),
        ),
    )

    private fun sampleWeeklyPayload(driverKey: String, periodDays: Int): WeeklyReportFactPayload =
        WeeklyReportFactPayload(
            driverKey = driverKey,
            source = TripSource.REAL,
            periodDays = periodDays,
            periodEndDate = "2026-12-15",
            correctionVersion = 0,
            currentStats = PeriodStatsFact(
                tripCount = 5,
                distanceKm = 68.4,
                totalEvents = 4,
                relapseCount = 1,
                resolvedCount = 1,
                eventCountsByType = mapOf(EventType.TAILGATING to 3, EventType.HARSH_BRAKE to 1),
                sceneCounts = mapOf(RoadScene.HIGHWAY to 3, RoadScene.URBAN to 1),
            ),
            previousStats = PeriodStatsFact(
                tripCount = 4,
                distanceKm = 52.0,
                totalEvents = 7,
                relapseCount = 3,
                resolvedCount = 0,
            ),
            eventSamples = listOf(
                DesensitizedEventSample(
                    eventType = EventType.TAILGATING,
                    scene = RoadScene.HIGHWAY,
                    timeLabel = "08:30",
                    speedKph = 80.0,
                    timeHeadwaySeconds = 0.85,
                    durationSeconds = 4.0,
                ),
            ),
            resolvedHabits = listOf("高速跟车偏近"),
            driverGoal = "稳住 2 秒车距",
        )
}
