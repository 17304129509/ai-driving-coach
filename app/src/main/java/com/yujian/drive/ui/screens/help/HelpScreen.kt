package com.yujian.drive.ui.screens.help

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.yujian.drive.ui.components.YujianCard
import com.yujian.drive.ui.screens.settings.SettingActionRow
import com.yujian.drive.ui.theme.LocalYujianPalette

@Composable
fun HelpScreen(
    onBack: () -> Unit,
    onOpenPrivacy: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    val palette = LocalYujianPalette.current

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .statusBarsPadding(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.Rounded.ArrowBack, contentDescription = "返回", tint = palette.textPrimary)
                }
                Text(
                    "帮助",
                    style = MaterialTheme.typography.headlineSmall,
                    color = palette.textPrimary,
                    modifier = Modifier
                        .padding(start = 4.dp)
                        .semantics { heading() },
                )
            }
        }

        item {
            HelpSection(title = "快速上手") {
                HelpStep("1. 创建驾驶员档案")
                HelpStep("2. 开启定位与相机权限")
                HelpStep("3. 行车中不要看屏幕")
                HelpStep("4. 停车后管理数据")
            }
        }

        item {
            HelpSection(title = "安全") {
                HelpStep("行车中只看路。")
                HelpStep("提醒只做辅助，不控制车辆。")
            }
        }

        item {
            YujianCard(contentPadding = PaddingValues(0.dp)) {
                SettingActionRow(
                    icon = Icons.Rounded.PrivacyTip,
                    title = "隐私",
                    onClick = onOpenPrivacy,
                )
                HorizontalDivider(color = palette.hairline)
                SettingActionRow(
                    icon = Icons.Rounded.Info,
                    title = "关于驭见",
                    onClick = onOpenAbout,
                )
            }
        }
    }
}

@Composable
private fun HelpSection(
    title: String,
    content: @Composable () -> Unit,
) {
    val palette = LocalYujianPalette.current
    Column {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = palette.textPrimary,
            modifier = Modifier
                .padding(horizontal = 4.dp)
                .semantics { heading() },
        )
        Spacer(Modifier.height(10.dp))
        YujianCard {
            content()
        }
    }
}

@Composable
private fun HelpStep(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = LocalYujianPalette.current.textPrimary,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp),
    )
}
