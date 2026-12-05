package com.yujian.drive.ui.screens.onboarding

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.yujian.drive.data.AppContainer
import com.yujian.drive.ui.components.BrandMark
import com.yujian.drive.ui.components.GhostActionButton
import com.yujian.drive.ui.components.Pill
import com.yujian.drive.ui.components.PrimaryActionButton
import com.yujian.drive.ui.components.RoadBackdrop
import com.yujian.drive.ui.theme.LocalYujianPalette
import com.yujian.drive.ui.theme.YujianTheme
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun OnboardingScreen(
    container: AppContainer,
    onDone: () -> Unit,
) {
    YujianTheme(darkTheme = true) {
        val palette = LocalYujianPalette.current
        val scope = rememberCoroutineScope()
        val context = LocalContext.current
        val pager = rememberPagerState(pageCount = { 3 })
        var consent by remember { mutableStateOf(false) }
        var showConsentError by remember { mutableStateOf(false) }

        fun complete() {
            scope.launch {
                container.settingsRepository.setConsentGiven(true)
                container.settingsRepository.setOnboardingDone(true)
                onDone()
            }
        }

        val permissionLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions(),
        ) { complete() }

        fun requestPermissionsAndFinish() {
            if (!consent) {
                showConsentError = true
                return
            }
            showConsentError = false
            val permissions = buildList {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
                add(Manifest.permission.CAMERA)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    add(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            permissionLauncher.launch(permissions.toTypedArray())
        }

        Box(Modifier.fillMaxSize().background(palette.background)) {
            RoadBackdrop(Modifier.fillMaxSize(), night = true)
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                palette.background.copy(alpha = 0.35f),
                                palette.background.copy(alpha = 0.88f),
                                palette.background,
                            ),
                        ),
                    ),
            )

            Column(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 26.dp)
                    .padding(top = 64.dp, bottom = 30.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BrandMark(Modifier.size(34.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "驭见",
                        style = MaterialTheme.typography.headlineSmall,
                        color = palette.textPrimary,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "${pager.currentPage + 1} / 3",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textTertiary,
                    )
                }

                HorizontalPager(
                    state = pager,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(top = 26.dp),
                ) { page ->
                    when (page) {
                        0 -> WelcomePage()
                        1 -> MethodPage()
                        else -> PrivacyPage(
                            consent = consent,
                            onConsentChange = {
                                consent = it
                                if (it) showConsentError = false
                            },
                            showError = showConsentError,
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    modifier = Modifier.padding(bottom = 22.dp),
                ) {
                    repeat(3) { index ->
                        Box(
                            Modifier
                                .width(if (index == pager.currentPage) 26.dp else 8.dp)
                                .height(8.dp)
                                .clip(CircleShape)
                                .background(
                                    if (index == pager.currentPage) palette.accent else palette.hairline,
                                ),
                        )
                    }
                }

                if (pager.currentPage < 2) {
                    PrimaryActionButton(
                        text = if (pager.currentPage == 0) "看看怎么工作" else "了解隐私与权限",
                        onClick = {
                            scope.launch { pager.animateScrollToPage(pager.currentPage + 1) }
                        },
                        icon = Icons.Rounded.ArrowForward,
                    )
                } else {
                    PrimaryActionButton(
                        text = "开始本地分析",
                        onClick = ::requestPermissionsAndFinish,
                        icon = Icons.Rounded.Bolt,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "权限可以稍后再开；没有相机时，驭见会降级为 IMU + 定位，并明确标注。",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textTertiary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun WelcomePage() {
    val palette = LocalYujianPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Spacer(Modifier.height(20.dp))
        Pill(
            text = "驾驶习惯教练",
            color = palette.accent,
            background = palette.accentSoft,
            icon = Icons.Rounded.Visibility,
        )
        Text(
            text = "别人提醒你\n开得怎么样。",
            style = MaterialTheme.typography.displayMedium,
            color = palette.textPrimary,
        )
        Text(
            text = "我们帮你改掉一个习惯。",
            style = MaterialTheme.typography.headlineSmall,
            color = palette.accent,
        )
        Text(
            text = "后摄看路，IMU 看车，定位看场景。先判断这一次急刹是路口预防、匝道并线还是危险操作，再决定该不该开口。",
            style = MaterialTheme.typography.bodyLarge,
            color = palette.textSecondary,
            modifier = Modifier.padding(top = 6.dp),
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("默认安静", color = palette.positive, background = palette.positiveSoft)
            Pill("一次一个习惯", color = palette.accent, background = palette.accentSoft)
            Pill("默认本地", color = palette.textSecondary, background = palette.surfaceElevated)
        }
    }
}

@Composable
private fun MethodPage() {
    val palette = LocalYujianPalette.current
    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Spacer(Modifier.height(20.dp))
        Text(
            text = "先看路，再看人。",
            style = MaterialTheme.typography.displaySmall,
            color = palette.textPrimary,
        )
        Text(
            text = "同一个 0.35g 的减速度，在匝道是正常过弯，在拥堵跟车是急刹，在路口是预防性减速。只靠阈值表会误报，所以我们要把上下文拼起来。",
            style = MaterialTheme.typography.bodyLarge,
            color = palette.textSecondary,
        )
        listOf(
            Triple("01", "后摄看路", "车道线、前车距离、跟车时距。单目测距会标注误差，不假装精确。"),
            Triple("02", "IMU 看车", "50Hz 加速度与陀螺仪，自动学习手机安装方向，不要求固定支架。"),
            Triple("03", "场景做解释", "匝道、路口、拥堵、高速、夜间；场景在本地推断，百度定位只增强位置与路名。"),
        ).forEach { (number, title, body) ->
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(
                    text = number,
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.accent,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Column {
                    Text(title, style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
                    Spacer(Modifier.height(4.dp))
                    Text(body, style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(androidx.compose.foundation.shape.RoundedCornerShape(18.dp))
                .background(palette.surface.copy(alpha = 0.75f))
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Rounded.Lock, null, tint = palette.positive, modifier = Modifier.size(20.dp))
            Text(
                text = "该说的时候说，不该说的时候保持安静。首次行程先用规则，3–5 次后再按你的反馈个性化。",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary,
            )
        }
    }
}

@Composable
private fun PrivacyPage(
    consent: Boolean,
    onConsentChange: (Boolean) -> Unit,
    showError: Boolean,
) {
    val palette = LocalYujianPalette.current
    val scroll = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(20.dp))
        Text(
            text = "你的路，只属于你。",
            style = MaterialTheme.typography.displaySmall,
            color = palette.textPrimary,
        )
        Text(
            text = "原始视频默认不上传，分析在手机上完成。事件、行程和反馈都存在本地；百度定位增强开启时会联网，可随时在设置里关闭。",
            style = MaterialTheme.typography.bodyLarge,
            color = palette.textSecondary,
        )
        listOf(
            "后摄：只在记录行程时分析，不保存连续视频（除非你主动开启）",
            "定位：用于距离、速度与场景推断；百度增强会向百度发送设备与位置信息",
            "通知：只用于前台记录状态和行程完成提醒",
        ).forEach { line ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    Modifier
                        .padding(top = 7.dp)
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(palette.positive),
                )
                Text(line, style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                .background(palette.surface.copy(alpha = 0.7f))
                .padding(end = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = consent,
                onCheckedChange = onConsentChange,
                colors = CheckboxDefaults.colors(
                    checkedColor = palette.accent,
                    uncheckedColor = palette.textTertiary,
                    checkmarkColor = Color(0xFF201607),
                ),
            )
            Text(
                text = "我同意在本机处理行程数据；如开启百度定位增强，同意百度处理设备与位置信息。我理解驭见只是辅助，不替代我的注意力与判断。",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary,
            )
        }
        if (showError) {
            Text(
                text = "需要先勾选这一项才能继续。",
                style = MaterialTheme.typography.labelMedium,
                color = palette.negative,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = "你也可以先跳过权限，进入 App 后再逐项开启。没有相机时事件解释会降级，但记录仍然可用。",
            style = MaterialTheme.typography.labelSmall,
            color = palette.textTertiary,
        )
    }
}
