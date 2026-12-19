package com.example.write

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun WriteSettings(
    onBack: () -> Unit,
    bodySize: WriteBodySize,
    onBodySize: (WriteBodySize) -> Unit,
    onModels: () -> Unit,
    onTranslationModels: () -> Unit,
    onBackup: () -> Unit,
    onOpenMenu: (() -> Unit)? = null,
    writingSummary: String? = null,
    translationSummary: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Box(Modifier.fillMaxSize().testTag("settings.screen"), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 600.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 从主页进入时保留侧栏入口，独立设置页仍可直接返回。
            if (onOpenMenu != null) HomeHeading(HomeTab.PERSONAL, onOpenMenu)
            else TextButton(onClick = onBack) { Text("返回") }
            Option(
                title = "AI 配置",
                summary = writingSummary ?: "选择创作模型 · 本机或 API",
                onClick = onModels,
                model = true,
            )
            Option(
                title = "本机翻译模型",
                summary = translationSummary ?: "单独选择用于长按翻译的模型",
                onClick = onTranslationModels,
                model = true,
            )
            BodySizeOption(bodySize, onBodySize)
            Option(
                title = "作品备份与恢复",
                summary = "导入文稿，导出或恢复作品",
                onClick = onBackup,
                model = false,
            )
            Text(
                "作品只保存在这台设备上。卸载前请先导出需要保留的内容。",
                modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                style = type.bodySmall, color = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun BodySizeOption(selected: WriteBodySize, onSelect: (WriteBodySize) -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text("正文字号", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WriteBodySize.entries.forEach { size ->
                    FilterChip(
                        selected = selected == size,
                        onClick = { onSelect(size) },
                        label = { Text(size.label) },
                        modifier = Modifier.testTag("settings.body-size." + size.key),
                    )
                }
            }
        }
    }
}

@Composable
private fun Option(title: String, summary: String, onClick: () -> Unit, model: Boolean) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().semantics { role = Role.Button },
        shape = RoundedCornerShape(18.dp),
        color = colors.surfaceContainer,
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(shape = RoundedCornerShape(12.dp), color = colors.primaryContainer) {
                Canvas(Modifier.padding(10.dp).size(22.dp)) {
                    val u = size.minDimension / 24f
                    val stroke = Stroke(width = 1.8f * u, cap = StrokeCap.Round)
                    val color = colors.onPrimaryContainer
                    fun line(x: Int, y: Int, a: Int, b: Int) = drawLine(
                        color, Offset(x * u, y * u), Offset(a * u, b * u), stroke.width, StrokeCap.Round,
                    )
                    if (model) {
                        drawRoundRect(color, Offset(5*u, 5*u), Size(14*u, 14*u), CornerRadius(3*u), stroke)
                        drawRoundRect(color, Offset(9*u, 9*u), Size(6*u, 6*u), CornerRadius(u), stroke)
                        for (p in listOf(9, 15)) {
                            line(2, p, 5, p)
                            line(19, p, 22, p)
                            line(p, 2, p, 5)
                            line(p, 19, p, 22)
                        }
                    } else {
                        drawRoundRect(color, Offset(4*u, 6*u), Size(16*u, 15*u), CornerRadius(2*u), stroke)
                        drawRoundRect(color, Offset(2*u, 3*u), Size(20*u, 5*u), CornerRadius(2*u), stroke)
                        line(9, 12, 15, 12)
                    }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                Text(summary, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
            Canvas(Modifier.size(14.dp)) {
                drawLine(colors.outline, Offset(size.width * .35f, 0f), Offset(size.width * .78f, center.y), 1.8.dp.toPx(), StrokeCap.Round)
                drawLine(colors.outline, Offset(size.width * .78f, center.y), Offset(size.width * .35f, size.height), 1.8.dp.toPx(), StrokeCap.Round)
            }
        }
    }
}
