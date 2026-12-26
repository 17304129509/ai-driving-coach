package com.yujian.drive.ui.screens.start

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yujian.core.domain.model.DriverProfile
import com.yujian.drive.data.AppContainer
import com.yujian.drive.session.SessionPhase
import com.yujian.drive.ui.components.LoadingState
import com.yujian.drive.ui.components.NoticeBanner
import com.yujian.drive.ui.components.PermissionState
import com.yujian.drive.ui.components.PrimaryActionButton
import com.yujian.drive.ui.components.YujianCard
import com.yujian.drive.ui.theme.LocalYujianPalette
import com.yujian.drive.ui.vm.ImportFailure
import com.yujian.drive.ui.vm.StartDriveViewModel
import kotlinx.coroutines.launch

@Composable
fun StartDriveScreen(
    container: AppContainer,
    onOpenRecord: () -> Unit,
    onOpenDemo: () -> Unit,
    onOpenTrip: (String) -> Unit,
    onOpenProfile: () -> Unit,
) {
    val vm: StartDriveViewModel = viewModel(factory = StartDriveViewModel.factory(container))
    val state by vm.state.collectAsStateWithLifecycle()
    val palette = LocalYujianPalette.current
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var permissionTick by remember { mutableIntStateOf(0) }
    var showSwitcher by rememberSaveable { mutableStateOf(false) }

    val hasLocation = remember(permissionTick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    }
    val hasCamera = remember(permissionTick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    }

    val profile = state.activeProfile
    val recording = state.phase != SessionPhase.IDLE
    val actionsEnabled = profile != null && !recording && !state.importing

    val replayPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            vm.importRoadReplay { context.contentResolver.openInputStream(it) }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        permissionTick++
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.CAMERA] == true
        if (granted) {
            if (vm.startRealTrip()) onOpenRecord()
        } else {
            scope.launch { snackbar.showSnackbar("至少需要定位或相机权限才能开始行程。") }
        }
    }

    fun requestPermissionsThenStart() {
        val permissions = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        permissionLauncher.launch(permissions.toTypedArray())
    }

    fun beginRealTrip() {
        if (profile == null || recording || state.importing) return
        if (!hasLocation && !hasCamera) {
            requestPermissionsThenStart()
        } else if (vm.startRealTrip()) {
            onOpenRecord()
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        permissionTick++
    }

    LaunchedEffect(state.importedTripId) {
        state.importedTripId?.let { tripId ->
            vm.consumeImportedTrip()
            onOpenTrip(tripId)
        }
    }

    LaunchedEffect(state.message) {
        val message = state.message ?: return@LaunchedEffect
        snackbar.showSnackbar(message)
        vm.consumeMessage()
    }

    Box(Modifier.fillMaxSize().background(palette.background)) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 30.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Text(
                    text = "开始驾驶",
                    style = MaterialTheme.typography.displaySmall,
                    color = palette.textPrimary,
                    modifier = Modifier.semantics { heading() },
                )
            }

            if (recording) {
                item {
                    NoticeBanner(
                        text = if (state.phase == SessionPhase.FINISHING) {
                            "正在收尾并保存…"
                        } else {
                            "正在记录"
                        },
                        actionLabel = "返回记录",
                        onAction = onOpenRecord,
                    )
                }
            }

            if (state.isLoading) {
                item { LoadingState(text = "正在读取驾驶员档案…") }
            } else {
                if (profile == null) {
                    item {
                        PermissionState(
                            title = "还没有驾驶员档案",
                            actionLabel = "新建驾驶员档案",
                            onAction = onOpenProfile,
                            icon = Icons.Rounded.Person,
                        )
                    }
                } else {
                    item {
                        DriverCard(
                            profile = profile,
                            canSwitch = !recording && state.profiles.isNotEmpty(),
                            onClickSwitch = { showSwitcher = true },
                        )
                    }
                }

                item {
                    RealDriveCard(
                        hasLocation = hasLocation,
                        hasCamera = hasCamera,
                        enabled = actionsEnabled,
                        onStart = ::beginRealTrip,
                    )
                }

                item {
                    ActionCard(
                        icon = Icons.Rounded.PlayCircle,
                        title = "模拟驾驶",
                        enabled = actionsEnabled,
                        onClick = onOpenDemo,
                    )
                }

                item {
                    if (state.importing) {
                        ImportingCard()
                    } else {
                        ActionCard(
                            icon = Icons.Rounded.FileDownload,
                            title = "导入回放",
                            enabled = actionsEnabled,
                            onClick = {
                                replayPicker.launch(
                                    arrayOf(
                                        "application/json",
                                        "text/plain",
                                        "application/octet-stream",
                                    ),
                                )
                            },
                        )
                    }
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

    if (showSwitcher) {
        DriverSwitcherDialog(
            profiles = state.profiles,
            activeProfile = profile,
            canSwitch = !recording,
            onDismiss = { showSwitcher = false },
            onSelect = { id ->
                showSwitcher = false
                vm.switchDriver(id)
            },
        )
    }

    state.importError?.let { error ->
        ImportErrorDialog(
            error = error,
            onDismiss = vm::consumeImportError,
        )
    }
}

@Composable
private fun DriverCard(
    profile: DriverProfile,
    canSwitch: Boolean,
    onClickSwitch: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    YujianCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "当前驾驶员",
                style = MaterialTheme.typography.labelMedium,
                color = palette.textSecondary,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onClickSwitch,
                enabled = canSwitch,
            ) {
                Text("切换驾驶员", color = if (canSwitch) palette.accent else palette.textTertiary)
            }
        }
        Text(
            text = profile.nickname,
            style = MaterialTheme.typography.titleLarge,
            color = palette.textPrimary,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun RealDriveCard(
    hasLocation: Boolean,
    hasCamera: Boolean,
    enabled: Boolean,
    onStart: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    YujianCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Rounded.DirectionsCar,
                contentDescription = null,
                tint = palette.accent,
                modifier = Modifier.size(21.dp),
            )
            Spacer(Modifier.width(9.dp))
            Text(
                text = "真实行驶",
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary,
            )
        }
        Spacer(Modifier.height(12.dp))
        PermissionRow(
            icon = Icons.Rounded.LocationOn,
            label = "定位权限",
            granted = hasLocation,
        )
        Spacer(Modifier.height(6.dp))
        PermissionRow(
            icon = Icons.Rounded.CameraAlt,
            label = "相机权限",
            granted = hasCamera,
        )
        Spacer(Modifier.height(14.dp))
        PrimaryActionButton(
            text = "开始真实行程",
            onClick = onStart,
            icon = Icons.Rounded.DirectionsCar,
            enabled = enabled,
        )
    }
}

@Composable
private fun PermissionRow(
    icon: ImageVector,
    label: String,
    granted: Boolean,
) {
    val palette = LocalYujianPalette.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = palette.textSecondary,
            modifier = Modifier.size(17.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = palette.textSecondary,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = if (granted) "已授权" else "未授权",
            style = MaterialTheme.typography.labelMedium,
            color = if (granted) palette.positive else palette.warning,
        )
    }
}

@Composable
private fun ActionCard(
    icon: ImageVector,
    title: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    YujianCard(
        onClick = if (enabled) onClick else null,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) palette.accent else palette.textTertiary,
                modifier = Modifier.size(21.dp),
            )
            Spacer(Modifier.width(9.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = if (enabled) palette.textPrimary else palette.textTertiary,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = if (enabled) palette.textTertiary else palette.textTertiary.copy(alpha = 0.4f),
            )
        }
    }
}

@Composable
private fun ImportingCard() {
    val palette = LocalYujianPalette.current
    YujianCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp,
                color = palette.accent,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = "正在校验回放…",
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary,
            )
        }
    }
}

@Composable
private fun DriverSwitcherDialog(
    profiles: List<DriverProfile>,
    activeProfile: DriverProfile?,
    canSwitch: Boolean,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    val palette = LocalYujianPalette.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("切换驾驶员") },
        text = {
            if (profiles.isEmpty()) {
                Text("还没有驾驶员档案。", color = palette.textSecondary)
            } else {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(profiles, key = { it.id }) { profile ->
                        val current = profile.id == activeProfile?.id
                        TextButton(
                            onClick = { onSelect(profile.id) },
                            enabled = canSwitch,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = profile.nickname + if (current) " · 当前" else "",
                                style = MaterialTheme.typography.titleMedium,
                                color = if (current) palette.accent else palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭")
            }
        },
    )
}

@Composable
private fun ImportErrorDialog(
    error: ImportFailure,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("无法导入道路回放") },
        text = {
            Column {
                Text(
                    text = "字段：${error.field}",
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = error.reason,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("知道了")
            }
        },
    )
}
