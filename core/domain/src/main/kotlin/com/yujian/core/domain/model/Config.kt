package com.yujian.core.domain.model

data class DetectionConfig(
    val minSpeedMps: Double = 2.0,
    val harshBrakeEnterMps2: Double = -2.7,
    val harshBrakeExitMps2: Double = -1.0,
    val harshBrakeMinDurationSeconds: Double = 0.45,
    val harshBrakeDebounceSeconds: Double = 4.0,
    val harshAccelEnterMps2: Double = 2.2,
    val harshAccelExitMps2: Double = 0.8,
    val harshAccelMinDurationSeconds: Double = 0.6,
    val harshAccelDebounceSeconds: Double = 4.0,
    val harshCornerEnterMps2: Double = 3.2,
    val harshCornerExitMps2: Double = 1.6,
    val harshCornerMinDurationSeconds: Double = 0.7,
    val harshCornerDebounceSeconds: Double = 5.0,
    val bumpVerticalRmsThreshold: Double = 2.5,
    val bumpPeakVerticalThreshold: Double = 6.0,
    val bumpWindowSeconds: Double = 0.6,
    val tailgatingEnterSeconds: Double = 1.05,
    val tailgatingExitSeconds: Double = 1.3,
    val tailgatingMinDurationSeconds: Double = 2.0,
    val tailgatingDebounceSeconds: Double = 20.0,
    val laneDepartureOffsetRatio: Double = 0.45,
    val laneDepartureExitRatio: Double = 0.32,
    val laneDepartureMinDurationSeconds: Double = 1.2,
    val laneDepartureDebounceSeconds: Double = 8.0,
    val laneDepartureMinConfidence: Double = 0.5,
)

data class VisionConfig(
    val assumedLaneWidthMeters: Double = 3.5,
    val cameraHorizontalFovDegrees: Double = 62.0,
    val cameraHeightMeters: Double = 1.35,
    val horizonRatio: Double = 0.335,
    val laneEdgeThreshold: Double = 18.0,
    val laneLineWidthMeters: Double = 0.14,
    val analysisWidth: Int = 320,
    val analysisHeight: Int = 180,
    val analysisFps: Int = 5,
    val minLaneConfidence: Double = 0.45,
    val minLeadConfidence: Double = 0.4,
    val leadVehicleRealHeightMeters: Double = 1.55,
    val distanceSmoothingAlpha: Double = 0.35,
    val maxPlausibleDistanceMeters: Double = 120.0,
)

data class SceneConfig(
    val windowSeconds: Double = 5.0,
    val updateIntervalSeconds: Double = 2.0,
    val minimumConfidence: Double = 0.35,
    val nightStartHour: Int = 19,
    val nightEndHour: Int = 6,
    val rampCurvatureThreshold: Double = 0.008,
    val intersectionHeadingChangeDeg: Double = 45.0,
    val congestionStopRatio: Double = 0.35,
)

data class TimingConfig(
    val maxVoicePromptsPerTrip: Int = 3,
    val maxHapticPromptsPerTrip: Int = 6,
    val minSecondsBetweenPrompts: Double = 90.0,
    val quietModeMaxVoicePrompts: Int = 1,
    val activeModeMaxVoicePrompts: Int = 4,
    val voiceUtilityThreshold: Double = 0.12,
    val hapticUtilityThreshold: Double = 0.02,
    val safetyTtcSeconds: Double = 2.0,
    val fatigueDriveMinutes: Double = 100.0,
)

data class HabitConfig(
    val windowDays: Int = 28,
    val focusCooldownDays: Int = 28,
    val minimumConfidence: Double = 0.3,
    val minimumTripsForTrend: Int = 3,
)

data class AnalysisConfig(
    val sampleRateHz: Double = 50.0,
    val detection: DetectionConfig = DetectionConfig(),
    val vision: VisionConfig = VisionConfig(),
    val scene: SceneConfig = SceneConfig(),
    val timing: TimingConfig = TimingConfig(),
    val habit: HabitConfig = HabitConfig(),
)
