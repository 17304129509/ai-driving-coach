package com.yujian.core.data.db

import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import android.content.Context
import com.yujian.core.domain.model.DriverProfile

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
        DriverProfileEntity::class,
    ],
    version = 3,
    exportSchema = true,
)
abstract class YujianDatabase : RoomDatabase() {
    abstract fun tripDao(): TripDao
    abstract fun weeklyReportDao(): WeeklyReportDao
    abstract fun focusHabitDao(): FocusHabitDao
    abstract fun driverDao(): DriverDao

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

        val Migration2To3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val now = System.currentTimeMillis()

                db.execSQL(
                    "ALTER TABLE `trips` ADD COLUMN `ownerId` TEXT NOT NULL DEFAULT 'driver-local'",
                )

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `weekly_reports_new` (" +
                        "`ownerId` TEXT NOT NULL DEFAULT 'driver-local', " +
                        "`weekStartEpochDay` INTEGER NOT NULL, " +
                        "`weekEndEpochDay` INTEGER NOT NULL, " +
                        "`generatedAtMillis` INTEGER NOT NULL, " +
                        "`focusHabit` TEXT NOT NULL, " +
                        "`headline` TEXT NOT NULL, " +
                        "`summary` TEXT NOT NULL, " +
                        "`metricsJson` TEXT NOT NULL, " +
                        "`trendJson` TEXT NOT NULL, " +
                        "`winJson` TEXT NOT NULL, " +
                        "`nextPlanJson` TEXT NOT NULL, " +
                        "`totalDistanceKm` REAL NOT NULL, " +
                        "`tripCount` INTEGER NOT NULL, " +
                        "`quietPromptCount` INTEGER NOT NULL, " +
                        "`acceptedPromptRate` REAL, " +
                        "`confidence` REAL NOT NULL, " +
                        "`isBaseline` INTEGER NOT NULL, " +
                        "`shareText` TEXT NOT NULL, " +
                        "PRIMARY KEY(`ownerId`, `weekStartEpochDay`))",
                )
                db.execSQL(
                    "INSERT INTO `weekly_reports_new` (" +
                        "`ownerId`, `weekStartEpochDay`, `weekEndEpochDay`, `generatedAtMillis`, " +
                        "`focusHabit`, `headline`, `summary`, `metricsJson`, `trendJson`, `winJson`, " +
                        "`nextPlanJson`, `totalDistanceKm`, `tripCount`, `quietPromptCount`, " +
                        "`acceptedPromptRate`, `confidence`, `isBaseline`, `shareText`) " +
                        "SELECT 'driver-local', `weekStartEpochDay`, `weekEndEpochDay`, `generatedAtMillis`, " +
                        "`focusHabit`, `headline`, `summary`, `metricsJson`, `trendJson`, `winJson`, " +
                        "`nextPlanJson`, `totalDistanceKm`, `tripCount`, `quietPromptCount`, " +
                        "`acceptedPromptRate`, `confidence`, `isBaseline`, `shareText` FROM `weekly_reports`",
                )
                db.execSQL("DROP TABLE `weekly_reports`")
                db.execSQL("ALTER TABLE `weekly_reports_new` RENAME TO `weekly_reports`")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `focus_habit_new` (" +
                        "`ownerId` TEXT NOT NULL, " +
                        "`type` TEXT NOT NULL, " +
                        "`startedAtMillis` INTEGER NOT NULL, " +
                        "`targetText` TEXT NOT NULL, " +
                        "`practiceText` TEXT NOT NULL, " +
                        "`baselineRatePer100Km` REAL NOT NULL, " +
                        "`targetRatePer100Km` REAL NOT NULL, " +
                        "PRIMARY KEY(`ownerId`))",
                )
                db.execSQL(
                    "INSERT INTO `focus_habit_new` (" +
                        "`ownerId`, `type`, `startedAtMillis`, `targetText`, `practiceText`, " +
                        "`baselineRatePer100Km`, `targetRatePer100Km`) " +
                        "SELECT 'driver-local', `type`, `startedAtMillis`, `targetText`, `practiceText`, " +
                        "`baselineRatePer100Km`, `targetRatePer100Km` FROM `focus_habit`",
                )
                db.execSQL("DROP TABLE `focus_habit`")
                db.execSQL("ALTER TABLE `focus_habit_new` RENAME TO `focus_habit`")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `driver_profiles` (" +
                        "`id` TEXT NOT NULL, " +
                        "`nickname` TEXT NOT NULL, " +
                        "`drivingYears` INTEGER, " +
                        "`vehicle` TEXT, " +
                        "`routeAlias` TEXT, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "INSERT OR IGNORE INTO `driver_profiles` " +
                        "(`id`, `nickname`, `drivingYears`, `vehicle`, `routeAlias`, `createdAt`, `updatedAt`) " +
                        "VALUES ('${DriverProfile.DEFAULT_ID}', '${DriverProfile.DEFAULT_NICKNAME}', NULL, NULL, NULL, $now, $now)",
                )
            }
        }

        private val defaultDriverCallback = object : RoomDatabase.Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                val now = System.currentTimeMillis()
                db.execSQL(
                    "INSERT OR IGNORE INTO `driver_profiles` " +
                        "(`id`, `nickname`, `drivingYears`, `vehicle`, `routeAlias`, `createdAt`, `updatedAt`) " +
                        "VALUES (?, ?, NULL, NULL, NULL, ?, ?)",
                    arrayOf<Any>(
                        DriverProfile.DEFAULT_ID,
                        DriverProfile.DEFAULT_NICKNAME,
                        now,
                        now,
                    ),
                )
            }
        }

        fun build(context: Context): YujianDatabase =
            Room.databaseBuilder(context.applicationContext, YujianDatabase::class.java, NAME)
                .addMigrations(Migration1To2, Migration2To3)
                .addCallback(defaultDriverCallback)
                .build()
    }
}
