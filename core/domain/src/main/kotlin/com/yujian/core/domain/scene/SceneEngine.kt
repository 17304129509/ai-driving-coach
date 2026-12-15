package com.yujian.core.domain.scene

import com.yujian.core.domain.model.CongestionLevel
import com.yujian.core.domain.model.ContextSource
import com.yujian.core.domain.model.LocationSample
import com.yujian.core.domain.model.NavigationContext
import com.yujian.core.domain.model.RoadClass
import com.yujian.core.domain.model.RoadScene
import com.yujian.core.domain.model.SceneConfig
import com.yujian.core.domain.model.SceneFeatures
import com.yujian.core.domain.model.SceneSegment
import com.yujian.core.domain.model.SceneSnapshot
import com.yujian.core.domain.model.VehicleSample
import com.yujian.core.domain.model.VisionSample
import kotlin.math.abs

/**
 * Scene understanding façade.
 *
 * Online it runs the forward HMM filter, which is causal and suitable for deciding
 * whether to speak. Offline it runs Viterbi over the whole trip, which removes the
 * flicker at scene boundaries. Optional map context overrides the visual/motion
 * inference when available, and says so in [SceneSnapshot.source].
 */
class SceneEngine(
    private val config: SceneConfig = SceneConfig(),
) {
    private val extractor = SceneFeatureExtractor(config)
    private val hmm = SceneHmm()

    fun reset() {
        extractor.reset()
        hmm.reset()
    }

    fun add(
        sample: VehicleSample,
        vision: VisionSample?,
        location: LocationSample? = null,
        navigation: NavigationContext? = null,
    ): SceneSnapshot? {
        val features = extractor.add(sample, vision, location) ?: return null
        val snapshot = hmm.update(features)
        return applyNavigation(snapshot, navigation, features)
    }

    fun analyze(
        features: List<SceneFeatures>,
        navigation: List<NavigationContext> = emptyList(),
    ): List<SceneSnapshot> {
        if (features.isEmpty()) return emptyList()
        val decoded = SceneHmm().decode(features)
        return decoded.map { snapshot ->
            val feature = features.firstOrNull { it.timestampMillis == snapshot.timestampMillis }
            val context = latestContext(navigation, snapshot.timestampMillis)
            applyNavigation(snapshot, context, feature)
        }
    }

    fun sceneAt(snapshots: List<SceneSnapshot>, timestampMillis: Long): SceneSnapshot? {
        if (snapshots.isEmpty()) return null
        val nearest = snapshots.minByOrNull { abs(it.timestampMillis - timestampMillis) } ?: return null
        return if (abs(nearest.timestampMillis - timestampMillis) <= 15_000L) nearest else null
    }

    fun toSegments(
        snapshots: List<SceneSnapshot>,
        tripStartedAtMillis: Long,
        tripEndedAtMillis: Long,
    ): List<SceneSegment> {
        if (snapshots.isEmpty()) return emptyList()
        val segments = mutableListOf<SceneSegment>()
        var current = snapshots.first()
        var start = maxOf(tripStartedAtMillis, current.timestampMillis)
        var confidenceSum = current.confidence
        var count = 1

        snapshots.drop(1).forEach { snapshot ->
            if (snapshot.scene == current.scene) {
                confidenceSum += snapshot.confidence
                count++
                current = snapshot
            } else {
                val end = snapshot.timestampMillis
                if (end > start) {
                    segments += SceneSegment(
                        startMillis = start,
                        endMillis = end,
                        scene = current.scene,
                        confidence = confidenceSum / count,
                        isNight = current.isNight,
                    )
                }
                current = snapshot
                start = snapshot.timestampMillis
                confidenceSum = snapshot.confidence
                count = 1
            }
        }
        val lastEnd = maxOf(tripEndedAtMillis, current.timestampMillis + (config.updateIntervalSeconds * 1000).toLong())
        if (lastEnd > start) {
            segments += SceneSegment(
                startMillis = start,
                endMillis = lastEnd,
                scene = current.scene,
                confidence = confidenceSum / count,
                isNight = current.isNight,
            )
        }
        return segments
    }

    private fun applyNavigation(
        snapshot: SceneSnapshot,
        navigation: NavigationContext?,
        features: SceneFeatures?,
    ): SceneSnapshot {
        val inferredSpeedLimit = speedLimitFor(snapshot.scene)
        if (navigation == null) {
            return snapshot.copy(speedLimitKph = snapshot.speedLimitKph ?: inferredSpeedLimit)
        }
        val mappedScene = when {
            navigation.isRamp -> RoadScene.RAMP
            navigation.isIntersection -> RoadScene.INTERSECTION
            navigation.roadClass == RoadClass.HIGHWAY || navigation.roadClass == RoadClass.EXPRESSWAY -> RoadScene.HIGHWAY
            navigation.roadClass == RoadClass.RAMP -> RoadScene.RAMP
            navigation.roadClass == RoadClass.ARTERIAL || navigation.roadClass == RoadClass.LOCAL -> RoadScene.URBAN
            else -> snapshot.scene
        }
        val explicitOverride = mappedScene != snapshot.scene
        val reasons = buildList {
            addAll(snapshot.reasons.take(2))
            navigation.roadName?.let { add(it) }
            navigation.speedLimitKph?.let { add("限速 $it") }
        }.take(3)
        return snapshot.copy(
            scene = mappedScene,
            confidence = if (explicitOverride) maxOf(0.82, snapshot.confidence) else maxOf(snapshot.confidence, 0.6),
            speedLimitKph = navigation.speedLimitKph ?: inferredSpeedLimit,
            congestion = if (navigation.congestion != CongestionLevel.UNKNOWN) navigation.congestion else snapshot.congestion,
            reasons = reasons,
            source = if (navigation.source == ContextSource.BAIDU) ContextSource.BAIDU else snapshot.source,
            inferenceMode = if (explicitOverride) com.yujian.core.domain.model.SceneInferenceMode.NAVIGATION_OVERRIDE else snapshot.inferenceMode,
            uncertain = if (explicitOverride) false else snapshot.uncertain,
        ).let { merged ->
            if (!explicitOverride && features != null && navigation.roadClass == RoadClass.UNKNOWN) {
                merged.copy(confidence = snapshot.confidence)
            } else {
                merged
            }
        }
    }

    private fun latestContext(
        contexts: List<NavigationContext>,
        timestampMillis: Long,
    ): NavigationContext? = contexts
        .filter { abs(it.timestampMillis - timestampMillis) <= 30_000L }
        .maxByOrNull { it.timestampMillis }

    private fun speedLimitFor(scene: RoadScene): Int? = when (scene) {
        RoadScene.HIGHWAY -> 100
        RoadScene.URBAN -> 60
        RoadScene.RAMP -> 40
        RoadScene.INTERSECTION -> 30
        RoadScene.CONGESTION -> 30
        RoadScene.PARKING -> 10
        RoadScene.UNKNOWN -> null
    }
}
