package com.yujian.drive.update

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.yujian.drive.ui.screens.trip.TripVideoHelper
import com.yujian.drive.ui.theme.LocalYujianPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private sealed interface UpdateUiState {
    data object Checking : UpdateUiState
    data class UpToDate(val currentVersion: String, val latestTag: String) : UpdateUiState
    data class Available(val release: AppReleaseInfo) : UpdateUiState
    data class Downloading(val release: AppReleaseInfo, val progress: DownloadProgress) : UpdateUiState
    data class Ready(
        val release: AppReleaseInfo,
        val apkFile: File,
        val sha256Verified: Boolean,
        val usedDelta: Boolean,
        val downloadedBytes: Long,
        val reusedBytes: Long,
    ) : UpdateUiState
    data class Error(val message: String, val release: AppReleaseInfo? = null) : UpdateUiState
}

@Composable
fun AppUpdateDialog(
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = LocalYujianPalette.current
    val scope = rememberCoroutineScope()
    var uiState by remember { mutableStateOf<UpdateUiState>(UpdateUiState.Checking) }
    var needInstallPermHint by remember { mutableStateOf(false) }

    fun triggerCheck() {
        uiState = UpdateUiState.Checking
        needInstallPermHint = false
        scope.launch {
            val res = withContext(Dispatchers.IO) { AppUpdateManager.checkLatestRelease(context = context) }
            uiState = when (res) {
                is UpdateCheckResult.UpdateAvailable -> UpdateUiState.Available(res.release)
                is UpdateCheckResult.UpToDate -> UpdateUiState.UpToDate(res.currentVersion, res.latestTag)
                is UpdateCheckResult.Failed -> UpdateUiState.Error(res.reason)
            }
        }
    }

    fun triggerDownload(release: AppReleaseInfo) {
        needInstallPermHint = false
        val plan = release.deltaPlan
        val initProgress = if (plan != null && plan.worthUsingDelta) {
            DownloadProgress(
                downloadedBytes = 0L,
                totalBytes = plan.downloadBytes,
                isDelta = true,
                reusedBytes = plan.reusedBytes,
                totalChunks = plan.rangeOps.size,
                stageLabel = "正在复用本机相同二进制块…",
            )
        } else {
            DownloadProgress(0L, release.apkSizeBytes)
        }
        uiState = UpdateUiState.Downloading(release, initProgress)
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                AppUpdateManager.downloadApk(context, release) { progress ->
                    scope.launch(Dispatchers.Main) {
                        if (uiState is UpdateUiState.Downloading) {
                            uiState = UpdateUiState.Downloading(release, progress)
                        }
                    }
                }
            }
            when (res) {
                is DownloadResult.ReadyToInstall -> {
                    uiState = UpdateUiState.Ready(
                        release = release,
                        apkFile = res.apkFile,
                        sha256Verified = res.sha256Verified,
                        usedDelta = res.usedDelta,
                        downloadedBytes = res.downloadedBytes,
                        reusedBytes = res.reusedBytes,
                    )
                    if (AppUpdateManager.canRequestPackageInstalls(context)) {
                        AppUpdateManager.launchApkInstaller(context, res.apkFile)
                    } else {
                        needInstallPermHint = true
                    }
                }
                is DownloadResult.Failed -> uiState = UpdateUiState.Error(res.reason, release)
            }
        }
    }

    LaunchedEffect(Unit) { triggerCheck() }

    AlertDialog(
        onDismissRequest = {
            if (uiState !is UpdateUiState.Downloading) onDismiss()
        },
        title = { Text("应用内检查更新") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "当前版本：v${AppUpdateManager.currentDisplayVersion()}",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.textSecondary,
                )
                when (val s = uiState) {
                    UpdateUiState.Checking -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(strokeWidth = 2.dp, color = palette.accent)
                            Text("正在连接 GitHub Releases 检查最新版本…", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    is UpdateUiState.UpToDate -> {
                        Text(
                            text = "当前已是最新版本（远端最新：${s.latestTag}）。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.positive,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    is UpdateUiState.Available -> {
                        val sizeText = if (s.release.apkSizeBytes > 0L) {
                            TripVideoHelper.formatFileSize(s.release.apkSizeBytes)
                        } else {
                            "未知大小"
                        }
                        val plan = s.release.deltaPlan?.takeIf { it.worthUsingDelta }
                        Text(
                            text = "发现新版本：${s.release.tagName}（完整包 $sizeText）",
                            style = MaterialTheme.typography.titleSmall,
                            color = palette.accent,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (plan != null) {
                            Text(
                                text = "二进制增量更新可用：本地已复用 ${TripVideoHelper.formatFileSize(plan.reusedBytes)}（省 ${plan.savedPercent}%），本次仅需下载 ${TripVideoHelper.formatFileSize(plan.downloadBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.positive,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        Text(
                            text = "匹配安装包：${s.release.apkName}（SHA-256 校验 + 保留本地数据覆盖安装）",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textSecondary,
                        )
                        if (s.release.notes.isNotBlank()) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = s.release.notes.take(420),
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textPrimary,
                            )
                        }
                    }
                    is UpdateUiState.Downloading -> {
                        val frac = s.progress.fraction
                        val dlText = TripVideoHelper.formatFileSize(s.progress.downloadedBytes)
                        val totText = if (s.progress.totalBytes > 0L) {
                            TripVideoHelper.formatFileSize(s.progress.totalBytes)
                        } else {
                            "计算中"
                        }
                        val titleLine = if (s.progress.isDelta) {
                            val stage = s.progress.stageLabel ?: "二进制增量下载中"
                            "$stage：$dlText / $totText"
                        } else {
                            (if (s.progress.resumed) "断点续传中：" else "正在下载：") + "$dlText / $totText"
                        }
                        Text(
                            text = titleLine,
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textPrimary,
                        )
                        if (s.progress.isDelta && s.progress.reusedBytes > 0L) {
                            Text(
                                text = "已从当前已安装 APK 复用 ${TripVideoHelper.formatFileSize(s.progress.reusedBytes)} 相同二进制数据，仅拉取差异块。",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.positive,
                            )
                        }
                        if (frac != null) {
                            LinearProgressIndicator(
                                progress = { frac },
                                modifier = Modifier.fillMaxWidth(),
                                color = palette.accent,
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth(),
                                color = palette.accent,
                            )
                        }
                        Text(
                            text = "完成后会自动校验整包 SHA-256 并调起系统覆盖安装。",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textSecondary,
                        )
                    }
                    is UpdateUiState.Ready -> {
                        val deltaTag = if (s.usedDelta && s.reusedBytes > 0L) {
                            "二进制增量合成 · 节省 ${TripVideoHelper.formatFileSize(s.reusedBytes)} · "
                        } else {
                            ""
                        }
                        Text(
                            text = "已就绪：${s.release.tagName}（$deltaTag" +
                                (if (s.sha256Verified) "SHA-256 校验通过）" else "已下载）"),
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.positive,
                            fontWeight = FontWeight.Medium,
                        )
                        if (needInstallPermHint) {
                            Text(
                                text = "请先授予「允许安装未知应用」权限，返回后点击「立即安装」即可直接覆盖升级。",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.warning,
                            )
                        } else {
                            Text(
                                text = "可直接覆盖更新，本地历史行程与驾驶员档案会自动保留。",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textSecondary,
                            )
                        }
                    }
                    is UpdateUiState.Error -> {
                        Text(
                            text = s.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.negative,
                        )
                    }
                }
            }
        },
        confirmButton = {
            when (val s = uiState) {
                is UpdateUiState.Available -> {
                    val plan = s.release.deltaPlan?.takeIf { it.worthUsingDelta }
                    val btnLabel = if (plan != null) {
                        "增量更新（${TripVideoHelper.formatFileSize(plan.downloadBytes)}）"
                    } else {
                        "下载并更新"
                    }
                    TextButton(onClick = { triggerDownload(s.release) }) {
                        Text(btnLabel, color = palette.accent)
                    }
                }
                is UpdateUiState.Ready -> {
                    if (needInstallPermHint && !AppUpdateManager.canRequestPackageInstalls(context)) {
                        TextButton(onClick = {
                            AppUpdateManager.openInstallPermissionSettings(context)
                            needInstallPermHint = false
                        }) {
                            Text("去开启安装权限", color = palette.accent)
                        }
                    } else {
                        TextButton(onClick = {
                            if (AppUpdateManager.canRequestPackageInstalls(context)) {
                                AppUpdateManager.launchApkInstaller(context, s.apkFile)
                            } else {
                                needInstallPermHint = true
                            }
                        }) {
                            Text("立即安装", color = palette.accent)
                        }
                    }
                }
                is UpdateUiState.Error -> {
                    TextButton(onClick = {
                        val rel = s.release
                        if (rel != null) triggerDownload(rel) else triggerCheck()
                    }) {
                        Text(if (s.release != null) "断点续传重试" else "重新检查", color = palette.accent)
                    }
                }
                else -> Unit
            }
        },
        dismissButton = {
            Row {
                val relUrl = when (val s = uiState) {
                    is UpdateUiState.Available -> s.release.htmlUrl
                    is UpdateUiState.Error -> s.release?.htmlUrl
                    else -> null
                }
                if (relUrl != null) {
                    TextButton(onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(relUrl)))
                        }
                    }) {
                        Text("GitHub 页面")
                    }
                }
                TextButton(
                    enabled = uiState !is UpdateUiState.Downloading,
                    onClick = onDismiss,
                ) {
                    Text("关闭")
                }
            }
        },
    )
}
