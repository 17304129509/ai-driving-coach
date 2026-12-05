package com.yujian.core.domain.profile

import com.yujian.core.domain.model.AnalyzedTrip
import com.yujian.core.domain.model.DrivingEvent
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.FocusHabit
import com.yujian.core.domain.model.HabitCard
import com.yujian.core.domain.model.HabitConfig
import com.yujian.core.domain.model.HabitPortfolio
import com.yujian.core.domain.model.HabitProfile
import com.yujian.core.domain.model.HabitTrigger
import com.yujian.core.domain.model.HabitType
import com.yujian.core.domain.model.MathUtils
import com.yujian.core.domain.model.RoadScene
import com.yujian.core.domain.model.TrendDirection
import com.yujian.core.domain.model.TrendSummary
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

data class HabitBuildInput(
    val trips: List<AnalyzedTrip>,
    val nowMillis: Long,
    val existingFocus: FocusHabit? = null,
    val windowDays: Int = 28,
)

/**
 * Builds a habit portfolio from analysed trips.
 *
 * The design follows the product constraint: one habit is worked on at a time.
 * Everything else is still measured and explained, but marked as "record only".
 * Strength (how entrenched) and confidence (how much data) are kept separate so a
 * single bad trip does not look like a habit.
 */
class HabitProfiler(
    private val config: HabitConfig = HabitConfig(),
    private val zoneId: ZoneId = ZoneId.systemDefault(),
) {
    fun build(input: HabitBuildInput): HabitPortfolio {
        val windowStart = input.nowMillis - input.windowDays.toLong() * 86_400_000L
        val trips = input.trips
            .filter { it.endedAtMillis >= windowStart }
            .filter { it.durationSeconds > 30 && it.distanceKm > 0.1 }
        if (trips.isEmpty()) {
            return HabitPortfolio(
                generatedAtMillis = input.nowMillis,
                habits = emptyList(),
                focus = null,
                tripCount = 0,
                distanceKm = 0.0,
                windowDays = input.windowDays,
            )
        }

        val totalKm = trips.sumOf { it.distanceKm }
        val dataScore = trips.map { it.dataQuality.score }.average().takeIf { it.isFinite() } ?: 0.0
        val events = trips.flatMap { it.events }.filter { !it.corrected }

        val habits = HabitType.entries.mapNotNull { type ->
            buildHabit(type, trips, events, totalKm, dataScore, input.nowMillis)
        }.sortedByDescending { it.strength * it.type.actionability }

        val focus = selectFocus(habits, input)
        return HabitPortfolio(
            generatedAtMillis = input.nowMillis,
            habits = habits,
            focus = focus,
            tripCount = trips.size,
            distanceKm = totalKm,
            windowDays = input.windowDays,
        )
    }

    private fun buildHabit(
        type: HabitType,
        trips: List<AnalyzedTrip>,
        allEvents: List<DrivingEvent>,
        totalKm: Double,
        dataScore: Double,
        nowMillis: Long,
    ): HabitProfile? {
        val events = allEvents.filter { it.type == type.eventType }
        val tripCount = trips.size
        val tripsWithEvent = trips.count { trip -> trip.events.any { it.type == type.eventType && !it.corrected } }
        val rate = if (totalKm >= 0.5) events.size / totalKm * 100.0 else 0.0

        val dataConfidence = buildConfidence(type, trips, events, totalKm, dataScore)
        val frequencyScore = 1.0 - exp(-rate / type.referenceRatePer100Km)
        val consistency = MathUtils.wilsonLowerBound(tripsWithEvent, tripCount, z = 1.2)
        val lastEventAt = events.maxOfOrNull { it.endMillis }
        val daysSinceLast = lastEventAt?.let { max(0.0, (nowMillis - it) / 86_400_000.0) } ?: 28.0
        val recency = exp(-daysSinceLast / 14.0)
        val strength = (100.0 * (0.50 * frequencyScore + 0.30 * consistency + 0.20 * recency))
            .coerceIn(0.0, 100.0)

        val triggers = buildTriggers(events)
        val baseline = baselineFor(type, trips, events)
        val trend = trendFor(type, trips, nowMillis)
        val dominantScene = triggers.firstOrNull()?.scene
        val card = buildCard(type, dominantScene, triggers, baseline)

        val oneLiner = when {
            dataConfidence < 0.3 -> "样本还少，先记录几次再下结论。"
            events.isEmpty() -> "近 ${inputWindowDays()} 天没有出现，保持住。"
            triggers.isNotEmpty() -> "每 100 公里 ${oneDecimal(rate)} 次，主要集中在${triggers.first().label}。"
            else -> "每 100 公里 ${oneDecimal(rate)} 次。"
        }

        return HabitProfile(
            type = type,
            title = titleFor(type, dominantScene),
            oneLiner = oneLiner,
            strength = strength,
            confidence = dataConfidence,
            ratePer100Km = rate,
            eventCount = events.size,
            tripCount = tripsWithEvent.coerceAtLeast(0),
            distanceKm = totalKm,
            baselineValue = baseline.value,
            baselineLabel = baseline.label,
            triggers = triggers,
            trend = trend,
            lastEventAtMillis = lastEventAt,
            card = card,
        )
    }

    private fun inputWindowDays(): Int = config.windowDays

    private fun buildConfidence(
        type: HabitType,
        trips: List<AnalyzedTrip>,
        events: List<DrivingEvent>,
        totalKm: Double,
        dataScore: Double,
    ): Double {
        val sample = (totalKm / 45.0).coerceIn(0.0, 1.0)
        val eventSample = (events.size / 8.0).coerceIn(0.0, 1.0)
        val visionCoverage = if (type == HabitType.TAILGATING || type == HabitType.LANE_DEPARTURE) {
            trips.map { trip ->
                if (trip.visionSummary.framesAnalyzed > 0) {
                    (trip.visionSummary.laneFrameRatio * 0.5 + trip.visionSummary.leadFrameRatio * 0.5).coerceIn(0.0, 1.0)
                } else {
                    0.0
                }
            }.average().takeIf { it.isFinite() } ?: 0.0
        } else {
            1.0
        }
        val base = 0.50 * dataScore + 0.30 * sample + 0.20 * eventSample
        val sampleCap = when {
            totalKm < 5.0 -> 0.25
            totalKm < 15.0 -> 0.45
            trips.size < 2 -> 0.35
            else -> 1.0
        }
        return (base * (0.70 + 0.30 * visionCoverage) * sampleCap).coerceIn(0.0, 1.0)
    }

    private fun buildTriggers(events: List<DrivingEvent>): List<HabitTrigger> {
        if (events.isEmpty()) return emptyList()
        val grouped = events.groupBy { event ->
            val scene = event.scene.takeIf { it != RoadScene.UNKNOWN }?.labelZh ?: "路型未知"
            val bucket = timeBucket(event.startMillis)
            "$bucket · $scene"
        }
        return grouped.entries
            .map { (label, group) ->
                val first = group.first()
                HabitTrigger(
                    label = label,
                    count = group.size,
                    share = group.size.toDouble() / events.size,
                    scene = first.scene,
                    timeBucket = timeBucket(first.startMillis),
                )
            }
            .sortedByDescending { it.count }
            .take(3)
    }

    private fun timeBucket(timestampMillis: Long): String {
        val hour = Instant.ofEpochMilli(timestampMillis).atZone(zoneId).hour
        return when (hour) {
            in 6..8 -> "早高峰"
            in 9..16 -> "白天"
            in 17..19 -> "晚高峰"
            in 20..23, in 0..5 -> "夜间"
            else -> "平峰"
        }
    }

    private data class Baseline(val value: Double?, val label: String)

    private fun baselineFor(
        type: HabitType,
        trips: List<AnalyzedTrip>,
        events: List<DrivingEvent>,
    ): Baseline {
        return when (type) {
            HabitType.TAILGATING -> {
                val medians = trips.mapNotNull { it.visionSummary.medianTimeHeadwaySeconds }
                    .filter { it > 0.2 && it < 6.0 }
                val value = if (medians.isEmpty()) null else MathUtils.median(medians)
                Baseline(
                    value,
                    value?.let { "你平时跟车约 ${oneDecimal(it)} 秒，事件线是 1.0 秒" } ?: "视觉数据还不够，暂无个人基线",
                )
            }
            HabitType.HARSH_BRAKE -> {
                val value = events.takeIf { it.isNotEmpty() }?.map { abs(it.peakValue) }?.let { MathUtils.median(it) }
                Baseline(
                    value,
                    value?.let { "你平时的急刹峰值约 ${twoDecimals(it / 9.80665)}g" } ?: "还没有足够的急刹样本",
                )
            }
            HabitType.HARSH_CORNER -> {
                val value = events.takeIf { it.isNotEmpty() }?.map { abs(it.peakValue) }?.let { MathUtils.median(it) }
                Baseline(
                    value,
                    value?.let { "你平时的急转横向约 ${twoDecimals(it / 9.80665)}g" } ?: "还没有足够的急转样本",
                )
            }
            HabitType.HARSH_ACCEL -> {
                val value = events.takeIf { it.isNotEmpty() }?.map { abs(it.peakValue) }?.let { MathUtils.median(it) }
                Baseline(
                    value,
                    value?.let { "你平时的急加速峰值约 ${twoDecimals(it / 9.80665)}g" } ?: "还没有足够的急加速样本",
                )
            }
            HabitType.LANE_DEPARTURE -> {
                val value = events.takeIf { it.isNotEmpty() }?.map { abs(it.peakValue) }?.let { MathUtils.median(it) }
                Baseline(
                    value,
                    value?.let { "你平时偏离到 ${oneDecimal(it)} 米才回正" } ?: "还没有足够的车道样本",
                )
            }
        }
    }

    private fun trendFor(
        type: HabitType,
        trips: List<AnalyzedTrip>,
        nowMillis: Long,
    ): TrendSummary {
        val midpoint = nowMillis - 14L * 86_400_000L
        val recent = trips.filter { it.endedAtMillis >= midpoint }
        val previous = trips.filter { it.endedAtMillis < midpoint }
        val recentKm = recent.sumOf { it.distanceKm }
        val previousKm = previous.sumOf { it.distanceKm }
        if (recentKm < 5.0 || previousKm < 5.0 || recent.size < config.minimumTripsForTrend &&
            previous.size < config.minimumTripsForTrend
        ) {
            return TrendSummary(
                direction = TrendDirection.UNKNOWN,
                percentChange = null,
                confidence = ((recentKm + previousKm) / 60.0).coerceIn(0.0, 0.5),
                description = "两周数据还不够，先把趋势留到下周。",
            )
        }
        fun rate(list: List<AnalyzedTrip>, km: Double): Double {
            val count = list.sumOf { trip -> trip.events.count { it.type == type.eventType && !it.corrected } }
            return count / km * 100.0
        }
        val recentRate = rate(recent, recentKm)
        val previousRate = rate(previous, previousKm)
        val change = if (previousRate < 1e-6) {
            if (recentRate < 1e-6) 0.0 else 1.0
        } else {
            (recentRate - previousRate) / previousRate
        }
        val direction = when {
            abs(change) < 0.10 -> TrendDirection.STABLE
            change < 0 -> TrendDirection.IMPROVING
            else -> TrendDirection.WORSENING
        }
        val confidence = ((recentKm + previousKm) / 50.0).coerceIn(0.0, 1.0)
        val description = when (direction) {
            TrendDirection.IMPROVING ->
                "近两周 ${oneDecimal(recentRate)} 次/百公里，前两周 ${oneDecimal(previousRate)} 次，下降了 ${"%.0f".format(abs(change) * 100)}%。"
            TrendDirection.WORSENING ->
                "近两周 ${oneDecimal(recentRate)} 次/百公里，比前两周的 ${oneDecimal(previousRate)} 次更高。"
            TrendDirection.STABLE ->
                "近两周 ${oneDecimal(recentRate)} 次/百公里，与前两周基本持平。"
            TrendDirection.UNKNOWN -> "数据还不够。"
        }
        return TrendSummary(direction, change * 100.0, confidence, description)
    }

    private fun selectFocus(habits: List<HabitProfile>, input: HabitBuildInput): FocusHabit? {
        val type = HabitType.TAILGATING
        val habit = habits.firstOrNull { it.type == type } ?: return null
        if (habit.confidence < config.minimumConfidence) return null
        val existing = input.existingFocus
        if (existing != null && existing.type == type) {
            val ageDays = (input.nowMillis - existing.startedAtMillis) / 86_400_000.0
            if (ageDays < config.focusCooldownDays) {
                return existing.copy(
                    baselineRatePer100Km = existing.baselineRatePer100Km,
                    targetRatePer100Km = existing.targetRatePer100Km,
                )
            }
        }
        val baselineRate = habit.ratePer100Km
        val targetRate = max(2.0, baselineRate * 0.70)
        val targetText = if (habit.eventCount > 0) {
            "四周内把跟车过近从每百公里 ${oneDecimal(baselineRate)} 次降到 ${oneDecimal(targetRate)} 次"
        } else {
            "四周内保持每百公里不超过 ${oneDecimal(targetRate)} 次"
        }
        val scene = habit.triggers.firstOrNull()?.scene
        val practice = when (scene) {
            RoadScene.RAMP -> "本周有匝道时，每次进弯前默念「松油—两秒」，行程结束看一眼事件卡。"
            RoadScene.CONGESTION -> "本周堵车时，前车动了先默数一秒再跟，不用刹车补距离。"
            RoadScene.HIGHWAY -> "本周上高速后，把 2 秒车距当成默认值，前车尾灯亮就松油。"
            else -> "本周每次前车减速，先松油，把车距留到 2 秒。"
        }
        return FocusHabit(
            type = type,
            startedAtMillis = input.nowMillis,
            targetText = targetText,
            practiceText = practice,
            baselineRatePer100Km = baselineRate,
            targetRatePer100Km = targetRate,
        )
    }

    private fun titleFor(type: HabitType, scene: RoadScene?): String = when (type) {
        HabitType.TAILGATING -> when (scene) {
            RoadScene.RAMP -> "匝道跟车过近"
            RoadScene.CONGESTION -> "拥堵跟车过近"
            RoadScene.HIGHWAY -> "高速跟车过近"
            else -> "跟车过近"
        }
        else -> type.labelZh
    }

    private fun buildCard(
        type: HabitType,
        scene: RoadScene?,
        triggers: List<HabitTrigger>,
        baseline: Baseline,
    ): HabitCard {
        val triggerText = if (triggers.isEmpty()) {
            "还没有足够的事件来定位触发场景。"
        } else {
            "主要发生在${triggers.first().label}（占 ${"%.0f".format(triggers.first().share * 100)}%）。"
        }
        return when (type) {
            HabitType.TAILGATING -> {
                val ifThen = when (scene) {
                    RoadScene.HIGHWAY -> "如果 看到前车尾灯，那么 先松油，把车距留到 2 秒。"
                    RoadScene.CONGESTION -> "如果 前车动了，那么 先默数一秒再跟，别用刹车补距离。"
                    RoadScene.INTERSECTION -> "如果 接近路口，那么 提前松油，把车距留到 2 秒。"
                    else -> "如果 前方进入匝道/前车减速，那么 提前 2 秒松油，把车距留到 2 秒。"
                }
                val practice = when (scene) {
                    RoadScene.HIGHWAY -> "本周上高速后，把 2 秒车距当成默认值，前车尾灯亮就松油。"
                    RoadScene.CONGESTION -> "本周堵车时，前车动了先默数一秒再跟，不用刹车补距离。"
                    RoadScene.INTERSECTION -> "本周每次接近路口，提前 100 米松油，把车距留到 2 秒。"
                    else -> "本周遇到 3 次匝道，每次进弯前默念「松油—两秒」。"
                }
                HabitCard(
                    title = titleFor(type, scene),
                    trigger = triggerText,
                    oldRoutine = "前车减速时，你先跟到一秒内，再靠刹车把距离补回来。",
                    replacement = "前车减速或进弯前先松油，把车距留到 2 秒。",
                    ifThenPlan = ifThen,
                    practice = practice,
                )
            }
            HabitType.HARSH_BRAKE -> HabitCard(
                title = "急刹",
                trigger = triggerText,
                oldRoutine = "等到距离缩短才踩刹车，减速被压到最后一刻。",
                replacement = "看到前车刹车灯先松油，脚放刹车上，把减速分成两段。",
                ifThenPlan = "如果 看到前车刹车灯，那么 先松油，脚放刹车上，再决定刹多重。",
                practice = "本周每次看到前车刹车灯，先松油一秒，再看距离。",
            )
            HabitType.HARSH_CORNER -> HabitCard(
                title = "急转",
                trigger = triggerText,
                oldRoutine = "带着主路速度进弯，弯中再补方向。",
                replacement = "进弯前完成减速，弯中只保持方向。",
                ifThenPlan = "如果 前方是匝道弯，那么 进弯前把速度降下来，弯中不补油。",
                practice = "本周每个匝道弯，进弯前松油一次，感受车身有没有多余侧倾。",
            )
            HabitType.LANE_DEPARTURE -> HabitCard(
                title = "车道偏离",
                trigger = triggerText,
                oldRoutine = "注意力被其他事情带走，压到边线才发现。",
                replacement = "长途每 2 小时休息，变道前提前 2 秒看后视镜。",
                ifThenPlan = "如果 连续驾驶超过 2 小时，那么 找服务区休息 10 分钟。",
                practice = "本周长途前设一个 2 小时休息提醒。",
            )
            HabitType.HARSH_ACCEL -> HabitCard(
                title = "急加速",
                trigger = triggerText,
                oldRoutine = "并线或起步时想快点跟上，油门一次给到底。",
                replacement = "把油门分两段给，先建立速度，再跟上节奏。",
                ifThenPlan = "如果 要并线或起步，那么 先给一半油门，确认空间后再补。",
                practice = "本周起步时刻意把油门分两段，感受乘客有没有被推一下。",
            )
        }.let { card ->
            if (baseline.value == null) card else card.copy(trigger = card.trigger + " " + baseline.label + "。")
        }
    }

    private fun oneDecimal(value: Double): String = String.format(Locale.CHINA, "%.1f", value)

    private fun twoDecimals(value: Double): String = String.format(Locale.CHINA, "%.2f", value)
}
