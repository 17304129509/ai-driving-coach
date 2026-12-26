package com.yujian.drive.session

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.ContextCompat.startForegroundService
import com.yujian.core.data.settings.AppSettings
import com.yujian.drive.data.AppContainer
import com.yujian.drive.service.TripRecorderService

class TripCoordinator(
    private val context: Context,
    private val container: AppContainer,
) {
    fun startRealTrip(settings: AppSettings): Boolean {
        val store = container.sessionStore
        if (store.phase.value != SessionPhase.IDLE) {
            store.message.value = "已经有一段行程在记录中。"
            return false
        }
        if (settings.activeDriverId.isBlank()) {
            store.message.value = "请先创建驾驶员档案"
            return false
        }
        if (!hasLocationPermission() && !hasCameraPermission()) {
            store.message.value = "至少需要定位或相机权限才能记录行程。"
            return false
        }
        val intent = Intent(context, TripRecorderService::class.java).apply {
            action = TripRecorderService.ACTION_START
            putExtra(TripRecorderService.EXTRA_QUIET_MODE, settings.quietMode.name)
            putExtra(TripRecorderService.EXTRA_VOICE, settings.voiceEnabled)
            putExtra(TripRecorderService.EXTRA_HAPTICS, settings.hapticsEnabled)
            putExtra(TripRecorderService.EXTRA_VIDEO, settings.videoEnabled)
            putExtra(TripRecorderService.EXTRA_VIDEO_PROFILE, settings.videoQualityProfile)
            putExtra(TripRecorderService.EXTRA_AUTO_ARCHIVE, settings.autoArchiveVideo)
            putExtra(TripRecorderService.EXTRA_ECONOMY, settings.economyMode)
            putExtra(TripRecorderService.EXTRA_BAIDU, settings.baiduEnabled)
            putExtra(TripRecorderService.EXTRA_RAW_CAPTURE, settings.rawCaptureEnabled)
            putExtra(TripRecorderService.EXTRA_VEHICLE_BACKEND, settings.vehicleBackend)
            putExtra(TripRecorderService.EXTRA_OWNER_ID, settings.activeDriverId)
        }
        return runCatching {
            startForegroundService(context, intent)
            store.beginReal()
            true
        }.getOrElse { error ->
            store.message.value = "无法启动行程记录：${error.message ?: "权限或前台服务被系统限制"}"
            false
        }
    }

    fun stopRealTrip() {
        val intent = Intent(context, TripRecorderService::class.java).apply {
            action = TripRecorderService.ACTION_STOP
        }
        runCatching { context.startService(intent) }
    }

    /** Ask the running foreground service to rebuild its camera pipeline once. */
    fun retryCamera() {
        val intent = Intent(context, TripRecorderService::class.java).apply {
            action = TripRecorderService.ACTION_RETRY_CAMERA
        }
        runCatching { context.startService(intent) }
    }

    fun startDemo(scenarioId: String): Boolean = container.demoRunner.start(scenarioId)

    fun stopDemo() = container.demoRunner.stop()

    fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
}
