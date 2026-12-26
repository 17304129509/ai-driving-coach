package com.yujian.drive.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.yujian.core.data.settings.AppSettings
import com.yujian.core.domain.model.AttitudeSample
import com.yujian.core.domain.model.DriverProfile
import com.yujian.core.domain.model.LocationSample
import com.yujian.core.domain.model.NavigationContext
import com.yujian.core.domain.model.PromptChannel
import com.yujian.core.domain.model.PromptRecord
import com.yujian.core.domain.model.QuietMode
import com.yujian.core.domain.model.TripSource
import com.yujian.core.domain.model.VisionModelState
import com.yujian.core.domain.pipeline.LiveSessionSettings
import com.yujian.core.domain.pipeline.LiveTripEngine
import com.yujian.core.domain.signal.VehicleProjector
import com.yujian.drive.BuildConfig
import com.yujian.drive.MainActivity
import com.yujian.drive.R
import com.yujian.drive.YujianApplication
import com.yujian.drive.camera.CameraAnalyser
import com.yujian.drive.camera.VideoRecordingProfile
import com.yujian.drive.session.CameraAvailability
import com.yujian.drive.session.CameraResolution
import com.yujian.drive.session.CaptureStatus
import com.yujian.drive.session.CaptureStatusResolver
import com.yujian.drive.session.SessionPhase
import com.yujian.drive.sensors.BaiduLocationProvider
import com.yujian.drive.sensors.CaptureLogger
import com.yujian.drive.sensors.ImuEventClassifier
import com.yujian.drive.sensors.LocationCollector
import com.yujian.drive.sensors.SensorCollector
import com.yujian.drive.sensors.SessionClock
import com.yujian.drive.vision.VehicleDetectorBackend
import java.util.Locale
import kotlin.math.max
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Foreground service for a real drive. It keeps IMU, GPS and optional camera analysis
 * alive with the screen off, runs the same LiveTripEngine as the demo, and persists a
 * complete trip when the user ends it.
 */
class TripRecorderService : LifecycleService() {

    private val container get() = (application as YujianApplication).container

    private var engine: LiveTripEngine? = null
    private var sensors: SensorCollector? = null
    private var locations: LocationCollector? = null
    private var baiduLocation: BaiduLocationProvider? = null
    private var camera: CameraAnalyser? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var latestAttitude: AttitudeSample? = null

    @Volatile
    private var latestSystemLocation: LocationSample? = null

    @Volatile
    private var latestBaiduLocation: LocationSample? = null

    @Volatile
    private var latestBaiduNavigation: NavigationContext? = null

    private var startedAtMillis = 0L
    private var recording = false
    private var finishing = false
    private var lastSnapshotAt = 0L
    private var lastNotificationAt = 0L
    private var lastPrompt: PromptRecord? = null
    private var videoPath: String? = null
    private var sessionSettings: LiveSessionSettings? = null
    @Volatile
    private var recordingOwnerId: String = DriverProfile.DEFAULT_ID
    private val saveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val statusScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var statusJob: Job? = null
    private var cameraRequested = false
    private var cameraPermissionGranted = false
    private var economyMode = false
    private var videoRequested = false
    private var videoProfile: VideoRecordingProfile = VideoRecordingProfile.BALANCED
    private var autoArchiveVideo = true
    private var preferredVehicleBackend: VehicleDetectorBackend = VehicleDetectorBackend.YOLO11N
    private var lastCameraBindError: String? = null
    private var lastFrameElapsedMs: Long? = null
    private var analysisFps: Double? = null
    private var inferenceLatencyMs: Double? = null
    private var imuWindowStartMs = 0L
    private var imuWindowSamples = 0
    private var lastImuElapsedMs = 0L
    private var imuGapCount = 0
    private var lastImuGapMs: Long? = null
    private var measuredImuHz: Double? = null
    private var cameraUnavailableSinceWall: Long? = null
    private var cameraGapCount = 0
    private var lastCameraGapMs: Long? = null
    private var sessionClock: SessionClock? = null
    private var imuClassifier: ImuEventClassifier? = null
    private var rawCaptureLogger: CaptureLogger? = null
    private var rawCaptureProjector: VehicleProjector? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START -> startRecording(intent)
            ACTION_STOP -> finishTrip()
            ACTION_RETRY_CAMERA -> retryCamera()
        }
        return START_NOT_STICKY
    }

    private fun startRecording(intent: Intent) {
        if (recording) return
        recordingOwnerId = intent.getStringExtra(EXTRA_OWNER_ID)
            ?.takeIf { it.isNotBlank() }
            ?: DriverProfile.DEFAULT_ID
        val settings = AppSettings(
            quietMode = runCatching {
                QuietMode.valueOf(intent.getStringExtra(EXTRA_QUIET_MODE) ?: QuietMode.BALANCED.name)
            }.getOrDefault(QuietMode.BALANCED),
            voiceEnabled = intent.getBooleanExtra(EXTRA_VOICE, true),
            hapticsEnabled = intent.getBooleanExtra(EXTRA_HAPTICS, true),
            videoEnabled = intent.getBooleanExtra(EXTRA_VIDEO, false),
            videoQualityProfile = intent.getStringExtra(EXTRA_VIDEO_PROFILE) ?: VideoRecordingProfile.BALANCED.id,
            autoArchiveVideo = intent.getBooleanExtra(EXTRA_AUTO_ARCHIVE, true),
            economyMode = intent.getBooleanExtra(EXTRA_ECONOMY, false),
            baiduEnabled = intent.getBooleanExtra(EXTRA_BAIDU, true),
            rawCaptureEnabled = intent.getBooleanExtra(EXTRA_RAW_CAPTURE, false),
            vehicleBackend = intent.getStringExtra(EXTRA_VEHICLE_BACKEND) ?: "YOLO11N",
        )
        preferredVehicleBackend = runCatching {
            VehicleDetectorBackend.valueOf(settings.vehicleBackend)
        }.getOrDefault(VehicleDetectorBackend.YOLO11N)
        if (!hasLocationPermission() && !hasCameraPermission()) {
            container.sessionStore.fail("没有定位或相机权限，无法开始记录。")
            stopSelf()
            return
        }

        val clock = SessionClock.start()
        sessionClock = clock
        startedAtMillis = clock.startWallMillis
        cameraPermissionGranted = hasCameraPermission()
        economyMode = settings.economyMode
        videoRequested = settings.videoEnabled
        videoProfile = VideoRecordingProfile.fromId(settings.videoQualityProfile)
        autoArchiveVideo = settings.autoArchiveVideo
        cameraRequested = cameraPermissionGranted && !settings.economyMode
        lastCameraBindError = null
        lastFrameElapsedMs = null
        analysisFps = null
        inferenceLatencyMs = null
        measuredImuHz = null
        cameraUnavailableSinceWall = null
        imuWindowStartMs = 0L
        imuWindowSamples = 0
        lastImuElapsedMs = 0L
        imuGapCount = 0
        lastImuGapMs = null
        cameraGapCount = 0
        lastCameraGapMs = null
        val usesCamera = cameraRequested
        val types = buildForegroundTypes(usesCamera)

        ServiceCompat.startForeground(
            this,
            NOTIFICATION_RECORDING,
            buildRecordingNotification(null),
            types,
        )
        acquireWakeLock()

        val liveSettings = LiveSessionSettings(
            quietMode = settings.quietMode,
            voiceEnabled = settings.voiceEnabled,
            hapticsEnabled = settings.hapticsEnabled,
            source = TripSource.REAL,
        )
        sessionSettings = liveSettings
        val tripId = "trip-$startedAtMillis"
        val classifier = ImuEventClassifier(this)
        imuClassifier = classifier
        val liveEngine = LiveTripEngine(imuEventModel = classifier)
        liveEngine.start(tripId, startedAtMillis, liveSettings)
        engine = liveEngine
        recording = true
        container.sessionStore.beginReal()
        container.sessionStore.snapshot.value = liveEngine.snapshot()

        if (settings.rawCaptureEnabled) {
            rawCaptureLogger = CaptureLogger(this, tripId, clock).also {
                it.start(
                    videoEnabled = settings.videoEnabled,
                    economyMode = settings.economyMode,
                    requestedRaw = true,
                )
            }
            rawCaptureProjector = VehicleProjector(sampleRateHz = RAW_CAPTURE_SAMPLE_RATE_HZ)
        }

        sensors = SensorCollector(
            context = this,
            onImu = { imu ->
                recordImuSample()
                val attitude = latestAttitude
                val location = currentLocation(imu.timestampMillis)
                val navigation = currentNavigation(imu.timestampMillis)
                rawCaptureLogger?.let { logger ->
                    rawCaptureProjector?.process(imu, attitude, location)?.let { vehicle ->
                        logger.logFrame(imu, attitude, location, vehicle)
                    }
                }
                engine?.onSample(
                    imu = imu,
                    attitude = attitude,
                    location = location,
                    navigation = navigation,
                )?.let { result ->
                    result.newPrompts.forEach { prompt -> dispatchPrompt(prompt) }
                    updateSnapshot(false)
                }
            },
            onAttitude = { attitude -> latestAttitude = attitude },
            clock = clock,
        ).also { it.start() }

        locations = LocationCollector(
            context = this,
            onLocation = { location -> latestSystemLocation = location },
            clock = clock,
        ).also { it.start() }

        if (settings.baiduEnabled && BuildConfig.BAIDU_AK.isNotBlank() && hasLocationPermission()) {
            baiduLocation = BaiduLocationProvider(
                context = this,
                ak = BuildConfig.BAIDU_AK,
                onLocation = { location -> latestBaiduLocation = location },
                onNavigation = { navigation -> latestBaiduNavigation = navigation },
                onStatus = { status -> container.sessionStore.message.value = status },
                clock = clock,
            ).also { it.start() }
        }

        if (usesCamera) {
            startCameraAnalyzer(settings.videoEnabled)
        }

        updateNotification(force = true)
        startStatusTicker()
    }

    private fun startCameraAnalyzer(videoEnabled: Boolean) {
        lastCameraBindError = null
        lastFrameElapsedMs = null
        analysisFps = null
        val analyser = CameraAnalyser(
            context = this,
            lifecycleOwner = this,
            onVision = { vision -> engine?.onVision(vision) },
            speedProvider = { engine?.currentSpeedMps() ?: 0.0 },
            onStatus = { status ->
                if (status != null) {
                    container.sessionStore.message.value = status
                }
            },
            preferredVehicleBackend = preferredVehicleBackend,
            videoProfile = videoProfile,
            lowResourceProvider = { !economyMode },
            onFrameStats = { stats ->
                val previous = lastFrameElapsedMs
                if (previous != null) {
                    val gap = stats.lastFrameElapsedRealtimeMs - previous
                    if (gap > CAMERA_GAP_THRESHOLD_MS) {
                        cameraGapCount++
                        lastCameraGapMs = gap
                    }
                }
                lastFrameElapsedMs = stats.lastFrameElapsedRealtimeMs
                analysisFps = stats.fps
                stats.inferenceLatencyMs?.let { inferenceLatencyMs = it }
            },
            clock = sessionClock ?: SessionClock.start(),
        )
        camera = analyser
        analyser.start(videoEnabled)
    }

    private fun retryCamera() {
        if (!recording || finishing) return
        if (!cameraRequested) {
            container.sessionStore.message.value = when {
                economyMode -> "省电模式已关闭相机分析，请先在设置中关闭省电模式。"
                !cameraPermissionGranted -> "未授予相机权限，无法启动相机分析。"
                else -> "相机未启用。"
            }
            return
        }
        camera?.stop()
        camera = null
        startCameraAnalyzer(videoRequested)
    }

    private fun startStatusTicker() {
        statusJob?.cancel()
        statusJob = statusScope.launch {
            while (isActive) {
                publishCaptureStatus()
                delay(500L)
            }
        }
    }

    private fun recordImuSample() {
        val now = SystemClock.elapsedRealtime()
        if (lastImuElapsedMs != 0L) {
            val gap = now - lastImuElapsedMs
            if (gap > IMU_GAP_THRESHOLD_MS) {
                imuGapCount++
                lastImuGapMs = gap
            }
        }
        lastImuElapsedMs = now
        if (imuWindowStartMs == 0L) imuWindowStartMs = now
        imuWindowSamples++
        val window = now - imuWindowStartMs
        if (window >= 2_000L) {
            measuredImuHz = imuWindowSamples * 1000.0 / window
            imuWindowSamples = 0
            imuWindowStartMs = now
        }
    }

    private fun publishCaptureStatus() {
        if (!recording) return
        val nowElapsed = SystemClock.elapsedRealtime()
        val analyser = camera
        if (analyser != null) {
            lastCameraBindError = analyser.currentBindError()
        } else if (cameraRequested && lastCameraBindError == null) {
            lastCameraBindError = "相机未启动"
        }
        val lastFrameAge = lastFrameElapsedMs?.let { (nowElapsed - it).coerceAtLeast(0L) }
        val vehicleStatus = analyser?.vehicleStatus()
        val auditorStatus = analyser?.auditorStatus()
        val laneStatus = analyser?.laneStatus()
        val resolution: CameraResolution = CaptureStatusResolver.resolveCamera(
            economyMode = economyMode,
            cameraPermission = hasCameraPermission(),
            cameraRequested = cameraRequested,
            bindError = lastCameraBindError,
            lastFrameAgeMs = lastFrameAge,
            modelState = vehicleStatus?.state ?: if (cameraRequested) VisionModelState.UNINITIALIZED else null,
            modelFallbackReason = vehicleStatus?.fallbackReason,
        )
        val nowWall = sessionClock?.wallMillisNow() ?: System.currentTimeMillis()
        if (resolution.availability == CameraAvailability.UNAVAILABLE) {
            if (cameraUnavailableSinceWall == null) cameraUnavailableSinceWall = nowWall
        } else {
            cameraUnavailableSinceWall = null
        }
        val latestFix = listOfNotNull(latestSystemLocation, latestBaiduLocation)
            .maxByOrNull { it.timestampMillis }
        val gpsAge = latestFix?.let { (nowWall - it.timestampMillis).coerceAtLeast(0L) }
        val gpsReason = when {
            !hasLocationPermission() -> "未授予定位权限"
            !isAnyLocationProviderEnabled() -> "系统定位已关闭"
            latestFix == null -> "尚无定位"
            gpsAge != null && gpsAge > GPS_STALE_MS -> "定位无更新"
            else -> null
        }
        container.sessionStore.captureStatus.value = CaptureStatus(
            camera = resolution,
            cameraUnavailableSinceWallMillis = cameraUnavailableSinceWall,
            analysisFps = analysisFps,
            lastFrameElapsedRealtimeMs = lastFrameElapsedMs,
            lastFrameAgeMs = lastFrameAge,
            cameraGapCount = cameraGapCount,
            lastCameraGapMs = lastCameraGapMs,
            videoActive = analyser?.isVideoActive() == true,
            videoReason = analyser?.currentVideoError(),
            imuHz = measuredImuHz,
            imuGapCount = imuGapCount,
            lastImuGapMs = lastImuGapMs,
            imuModelVersion = imuClassifier?.modelVersion?.takeIf { it.isNotBlank() },
            imuModelAvailable = imuClassifier?.isAvailable == true,
            imuModelError = imuClassifier?.loadError,
            rawCaptureActive = rawCaptureLogger != null,
            rawCapturePath = rawCaptureLogger?.path,
            gpsAvailable = gpsReason == null,
            gpsAgeMs = gpsAge,
            gpsReason = gpsReason,
            detectorModelVersion = vehicleStatus?.modelVersion,
            laneModelVersion = laneStatus?.modelVersion,
            auditorModelVersion = auditorStatus?.modelVersion,
            auditorState = auditorStatus?.state,
            auditorLatencyMs = auditorStatus?.p50InferenceMs ?: auditorStatus?.lastInferenceMs,
            fallbackReason = vehicleStatus?.fallbackReason ?: laneStatus?.fallbackReason,
            inferenceLatencyMs = inferenceLatencyMs,
            refreshedAtElapsedRealtimeMs = nowElapsed,
        )
    }

    private fun isAnyLocationProviderEnabled(): Boolean {
        val manager = getSystemService(android.location.LocationManager::class.java) ?: return false
        return runCatching {
            manager.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER) ||
                manager.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER)
        }.getOrDefault(false)
    }

    private fun finishTrip() {
        if (!recording || finishing) return
        finishing = true
        statusJob?.cancel()
        statusJob = null
        container.sessionStore.phase.value = SessionPhase.FINISHING
        val endedAtMillis = sessionClock?.wallMillisNow() ?: System.currentTimeMillis()

        videoPath = camera?.stop()
        camera = null
        locations?.stop()
        locations = null
        baiduLocation?.stop()
        baiduLocation = null
        sensors?.stop()
        sensors = null
        releaseWakeLock()

        val liveEngine = engine
        if (liveEngine == null) {
            container.sessionStore.fail("行程引擎没有启动。")
            stopSelf()
            return
        }
        liveEngine.updateSettings(
            (sessionSettings ?: LiveSessionSettings(source = TripSource.REAL)).copy(videoPath = videoPath),
        )
        val analysis = liveEngine.finish(max(endedAtMillis, startedAtMillis + 1_000L))
        imuClassifier?.close()
        imuClassifier = null
        rawCaptureLogger?.stop()
        rawCaptureLogger = null
        rawCaptureProjector = null
        recording = false
        engine = null

        saveScope.launch {
            val saved = runCatching {
                container.tripRepository.saveTrip(analysis.trip, analysis.prompts, recordingOwnerId)
                true
            }.getOrDefault(false)
            if (saved && analysis.trip.durationSeconds >= 5.0 && autoArchiveVideo && !videoPath.isNullOrBlank()) {
                container.videoArchiveManager.enqueueArchive(analysis.trip)
            }
            withContext(Dispatchers.Main) {
                if (saved && analysis.trip.durationSeconds >= 5.0) {
                    container.sessionStore.finish(analysis.trip.id)
                    postCompletionNotification(analysis.trip.id, analysis.trip.distanceMeters)
                } else {
                    container.sessionStore.finish(null)
                }
                ServiceCompat.stopForeground(this@TripRecorderService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun dispatchPrompt(prompt: PromptRecord) {
        lastPrompt = prompt
        container.sessionStore.promptPulse.value = prompt
        when (prompt.channel) {
            PromptChannel.VOICE -> {
                prompt.message?.let { container.voiceCoach.speak(it) }
                if (prompt.level.index >= 4) container.haptics.alert() else container.haptics.tap()
            }
            PromptChannel.HAPTIC -> {
                if (prompt.level.index >= 4) container.haptics.alert() else container.haptics.doubleTap()
            }
            else -> Unit
        }
        updateSnapshot(true)
    }

    private fun updateSnapshot(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastSnapshotAt < 100L) return
        lastSnapshotAt = now
        engine?.let { container.sessionStore.snapshot.value = it.snapshot() }
        if (now - lastNotificationAt > 15_000L) {
            updateNotification(false)
        }
    }

    @SuppressLint("MissingPermission")
    private fun updateNotification(force: Boolean) {
        if (!hasNotificationPermission()) return
        val now = System.currentTimeMillis()
        if (!force && now - lastNotificationAt < 15_000L) return
        lastNotificationAt = now
        val snapshot = container.sessionStore.snapshot.value
        val notification = buildRecordingNotification(snapshot?.speedMps)
        runCatching {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_RECORDING, notification)
        }
    }

    private fun buildRecordingNotification(speedMps: Double?): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, TripRecorderService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = when {
            speedMps == null -> "正在本地分析 · 该安静时保持安静"
            speedMps < 0.5 -> "已停车 · 继续记录"
            else -> "本地分析中 · ${String.format(Locale.CHINA, "%.0f", speedMps * 3.6)} km/h"
        }
        return NotificationCompat.Builder(this, CHANNEL_RECORDING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("驭见正在记录")
            .setContentText(text)
            .setSubText("后摄默认不上传 · 停车后生成事件卡")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setUsesChronometer(true)
            .setWhen(startedAtMillis)
            .setContentIntent(openIntent)
            .addAction(0, "结束行程", stopIntent)
            .build()
    }

    @SuppressLint("MissingPermission")
    private fun postCompletionNotification(tripId: String, distanceMeters: Double) {
        if (!hasNotificationPermission()) return
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_TRIP_ID, tripId)
        val pending = PendingIntent.getActivity(
            this,
            3,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("行程已保存")
            .setContentText("${String.format(Locale.CHINA, "%.1f", distanceMeters / 1000.0)} 公里 · 点击查看事件卡")
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        runCatching { NotificationManagerCompat.from(this).notify(NOTIFICATION_DONE, notification) }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val recording = NotificationChannel(
            CHANNEL_RECORDING,
            "行程记录",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "记录行程时显示的低干扰状态通知"
            setShowBadge(false)
        }
        val done = NotificationChannel(
            CHANNEL_DONE,
            "行程完成",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "行程保存后的结果通知"
        }
        manager.createNotificationChannel(recording)
        manager.createNotificationChannel(done)
    }

    private fun buildForegroundTypes(usesCamera: Boolean): Int {
        var types = 0
        if (hasLocationPermission()) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        if (usesCamera) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        return types
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val power = getSystemService(PowerManager::class.java) ?: return
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "yujian:trip").apply {
            setReferenceCounted(false)
            acquire(4 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    private fun currentLocation(nowMillis: Long): LocationSample? {
        val baidu = latestBaiduLocation
        if (baidu != null && nowMillis - baidu.timestampMillis < 3_000L) return baidu
        return latestSystemLocation
    }

    private fun currentNavigation(nowMillis: Long): NavigationContext? {
        val navigation = latestBaiduNavigation ?: return null
        return if (nowMillis - navigation.timestampMillis < 5_000L) navigation else null
    }

    override fun onDestroy() {
        // If the system tears the service down while a trip is open, salvage what we
        // have instead of silently losing the drive.
        if (recording && !finishing) {
            runCatching { finishTrip() }
        }
        statusJob?.cancel()
        statusJob = null
        camera?.stop()
        imuClassifier?.close()
        imuClassifier = null
        rawCaptureLogger?.stop()
        rawCaptureLogger = null
        rawCaptureProjector = null
        locations?.stop()
        baiduLocation?.stop()
        sensors?.stop()
        releaseWakeLock()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.yujian.drive.action.START_TRIP"
        const val ACTION_STOP = "com.yujian.drive.action.STOP_TRIP"
        const val ACTION_RETRY_CAMERA = "com.yujian.drive.action.RETRY_CAMERA"
        const val EXTRA_QUIET_MODE = "quiet_mode"
        const val EXTRA_VOICE = "voice"
        const val EXTRA_HAPTICS = "haptics"
        const val EXTRA_VIDEO = "video"
        const val EXTRA_VIDEO_PROFILE = "video_profile"
        const val EXTRA_AUTO_ARCHIVE = "auto_archive"
        const val EXTRA_ECONOMY = "economy"
        const val EXTRA_BAIDU = "baidu"
        const val EXTRA_RAW_CAPTURE = "raw_capture"
        const val EXTRA_VEHICLE_BACKEND = "vehicle_backend"
        const val EXTRA_OWNER_ID = "owner_id"
        const val EXTRA_TRIP_ID = "trip_id"

        private const val CHANNEL_RECORDING = "trip_recording"
        private const val CHANNEL_DONE = "trip_done"
        private const val NOTIFICATION_RECORDING = 101
        private const val NOTIFICATION_DONE = 102
        private const val GPS_STALE_MS = 10_000L
        private const val CAMERA_GAP_THRESHOLD_MS = 1_500L
        private const val IMU_GAP_THRESHOLD_MS = 500L
        private const val RAW_CAPTURE_SAMPLE_RATE_HZ = 50.0
    }
}
