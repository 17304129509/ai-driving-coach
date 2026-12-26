package com.yujian.core.data.replay

import com.yujian.core.domain.model.*
import com.yujian.core.domain.replay.GapEvidence
import com.yujian.core.domain.replay.GapObservation
import com.yujian.core.domain.replay.GapOutcome
import com.yujian.core.domain.replay.GapRule
import com.yujian.core.domain.replay.ReplayEvidence
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

private const val MaxBytes = 24 * 1024 * 1024
private const val StepMs = 100L
private const val FeetToMeters = 0.3048

class RoadReplayValidationException(
    val field: String,
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

internal data class RoadReplay(val trip: AnalyzedTrip, val prompts: List<PromptRecord>)

private data class ReplayItem(
    val index: Int,
    val start: Long,
    val confirmed: Long,
    val end: Long,
    val speed: Double?,
    val gap: Double?,
    val headway: Double?,
    val evidence: ReplayEvidence,
    val decisionReason: String,
    val action: PromptAction,
    val timingReason: String,
)

private data class Episode(
    val first: Int,
    val confirmed: Int,
    var last: Int,
    val frame: Int,
    val track: Long,
    val lane: Long,
    val gap: GapEvidence,
    val action: PromptAction,
    val reason: String,
)

internal fun readRoadReplay(
    stream: InputStream,
    now: Long,
    ownerId: String = DriverProfile.DEFAULT_ID,
): RoadReplay {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val size = try {
            stream.read(buffer)
        } catch (error: Exception) {
            invalid("file", "无法读取回放文件", error)
        }
        if (size < 0) break
        if (output.size() + size > MaxBytes) invalid("file", "回放文件超过 24 MiB")
        output.write(buffer, 0, size)
    }
    val bytes = output.toByteArray()
    val root = try {
        JSONObject(bytes.toString(Charsets.UTF_8))
    } catch (error: Exception) {
        invalid("json", "JSON 语法错误", error)
    }
    return try {
        parseRoadReplay(root, bytes, now, ownerId)
    } catch (error: RoadReplayValidationException) {
        throw error
    } catch (error: Exception) {
        invalid("json", "回放文件内容无效", error)
    }
}

private fun parseRoadReplay(
    root: JSONObject,
    bytes: ByteArray,
    now: Long,
    ownerId: String,
): RoadReplay {
    val rule = GapRule()
    val format = root.requiredString("format")
    if (format != "yujian-road-replay") invalid("format", "格式标识不是 yujian-road-replay")
    val ruleVersion = root.requiredString("rule")
    if (ruleVersion != rule.version) invalid("rule", "不支持规则 $ruleVersion")
    val duration = root.requiredLong("duration_ms")
    if (duration !in 1..86_400_000) invalid("duration_ms", "时长超出允许范围")
    val title = root.label("title")
    val source = root.label("source")
    val model = root.label("model")
    val version = root.requiredInt("version")
    val (items, eligible) = when (version) {
        1 -> readVideo(root, duration, rule, source, model) to 0L
        2 -> readTrajectory(root, duration, rule, source, model)
        else -> invalid("version", "不支持这个回放文件版本")
    }
    val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    val id = if (ownerId == DriverProfile.DEFAULT_ID) "road-$hash" else "road-${ownerId}-$hash"
    val start = now - duration
    val events = items.map { item ->
        val interval = (item.end - item.start) / 1_000.0
        val heading = if (item.evidence.suspected) "疑似跟车距离不足" else "无法判断 · 待复核"
        DrivingEvent(
            id = "$id-${item.index}", type = EventType.TAILGATING,
            startMillis = start + item.start, endMillis = start + item.end,
            durationSeconds = interval, peakValue = item.headway ?: 0.0, severity = EventSeverity.MILD,
            confidence = 0.0, speedMps = item.speed ?: 0.0,
            evidence = EventEvidence(item.headway ?: 0.0, interval, item.speed ?: 0.0, item.gap, item.headway),
            explanation = EventExplanation(
                heading, item.decisionReason, "证据来源 · ${item.evidence.evidenceSource}",
                "这是公开道路回放记录。", "回看前车、速度与间距，再决定是否认可。",
                "研究规则 ${item.evidence.rule}",
            ),
            replay = item.evidence,
        )
    }
    val prompts = items.zip(events).map { (item, event) ->
        PromptRecord(
            "${event.id}-timing", id, event.id, event.type, TimingLevel.L0, item.action,
            if (item.action == PromptAction.DEFER) PromptChannel.CARD else PromptChannel.NONE,
            null, start + item.confirmed, item.timingReason,
        )
    }
    val trip = AnalyzedTrip(
        id, start, now, TripSource.PUBLIC_REPLAY, 0.0, duration / 1_000.0, 0.0, 0.0,
        events, emptyList(), emptyList(), emptyList(), VisionSummary.EMPTY, DataQuality.UNKNOWN,
        notes = title, eligibleFollowMs = eligible,
    )
    return RoadReplay(trip, prompts)
}

private fun readVideo(
    root: JSONObject,
    duration: Long,
    rule: GapRule,
    source: String,
    model: String,
): List<ReplayItem> {
    val frames = root.requiredArray("frames")
    val timeline = root.requiredArray("events")
    if (frames.length() == 0) invalid("frames", "回放不包含任何帧")
    if (timeline.length() > frames.length()) invalid("events", "事件数超过帧数")
    var previous = -1
    return List(timeline.length()) { position ->
        val row = timeline.objectAt(position, "events")
        val index = row.requiredInt("index")
        if (index <= previous || index >= frames.length()) {
            invalid("index", "第 ${position + 1} 个事件的 index 无效")
        }
        previous = index
        val frame = frames.objectAt(index, "frames")
        val number = row.requiredInt("frame_number")
        val stamp = row.requiredLong("timestamp_ms")
        val reason = row.label("reason", 500)
        val decision = row.requiredString("decision")
        val timing = row.requiredString("timing")
        if (number < 0) invalid("frame_number", "帧号不能为负")
        if (stamp !in 0..duration) invalid("timestamp_ms", "时间戳超出时长")
        if (frame.requiredInt("index") != index) invalid("index", "事件引用的帧序号不一致")
        if (frame.requiredInt("frame_number") != number) invalid("frame_number", "事件与帧的帧号不一致")
        if (frame.requiredLong("timestamp_ms") != stamp) invalid("timestamp_ms", "事件与帧的时间戳不一致")
        if (frame.requiredString("decision") != decision) invalid("decision", "事件与帧的 decision 不一致")
        if (frame.label("reason", 500) != reason) invalid("reason", "事件与帧的 reason 不一致")
        val suspected = when (decision) {
            "suspected" -> true
            "review" -> false
            else -> invalid("decision", "未知 decision：$decision")
        }
        if (suspected) {
            if (timing != "defer") invalid("timing", "疑似事件的 timing 应为 defer")
        } else if (timing != "silent") {
            invalid("timing", "待复核事件的 timing 应为 silent")
        }
        val speed = row.measure("speed_mps", 120.0)
        val gap = row.measure("gap_m", 1000.0)
        val headway = row.measure("headway_s", 1000.0)
        val track = row.optionalLong("track_id")
        val dataSource = row.label("evidence_source")
        if (suspected) {
            if (track == null) invalid("track_id", "疑似事件缺少前车 track_id")
            if (speed == null) invalid("speed_mps", "疑似事件缺少有效车速")
            if (gap == null) invalid("gap_m", "疑似事件缺少有效净间距")
            if (headway == null) invalid("headway_s", "疑似事件缺车头时距")
            val sameLane = row.requiredBoolean("same_lane_confirmed")
            val speedError = row.measure("speed_error_mps", 120.0)
                ?: invalid("speed_error_mps", "疑似事件缺少有效车速误差")
            val gapError = row.measure("gap_error_m", 1000.0)
                ?: invalid("gap_error_m", "疑似事件缺少有效距离误差")
            val sustained = row.requiredLong("sustained_ms")
            if (sustained < 0) invalid("sustained_ms", "持续时间不能为负")
            val assessment = rule.assess(
                GapObservation(
                    true, sameLane, speed, gap, dataSource,
                    dataSource, 0, speedError, gapError, sustained,
                ),
            )
            if (assessment.outcome != GapOutcome.SUSPECTED) {
                invalid("decision", "记录标为疑似，但不满足核验规则：${assessment.reason}")
            }
            if (!close(headway, assessment.headway)) {
                invalid("headway_s", "车头时距与速度、净间距不一致")
            }
        }
        val evidence = ReplayEvidence(
            number, model, source, rule.version, dataSource, row.preview(),
            suspected, row.measure("depth_m", 1000.0), track,
        )
        ReplayItem(
            index, stamp, stamp, stamp, speed, gap, headway, evidence, reason,
            if (suspected) PromptAction.DEFER else PromptAction.SILENT,
            if (suspected) "行程结束后回顾" else "证据不足，安静记录",
        )
    }
}

private fun readTrajectory(
    root: JSONObject,
    duration: Long,
    rule: GapRule,
    source: String,
    model: String,
): Pair<List<ReplayItem>, Long> {
    val sourceUrl = root.requiredString("source_url")
    if (sourceUrl != "https://data.transportation.gov/d/8ect-6jqj") {
        invalid("source_url", "来源地址不是受支持的 NGSIM 数据集")
    }
    val ego = root.requiredLong("ego_id")
    if (ego <= 0) invalid("ego_id", "本车 ego_id 必须为正数")
    val frames = root.requiredArray("frames")
    if (frames.length() !in 1..901) invalid("frames", "轨迹帧数超出允许范围")
    if (duration != frames.length() * StepMs) invalid("duration_ms", "时长与轨迹帧数不一致")
    val clockStart = frames.objectAt(0, "frames").requiredLong("global_time_ms")
    if (clockStart !in 1..10_000_000_000_000L) invalid("global_time_ms", "起始时间不在允许范围")
    val initialRule = rule.copy(minDurationMs = 0)
    val episodes = mutableListOf<Episode>()
    var active: Episode? = null
    var shortStart: Long? = null
    var stableStart = 0L
    var lastKey: Pair<Long, Long>? = null
    var lastNow: Long? = null
    var eligible = 0L
    for (index in 0 until frames.length()) {
        val row = frames.objectAt(index, "frames")
        val stamp = index * StepMs
        val frame = row.requiredInt("frame_number")
        if (frame < 0) invalid("frame_number", "帧号不能为负")
        if (row.requiredInt("index") != index) invalid("index", "轨迹索引与位置不一致")
        if (row.requiredLong("timestamp_ms") != stamp) invalid("timestamp_ms", "轨迹时间戳不连续")
        if (row.requiredLong("global_time_ms") != clockStart + stamp) {
            invalid("global_time_ms", "全局 time 与相对时间不一致")
        }
        val track = row.optionalLong("track_id")
        val lane = row.optionalLong("lane_id")
        val speed = row.measure("speed_mps", 120.0)
        val gap = row.measure("gap_m", 1000.0)
        val egoSpeedFt = row.measure("ego_speed_ft_s", 400.0)
        if (!close(speed, egoSpeedFt?.times(FeetToMeters))) {
            invalid(if (speed == null) "speed_mps" else "ego_speed_ft_s", "车速与英尺/秒换算不一致")
        }
        val sameLane = row.requiredBoolean("same_lane_confirmed")
        val key = if (sameLane) {
            if (track == null || track <= 0 || track == ego) invalid("track_id", "同车道前车 track_id 无效")
            if (lane == null || lane <= 0) invalid("lane_id", "同车道前车 lane_id 无效")
            if (row.requiredLong("lead_lane_id") != lane) invalid("lead_lane_id", "前车车道与本车车道不一致")
            if (row.requiredInt("lead_frame_number") != frame) invalid("lead_frame_number", "前车帧号与本车不一致")
            val difference = row.requiredDouble("lead_y_ft") - row.requiredDouble("ego_y_ft")
            val length = row.requiredDouble("lead_length_ft")
            if (!length.isFinite() || length <= 0) invalid("lead_length_ft", "前车长度无效")
            val reported = row.requiredDouble("reported_headway_ft")
            if (abs(difference - reported) > 0.2) invalid("reported_headway_ft", "车头位置差与数据车头间距不一致")
            if (gap == null || gap <= 0) invalid("gap_m", "同车道跟车缺少有效净间距")
            if (!close(gap, (difference - length) * FeetToMeters)) {
                invalid("gap_m", "净间距与两车位置、车长不一致")
            }
            lane to track
        } else {
            if (track != null) invalid("track_id", "未确认同车道时 track_id 应为空")
            if (gap != null) invalid("gap_m", "未确认同车道时 gap_m 应为空")
            null
        }
        if (key != lastKey) {
            stableStart = stamp
            shortStart = null
            active = null
        }
        lastKey = key
        val dataSource = row.label("evidence_source")
        if (row.requiredDouble("speed_error_mps") != 1.0) invalid("speed_error_mps", "车速误差不符")
        if (row.requiredDouble("gap_error_m") != 2.0) invalid("gap_error_m", "距离误差不符")
        val observation = GapObservation(sameLane, sameLane, speed, gap, dataSource, dataSource, 0, 1.0, 2.0, 0)
        val sample = initialRule.assess(observation)
        if (sample.headway != null && lane != null && lane in 1L..5L) eligible += StepMs
        shortStart = if (sample.outcome == GapOutcome.SUSPECTED) shortStart ?: stamp else null
        val sustained = shortStart?.let { stamp - it } ?: 0
        val evidence = GapEvidence(observation.copy(sustainedMs = sustained), rule)
        if (row.requiredLong("sustained_ms") != sustained) invalid("sustained_ms", "持续时间与轨迹不一致")
        if (!close(row.measure("headway_s", 1000.0), sample.headway)) {
            invalid("headway_s", "车头时距与车速、间距不一致")
        }
        val decision = row.requiredString("decision")
        val expectedDecision = when (evidence.assessment.outcome) {
            GapOutcome.SUSPECTED -> "suspected"
            GapOutcome.REVIEW -> "review"
            GapOutcome.OUTSIDE_RULE -> "outside"
        }
        if (decision != expectedDecision) invalid("decision", "decision 与核验结果不一致")
        if (evidence.assessment.outcome != GapOutcome.SUSPECTED) {
            active = null
            continue
        }
        if (active == null) {
            val (action, reason) = when {
                lastNow?.let { stamp - it < 20_000 } == true ->
                    PromptAction.SILENT to "距上次即时提示不足 20 秒"
                checkNotNull(lane) !in 1L..5L || stamp - stableStart < 2000 ->
                    PromptAction.DEFER to "同车道关系的稳定性或路段信息不足，行程后复盘"
                else -> PromptAction.NOW to "主线同车道前车连续稳定，回放中即时提示一次"
            }
            if (action == PromptAction.NOW) lastNow = stamp
            active = Episode(
                (checkNotNull(shortStart) / StepMs).toInt(), index, index, frame,
                checkNotNull(track), checkNotNull(lane), evidence, action, reason,
            )
            episodes += active
        }
        active.last = index
    }
    val timeline = root.requiredArray("events")
    if (timeline.length() != episodes.size) {
        invalid("events", "事件数量与轨迹核验结果不一致")
    }
    val items = episodes.mapIndexed { position, event ->
        val row = timeline.objectAt(position, "events")
        if (row.requiredInt("start_index") != event.first) invalid("start_index", "事件起点与轨迹不一致")
        if (row.requiredInt("index") != event.confirmed) invalid("index", "事件确认点与轨迹不一致")
        if (row.requiredInt("end_index") != event.last) invalid("end_index", "事件终点与轨迹不一致")
        if (row.requiredLong("timestamp_ms") != event.confirmed * StepMs) {
            invalid("timestamp_ms", "事件时间戳与确认帧不一致")
        }
        if (row.requiredInt("frame_number") != event.frame) invalid("frame_number", "事件帧号与确认帧不一致")
        if (row.requiredLong("track_id") != event.track) invalid("track_id", "事件前车 ID 与轨迹不一致")
        val timing = row.requiredString("timing")
        if (!timing.equals(event.action.name, ignoreCase = true)) invalid("timing", "事件时机与核验结果不一致")
        val obs = event.gap.observation
        val details = ReplayEvidence(
            event.frame, model, source, rule.version, obs.distanceSource, row.preview(),
            suspected = true, trackId = event.track, laneId = event.lane,
        )
        ReplayItem(
            event.confirmed, event.first * StepMs, event.confirmed * StepMs, event.last * StepMs,
            obs.speedMps, obs.distanceM, event.gap.assessment.headway, details, event.gap.assessment.reason,
            event.action, event.reason,
        )
    }
    return items to eligible
}

private fun invalid(field: String, message: String, cause: Throwable? = null): Nothing =
    throw RoadReplayValidationException(field, message, cause)

private inline fun <T> JSONObject.field(name: String, block: JSONObject.() -> T): T =
    try {
        block()
    } catch (error: RoadReplayValidationException) {
        throw error
    } catch (error: Exception) {
        invalid(name, "字段 $name 格式不正确", error)
    }

private fun JSONObject.requiredString(name: String): String {
    if (!has(name) || isNull(name)) invalid(name, "缺少字段 $name")
    return field(name) { getString(name) }
}

private fun JSONObject.requiredInt(name: String): Int {
    if (!has(name) || isNull(name)) invalid(name, "缺少字段 $name")
    return field(name) { getInt(name) }
}

private fun JSONObject.requiredLong(name: String): Long {
    if (!has(name) || isNull(name)) invalid(name, "缺少字段 $name")
    return field(name) { getLong(name) }
}

private fun JSONObject.requiredDouble(name: String): Double {
    if (!has(name) || isNull(name)) invalid(name, "缺少字段 $name")
    return field(name) { getDouble(name) }
}

private fun JSONObject.requiredBoolean(name: String): Boolean {
    if (!has(name) || isNull(name)) invalid(name, "缺少字段 $name")
    return field(name) { getBoolean(name) }
}

private fun JSONObject.requiredArray(name: String): JSONArray {
    if (!has(name) || isNull(name)) invalid(name, "缺少字段 $name")
    return field(name) { getJSONArray(name) }
}

private fun JSONArray.objectAt(index: Int, field: String): JSONObject =
    try {
        getJSONObject(index)
    } catch (error: Exception) {
        invalid(field, "第 ${index + 1} 项不是对象", error)
    }

private fun JSONObject.label(key: String, limit: Int = 180): String {
    val value = requiredString(key).trim()
    if (value.isEmpty()) invalid(key, "字段 $key 不能为空")
    if (value.length > limit) invalid(key, "字段 $key 过长")
    return value
}

private fun JSONObject.measure(key: String, maximum: Double): Double? {
    if (!has(key) || isNull(key)) return null
    val value = field(key) { getDouble(key) }
    if (!value.isFinite() || value !in 0.0..maximum) invalid(key, "字段 $key 超出范围")
    return value
}

private fun JSONObject.optionalLong(key: String): Long? {
    if (!has(key) || isNull(key)) return null
    return field(key) { getLong(key) }
}

private fun JSONObject.preview(): String {
    val encoded = requiredString("preview_jpeg")
    if (encoded.length !in 1..350_000) invalid("preview_jpeg", "预览图长度超出范围")
    val jpeg = try {
        Base64.getDecoder().decode(encoded)
    } catch (error: Exception) {
        invalid("preview_jpeg", "预览图不是有效 Base64", error)
    }
    if (jpeg.size <= 2 || jpeg[0].toInt() != -1 || jpeg[1].toInt() != -40) {
        invalid("preview_jpeg", "预览图不是有效 JPEG")
    }
    return encoded
}

private fun close(first: Double?, second: Double?) =
    if (first == null || second == null) first == second else abs(first - second) < 0.000001
