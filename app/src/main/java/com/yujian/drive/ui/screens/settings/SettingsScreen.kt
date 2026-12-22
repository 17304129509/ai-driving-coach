package com.yujian.drive.ui.screens.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yujian.core.domain.model.QuietMode
import com.yujian.drive.BuildConfig
import com.yujian.drive.data.AppContainer
import com.yujian.drive.ui.components.AiAuthorizationSection
import com.yujian.drive.ui.components.AiCapabilitiesDetailContent
import com.yujian.drive.ui.components.NoticeBanner
import com.yujian.drive.ui.components.Pill
import com.yujian.drive.ui.components.YujianCard
import com.yujian.drive.ui.formatDate
import com.yujian.drive.ui.theme.LocalYujianPalette
import com.yujian.drive.ui.vm.SettingsViewModel
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    container: AppContainer,
    onBack: (() -> Unit)?,
    onOpenPrivacy: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    val vm: SettingsViewModel = viewModel(factory = SettingsViewModel.factory(container))
    val state by vm.state.collectAsStateWithLifecycle()
    val palette = LocalYujianPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var permissionTick by remember { mutableIntStateOf(0) }
    var showDeleteAll by remember { mutableStateOf(false) }
    var showDeleteDemo by remember { mutableStateOf(false) }
    var showAiCapabilities by remember { mutableStateOf(false) }
    val aiSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val settings = state.settings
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

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val payload = vm.exportJson()
            val ok = runCatching {
                context.contentResolver.openOutputStream(uri)?.use { stream ->
                    stream.write(payload.toByteArray(Charsets.UTF_8))
                } ?: error("无法打开文件")
            }.isSuccess
            snackbar.showSnackbar(if (ok) "数据已导出为 JSON。" else "导出失败，请检查存储权限。")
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

    Box(Modifier.fillMaxSize().background(palette.background)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().statusBarsPadding(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 30.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.Rounded.ArrowBack, "返回", tint = palette.textPrimary)
                        }
                    }
                    Column(Modifier.padding(start = if (onBack == null) 4.dp else 0.dp)) {
                        Text(
                            text = if (onBack == null) "我的" else "设置",
                            style = MaterialTheme.typography.headlineSmall,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = "提醒、记录与数据都由你控制。",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textSecondary,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
            }

            if (state.demoCount > 0) {
                item {
                    NoticeBanner(
                        text = "有 ${state.demoCount} 段示例或模拟记录。可在画像和周报中切换到「演示」。",
                        icon = Icons.Rounded.Info,
                        actionLabel = "清除",
                        onAction = { showDeleteDemo = true },
                    )
                }
            }

            item { GroupLabel("驾驶提醒") }
            item {
                YujianCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Tune, null, tint = palette.accent, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "提醒音量",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textPrimary,
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.surfaceSunken)
                            .padding(4.dp),
                    ) {
                        QuietMode.entries.forEach { mode ->
                            val selected = settings.quietMode == mode
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(if (selected) palette.accent else Color.Transparent)
                                    .clickable { vm.setQuietMode(mode) }
                                    .padding(vertical = 9.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = mode.labelZh,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) Color(0xFF201607) else palette.textSecondary,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = when (settings.quietMode) {
                            QuietMode.QUIET -> "只保留安全提醒，其余全部留到停车后。适合新手和夜间。"
                            QuietMode.BALANCED -> "每次行程最多 3 句语音，两次提醒至少间隔 90 秒。默认。"
                            QuietMode.ACTIVE -> "最多 4 句，风险上升时更早开口。适合已经熟悉这套节奏的人。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                }
            }
            item {
                YujianCard(contentPadding = PaddingValues(0.dp)) {
                    SettingSwitchRow(
                        icon = Icons.Rounded.VolumeUp,
                        title = "语音提醒",
                        subtitle = "一句不超过 6 秒，只给动作不讲道理",
                        checked = settings.voiceEnabled,
                        onCheckedChange = vm::setVoiceEnabled,
                    )
                    HorizontalDivider(color = palette.hairline)
                    SettingSwitchRow(
                        icon = Icons.Rounded.Vibration,
                        title = "震动提醒",
                        subtitle = "低风险时只轻震，不开口",
                        checked = settings.hapticsEnabled,
                        onCheckedChange = vm::setHapticsEnabled,
                    )
                }
            }

            item { GroupLabel("记录与性能") }
            item {
                YujianCard(contentPadding = PaddingValues(0.dp)) {
                    SettingSwitchRow(
                        icon = Icons.Rounded.VideoLibrary,
                        title = "保存行车视频",
                        subtitle = "只存本机；默认关闭，原始视频从不上传",
                        checked = settings.videoEnabled,
                        onCheckedChange = vm::setVideoEnabled,
                    )
                    HorizontalDivider(color = palette.hairline)
                    SettingSwitchRow(
                        icon = Icons.Rounded.Save,
                        title = "保存原始采样（训练用）",
                        subtitle = "只存本机、不上传；下次行程生效",
                        checked = settings.rawCaptureEnabled,
                        onCheckedChange = vm::setRawCaptureEnabled,
                    )
                    HorizontalDivider(color = palette.hairline)
                    SettingSwitchRow(
                        icon = Icons.Rounded.BatterySaver,
                        title = "省电模式",
                        subtitle = "只开 IMU 与定位，关后摄分析；事件解释会降级",
                        checked = settings.economyMode,
                        onCheckedChange = vm::setEconomyMode,
                    )
                    HorizontalDivider(color = palette.hairline)
                    SettingSwitchRow(
                        icon = Icons.Rounded.Public,
                        title = "百度定位增强",
                        subtitle = if (BuildConfig.BAIDU_AK.isBlank()) {
                            "未配置 AK；当前只使用系统定位，完全离线"
                        } else {
                            "联网获取更稳的定位与路名；关闭后完全离线"
                        },
                        checked = settings.baiduEnabled && BuildConfig.BAIDU_AK.isNotBlank(),
                        enabled = BuildConfig.BAIDU_AK.isNotBlank(),
                        onCheckedChange = vm::setBaiduEnabled,
                    )
                }
            }

            item { GroupLabel("权限") }
            item {
                YujianCard(contentPadding = PaddingValues(0.dp)) {
                    PermissionRow(
                        icon = Icons.Rounded.LocationOn,
                        title = "定位",
                        granted = hasLocation,
                        detail = "距离、速度与场景推断",
                        onClick = ::openAppSettings,
                    )
                    HorizontalDivider(color = palette.hairline)
                    PermissionRow(
                        icon = Icons.Rounded.CameraAlt,
                        title = "相机",
                        granted = hasCamera,
                        detail = "车道线与前车距离分析",
                        onClick = ::openAppSettings,
                    )
                    HorizontalDivider(color = palette.hairline)
                    PermissionRow(
                        icon = Icons.Rounded.Notifications,
                        title = "通知",
                        granted = hasNotification,
                        detail = "前台记录状态与行程完成提醒",
                        onClick = ::openAppSettings,
                    )
                }
            }

            item { GroupLabel("AI 能力与隐私") }
            item {
                AiAuthorizationSection(
                    settings = settings,
                    onMasterChange = vm::setAiMasterEnabled,
                    onEventExplainChange = vm::setAiEventExplainEnabled,
                    onWeeklySummaryChange = vm::setAiWeeklySummaryEnabled,
                    onOpenDetails = { showAiCapabilities = true },
                )
            }

            item { GroupLabel("数据与隐私") }
            item {
                YujianCard(contentPadding = PaddingValues(0.dp)) {
                    SettingActionRow(
                        icon = Icons.Rounded.FileDownload,
                        title = "导出数据",
                        subtitle = "行程、事件与反馈，JSON 格式",
                        onClick = {
                            val name = "yujian-export-${formatDate(System.currentTimeMillis()).replace("月", "-").replace("日", "")}.json"
                            exportLauncher.launch(name)
                        },
                    )
                    HorizontalDivider(color = palette.hairline)
                    if (state.demoCount > 0) {
                        SettingActionRow(
                            icon = Icons.Rounded.Delete,
                            title = "清除示例数据",
                            subtitle = "保留你的真实行程与反馈",
                            onClick = { showDeleteDemo = true },
                        )
                        HorizontalDivider(color = palette.hairline)
                    }
                    SettingActionRow(
                        icon = Icons.Rounded.Delete,
                        title = "删除所有数据",
                        subtitle = "行程、事件、反馈、周报，全部从本机移除",
                        danger = true,
                        onClick = { showDeleteAll = true },
                    )
                    HorizontalDivider(color = palette.hairline)
                    SettingActionRow(
                        icon = Icons.Rounded.PrivacyTip,
                        title = "隐私与辅助边界",
                        subtitle = "我们存什么、不存什么、你能怎么控制",
                        onClick = onOpenPrivacy,
                    )
                }
            }

            item { GroupLabel("关于") }
            item {
                YujianCard(contentPadding = PaddingValues(0.dp)) {
                    SettingActionRow(
                        icon = Icons.Rounded.Info,
                        title = "关于驭见",
                        subtitle = "版本 ${BuildConfig.VERSION_NAME} · 本地优先的驾驶习惯教练",
                        onClick = onOpenAbout,
                    )
                }
            }

            item {
                Text(
                    text = "驭见是辅助工具，不控制车辆，也不替代你的注意力。行车中只看路，不要看屏幕。",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                )
            }
        }

        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
        )
    }

    if (showDeleteAll) {
        AlertDialog(
            onDismissRequest = { showDeleteAll = false },
            title = { Text("删除所有数据？") },
            text = { Text("这会删除本机上的全部行程、事件、反馈与周报，无法恢复。导出的 JSON 不受影响。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteAll = false
                        vm.deleteAllData()
                    },
                ) { Text("全部删除", color = palette.negative) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteAll = false }) { Text("取消") }
            },
        )
    }
    if (showDeleteDemo) {
        AlertDialog(
            onDismissRequest = { showDeleteDemo = false },
            title = { Text("清除示例数据？") },
            text = { Text("只会删除标记为「示例」的行程，你自己的记录不会动。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteDemo = false
                        vm.deleteDemoData()
                    },
                ) { Text("清除", color = palette.negative) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDemo = false }) { Text("取消") }
            },
        )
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
}

@Composable
private fun GroupLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = LocalYujianPalette.current.textTertiary,
        modifier = Modifier.padding(start = 4.dp, top = 6.dp),
    )
}

@Composable
private fun SettingSwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val palette = LocalYujianPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingIcon(icon)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = palette.textPrimary)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = palette.textTertiary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color(0xFF201607),
                checkedTrackColor = palette.accent,
                uncheckedThumbColor = palette.textSecondary,
                uncheckedTrackColor = palette.surfaceSunken,
            ),
        )
    }
}

@Composable
private fun PermissionRow(
    icon: ImageVector,
    title: String,
    granted: Boolean,
    detail: String,
    onClick: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingIcon(icon)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = palette.textPrimary)
            Text(detail, style = MaterialTheme.typography.labelSmall, color = palette.textTertiary)
        }
        Pill(
            text = if (granted) "已开启" else "去开启",
            color = if (granted) palette.positive else palette.accent,
            background = if (granted) palette.positiveSoft else palette.accentSoft,
        )
    }
}

@Composable
private fun SettingActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingIcon(icon, if (danger) palette.negative else palette.accent)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = if (danger) palette.negative else palette.textPrimary,
            )
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = palette.textTertiary)
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = palette.textTertiary, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun SettingIcon(icon: ImageVector, color: Color = LocalYujianPalette.current.accent) {
    Box(
        Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(color.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = color, modifier = Modifier.size(17.dp))
    }
}

@Suppress("unused")
private val localeAnchor = Locale.CHINA
