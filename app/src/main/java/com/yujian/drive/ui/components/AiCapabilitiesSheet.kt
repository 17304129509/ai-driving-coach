package com.yujian.drive.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.yujian.core.data.settings.AppSettings
import com.yujian.drive.ui.theme.LocalYujianPalette

data class AiModuleDisclosure(
    val name: String,
    val runtime: String,
    val ioSummary: String,
    val originAndVersion: String,
    val limitations: String,
)

object AiCapabilitiesCatalog {
    val modules: List<AiModuleDisclosure> = listOf(
        AiModuleDisclosure(
            name = "1. 车辆与车道视觉识别（端侧 LiteRT）",
            runtime = "100% 手机端侧离线推理",
            ioSummary = "输入：后摄画面；输出：前车框得分、同车道跟踪 ID、单目估距误差、左右车道边界与曲率。",
            originAndVersion = "开源架构 + 道路 8 类微调（默认 YOLO11n INT8 v1，可切换 YOLO26n INT8 或 EfficientDet-Lite0 基线）；车道采用 LiteRT UFLD-Lite INT8 + 自研几何算法自动兜底；低负载时启用 HybridCV 物理门控。",
            limitations = "单目估距依赖机高与 FOV 先验，存在距离误差；强逆光、遮挡或权重缺失时自动降级并标未知。",
        ),
        AiModuleDisclosure(
            name = "2. 驾驶场景理解（6 状态 HMM）",
            runtime = "100% 端侧（可选百度定位路型增强）",
            ioSummary = "输入：车速、停车占比、曲率、航向变化与坡度；输出：高速/城市/匝道/路口/拥堵/停车及后验分布。",
            originAndVersion = "自研 6 状态隐马尔可夫模型（scene-hmm-6state-v1）；行车中仅用因果前向滤波，停车后用离线 Viterbi 平滑。",
            limitations = "未开启定位增强时，高架/匝道/路口存在边界混淆，低置信度片段会显式标注不确定。",
        ),
        AiModuleDisclosure(
            name = "3. 提醒时机引擎（安全内核 + 贝叶斯接受度）",
            runtime = "100% 端侧本地更新",
            ioSummary = "输入：当前风险、场景、冷却时间与历史四键反馈；输出：立即/预备/延后/静默与语音/轻震通道。",
            originAndVersion = "自研确定性安全内核 + Beta 后验效用模型；不上传个人偏好。",
            limitations = "默认安静防打扰；反馈「太吵/太早」会降低后续打扰频率，但不改变高风险安全内核。",
        ),
        AiModuleDisclosure(
            name = "4. 驾驶习惯画像与周报统计",
            runtime = "100% 端侧本地 Room 数据库",
            ioSummary = "输入：按驾驶员与来源隔离的历史行程与事件；输出：频次、复发对比、连续未复发计数与自动毕业状态。",
            originAndVersion = "自研统计与可复算规则；真实采集、模拟驾驶与公开回放严格分账。",
            limitations = "有效观测不足 3 段时标明进度，缺失类别标「无法判断」，不以 0 代替缺失。",
        ),
        AiModuleDisclosure(
            name = "5. AI 文案整理（DeepSeek 自建代理，可选）",
            runtime = "默认关闭 · 需手动开启 · 经自建无密钥代理转发",
            ioSummary = "仅发送白名单结构化数字（事件类型、THW/TTC、车速、场景或近 N 天聚合计数，≤20 条脱敏摘要）；严禁上传视频、图片、原始定位、轨迹与姓名。",
            originAndVersion = "上游 DeepSeek（仅负责中文表达，绝不参与事件、风险、达标或时机判定）+ 端侧/服务端双重数字幻觉校验 + 24h 隔离缓存 + 周报 1 次/人/周限额。",
            limitations = "断网、2 秒超时、限流、校验失败或关闭开关时 100% 回退本地模板；关闭周报总结后仅展示数字与图表，不展示旧缓存文字。",
        ),
    )

    val screenTransparencyDirectory: List<Pair<String, String>> = listOf(
        "概览与开始驾驶" to "标明统计取自真实/模拟/导入哪类记录；无行程时说明暂无分析，模拟和导入不显示真机检测中。",
        "记录页" to "状态面板展示 TFLite 模型版本、分析帧率、IMU/GPS 与省电/拒权/断流降级原因，不显示虚构置信度。",
        "行程与事件卡" to "底部固定依据栏核对传感器、目标框得分、估距误差、HMM 场景、时机决策与模型版本。",
        "习惯与训练" to "展示有效样本进度、推荐依据与历史变化；缺可比样本写待复查。",
        "周报" to "标明近 N 天周期、数据范围与总结来源（本地模板 / DeepSeek 代理 / 已关闭）；关闭后仅留数字图表。",
        "我的与设置" to "本页不运行推理；集中管理 AI 总开关、事件解释与周报总结独立授权及完整能力说明。",
    )
}

/**
 * Reusable M19 opt-in AI switches block (can be embedded in SettingsScreen or ProfileScreen).
 */
@Composable
fun AiAuthorizationSection(
    settings: AppSettings,
    onMasterChange: (Boolean) -> Unit,
    onEventExplainChange: (Boolean) -> Unit,
    onWeeklySummaryChange: (Boolean) -> Unit,
    onOpenDetails: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalYujianPalette.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(palette.surface)
            .padding(16.dp),
    ) {
        Text(
            text = "AI 能力与生成授权",
            style = MaterialTheme.typography.titleMedium,
            color = palette.textPrimary,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "视觉检测、场景 HMM、时机与画像全部在手机端离线完成。在线 AI 仅用于整理文字表达，不参与判定，关闭总开关即 100% 离线。",
            style = MaterialTheme.typography.bodySmall,
            color = palette.textSecondary,
        )
        Spacer(Modifier.height(12.dp))

        AiToggleRow(
            title = "启用在线 AI 文案生成（总开关）",
            subtitle = if (settings.aiMasterEnabled) "已开启：仅通过自建代理转发白名单事实数字" else "已关闭：零网络请求，完全离线运行",
            checked = settings.aiMasterEnabled,
            enabled = true,
            onCheckedChange = onMasterChange,
        )
        HorizontalDivider(color = palette.hairline, modifier = Modifier.padding(vertical = 8.dp))
        AiToggleRow(
            title = "事件卡 AI 解释文案",
            subtitle = "将事件事实整理为 80–120 字四段说明；超时 2 秒自动回退本地模板",
            checked = settings.aiMasterEnabled && settings.aiEventExplainEnabled,
            enabled = settings.aiMasterEnabled,
            onCheckedChange = onEventExplainChange,
        )
        HorizontalDivider(color = palette.hairline, modifier = Modifier.padding(vertical = 8.dp))
        AiToggleRow(
            title = "周报 AI 总结文案",
            subtitle = "生成 ≤150 字三段总结（每人每周限 1 次）；关闭后仅显示数字与图表",
            checked = settings.aiMasterEnabled && settings.aiWeeklySummaryEnabled,
            enabled = settings.aiMasterEnabled,
            onCheckedChange = onWeeklySummaryChange,
        )
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onOpenDetails) {
            Text("查看 AI 能力说明、模型版本与数据去向 →", color = palette.accent)
        }
    }
}

@Composable
private fun AiToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = LocalYujianPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = "$title，当前${if (checked) "已开启" else "已关闭"}。$subtitle"
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) palette.textPrimary else palette.textTertiary,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = palette.textSecondary,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

/**
 * Full AI capability & privacy transparency sheet (M19 / A5).
 */
@Composable
fun AiCapabilitiesDetailContent(
    settings: AppSettings,
    onClose: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Text(
            text = "AI 能力与隐私边界说明",
            style = MaterialTheme.typography.headlineSmall,
            color = palette.textPrimary,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "当前在线生成状态：${if (settings.aiMasterEnabled) "已授权（仅白名单事实字段）" else "已关闭（完全离线，本设置页不运行推理）"}",
            style = MaterialTheme.typography.labelMedium,
            color = palette.accent,
        )
        Spacer(Modifier.height(14.dp))

        AiCapabilitiesCatalog.modules.forEach { mod ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.surfaceElevated)
                    .padding(14.dp),
            ) {
                Text(mod.name, style = MaterialTheme.typography.titleSmall, color = palette.textPrimary, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text("运行方式：${mod.runtime}", style = MaterialTheme.typography.labelSmall, color = palette.accent)
                Spacer(Modifier.height(4.dp))
                Text(mod.ioSummary, style = MaterialTheme.typography.bodySmall, color = palette.textPrimary)
                Spacer(Modifier.height(4.dp))
                Text("自研与开源：${mod.originAndVersion}", style = MaterialTheme.typography.bodySmall, color = palette.textSecondary)
                Spacer(Modifier.height(4.dp))
                Text("已知限制：${mod.limitations}", style = MaterialTheme.typography.labelSmall, color = palette.textTertiary)
            }
        }

        Spacer(Modifier.height(6.dp))
        Text(
            text = "各页面 AI 作用说明",
            style = MaterialTheme.typography.titleSmall,
            color = palette.textPrimary,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(8.dp))
        AiCapabilitiesCatalog.screenTransparencyDirectory.forEach { (page, desc) ->
            Column(Modifier.padding(bottom = 8.dp)) {
                Text(page, style = MaterialTheme.typography.labelMedium, color = palette.textPrimary, fontWeight = FontWeight.Medium)
                Text(desc, style = MaterialTheme.typography.bodySmall, color = palette.textSecondary)
            }
        }

        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onClose, modifier = Modifier.align(Alignment.End)) {
            Text("我知道了", color = palette.accent)
        }
        Spacer(Modifier.height(16.dp))
    }
}
