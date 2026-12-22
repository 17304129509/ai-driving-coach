package com.yujian.drive.session

import com.yujian.core.domain.pipeline.LiveTripSnapshot
import com.yujian.core.domain.model.PromptRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class SessionPhase { IDLE, RECORDING, FINISHING }

/**
 * Single source of truth for the currently running trip. The service, the demo
 * runner and every screen observe the same store, so the UI does not care whether
 * the data came from real sensors or the synthetic drive.
 */
class TripSessionStore {
    val snapshot: MutableStateFlow<LiveTripSnapshot?> = MutableStateFlow(null)
    val phase: MutableStateFlow<SessionPhase> = MutableStateFlow(SessionPhase.IDLE)
    val lastFinishedTripId: MutableStateFlow<String?> = MutableStateFlow(null)
    val promptPulse: MutableStateFlow<PromptRecord?> = MutableStateFlow(null)
    val message: MutableStateFlow<String?> = MutableStateFlow(null)
    val isDemo: MutableStateFlow<Boolean> = MutableStateFlow(false)
    val captureStatus: MutableStateFlow<CaptureStatus> = MutableStateFlow(CaptureStatus())

    fun beginDemo() {
        isDemo.value = true
        phase.value = SessionPhase.RECORDING
        promptPulse.value = null
        message.value = null
        captureStatus.value = CaptureStatus()
    }

    fun beginReal() {
        isDemo.value = false
        phase.value = SessionPhase.RECORDING
        promptPulse.value = null
        message.value = null
        captureStatus.value = CaptureStatus()
    }

    fun finish(tripId: String?) {
        lastFinishedTripId.value = tripId
        phase.value = SessionPhase.IDLE
        snapshot.value = null
        isDemo.value = false
        captureStatus.value = CaptureStatus()
    }

    fun fail(message: String) {
        phase.value = SessionPhase.IDLE
        snapshot.value = null
        isDemo.value = false
        this.message.value = message
        captureStatus.value = CaptureStatus()
    }

    fun consumeMessage() {
        message.value = null
    }

    fun clearPrompt() {
        promptPulse.value = null
    }
}
