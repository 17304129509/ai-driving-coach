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
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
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
        listOf(
            "01" to "后摄看路",
            "02" to "IMU 看车",
            "03" to "场景做解释",
        ).forEach { (number, title) ->
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(
                    text = number,
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.accent,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Text(title, style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
            }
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
        listOf(
            "相机：画面只在本机分析，默认不保存。",
            "定位：用于速度与场景，百度增强会联网。",
            "通知：只显示记录状态与完成提醒。",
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
                text = "我同意在本机处理行程数据；开启百度增强时，位置信息交由百度处理。",
                style = MaterialTheme.typography.bodyMedium,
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
    }
}
