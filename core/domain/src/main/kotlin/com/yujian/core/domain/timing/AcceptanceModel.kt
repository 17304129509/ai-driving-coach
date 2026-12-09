package com.yujian.core.domain.timing

import com.yujian.core.domain.model.AcceptanceSnapshot
import com.yujian.core.domain.model.EventFeedback
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.FeedbackVerdict
import com.yujian.core.domain.model.PromptChannel
import com.yujian.core.domain.model.RoadScene

/**
 * Beta-Bernoulli acceptance model, one posterior per (event type, channel, scene group).
 *
 * This is deliberately small and inspectable: every prompt the user judges updates a
 * count, and the timing engine reads the posterior mean. It is the first step towards
 * a contextual bandit, not a black box.
 */
class AcceptanceModel {

    data class Key(
        val eventType: EventType,
        val channel: PromptChannel,
        val sceneGroup: String,
    )

    private data class Beta(var successes: Double, var failures: Double) {
        val mean: Double get() = successes / (successes + failures)
    }

    private val posteriors = mutableMapOf<Key, Beta>()

    fun expectedAcceptance(eventType: EventType, channel: PromptChannel, scene: RoadScene): Double {
        val beta = posteriors[Key(eventType, channel, sceneGroup(scene))] ?: defaultBeta(channel)
        return beta.mean
    }

    fun record(
        eventType: EventType,
        channel: PromptChannel,
        scene: RoadScene,
        feedback: EventFeedback,
    ) {
        val key = Key(eventType, channel, sceneGroup(scene))
        val beta = posteriors.getOrPut(key) { defaultBeta(channel) }
        when (feedback.verdict) {
            FeedbackVerdict.RIGHT -> beta.successes += 1.0
            FeedbackVerdict.TOO_EARLY,
            FeedbackVerdict.TOO_NOISY,
            FeedbackVerdict.BAD_TIMING,
            FeedbackVerdict.WRONG_EVENT,
            FeedbackVerdict.WRONG_LEAD,
            FeedbackVerdict.WRONG_GAP,
            -> beta.failures += 1.0
        }
    }

    fun snapshots(): List<AcceptanceSnapshot> = posteriors.map { (key, beta) ->
        AcceptanceSnapshot(
            channel = key.channel,
            eventType = key.eventType,
            scene = sceneFromGroup(key.sceneGroup),
            successes = beta.successes.toInt(),
            failures = beta.failures.toInt(),
            expectedAcceptance = beta.mean,
        )
    }

    fun export(): Map<String, DoubleArray> = posteriors.entries.associate { (key, beta) ->
        "${key.eventType.name}|${key.channel.name}|${key.sceneGroup}" to
            doubleArrayOf(beta.successes, beta.failures)
    }

    fun import(values: Map<String, DoubleArray>) {
        posteriors.clear()
        values.forEach { (key, counts) ->
            if (counts.size == 2) {
                val parts = key.split('|')
                if (parts.size == 3) {
                    val type = runCatching { EventType.valueOf(parts[0]) }.getOrNull() ?: return@forEach
                    val channel = runCatching { PromptChannel.valueOf(parts[1]) }.getOrNull() ?: return@forEach
                    posteriors[Key(type, channel, parts[2])] = Beta(counts[0], counts[1])
                }
            }
        }
    }

    private fun defaultBeta(channel: PromptChannel): Beta = when (channel) {
        PromptChannel.VOICE -> Beta(2.0, 3.0)      // conservative: voice is intrusive
        PromptChannel.HAPTIC -> Beta(3.0, 2.0)
        PromptChannel.CARD -> Beta(4.0, 1.0)
        PromptChannel.DIALOGUE -> Beta(1.5, 3.0)
        PromptChannel.NONE -> Beta(1.0, 1.0)
    }

    private fun sceneGroup(scene: RoadScene): String = when (scene) {
        RoadScene.RAMP -> "RAMP"
        RoadScene.CONGESTION -> "CONGESTION"
        RoadScene.HIGHWAY -> "HIGHWAY"
        RoadScene.INTERSECTION -> "INTERSECTION"
        RoadScene.URBAN -> "URBAN"
        RoadScene.PARKING -> "PARKING"
        RoadScene.UNKNOWN -> "UNKNOWN"
    }

    private fun sceneFromGroup(group: String): RoadScene = when (group) {
        "RAMP" -> RoadScene.RAMP
        "CONGESTION" -> RoadScene.CONGESTION
        "HIGHWAY" -> RoadScene.HIGHWAY
        "INTERSECTION" -> RoadScene.INTERSECTION
        "URBAN" -> RoadScene.URBAN
        "PARKING" -> RoadScene.PARKING
        else -> RoadScene.UNKNOWN
    }
}
