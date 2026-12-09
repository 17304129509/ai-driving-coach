package com.yujian.drive.navigation

import com.yujian.core.domain.model.HabitType
import com.yujian.core.domain.model.TripSource

object Routes {
    const val ONBOARDING = "onboarding"
    const val HOME = "home"
    const val RECORD = "record"
    const val HABITS = "habits"
    const val REPORT = "report"
    const val SETTINGS = "settings"
    const val DEMO = "demo"
    const val PRIVACY = "privacy"
    const val ABOUT = "about"

    const val TRIP = "trip/{tripId}"
    const val HABIT = "habit/{habitType}/{source}"

    fun trip(tripId: String): String = "trip/$tripId"
    fun habit(type: HabitType, source: TripSource): String = "habit/${type.name}/${source.name}"
}
