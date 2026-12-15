package com.yujian.core.domain.model

/** Road situation inferred from motion, vision and optional navigation context. */
enum class RoadScene(val labelZh: String) {
    HIGHWAY("高速"),
    URBAN("城市道路"),
    RAMP("匝道/并线"),
    INTERSECTION("路口"),
    CONGESTION("拥堵"),
    PARKING("停车/低速"),
    UNKNOWN("路型未知"),
}

enum class CongestionLevel(val labelZh: String) {
    FREE_FLOW("畅通"),
    SLOW("缓行"),
    CONGESTED("拥堵"),
    STOP_AND_GO("走走停停"),
    UNKNOWN("未知"),
}

enum class RoadClass {
    HIGHWAY,
    EXPRESSWAY,
    ARTERIAL,
    LOCAL,
    RAMP,
    UNKNOWN,
}

enum class ContextSource {
    OFFLINE_INFERENCE,
    BAIDU,
    USER,
    DEMO,
}

/**
 * Optional navigation context. The offline engine produces a best-effort version;
 * a map SDK adapter can supply a richer one without changing the analysis pipeline.
 */
data class NavigationContext(
    val timestampMillis: Long,
    val roadName: String? = null,
    val roadClass: RoadClass = RoadClass.UNKNOWN,
    val speedLimitKph: Int? = null,
    val isIntersection: Boolean = false,
    val isRamp: Boolean = false,
    val congestion: CongestionLevel = CongestionLevel.UNKNOWN,
    val source: ContextSource = ContextSource.OFFLINE_INFERENCE,
)

/** Features computed over a short window; the input to scene inference. */
data class SceneFeatures(
    val timestampMillis: Long,
    val speedMps: Double,
    val medianSpeedMps: Double,
    val speedStdMps: Double,
    val stopRatio: Double,
    val curvaturePerMeter: Double,
    val headingChangeDeg: Double,
    val elevationRateMps: Double,
    val timeHeadwaySeconds: Double?,
    val laneConfidence: Double,
    val isNight: Boolean,
    val windowSeconds: Double,
)

enum class SceneInferenceMode(val labelZh: String) {
    ONLINE_FORWARD("在线前向滤波"),
    OFFLINE_VITERBI("离线维特比平滑"),
    NAVIGATION_OVERRIDE("导航路型覆盖"),
}

data class SceneSnapshot(
    val timestampMillis: Long,
    val scene: RoadScene,
    val confidence: Double,
    val isNight: Boolean,
    val speedLimitKph: Int? = null,
    val congestion: CongestionLevel = CongestionLevel.UNKNOWN,
    val reasons: List<String> = emptyList(),
    val source: ContextSource = ContextSource.OFFLINE_INFERENCE,
    val inferenceMode: SceneInferenceMode = SceneInferenceMode.ONLINE_FORWARD,
    val posteriorDistribution: Map<RoadScene, Double> = emptyMap(),
    val uncertain: Boolean = false,
    val modelVersion: String = "scene-hmm-6state-v1",
)

data class SceneSegment(
    val startMillis: Long,
    val endMillis: Long,
    val scene: RoadScene,
    val confidence: Double,
    val isNight: Boolean,
)
