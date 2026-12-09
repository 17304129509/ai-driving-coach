package com.yujian.core.data.replay

import com.yujian.core.domain.replay.ReplayEvidence
import org.json.JSONObject

internal fun ReplayEvidence.encodeReplay() = JSONObject()
    .put("frame", frame).put("model", model).put("source", source).put("rule", rule)
    .put("evidenceSource", evidenceSource).put("preview", previewJpeg)
    .put("suspected", suspected).put("depth", depthMeters).put("track", trackId).put("lane", laneId)
    .toString()

internal fun decodeReplay(raw: String): ReplayEvidence {
    val row = JSONObject(raw)
    return ReplayEvidence(
        row.getInt("frame"), row.getString("model"), row.getString("source"), row.getString("rule"),
        row.getString("evidenceSource"), row.getString("preview"), row.getBoolean("suspected"),
        row.optDouble("depth").takeIf(Double::isFinite), row.optLong("track").takeUnless { row.isNull("track") },
        row.optLong("lane").takeUnless { row.isNull("lane") },
    )
}
