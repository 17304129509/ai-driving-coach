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
import org.json.JSONObject
import kotlin.math.abs

private const val MaxBytes = 24 * 1024 * 1024
private const val StepMs = 100L
private const val FeetToMeters = 0.3048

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

internal fun readRoadReplay(stream: InputStream, now: Long): RoadReplay {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val size = stream.read(buffer)
        if (size < 0) break
        require(output.size() + size <= MaxBytes) { "回放文件超过 24 MiB" }
        output.write(buffer, 0, size)
    }
    val bytes = output.toByteArray()
    val root = JSONObject(bytes.toString(Charsets.UTF_8))
    val rule = GapRule()
    require(root.getString("format") == "yujian-road-replay" && root.getString("rule") == rule.version)
    val duration = root.getLong("duration_ms")
    require(duration in 1..86_400_000)
    val title = root.label("title")
    val source = root.label("source")
    val model = root.label("model")
    val version = root.getInt("version")
    val (items, eligible) = when (version) {
        1 -> readVideo(root, duration, rule, source, model) to 0L
        2 -> readTrajectory(root, duration, rule, source, model)
        else -> error("不支持这个回放文件版本")
    }
    val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    val id = "road-$hash"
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

private fun readVideo(root: JSONObject, duration: Long, rule: GapRule, source: String, model: String): List<ReplayItem> {
    val frames = root.getJSONArray("frames")
    val timeline = root.getJSONArray("events")
    require(frames.length() > 0 && timeline.length() <= frames.length())
    var previous = -1
    return List(timeline.length()) { position ->
        val row = timeline.getJSONObject(position)
        val index = row.getInt("index")
        require(index > previous && index < frames.length())
        previous = index
        val frame = frames.getJSONObject(index)
        val number = row.getInt("frame_number")
        val stamp = row.getLong("timestamp_ms")
        val reason = row.label("reason", 500)
        val decision = row.getString("decision")
        val timing = row.getString("timing")
        require(number >= 0 && stamp in 0..duration && frame.getInt("index") == index &&
            frame.getInt("frame_number") == number && frame.getLong("timestamp_ms") == stamp &&
            frame.getString("decision") == decision && frame.getString("reason") == reason)
        val suspected = decision == "suspected"
        require(suspected && timing == "defer" || decision == "review" && timing == "silent")
        val speed = row.measure("speed_mps", 120.0)
        val gap = row.measure("gap_m", 1000.0)
        val headway = row.measure("headway_s", 1000.0)
        val track = row.optionalLong("track_id")
        val dataSource = row.label("evidence_source")
        if (suspected) {
            require(track != null && headway != null)
            val assessment = rule.assess(
                GapObservation(true, row.getBoolean("same_lane_confirmed"), speed, gap, dataSource,
                    dataSource, 0, row.measure("speed_error_mps", 120.0),
                    row.measure("gap_error_m", 1000.0), row.getLong("sustained_ms")),
            )
            require(assessment.outcome == GapOutcome.SUSPECTED && close(headway, assessment.headway))
        }
        val evidence = ReplayEvidence(number, model, source, rule.version, dataSource, row.preview(),
            suspected, row.measure("depth_m", 1000.0), track)
        ReplayItem(index, stamp, stamp, stamp, speed, gap, headway, evidence, reason,
            if (suspected) PromptAction.DEFER else PromptAction.SILENT,
            if (suspected) "行程结束后回顾" else "证据不足，安静记录")
    }
}

private fun readTrajectory(
    root: JSONObject, duration: Long, rule: GapRule, source: String, model: String,
): Pair<List<ReplayItem>, Long> {
    require(root.getString("source_url") == "https://data.transportation.gov/d/8ect-6jqj")
    val ego = root.getLong("ego_id")
    require(ego > 0)
    val frames = root.getJSONArray("frames")
    require(frames.length() in 1..901 && duration == frames.length() * StepMs)
    val clockStart = frames.getJSONObject(0).getLong("global_time_ms")
    require(clockStart in 1..10_000_000_000_000L)
    val initialRule = rule.copy(minDurationMs = 0)
    val episodes = mutableListOf<Episode>()
    var active: Episode? = null
    var shortStart: Long? = null
    var stableStart = 0L
    var lastKey: Pair<Long, Long>? = null
    var lastNow: Long? = null
    var eligible = 0L
    for (index in 0 until frames.length()) {
        val row = frames.getJSONObject(index)
        val stamp = index * StepMs
        val frame = row.getInt("frame_number")
        require(frame >= 0 && row.getInt("index") == index && row.getLong("timestamp_ms") == stamp &&
            row.getLong("global_time_ms") == clockStart + stamp)
        val track = row.optionalLong("track_id")
        val lane = row.optionalLong("lane_id")
        val speed = row.measure("speed_mps", 120.0)
        val gap = row.measure("gap_m", 1000.0)
        require(close(speed, row.measure("ego_speed_ft_s", 400.0)?.times(FeetToMeters)))
        val sameLane = row.getBoolean("same_lane_confirmed")
        val key = if (sameLane) {
            require(track != null && track > 0 && track != ego && lane != null && lane > 0)
            require(row.getLong("lead_lane_id") == lane && row.getInt("lead_frame_number") == frame)
            val difference = row.getDouble("lead_y_ft") - row.getDouble("ego_y_ft")
            val length = row.getDouble("lead_length_ft")
            require(length > 0 && abs(difference - row.getDouble("reported_headway_ft")) <= 0.2)
            require(gap != null && gap > 0 && close(gap, (difference - length) * FeetToMeters))
            lane to track
        } else {
            require(track == null && gap == null)
            null
        }
        if (key != lastKey) {
            stableStart = stamp
            shortStart = null
            active = null
        }
        lastKey = key
        val dataSource = row.label("evidence_source")
        require(row.getDouble("speed_error_mps") == 1.0 && row.getDouble("gap_error_m") == 2.0)
        val observation = GapObservation(sameLane, sameLane, speed, gap, dataSource, dataSource, 0, 1.0, 2.0, 0)
        val sample = initialRule.assess(observation)
        if (sample.headway != null && lane != null && lane in 1L..5L) eligible += StepMs
        shortStart = if (sample.outcome == GapOutcome.SUSPECTED) shortStart ?: stamp else null
        val sustained = shortStart?.let { stamp - it } ?: 0
        val evidence = GapEvidence(observation.copy(sustainedMs = sustained), rule)
        require(row.getLong("sustained_ms") == sustained && close(row.measure("headway_s", 1000.0), sample.headway))
        require(row.getString("decision") == when (evidence.assessment.outcome) {
            GapOutcome.SUSPECTED -> "suspected"
            GapOutcome.REVIEW -> "review"
            GapOutcome.OUTSIDE_RULE -> "outside"
        })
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
            active = Episode((checkNotNull(shortStart) / StepMs).toInt(), index, index, frame,
                checkNotNull(track), checkNotNull(lane), evidence, action, reason)
            episodes += active
        }
        active.last = index
    }
    val timeline = root.getJSONArray("events")
    require(timeline.length() == episodes.size)
    val items = episodes.mapIndexed { position, event ->
        val row = timeline.getJSONObject(position)
        require(row.getInt("start_index") == event.first && row.getInt("index") == event.confirmed &&
            row.getInt("end_index") == event.last && row.getLong("timestamp_ms") == event.confirmed * StepMs &&
            row.getInt("frame_number") == event.frame && row.getLong("track_id") == event.track &&
            row.getString("timing").equals(event.action.name, ignoreCase = true))
        val obs = event.gap.observation
        val details = ReplayEvidence(event.frame, model, source, rule.version, obs.distanceSource, row.preview(),
            suspected = true, trackId = event.track, laneId = event.lane)
        ReplayItem(event.confirmed, event.first * StepMs, event.confirmed * StepMs, event.last * StepMs,
            obs.speedMps, obs.distanceM, event.gap.assessment.headway, details, event.gap.assessment.reason,
            event.action, event.reason)
    }
    return items to eligible
}

private fun JSONObject.label(key: String, limit: Int = 180) =
    getString(key).trim().also { require(it.isNotEmpty() && it.length <= limit) }

private fun JSONObject.measure(key: String, maximum: Double): Double? =
    if (isNull(key)) null else getDouble(key).also { require(it.isFinite() && it in 0.0..maximum) }

private fun JSONObject.optionalLong(key: String): Long? = if (isNull(key)) null else getLong(key)

private fun JSONObject.preview(): String = getString("preview_jpeg").also { encoded ->
    require(encoded.length in 1..350_000)
    val jpeg = Base64.getDecoder().decode(encoded)
    require(jpeg.size > 2 && jpeg[0].toInt() == -1 && jpeg[1].toInt() == -40)
}

private fun close(first: Double?, second: Double?) =
    if (first == null || second == null) first == second else abs(first - second) < 0.000001
