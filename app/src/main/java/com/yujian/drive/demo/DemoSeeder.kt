package com.yujian.drive.demo

import com.yujian.core.domain.model.DriverProfile
import com.yujian.core.domain.model.TripSource
import com.yujian.core.domain.pipeline.TripAnalyzer
import com.yujian.core.domain.sim.DemoScripts
import com.yujian.core.domain.sim.DriveScript
import com.yujian.core.domain.sim.SyntheticDriveGenerator
import com.yujian.drive.data.AppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Seeds a believable three-week history on first launch so the home screen, habit
 * portfolio and weekly report have something to show before the first real drive.
 * Everything is marked DEMO and can be removed from Settings in one tap.
 */
class DemoSeeder(private val container: AppContainer) {
    private val mutex = Mutex()

    suspend fun seedIfNeeded() = mutex.withLock {
        val settings = container.settingsRepository.settings.first()
        if (settings.demoSeeded) return@withLock
        // The default profile is created by migration 2->3 or a fresh-install
        // callback. If the user deleted it, never recreate it just to seed examples.
        if (!container.database.driverDao().exists(DriverProfile.DEFAULT_ID)) return@withLock
        if (container.tripRepository.countTrips(DriverProfile.DEFAULT_ID) > 0) {
            container.settingsRepository.setDemoSeeded(true)
            return@withLock
        }
        val now = System.currentTimeMillis()
        val seeds = listOf(
            Seed(DemoScripts.eveningRampCommute(0L), daysAgo = 18, hourOffset = -2),
            Seed(DemoScripts.weekendHighway(0L), daysAgo = 15, hourOffset = -5),
            Seed(DemoScripts.eveningRampCommute(0L), daysAgo = 11, hourOffset = -1),
            Seed(DemoScripts.rainyNight(0L), daysAgo = 9, hourOffset = -4),
            Seed(DemoScripts.weekendHighway(0L), daysAgo = 4, hourOffset = -3),
            Seed(DemoScripts.eveningRampCommute(0L), daysAgo = 2, hourOffset = -2),
            Seed(DemoScripts.rainyNight(0L), daysAgo = 1, hourOffset = -6),
        )
        withContext(Dispatchers.Default) {
            seeds.forEachIndexed { index, seed ->
                val start = now - seed.daysAgo * 86_400_000L + seed.hourOffset * 3_600_000L
                val script = seededScript(seed.script, index, start)
                runCatching {
                    val drive = SyntheticDriveGenerator().generate(script)
                    val analysis = TripAnalyzer().analyze(drive.recording)
                    val trip = analysis.trip.copy(source = TripSource.DEMO)
                    container.tripRepository.saveTrip(trip, analysis.prompts, DriverProfile.DEFAULT_ID)
                }
            }
            runCatching {
                container.reportRepository.generate(now, ownerId = DriverProfile.DEFAULT_ID)
            }
            if (container.tripRepository.countTrips(DriverProfile.DEFAULT_ID) > 0) {
                container.settingsRepository.setDemoSeeded(true)
            }
        }
    }

    /**
     * A demo trip needs a believable distance, otherwise "events per 100 km" looks
     * absurd. We prepend a quiet motorway cruise and an urban approach to each
     * scenario, taking a ~4 minute clip to a ~12–16 km commute.
     */
    private fun seededScript(base: DriveScript, index: Int, start: Long): DriveScript {
        val cruise = listOf(
            com.yujian.core.domain.sim.ScriptSegment(
                durationSeconds = 420.0,
                startSpeedMps = 24.0,
                endSpeedMps = 24.0,
                scene = com.yujian.core.domain.model.RoadScene.HIGHWAY,
                followingStartMeters = 55.0,
                followingEndMeters = 50.0,
                note = "seeded motorway cruise",
            ),
            com.yujian.core.domain.sim.ScriptSegment(
                durationSeconds = 120.0,
                startSpeedMps = 9.0,
                endSpeedMps = 9.0,
                scene = com.yujian.core.domain.model.RoadScene.URBAN,
                followingStartMeters = 24.0,
                followingEndMeters = 24.0,
                note = "seeded urban approach",
            ),
        )
        return base.copy(
            id = "demo-seed-$index-$start",
            startEpochMillis = start,
            segments = cruise + base.segments,
        )
    }

    private data class Seed(
        val script: DriveScript,
        val daysAgo: Long,
        val hourOffset: Long,
    )
}
