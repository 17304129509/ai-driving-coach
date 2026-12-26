package com.yujian.drive.data

import android.content.Context
import com.yujian.core.data.db.YujianDatabase
import com.yujian.core.data.repository.DriverRepository
import com.yujian.core.data.repository.HabitRepository
import com.yujian.core.data.repository.ReportRepository
import com.yujian.core.data.repository.TripRepository
import com.yujian.core.data.settings.SettingsRepository
import com.yujian.core.domain.explain.AiCoachingService
import com.yujian.drive.ai.HttpAiProxyClient
import com.yujian.drive.audio.VoiceCoach
import com.yujian.drive.camera.VideoArchiveManager
import com.yujian.drive.demo.DemoRunner
import com.yujian.drive.demo.DemoSeeder
import com.yujian.drive.feedback.Haptics
import com.yujian.drive.session.TripCoordinator
import com.yujian.drive.session.TripSessionStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

class AppContainer(private val context: Context) {

    val database: YujianDatabase by lazy { YujianDatabase.build(context) }

    val tripRepository: TripRepository by lazy { TripRepository(database.tripDao()) }

    val habitRepository: HabitRepository by lazy {
        HabitRepository(database.tripDao(), database.focusHabitDao())
    }

    val reportRepository: ReportRepository by lazy {
        ReportRepository(database.tripDao(), database.weeklyReportDao(), habitRepository)
    }

    val settingsRepository: SettingsRepository by lazy { SettingsRepository(context) }

    val driverRepository: DriverRepository by lazy {
        DriverRepository(
            driverDao = database.driverDao(),
            tripDao = database.tripDao(),
            reportDao = database.weeklyReportDao(),
            focusDao = database.focusHabitDao(),
            settingsRepository = settingsRepository,
        )
    }

    val aiProxyClient: HttpAiProxyClient by lazy {
        HttpAiProxyClient(
            baseUrlProvider = {
                runBlocking { settingsRepository.settings.first().aiProxyBaseUrl }
            },
        )
    }

    val aiCoachingService: AiCoachingService by lazy {
        AiCoachingService(transport = aiProxyClient)
    }

    val sessionStore: TripSessionStore by lazy { TripSessionStore() }

    val voiceCoach: VoiceCoach by lazy { VoiceCoach(context) }

    val haptics: Haptics by lazy { Haptics(context) }

    val demoRunner: DemoRunner by lazy { DemoRunner(context, this) }

    val demoSeeder: DemoSeeder by lazy { DemoSeeder(this) }

    val videoArchiveManager: VideoArchiveManager by lazy {
        VideoArchiveManager(context, tripRepository)
    }

    val tripCoordinator: TripCoordinator by lazy { TripCoordinator(context, this) }
}
