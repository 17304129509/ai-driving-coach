package com.yujian.drive.sensors

import android.content.Context
import android.os.Build
import com.yujian.core.domain.model.AttitudeSample
import com.yujian.core.domain.model.ImuSample
import com.yujian.core.domain.model.LocationSample
import com.yujian.core.domain.model.VehicleSample
import com.yujian.drive.BuildConfig
import org.json.JSONObject
import java.io.BufferedWriter
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Opt-in raw capture for M17 phone data collection. Writes one CSV per trip into the
 * app-private external files dir (`Android/data/com.yujian.drive/files/capture/`).
 *
 * The CSV stores the device-frame IMU, the rotation-vector attitude, the GPS fix and the
 * vehicle-frame accelerations/yaw rate produced by a second [VehicleProjector] fed with
 * exactly the same samples as the live engine. That makes later training independent of
 * the app's threshold detector while still matching the frames the model expects.
 *
 * Nothing is uploaded; the switch defaults off and lives in AppSettings.
 */
class CaptureLogger(
    context: Context,
    private val tripId: String,
    private val clock: SessionClock,
) {
    private val appContext = context.applicationContext
    private val dir: File = (appContext.getExternalFilesDir("capture") ?: appContext.filesDir)
    private val file = File(dir, "trip-$tripId.csv")
    private val metaFile = File(dir, "trip-$tripId.meta.json")
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "yujian-capture").apply { isDaemon = true }
    }

    @Volatile
    private var closed = false
    private var writer: BufferedWriter? = null
    private var writesSinceFlush = 0

    val path: String get() = file.absolutePath

    fun start(videoEnabled: Boolean, economyMode: Boolean, requestedRaw: Boolean) {
        runCatching {
            dir.mkdirs()
            metaFile.writeText(
                JSONObject().apply {
                    put("tripId", tripId)
                    put("clockStartWallMillis", clock.startWallMillis)
                    put("clockStartElapsedRealtimeNanos", clock.startElapsedRealtimeNanos)
                    put("deviceManufacturer", Build.MANUFACTURER)
                    put("deviceModel", Build.MODEL)
                    put("androidSdk", Build.VERSION.SDK_INT)
                    put("androidRelease", Build.VERSION.RELEASE)
                    put("appVersion", BuildConfig.VERSION_NAME)
                    put("videoEnabled", videoEnabled)
                    put("economyMode", economyMode)
                    put("rawCaptureRequested", requestedRaw)
                    put(
                        "note",
                        "vehicle channels come from a second VehicleProjector fed with the same " +
                            "IMU/attitude/GPS stream as the live engine; timestamps are SessionClock wall ms",
                    )
                }.toString(2),
                Charsets.UTF_8,
            )
            executor.execute {
                writer = file.bufferedWriter(Charsets.UTF_8).also { it.write(HEADER); it.write("\n") }
            }
        }
    }

    fun logFrame(
        imu: ImuSample,
        attitude: AttitudeSample?,
        location: LocationSample?,
        vehicle: VehicleSample,
    ) {
        if (closed) return
        val line = buildString(192) {
            append(imu.timestampMillis).append(',')
            append(imu.accelX).append(',').append(imu.accelY).append(',').append(imu.accelZ).append(',')
            append(imu.gyroX).append(',').append(imu.gyroY).append(',').append(imu.gyroZ).append(',')
            append(attitude?.qx ?: "").append(',')
            append(attitude?.qy ?: "").append(',')
            append(attitude?.qz ?: "").append(',')
            append(attitude?.qw ?: "").append(',')
            append(attitude?.source?.name ?: "").append(',')
            append(vehicle.longitudinalAccel).append(',')
            append(vehicle.lateralAccel).append(',')
            append(vehicle.verticalAccel).append(',')
            append(vehicle.yawRate).append(',')
            append(vehicle.speedMps).append(',')
            append(vehicle.gpsCorroborated).append(',')
            append(vehicle.forwardAxisConfidence).append(',')
            append(vehicle.isStationary).append(',')
            append(location?.latitude ?: "").append(',')
            append(location?.longitude ?: "").append(',')
            append(location?.accuracyMeters ?: "").append(',')
            append(location?.hasSpeed ?: false).append(',')
            append(location?.provider?.name ?: "")
        }
        val payload = "$line\n"
        runCatching {
            executor.execute {
                if (closed) return@execute
                runCatching {
                    val out = writer ?: return@execute
                    out.write(payload)
                    writesSinceFlush++
                    if (writesSinceFlush >= FLUSH_EVERY) {
                        out.flush()
                        writesSinceFlush = 0
                    }
                }
            }
        }
    }

    fun stop() {
        if (closed) return
        closed = true
        runCatching {
            executor.submit {
                runCatching {
                    writer?.flush()
                    writer?.close()
                }
                writer = null
            }.get(2, TimeUnit.SECONDS)
        }
        executor.shutdown()
    }

    companion object {
        private const val FLUSH_EVERY = 100
        private const val HEADER =
            "wall_ms,ax,ay,az,gx,gy,gz,qx,qy,qz,qw,attitude_source," +
                "longitudinal,lateral,vertical,yaw_rate,speed_mps,gps_corroborated," +
                "forward_confidence,stationary,lat,lon,accuracy_m,has_speed,provider"
    }
}
