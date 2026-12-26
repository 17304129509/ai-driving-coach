package com.yujian.core.domain.scene

import com.yujian.core.domain.model.CongestionLevel
import com.yujian.core.domain.model.RoadScene
import com.yujian.core.domain.model.SceneFeatures
import com.yujian.core.domain.model.SceneInferenceMode
import com.yujian.core.domain.model.SceneSnapshot
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log

data class SceneEvaluationSummary(
    val mode: SceneInferenceMode,
    val totalWindows: Int,
    val accuracy: Double,
    val confusionMatrix: Map<RoadScene, Map<RoadScene, Int>>,
    val uncertainTimestamps: List<Long>,
)

/**
 * A six-state hidden Markov model over road situations.
 *
 * The emission model is hand-built from traffic-engineering priors (speed band,
 * stop ratio, sustained curvature, heading change, elevation change), and the
 * transition matrix encodes what can physically follow what. The filter gives
 * stable online labels; Viterbi gives the retrospective labels shown in the trip
 * report and used to explain events.
 */
class SceneHmm {
    enum class State(val roadScene: RoadScene) {
        HIGHWAY(RoadScene.HIGHWAY),
        URBAN(RoadScene.URBAN),
        RAMP(RoadScene.RAMP),
        INTERSECTION(RoadScene.INTERSECTION),
        CONGESTION(RoadScene.CONGESTION),
        PARKING(RoadScene.PARKING),
    }

    private val states = State.entries.toTypedArray()
    private val stateCount = states.size

    private val transition = arrayOf(
        // HIGHWAY, URBAN, RAMP, INTERSECTION, CONGESTION, PARKING
        doubleArrayOf(0.850, 0.070, 0.060, 0.005, 0.010, 0.005),
        doubleArrayOf(0.050, 0.700, 0.050, 0.120, 0.070, 0.010),
        doubleArrayOf(0.150, 0.130, 0.700, 0.010, 0.005, 0.005),
        doubleArrayOf(0.005, 0.350, 0.020, 0.550, 0.050, 0.025),
        doubleArrayOf(0.010, 0.220, 0.010, 0.050, 0.700, 0.010),
        doubleArrayOf(0.000, 0.150, 0.000, 0.020, 0.030, 0.800),
    )

    private val logTransition = Array(stateCount) { i ->
        DoubleArray(stateCount) { j -> ln(transition[i][j].coerceAtLeast(1e-9)) }
    }

    private val prior = doubleArrayOf(0.20, 0.40, 0.07, 0.15, 0.15, 0.03)
    private val logPrior = DoubleArray(stateCount) { ln(prior[it]) }

    private var logAlpha = DoubleArray(stateCount) { Double.NEGATIVE_INFINITY }
    private var started = false

    fun reset() {
        logAlpha = DoubleArray(stateCount) { Double.NEGATIVE_INFINITY }
        started = false
    }

    fun update(features: SceneFeatures): SceneSnapshot {
        val emission = emissionLog(features)
        val next = DoubleArray(stateCount)
        if (!started) {
            for (j in 0 until stateCount) next[j] = logPrior[j] + emission[j]
            started = true
        } else {
            for (j in 0 until stateCount) {
                var sum = Double.NEGATIVE_INFINITY
                for (i in 0 until stateCount) {
                    val value = logAlpha[i] + logTransition[i][j]
                    sum = logAdd(sum, value)
                }
                next[j] = sum + emission[j]
            }
        }
        normalizeLog(next)
        logAlpha = next
        return snapshotFromPosterior(next, features)
    }

    /**
     * Retrospective decoding. Returns one snapshot per feature window, in time order.
     */
    fun decode(featuresList: List<SceneFeatures>): List<SceneSnapshot> {
        if (featuresList.isEmpty()) return emptyList()
        val n = featuresList.size
        val dp = Array(n) { DoubleArray(stateCount) { Double.NEGATIVE_INFINITY } }
        val back = Array(n) { IntArray(stateCount) }

        val firstEmission = emissionLog(featuresList[0])
        for (j in 0 until stateCount) dp[0][j] = logPrior[j] + firstEmission[j]

        // Forward filter for calibrated confidence, in parallel with Viterbi.
        val forwardLog = DoubleArray(stateCount)
        for (j in 0 until stateCount) forwardLog[j] = dp[0][j]
        normalizeLog(forwardLog)
        val confidence = DoubleArray(n)
        confidence[0] = confidenceFrom(forwardLog)

        val posteriors = Array(n) { DoubleArray(stateCount) }
        for (j in 0 until stateCount) posteriors[0][j] = exp(forwardLog[j])

        for (t in 1 until n) {
            val emission = emissionLog(featuresList[t])
            val nextForward = DoubleArray(stateCount) { Double.NEGATIVE_INFINITY }
            for (j in 0 until stateCount) {
                var best = Double.NEGATIVE_INFINITY
                var bestPrev = 0
                for (i in 0 until stateCount) {
                    val candidate = dp[t - 1][i] + logTransition[i][j]
                    if (candidate > best) {
                        best = candidate
                        bestPrev = i
                    }
                    val f = forwardLog[i] + logTransition[i][j]
                    nextForward[j] = logAdd(nextForward[j], f)
                }
                dp[t][j] = best + emission[j]
                nextForward[j] += emission[j]
                back[t][j] = bestPrev
            }
            normalizeLog(nextForward)
            forwardLog.indices.forEach {
                forwardLog[it] = nextForward[it]
                posteriors[t][it] = exp(nextForward[it])
            }
            confidence[t] = confidenceFrom(forwardLog)
        }

        var bestLast = 0
        for (j in 1 until stateCount) if (dp[n - 1][j] > dp[n - 1][bestLast]) bestLast = j
        val path = IntArray(n)
        path[n - 1] = bestLast
        for (t in n - 1 downTo 1) path[t - 1] = back[t][path[t]]

        return featuresList.mapIndexed { index, features ->
            val state = states[path[index]]
            val dist = states.indices.associate { idx -> states[idx].roadScene to posteriors[index][idx] }
            val calibratedConf = (confidence[index] * 0.65 + 0.35).coerceIn(0.25, 0.96)
            SceneSnapshot(
                timestampMillis = features.timestampMillis,
                scene = state.roadScene,
                confidence = calibratedConf,
                isNight = features.isNight,
                congestion = congestionFor(state.roadScene, features),
                reasons = reasonsFor(state.roadScene, features),
                inferenceMode = SceneInferenceMode.OFFLINE_VITERBI,
                posteriorDistribution = dist,
                uncertain = isUncertain(posteriors[index], calibratedConf),
            )
        }
    }

    fun evaluateConfusion(
        groundTruth: List<RoadScene>,
        predicted: List<SceneSnapshot>,
    ): SceneEvaluationSummary {
        require(groundTruth.size == predicted.size) { "groundTruth and predicted lengths must match" }
        val matrix = mutableMapOf<RoadScene, MutableMap<RoadScene, Int>>()
        var correct = 0
        val uncertainTs = mutableListOf<Long>()
        for (i in groundTruth.indices) {
            val gt = groundTruth[i]
            val pred = predicted[i]
            if (gt == pred.scene) correct++
            if (pred.uncertain) uncertainTs += pred.timestampMillis
            val row = matrix.getOrPut(gt) { mutableMapOf() }
            row[pred.scene] = (row[pred.scene] ?: 0) + 1
        }
        val mode = predicted.firstOrNull()?.inferenceMode ?: SceneInferenceMode.ONLINE_FORWARD
        val acc = if (groundTruth.isEmpty()) 0.0 else correct.toDouble() / groundTruth.size
        return SceneEvaluationSummary(
            mode = mode,
            totalWindows = groundTruth.size,
            accuracy = acc,
            confusionMatrix = matrix.mapValues { it.value.toMap() },
            uncertainTimestamps = uncertainTs,
        )
    }

    private fun snapshotFromPosterior(logPosterior: DoubleArray, features: SceneFeatures): SceneSnapshot {
        var best = 0
        for (i in 1 until stateCount) if (logPosterior[i] > logPosterior[best]) best = i
        val state = states[best]
        val probs = DoubleArray(stateCount) { exp(logPosterior[it]) }
        val dist = states.indices.associate { idx -> states[idx].roadScene to probs[idx] }
        val confidence = confidenceFrom(logPosterior)
        return SceneSnapshot(
            timestampMillis = features.timestampMillis,
            scene = state.roadScene,
            confidence = confidence,
            isNight = features.isNight,
            congestion = congestionFor(state.roadScene, features),
            reasons = reasonsFor(state.roadScene, features),
            inferenceMode = SceneInferenceMode.ONLINE_FORWARD,
            posteriorDistribution = dist,
            uncertain = isUncertain(probs, confidence),
        )
    }

    private fun isUncertain(probabilities: DoubleArray, confidence: Double): Boolean {
        val sorted = probabilities.sortedDescending()
        val top1 = sorted.getOrElse(0) { 0.0 }
        val top2 = sorted.getOrElse(1) { 0.0 }
        return confidence < 0.55 || (top1 - top2) < 0.15
    }

    private fun confidenceFrom(logPosterior: DoubleArray): Double {
        val probabilities = DoubleArray(stateCount) { exp(logPosterior[it]) }
        val maxProbability = probabilities.max()
        var entropy = 0.0
        probabilities.forEach { p ->
            if (p > 1e-9) entropy -= p * log(p, 2.0)
        }
        val normalizedEntropy = if (stateCount > 1) entropy / log(stateCount.toDouble(), 2.0) else 0.0
        return (maxProbability * 0.75 + (1.0 - normalizedEntropy) * 0.25).coerceIn(0.2, 0.97)
    }

    private fun emissionLog(f: SceneFeatures): DoubleArray {
        val speed = f.medianSpeedMps
        val stop = f.stopRatio
        val curvature = f.curvaturePerMeter
        val heading = f.headingChangeDeg
        val elevation = abs(f.elevationRateMps)
        val lane = f.laneConfidence

        val scores = DoubleArray(stateCount)
        scores[State.HIGHWAY.ordinal] =
            gaussian(speed, 27.0, 9.0) +
                1.8 * bool(speed > 20.0) +
                1.2 * bool(stop < 0.12) +
                1.0 * bool(curvature < 0.006) -
                1.5 * bool(stop > 0.30)

        scores[State.URBAN.ordinal] =
            gaussian(speed, 11.0, 6.0) +
                1.0 * bool(speed in 4.0..22.0) +
                0.8 * bool(stop in 0.05..0.50) +
                0.5 * bool(curvature in 0.001..0.02)

        scores[State.RAMP.ordinal] =
            gaussian(speed, 17.0, 6.5) +
                2.6 * bool(curvature > 0.008) +
                1.2 * bool(speed in 8.0..26.0) +
                0.9 * bool(elevation > 0.012) +
                0.4 * bool(lane > 0.45) +
                0.8 * bool(heading in 12.0..110.0) -
                2.0 * bool(curvature < 0.004) -
                0.9 * bool(heading < 10.0) -
                1.2 * bool(stop > 0.50)

        scores[State.INTERSECTION.ordinal] =
            gaussian(speed, 7.0, 4.5) +
                2.4 * bool(heading > 45.0) +
                1.0 * bool(speed < 14.0) +
                0.8 * bool(stop > 0.20) -
                0.8 * bool(speed > 22.0)

        scores[State.CONGESTION.ordinal] =
            gaussian(speed, 5.0, 3.5) +
                2.0 * bool(stop > 0.35) +
                1.0 * bool(speed < 8.0) +
                0.5 * bool(curvature < 0.010) -
                1.0 * bool(heading > 55.0)

        scores[State.PARKING.ordinal] =
            gaussian(speed, 1.5, 1.5) +
                2.8 * bool(speed < 3.0) +
                1.4 * bool(stop > 0.80)

        return scores
    }

    private fun reasonsFor(scene: RoadScene, f: SceneFeatures): List<String> = buildList {
        when (scene) {
            RoadScene.HIGHWAY -> {
                add("均速 ${"%.0f".format(f.medianSpeedMps * 3.6)} km/h")
                add("停车占比 ${"%.0f".format(f.stopRatio * 100)}%")
            }
            RoadScene.URBAN -> {
                add("均速 ${"%.0f".format(f.medianSpeedMps * 3.6)} km/h")
                if (f.stopRatio > 0.1) add("有停车等待")
            }
            RoadScene.RAMP -> {
                add("持续曲率 ${"%.3f".format(f.curvaturePerMeter)} 1/m")
                if (abs(f.elevationRateMps) > 0.01) add("坡道变化")
            }
            RoadScene.INTERSECTION -> {
                add("方向变化 ${"%.0f".format(f.headingChangeDeg)}°")
                add("低速通过")
            }
            RoadScene.CONGESTION -> {
                add("停车占比 ${"%.0f".format(f.stopRatio * 100)}%")
                add("均速 ${"%.0f".format(f.medianSpeedMps * 3.6)} km/h")
            }
            RoadScene.PARKING -> {
                add("速度低于 3 m/s")
            }
            RoadScene.UNKNOWN -> add("数据不足")
        }
        if (f.isNight) add("夜间")
    }.take(3)

    private fun congestionFor(scene: RoadScene, f: SceneFeatures): CongestionLevel = when {
        scene == RoadScene.PARKING -> CongestionLevel.UNKNOWN
        f.medianSpeedMps < 4.0 && f.stopRatio > 0.55 -> CongestionLevel.STOP_AND_GO
        f.stopRatio > 0.35 || f.medianSpeedMps < 6.0 -> CongestionLevel.CONGESTED
        f.medianSpeedMps < 10.0 && f.stopRatio > 0.10 -> CongestionLevel.SLOW
        else -> CongestionLevel.FREE_FLOW
    }

    private fun gaussian(value: Double, mean: Double, sigma: Double): Double {
        val z = (value - mean) / sigma
        return -0.5 * z * z
    }

    private fun bool(condition: Boolean): Double = if (condition) 1.0 else 0.0

    private fun logAdd(a: Double, b: Double): Double {
        if (a == Double.NEGATIVE_INFINITY) return b
        if (b == Double.NEGATIVE_INFINITY) return a
        val maxValue = maxOf(a, b)
        return maxValue + ln(exp(a - maxValue) + exp(b - maxValue))
    }

    private fun normalizeLog(values: DoubleArray) {
        var maxValue = Double.NEGATIVE_INFINITY
        values.forEach { if (it > maxValue) maxValue = it }
        if (maxValue == Double.NEGATIVE_INFINITY) return
        var sum = 0.0
        for (i in values.indices) {
            values[i] = exp(values[i] - maxValue)
            sum += values[i]
        }
        if (sum <= 1e-12) return
        for (i in values.indices) values[i] = ln(values[i] / sum)
    }
}
