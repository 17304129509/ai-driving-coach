package com.yujian.core.data.db

import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import android.content.Context

@Database(
    entities = [
        TripEntity::class,
        TelemetryEntity::class,
        RouteEntity::class,
        SceneSegmentEntity::class,
        EventEntity::class,
        PromptEntity::class,
        WeeklyReportEntity::class,
        FocusHabitEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class YujianDatabase : RoomDatabase() {
    abstract fun tripDao(): TripDao
    abstract fun weeklyReportDao(): WeeklyReportDao
    abstract fun focusHabitDao(): FocusHabitDao

    companion object {
        const val NAME = "yujian.db"

        fun build(context: Context): YujianDatabase =
            Room.databaseBuilder(context.applicationContext, YujianDatabase::class.java, NAME)
                .fallbackToDestructiveMigration()
                .build()
    }
}
