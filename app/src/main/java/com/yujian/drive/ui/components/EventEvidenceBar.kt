package com.yujian.drive.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.yujian.core.domain.explain.AiGenerationSource
import com.yujian.core.domain.model.DrivingEvent
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.PromptRecord
import com.yujian.core.domain.model.TripSource
import com.yujian.drive.ui.theme.LocalYujianPalette
import java.util.Locale

data class EventEvidenceDisplay(
    val basisSummary: String,
    val confidenceSummary: String,
    val versionSummary: String,
    val sourceLabel: String,
    val detectorScoreText: String,
    val rangeErrorText: String,
    val sceneProbabilityText: String,
    val acceptanceText: String,
    val ruleConditionText: String,
    val copySourceText: String,
)

fun buildEventEvidenceDisplay(
    event: DrivingEvent,
    tripSource: TripSource,
    prompt: PromptRecord?,
    explanationSource: AiGenerationSource = AiGenerationSource.LOCAL_TEMPLATE,
    visionModelVersion: String = "yolo11n-road8-int8-v1 / ufld-lite-int8-v1",
): EventEvidenceDisplay {
    val replay = event.replay
    val sourceLabel = when {
        replay != null -> "导入回放 (${replay.source})"
        tripSource == TripSource.DEMO -> "模拟驾驶"
        tripSource == TripSource.PUBLIC_REPLAY -> "公开回放"
        else -> "真实采集"
    }

    val sensors = buildList {
        when {
            replay != null -> add(replay.evidenceSource)
            tripSource == TripSource.DEMO -> add("合成轨迹与传感器")
            else -> {
                if (event.type == EventType.TAILGATING || event.type == EventType.LANE_DEPARTURE) {
                    add("相机视觉")
                }
                if (event.type == EventType.HARSH_BRAKE || event.type == EventType.HARSH_ACCEL || event.type == EventType.HARSH_CORNER) {
                    add("IMU 50Hz")
                }
                if (event.speedMps > 0.0) add("GPS 车速")
            }
        }
    }.ifEmpty { listOf("未提供传感器依据") }

    val detectorScoreText = when {
        replay != null -> "回放标注/检测 (${replay.model})"
        event.type == EventType.TAILGATING || event.type == EventType.LANE_DEPARTURE ->
            "${(event.confidence * 100).toInt()}% (视觉综合置信度)"
        else -> "未提供（非视觉触发事件）"
    }

    val rangeErrorText = when {
        event.evidence.distanceMeters != null && replay != null ->
            "约 %.2f m（公开轨迹/纵深证据）".format(Locale.CHINA, event.evidence.distanceMeters)
        event.evidence.distanceMeters != null ->
            "单目估计约 %.1f m（存在标定与纵深误差）".format(Locale.CHINA, event.evidence.distanceMeters)
        else -> "未提供"
    }

    val sceneProbText = if (event.scene.name != "UNKNOWN") {
        "${event.scene.labelZh}（HMM 6状态推断，概率未单独落库时按事件场景核对）"
    } else {
        "未提供（路型未知）"
    }

    val acceptanceText = prompt?.let {
        "${it.action.name} · 通道 ${it.channel.name}（${it.reason}）"
    } ?: "未提供（无对应实时提醒记录）"

    val ruleCond = buildList {
        if (event.evidence.reasons.isNotEmpty()) addAll(event.evidence.reasons)
        replay?.rule?.takeIf { it.isNotBlank() }?.let { add("研究规则 $it") }
    }.ifEmpty {
        listOf("阈值+持续时间判定（持续 ${"%.1f".format(Locale.CHINA, event.durationSeconds)} 秒）")
    }.joinToString("；")

    val modelVer = when {
        replay != null -> "${replay.model} · 规则 ${replay.rule}"
        tripSource == TripSource.DEMO -> "合成内核 · scene-hmm-6state-v1"
        event.type == EventType.TAILGATING || event.type == EventType.LANE_DEPARTURE ->
            "$visionModelVersion · scene-hmm-6state-v1"
        else -> "imu-threshold-v1 · scene-hmm-6state-v1"
    }

    val confSummary = if (replay != null) {
        "依据可核验 · 置信度未以概率形式给出"
    } else {
        "综合置信度 ${(event.confidence * 100).toInt()}%"
    }

    return EventEvidenceDisplay(
        basisSummary = "${sensors.joinToString(" + ")}（$sourceLabel）",
        confidenceSummary = confSummary,
        versionSummary = modelVer,
        sourceLabel = sourceLabel,
        detectorScoreText = detectorScoreText,
        rangeErrorText = rangeErrorText,
        sceneProbabilityText = sceneProbText,
        acceptanceText = acceptanceText,
        ruleConditionText = ruleCond,
        copySourceText = "${explanationSource.labelZh}（仅整理表达，不参与判定）",
    )
}

/**
 * M19 / A5 reusable fixed-bottom evidence bar for event cards.
 *
 * Displays basis (Camera / IMU / GPS / Demo / Replay), confidence breakdown, and model/rule version,
 * with TalkBack semantics and expandable per-channel details.
 */
@Composable
fun EventEvidenceBar(
    event: DrivingEvent,
    tripSource: TripSource,
    prompt: PromptRecord?,
    modifier: Modifier = Modifier,
    explanationSource: AiGenerationSource = AiGenerationSource.LOCAL_TEMPLATE,
    onOpenAiCapabilities: (() -> Unit)? = null,
) {
    val palette = LocalYujianPalette.current
    val info = remember(event, tripSource, prompt, explanationSource) {
        buildEventEvidenceDisplay(event, tripSource, prompt, explanationSource)
    }
    var expanded by remember(event.id) { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(palette.surfaceElevated)
            .clickable { expanded = !expanded }
            .padding(14.dp)
            .semantics(mergeDescendants = true) {
                contentDescription =
                    "AI 判定依据：${info.basisSummary}，${info.confidenceSummary}，版本 ${info.versionSummary}。" +
                    if (expanded) "已展开明细，双击收起。" else "双击展开详细依据。"
            },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Icon(
                    imageVector = Icons.Rounded.VerifiedUser,
                    contentDescription = null,
                    tint = palette.accent,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "判定依据与模型版本",
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.textPrimary,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = if (expanded) "收起依据" else "展开依据",
                tint = palette.textSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "依据：${info.basisSummary}",
            style = MaterialTheme.typography.bodySmall,
            color = palette.textPrimary,
        )
        Text(
            text = "${info.confidenceSummary} · 版本：${info.versionSummary}",
            style = MaterialTheme.typography.labelSmall,
            color = palette.textSecondary,
        )

        AnimatedVisibility(visible = expanded) {
            Column(Modifier.padding(top = 10.dp)) {
                HorizontalDivider(color = palette.hairline)
                Spacer(Modifier.height(8.dp))
                EvidenceDetailLine("数据来源", info.sourceLabel)
                EvidenceDetailLine("目标框 / 视觉得分", info.detectorScoreText)
                EvidenceDetailLine("距离与估距误差", info.rangeErrorText)
                EvidenceDetailLine("场景推断", info.sceneProbabilityText)
                EvidenceDetailLine("时机与接受度决策", info.acceptanceText)
                EvidenceDetailLine("命中规则条件", info.ruleConditionText)
                EvidenceDetailLine("解释文案来源", info.copySourceText)
                if (onOpenAiCapabilities != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "查看完整 AI 能力与隐私边界说明 →",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.accent,
                        modifier = Modifier
                            .clickable(onClick = onOpenAiCapabilities)
                            .padding(vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun EvidenceDetailLine(label: String, value: String) {
    val palette = LocalYujianPalette.current
    Column(Modifier.padding(bottom = 6.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = palette.textTertiary,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = palette.textPrimary,
        )
    }
}
