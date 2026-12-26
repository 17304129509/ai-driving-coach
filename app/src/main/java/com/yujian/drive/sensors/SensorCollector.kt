package com.yujian.drive.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import com.yujian.core.domain.model.AttitudeSample
import com.yujian.core.domain.model.AttitudeSource
import com.yujian.core.domain.model.ImuSample
import com.yujian.core.domain.model.SensorAvailability
import com.yujian.core.domain.model.Vec3

/**
 * 50 Hz IMU collection on a dedicated thread. We pair each accelerometer sample with
 * the latest gyro sample and pass the Android rotation vector through untouched when
 * available; the analysis core decides how much to trust it.
 */
class SensorCollector(
    context: Context,
    private val onImu: (ImuSample) -> Unit,
    private val onAttitude: (AttitudeSample) -> Unit,
    private val clock: SessionClock = SessionClock.start(),
) : SensorEventListener {

    private val sensorManager = context.getSystemService(SensorManager::class.java)
    private val thread = HandlerThread("yujian-imu").apply { start() }
    private val handler = Handler(thread.looper)

    private val accelerometer: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyroscope: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val rotationVector: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)

    private var latestGyroX = 0f
    private var latestGyroY = 0f
    private var latestGyroZ = 0f
    private var started = false

    fun start(): SensorAvailability {
        val manager = sensorManager ?: return SensorAvailability()
        val accel = accelerometer
        val gyro = gyroscope
        if (accel != null) manager.registerListener(this, accel, SensorManager.SENSOR_DELAY_GAME, handler)
        if (gyro != null) manager.registerListener(this, gyro, SensorManager.SENSOR_DELAY_GAME, handler)
        rotationVector?.let {
            manager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME, handler)
        }
        started = true
        return SensorAvailability(
            accelerometer = accel != null,
            gyroscope = gyro != null,
            rotationVector = rotationVector != null,
        )
    }

    fun stop() {
        if (started) {
            sensorManager?.unregisterListener(this)
            started = false
        }
        thread.quitSafely()
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                val timestamp = clock.wallMillisForElapsedNanos(event.timestamp)
                onImu(
                    ImuSample(
                        timestampMillis = timestamp,
                        accelX = event.values[0],
                        accelY = event.values[1],
                        accelZ = event.values[2],
                        gyroX = latestGyroX,
                        gyroY = latestGyroY,
                        gyroZ = latestGyroZ,
                    ),
                )
            }
            Sensor.TYPE_GYROSCOPE -> {
                latestGyroX = event.values[0]
                latestGyroY = event.values[1]
                latestGyroZ = event.values[2]
            }
            Sensor.TYPE_ROTATION_VECTOR,
            Sensor.TYPE_GAME_ROTATION_VECTOR,
            -> {
                if (event.values.size >= 4) {
                    val source = if (event.sensor.type == Sensor.TYPE_ROTATION_VECTOR) {
                        AttitudeSource.ABSOLUTE
                    } else {
                        AttitudeSource.RELATIVE
                    }
                    onAttitude(
                        AttitudeSample(
                            timestampMillis = clock.wallMillisForElapsedNanos(event.timestamp),
                            qx = event.values[0],
                            qy = event.values[1],
                            qz = event.values[2],
                            qw = event.values[3],
                            source = source,
                        ),
                    )
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
