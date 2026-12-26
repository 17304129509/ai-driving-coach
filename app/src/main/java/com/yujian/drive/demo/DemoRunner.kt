package com.yujian.drive.demo

import android.content.Context
import com.yujian.core.domain.model.DriverProfile
import com.yujian.core.domain.model.PromptChannel
import com.yujian.core.domain.model.TripSource
import com.yujian.core.domain.pipeline.LiveSessionSettings
import com.yujian.core.domain.pipeline.LiveTripEngine
import com.yujian.core.domain.sim.DemoScripts
import com.yujian.core.domain.sim.DriveScript
import com.yujian.core.domain.sim.SyntheticDriveGenerator
import com.yujian.drive.data.AppContainer
import com.yujian.drive.session.SessionPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * Replays a synthetic drive through the real-time engine, at 6× speed, and saves it
 * exactly like a real trip. This is the "no car, full demo" path: the same detector,
 * scene model, timing engine and event cards are exercised end to end.
 */
class DemoRunner(
    private val context: Context,
    private val container: AppContainer,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    val isRunning: Boolean get() = job?.isActive == true

    fun start(scenarioId: String): Boolean {
        val store = container.sessionStore
        if (store.phase.value != SessionPhase.IDLE) {
            store.message.value = "已经有一段行程在记录中。"
            return false
        }
        if (isRunning) return false
        val ownerId = runCatching {
            runBlocking { container.settingsRepository.currentActiveDriverId() }
        }.getOrDefault(DriverProfile.DEFAULT_ID)
        if (ownerId.isBlank()) {
            store.message.value = "请先创建驾驶员档案"
            return false
        }
        store.beginDemo()
        job = scope.launch {
            try {
                replay(scenarioId, ownerId)
            } catch (cancelled: CancellationException) {
                // The user ended the demo early; still persist what we have.
                throw cancelled
            } catch (error: Exception) {
                store.fail("模拟行程失败：${error.message ?: error.javaClass.simpleName}")
            }
        }
        return true
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private suspend fun replay(scenarioId: String, ownerId: String) {
        val store = container.sessionStore
        val settings = container.settingsRepository.settings.first()
        val startWall = System.currentTimeMillis()
        val script = scriptFor(scenarioId, startWall)
        val drive = withContext(Dispatchers.Default) {
            SyntheticDriveGenerator().generate(script)
        }
        val engine = LiveTripEngine()
        engine.start(
            tripId = script.id,
            startedAtMillis = script.startEpochMillis,
            settings = LiveSessionSettings(
                quietMode = settings.quietMode,
                voiceEnabled = settings.voiceEnabled,
                hapticsEnabled = settings.hapticsEnabled,
                source = TripSource.PREVIEW,
            ),
        )

        val vision = drive.recording.vision
        val locations = drive.recording.locations
        val attitudes = drive.recording.attitudes
        var visionIndex = 0
        var locationIndex = 0
        var attitudeIndex = 0
        var lastStoreUpdate = 0L
        var finished = false

        try {
            for (imu in drive.recording.imu) {
                if (!currentCoroutineContext().isActive) return
                val virtualElapsed = (imu.timestampMillis - script.startEpochMillis) / 1000.0
                val targetWall = startWall + (virtualElapsed * 1000.0 / SPEED_FACTOR).toLong()
                val wait = targetWall - System.currentTimeMillis()
                if (wait > 0) delay(wait)

                while (visionIndex < vision.size && vision[visionIndex].timestampMillis <= imu.timestampMillis) {
                    engine.onVision(vision[visionIndex])
                    visionIndex++
                }
                while (locationIndex < locations.size && locations[locationIndex].timestampMillis <= imu.timestampMillis) {
                    locationIndex++
                }
                while (attitudeIndex < attitudes.size && attitudes[attitudeIndex].timestampMillis <= imu.timestampMillis) {
                    attitudeIndex++
                }
                val result = engine.onSample(
                    imu = imu,
                    attitude = attitudes.getOrNull(attitudeIndex - 1),
                    location = locations.getOrNull(locationIndex - 1),
                )
                result.newPrompts.forEach { prompt ->
                    store.promptPulse.value = prompt
                    when (prompt.channel) {
                        PromptChannel.VOICE -> {
                            prompt.message?.let { container.voiceCoach.speak(it) }
                            container.haptics.tap()
                        }
                        PromptChannel.HAPTIC -> container.haptics.doubleTap()
                        else -> Unit
                    }
                }
                val now = System.currentTimeMillis()
                if (now - lastStoreUpdate >= 120L) {
                    lastStoreUpdate = now
                    store.snapshot.value = result.snapshot
                }
            }

            store.phase.value = SessionPhase.FINISHING
            val analysis = engine.finish(drive.recording.endedAtMillis)
            container.tripRepository.saveTrip(analysis.trip, analysis.prompts, ownerId)
            finished = true
            store.finish(analysis.trip.id)
            container.reportRepository.generate(System.currentTimeMillis(), ownerId = ownerId)
        } finally {
            if (!finished) {
                withContext(NonCancellable) {
                    runCatching {
                        val analysis = engine.finish(System.currentTimeMillis())
                        if (analysis.trip.durationSeconds > 5) {
                            container.tripRepository.saveTrip(analysis.trip, analysis.prompts, ownerId)
                            store.finish(analysis.trip.id)
                        } else {
                            store.finish(null)
                        }
                    }.onFailure { store.finish(null) }
                }
            }
            store.clearPrompt()
        }
    }

    private fun scriptFor(scenarioId: String, startMillis: Long): DriveScript {
        val base = when (scenarioId) {
            "highway" -> DemoScripts.weekendHighway(startMillis)
            "night" -> DemoScripts.rainyNight(startMillis)
            else -> DemoScripts.eveningRampCommute(startMillis)
        }
        return base.copy(
            id = "demo-${scenarioId}-${startMillis}",
            name = base.name,
        )
    }

    companion object {
        const val SPEED_FACTOR = 6.0
    }
}
