package com.yujian.core.domain.timing

import com.yujian.core.domain.model.RoadScene

/**
 * Short, actionable driving prompts. Everything here is designed to be one breath
 * long: if it cannot be said in roughly six seconds, it belongs on the post-trip card.
 */
object CoachCopy {
    fun tailgatingVoice(scene: RoadScene): String = when (scene) {
        RoadScene.RAMP -> "松油，留两秒。"
        RoadScene.CONGESTION -> "前车动了，先数一秒。"
        RoadScene.HIGHWAY -> "松油，把车距拉到两秒。"
        RoadScene.INTERSECTION -> "松油，路口别跟太近。"
        else -> "松一点油，留两秒。"
    }

    fun tailgatingHaptic(): String? = null

    fun laneDepartureHaptic(): String? = null

    fun safetyTtc(): String = "前车太近，松油。"

    fun fatigue(): String = "前面靠边停一下，休息十分钟。"

    fun stress(): String = "先深呼吸，跟我数四下。"

    fun brakeCard(): String = "前车刹车灯亮了。"

    fun promptFor(eventType: com.yujian.core.domain.model.EventType, scene: RoadScene): String? =
        when (eventType) {
            com.yujian.core.domain.model.EventType.TAILGATING -> tailgatingVoice(scene)
            com.yujian.core.domain.model.EventType.LANE_DEPARTURE -> null
            else -> null
        }
}
