package com.yujian.drive.navigation

import com.yujian.core.domain.model.HabitType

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
    const val HABIT = "habit/{habitType}"

    fun trip(tripId: String): String = "trip/$tripId"
    fun habit(type: HabitType): String = "habit/${type.name}"
}
