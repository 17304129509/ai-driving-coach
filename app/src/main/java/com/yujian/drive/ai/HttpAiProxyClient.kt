package com.yujian.drive.ai

import com.yujian.core.domain.explain.AiFallbackReason
import com.yujian.core.domain.explain.AiProxyTransport
import com.yujian.core.domain.explain.EventExplanationFactPayload
import com.yujian.core.domain.explain.PeriodStatsFact
import com.yujian.core.domain.explain.ProxyEventResponse
import com.yujian.core.domain.explain.ProxyWeeklyReportResponse
import com.yujian.core.domain.explain.WeeklyReportFactPayload
import com.yujian.core.domain.explain.WeeklyReportSummary
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

/**
 * Keyless Android HTTP client talking ONLY to Yujian's self-hosted DeepSeek proxy.
 *
 * Enforces a hard 2-second timeout and strictly serializes whitelisted structured facts only
 * (zero video, images, raw GPS coordinates, trajectories, or personal names).
 */
class HttpAiProxyClient(
    private val baseUrlProvider: () -> String,
    private val connectTimeoutMs: Int = 1_500,
    private val readTimeoutMs: Int = 2_000,
    private val faultHeaderProvider: () -> String? = { null },
) : AiProxyTransport {

    override fun requestEventExplanation(payload: EventExplanationFactPayload): ProxyEventResponse {
        val baseUrl = baseUrlProvider().trim().trimEnd('/')
        if (baseUrl.isBlank()) {
            return ProxyEventResponse(ok = false, fallbackReason = AiFallbackReason.PROXY_UNCONFIGURED)
        }
        val body = JSONObject().apply {
            put("driverKey", payload.driverKey)
            put("source", payload.source.name)
            put("correctionVersion", payload.correctionVersion)
            put("eventType", payload.eventType.name)
            payload.timeHeadwaySeconds?.let { put("timeHeadwaySeconds", it) }
            payload.timeToCollisionSeconds?.let { put("timeToCollisionSeconds", it) }
            payload.distanceMeters?.let { put("distanceMeters", it) }
            put("scene", payload.scene.name)
            payload.speedKph?.let { put("speedKph", it) }
            put("durationSeconds", payload.durationSeconds)
            put("peakValue", payload.peakValue)
            payload.timeLabel?.let { put("timeLabel", it) }
            if (payload.driverActionObserved != null) {
                put("driverActionObserved", payload.driverActionObserved)
            } else {
                put("driverActionObserved", JSONObject.NULL)
            }
            put("repeatedThisWeek", payload.repeatedThisWeek)
            put("confidence", payload.confidence)
        }
        val (status, json, errReason) = postJson("$baseUrl/v1/explain/event", body)
        if (errReason != null) {
            return ProxyEventResponse(ok = false, fallbackReason = errReason)
        }
        if (json == null || !json.optBoolean("ok", false)) {
            return ProxyEventResponse(
                ok = false,
                fallbackReason = parseReason(json?.optString("fallbackReason"), status),
            )
        }
        val exp = json.optJSONObject("explanation")
            ?: return ProxyEventResponse(ok = false, fallbackReason = AiFallbackReason.SCHEMA_ERROR)
        return ProxyEventResponse(
            ok = true,
            whatHappened = exp.optString("whatHappened"),
            why = exp.optString("why"),
            whatYouDid = exp.optString("whatYouDid"),
            nextAction = exp.optString("nextAction"),
            modelVersion = json.optString("model", "deepseek-chat"),
            cacheHit = json.optBoolean("cacheHit", false),
        )
    }

    override fun requestWeeklyReportSummary(payload: WeeklyReportFactPayload): ProxyWeeklyReportResponse {
        val baseUrl = baseUrlProvider().trim().trimEnd('/')
        if (baseUrl.isBlank()) {
            return ProxyWeeklyReportResponse(ok = false, fallbackReason = AiFallbackReason.PROXY_UNCONFIGURED)
        }
        val body = JSONObject().apply {
            put("driverKey", payload.driverKey)
            put("source", payload.source.name)
            put("periodDays", payload.periodDays)
            put("periodEndDate", payload.periodEndDate)
            put("correctionVersion", payload.correctionVersion)
            put("currentStats", statsJson(payload.currentStats))
            payload.previousStats?.let { put("previousStats", statsJson(it)) }
            put(
                "eventSamples",
                JSONArray().apply {
                    payload.cappedSamples().forEach { s ->
                        put(
                            JSONObject().apply {
                                put("eventType", s.eventType.name)
                                put("scene", s.scene.name)
                                s.timeLabel?.let { put("timeLabel", it) }
                                s.speedKph?.let { put("speedKph", it) }
                                s.timeHeadwaySeconds?.let { put("timeHeadwaySeconds", it) }
                                put("durationSeconds", s.durationSeconds)
                            },
                        )
                    }
                },
            )
            put("resolvedHabits", JSONArray(payload.resolvedHabits))
            payload.driverGoal?.let { put("driverGoal", it) }
        }
        val (status, json, errReason) = postJson("$baseUrl/v1/summary/weekly-report", body)
        if (errReason != null) {
            return ProxyWeeklyReportResponse(ok = false, fallbackReason = errReason)
        }
        if (json == null || !json.optBoolean("ok", false)) {
            return ProxyWeeklyReportResponse(
                ok = false,
                fallbackReason = parseReason(json?.optString("fallbackReason"), status),
            )
        }
        val sum = json.optJSONObject("summary")
            ?: return ProxyWeeklyReportResponse(ok = false, fallbackReason = AiFallbackReason.SCHEMA_ERROR)
        return ProxyWeeklyReportResponse(
            ok = true,
            summary = WeeklyReportSummary(
                periodFacts = sum.optString("periodFacts"),
                comparisonToPrevious = sum.optString("comparisonToPrevious"),
                nextPeriodAction = sum.optString("nextPeriodAction"),
            ),
            modelVersion = json.optString("model", "deepseek-chat"),
            cacheHit = json.optBoolean("cacheHit", false),
        )
    }

    private fun statsJson(s: PeriodStatsFact): JSONObject = JSONObject().apply {
        put("tripCount", s.tripCount)
        put("distanceKm", s.distanceKm)
        put("totalEvents", s.totalEvents)
        put("relapseCount", s.relapseCount)
        put("resolvedCount", s.resolvedCount)
        put("validFollowingMinutes", s.validFollowingMinutes)
        if (s.eventCountsByType.isNotEmpty()) {
            put("eventCountsByType", JSONObject().apply { s.eventCountsByType.forEach { (k, v) -> put(k.name, v) } })
        }
        if (s.sceneCounts.isNotEmpty()) {
            put("sceneCounts", JSONObject().apply { s.sceneCounts.forEach { (k, v) -> put(k.name, v) } })
        }
    }

    private fun postJson(urlStr: String, body: JSONObject): Triple<Int, JSONObject?, AiFallbackReason?> {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                faultHeaderProvider()?.takeIf { it.isNotBlank() }?.let {
                    setRequestProperty("X-Yujian-Fault", it)
                }
            }
            conn.outputStream.use { out ->
                out.write(body.toString().toByteArray(Charsets.UTF_8))
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.use { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() }.orEmpty()
            val parsed = runCatching { JSONObject(text) }.getOrNull()
            Triple(code, parsed, null)
        } catch (_: SocketTimeoutException) {
            Triple(0, null, AiFallbackReason.TIMEOUT_2S)
        } catch (_: Exception) {
            Triple(0, null, AiFallbackReason.OFFLINE)
        } finally {
            conn?.disconnect()
        }
    }

    private fun parseReason(raw: String?, httpStatus: Int): AiFallbackReason {
        if (!raw.isNullOrBlank()) {
            runCatching { AiFallbackReason.valueOf(raw) }.getOrNull()?.let { return it }
        }
        return when (httpStatus) {
            429 -> AiFallbackReason.RATE_LIMITED
            422 -> AiFallbackReason.SCHEMA_ERROR
            else -> AiFallbackReason.SERVER_ERROR
        }
    }
}
