package com.yujian.core.domain.timing

import com.yujian.core.domain.model.DrivingEvent
import com.yujian.core.domain.model.PromptAction
import com.yujian.core.domain.model.PromptChannel
import com.yujian.core.domain.model.PromptRecord
import com.yujian.core.domain.model.TimingDecision
import com.yujian.core.domain.model.TimingLevel

/**
 * Turns deferred events into a small set of post-trip cards.
 *
 * The cap matters: a drive should not end with twelve cards. We keep the riskiest
 * three, prefer the current focus habit, and let the rest live in the timeline.
 */
class PromptPlanner(
    private val maxCards: Int = 3,
) {
    fun plan(
        tripId: String,
        events: List<DrivingEvent>,
        decisions: Map<String, TimingDecision>,
        tripEndedAtMillis: Long,
    ): List<PromptRecord> {
        val candidates = events
            .asSequence()
            .filter { !it.corrected }
            .filter { it.feedback?.verdict != com.yujian.core.domain.model.FeedbackVerdict.WRONG_EVENT }
            .mapNotNull { event ->
                val decision = decisions[event.id]
                val deferred = decision == null ||
                    decision.action == PromptAction.DEFER ||
                    decision.deferToTripEnd
                if (!deferred) return@mapNotNull null
                val score = event.severity.weight * event.confidence +
                    if (event.type == com.yujian.core.domain.model.EventType.TAILGATING) 0.12 else 0.0
                Triple(event, decision, score)
            }
            .sortedByDescending { it.third }
            .take(maxCards)
            .toList()

        return candidates.map { (event, decision, _) ->
            PromptRecord(
                id = "card-${event.id}",
                tripId = tripId,
                eventId = event.id,
                eventType = event.type,
                level = TimingLevel.L0,
                action = PromptAction.DEFER,
                channel = PromptChannel.CARD,
                message = event.explanation?.headline ?: event.typeLabel,
                decidedAtMillis = tripEndedAtMillis,
                reason = decision?.reason ?: "停车后卡片复盘",
                factors = decision?.factors ?: emptyList(),
            )
        }
    }
}
