package com.yujian.drive.ui.screens.profile

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yujian.core.data.repository.DriverDeleteImpact
import com.yujian.core.domain.model.DriverProfile
import com.yujian.drive.BuildConfig
import com.yujian.drive.camera.VideoRecordingProfile
import com.yujian.drive.data.AppContainer
import com.yujian.drive.sensors.ImuCaptureExportHelper
import com.yujian.drive.sensors.ImuCaptureSummary
import com.yujian.drive.ui.screens.trip.TripVideoHelper
import com.yujian.drive.session.SessionPhase
import com.yujian.drive.ui.components.AiAuthorizationSection
import com.yujian.drive.ui.components.AiCapabilitiesDetailContent
import com.yujian.drive.ui.components.EmptyState
import com.yujian.drive.ui.components.ErrorState
import com.yujian.drive.ui.components.GhostActionButton
import com.yujian.drive.ui.components.LoadingCard
import com.yujian.drive.ui.components.NoticeBanner
import com.yujian.drive.ui.components.Pill
import com.yujian.drive.ui.components.PrimaryActionButton
import com.yujian.drive.ui.components.YujianCard
import com.yujian.drive.ui.screens.settings.GroupLabel
import com.yujian.drive.ui.screens.settings.PermissionRow
import com.yujian.drive.ui.screens.settings.QuietModeSelector
import com.yujian.drive.ui.screens.settings.SettingActionRow
import com.yujian.drive.ui.screens.settings.SettingSwitchRow
import com.yujian.drive.ui.screens.settings.SubGroupLabel
import com.yujian.drive.ui.screens.settings.VideoQualityProfileSelector
import com.yujian.drive.ui.theme.LocalYujianPalette
import com.yujian.drive.ui.vm.ProfileViewModel
import com.yujian.drive.update.AppUpdateDialog
import java.time.LocalDate
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(
    container: AppContainer,
    onOpenPrivacy: () -> Unit,
    onOpenAbout: () -> Unit,
    onOpenHelp: () -> Unit,
    openNewProfileForm: Boolean = false,
) {
    val vm: ProfileViewModel = viewModel(factory = ProfileViewModel.factory(container))
    val state by vm.profileState.collectAsStateWithLifecycle()
    val palette = LocalYujianPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    val settings = state.settings
    val active = state.activeProfile
    val locked = state.phase != SessionPhase.IDLE
    val busy = state.isWorking

    var permissionTick by remember { mutableIntStateOf(0) }
    val hasLocation = remember(permissionTick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    }
    val hasCamera = remember(permissionTick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    }
    val hasNotification = remember(permissionTick) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun openAppSettings() {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        )
    }

    var pendingExportOwner by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingExportName by rememberSaveable { mutableStateOf("") }
    var exportNotice by remember { mutableStateOf<String?>(null) }
    var exportSucceeded by remember { mutableStateOf<Boolean?>(null) }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val ownerId = pendingExportOwner
        val requestedName = pendingExportName
        pendingExportOwner = null
        pendingExportName = ""
        if (uri == null || ownerId == null) return@rememberLauncherForActivityResult
        scope.launch {
            val payload = vm.exportJson(ownerId)
            if (payload == null) {
                exportNotice = "导出失败，请重试。"
                exportSucceeded = false
                return@launch
            }
            val wroteRequested = runCatching {
                context.contentResolver.openOutputStream(uri)?.use { stream ->
                    stream.write(payload.toByteArray(Charsets.UTF_8))
                } ?: error("无法打开文件")
            }.isSuccess
            // Some system document providers (seen on the MuMu emulator's
            // DownloadStorageProvider) return a URI without a usable write grant.
            // Keep the export usable by falling back to a direct Downloads insert.
            val fallbackName = if (wroteRequested) {
                null
            } else {
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
                saveJsonToDownloads(
                    context = context,
                    fileName = requestedName.ifBlank { "yujian-export.json" },
                    payload = payload,
                )
            }
            val ok = wroteRequested || fallbackName != null
            val notice = when {
                wroteRequested -> "数据已导出为 JSON。"
                fallbackName != null -> "系统文件选择器不可写，已改存到「下载/$fallbackName」。"
                else -> "导出失败，请检查存储空间或文件权限。"
            }
            exportNotice = notice
            exportSucceeded = ok
            snackbar.showSnackbar(notice)
        }
    }

    fun beginExport(profile: DriverProfile) {
        exportNotice = null
        exportSucceeded = null
        pendingExportOwner = profile.id
        pendingExportName = exportFileName(profile.nickname)
        exportLauncher.launch(pendingExportName)
    }

    var imuSummary by remember { mutableStateOf(ImuCaptureSummary(emptyList())) }
    var pendingImuExportName by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(state.tripCount, settings.rawCaptureEnabled) {
        imuSummary = withContext(kotlinx.coroutines.Dispatchers.IO) {
            ImuCaptureExportHelper.listAllCaptures(context)
        }
    }
    val imuExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        val requestedName = pendingImuExportName.ifBlank { ImuCaptureExportHelper.suggestedAllExportFileName() }
        pendingImuExportName = ""
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val summary = withContext(kotlinx.coroutines.Dispatchers.IO) {
                ImuCaptureExportHelper.listAllCaptures(context)
            }
            imuSummary = summary
            val files = summary.allFiles
            if (files.isEmpty()) {
                snackbar.showSnackbar("暂无可导出的 IMU 原始采样文件。")
                return@launch
            }
            val direct = withContext(kotlinx.coroutines.Dispatchers.IO) {
                ImuCaptureExportHelper.exportZipToUri(context, files, uri)
            }
            if (direct.isSuccess) {
                snackbar.showSnackbar("已导出 ${summary.sessionCount} 段行程的 IMU 原始数据（含 CSV 与 meta.json）。")
            } else {
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
                val fallback = withContext(kotlinx.coroutines.Dispatchers.IO) {
                    ImuCaptureExportHelper.saveZipToDownloads(context, files, requestedName)
                }
                if (fallback != null) {
                    snackbar.showSnackbar("系统文件选择器不可写，已改存到「下载/$fallback」。")
                } else {
                    snackbar.showSnackbar("IMU 导出失败：${direct.exceptionOrNull()?.message ?: "请检查存储权限"}")
                }
            }
        }
    }

    fun beginImuExport() {
        scope.launch {
            val summary = withContext(kotlinx.coroutines.Dispatchers.IO) {
                ImuCaptureExportHelper.listAllCaptures(context)
            }
            imuSummary = summary
            if (summary.fileCount == 0) {
                snackbar.showSnackbar("暂无已保存的 IMU 原始数据，请先开启下方「保存原始 IMU 采样」并完成一次真实行程。")
                return@launch
            }
            val name = ImuCaptureExportHelper.suggestedAllExportFileName()
            pendingImuExportName = name
            imuExportLauncher.launch(name)
        }
    }

    var showForm by rememberSaveable { mutableStateOf(openNewProfileForm) }
    var formTarget by remember { mutableStateOf<DriverProfile?>(null) }
    var deleteTarget by remember { mutableStateOf<DriverProfile?>(null) }
    var deleteImpact by remember { mutableStateOf<DriverDeleteImpact?>(null) }
    var showDeleteAll by remember { mutableStateOf(false) }
    var showClearDemo by remember { mutableStateOf(false) }
    var showAiCapabilities by remember { mutableStateOf(false) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    val aiSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    fun openForm(profile: DriverProfile?) {
        if (locked || busy) return
        formTarget = profile
        showForm = true
    }

    // The navigation shell passes openNewProfileForm=true when the active driver
    // is blank (for example after deleting the last profile). The form opens once
    // for that destination; creating a profile clears the active driver id and
    // recreates the shell with this flag false, so it cannot reopen itself.
    LaunchedEffect(openNewProfileForm) {
        if (openNewProfileForm) showForm = true
    }

    fun requestDelete(profile: DriverProfile) {
        if (locked || busy) return
        deleteTarget = profile
        deleteImpact = null
        exportNotice = null
        exportSucceeded = null
        scope.launch {
            val impact = vm.deleteImpact(profile.id)
            if (deleteTarget?.id == profile.id) {
                if (impact == null) {
                    deleteTarget = null
                } else {
                    deleteImpact = impact
                }
            }
        }
    }

    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            vm.consumeMessage()
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        permissionTick++
        vm.refreshCounts()
    }

    var periodDraft by remember { mutableFloatStateOf(settings.reportPeriodDays.toFloat()) }
    LaunchedEffect(settings.reportPeriodDays) {
        periodDraft = settings.reportPeriodDays.toFloat()
    }

    Box(Modifier.fillMaxSize().background(palette.background)) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    text = "我的",
                    style = MaterialTheme.typography.headlineSmall,
                    color = palette.textPrimary,
                    modifier = Modifier
                        .padding(start = 4.dp)
                        .semantics { heading() },
                )
            }

            if (locked) {
                item {
                    NoticeBanner(
                        text = ProfileViewModel.LOCKED_MESSAGE,
                        icon = Icons.Rounded.Lock,
                    )
                }
            }

            item { GroupLabel("个人信息") }

            if (state.isLoading && state.profiles.isEmpty()) {
                item { LoadingCard(text = "正在读取驾驶员档案…") }
            } else if (state.profiles.isEmpty()) {
                item {
                    YujianCard {
                        EmptyState(
                            title = "还没有驾驶员档案",
                            icon = Icons.Rounded.Person,
                        )
                    }
                }
                item {
                    PrimaryActionButton(
                        text = "新建驾驶员档案",
                        onClick = { openForm(null) },
                        icon = Icons.Rounded.Person,
                        enabled = !locked && !busy,
                    )
                }
            } else {
                if (active != null) {
                    item {
                        CurrentProfileSummary(
                            profile = active,
                            canEdit = !locked && !busy,
                            onEdit = { openForm(active) },
                        )
                    }
                } else {
                    item {
                        YujianCard {
                            Text(
                                "尚未选择驾驶员",
                                style = MaterialTheme.typography.titleMedium,
                                color = palette.textPrimary,
                            )
                        }
                    }
                }

                item { SubGroupLabel("驾驶员档案") }
                items(state.profiles, key = { "profile-${it.id}" }) { profile ->
                    ProfileRow(
                        profile = profile,
                        active = profile.id == state.activeDriverId,
                        canEdit = !locked && !busy,
                        onSwitch = {
                            if (!locked && !busy) {
                                scope.launch { vm.switchProfile(profile.id) }
                            }
                        },
                        onEdit = { openForm(profile) },
                        onDelete = { requestDelete(profile) },
                    )
                }
                item {
                    GhostActionButton(
                        text = "新建驾驶员档案",
                        onClick = { openForm(null) },
                        icon = Icons.Rounded.Person,
                        enabled = !locked && !busy,
                    )
                }
            }

            item { GroupLabel("数据与隐私") }

            item {
                YujianCard(contentPadding = PaddingValues(0.dp)) {
                    PermissionRow(
                        icon = Icons.Rounded.LocationOn,
                        title = "定位",
                        granted = hasLocation,
                        onClick = ::openAppSettings,
                    )
                    HorizontalDivider(color = palette.hairline)
                    PermissionRow(
                        icon = Icons.Rounded.CameraAlt,
                        title = "相机",
                        granted = hasCamera,
                        onClick = ::openAppSettings,
                    )
                    HorizontalDivider(color = palette.hairline)
                    PermissionRow(
                        icon = Icons.Rounded.Notifications,
                        title = "通知",
                        granted = hasNotification,
                        onClick = ::openAppSettings,
                    )
                }
            }

            if (state.isLoading) {
                item { LoadingCard(text = "正在统计当前驾驶员的数据…") }
            } else if (state.loadError != null) {
                item {
                    ErrorState(
                        title = "读取本机数据失败",
                        detail = state.loadError.orEmpty(),
                        onRetry = { vm.retryCounts() },
                    )
                }
            } else if (active != null) {
                item {
                    CurrentProfileCounts(
                        tripCount = state.tripCount,
                        demoCount = state.demoCount,
                    )
                }
            }

            item {
                YujianCard(contentPadding = PaddingValues(0.dp)) {
                    SettingActionRow(
                        icon = Icons.Rounded.FileDownload,
                        title = "导出数据（JSON 摘要）",
                        enabled = active != null && !busy,
                        onClick = { active?.let(::beginExport) },
                    )
                    HorizontalDivider(color = palette.hairline)
                    SettingActionRow(
                        icon = Icons.Rounded.Sensors,
                        title = if (imuSummary.sessionCount > 0) {
                            "导出 IMU 原始数据（${imuSummary.sessionCount} 段 · ${TripVideoHelper.formatFileSize(imuSummary.totalBytes)}）"
                        } else {
                            "导出 IMU 原始数据（CSV + meta）"
                        },
                        enabled = !busy,
                        onClick = ::beginImuExport,
                    )
                    if (active != null && !state.isLoading && state.loadError == null && state.demoCount > 0) {
                        HorizontalDivider(color = palette.hairline)
                        SettingActionRow(
                            icon = Icons.Rounded.Delete,
                            title = "清除模拟数据",
                            enabled = !busy,
                            onClick = { showClearDemo = true },
                        )
                    }
                    HorizontalDivider(color = palette.hairline)
                    SettingActionRow(
                        icon = Icons.Rounded.DeleteSweep,
                        title = "删除所有行程数据",
                        danger = true,
                        enabled = !busy,
                        onClick = { showDeleteAll = true },
                    )
                    HorizontalDivider(color = palette.hairline)
                    SettingActionRow(
                        icon = Icons.Rounded.PrivacyTip,
                        title = "隐私",
                        enabled = true,
                        onClick = onOpenPrivacy,
                    )
                }
            }

            item { GroupLabel("设置") }

            item { SubGroupLabel("驾驶提醒") }
            item {
                YujianCard(contentPadding = PaddingValues(0.dp)) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            "提醒模式",
                            style = MaterialTheme.typography.titleSmall,
                            color = palette.textPrimary,
                        )
                        Spacer(Modifier.height(10.dp))
                        QuietModeSelector(
                            selected = settings.quietMode,
                            enabled = active != null,
                            onSelect = vm::setQuietMode,
                        )
                    }
                    HorizontalDivider(color = palette.hairline)
                    SettingSwitchRow(
                        icon = Icons.AutoMirrored.Rounded.VolumeUp,
                        title = "语音提醒",
                        checked = settings.voiceEnabled,
                        onCheckedChange = vm::setVoiceEnabled,
                        enabled = active != null,
                    )
                    HorizontalDivider(color = palette.hairline)
                    SettingSwitchRow(
                        icon = Icons.Rounded.Vibration,
                        title = "震动提醒",
                        checked = settings.hapticsEnabled,
                        onCheckedChange = vm::setHapticsEnabled,
                        enabled = active != null,
                    )
                }
            }

            item { SubGroupLabel("报告周期") }
            item {
                YujianCard {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            "近 ${periodDraft.roundToInt()} 天",
                            style = MaterialTheme.typography.titleLarge,
                            color = palette.textPrimary,
                        )
                    }
                    Slider(
                        value = periodDraft,
                        onValueChange = { periodDraft = it },
                        onValueChangeFinished = { vm.setReportPeriodDays(periodDraft.roundToInt()) },
                        enabled = active != null,
                        valueRange = 1f..30f,
                        steps = 28,
                        modifier = Modifier.semantics {
                            contentDescription = "报告周期：近 ${periodDraft.roundToInt()} 天"
                        },
                        colors = SliderDefaults.colors(
                            thumbColor = palette.accent,
                            activeTrackColor = palette.accent,
                            inactiveTrackColor = palette.surfaceSunken,
                        ),
                    )
                }
            }

            item { SubGroupLabel("记录与性能") }
            item {
                YujianCard(contentPadding = PaddingValues(0.dp)) {
                    SettingSwitchRow(
                        icon = Icons.Rounded.VideoLibrary,
                        title = "保存行车视频",
                        checked = settings.videoEnabled,
                        onCheckedChange = vm::setVideoEnabled,
                    )
                    HorizontalDivider(color = palette.hairline)
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            "录像画质与码率（控制体积）",
                            style = MaterialTheme.typography.titleSmall,
                            color = if (settings.videoEnabled) palette.textPrimary else palette.textSecondary,
                        )
                        Spacer(Modifier.height(10.dp))
                        VideoQualityProfileSelector(
                            selected = VideoRecordingProfile.fromId(settings.videoQualityProfile),
                            enabled = settings.videoEnabled,
                            onSelect = { vm.setVideoQualityProfile(it.id) },
                        )
                    }
                    HorizontalDivider(color = palette.hairline)
                    SettingSwitchRow(
                        icon = Icons.Rounded.Archive,
                        title = "停车后自动极密归档（HEVC）",
                        checked = settings.autoArchiveVideo,
                        onCheckedChange = vm::setAutoArchiveVideo,
                        enabled = settings.videoEnabled,
                    )
                    HorizontalDivider(color = palette.hairline)
                    SettingSwitchRow(
                        icon = Icons.Rounded.Sensors,
                        title = "保存原始 IMU 采样（50 Hz）",
                        checked = settings.rawCaptureEnabled,
                        onCheckedChange = vm::setRawCaptureEnabled,
                    )
                    HorizontalDivider(color = palette.hairline)
                    SettingSwitchRow(
                        icon = Icons.Rounded.BatterySaver,
                        title = "省电模式",
                        checked = settings.economyMode,
                        onCheckedChange = vm::setEconomyMode,
                    )
                    HorizontalDivider(color = palette.hairline)
                    SettingSwitchRow(
                        icon = Icons.Rounded.Public,
                        title = "百度定位增强",
                        checked = settings.baiduEnabled && BuildConfig.BAIDU_AK.isNotBlank(),
                        onCheckedChange = vm::setBaiduEnabled,
                        enabled = BuildConfig.BAIDU_AK.isNotBlank(),
                    )
                }
            }

            item { GroupLabel("AI") }
            item {
                AiAuthorizationSection(
                    settings = settings,
                    onMasterChange = vm::setAiMasterEnabled,
                    onEventExplainChange = vm::setAiEventExplainEnabled,
                    onWeeklySummaryChange = vm::setAiWeeklySummaryEnabled,
                    onOpenDetails = { showAiCapabilities = true },
                    onProxyBaseUrlChange = vm::setAiProxyBaseUrl,
                    onVehicleBackendChange = vm::setVehicleBackend,
                )
            }

            item { GroupLabel("关于") }
            item {
                YujianCard(contentPadding = PaddingValues(0.dp)) {
                    SettingActionRow(
                        icon = Icons.Rounded.Info,
                        title = "帮助",
                        onClick = onOpenHelp,
                    )
                    HorizontalDivider(color = palette.hairline)
                    SettingActionRow(
                        icon = Icons.Rounded.Person,
                        title = "关于",
                        onClick = onOpenAbout,
                    )
                    HorizontalDivider(color = palette.hairline)
                    SettingActionRow(
                        icon = Icons.Rounded.SystemUpdate,
                        title = "检查更新（v${BuildConfig.VERSION_NAME}）",
                        onClick = { showUpdateDialog = true },
                    )
                }
            }

        }

        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(16.dp),
        )
    }

    if (showForm) {
        DriverFormDialog(
            initial = formTarget,
            locked = locked,
            busy = busy,
            onDismiss = {
                if (!busy) {
                    showForm = false
                    formTarget = null
                }
            },
            onSave = { nickname, drivingYears, vehicle, routeAlias ->
                val editing = formTarget
                scope.launch {
                    val saved = if (editing == null) {
                        vm.createProfile(nickname, drivingYears, vehicle, routeAlias)
                    } else {
                        vm.updateProfile(editing.id, nickname, drivingYears, vehicle, routeAlias)
                    }
                    if (saved) {
                        showForm = false
                        formTarget = null
                    }
                }
            },
        )
    }

    deleteTarget?.let { target ->
        DeleteDriverDialog(
            profile = target,
            impact = deleteImpact,
            locked = locked,
            busy = busy,
            exportNotice = exportNotice,
            exportSucceeded = exportSucceeded,
            onDismiss = {
                deleteTarget = null
                deleteImpact = null
                exportNotice = null
                exportSucceeded = null
            },
            onExport = { beginExport(target) },
            onConfirm = {
                deleteTarget = null
                deleteImpact = null
                exportNotice = null
                exportSucceeded = null
                scope.launch { vm.deleteProfile(target.id) }
            },
        )
    }

    if (showDeleteAll) {
        AlertDialog(
            onDismissRequest = { showDeleteAll = false },
            title = { Text("删除所有行程数据？") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        "全部行程、事件、反馈和周报将被删除，无法恢复。驾驶员档案保留。",
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        showDeleteAll = false
                        scope.launch { vm.deleteAllData() }
                    },
                ) { Text("全部删除", color = palette.negative) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteAll = false }) { Text("取消") }
            },
        )
    }

    if (showUpdateDialog) {
        AppUpdateDialog(onDismiss = { showUpdateDialog = false })
    }

    if (showAiCapabilities) {
        ModalBottomSheet(
            onDismissRequest = { showAiCapabilities = false },
            sheetState = aiSheetState,
            containerColor = palette.surface,
        ) {
            AiCapabilitiesDetailContent(
                settings = settings,
                onClose = { showAiCapabilities = false },
            )
        }
    }

    if (showClearDemo) {
        val profile = active
        AlertDialog(
            onDismissRequest = { showClearDemo = false },
            title = { Text("清除模拟数据？") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        "删除当前驾驶员「${profile?.nickname.orEmpty()}」的 ${state.demoCount} 段模拟数据？",
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && profile != null,
                    onClick = {
                        showClearDemo = false
                        scope.launch { vm.clearDemoData() }
                    },
                ) { Text("清除", color = palette.negative) }
            },
            dismissButton = {
                TextButton(onClick = { showClearDemo = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun CurrentProfileSummary(
    profile: DriverProfile,
    canEdit: Boolean,
    onEdit: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    YujianCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(palette.accentSoft),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    profile.nickname.trim().take(1).ifEmpty { "驾" },
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.accent,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "当前驾驶员",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.accent,
                )
                Text(
                    profile.nickname,
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary,
                )
            }
            TextButton(enabled = canEdit, onClick = onEdit) { Text("编辑") }
        }
    }
}

@Composable
private fun ProfileRow(
    profile: DriverProfile,
    active: Boolean,
    canEdit: Boolean,
    onSwitch: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    YujianCard(contentPadding = PaddingValues(16.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(
                    profile.nickname,
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary,
                )
            }
            if (active) {
                Pill(
                    text = "使用中",
                    color = palette.positive,
                    background = palette.positiveSoft,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth()) {
            TextButton(
                onClick = onSwitch,
                enabled = canEdit && !active,
                modifier = Modifier.weight(1f),
            ) {
                Text(if (active) "当前" else "切换")
            }
            TextButton(
                onClick = onEdit,
                enabled = canEdit,
                modifier = Modifier.weight(1f),
            ) {
                Text("编辑")
            }
            TextButton(
                onClick = onDelete,
                enabled = canEdit,
                modifier = Modifier.weight(1f),
            ) {
                Text("删除", color = if (canEdit) palette.negative else palette.textTertiary)
            }
        }
    }
}

@Composable
private fun CurrentProfileCounts(
    tripCount: Int,
    demoCount: Int,
) {
    val palette = LocalYujianPalette.current
    YujianCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Rounded.Insights,
                contentDescription = null,
                tint = palette.accent,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "当前驾驶员记录",
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary,
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "行程 $tripCount 段 · 模拟数据 $demoCount 段",
            style = MaterialTheme.typography.titleSmall,
            color = palette.textPrimary,
        )
    }
}

@Composable
private fun DriverFormDialog(
    initial: DriverProfile?,
    locked: Boolean,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, Int?, String, String) -> Unit,
) {
    val palette = LocalYujianPalette.current
    val editing = initial != null
    var nickname by remember(initial?.id) { mutableStateOf(initial?.nickname.orEmpty()) }
    var nicknameError by remember(initial?.id) { mutableStateOf<String?>(null) }
    var drivingYears by remember(initial?.id) { mutableStateOf(initial?.drivingYears?.toString().orEmpty()) }
    var drivingYearsError by remember(initial?.id) { mutableStateOf<String?>(null) }
    var vehicle by remember(initial?.id) { mutableStateOf(initial?.vehicle.orEmpty()) }
    var routeAlias by remember(initial?.id) { mutableStateOf(initial?.routeAlias.orEmpty()) }
    val fieldsEnabled = !busy && !locked

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (editing) "编辑驾驶员档案" else "新建驾驶员档案") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding(),
            ) {
                if (locked) {
                    Text(
                        ProfileViewModel.LOCKED_MESSAGE,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.warning,
                    )
                    Spacer(Modifier.height(10.dp))
                }
                OutlinedTextField(
                    value = nickname,
                    onValueChange = {
                        nickname = it
                        nicknameError = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = fieldsEnabled,
                    label = { Text("昵称（必填）") },
                    isError = nicknameError != null,
                    supportingText = nicknameError?.let { message -> { Text(message) } },
                    singleLine = true,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = drivingYears,
                    onValueChange = {
                        drivingYears = it
                        drivingYearsError = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = fieldsEnabled,
                    label = { Text("驾龄（可选）") },
                    isError = drivingYearsError != null,
                    supportingText = drivingYearsError?.let { message -> { Text(message) } },
                    singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                    ),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = vehicle,
                    onValueChange = { vehicle = it },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = fieldsEnabled,
                    label = { Text("车型（可选）") },
                    singleLine = true,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = routeAlias,
                    onValueChange = { routeAlias = it },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = fieldsEnabled,
                    label = { Text("常用路线别名（可选）") },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = fieldsEnabled,
                onClick = {
                    val nicknameProblem = validateNickname(nickname)
                    val yearsProblem = validateDrivingYears(drivingYears)
                    nicknameError = nicknameProblem
                    drivingYearsError = yearsProblem
                    if (nicknameProblem == null && yearsProblem == null) {
                        onSave(
                            nickname.trim(),
                            parseDrivingYears(drivingYears),
                            vehicle.trim(),
                            routeAlias.trim(),
                        )
                    }
                },
            ) { Text(if (editing) "保存" else "创建") }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun DeleteDriverDialog(
    profile: DriverProfile,
    impact: DriverDeleteImpact?,
    locked: Boolean,
    busy: Boolean,
    exportNotice: String?,
    exportSucceeded: Boolean?,
    onDismiss: () -> Unit,
    onExport: () -> Unit,
    onConfirm: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("删除驾驶员档案？") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                Text("将删除「${profile.nickname}」的档案及其全部数据，不可恢复。")
                Spacer(Modifier.height(10.dp))
                if (impact == null) {
                    Text(
                        "正在统计将删除的数据…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary,
                    )
                } else {
                    Text(
                        "行程 ${impact.tripCount} 段、媒体 ${impact.mediaCount} 个、练习 ${impact.practiceCount} 项。",
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.textPrimary,
                    )
                }
                if (locked) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        ProfileViewModel.LOCKED_MESSAGE,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.warning,
                    )
                }
                Spacer(Modifier.height(4.dp))
                TextButton(
                    onClick = onExport,
                    enabled = impact != null && !busy,
                ) { Text("导出数据") }
                if (exportNotice != null) {
                    Text(
                        exportNotice,
                        style = MaterialTheme.typography.bodyMedium,
                        color = when (exportSucceeded) {
                            true -> palette.positive
                            false -> palette.negative
                            null -> palette.textSecondary
                        },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = impact != null && !busy && !locked,
                onClick = onConfirm,
            ) {
                Text(
                    "删除档案",
                    color = if (impact != null && !busy && !locked) palette.negative else palette.textTertiary,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

private fun validateNickname(value: String): String? =
    if (value.trim().isEmpty()) "请填写昵称" else null

private fun validateDrivingYears(value: String): String? {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return null
    val years = trimmed.toIntOrNull() ?: return "请输入 0–60 的整数"
    return if (years in 0..60) null else "请输入 0–60 的整数"
}

private fun parseDrivingYears(value: String): Int? =
    value.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()

private fun exportFileName(nickname: String): String {
    val safe = nickname
        .trim()
        .filter { it.isLetterOrDigit() || it == '-' || it == '_' }
        .take(24)
        .ifBlank { "driver" }
    return "yujian-$safe-${LocalDate.now()}.json"
}

/**
 * Saves the payload directly to the public Downloads collection on API 29+.
 * Returns the actual display name after MediaStore de-duplication, or null.
 */
private fun saveJsonToDownloads(context: Context, fileName: String, payload: String): String? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
        put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = runCatching { resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) }
        .getOrNull() ?: return null
    return runCatching {
        resolver.openOutputStream(uri)?.use { stream ->
            stream.write(payload.toByteArray(Charsets.UTF_8))
        } ?: error("无法打开文件")
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        resolver.query(
            uri,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else fileName
        } ?: fileName
    }.getOrElse {
        runCatching { resolver.delete(uri, null, null) }
        null
    }
}
