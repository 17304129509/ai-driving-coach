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
import com.yujian.core.domain.pipeline.LiveSessionSettings
import com.yujian.core.domain.pipeline.LiveTripEngine
import com.yujian.drive.BuildConfig
import com.yujian.drive.MainActivity
import com.yujian.drive.R
import com.yujian.drive.YujianApplication
import com.yujian.drive.camera.CameraAnalyser
import com.yujian.drive.session.SessionPhase
import com.yujian.drive.sensors.BaiduLocationProvider
import com.yujian.drive.sensors.LocationCollector
import com.yujian.drive.sensors.SensorCollector
import java.util.Locale
import kotlin.math.max
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START -> startRecording(intent)
            ACTION_STOP -> finishTrip()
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
            economyMode = intent.getBooleanExtra(EXTRA_ECONOMY, false),
            baiduEnabled = intent.getBooleanExtra(EXTRA_BAIDU, true),
        )
        if (!hasLocationPermission() && !hasCameraPermission()) {
            container.sessionStore.fail("没有定位或相机权限，无法开始记录。")
            stopSelf()
            return
        }

        startedAtMillis = System.currentTimeMillis()
        val usesCamera = hasCameraPermission() && !settings.economyMode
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
        val liveEngine = LiveTripEngine()
        liveEngine.start(tripId, startedAtMillis, liveSettings)
        engine = liveEngine
        recording = true
        container.sessionStore.beginReal()
        container.sessionStore.snapshot.value = liveEngine.snapshot()

        sensors = SensorCollector(
            context = this,
            onImu = { imu ->
                engine?.onSample(
                    imu = imu,
                    attitude = latestAttitude,
                    location = currentLocation(imu.timestampMillis),
                    navigation = currentNavigation(imu.timestampMillis),
                )?.let { result ->
                    result.newPrompts.forEach { prompt -> dispatchPrompt(prompt) }
                    updateSnapshot(false)
                }
            },
            onAttitude = { attitude -> latestAttitude = attitude },
        ).also { it.start() }

        locations = LocationCollector(this) { location ->
            latestSystemLocation = location
        }.also { it.start() }

        if (settings.baiduEnabled && BuildConfig.BAIDU_AK.isNotBlank() && hasLocationPermission()) {
            baiduLocation = BaiduLocationProvider(
                context = this,
                ak = BuildConfig.BAIDU_AK,
                onLocation = { location -> latestBaiduLocation = location },
                onNavigation = { navigation -> latestBaiduNavigation = navigation },
                onStatus = { status -> container.sessionStore.message.value = status },
            ).also { it.start() }
        }

        if (usesCamera) {
            camera = CameraAnalyser(
                context = this,
                lifecycleOwner = this,
                onVision = { vision -> engine?.onVision(vision) },
                speedProvider = { engine?.currentSpeedMps() ?: 0.0 },
                onStatus = { status ->
                    if (status != null) {
                        container.sessionStore.message.value = status
                    }
                },
            ).also { it.start(settings.videoEnabled) }
        }

        updateNotification(force = true)
    }

    private fun finishTrip() {
        if (!recording || finishing) return
        finishing = true
        container.sessionStore.phase.value = SessionPhase.FINISHING
        val endedAtMillis = System.currentTimeMillis()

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
        recording = false
        engine = null

        saveScope.launch {
            val saved = runCatching {
                container.tripRepository.saveTrip(analysis.trip, analysis.prompts, recordingOwnerId)
                true
            }.getOrDefault(false)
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
        camera?.stop()
        locations?.stop()
        baiduLocation?.stop()
        sensors?.stop()
        releaseWakeLock()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.yujian.drive.action.START_TRIP"
        const val ACTION_STOP = "com.yujian.drive.action.STOP_TRIP"
        const val EXTRA_QUIET_MODE = "quiet_mode"
        const val EXTRA_VOICE = "voice"
        const val EXTRA_HAPTICS = "haptics"
        const val EXTRA_VIDEO = "video"
        const val EXTRA_ECONOMY = "economy"
        const val EXTRA_BAIDU = "baidu"
        const val EXTRA_OWNER_ID = "owner_id"
        const val EXTRA_TRIP_ID = "trip_id"

        private const val CHANNEL_RECORDING = "trip_recording"
        private const val CHANNEL_DONE = "trip_done"
        private const val NOTIFICATION_RECORDING = 101
        private const val NOTIFICATION_DONE = 102
    }
}
