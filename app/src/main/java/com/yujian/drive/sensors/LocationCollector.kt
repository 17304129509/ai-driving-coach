package com.yujian.drive.sensors

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import androidx.core.content.ContextCompat
import com.yujian.core.domain.model.LocationProvider
import com.yujian.core.domain.model.LocationSample

/** GPS + network location at roughly 1 Hz, mapped into the analysis core's model. */
class LocationCollector(
    private val context: Context,
    private val onLocation: (LocationSample) -> Unit,
    private val clock: SessionClock = SessionClock.start(),
) : LocationListener {

    private val locationManager = context.getSystemService(LocationManager::class.java)
    private var started = false

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (!hasPermission() || locationManager == null) return false
        return try {
            if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    1_000L,
                    0f,
                    this,
                    Looper.getMainLooper(),
                )
            }
            if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                locationManager.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER,
                    5_000L,
                    0f,
                    this,
                    Looper.getMainLooper(),
                )
            }
            locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { onLocation(it.toSample()) }
            started = true
            true
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    fun stop() {
        if (!started) return
        runCatching { locationManager?.removeUpdates(this) }
        started = false
    }

    override fun onLocationChanged(location: Location) {
        onLocation(location.toSample())
    }

    private fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun Location.toSample(): LocationSample = LocationSample(
        timestampMillis = clock.wallMillisForElapsedNanos(elapsedRealtimeNanos),
        latitude = latitude,
        longitude = longitude,
        speedMps = if (hasSpeed()) speed.toDouble() else 0.0,
        bearingDegrees = if (hasBearing()) bearing.toDouble() else 0.0,
        accuracyMeters = if (hasAccuracy()) accuracy.toDouble() else 50.0,
        altitudeMeters = if (hasAltitude()) altitude else 0.0,
        hasSpeed = hasSpeed(),
        hasBearing = hasBearing(),
        provider = when (provider) {
            LocationManager.GPS_PROVIDER -> LocationProvider.GPS
            LocationManager.NETWORK_PROVIDER -> LocationProvider.NETWORK
            else -> LocationProvider.UNKNOWN
        },
    )
}
