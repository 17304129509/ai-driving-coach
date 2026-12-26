package com.yujian.drive.sensors

import android.content.Context
import com.baidu.location.BDLocation
import com.baidu.location.BDLocationListener
import com.baidu.location.LocationClient
import com.baidu.location.LocationClientOption
import com.yujian.core.domain.model.ContextSource
import com.yujian.core.domain.model.LocationProvider
import com.yujian.core.domain.model.LocationSample
import com.yujian.core.domain.model.NavigationContext
import com.yujian.core.domain.model.RoadClass

/**
 * Baidu Location SDK adapter. It is optional and strictly best-effort: an invalid
 * AK, a missing native ABI or a network failure must never break the local system
 * GPS pipeline. All callbacks simply feed the same [LocationSample] model.
 */
class BaiduLocationProvider(
    private val context: Context,
    private val ak: String,
    private val onLocation: (LocationSample) -> Unit,
    private val onNavigation: (NavigationContext) -> Unit,
    private val onStatus: (String) -> Unit,
    private val clock: SessionClock = SessionClock.start(),
) {
    private var client: LocationClient? = null
    private val listener = object : BDLocationListener {
        override fun onReceiveLocation(location: BDLocation?) {
            location ?: return
            handle(location)
        }
    }
    private var lastStatus: String? = null

    fun start(): Boolean {
        if (ak.isBlank()) {
            report("未配置百度 AK，使用系统定位")
            return false
        }
        return runCatching {
            // Required from Baidu Location SDK 9.2.9+: consent must be set before
            // constructing LocationClient.
            LocationClient.setAgreePrivacy(true)
            val option = LocationClientOption().apply {
                setCoorType("wgs84")
                setScanSpan(1_000)
                setOpenGps(true)
                setIsNeedAddress(true)
                setIsNeedLocationDescribe(true)
                setIsNeedAltitude(true)
                setNeedNewVersionRgc(true)
                setIgnoreKillProcess(true)
                setLocationMode(LocationClientOption.LocationMode.Hight_Accuracy)
            }
            val locationClient = LocationClient(context, option)
            locationClient.registerLocationListener(listener)
            locationClient.start()
            client = locationClient
            true
        }.getOrElse { error ->
            report("百度定位不可用，已回退系统 GPS：${error.message ?: error.javaClass.simpleName}")
            false
        }
    }

    fun stop() {
        runCatching { client?.unRegisterLocationListener(listener) }
        runCatching { client?.stop() }
        client = null
    }

    private fun handle(location: BDLocation) {
        val type = location.locType
        if (isKeyError(type)) {
            report("百度 AK 校验失败，请检查包名与 SHA1（已回退系统 GPS）")
            return
        }
        if (!isValidFix(type)) {
            return
        }
        val timestamp = clock.wallMillisNow()
        val speedKmh = location.speed.toDouble().coerceAtLeast(0.0)
        val bearing = location.direction.toDouble()
        val accuracy = location.radius.toDouble().takeIf { it > 0.0 } ?: 50.0
        val roadName = location.street?.takeIf { it.isNotBlank() }
            ?: location.locationDescribe?.takeIf { it.isNotBlank() }

        onLocation(
            LocationSample(
                timestampMillis = timestamp,
                latitude = location.latitude,
                longitude = location.longitude,
                speedMps = speedKmh / 3.6,
                bearingDegrees = if (bearing >= 0) bearing else 0.0,
                accuracyMeters = accuracy,
                altitudeMeters = location.altitude,
                hasSpeed = type == BDLocation.TypeGpsLocation ||
                    type == BDLocation.TypeGnssLocation ||
                    speedKmh > 1.0,
                hasBearing = bearing >= 0,
                provider = LocationProvider.BAIDU,
            ),
        )

        val road = roadName.orEmpty()
        val lower = road.lowercase()
        val isRamp = lower.contains("匝道") || lower.contains("引桥")
        val isIntersection = lower.contains("路口") || lower.contains("交叉") ||
            lower.contains("十字") || lower.contains("红绿灯")
        val roadClass = when {
            isRamp -> RoadClass.RAMP
            lower.contains("高速") || lower.contains("高架") ||
                lower.contains("快速路") || lower.contains("环线") || lower.contains("环城") ->
                RoadClass.HIGHWAY
            isIntersection -> RoadClass.ARTERIAL
            else -> RoadClass.UNKNOWN
        }
        onNavigation(
            NavigationContext(
                timestampMillis = timestamp,
                roadName = roadName,
                roadClass = roadClass,
                isIntersection = isIntersection,
                isRamp = isRamp,
                source = ContextSource.BAIDU,
            ),
        )
        report("百度定位已启用")
    }

    private fun isValidFix(type: Int): Boolean = type == BDLocation.TypeGpsLocation ||
        type == BDLocation.TypeGnssLocation ||
        type == BDLocation.TypeNetWorkLocation ||
        type == BDLocation.TypeOffLineLocation ||
        type == BDLocation.TypeCoarseLocation ||
        type == BDLocation.TypeCacheLocation

    private fun isKeyError(type: Int): Boolean = type == BDLocation.TypeServerCheckKeyError ||
        type == BDLocation.TypeServerDecryptError ||
        type == BDLocation.TypeServerCheckFlowError

    private fun report(message: String) {
        if (message == lastStatus) return
        lastStatus = message
        onStatus(message)
    }
}
