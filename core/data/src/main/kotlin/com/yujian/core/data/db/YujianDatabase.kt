package com.yujian.core.data.db

import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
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
    version = 2,
    exportSchema = true,
)
abstract class YujianDatabase : RoomDatabase() {
    abstract fun tripDao(): TripDao
    abstract fun weeklyReportDao(): WeeklyReportDao
    abstract fun focusHabitDao(): FocusHabitDao

    companion object {
        const val NAME = "yujian.db"

        val Migration1To2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE trips ADD COLUMN eligibleFollowMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE events ADD COLUMN replayEvidenceJson TEXT")
                db.execSQL("DELETE FROM weekly_reports")
                db.execSQL("DELETE FROM focus_habit")
            }
        }

        fun build(context: Context): YujianDatabase =
            Room.databaseBuilder(context.applicationContext, YujianDatabase::class.java, NAME)
                .addMigrations(Migration1To2)
                .build()
    }
}
