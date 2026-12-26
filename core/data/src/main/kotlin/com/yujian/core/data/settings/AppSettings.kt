package com.yujian.core.data.settings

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
    val activeDriverId: String = DriverProfile.DEFAULT_ID,
    val reportPeriodDays: Int = 7,
    val aiSummaryEnabled: Boolean = false,
    val aiExplanationEnabled: Boolean = false,
)
