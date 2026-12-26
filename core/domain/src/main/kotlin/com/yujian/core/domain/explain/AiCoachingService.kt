package com.yujian.core.domain.explain

import com.yujian.core.domain.model.EventExplanation
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.RoadScene
import com.yujian.core.domain.model.TripSource
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.WeekFields
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Authorization switches for optional generative copy.
 * All online generation is OFF by default and strictly opt-in.
 */
data class AiFeatureFlags(
    val masterEnabled: Boolean = false,
    val eventExplanationEnabled: Boolean = false,
    val weeklyReportSummaryEnabled: Boolean = false,
)

enum class AiGenerationSource(val labelZh: String) {
    ONLINE_DEEPSEEK("DeepSeek 代理整理"),
    LOCAL_TEMPLATE("本地离线模板"),
    DISABLED_BY_USER("已关闭 AI 总结"),
}

enum class AiFallbackReason(val labelZh: String) {
    MASTER_DISABLED("AI 总开关已关闭"),
    FEATURE_DISABLED("该项 AI 生成开关未开启"),
    PROXY_UNCONFIGURED("未配置自建代理地址"),
    OFFLINE("当前离线，已回退本地模板"),
    TIMEOUT_2S("代理超时（>2 秒），已回退本地模板"),
    RATE_LIMITED("上游限流，已回退本地模板"),
    WEEKLY_QUOTA_EXHAUSTED("本周周报 AI 额度（1 次/周）已用完，已回退本地模板"),
    WHITELIST_VIOLATION("请求未通过隐私白名单校验"),
    SCHEMA_ERROR("返回格式异常，已回退本地模板"),
    LENGTH_OUT_OF_RANGE("返回字数超出约束，已回退本地模板"),
    FABRICATED_NUMBER("检测到未核实数字，已拒绝并回退本地模板"),
    UNCONFIRMED_REACTION("在未知反应条件下出现臆断表述，已回退本地模板"),
    SERVER_ERROR("代理服务暂不可用，已回退本地模板"),
}

/** Strictly whitelisted event facts: never carries video, images, GPS coordinates, trajectories, or names. */
data class EventExplanationFactPayload(
    val driverKey: String,
    val source: TripSource,
    val correctionVersion: Int,
    val eventType: EventType,
    val timeHeadwaySeconds: Double?,
    val timeToCollisionSeconds: Double?,
    val distanceMeters: Double?,
    val scene: RoadScene,
    val speedKph: Double?,
    val durationSeconds: Double,
    val peakValue: Double,
    val timeLabel: String?,
    val driverActionObserved: String?,
    val repeatedThisWeek: Int,
    val confidence: Double,
) {
    fun digest(): String = sha256(
        listOf(
            driverKey,
            source.name,
            correctionVersion,
            eventType.name,
            timeHeadwaySeconds?.let { "%.2f".format(Locale.US, it) } ?: "null",
            timeToCollisionSeconds?.let { "%.2f".format(Locale.US, it) } ?: "null",
            distanceMeters?.let { "%.1f".format(Locale.US, it) } ?: "null",
            scene.name,
            speedKph?.let { "%.1f".format(Locale.US, it) } ?: "null",
            "%.1f".format(Locale.US, durationSeconds),
            "%.2f".format(Locale.US, peakValue),
            timeLabel.orEmpty(),
            driverActionObserved ?: "null",
            repeatedThisWeek,
        ).joinToString("|"),
    )
}

data class PeriodStatsFact(
    val tripCount: Int,
    val distanceKm: Double,
    val totalEvents: Int,
    val relapseCount: Int,
    val resolvedCount: Int,
    val eventCountsByType: Map<EventType, Int> = emptyMap(),
    val sceneCounts: Map<RoadScene, Int> = emptyMap(),
    val validFollowingMinutes: Double = 0.0,
)

data class DesensitizedEventSample(
    val eventType: EventType,
    val scene: RoadScene,
    val timeLabel: String?,
    val speedKph: Double?,
    val timeHeadwaySeconds: Double?,
    val durationSeconds: Double,
)

/** Strictly whitelisted weekly report facts (capped at 20 samples, ~1500 token budget). */
data class WeeklyReportFactPayload(
    val driverKey: String,
    val source: TripSource,
    val periodDays: Int,
    val periodEndDate: String,
    val correctionVersion: Int,
    val currentStats: PeriodStatsFact,
    val previousStats: PeriodStatsFact?,
    val eventSamples: List<DesensitizedEventSample>,
    val resolvedHabits: List<String>,
    val driverGoal: String?,
) {
    init {
        require(periodDays in 1..30) { "periodDays must be within 1..30" }
    }

    fun cappedSamples(): List<DesensitizedEventSample> = eventSamples.take(MAX_SAMPLES)

    fun digest(): String = sha256(
        buildString {
            append(driverKey).append('|').append(source.name).append('|')
            append(periodDays).append('|').append(periodEndDate).append('|')
            append(correctionVersion).append('|')
            append(currentStats.tripCount).append(',').append("%.1f".format(Locale.US, currentStats.distanceKm)).append(',')
            append(currentStats.totalEvents).append(',').append(currentStats.relapseCount).append(',').append(currentStats.resolvedCount)
            append('|')
            previousStats?.let {
                append(it.tripCount).append(',').append(it.totalEvents).append(',').append(it.relapseCount)
            }
            append('|').append(resolvedHabits.joinToString(","))
            append('|').append(driverGoal.orEmpty())
            append('|').append(cappedSamples().size)
        },
    )

    companion object {
        const val MAX_SAMPLES = 20
    }
}

data class WeeklyReportSummary(
    val periodFacts: String,
    val comparisonToPrevious: String,
    val nextPeriodAction: String,
) {
    fun combinedVisibleLength(): Int =
        (periodFacts + comparisonToPrevious + nextPeriodAction).replace(Regex("\\s+"), "").length
}

data class ProxyEventResponse(
    val ok: Boolean,
    val whatHappened: String? = null,
    val why: String? = null,
    val whatYouDid: String? = null,
    val nextAction: String? = null,
    val modelVersion: String? = null,
    val cacheHit: Boolean = false,
    val fallbackReason: AiFallbackReason? = null,
)

data class ProxyWeeklyReportResponse(
    val ok: Boolean,
    val summary: WeeklyReportSummary? = null,
    val modelVersion: String? = null,
    val cacheHit: Boolean = false,
    val fallbackReason: AiFallbackReason? = null,
)

interface AiProxyTransport {
    fun requestEventExplanation(payload: EventExplanationFactPayload): ProxyEventResponse
    fun requestWeeklyReportSummary(payload: WeeklyReportFactPayload): ProxyWeeklyReportResponse
}

data class EventExplanationResult(
    val explanation: EventExplanation,
    val generationSource: AiGenerationSource,
    val cacheHit: Boolean,
    val fallbackReason: AiFallbackReason?,
    val modelVersion: String,
)

data class WeeklyReportSummaryResult(
    val summary: WeeklyReportSummary?,
    val generationSource: AiGenerationSource,
    val cacheHit: Boolean,
    val fallbackReason: AiFallbackReason?,
    val periodDays: Int,
    val modelVersion: String,
)

/**
 * Defense-in-depth client-side validator mirroring `proxy/validator.py`.
 * Rejects malformed outputs, out-of-range lengths, fabricated numbers, and unconfirmed reaction claims.
 */
object AiOutputValidator {
    private val numberRegex = Regex("(?<![A-Za-z_])\\d+(?:\\.\\d+)?")
    private val adviceConstants = setOf(0.0, 1.0, 2.0, 3.0, 5.0, 10.0, 20.0, 30.0, 40.0, 50.0, 60.0, 100.0, 120.0)
    private val unconfirmedClaims = listOf(
        "你及时松油",
        "你稳住了方向",
        "你随后减速",
        "你立刻踩了刹车",
        "你迅速修正了方向",
        "你平稳避让",
    )
    private val uncertaintyMarkers = listOf("无法确认", "未确认", "未知", "数据不足", "仅作记录", "无法判断")

    fun validateEvent(
        payload: EventExplanationFactPayload,
        whatHappened: String?,
        why: String?,
        whatYouDid: String?,
        nextAction: String?,
    ): AiFallbackReason? {
        if (whatHappened.isNullOrBlank() || why.isNullOrBlank() || whatYouDid.isNullOrBlank() || nextAction.isNullOrBlank()) {
            return AiFallbackReason.SCHEMA_ERROR
        }
        val len = (whatHappened + why + whatYouDid + nextAction).replace(Regex("\\s+"), "").length
        if (len !in 80..120) return AiFallbackReason.LENGTH_OUT_OF_RANGE

        val allowed = buildAllowedNumbers(
            payload.timeHeadwaySeconds,
            payload.timeToCollisionSeconds,
            payload.distanceMeters,
            payload.speedKph,
            payload.durationSeconds,
            payload.peakValue,
            payload.repeatedThisWeek.toDouble(),
            payload.confidence,
            payload.confidence * 100.0,
        )
        payload.timeLabel?.let { lbl ->
            numberRegex.findAll(lbl).forEach { allowed += it.value.toDouble() }
        }
        val factual = "$whatHappened $why $whatYouDid"
        if (hasUngroundedNumber(factual, allowed)) return AiFallbackReason.FABRICATED_NUMBER

        if (payload.driverActionObserved.isNullOrBlank() || payload.driverActionObserved.equals("unknown", true)) {
            if (unconfirmedClaims.any { it in whatYouDid } || uncertaintyMarkers.none { it in whatYouDid }) {
                return AiFallbackReason.UNCONFIRMED_REACTION
            }
        }
        return null
    }

    fun validateWeeklyReport(
        payload: WeeklyReportFactPayload,
        summary: WeeklyReportSummary?,
    ): AiFallbackReason? {
        if (summary == null ||
            summary.periodFacts.isBlank() ||
            summary.comparisonToPrevious.isBlank() ||
            summary.nextPeriodAction.isBlank()
        ) {
            return AiFallbackReason.SCHEMA_ERROR
        }
        if (summary.combinedVisibleLength() > 150) return AiFallbackReason.LENGTH_OUT_OF_RANGE

        val cur = payload.currentStats
        val prev = payload.previousStats
        val nums = mutableListOf<Double?>(
            payload.periodDays.toDouble(),
            cur.tripCount.toDouble(),
            cur.distanceKm,
            cur.totalEvents.toDouble(),
            cur.relapseCount.toDouble(),
            cur.resolvedCount.toDouble(),
            cur.validFollowingMinutes,
        )
        cur.eventCountsByType.values.forEach { nums += it.toDouble() }
        cur.sceneCounts.values.forEach { nums += it.toDouble() }
        if (prev != null) {
            nums += listOf(
                prev.tripCount.toDouble(),
                prev.distanceKm,
                prev.totalEvents.toDouble(),
                prev.relapseCount.toDouble(),
                prev.resolvedCount.toDouble(),
                abs(cur.totalEvents - prev.totalEvents).toDouble(),
                abs(cur.relapseCount - prev.relapseCount).toDouble(),
                abs(cur.tripCount - prev.tripCount).toDouble(),
            )
            prev.eventCountsByType.values.forEach { nums += it.toDouble() }
            prev.sceneCounts.values.forEach { nums += it.toDouble() }
        }
        val allowed = buildAllowedNumbers(*nums.toTypedArray())
        val factual = "${summary.periodFacts} ${summary.comparisonToPrevious}"
        if (hasUngroundedNumber(factual, allowed)) return AiFallbackReason.FABRICATED_NUMBER
        return null
    }

    private fun buildAllowedNumbers(vararg values: Double?): MutableSet<Double> {
        val set = mutableSetOf<Double>()
        for (v in values) {
            if (v != null && v.isFinite()) {
                set += v
                set += (v * 10.0).roundToInt() / 10.0
                set += (v * 100.0).roundToInt() / 100.0
                set += v.roundToInt().toDouble()
            }
        }
        return set
    }

    private fun hasUngroundedNumber(text: String, allowed: Set<Double>): Boolean {
        for (m in numberRegex.findAll(text)) {
            val v = m.value.toDoubleOrNull() ?: continue
            if (v in adviceConstants) continue
            val matched = allowed.any { ref -> abs(v - ref) <= maxOf(0.06, abs(ref) * 0.03) }
            if (!matched) return true
        }
        return false
    }
}

/**
 * Orchestrates optional online DeepSeek copy generation with strict opt-in gating,
 * 24-hour isolated caching, per-driver weekly quota, validation, and 100% offline fallback.
 *
 * Notice: this service ONLY generates wording and NEVER alters event detection,
 * severity, graduation status, or prompt timing decisions.
 */
class AiCoachingService(
    private val transport: AiProxyTransport? = null,
    private val localExplainer: EventExplainer = EventExplainer(),
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val cacheTtlMillis: Long = 24L * 3600L * 1000L,
) {
    private data class CachedItem<T>(val value: T, val modelVersion: String, val expiresAtMillis: Long)

    private val eventCache = mutableMapOf<String, CachedItem<EventExplanation>>()
    private val reportCache = mutableMapOf<String, CachedItem<WeeklyReportSummary>>()
    private val weeklyQuotaUsed = mutableMapOf<String, Int>()

    @Synchronized
    fun explainEvent(
        context: ExplanationContext,
        driverKey: String,
        source: TripSource,
        correctionVersion: Int,
        flags: AiFeatureFlags,
    ): EventExplanationResult {
        val localFallback = localExplainer.explain(context)
        if (!flags.masterEnabled) {
            return EventExplanationResult(
                explanation = localFallback,
                generationSource = AiGenerationSource.LOCAL_TEMPLATE,
                cacheHit = false,
                fallbackReason = AiFallbackReason.MASTER_DISABLED,
                modelVersion = LOCAL_EVENT_TEMPLATE_VERSION,
            )
        }
        if (!flags.eventExplanationEnabled) {
            return EventExplanationResult(
                explanation = localFallback,
                generationSource = AiGenerationSource.LOCAL_TEMPLATE,
                cacheHit = false,
                fallbackReason = AiFallbackReason.FEATURE_DISABLED,
                modelVersion = LOCAL_EVENT_TEMPLATE_VERSION,
            )
        }
        val proxy = transport ?: return EventExplanationResult(
            explanation = localFallback,
            generationSource = AiGenerationSource.LOCAL_TEMPLATE,
            cacheHit = false,
            fallbackReason = AiFallbackReason.PROXY_UNCONFIGURED,
            modelVersion = LOCAL_EVENT_TEMPLATE_VERSION,
        )

        val event = context.event
        val actionObserved = when {
            context.postTimeHeadwaySeconds != null && context.postTimeHeadwaySeconds > 1.4 -> "released_throttle_recovered_gap"
            context.laneStable == true -> "lane_kept_stable"
            context.laneStable == false -> "lateral_correction_observed"
            else -> null
        }
        val payload = EventExplanationFactPayload(
            driverKey = driverKey,
            source = source,
            correctionVersion = correctionVersion,
            eventType = event.type,
            timeHeadwaySeconds = event.evidence.timeHeadwaySeconds,
            timeToCollisionSeconds = event.evidence.timeToCollisionSeconds,
            distanceMeters = event.evidence.distanceMeters,
            scene = context.scene,
            speedKph = event.speedMps.takeIf { it > 0.0 }?.let { it * 3.6 },
            durationSeconds = event.durationSeconds,
            peakValue = event.peakValue,
            timeLabel = context.timeLabel,
            driverActionObserved = actionObserved,
            repeatedThisWeek = context.repeatedThisWeek,
            confidence = event.confidence,
        )

        val now = clockMillis()
        val cacheKey = "evt|$driverKey|${source.name}|cv$correctionVersion|${payload.digest()}"
        eventCache[cacheKey]?.let { cached ->
            if (now < cached.expiresAtMillis) {
                return EventExplanationResult(
                    explanation = cached.value,
                    generationSource = AiGenerationSource.ONLINE_DEEPSEEK,
                    cacheHit = true,
                    fallbackReason = null,
                    modelVersion = cached.modelVersion,
                )
            } else {
                eventCache.remove(cacheKey)
            }
        }

        val resp = runCatching { proxy.requestEventExplanation(payload) }.getOrElse {
            return EventExplanationResult(
                explanation = localFallback,
                generationSource = AiGenerationSource.LOCAL_TEMPLATE,
                cacheHit = false,
                fallbackReason = AiFallbackReason.OFFLINE,
                modelVersion = LOCAL_EVENT_TEMPLATE_VERSION,
            )
        }
        if (!resp.ok) {
            return EventExplanationResult(
                explanation = localFallback,
                generationSource = AiGenerationSource.LOCAL_TEMPLATE,
                cacheHit = false,
                fallbackReason = resp.fallbackReason ?: AiFallbackReason.SERVER_ERROR,
                modelVersion = LOCAL_EVENT_TEMPLATE_VERSION,
            )
        }
        val validationError = AiOutputValidator.validateEvent(
            payload,
            resp.whatHappened,
            resp.why,
            resp.whatYouDid,
            resp.nextAction,
        )
        if (validationError != null) {
            return EventExplanationResult(
                explanation = localFallback,
                generationSource = AiGenerationSource.LOCAL_TEMPLATE,
                cacheHit = false,
                fallbackReason = validationError,
                modelVersion = LOCAL_EVENT_TEMPLATE_VERSION,
            )
        }

        val merged = localFallback.copy(
            whatHappened = resp.whatHappened!!.trim(),
            why = resp.why!!.trim(),
            whatYouDid = resp.whatYouDid!!.trim(),
            nextAction = resp.nextAction!!.trim(),
        )
        val mv = resp.modelVersion ?: "deepseek-chat"
        eventCache[cacheKey] = CachedItem(merged, mv, now + cacheTtlMillis)
        return EventExplanationResult(
            explanation = merged,
            generationSource = AiGenerationSource.ONLINE_DEEPSEEK,
            cacheHit = resp.cacheHit,
            fallbackReason = null,
            modelVersion = mv,
        )
    }

    @Synchronized
    fun summarizeWeeklyReport(
        payload: WeeklyReportFactPayload,
        flags: AiFeatureFlags,
    ): WeeklyReportSummaryResult {
        // When master switch or weekly AI summary is OFF: ZERO requests and NEVER return cached text!
        if (!flags.masterEnabled) {
            return WeeklyReportSummaryResult(
                summary = null,
                generationSource = AiGenerationSource.DISABLED_BY_USER,
                cacheHit = false,
                fallbackReason = AiFallbackReason.MASTER_DISABLED,
                periodDays = payload.periodDays,
                modelVersion = "disabled",
            )
        }
        if (!flags.weeklyReportSummaryEnabled) {
            return WeeklyReportSummaryResult(
                summary = null,
                generationSource = AiGenerationSource.DISABLED_BY_USER,
                cacheHit = false,
                fallbackReason = AiFallbackReason.FEATURE_DISABLED,
                periodDays = payload.periodDays,
                modelVersion = "disabled",
            )
        }

        val localTemplate = buildLocalWeeklyTemplate(payload)
        val proxy = transport ?: return WeeklyReportSummaryResult(
            summary = localTemplate,
            generationSource = AiGenerationSource.LOCAL_TEMPLATE,
            cacheHit = false,
            fallbackReason = AiFallbackReason.PROXY_UNCONFIGURED,
            periodDays = payload.periodDays,
            modelVersion = LOCAL_REPORT_TEMPLATE_VERSION,
        )

        val now = clockMillis()
        val cacheKey = "rep|${payload.driverKey}|${payload.source.name}|p${payload.periodDays}|cv${payload.correctionVersion}|${payload.digest()}"
        reportCache[cacheKey]?.let { cached ->
            if (now < cached.expiresAtMillis) {
                return WeeklyReportSummaryResult(
                    summary = cached.value,
                    generationSource = AiGenerationSource.ONLINE_DEEPSEEK,
                    cacheHit = true,
                    fallbackReason = null,
                    periodDays = payload.periodDays,
                    modelVersion = cached.modelVersion,
                )
            } else {
                reportCache.remove(cacheKey)
            }
        }

        val weekKey = "${payload.driverKey}|${isoWeekKey(now)}"
        if ((weeklyQuotaUsed[weekKey] ?: 0) >= 1) {
            return WeeklyReportSummaryResult(
                summary = localTemplate,
                generationSource = AiGenerationSource.LOCAL_TEMPLATE,
                cacheHit = false,
                fallbackReason = AiFallbackReason.WEEKLY_QUOTA_EXHAUSTED,
                periodDays = payload.periodDays,
                modelVersion = LOCAL_REPORT_TEMPLATE_VERSION,
            )
        }

        val resp = runCatching { proxy.requestWeeklyReportSummary(payload) }.getOrElse {
            return WeeklyReportSummaryResult(
                summary = localTemplate,
                generationSource = AiGenerationSource.LOCAL_TEMPLATE,
                cacheHit = false,
                fallbackReason = AiFallbackReason.OFFLINE,
                periodDays = payload.periodDays,
                modelVersion = LOCAL_REPORT_TEMPLATE_VERSION,
            )
        }
        if (!resp.ok) {
            return WeeklyReportSummaryResult(
                summary = localTemplate,
                generationSource = AiGenerationSource.LOCAL_TEMPLATE,
                cacheHit = false,
                fallbackReason = resp.fallbackReason ?: AiFallbackReason.SERVER_ERROR,
                periodDays = payload.periodDays,
                modelVersion = LOCAL_REPORT_TEMPLATE_VERSION,
            )
        }

        val valErr = AiOutputValidator.validateWeeklyReport(payload, resp.summary)
        if (valErr != null) {
            return WeeklyReportSummaryResult(
                summary = localTemplate,
                generationSource = AiGenerationSource.LOCAL_TEMPLATE,
                cacheHit = false,
                fallbackReason = valErr,
                periodDays = payload.periodDays,
                modelVersion = LOCAL_REPORT_TEMPLATE_VERSION,
            )
        }

        val validSummary = resp.summary!!
        val mv = resp.modelVersion ?: "deepseek-chat"
        weeklyQuotaUsed[weekKey] = (weeklyQuotaUsed[weekKey] ?: 0) + 1
        reportCache[cacheKey] = CachedItem(validSummary, mv, now + cacheTtlMillis)
        return WeeklyReportSummaryResult(
            summary = validSummary,
            generationSource = AiGenerationSource.ONLINE_DEEPSEEK,
            cacheHit = resp.cacheHit,
            fallbackReason = null,
            periodDays = payload.periodDays,
            modelVersion = mv,
        )
    }

    fun buildLocalWeeklyTemplate(payload: WeeklyReportFactPayload): WeeklyReportSummary {
        val cur = payload.currentStats
        val prev = payload.previousStats
        val facts = "近 ${payload.periodDays} 天完成 ${cur.tripCount} 次行程（约 ${"%.1f".format(Locale.CHINA, cur.distanceKm)} 公里），记录 ${cur.totalEvents} 次事件，复发 ${cur.relapseCount} 次，已改正 ${cur.resolvedCount} 项。"
        val cmp = when {
            prev == null || prev.tripCount == 0 -> "上期暂无可比记录，本期作为后续复发对照参考。"
            cur.totalEvents < prev.totalEvents -> "相比上期 ${prev.totalEvents} 次事件减少 ${prev.totalEvents - cur.totalEvents} 次，整体呈改善趋势。"
            cur.totalEvents > prev.totalEvents -> "相比上期 ${prev.totalEvents} 次事件增加 ${cur.totalEvents - prev.totalEvents} 次，建议重点回看复发场景。"
            else -> "与上期 ${prev.totalEvents} 次事件持平，可继续保持稳定节奏。"
        }
        val next = payload.driverGoal?.takeIf { it.isNotBlank() }?.take(36)
            ?: "下期优先在高频场景提前松油，保持 2 秒安全车距。"
        return WeeklyReportSummary(facts, cmp, next)
    }

    private fun isoWeekKey(millis: Long): String {
        val zdt = Instant.ofEpochMilli(millis).atOffset(ZoneOffset.UTC)
        val wf = WeekFields.ISO
        val week = zdt.get(wf.weekOfWeekBasedYear())
        val year = zdt.get(wf.weekBasedYear())
        return "%04d-W%02d".format(Locale.US, year, week)
    }

    companion object {
        const val LOCAL_EVENT_TEMPLATE_VERSION = "local-event-template-1.0"
        const val LOCAL_REPORT_TEMPLATE_VERSION = "local-report-template-1.0"
    }
}

private fun sha256(input: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }
}
