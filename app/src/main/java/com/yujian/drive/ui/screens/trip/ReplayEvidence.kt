package com.yujian.drive.ui.screens.trip

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.yujian.core.domain.model.DrivingEvent
import com.yujian.core.domain.model.PromptAction
import com.yujian.core.domain.model.PromptRecord
import com.yujian.core.domain.model.RoadScene
import com.yujian.core.domain.replay.ReplayEvidence
import com.yujian.drive.ui.theme.LocalYujianPalette
import java.util.Base64
import org.json.JSONArray

internal val PromptAction.replayLabel: String
    get() = when (this) {
        PromptAction.NOW -> "即时提醒"
        PromptAction.PREPARE -> "等待"
        PromptAction.DEFER -> "行程后提醒"
        PromptAction.SILENT -> "安静记录"
    }

@Composable
internal fun ReplayEventEvidence(event: DrivingEvent, replay: ReplayEvidence, prompt: PromptRecord?, tripStart: Long) {
    val palette = LocalYujianPalette.current
    val image = remember(replay.previewJpeg) {
        runCatching {
            val jpeg = Base64.getDecoder().decode(replay.previewJpeg)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
            if (bounds.outWidth in 1..1280 && bounds.outHeight in 1..720)
                BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)?.asImageBitmap()
            else null
        }.getOrNull()
    }
    if (image != null) {
        Image(
            image,
            "道路回放证据",
            Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
        )
    } else {
        Text(
            text = "证据画面不可用",
            style = MaterialTheme.typography.bodyMedium,
            color = palette.negative,
            modifier = Modifier.padding(bottom = 8.dp),
        )
    }
    Text(
        "第 ${replay.frame} 帧 · 前车 ${replay.trackId ?: "未知"}" +
            (replay.laneId?.let { " · 车道 $it" } ?: ""),
        color = palette.textPrimary,
        modifier = Modifier.semantics { heading() },
    )
    Text("片段 %.1f–%.1f 秒 · 持续 %.1f 秒".format(
        (event.startMillis - tripStart) / 1_000.0, (event.endMillis - tripStart) / 1_000.0, event.durationSeconds),
        color = palette.textPrimary)
    val speed = event.speedMps.takeIf { it > 0 }?.let { "%.1f km/h".format(it * 3.6) } ?: "未知"
    val gap = event.evidence.distanceMeters?.let { "%.2f 米".format(it) } ?: "未知"
    val headway = event.evidence.timeHeadwaySeconds?.let { "%.2f 秒".format(it) } ?: "无法判断"
    Text("车速 $speed · 净间距 $gap · 车头时距 $headway", color = palette.textPrimary)
    event.scene.takeIf { it != RoadScene.UNKNOWN }?.let {
        Text("场景 ${it.labelZh}", color = palette.textSecondary)
    }
    replay.depthMeters?.let { Text("相机纵深 %.2f 米".format(it), color = palette.textSecondary) }
    prompt?.let {
        Text("第 %.1f 秒 · %s（离线回放）".format((it.decidedAtMillis - tripStart) / 1000.0, it.action.replayLabel),
            color = palette.accent)
    }
    Text("${replay.evidenceSource} · ${replay.model}", color = palette.textSecondary)
}

@Composable
internal fun RoadCaseButton() {
    var opened by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val links = LocalUriHandler.current
    TextButton(onClick = { opened = true }) { Text("查看法规和案例") }
    if (opened) {
        val cases = remember(context) {
            runCatching {
                val raw = context.assets.open("road-cases.json").bufferedReader().use { it.readText() }
                val list = JSONArray(raw)
                List(list.length()) { list.getJSONObject(it) }
            }.getOrDefault(emptyList())
        }
        AlertDialog(
            onDismissRequest = { opened = false },
            title = { Text("跟车距离 · 法规和案例") },
            text = {
                LazyColumn(Modifier.heightIn(max = 440.dp)) {
                    item {
                        TextButton(onClick = { runCatching { links.openUri(TRAFFIC_LAW) } }) { Text("道路交通安全法第 43 条") }
                        TextButton(onClick = { runCatching { links.openUri(TRAFFIC_REGULATIONS) } }) { Text("实施条例第 80、85 条") }
                    }
                    items(cases, key = { it.getString("id") }) { case ->
                        Text(case.getString("title"), Modifier.padding(top = 12.dp))
                        Text(case.getString("finding"))
                        Text(case.getString("limitations"))
                        TextButton(onClick = { runCatching { links.openUri(case.getString("url")) } }) {
                            Text(case.getString("publisher"))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { opened = false }) { Text("关闭") } },
        )
    }
}

private const val TRAFFIC_LAW = "https://www.samr.gov.cn/zw/zfxxgk/fdzdgknr/bgt/art/2023/art_79dc72ea621f4a9b8adec327abf5d0e1.html"
private const val TRAFFIC_REGULATIONS = "https://www.samr.gov.cn/zw/zfxxgk/fdzdgknr/bgt/art/2023/art_92d27a3736be4585af2357930349374c.html"
