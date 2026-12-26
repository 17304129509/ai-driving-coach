package com.yujian.core.data.settings

import com.yujian.core.domain.explain.AiFeatureFlags
import com.yujian.core.domain.model.DriverProfile
import com.yujian.core.domain.model.QuietMode

data class AppSettings(
    val quietMode: QuietMode = QuietMode.BALANCED,
    val voiceEnabled: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val videoEnabled: Boolean = false,
    val economyMode: Boolean = false,
    val consentGiven: Boolean = false,
    val onboardingDone: Boolean = false,
    val showDemoData: Boolean = true,
    val demoSeeded: Boolean = false,
    val baiduEnabled: Boolean = true,
    /**
     * Record page orientation: false keeps the landscape-first lock (can flip 180°),
     * true follows the system rotation. Landscape stays the default on purpose.
     */
    val recordFollowSystemRotation: Boolean = false,
    /** Opt-in local raw-capture export for M17 training data; never uploaded. */
    val rawCaptureEnabled: Boolean = false,
    /** Master opt-in switch for all online AI copy generation (strictly OFF by default). */
    val aiMasterEnabled: Boolean = false,
    /** Independent authorization for online event-card explanation wording. */
    val aiEventExplainEnabled: Boolean = false,
    /** Independent authorization for online weekly report summary (max 1/week/driver). */
    val aiWeeklySummaryEnabled: Boolean = false,
    /** Self-hosted proxy base URL (e.g. https://your-proxy.example.com); API key never enters APK. */
    val aiProxyBaseUrl: String = "",
    /** Preferred on-device vehicle detector backend: YOLO11N (default), YOLO26N, or EFFICIENTDET_LITE0. */
    val vehicleBackend: String = "YOLO11N",
    /** Recording video bitrate/resolution profile: COMPACT (480p 800kbps), BALANCED (720p 1.8Mbps), HIGH (720p 3.5Mbps). */
    val videoQualityProfile: String = "BALANCED",
    /** Automatically run background HEVC event-tiered archival after a trip with video finishes. */
    val autoArchiveVideo: Boolean = true,
    val activeDriverId: String = DriverProfile.DEFAULT_ID,
    val reportPeriodDays: Int = 7,
) {
    fun toAiFeatureFlags(): AiFeatureFlags = AiFeatureFlags(
        masterEnabled = aiMasterEnabled,
        eventExplanationEnabled = aiEventExplainEnabled,
        weeklyReportSummaryEnabled = aiWeeklySummaryEnabled,
    )
}
