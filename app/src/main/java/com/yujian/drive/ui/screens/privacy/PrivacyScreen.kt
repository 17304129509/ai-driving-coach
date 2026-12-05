package com.yujian.drive.ui.screens.privacy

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.yujian.drive.ui.components.GhostActionButton
import com.yujian.drive.ui.components.Pill
import com.yujian.drive.ui.components.SectionTitle
import com.yujian.drive.ui.components.YujianCard
import com.yujian.drive.ui.theme.LocalYujianPalette

@Composable
fun PrivacyScreen(
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
) {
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
                Column(Modifier.padding(start = 4.dp)) {
                    Text("隐私与边界", style = MaterialTheme.typography.headlineSmall, color = palette.textPrimary)
                    Text(
                        "本地优先，可解释，可删除。",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textSecondary,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "你的路，只属于你。",
                style = MaterialTheme.typography.displaySmall,
                color = palette.textPrimary,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "驭见不卖数据，也不把驾驶变成监控。相机与 IMU 分析在本机完成；百度定位增强开启时会联网，可随时关闭。原始视频默认不保存、不上传。",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary,
            )
        }

        item {
            YujianCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Lock, null, tint = palette.positive, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(9.dp))
                    Text("本地优先", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
                }
                Spacer(Modifier.height(12.dp))
                PrivacyLine("相机画面只用于实时分析，默认不落盘；开启「保存视频」后也只存本机。")
                PrivacyLine("IMU、定位、视觉结论与反馈存在本机 Room 数据库，可导出为 JSON。")
                PrivacyLine("百度定位增强是可选项；开启后设备与位置信息会发送到百度，关闭后完全离线。")
                PrivacyLine("删除行程会级联删除它的事件、遥测与提醒记录；删除全部数据不可恢复。")
            }
        }

        item {
            YujianCard {
                SectionTitle(
                    title = "我们存什么",
                    subtitle = "只留对复盘有用的东西，不留连续音视频。",
                )
                Spacer(Modifier.height(14.dp))
                StorageRow("存", "行程起止、距离、1Hz 速度/加速度、事件与场景分段", palette.positive)
                StorageRow("存", "单目估计的车距/时距、车道偏移、置信度与数据缺口", palette.positive)
                StorageRow("存", "你对每张事件卡的反馈（说得对/太早/太吵/不合时宜/不准）", palette.positive)
                StorageRow("可选", "百度定位增强开启时：设备与位置信息由百度 SDK 处理", palette.accent)
                StorageRow("不存", "连续原始视频（除非你主动开启本地保存）", palette.negative)
                StorageRow("不存", "麦克风音频、通讯录、照片、常去地点画像", palette.negative)
            }
        }

        item {
            YujianCard {
                SectionTitle(
                    title = "你的控制",
                    subtitle = "每一项都可以关，关了会明确降级，而不是假装还能看见。",
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("可关闭", color = palette.textSecondary, background = palette.surfaceElevated)
                    Pill("可导出", color = palette.accent, background = palette.accentSoft)
                    Pill("可删除", color = palette.negative, background = palette.negativeSoft)
                }
                Spacer(Modifier.height(14.dp))
                GhostActionButton(
                    text = "去设置里管理权限与数据",
                    onClick = onOpenSettings,
                    icon = Icons.Rounded.Tune,
                )
            }
        }

        item {
            YujianCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Shield, null, tint = palette.accent, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(9.dp))
                    Text("辅助边界", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
                }
                Spacer(Modifier.height(12.dp))
                PrivacyLine("驭见不控制车辆、不接管方向与刹车，也不是自动驾驶。")
                PrivacyLine("行车中只有语音与震动；任何需要看的内容都留到停车后。")
                PrivacyLine("安全内核只做提醒；最终判断与操作永远由驾驶员完成。")
            }
        }

        item {
            YujianCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Delete, null, tint = palette.textTertiary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(9.dp))
                    Text("第一版的真实边界", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                }
                Spacer(Modifier.height(10.dp))
                PrivacyLine("场景由 IMU、定位与后摄推断；百度定位只增强位置/路名，不依赖地图显示 Key；匝道/路口识别会有误差。")
                PrivacyLine("单目测距是估计值，事件卡会标注「估计距离」；置信度低的事件只记录、不提醒。")
                PrivacyLine("TFLite 车辆检测模型随 App 打包，不联网下载；不支持后摄的机型会降级为 IMU+定位。")
                PrivacyLine("百度定位只用于增强位置与路名；关闭后场景仍由本地 HMM 推断，功能不中断。")
            }
        }
    }
}

@Composable
private fun PrivacyLine(text: String) {
    val palette = LocalYujianPalette.current
    Row(Modifier.padding(bottom = 9.dp)) {
        Box(
            Modifier
                .padding(top = 7.dp)
                .size(4.dp)
                .clip(CircleShape)
                .background(palette.textTertiary),
        )
        Spacer(Modifier.width(9.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = palette.textSecondary)
    }
}

@Composable
private fun StorageRow(label: String, text: String, color: androidx.compose.ui.graphics.Color) {
    val palette = LocalYujianPalette.current
    Row(Modifier.padding(bottom = 10.dp), verticalAlignment = Alignment.Top) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            modifier = Modifier
                .width(34.dp)
                .clip(CircleShape)
                .background(color.copy(alpha = 0.12f))
                .padding(vertical = 3.dp),
        )
        Spacer(Modifier.width(9.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = palette.textSecondary)
    }
}
