package com.yujian.core.data.settings

import com.yujian.core.domain.explain.AiFeatureFlags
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
    /** Master opt-in switch for all online AI copy generation (strictly OFF by default). */
    val aiMasterEnabled: Boolean = false,
    /** Independent authorization for online event-card explanation wording. */
    val aiEventExplainEnabled: Boolean = false,
    /** Independent authorization for online weekly report summary (max 1/week/driver). */
    val aiWeeklySummaryEnabled: Boolean = false,
    /** Self-hosted proxy base URL (e.g. https://your-proxy.example.com); API key never enters APK. */
    val aiProxyBaseUrl: String = "",
) {
    fun toAiFeatureFlags(): AiFeatureFlags = AiFeatureFlags(
        masterEnabled = aiMasterEnabled,
        eventExplanationEnabled = aiEventExplainEnabled,
        weeklyReportSummaryEnabled = aiWeeklySummaryEnabled,
    )
}
