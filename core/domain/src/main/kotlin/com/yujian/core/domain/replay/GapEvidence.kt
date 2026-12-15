package com.yujian.core.domain.replay

enum class GapOutcome(val label: String) {
    SUSPECTED("疑似跟车距离不足"), REVIEW("无法判断 · 待复核"), OUTSIDE_RULE("未达到研究规则")
}

data class ConfidenceBreakdown(
    val detectorScore: Double? = null,
    val distanceErrorMeters: Double? = null,
    val sceneProbability: Double? = null,
    val acceptanceProbability: Double? = null,
)

data class GapObservation(
    val cameraAvailable: Boolean,
    val trackedSameLane: Boolean,
    val speedMps: Double?,
    val distanceM: Double?,
    val speedSource: String,
    val distanceSource: String,
    val timeOffsetMs: Long?,
    val speedUncertaintyMps: Double?,
    val distanceUncertaintyM: Double?,
    val sustainedMs: Long,
    val leadTrackId: Long? = null,
    val sameLaneBasis: String? = null,
    val calibrationCondition: String? = null,
    val modelVersion: String? = null,
    val fallbackReason: String? = null,
    val confidenceBreakdown: ConfidenceBreakdown? = null,
)

data class GapRule(
    val version: String = "THW-demo-0.1",
    val minSpeedMps: Double = 2.0,
    val thresholdSeconds: Double = 1.2,
    val reviewMarginSeconds: Double = 0.15,
    val maxOffsetMs: Long = 250,
    val maxSpeedUncertaintyMps: Double = 1.0,
    val maxDistanceUncertaintyM: Double = 2.0,
    val minDurationMs: Long = 1_500
) {
    fun assess(input: GapObservation): GapAssessment {
        val speed = input.speedMps
        val distance = input.distanceM
        val speedError = input.speedUncertaintyMps
        val distanceError = input.distanceUncertaintyM
        val offset = input.timeOffsetMs
        val qualityIssue = when {
            !input.cameraAvailable -> "镜头或测距链路不可用。"
            !input.trackedSameLane -> "无法确认持续跟踪的是同车道前车。"
            speed == null || !speed.isFinite() || speed <= minSpeedMps -> "速度未知或处于低速、静止范围。"
            distance == null || !distance.isFinite() || distance <= 0 -> "可用的前车距离缺失。"
            offset == null || offset !in -maxOffsetMs..maxOffsetMs -> "速度与距离的时间未对齐。"
            speedError == null || !speedError.isFinite() || speedError !in 0.0..maxSpeedUncertaintyMps ||
                speed - speedError <= minSpeedMps -> "速度误差未知或太大。"
            distanceError == null || !distanceError.isFinite() || distanceError !in 0.0..maxDistanceUncertaintyM ||
                distance <= distanceError -> "距离误差未知或太大。"
            else -> null
        }
        if (qualityIssue != null) return GapAssessment(GapOutcome.REVIEW, null, null, qualityIssue)
        checkNotNull(speed)
        checkNotNull(distance)
        checkNotNull(speedError)
        checkNotNull(distanceError)
        val thw = distance / speed
        val lower = (distance - distanceError) / (speed + speedError)
        val upper = (distance + distanceError) / (speed - speedError)
        val range = lower..upper
        val margin = reviewMarginSeconds
        return when {
            lower > thresholdSeconds + margin ->
                GapAssessment(GapOutcome.OUTSIDE_RULE, thw, range, "估计区间未满足短时距研究规则。")
            upper >= thresholdSeconds - margin ->
                GapAssessment(GapOutcome.REVIEW, thw, range, "估计值接近阈值，或误差区间跨过阈值。")
            input.sustainedMs < minDurationMs -> GapAssessment(GapOutcome.REVIEW, thw, range, "短时距线索持续时间不足。")
            else -> GapAssessment(GapOutcome.SUSPECTED, thw, range, "车速与距离已对齐，估计时距区间低于研究阈值，且短时距线索持续。")
        }
    }
}

data class GapAssessment(
    val outcome: GapOutcome, val headway: Double?, val estimateRange: ClosedFloatingPointRange<Double>?, val reason: String
)

data class GapEvidence(val observation: GapObservation, val rule: GapRule = GapRule()) {
    val assessment = rule.assess(observation)
}
