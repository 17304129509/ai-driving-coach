package com.yujian.core.domain.explain

import com.yujian.core.domain.model.DrivingEvent
import com.yujian.core.domain.model.EventExplanation
import com.yujian.core.domain.model.EventSeverity
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.RoadScene
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

data class ExplanationContext(
    val event: DrivingEvent,
    val scene: RoadScene = RoadScene.UNKNOWN,
    val timeLabel: String? = null,
    val preTimeHeadwaySeconds: Double? = null,
    val postTimeHeadwaySeconds: Double? = null,
    /** null means there was not enough lane data to judge. */
    val laneStable: Boolean? = null,
    val repeatedThisWeek: Int = 0,
    val isNight: Boolean = false,
    val driveMinutes: Double = 0.0,
)

/**
 * Turns an event plus its context into the four blocks shown on an event card:
 * what happened, why, what you did, and one thing to try next time.
 *
 * The copy is deterministic and offline. It is deliberately specific: numbers where
 * we have them, a single action at the end, and an explicit confidence caveat for
 * monocular distance estimates.
 */
class EventExplainer(
    private val locale: Locale = Locale.CHINA,
) {

    fun explain(context: ExplanationContext): EventExplanation {
        val event = context.event
        return when (event.type) {
            EventType.TAILGATING -> tailgating(context)
            EventType.HARSH_BRAKE -> harshBrake(context)
            EventType.HARSH_CORNER -> harshCorner(context)
            EventType.LANE_DEPARTURE -> laneDeparture(context)
            EventType.HARSH_ACCEL -> harshAcceleration(context)
        }
    }

    private fun tailgating(context: ExplanationContext): EventExplanation {
        val event = context.event
        val scene = context.scene
        val thw = event.evidence.timeHeadwaySeconds ?: event.peakValue
        val distance = event.evidence.distanceMeters
        val speedKph = (event.speedMps * 3.6).roundToInt()
        val seconds = event.durationSeconds
        val headline = when (scene) {
            RoadScene.RAMP -> "匝道并线时，你跟得太近"
            RoadScene.CONGESTION -> "拥堵跟车，车距被压到不足一秒"
            RoadScene.HIGHWAY -> "高速上，车距掉进了危险区"
            RoadScene.INTERSECTION -> "路口前，跟车距离过短"
            else -> "跟车过近，刹车余地不够"
        }
        val what = buildString {
            append("在")
            context.timeLabel?.let { append(it).append("的") }
            append(scene.labelZh)
            append("上，你与前车最近")
            distance?.let { append("约 ").append(oneDecimal(it)).append(" 米") }
            append("，按当时 ").append(speedKph).append(" km/h 算")
            append("只有 ").append(twoDecimals(thw)).append(" 秒车距")
            append("，持续了 ").append(oneDecimal(seconds)).append(" 秒。")
        }
        val why = when (scene) {
            RoadScene.RAMP -> "匝道并线时前车减速，你跟到一秒以内才补刹车。这不是刹车技术问题，是进弯前没有留出余量。"
            RoadScene.CONGESTION -> "走走停停时，前车一动你就跟上去，车距被反复压回一秒内。跟得近能防止被加塞，但代价是几乎没有反应时间。"
            RoadScene.HIGHWAY -> "速度越高，同样的车距留给你的反应时间越短。高速上一秒车距意味着前车急刹时你只剩一次呼吸的余地。"
            RoadScene.INTERSECTION -> "路口前车流速度变化快，跟得太近会把「观察路口」的时间挤掉。"
            else -> "你的刹车本身没有问题，问题在于把车距留得太晚；距离不够时，只能靠更重的刹车补回来。"
        } + if (context.repeatedThisWeek >= 3) {
            "这是本周第 ${context.repeatedThisWeek} 次，已经是一个重复出现的模式。"
        } else {
            ""
        }
        val did = when {
            context.postTimeHeadwaySeconds != null && context.postTimeHeadwaySeconds > 1.4 ->
                "松油后你把车距恢复到 " + oneDecimal(context.postTimeHeadwaySeconds) + " 秒，这一步做对了。"
            context.laneStable == true -> "方向盘保持稳定，没有在近距离下变道，避免了更糟的情况。"
            context.laneStable == false -> "期间有一次横向修正，注意力被分走了一部分；下次先把距离拉开，再处理其他动作。"
            else -> "没有足够稳定的车道线数据判断横向动作，这一条只作为记录。"
        }
        val next = when (scene) {
            RoadScene.RAMP -> "进匝道前 2 秒松油，把车距留到 2 秒；看前车后轮，不看尾灯。"
            RoadScene.CONGESTION -> "前车动了先默数一秒再跟，别用刹车去补距离。"
            RoadScene.HIGHWAY -> "看到前车尾灯亮就先松油，把 2 秒车距当成默认值。"
            RoadScene.INTERSECTION -> "距路口 100 米松油，把车距留到 2 秒，给自己留出看路口的时间。"
            else -> "前车减速时先松油，把车距留到 2 秒；距离够了再决定要不要刹车。"
        }
        return EventExplanation(
            headline = headline,
            whatHappened = what,
            why = why,
            whatYouDid = did,
            nextAction = next,
            evidenceLine = evidence(
                "最小车距 " + twoDecimals(thw) + " 秒",
                distance?.let { "约 " + oneDecimal(it) + " 米" },
                "持续 " + oneDecimal(seconds) + " 秒",
                "视觉估算",
            ),
            confidenceNote = confidenceNote(event),
        )
    }

    private fun harshBrake(context: ExplanationContext): EventExplanation {
        val event = context.event
        val scene = context.scene
        val peakG = abs(event.peakValue) / 9.80665
        val speedKph = (event.speedMps * 3.6).roundToInt()
        val headline = when (scene) {
            RoadScene.RAMP -> "匝道里一脚急刹"
            RoadScene.INTERSECTION -> "路口前急刹"
            RoadScene.CONGESTION -> "拥堵中急刹"
            RoadScene.HIGHWAY -> "高速上急刹"
            else -> "这一脚刹车偏重"
        }
        val what = buildString {
            append("在")
            context.timeLabel?.let { append(it).append("的") }
            append(scene.labelZh).append("上，你在 ")
            append(oneDecimal(event.durationSeconds)).append(" 秒内踩出 ")
            append(twoDecimals(peakG)).append("g 的减速度")
            if (speedKph > 0) append("（约 ").append(speedKph).append(" km/h 时）")
            append("。")
            context.preTimeHeadwaySeconds?.let {
                append("刹车前车距只有 ").append(twoDecimals(it)).append(" 秒。")
            }
        }
        val why = when {
            context.preTimeHeadwaySeconds != null && context.preTimeHeadwaySeconds < 1.2 ->
                "根本原因不是这一脚刹车，而是刹车前车距只有 ${twoDecimals(context.preTimeHeadwaySeconds)} 秒；你是在补距离。"
            scene == RoadScene.INTERSECTION -> "路口前没有提前松油，等到前车减速才踩刹车，减速被压到了最后一刻。"
            scene == RoadScene.RAMP -> "进匝道时速度还带着主路节奏，等到弯中才发现需要减速。"
            else -> "减速来得比前车晚，刹车被压重了；如果提前松油，同样的距离可以轻得多。"
        }
        val did = when (context.laneStable) {
            true -> "刹车后方向盘保持稳定，没有急打方向，避免了二次风险。"
            false -> "刹车同时有一次横向修正，车身姿态变化更大；下次把减速和转向分开做。"
            null -> "没有足够的车道线数据判断刹车时的横向动作，这一条只作为记录。"
        }
        val next = when (scene) {
            RoadScene.RAMP -> "进匝道前 2 秒松油，入弯前把速度降下来，弯中只做轻微修正。"
            RoadScene.INTERSECTION -> "距路口 100 米松油，脚放刹车上，不要等前车刹车才反应。"
            RoadScene.HIGHWAY -> "看到前车刹车灯先松油，把车距留到 2 秒，再决定刹多重。"
            else -> "前车减速时先松油，脚放刹车上；把刹车分成两段，而不是一脚踩死。"
        }
        return EventExplanation(
            headline = headline,
            whatHappened = what,
            why = why,
            whatYouDid = did,
            nextAction = next,
            evidenceLine = evidence(
                "峰值 " + twoDecimals(peakG) + "g",
                "持续 " + oneDecimal(event.durationSeconds) + " 秒",
                if (event.evidence.verticalRms > 4.0) "垂向冲击较大，疑似颠簸" else null,
                if (event.confidence >= 0.6) "IMU+GPS 佐证" else "仅 IMU，置信度偏低",
            ),
            confidenceNote = confidenceNote(event),
        )
    }

    private fun harshCorner(context: ExplanationContext): EventExplanation {
        val event = context.event
        val lateralG = abs(event.peakValue) / 9.80665
        val speedKph = (event.speedMps * 3.6).roundToInt()
        val headline = when (context.scene) {
            RoadScene.RAMP -> "匝道转弯偏急"
            RoadScene.INTERSECTION -> "路口转向偏急"
            else -> "转向比路面需要更急"
        }
        val what = "以约 $speedKph km/h 通过时，横向加速度达到 ${twoDecimals(lateralG)}g，持续 ${oneDecimal(event.durationSeconds)} 秒。"
        val why = "入弯速度偏高，或者转向输入比弯道需要的更急；横向加速度越大，轮胎可用抓地力越少。"
        val did = when (context.laneStable) {
            true -> "车身没有明显摆动，方向回正及时。"
            false -> "转向后有一次修正，说明入弯速度或线路还可以更从容。"
            null -> "车道线数据不足，无法判断转向后的修正幅度。"
        }
        val next = when (context.scene) {
            RoadScene.RAMP -> "进匝道前把速度降到 40 km/h 左右，弯中只保持方向，不再补油。"
            RoadScene.INTERSECTION -> "路口转弯前先减速到 20 km/h 以下，转过去再给油。"
            else -> "入弯前完成减速，弯中不叠加转向和刹车；出弯再给油。"
        }
        return EventExplanation(
            headline = headline,
            whatHappened = what,
            why = why,
            whatYouDid = did,
            nextAction = next,
            evidenceLine = evidence(
                "横向 " + twoDecimals(lateralG) + "g",
                "持续 " + oneDecimal(event.durationSeconds) + " 秒",
                if (event.evidence.reasons.any { it.contains("方向一致") }) "横摆方向一致" else null,
            ),
            confidenceNote = confidenceNote(event),
        )
    }

    private fun laneDeparture(context: ExplanationContext): EventExplanation {
        val event = context.event
        val offset = event.evidence.laneOffsetMeters ?: event.peakValue
        val headline = if (offset > 1.0) "车轮压到了车道边线" else "车身开始偏离车道中心"
        val what = "车道中心偏移最大约 ${oneDecimal(offset)} 米，持续 ${oneDecimal(event.durationSeconds)} 秒。"
        val why = "没有转向灯数据，无法判断是主动变道、避让还是分心；单目视觉在夜间和雨天误差会变大，所以这条只记录、不打断你。"
        val did = "车辆随后回到了车道内，没有持续压线。"
        val next = "长途每 2 小时休息一次；如果这是避让，提前 2 秒看后视镜，别在压线时才发现。"
        return EventExplanation(
            headline = headline,
            whatHappened = what,
            why = why,
            whatYouDid = did,
            nextAction = next,
            evidenceLine = evidence(
                "最大偏移 " + oneDecimal(offset) + " 米",
                "持续 " + oneDecimal(event.durationSeconds) + " 秒",
                "无转向灯数据",
            ),
            confidenceNote = confidenceNote(event),
        )
    }

    private fun harshAcceleration(context: ExplanationContext): EventExplanation {
        val event = context.event
        val peakG = abs(event.peakValue) / 9.80665
        val headline = "给油比路面节奏更猛"
        val what = "纵向加速度峰值 ${twoDecimals(peakG)}g，持续 ${oneDecimal(event.durationSeconds)} 秒。"
        val why = "起步或并线时给油偏急，乘客感受明显，湿滑路面也更容易打滑。"
        val did = "车辆姿态稳定，没有出现打滑。"
        val next = if (context.scene == RoadScene.RAMP) {
            "并线时先看后视镜，给油留一秒余量，速度差由主路车流决定，不用抢那一下。"
        } else {
            "起步和并线时把油门分两段给，先建立速度，再跟上节奏。"
        }
        return EventExplanation(
            headline = headline,
            whatHappened = what,
            why = why,
            whatYouDid = did,
            nextAction = next,
            evidenceLine = evidence(
                "峰值 " + twoDecimals(peakG) + "g",
                "持续 " + oneDecimal(event.durationSeconds) + " 秒",
            ),
            confidenceNote = confidenceNote(event),
        )
    }

    private fun confidenceNote(event: DrivingEvent): String? = when {
        event.type == EventType.TAILGATING && event.confidence < 0.65 ->
            "单目测距有误差，车距按估计值处理；这条事件不会在行车中语音打扰。"
        event.confidence < 0.5 ->
            "这次事件置信度偏低，可能与颠簸或手机姿态变化有关；如果不像你的习惯，可以点「不准」。"
        else -> null
    }

    private fun evidence(vararg parts: String?): String =
        parts.filterNotNull().joinToString(" · ")

    private fun oneDecimal(value: Double): String = String.format(locale, "%.1f", value)

    private fun twoDecimals(value: Double): String = String.format(locale, "%.2f", value)
}
