package com.yujian.drive.ui.screens.about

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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.yujian.drive.BuildConfig
import com.yujian.drive.ui.components.BrandMark
import com.yujian.drive.ui.components.Pill
import com.yujian.drive.ui.components.YujianCard
import com.yujian.drive.ui.theme.LocalYujianPalette

@Composable
fun AboutScreen(onBack: () -> Unit) {
    val palette = LocalYujianPalette.current
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .statusBarsPadding(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 30.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.Rounded.ArrowBack, "返回", tint = palette.textPrimary)
                }
                Text(
                    "关于驭见",
                    style = MaterialTheme.typography.headlineSmall,
                    color = palette.textPrimary,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
        }

        item {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(26.dp))
                    .background(palette.surface)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                BrandMark(Modifier.size(58.dp))
                Spacer(Modifier.height(16.dp))
                Text(
                    "驭见",
                    style = MaterialTheme.typography.displaySmall,
                    color = palette.textPrimary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "少说一句，改掉一个习惯。",
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.accent,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    "版本 ${BuildConfig.VERSION_NAME} · Android 第一版",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                )
            }
        }

        item {
            YujianCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.AutoAwesome, null, tint = palette.accent, modifier = Modifier.size(19.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("三个产品原则", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                }
                Spacer(Modifier.height(12.dp))
                Principle("01", "默认安静", "先决定什么时候闭嘴，再决定什么时候提醒。")
                Principle("02", "一次一个习惯", "四周一个周期，用可解释的事件卡和周报证明有没有变好。")
                Principle("03", "只跟自己比", "不排名、不羞辱；强度与置信度分开，不把一次意外当成人格。")
            }
        }

        item {
            YujianCard {
                Text("技术栈", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Pill("Kotlin", color = palette.accent, background = palette.accentSoft)
                    Pill("Compose", color = palette.accent, background = palette.accentSoft)
                    Pill("CameraX", color = palette.textSecondary, background = palette.surfaceElevated)
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Pill("Room", color = palette.textSecondary, background = palette.surfaceElevated)
                    Pill("TFLite", color = palette.textSecondary, background = palette.surfaceElevated)
                    Pill("百度定位", color = palette.textSecondary, background = palette.surfaceElevated)
                    Pill("纯 Kotlin 分析内核", color = palette.positive, background = palette.positiveSoft)
                }
            }
        }

        item {
            YujianCard {
                Row(verticalAlignment = Alignment.Top) {
                    Icon(Icons.Rounded.Info, null, tint = palette.textTertiary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(9.dp))
                    Text(
                        "本 App 为参赛原型，不用于商业运营。示例行程由合成驾驶数据生成，用于展示完整流程；真实记录需要你自己安装并授权。TensorFlow Lite、CameraX、Jetpack Compose、Room 等开源组件遵循各自许可证。",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun Principle(number: String, title: String, body: String) {
    val palette = LocalYujianPalette.current
    Row(Modifier.padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(number, style = MaterialTheme.typography.labelSmall, color = palette.accent)
        Column {
            Text(title, style = MaterialTheme.typography.titleSmall, color = palette.textPrimary)
            Spacer(Modifier.height(2.dp))
            Text(body, style = MaterialTheme.typography.bodySmall, color = palette.textSecondary)
        }
    }
}
