package com.yujian.drive.camera

import androidx.camera.video.FallbackStrategy
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import com.yujian.core.domain.model.DrivingEvent
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.max
import kotlin.math.min

enum class VideoRecordingProfile(
    val id: String,
    val labelZh: String,
    val shortSpec: String,
    val targetBitrateBps: Int,
) {
    COMPACT(
        id = "COMPACT",
        labelZh = "极省空间",
        shortSpec = "480p · 0.8 Mbps",
        targetBitrateBps = 800_000,
    ),
    BALANCED(
        id = "BALANCED",
        labelZh = "均衡（默认）",
        shortSpec = "720p · 1.8 Mbps",
        targetBitrateBps = 1_800_000,
    ),
    HIGH(
        id = "HIGH",
        labelZh = "高清",
        shortSpec = "720p · 3.5 Mbps",
        targetBitrateBps = 3_500_000,
    ),
    ;

    fun qualitySelector(): QualitySelector = when (this) {
        COMPACT -> QualitySelector.fromOrderedList(
            listOf(Quality.SD, Quality.HD),
            FallbackStrategy.lowerQualityOrHigherThan(Quality.SD),
        )
        BALANCED, HIGH -> QualitySelector.fromOrderedList(
            listOf(Quality.HD, Quality.SD),
            FallbackStrategy.lowerQualityOrHigherThan(Quality.SD),
        )
    }

    companion object {
        fun fromId(raw: String?): VideoRecordingProfile =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: BALANCED
    }
}

@Serializable
data class EventVideoClip(
    val clipId: String,
    val eventIds: List<String>,
    val label: String,
    val startOffsetMs: Long,
    val endOffsetMs: Long,
    val videoPath: String,
    val keyframePath: String? = null,
    val sizeBytes: Long = 0L,
)

/**
 * Forward-compatible video archival contract (see `docs/VIDEO_STORAGE_ROADMAP.md`).
 *
 * Phase 1 produces `EVENT_TIERED_HEVC_V1` on device; Phase 2/3 can plug in light-backend
 * SVT-AV1, on-demand multi-frame VSR (`backendEnhanced`), or neural codecs without altering
 * the Room schema or TripDetail UI contract.
 */
@Serializable
data class VideoArchiveManifest(
    val schemaVersion: Int = 1,
    val tripId: String,
    val archiveTier: String = TIER_EVENT_HEVC_V1,
    val codec: String = "video/hevc",
    val archivedAtMillis: Long,
    val originalBytes: Long,
    val archivedBytes: Long,
    val overviewVideoPath: String,
    val overviewBitrateKbps: Int = 320,
    val overviewFps: Int = 15,
    val eventClips: List<EventVideoClip> = emptyList(),
    val backendEnhanced: Boolean = false,
) {
    val savedPercent: Int
        get() = if (originalBytes <= 0L) {
            0
        } else {
            (((originalBytes - archivedBytes).toDouble() / originalBytes.toDouble()) * 100.0)
                .toInt()
                .coerceIn(0, 99)
        }

    fun toJsonString(): String = ArchiveJson.encodeToString(this)

    companion object {
        const val TIER_EVENT_HEVC_V1 = "EVENT_TIERED_HEVC_V1"

        private val ArchiveJson = Json {
            prettyPrint = true
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun fromJsonString(raw: String): VideoArchiveManifest? =
            runCatching { ArchiveJson.decodeFromString<VideoArchiveManifest>(raw) }.getOrNull()
    }
}

data class PlannedEventWindow(
    val clipId: String,
    val eventIds: List<String>,
    val label: String,
    val startOffsetMs: Long,
    val endOffsetMs: Long,
    val peakOffsetMs: Long,
)

/**
 * Merges overlapping `[event - padding, event + padding]` windows into clean non-overlapping
 * HD clip intervals bounded within `[0, videoDurationMs]`.
 */
object EventClipWindowPlanner {
    const val DEFAULT_PADDING_MS = 8_000L
    const val MAX_MERGED_CLIPS = 12
    const val MIN_CLIP_DURATION_MS = 2_000L

    fun plan(
        tripStartedAtMillis: Long,
        videoDurationMs: Long,
        events: List<DrivingEvent>,
        paddingMs: Long = DEFAULT_PADDING_MS,
        maxClips: Int = MAX_MERGED_CLIPS,
    ): List<PlannedEventWindow> {
        if (videoDurationMs < MIN_CLIP_DURATION_MS || events.isEmpty()) return emptyList()

        data class RawWindow(
            val eventId: String,
            val label: String,
            val startMs: Long,
            val endMs: Long,
            val peakMs: Long,
        )

        val raw = events
            .filter { !it.corrected }
            .mapNotNull { evt ->
                val relStart = (evt.startMillis - tripStartedAtMillis).coerceIn(0L, videoDurationMs)
                val relEnd = (evt.endMillis - tripStartedAtMillis).coerceIn(relStart, videoDurationMs)
                val winStart = max(0L, relStart - paddingMs)
                val winEnd = min(videoDurationMs, max(relEnd + paddingMs, winStart + MIN_CLIP_DURATION_MS))
                if (winEnd - winStart < MIN_CLIP_DURATION_MS) return@mapNotNull null
                val peak = ((relStart + relEnd) / 2L).coerceIn(winStart, winEnd)
                RawWindow(evt.id, evt.type.labelZh, winStart, winEnd, peak)
            }
            .sortedBy { it.startMs }

        if (raw.isEmpty()) return emptyList()

        val merged = mutableListOf<PlannedEventWindow>()
        var curStart = raw.first().startMs
        var curEnd = raw.first().endMs
        var curPeak = raw.first().peakMs
        val curIds = mutableListOf(raw.first().eventId)
        val curLabels = linkedSetOf(raw.first().label)

        fun flush() {
            val idx = merged.size + 1
            merged += PlannedEventWindow(
                clipId = "clip-%02d".format(idx),
                eventIds = curIds.toList(),
                label = curLabels.joinToString(" / "),
                startOffsetMs = curStart,
                endOffsetMs = curEnd,
                peakOffsetMs = curPeak,
            )
        }

        for (i in 1 until raw.size) {
            val next = raw[i]
            if (next.startMs <= curEnd + 1_500L) {
                curEnd = max(curEnd, next.endMs)
                curIds += next.eventId
                curLabels += next.label
            } else {
                flush()
                if (merged.size >= maxClips) return merged
                curStart = next.startMs
                curEnd = next.endMs
                curPeak = next.peakMs
                curIds.clear()
                curIds += next.eventId
                curLabels.clear()
                curLabels += next.label
            }
        }
        if (merged.size < maxClips) flush()
        return merged
    }
}
