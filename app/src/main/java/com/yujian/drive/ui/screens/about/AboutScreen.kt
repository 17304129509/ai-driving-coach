package com.yujian.drive.ui.screens.about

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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.yujian.drive.BuildConfig
import com.yujian.drive.ui.components.BrandMark
import com.yujian.drive.ui.components.Pill
import com.yujian.drive.ui.theme.LocalYujianPalette
import com.yujian.drive.update.AppUpdateDialog

@Composable
fun AboutScreen(onBack: () -> Unit) {
    val palette = LocalYujianPalette.current
    var showUpdateDialog by remember { mutableStateOf(false) }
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
                    "关于",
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
                    "驾驶习惯教练",
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.accent,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    "版本 ${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textTertiary,
                )
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = { showUpdateDialog = true }) {
                    Text("检查更新", color = palette.accent)
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Pill("默认安静", color = palette.positive, background = palette.positiveSoft)
                    Pill("一次一个习惯", color = palette.accent, background = palette.accentSoft)
                    Pill("只跟自己比", color = palette.textSecondary, background = palette.surfaceElevated)
                }
            }
        }
    }

    if (showUpdateDialog) {
        AppUpdateDialog(onDismiss = { showUpdateDialog = false })
    }
}
