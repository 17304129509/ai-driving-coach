package com.yujian.core.domain.detect

import com.yujian.core.domain.model.ActiveRisk
import com.yujian.core.domain.model.DetectionConfig
import com.yujian.core.domain.model.DrivingEvent
import com.yujian.core.domain.model.EventEvidence
import com.yujian.core.domain.model.EventSeverity
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.RoadScene
import com.yujian.core.domain.model.VehicleSample
import com.yujian.core.domain.model.VisionSample
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Streaming event detector.
 *
 * Design choices that matter in the real world:
 * - events need magnitude **and** duration (a pothole is a spike, a brake is sustained);
 * - GPS speed change is used as a second opinion;
 * - vertical vibration demotes or rejects bump-induced "braking";
 * - vision-based following distance is only trusted while the track is fresh;
 * - every event carries an explicit confidence and a human-readable reason list.
 */
class EventDetector(
    private val config: DetectionConfig = DetectionConfig(),
    private val idPrefix: String = "e",
    private val imuModel: ImuEventModel? = null,
) {
    private var eventCounter = 0

    private var lastTimestampMillis = 0L
    private var lastSpeedMps = 0.0

    // Harsh brake
    private var brakeActive = false
    private var brakeStart = 0L
    private var brakePeak = 0.0
    private var brakeEntrySpeed = 0.0
    private var brakeGps = false
    private var brakeForwardConfidence = 0.0
    private var brakeMaxVertical = 0.0
    private var lastBrakeEnd = Long.MIN_VALUE / 2
    private var lastModelBrakeEnd = Long.MIN_VALUE / 2
    private var lastModelCornerEnd = Long.MIN_VALUE / 2
    private var lastModelAccelEnd = Long.MIN_VALUE / 2

    // Harsh acceleration
    private var accelActive = false
    private var accelStart = 0L
    private var accelPeak = 0.0
    private var accelEntrySpeed = 0.0
    private var accelGps = false
    private var lastAccelEnd = Long.MIN_VALUE / 2

    // Harsh cornering
    private var cornerActive = false
    private var cornerStart = 0L
    private var cornerPeak = 0.0
    private var cornerEntrySpeed = 0.0
    private var cornerSignConsistent = true
    private var lastCornerEnd = Long.MIN_VALUE / 2

    // Tailgating
    private var tailgatingActive = false
    private var tailgatingStart = 0L
    private var tailgatingMinThw = Double.MAX_VALUE
    private var tailgatingMinDistance = Double.MAX_VALUE
    private var tailgatingEntryThw = Double.MAX_VALUE
    private var tailgatingPostThw: Double? = null
    private var tailgatingBelowExitSince: Long? = null
    private var lastVisionTimestamp = 0L
    private var lastLeadTimestamp = 0L
    private var lastTailgatingEnd = Long.MIN_VALUE / 2
    private var lastKnownThw: Double? = null
    private var lastKnownTtc: Double? = null

    // Lane departure
    private var laneActive = false
    private var laneStart = 0L
    private var lanePeakOffset = 0.0
    private var laneEntrySpeed = 0.0
    private var laneBelowExitSince: Long? = null
    private var lastLaneTimestamp = 0L
    private var lastLaneEnd = Long.MIN_VALUE / 2
    private var lastKnownLaneWidth = 3.5

    fun reset() {
        lastTimestampMillis = 0L
        lastSpeedMps = 0.0
        eventCounter = 0
        brakeActive = false
        brakeStart = 0L
        brakePeak = 0.0
        brakeGps = false
        brakeMaxVertical = 0.0
        lastBrakeEnd = Long.MIN_VALUE / 2
        lastModelBrakeEnd = Long.MIN_VALUE / 2
        lastModelCornerEnd = Long.MIN_VALUE / 2
        lastModelAccelEnd = Long.MIN_VALUE / 2
        accelActive = false
        accelStart = 0L
        accelPeak = 0.0
        accelGps = false
        lastAccelEnd = Long.MIN_VALUE / 2
        cornerActive = false
        cornerStart = 0L
        cornerPeak = 0.0
        cornerSignConsistent = true
        lastCornerEnd = Long.MIN_VALUE / 2
        tailgatingActive = false
        tailgatingStart = 0L
        tailgatingMinThw = Double.MAX_VALUE
        tailgatingMinDistance = Double.MAX_VALUE
        tailgatingPostThw = null
        tailgatingBelowExitSince = null
        lastVisionTimestamp = 0L
        lastLeadTimestamp = 0L
        lastTailgatingEnd = Long.MIN_VALUE / 2
        lastKnownThw = null
        lastKnownTtc = null
        laneActive = false
        laneStart = 0L
        lanePeakOffset = 0.0
        laneBelowExitSince = null
        lastLaneTimestamp = 0L
        lastLaneEnd = Long.MIN_VALUE / 2
        lastKnownLaneWidth = 3.5
        imuModel?.reset()
    }

    fun onSample(sample: VehicleSample, vision: VisionSample?): List<DrivingEvent> {
        val events = mutableListOf<DrivingEvent>()
        lastTimestampMillis = sample.timestampMillis
        val modelVote = imuModel?.let { model ->
            runCatching { model.onSample(sample) }.getOrNull()
        }
        lastSpeedMps = sample.speedMps

        detectBrake(sample)?.let { events += it }
        detectAcceleration(sample)?.let { events += it }
        detectCorner(sample)?.let { events += it }
        detectTailgating(sample, vision)?.let { events += it }
        detectLaneDeparture(sample, vision)?.let { events += it }
        modelBrakeEvent(modelVote, sample, events)?.let { events += it }
        modelCornerEvent(modelVote, sample, events)?.let { events += it }
        modelAccelEvent(modelVote, sample, events)?.let { events += it }

        if (vision != null) {
            lastVisionTimestamp = vision.timestampMillis
            vision.lead?.let {
                lastLeadTimestamp = it.timestampMillis
                lastKnownThw = it.timeHeadwaySeconds ?: it.distanceMeters?.let { d ->
                    if (sample.speedMps > 0.5) d / sample.speedMps else null
                }
                lastKnownTtc = it.timeToCollisionSeconds
            }
            vision.lane?.laneWidthMeters?.let { if (it in 2.4..4.6) lastKnownLaneWidth = it }
        }

        return events
    }

    fun activeRisk(): ActiveRisk? {
        val now = lastTimestampMillis
        if (tailgatingActive) {
            val duration = (now - tailgatingStart) / 1000.0
            if (duration >= 1.0) {
                val thw = lastKnownThw ?: tailgatingMinThw
                return ActiveRisk(
                    type = EventType.TAILGATING,
                    startMillis = tailgatingStart,
                    durationSeconds = duration,
                    peakValue = tailgatingMinThw,
                    currentValue = thw,
                    speedMps = lastSpeedMps,
                    timeHeadwaySeconds = thw,
                    confidence = tailgatingConfidence(now),
                    scene = RoadScene.UNKNOWN,
                    timeToCollisionSeconds = lastKnownTtc,
                )
            }
        }
        if (laneActive) {
            val duration = (now - laneStart) / 1000.0
            if (duration >= 1.5) {
                return ActiveRisk(
                    type = EventType.LANE_DEPARTURE,
                    startMillis = laneStart,
                    durationSeconds = duration,
                    peakValue = lanePeakOffset,
                    currentValue = lanePeakOffset,
                    speedMps = lastSpeedMps,
                    timeHeadwaySeconds = lastKnownThw,
                    confidence = laneConfidence(now),
                    scene = RoadScene.UNKNOWN,
                    timeToCollisionSeconds = null,
                )
            }
        }
        if (brakeActive) {
            val duration = (now - brakeStart) / 1000.0
            if (duration >= 1.2 && brakePeak <= -5.5) {
                return ActiveRisk(
                    type = EventType.HARSH_BRAKE,
                    startMillis = brakeStart,
                    durationSeconds = duration,
                    peakValue = brakePeak,
                    currentValue = brakePeak,
                    speedMps = lastSpeedMps,
                    timeHeadwaySeconds = lastKnownThw,
                    confidence = 0.8,
                    scene = RoadScene.UNKNOWN,
                    timeToCollisionSeconds = null,
                )
            }
        }
        return null
    }

    fun flush(): List<DrivingEvent> {
        val events = mutableListOf<DrivingEvent>()
        val now = lastTimestampMillis
        if (brakeActive) {
            if ((now - brakeStart) / 1000.0 >= config.harshBrakeMinDurationSeconds) {
                events += buildBrakeEvent(now)
            }
            brakeActive = false
        }
        if (accelActive) {
            if ((now - accelStart) / 1000.0 >= config.harshAccelMinDurationSeconds) {
                events += buildAccelEvent(now)
            }
            accelActive = false
        }
        if (cornerActive) {
            if ((now - cornerStart) / 1000.0 >= config.harshCornerMinDurationSeconds) {
                events += buildCornerEvent(now)
            }
            cornerActive = false
        }
        if (tailgatingActive) {
            if ((now - tailgatingStart) / 1000.0 >= config.tailgatingMinDurationSeconds) {
                events += buildTailgatingEvent(now)
            }
            tailgatingActive = false
        }
        if (laneActive) {
            if ((now - laneStart) / 1000.0 >= config.laneDepartureMinDurationSeconds) {
                events += buildLaneEvent(now)
            }
            laneActive = false
        }
        return events
    }

    // ---------------------------------------------------------------------
    // Harsh braking
    // ---------------------------------------------------------------------

    /**
     * Model-only brake vote. It is additive and bounded: skipped while the threshold
     * detector is already braking or just produced an event, skipped under the same
     * debounce as the threshold detector, and skipped at low speed or low confidence.
     * The threshold path keeps running regardless, so a broken model can never block
     * detection.
     */
    private fun modelBrakeEvent(
        modelVote: ImuModelVote?,
        sample: VehicleSample,
        alreadyDetected: List<DrivingEvent>,
    ): DrivingEvent? {
        val vote = modelVote ?: return null
        if (vote.className != ImuModelClass.HARSH_BRAKE) return null
        if (vote.confidence < MODEL_MIN_CONFIDENCE) return null
        if (sample.isStationary || sample.speedMps < config.minSpeedMps) return null
        if (brakeActive) return null
        if (alreadyDetected.any { it.type == EventType.HARSH_BRAKE }) return null
        val now = sample.timestampMillis
        val debounce = config.harshBrakeDebounceSeconds * 1000
        if (now - lastBrakeEnd < debounce) return null
        if (now - lastModelBrakeEnd < debounce) return null
        lastModelBrakeEnd = now
        val duration = ((vote.windowEndMillis - vote.windowStartMillis) / 1000.0).coerceAtLeast(0.5)
        return DrivingEvent(
            id = nextId(EventType.HARSH_BRAKE, vote.windowStartMillis),
            type = EventType.HARSH_BRAKE,
            startMillis = vote.windowStartMillis,
            endMillis = vote.windowEndMillis,
            durationSeconds = duration,
            peakValue = sample.longitudinalAccel,
            severity = if (vote.confidence >= 0.9) EventSeverity.MODERATE else EventSeverity.MILD,
            confidence = (0.55 + 0.40 * vote.confidence).coerceIn(0.3, 0.95),
            speedMps = sample.speedMps,
            evidence = EventEvidence(
                peakValue = sample.longitudinalAccel,
                durationSeconds = duration,
                speedMps = sample.speedMps,
                timeHeadwaySeconds = lastKnownThw,
                verticalRms = abs(sample.verticalAccel),
                reasons = listOf(
                    "IMU 模型判定急刹（置信度 %.2f）".format(
                        java.util.Locale.CHINA,
                        vote.confidence,
                    ),
                    "模型 ${vote.modelVersion}",
                ),
            ),
        )
    }

    /** Model-only sharp-turn vote; skipped while the threshold corner detector is active. */
    private fun modelCornerEvent(
        modelVote: ImuModelVote?,
        sample: VehicleSample,
        alreadyDetected: List<DrivingEvent>,
    ): DrivingEvent? {
        val vote = modelVote ?: return null
        if (vote.className != ImuModelClass.HARSH_CORNER) return null
        if (vote.confidence < MODEL_MIN_CONFIDENCE) return null
        if (sample.isStationary || sample.speedMps < 5.0) return null
        if (cornerActive) return null
        if (alreadyDetected.any { it.type == EventType.HARSH_CORNER }) return null
        val now = sample.timestampMillis
        val debounce = config.harshCornerDebounceSeconds * 1000
        if (now - lastCornerEnd < debounce) return null
        if (now - lastModelCornerEnd < debounce) return null
        lastModelCornerEnd = now
        val duration = ((vote.windowEndMillis - vote.windowStartMillis) / 1000.0).coerceAtLeast(0.5)
        return DrivingEvent(
            id = nextId(EventType.HARSH_CORNER, vote.windowStartMillis),
            type = EventType.HARSH_CORNER,
            startMillis = vote.windowStartMillis,
            endMillis = vote.windowEndMillis,
            durationSeconds = duration,
            peakValue = sample.lateralAccel,
            severity = if (vote.confidence >= 0.9) EventSeverity.MODERATE else EventSeverity.MILD,
            confidence = (0.55 + 0.40 * vote.confidence).coerceIn(0.3, 0.95),
            speedMps = sample.speedMps,
            evidence = EventEvidence(
                peakValue = sample.lateralAccel,
                durationSeconds = duration,
                speedMps = sample.speedMps,
                reasons = listOf(
                    "IMU 模型判定急转（置信度 %.2f）".format(
                        java.util.Locale.CHINA,
                        vote.confidence,
                    ),
                    "模型 ${vote.modelVersion}",
                ),
            ),
        )
    }

    /** Model-only harsh-acceleration vote; skipped while the threshold detector is active. */
    private fun modelAccelEvent(
        modelVote: ImuModelVote?,
        sample: VehicleSample,
        alreadyDetected: List<DrivingEvent>,
    ): DrivingEvent? {
        val vote = modelVote ?: return null
        if (vote.className != ImuModelClass.HARSH_ACCEL) return null
        if (vote.confidence < MODEL_MIN_CONFIDENCE) return null
        if (sample.isStationary || sample.speedMps < config.minSpeedMps) return null
        if (accelActive) return null
        if (alreadyDetected.any { it.type == EventType.HARSH_ACCEL }) return null
        val now = sample.timestampMillis
        val debounce = config.harshAccelDebounceSeconds * 1000
        if (now - lastAccelEnd < debounce) return null
        if (now - lastModelAccelEnd < debounce) return null
        lastModelAccelEnd = now
        val duration = ((vote.windowEndMillis - vote.windowStartMillis) / 1000.0).coerceAtLeast(0.5)
        return DrivingEvent(
            id = nextId(EventType.HARSH_ACCEL, vote.windowStartMillis),
            type = EventType.HARSH_ACCEL,
            startMillis = vote.windowStartMillis,
            endMillis = vote.windowEndMillis,
            durationSeconds = duration,
            peakValue = sample.longitudinalAccel,
            severity = if (vote.confidence >= 0.9) EventSeverity.MODERATE else EventSeverity.MILD,
            confidence = (0.55 + 0.40 * vote.confidence).coerceIn(0.3, 0.95),
            speedMps = sample.speedMps,
            evidence = EventEvidence(
                peakValue = sample.longitudinalAccel,
                durationSeconds = duration,
                speedMps = sample.speedMps,
                reasons = listOf(
                    "IMU 模型判定急加速（置信度 %.2f）".format(
                        java.util.Locale.CHINA,
                        vote.confidence,
                    ),
                    "模型 ${vote.modelVersion}",
                ),
            ),
        )
    }

    private fun detectBrake(sample: VehicleSample): DrivingEvent? {
        if (sample.isStationary || sample.speedMps < config.minSpeedMps) return closeBrake(sample)
        val accel = sample.longitudinalAccel

        if (!brakeActive) {
            val debounced = sample.timestampMillis - lastBrakeEnd >= config.harshBrakeDebounceSeconds * 1000
            if (accel <= config.harshBrakeEnterMps2 && debounced) {
                brakeActive = true
                brakeStart = sample.timestampMillis
                brakePeak = accel
                brakeEntrySpeed = sample.speedMps
                brakeGps = sample.gpsCorroborated
                brakeForwardConfidence = sample.forwardAxisConfidence
                brakeMaxVertical = abs(sample.verticalAccel)
            }
            return null
        }

        brakePeak = minOf(brakePeak, accel)
        brakeMaxVertical = max(brakeMaxVertical, abs(sample.verticalAccel))
        brakeGps = brakeGps || sample.gpsCorroborated
        if (accel >= config.harshBrakeExitMps2) {
            return closeBrake(sample)
        }
        return null
    }

    private fun closeBrake(sample: VehicleSample): DrivingEvent? {
        if (!brakeActive) return null
        brakeActive = false
        val duration = (sample.timestampMillis - brakeStart) / 1000.0
        lastBrakeEnd = sample.timestampMillis
        if (duration < config.harshBrakeMinDurationSeconds) return null
        return buildBrakeEvent(sample.timestampMillis)
    }

    private fun buildBrakeEvent(endMillis: Long): DrivingEvent {
        val duration = (endMillis - brakeStart) / 1000.0
        val magnitude = abs(brakePeak)
        val bumpy = brakeMaxVertical > config.bumpPeakVerticalThreshold ||
            brakePeak > -3.0 && brakeMaxVertical > 4.5
        val magnitudeScore = ((magnitude - 2.5) / 3.0).coerceIn(0.0, 1.0)
        val durationScore = (duration / 1.2).coerceIn(0.0, 1.0)
        var confidence = 0.48 + 0.20 * magnitudeScore + 0.12 * durationScore
        confidence += if (brakeGps) 0.14 else -0.05
        confidence += 0.08 * brakeForwardConfidence
        if (bumpy) confidence -= 0.28
        confidence = confidence.coerceIn(0.12, 0.98)

        val severity = when {
            bumpy && confidence < 0.45 -> EventSeverity.MILD
            magnitude >= 4.5 -> EventSeverity.SEVERE
            magnitude >= 3.4 -> EventSeverity.MODERATE
            else -> EventSeverity.MILD
        }
        val reasons = buildList {
            add("纵向减速度峰值 %.1f m/s²".format(java.util.Locale.CHINA, brakePeak))
            add("持续 %.2f 秒".format(java.util.Locale.CHINA, duration))
            if (brakeGps) add("GPS 速度下降佐证") else add("无 GPS 速度佐证")
            if (bumpy) add("垂向冲击 %.1f m/s²，疑似颠簸".format(java.util.Locale.CHINA, brakeMaxVertical))
        }
        return DrivingEvent(
            id = nextId(EventType.HARSH_BRAKE, brakeStart),
            type = EventType.HARSH_BRAKE,
            startMillis = brakeStart,
            endMillis = endMillis,
            durationSeconds = duration,
            peakValue = brakePeak,
            severity = severity,
            confidence = confidence,
            speedMps = brakeEntrySpeed,
            evidence = EventEvidence(
                peakValue = brakePeak,
                durationSeconds = duration,
                speedMps = brakeEntrySpeed,
                verticalRms = brakeMaxVertical,
                timeHeadwaySeconds = lastKnownThw,
                reasons = reasons,
            ),
        )
    }

    // ---------------------------------------------------------------------
    // Harsh acceleration
    // ---------------------------------------------------------------------

    private fun detectAcceleration(sample: VehicleSample): DrivingEvent? {
        if (sample.isStationary || sample.speedMps < config.minSpeedMps) return closeAccel(sample)
        val accel = sample.longitudinalAccel
        if (!accelActive) {
            val debounced = sample.timestampMillis - lastAccelEnd >= config.harshAccelDebounceSeconds * 1000
            if (accel >= config.harshAccelEnterMps2 && debounced) {
                accelActive = true
                accelStart = sample.timestampMillis
                accelPeak = accel
                accelEntrySpeed = sample.speedMps
                accelGps = sample.gpsCorroborated
            }
            return null
        }
        accelPeak = max(accelPeak, accel)
        accelGps = accelGps || sample.gpsCorroborated
        if (accel <= config.harshAccelExitMps2) return closeAccel(sample)
        return null
    }

    private fun closeAccel(sample: VehicleSample): DrivingEvent? {
        if (!accelActive) return null
        accelActive = false
        val duration = (sample.timestampMillis - accelStart) / 1000.0
        lastAccelEnd = sample.timestampMillis
        if (duration < config.harshAccelMinDurationSeconds) return null
        return buildAccelEvent(sample.timestampMillis)
    }

    private fun buildAccelEvent(endMillis: Long): DrivingEvent {
        val duration = (endMillis - accelStart) / 1000.0
        val magnitudeScore = ((accelPeak - 2.0) / 2.5).coerceIn(0.0, 1.0)
        var confidence = 0.45 + 0.2 * magnitudeScore + 0.1 * (duration / 1.2).coerceIn(0.0, 1.0)
        confidence += if (accelGps) 0.12 else -0.04
        confidence = confidence.coerceIn(0.1, 0.95)
        val severity = when {
            accelPeak >= 4.0 -> EventSeverity.SEVERE
            accelPeak >= 3.0 -> EventSeverity.MODERATE
            else -> EventSeverity.MILD
        }
        return DrivingEvent(
            id = nextId(EventType.HARSH_ACCEL, accelStart),
            type = EventType.HARSH_ACCEL,
            startMillis = accelStart,
            endMillis = endMillis,
            durationSeconds = duration,
            peakValue = accelPeak,
            severity = severity,
            confidence = confidence,
            speedMps = accelEntrySpeed,
            evidence = EventEvidence(
                peakValue = accelPeak,
                durationSeconds = duration,
                speedMps = accelEntrySpeed,
                reasons = listOf(
                    "纵向加速度峰值 %.1f m/s²".format(java.util.Locale.CHINA, accelPeak),
                    "持续 %.2f 秒".format(java.util.Locale.CHINA, duration),
                ),
            ),
        )
    }

    // ---------------------------------------------------------------------
    // Harsh cornering
    // ---------------------------------------------------------------------

    private fun detectCorner(sample: VehicleSample): DrivingEvent? {
        if (sample.isStationary || sample.speedMps < 5.0) return closeCorner(sample)
        val lateral = abs(sample.lateralAccel)
        if (!cornerActive) {
            val debounced = sample.timestampMillis - lastCornerEnd >= config.harshCornerDebounceSeconds * 1000
            if (lateral >= config.harshCornerEnterMps2 && debounced) {
                cornerActive = true
                cornerStart = sample.timestampMillis
                cornerPeak = lateral
                cornerEntrySpeed = sample.speedMps
                cornerSignConsistent = sample.lateralAccel * sample.yawRate < 0
            }
            return null
        }
        if (lateral >= abs(cornerPeak)) cornerPeak = sample.lateralAccel
        if (sample.lateralAccel * sample.yawRate < 0) cornerSignConsistent = true
        if (lateral <= config.harshCornerExitMps2) return closeCorner(sample)
        return null
    }

    private fun closeCorner(sample: VehicleSample): DrivingEvent? {
        if (!cornerActive) return null
        cornerActive = false
        val duration = (sample.timestampMillis - cornerStart) / 1000.0
        lastCornerEnd = sample.timestampMillis
        if (duration < config.harshCornerMinDurationSeconds) return null
        return buildCornerEvent(sample.timestampMillis)
    }

    private fun buildCornerEvent(endMillis: Long): DrivingEvent {
        val duration = (endMillis - cornerStart) / 1000.0
        val magnitude = abs(cornerPeak)
        var confidence = 0.45 + 0.2 * ((magnitude - 2.5) / 3.0).coerceIn(0.0, 1.0)
        confidence += if (cornerSignConsistent) 0.18 else -0.12
        confidence += 0.1 * (duration / 1.5).coerceIn(0.0, 1.0)
        confidence = confidence.coerceIn(0.1, 0.95)
        val severity = when {
            magnitude >= 5.0 -> EventSeverity.SEVERE
            magnitude >= 4.0 -> EventSeverity.MODERATE
            else -> EventSeverity.MILD
        }
        return DrivingEvent(
            id = nextId(EventType.HARSH_CORNER, cornerStart),
            type = EventType.HARSH_CORNER,
            startMillis = cornerStart,
            endMillis = endMillis,
            durationSeconds = duration,
            peakValue = cornerPeak,
            severity = severity,
            confidence = confidence,
            speedMps = cornerEntrySpeed,
            evidence = EventEvidence(
                peakValue = cornerPeak,
                durationSeconds = duration,
                speedMps = cornerEntrySpeed,
                reasons = listOf(
                    "横向加速度峰值 %.1f m/s²".format(java.util.Locale.CHINA, cornerPeak),
                    if (cornerSignConsistent) "与横摆角速度方向一致" else "横摆方向不一致，置信度下降",
                ),
            ),
        )
    }

    // ---------------------------------------------------------------------
    // Tailgating (vision)
    // ---------------------------------------------------------------------

    private fun detectTailgating(sample: VehicleSample, vision: VisionSample?): DrivingEvent? {
        val lead = vision?.lead
        val now = sample.timestampMillis
        if (lead == null || lead.confidence < 0.35 || sample.speedMps < config.minSpeedMps) {
            if (tailgatingActive) {
                val stale = now - lastLeadTimestamp > 1_500L
                if (stale) {
                    val event = closeTailgating(now)
                    if (event != null) return event
                }
            }
            return null
        }

        val thw = lead.timeHeadwaySeconds ?: lead.distanceMeters?.let {
            if (sample.speedMps > 0.5) it / sample.speedMps else null
        } ?: return null
        lastKnownThw = thw
        lastLeadTimestamp = now

        if (!tailgatingActive) {
            val debounced = now - lastTailgatingEnd >= config.tailgatingDebounceSeconds * 1000
            if (thw < config.tailgatingEnterSeconds && debounced) {
                tailgatingActive = true
                tailgatingStart = now
                tailgatingMinThw = thw
                tailgatingMinDistance = lead.distanceMeters ?: Double.MAX_VALUE
                tailgatingEntryThw = thw
                tailgatingBelowExitSince = null
                tailgatingPostThw = null
            }
            return null
        }

        tailgatingMinThw = minOf(tailgatingMinThw, thw)
        lead.distanceMeters?.let { tailgatingMinDistance = minOf(tailgatingMinDistance, it) }
        if (thw > config.tailgatingExitSeconds) {
            if (tailgatingBelowExitSince == null) tailgatingBelowExitSince = now
            if (now - (tailgatingBelowExitSince ?: now) > 800L) {
                tailgatingPostThw = thw
                return closeTailgating(now)
            }
        } else {
            tailgatingBelowExitSince = null
        }
        return null
    }

    private fun closeTailgating(endMillis: Long): DrivingEvent? {
        if (!tailgatingActive) return null
        tailgatingActive = false
        lastTailgatingEnd = endMillis
        val duration = (endMillis - tailgatingStart) / 1000.0
        if (duration < config.tailgatingMinDurationSeconds) return null
        return buildTailgatingEvent(endMillis)
    }

    private fun tailgatingConfidence(now: Long): Double {
        val duration = (now - tailgatingStart) / 1000.0
        val durationScore = (duration / 3.0).coerceIn(0.0, 1.0)
        val gapScore = ((1.05 - tailgatingMinThw) / 0.45).coerceIn(0.0, 1.0)
        return (0.42 + 0.28 * gapScore + 0.18 * durationScore).coerceIn(0.2, 0.94)
    }

    private fun buildTailgatingEvent(endMillis: Long): DrivingEvent {
        val duration = (endMillis - tailgatingStart) / 1000.0
        val minThw = if (tailgatingMinThw == Double.MAX_VALUE) 0.0 else tailgatingMinThw
        val severity = when {
            minThw < 0.6 -> EventSeverity.SEVERE
            minThw < 0.85 -> EventSeverity.MODERATE
            else -> EventSeverity.MILD
        }
        val distance = tailgatingMinDistance.takeIf { it != Double.MAX_VALUE }
        return DrivingEvent(
            id = nextId(EventType.TAILGATING, tailgatingStart),
            type = EventType.TAILGATING,
            startMillis = tailgatingStart,
            endMillis = endMillis,
            durationSeconds = duration,
            peakValue = minThw,
            severity = severity,
            confidence = tailgatingConfidence(endMillis),
            speedMps = lastSpeedMps,
            evidence = EventEvidence(
                peakValue = minThw,
                durationSeconds = duration,
                speedMps = lastSpeedMps,
                distanceMeters = distance,
                timeHeadwaySeconds = minThw,
                preEventTimeHeadwaySeconds = tailgatingEntryThw,
                postEventTimeHeadwaySeconds = tailgatingPostThw,
                reasons = buildList {
                    add("最小车距 %.2f 秒".format(java.util.Locale.CHINA, minThw))
                    distance?.let { add("最近约 %.1f 米".format(java.util.Locale.CHINA, it)) }
                    add("持续 %.1f 秒".format(java.util.Locale.CHINA, duration))
                },
            ),
        )
    }

    // ---------------------------------------------------------------------
    // Lane departure (vision)
    // ---------------------------------------------------------------------

    private fun detectLaneDeparture(sample: VehicleSample, vision: VisionSample?): DrivingEvent? {
        val lane = vision?.lane
        val now = sample.timestampMillis
        if (lane == null || lane.confidence < config.laneDepartureMinConfidence ||
            !lane.connected || lane.offsetMeters == null || sample.speedMps < config.minSpeedMps
        ) {
            if (laneActive && now - lastLaneTimestamp > 1_500L) {
                return closeLane(now)
            }
            return null
        }
        lastLaneTimestamp = now
        lane.laneWidthMeters?.let { if (it in 2.4..4.6) lastKnownLaneWidth = it }
        val offset = abs(lane.offsetMeters)
        val threshold = config.laneDepartureOffsetRatio * lastKnownLaneWidth
        val exitThreshold = config.laneDepartureExitRatio * lastKnownLaneWidth

        if (!laneActive) {
            val debounced = now - lastLaneEnd >= config.laneDepartureDebounceSeconds * 1000
            if (offset > threshold && debounced) {
                laneActive = true
                laneStart = now
                lanePeakOffset = offset
                laneEntrySpeed = sample.speedMps
                laneBelowExitSince = null
            }
            return null
        }

        if (offset > lanePeakOffset) lanePeakOffset = offset
        if (offset < exitThreshold) {
            if (laneBelowExitSince == null) laneBelowExitSince = now
            if (now - (laneBelowExitSince ?: now) > 500L) return closeLane(now)
        } else {
            laneBelowExitSince = null
        }
        return null
    }

    private fun closeLane(endMillis: Long): DrivingEvent? {
        if (!laneActive) return null
        laneActive = false
        lastLaneEnd = endMillis
        val duration = (endMillis - laneStart) / 1000.0
        if (duration < config.laneDepartureMinDurationSeconds) return null
        return buildLaneEvent(endMillis)
    }

    private fun laneConfidence(now: Long): Double {
        val duration = (now - laneStart) / 1000.0
        return (0.40 + 0.15 * (duration / 2.0).coerceIn(0.0, 1.0) +
            0.15 * ((lanePeakOffset - 1.0) / 1.0).coerceIn(0.0, 1.0)).coerceIn(0.2, 0.72)
    }

    private fun buildLaneEvent(endMillis: Long): DrivingEvent {
        val duration = (endMillis - laneStart) / 1000.0
        return DrivingEvent(
            id = nextId(EventType.LANE_DEPARTURE, laneStart),
            type = EventType.LANE_DEPARTURE,
            startMillis = laneStart,
            endMillis = endMillis,
            durationSeconds = duration,
            peakValue = lanePeakOffset,
            severity = if (lanePeakOffset > 1.2) EventSeverity.MODERATE else EventSeverity.MILD,
            confidence = laneConfidence(endMillis),
            speedMps = laneEntrySpeed,
            evidence = EventEvidence(
                peakValue = lanePeakOffset,
                durationSeconds = duration,
                speedMps = laneEntrySpeed,
                laneOffsetMeters = lanePeakOffset,
                reasons = listOf(
                    "最大偏离 %.2f 米".format(java.util.Locale.CHINA, lanePeakOffset),
                    "持续 %.1f 秒".format(java.util.Locale.CHINA, duration),
                    "无转向灯数据，仅作记录",
                ),
            ),
        )
    }

    private fun nextId(type: EventType, startMillis: Long): String {
        eventCounter++
        return "$idPrefix-${type.name.lowercase(java.util.Locale.ROOT)}-$startMillis-$eventCounter"
    }

    private companion object {
        /** Below this the model adds nothing; the threshold detector is already handling it. */
        const val MODEL_MIN_CONFIDENCE = 0.65
    }
}
