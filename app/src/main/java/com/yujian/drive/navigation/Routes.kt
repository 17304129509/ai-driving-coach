package com.yujian.drive.navigation

import android.net.Uri
import com.yujian.core.domain.model.HabitType
import com.yujian.core.domain.model.TripSource

object Routes {
    const val ONBOARDING = "onboarding"
    const val HOME = "home"
    const val TRIPS = "trips"
    const val RECORD = "record"
    const val HABITS = "habits"
    const val REPORT = "report"
    const val PROFILE = "profile"
    const val SETTINGS = "settings"
    const val DEMO = "demo"
    const val START_DRIVE = "start-drive"
    const val PRIVACY = "privacy"
    const val ABOUT = "about"
    const val HELP = "help"

    /** Detail route. [eventId] is optional, so callers can keep opening a trip without one. */
    const val TRIP = "trip/{tripId}?eventId={eventId}"
    const val HABIT = "habit/{habitType}/{source}"

    fun trip(tripId: String, eventId: String? = null): String {
        val encodedTripId = Uri.encode(tripId)
        val encodedEventId = eventId?.takeIf { it.isNotBlank() }?.let(Uri::encode)
        return if (encodedEventId == null) {
            "trip/$encodedTripId"
        } else {
            "trip/$encodedTripId?eventId=$encodedEventId"
        }
    }

    fun habit(type: HabitType, source: TripSource): String = "habit/${type.name}/${source.name}"
}
