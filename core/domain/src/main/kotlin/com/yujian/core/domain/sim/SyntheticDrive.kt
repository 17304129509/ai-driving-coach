package com.yujian.core.domain.sim

import com.yujian.core.domain.model.AttitudeSample
import com.yujian.core.domain.model.AttitudeSource
import com.yujian.core.domain.model.DrivingEvent
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.ImuSample
import com.yujian.core.domain.model.LaneObservation
import com.yujian.core.domain.model.LeadVehicleObservation
import com.yujian.core.domain.model.LocationSample
import com.yujian.core.domain.model.LocationProvider
import com.yujian.core.domain.model.MathUtils
import com.yujian.core.domain.model.Quaternion
import com.yujian.core.domain.model.RoadScene
import com.yujian.core.domain.model.SceneSegment
import com.yujian.core.domain.model.TripRecording
import com.yujian.core.domain.model.TripSource
import com.yujian.core.domain.model.Vec3
import com.yujian.core.domain.model.VisionSample
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class DeviceMount(
    val qDeviceToVehicle: Quaternion,
) {
    companion object {
        /**
         * Portrait phone on a vent mount: device X points to the car's right,
         * device Y up, device -Z through the windshield.
         */
        fun portraitVent(tiltDegrees: Double = 12.0, yawDegrees: Double = 3.0): DeviceMount {
            val base = Quaternion.fromBasis(
                xAxis = Vec3(0.0, -1.0, 0.0),
                yAxis = Vec3(0.0, 0.0, 1.0),
                zAxis = Vec3(-1.0, 0.0, 0.0),
            )
            val tilt = Quaternion.fromAxisAngle(Vec3(1.0, 0.0, 0.0), tiltDegrees * MathUtils.DEG_TO_RAD)
            val yaw = Quaternion.fromAxisAngle(Vec3(0.0, 1.0, 0.0), yawDegrees * MathUtils.DEG_TO_RAD)
            return DeviceMount((base * tilt * yaw).normalized())
        }

        fun landscapeVent(): DeviceMount {
            val base = Quaternion.fromBasis(
                xAxis = Vec3(0.0, 0.0, 1.0),
                yAxis = Vec3(-1.0, 0.0, 0.0),
                zAxis = Vec3(0.0, -1.0, 0.0),
            )
            return DeviceMount(base)
        }
    }
}

data class ScriptSegment(
    val durationSeconds: Double,
    val startSpeedMps: Double,
    val endSpeedMps: Double,
    val curvaturePerMeter: Double = 0.0,
    val scene: RoadScene = RoadScene.URBAN,
    val followingStartMeters: Double? = null,
    val followingEndMeters: Double? = null,
    val egoOffsetStartMeters: Double = 0.0,
    val egoOffsetEndMeters: Double = 0.0,
    val roughRoad: Double = 0.0,
    val bumpsAtSeconds: List<Double> = emptyList(),
    val gpsDropout: Boolean = false,
    val night: Boolean = false,
    val expectEvent: EventType? = null,
    val note: String = "",
) {
    init {
        require(durationSeconds > 0.0) { "segment duration must be positive" }
    }
}

data class DriveScript(
    val id: String,
    val name: String,
    val startEpochMillis: Long,
    val segments: List<ScriptSegment>,
    val mount: DeviceMount = DeviceMount.portraitVent(),
    val baseLatitude: Double = 31.2304,
    val baseLongitude: Double = 121.4737,
    val baseAltitudeMeters: Double = 8.0,
)

data class ExpectedEvent(
    val type: EventType,
    val startMillis: Long,
    val endMillis: Long,
    val scene: RoadScene,
    val note: String = "",
)

data class SyntheticDrive(
    val script: DriveScript,
    val recording: TripRecording,
    val expectedEvents: List<ExpectedEvent>,
    val groundTruthScenes: List<SceneSegment>,
)

/**
 * Generates a physically consistent drive: speed and lateral acceleration produce
 * the IMU signals and GPS track, the phone mount rotates them into the device frame,
 * and the camera observations are sampled from the same ground truth.
 *
 * This is the backbone of both the regression suite and the in-app demo. It is not
 * a claim that synthetic data replaces road testing; it is how we make the pipeline
 * reproducible before a real car is available.
 */
class SyntheticDriveGenerator {

    fun generate(script: DriveScript, sampleRateHz: Int = 50): SyntheticDrive {
        val totalSeconds = script.segments.sumOf { it.durationSeconds }
        val dt = 1.0 / sampleRateHz
        val imu = ArrayList<ImuSample>((totalSeconds * sampleRateHz).toInt() + 16)
        val attitudes = ArrayList<AttitudeSample>(imu.size)
        val locations = ArrayList<LocationSample>((totalSeconds * 2).toInt() + 16)
        val vision = ArrayList<VisionSample>((totalSeconds * 5).toInt() + 16)
        val expected = mutableListOf<ExpectedEvent>()
        val sceneSegments = mutableListOf<SceneSegment>()

        val noise = Noise(script.id.hashCode().toLong())
        var t = 0.0
        var speed = script.segments.first().startSpeedMps
        var heading = Math.toRadians(35.0) // clockwise from north
        var east = 0.0
        var north = 0.0
        var altitude = script.baseAltitudeMeters

        var lastGpsSecond = -1
        var lastVision50ms = -1L

        script.segments.forEach { segment ->
            val startTime = t
            val steps = (segment.durationSeconds / dt).toInt().coerceAtLeast(1)
            val segmentStartHeading = heading
            val segmentStartEast = east
            val segmentStartNorth = north
            val segmentStartSpeed = speed
            val segmentStartAltitude = altitude

            for (step in 0 until steps) {
                val u = step.toDouble() / steps
                speed = (segmentStartSpeed + (segment.endSpeedMps - segmentStartSpeed) * u).coerceAtLeast(0.0)
                val aLong = (segment.endSpeedMps - segmentStartSpeed) / segment.durationSeconds
                val yawRateWorld = -speed * segment.curvaturePerMeter
                heading += yawRateWorld * dt
                east += sin(heading) * speed * dt
                north += cos(heading) * speed * dt
                altitude = segmentStartAltitude + 1.5 * sin(segment.curvaturePerMeter * 100.0 * u)

                val aLat = speed * speed * segment.curvaturePerMeter
                val bump = bumpSignal(segment, step * dt, noise)
                val roughness = segment.roughRoad * (noise.bipolar() * 0.7 + noise.bipolar() * 0.3)
                val aVert = bump + roughness

                val qVehicleToWorld = Quaternion.fromHeadingRad(heading)
                val qDeviceToWorld = (qVehicleToWorld * script.mount.qDeviceToVehicle).normalized()
                val vehicleAccel = Vec3(aLong, aLat, MathUtils.GRAVITY + aVert)
                val accelDevice = script.mount.qDeviceToVehicle.conjugate().rotate(vehicleAccel)
                val gyroWorld = Vec3(noise.bipolar() * 0.004, noise.bipolar() * 0.004, yawRateWorld + noise.bipolar() * 0.004)
                val gyroDevice = script.mount.qDeviceToVehicle.conjugate().rotate(gyroWorld)

                val timestamp = script.startEpochMillis + (t * 1000.0).toLong()
                imu += ImuSample(
                    timestampMillis = timestamp,
                    accelX = (accelDevice.x + noise.bipolar() * 0.12).toFloat(),
                    accelY = (accelDevice.y + noise.bipolar() * 0.12).toFloat(),
                    accelZ = (accelDevice.z + noise.bipolar() * 0.12).toFloat(),
                    gyroX = (gyroDevice.x + noise.bipolar() * 0.003).toFloat(),
                    gyroY = (gyroDevice.y + noise.bipolar() * 0.003).toFloat(),
                    gyroZ = (gyroDevice.z + noise.bipolar() * 0.003).toFloat(),
                )
                attitudes += AttitudeSample(
                    timestampMillis = timestamp,
                    qw = qDeviceToWorld.w.toFloat(),
                    qx = qDeviceToWorld.x.toFloat(),
                    qy = qDeviceToWorld.y.toFloat(),
                    qz = qDeviceToWorld.z.toFloat(),
                    source = AttitudeSource.ABSOLUTE,
                )

                val second = (t / 1.0).toInt()
                if (!segment.gpsDropout && second != lastGpsSecond) {
                    lastGpsSecond = second
                    val latitude = script.baseLatitude + north / 111_320.0
                    val longitude = script.baseLongitude + east / (111_320.0 * cos(Math.toRadians(script.baseLatitude)))
                    val headingDeg = (heading * MathUtils.RAD_TO_DEG).mod(360.0)
                    locations += LocationSample(
                        timestampMillis = timestamp,
                        latitude = latitude + noise.bipolar() * 0.000006,
                        longitude = longitude + noise.bipolar() * 0.000006,
                        speedMps = (speed + noise.bipolar() * 0.15).coerceAtLeast(0.0),
                        bearingDegrees = (headingDeg + noise.bipolar() * 0.8).mod(360.0),
                        accuracyMeters = 3.5 + noise.bipolar() * 0.5,
                        altitudeMeters = altitude,
                        hasSpeed = true,
                        hasBearing = speed > 1.0,
                        provider = LocationProvider.GPS,
                    )
                }

                val visionTick = (t * 5.0).toLong()
                if (visionTick != lastVision50ms) {
                    lastVision50ms = visionTick
                    val following = followingAt(segment, u)
                    val egoOffset = segment.egoOffsetStartMeters +
                        (segment.egoOffsetEndMeters - segment.egoOffsetStartMeters) * u
                    val confidence = when {
                        segment.night -> 0.66
                        segment.roughRoad > 0.5 -> 0.72
                        else -> 0.88
                    } * (0.92 + noise.bipolar() * 0.05)
                    val lane = if (noise.uniform() > 0.04) {
                        LaneObservation(
                            timestampMillis = timestamp,
                            connected = true,
                            offsetMeters = egoOffset + noise.bipolar() * 0.04,
                            laneWidthMeters = 3.5,
                            headingErrorRad = noise.bipolar() * 0.01,
                            curvaturePerMeter = segment.curvaturePerMeter,
                            confidence = confidence.coerceIn(0.2, 0.95),
                        )
                    } else {
                        null
                    }
                    val lead = if (following != null && following > 2.0 && speed > 1.0) {
                        val thw = following / speed
                        val relative = followingAt(segment, (u + 0.02).coerceAtMost(1.0))?.let { next ->
                            (next - following) / 0.2
                        }
                        val ttc = if (relative != null && relative < -0.2) following / -relative else null
                        LeadVehicleObservation(
                            timestampMillis = timestamp,
                            distanceMeters = following + noise.bipolar() * following * 0.02,
                            relativeSpeedMps = relative,
                            timeHeadwaySeconds = thw,
                            timeToCollisionSeconds = ttc,
                            laneOverlap = 0.95,
                            confidence = (confidence * 0.95).coerceIn(0.2, 0.95),
                        )
                    } else {
                        null
                    }
                    vision += VisionSample(timestamp, lane, lead, confidence.coerceIn(0.1, 0.98))
                }

                t += dt
            }

            val segmentEndTime = t
            sceneSegments += SceneSegment(
                startMillis = script.startEpochMillis + (startTime * 1000).toLong(),
                endMillis = script.startEpochMillis + (segmentEndTime * 1000).toLong(),
                scene = segment.scene,
                confidence = 0.9,
                isNight = segment.night,
            )
            segment.expectEvent?.let { type ->
                expected += ExpectedEvent(
                    type = type,
                    startMillis = script.startEpochMillis + (startTime * 1000).toLong(),
                    endMillis = script.startEpochMillis + (segmentEndTime * 1000).toLong(),
                    scene = segment.scene,
                    note = segment.note,
                )
            }
        }

        val endMillis = script.startEpochMillis + (t * 1000.0).toLong()
        val recording = TripRecording(
            id = script.id,
            startedAtMillis = script.startEpochMillis,
            endedAtMillis = endMillis,
            imu = imu,
            attitudes = attitudes,
            locations = locations,
            vision = vision,
            source = TripSource.DEMO,
            cameraEnabled = true,
            gpsEnabled = true,
        )
        return SyntheticDrive(script, recording, expected, sceneSegments)
    }

    private fun followingAt(segment: ScriptSegment, u: Double): Double? {
        val start = segment.followingStartMeters ?: return null
        val end = segment.followingEndMeters ?: start
        return start + (end - start) * u
    }

    private fun bumpSignal(segment: ScriptSegment, seconds: Double, noise: Noise): Double {
        var sum = 0.0
        segment.bumpsAtSeconds.forEach { bumpAt ->
            val local = seconds - bumpAt
            if (local in 0.0..0.35) {
                sum += 7.5 * sin(2.0 * PI * 11.0 * local) * (1.0 - local / 0.35)
            }
        }
        return sum
    }

    private class Noise(private var state: Long) {
        fun nextLong(): Long {
            state = state * 6364136223846793005L + 1442695040888963407L
            return state
        }

        fun bipolar(): Double = ((nextLong() ushr 11).toDouble() / (1L shl 53).toDouble()) * 2.0 - 1.0

        fun uniform(): Double = (nextLong() ushr 11).toDouble() / (1L shl 53).toDouble()

        fun gaussian(): Double = (bipolar() + bipolar() + bipolar()) / sqrt(3.0)
    }
}

object DemoScripts {
    fun eveningRampCommute(startMillis: Long): DriveScript = DriveScript(
        id = "demo-evening-ramp",
        name = "晚高峰 · 匝道并线",
        startEpochMillis = startMillis,
        segments = listOf(
            ScriptSegment(
                durationSeconds = 70.0,
                startSpeedMps = 8.0,
                endSpeedMps = 13.0,
                scene = RoadScene.URBAN,
                followingStartMeters = 26.0,
                followingEndMeters = 24.0,
                note = "城市道路暖机",
            ),
            ScriptSegment(
                durationSeconds = 14.0,
                startSpeedMps = 13.0,
                endSpeedMps = 10.5,
                curvaturePerMeter = 0.004,
                scene = RoadScene.RAMP,
                followingStartMeters = 20.0,
                followingEndMeters = 12.0,
                note = "进匝道，前车开始减速",
            ),
            ScriptSegment(
                durationSeconds = 9.0,
                startSpeedMps = 10.5,
                endSpeedMps = 10.5,
                curvaturePerMeter = 0.012,
                scene = RoadScene.RAMP,
                followingStartMeters = 8.0,
                followingEndMeters = 8.0,
                egoOffsetStartMeters = 0.2,
                egoOffsetEndMeters = 0.5,
                expectEvent = EventType.TAILGATING,
                note = "跟到 0.76 秒",
            ),
            ScriptSegment(
                durationSeconds = 12.0,
                startSpeedMps = 10.5,
                endSpeedMps = 13.0,
                curvaturePerMeter = 0.010,
                scene = RoadScene.RAMP,
                followingStartMeters = 8.0,
                followingEndMeters = 24.0,
                egoOffsetStartMeters = 0.5,
                egoOffsetEndMeters = 0.0,
                note = "松油恢复车距",
            ),
            ScriptSegment(
                durationSeconds = 45.0,
                startSpeedMps = 22.0,
                endSpeedMps = 25.0,
                scene = RoadScene.HIGHWAY,
                followingStartMeters = 48.0,
                followingEndMeters = 50.0,
                note = "高速稳定跟车",
            ),
            ScriptSegment(
                durationSeconds = 1.0,
                startSpeedMps = 25.0,
                endSpeedMps = 20.5,
                scene = RoadScene.HIGHWAY,
                followingStartMeters = 50.0,
                followingEndMeters = 18.0,
                expectEvent = EventType.HARSH_BRAKE,
                note = "前车急刹，重刹一次",
            ),
            ScriptSegment(
                durationSeconds = 10.0,
                startSpeedMps = 20.5,
                endSpeedMps = 20.5,
                scene = RoadScene.HIGHWAY,
                followingStartMeters = 13.0,
                followingEndMeters = 13.0,
                expectEvent = EventType.TAILGATING,
                note = "重刹后车距只有 0.63 秒",
            ),
            ScriptSegment(
                durationSeconds = 18.0,
                startSpeedMps = 20.5,
                endSpeedMps = 24.0,
                scene = RoadScene.HIGHWAY,
                followingStartMeters = 13.0,
                followingEndMeters = 48.0,
                note = "重新拉开距离",
            ),
            ScriptSegment(
                durationSeconds = 55.0,
                startSpeedMps = 6.0,
                endSpeedMps = 3.0,
                scene = RoadScene.CONGESTION,
                followingStartMeters = 9.0,
                followingEndMeters = 6.0,
                note = "下匝道遇到拥堵",
            ),
            ScriptSegment(
                durationSeconds = 20.0,
                startSpeedMps = 3.0,
                endSpeedMps = 0.0,
                scene = RoadScene.URBAN,
                followingStartMeters = 6.0,
                followingEndMeters = 6.0,
                note = "到达",
            ),
        ),
    )

    fun weekendHighway(startMillis: Long): DriveScript = DriveScript(
        id = "demo-weekend-highway",
        name = "周末 · 长途高速",
        startEpochMillis = startMillis,
        segments = listOf(
            ScriptSegment(40.0, 12.0, 20.0, scene = RoadScene.URBAN, followingStartMeters = 40.0),
            ScriptSegment(60.0, 20.0, 28.0, scene = RoadScene.HIGHWAY, followingStartMeters = 55.0),
            ScriptSegment(120.0, 28.0, 28.0, scene = RoadScene.HIGHWAY, followingStartMeters = 50.0, followingEndMeters = 45.0),
            ScriptSegment(40.0, 28.0, 26.0, curvaturePerMeter = 0.003, scene = RoadScene.RAMP, followingStartMeters = 44.0),
            ScriptSegment(1.2, 26.0, 20.0, scene = RoadScene.HIGHWAY, followingStartMeters = 38.0, followingEndMeters = 13.0, expectEvent = EventType.HARSH_BRAKE),
            ScriptSegment(24.0, 20.0, 24.0, scene = RoadScene.HIGHWAY, followingStartMeters = 12.0, followingEndMeters = 42.0),
            ScriptSegment(90.0, 24.0, 24.0, scene = RoadScene.HIGHWAY, followingStartMeters = 48.0),
            ScriptSegment(30.0, 10.0, 4.0, scene = RoadScene.CONGESTION, followingStartMeters = 10.0),
            ScriptSegment(40.0, 4.0, 0.0, scene = RoadScene.URBAN, followingStartMeters = 6.0),
        ),
    )

    fun rainyNight(startMillis: Long): DriveScript = DriveScript(
        id = "demo-rainy-night",
        name = "雨夜 · 被远光晃到",
        startEpochMillis = startMillis,
        segments = listOf(
            ScriptSegment(50.0, 9.0, 12.0, scene = RoadScene.URBAN, night = true, roughRoad = 0.2, followingStartMeters = 24.0),
            ScriptSegment(30.0, 12.0, 9.0, curvaturePerMeter = 0.006, scene = RoadScene.INTERSECTION, night = true, followingStartMeters = 18.0),
            ScriptSegment(20.0, 9.0, 9.0, scene = RoadScene.URBAN, night = true, roughRoad = 0.1, egoOffsetStartMeters = 0.1, egoOffsetEndMeters = 0.9, note = "被远光晃到后轻微跑偏"),
            ScriptSegment(25.0, 9.0, 12.0, scene = RoadScene.URBAN, night = true, egoOffsetStartMeters = 0.9, egoOffsetEndMeters = 0.0),
            ScriptSegment(40.0, 12.0, 16.0, scene = RoadScene.RAMP, night = true, curvaturePerMeter = 0.010, followingStartMeters = 22.0),
            ScriptSegment(8.0, 16.0, 14.0, scene = RoadScene.RAMP, night = true, curvaturePerMeter = 0.010, followingStartMeters = 12.0, followingEndMeters = 11.0, expectEvent = EventType.TAILGATING),
            ScriptSegment(30.0, 10.0, 4.0, scene = RoadScene.URBAN, night = true, followingStartMeters = 12.0),
            ScriptSegment(15.0, 4.0, 0.0, scene = RoadScene.URBAN, night = true),
        ),
    )
}
