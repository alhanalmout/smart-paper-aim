package com.example.ui.solution.renderers

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.solution.ChartType
import com.example.ui.solution.MathExpressionParser
import com.example.ui.solution.SolutionBlock
import com.example.ui.theme.MonoFontFamily

@Composable
fun TableBlockView(
    block: SolutionBlock.Table,
    onCopyTable: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val fontFamily = block.direction.textFontFamily()
    val exportText = remember(block.headers, block.rows) {
        buildString {
            if (block.headers.isNotEmpty()) appendLine(block.headers.joinToString("\t"))
            block.rows.forEach { row -> appendLine(row.joinToString("\t")) }
        }.trimEnd()
    }
    val columnCount = remember(block.headers, block.rows) {
        maxOf(block.headers.size, block.rows.maxOfOrNull { it.size } ?: 0).coerceAtLeast(1)
    }
    val columnWidth = 104.dp

    CompositionLocalProvider(LocalLayoutDirection provides block.direction.toLayoutDirection()) {
        Surface(
            color = colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(14.dp),
            modifier = modifier
                .fillMaxWidth()
                .border(1.dp, colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                .testTag("solution_block_table")
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = block.title.ifBlank { "TABLE" },
                        style = MaterialTheme.typography.labelLarge.copy(fontFamily = fontFamily),
                        color = colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = { onCopyTable(exportText) },
                        modifier = Modifier.testTag("copy_table_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "Copy table",
                            tint = colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .testTag("table_scroll_container")
                ) {
                    Column {
                        if (block.headers.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .background(colorScheme.primaryContainer.copy(alpha = 0.55f))
                                    .padding(vertical = 8.dp, horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                for (c in 0 until columnCount) {
                                    val headerText = block.headers.getOrElse(c) { "" }
                                    val headerHasMath = remember(headerText) {
                                        MathExpressionParser.containsPotentialMath(
                                            MathExpressionParser.segmentTextWithMath(headerText)
                                        )
                                    }
                                    if (headerHasMath) {
                                        SafeMathText(
                                            text = headerText,
                                            style = MaterialTheme.typography.labelLarge.copy(
                                                fontFamily = fontFamily,
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                            color = colorScheme.onPrimaryContainer,
                                            direction = block.direction,
                                            enableMarkdown = false,
                                            modifier = Modifier
                                                .width(columnWidth)
                                                .padding(horizontal = 6.dp),
                                        )
                                    } else {
                                        Text(
                                            text = headerText,
                                            style = MaterialTheme.typography.labelLarge.copy(
                                                fontFamily = fontFamily,
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                            color = colorScheme.onPrimaryContainer,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier
                                                .width(columnWidth)
                                                .padding(horizontal = 6.dp),
                                        )
                                    }
                                }
                            }
                            HorizontalDivider(color = colorScheme.outlineVariant)
                        }
                        block.rows.forEachIndexed { rIndex, row ->
                            val rowBg = if (rIndex % 2 == 1) {
                                colorScheme.surfaceVariant.copy(alpha = 0.35f)
                            } else {
                                Color.Transparent
                            }
                            Row(
                                modifier = Modifier
                                    .background(rowBg)
                                    .padding(vertical = 8.dp, horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                for (c in 0 until columnCount) {
                                    val cellText = row.getOrElse(c) { "" }
                                    val cellHasMath = remember(cellText) {
                                        MathExpressionParser.containsPotentialMath(
                                            MathExpressionParser.segmentTextWithMath(cellText)
                                        )
                                    }
                                    if (cellHasMath) {
                                        SafeMathText(
                                            text = cellText,
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontFamily = fontFamily,
                                                fontSize = 13.sp,
                                            ),
                                            color = colorScheme.onSurface,
                                            direction = block.direction,
                                            enableMarkdown = false,
                                            modifier = Modifier
                                                .width(columnWidth)
                                                .padding(horizontal = 6.dp),
                                        )
                                    } else {
                                        Text(
                                            text = cellText,
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontFamily = fontFamily,
                                                fontSize = 13.sp,
                                            ),
                                            color = colorScheme.onSurface,
                                            modifier = Modifier
                                                .width(columnWidth)
                                                .padding(horizontal = 6.dp),
                                        )
                                    }
                                }
                            }
                            if (rIndex < block.rows.lastIndex) {
                                HorizontalDivider(color = colorScheme.outlineVariant.copy(alpha = 0.6f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun GanttBlockView(
    block: SolutionBlock.Gantt,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = remember(colorScheme) {
        listOf(
            colorScheme.primary,
            colorScheme.secondary,
            colorScheme.tertiary,
            colorScheme.primaryContainer,
            colorScheme.secondaryContainer,
        )
    }
    val minStart = remember(block.segments) { block.segments.minOfOrNull { it.start } ?: 0.0 }
    val maxEnd = remember(block.segments) { block.segments.maxOfOrNull { it.end } ?: 1.0 }
    val span = (maxEnd - minStart).coerceAtLeast(0.001)
    val chartWidthDp = remember(block.segments.size) {
        maxOf(320, block.segments.size * 84).dp
    }
    val unitSuffix = if (block.unit.isNotBlank()) " ${block.unit}" else ""
    val accessibilitySummary = remember(block.segments, block.unit) {
        "Gantt chart: " + block.segments.joinToString(", ") {
            "${it.label} ${formatAxisNumber(it.start)}-${formatAxisNumber(it.end)}$unitSuffix"
        }
    }

    // Timelines and Gantt charts are always rendered LTR.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Surface(
            color = colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(14.dp),
            modifier = modifier
                .fillMaxWidth()
                .border(1.dp, colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                .semantics { contentDescription = accessibilitySummary }
                .testTag("solution_block_gantt")
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = block.title.ifBlank { "GANTT CHART" },
                    style = MaterialTheme.typography.labelLarge,
                    color = colorScheme.onSurface,
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .testTag("gantt_scroll_container")
                ) {
                    Column(modifier = Modifier.width(chartWidthDp)) {
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp)
                        ) {
                            val totalW = size.width
                            val barH = size.height - 6.dp.toPx()
                            block.segments.forEachIndexed { idx, seg ->
                                val startFrac = ((seg.start - minStart) / span).toFloat().coerceIn(0f, 1f)
                                val endFrac = ((seg.end - minStart) / span).toFloat().coerceIn(0f, 1f)
                                val x = startFrac * totalW
                                val w = ((endFrac - startFrac) * totalW).coerceAtLeast(4f)
                                val barColor = palette[idx % palette.size]
                                drawRoundRect(
                                    color = barColor,
                                    topLeft = Offset(x, 3.dp.toPx()),
                                    size = Size((w - 2f).coerceAtLeast(2f), barH),
                                    cornerRadius = CornerRadius(8f, 8f),
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "${formatAxisNumber(minStart)}$unitSuffix",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                color = colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "${formatAxisNumber(maxEnd)}$unitSuffix",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                color = colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            block.segments.forEachIndexed { idx, seg ->
                                val chipColor = palette[idx % palette.size]
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(colorScheme.surfaceVariant.copy(alpha = 0.65f))
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(chipColor)
                                    )
                                    Text(
                                        text = "${seg.label} (${formatAxisNumber(seg.start)}–${formatAxisNumber(seg.end)})",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                        color = colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ChartBlockView(
    block: SolutionBlock.Chart,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val primaryColor = colorScheme.primary
    val accentColor = colorScheme.secondary
    val gridColor = colorScheme.outlineVariant
    val maxVal = remember(block.points) {
        block.points.maxOfOrNull { it.value }?.takeIf { it > 0.0 } ?: 1.0
    }
    val chartWidthDp = remember(block.points.size) {
        maxOf(280, block.points.size * 68).dp
    }
    val unitSuffix = if (block.unit.isNotBlank()) " ${block.unit}" else ""

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Surface(
            color = colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(14.dp),
            modifier = modifier
                .fillMaxWidth()
                .border(1.dp, colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                .testTag("solution_block_chart")
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = block.title.ifBlank { "CHART" },
                        style = MaterialTheme.typography.labelLarge,
                        color = colorScheme.onSurface,
                    )
                    Text(
                        text = if (block.unit.isNotBlank()) block.unit else block.chartType.key.uppercase(),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                        color = colorScheme.onSurfaceVariant,
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .testTag("chart_scroll_container")
                ) {
                    Column(modifier = Modifier.width(chartWidthDp)) {
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(130.dp)
                        ) {
                            val padTop = 10.dp.toPx()
                            val padBottom = 6.dp.toPx()
                            val usableH = (size.height - padTop - padBottom).coerceAtLeast(1f)
                            val count = block.points.size.coerceAtLeast(1)
                            val slotW = size.width / count

                            // Horizontal baseline & mid gridline
                            drawLine(
                                color = gridColor,
                                start = Offset(0f, size.height - padBottom),
                                end = Offset(size.width, size.height - padBottom),
                                strokeWidth = 2f,
                            )
                            drawLine(
                                color = gridColor.copy(alpha = 0.5f),
                                start = Offset(0f, padTop + usableH / 2f),
                                end = Offset(size.width, padTop + usableH / 2f),
                                strokeWidth = 1f,
                            )

                            if (block.chartType == ChartType.BAR) {
                                val barW = (slotW * 0.55f).coerceAtLeast(8f)
                                block.points.forEachIndexed { idx, pt ->
                                    val ratio = (pt.value / maxVal).toFloat().coerceIn(0f, 1f)
                                    val barH = ratio * usableH
                                    val left = idx * slotW + (slotW - barW) / 2f
                                    drawRoundRect(
                                        color = if (idx % 2 == 0) primaryColor else accentColor,
                                        topLeft = Offset(left, size.height - padBottom - barH),
                                        size = Size(barW, barH.coerceAtLeast(2f)),
                                        cornerRadius = CornerRadius(6f, 6f),
                                    )
                                }
                            } else {
                                val path = Path()
                                block.points.forEachIndexed { idx, pt ->
                                    val ratio = (pt.value / maxVal).toFloat().coerceIn(0f, 1f)
                                    val cx = idx * slotW + slotW / 2f
                                    val cy = size.height - padBottom - ratio * usableH
                                    if (idx == 0) path.moveTo(cx, cy) else path.lineTo(cx, cy)
                                    drawCircle(color = accentColor, radius = 6f, center = Offset(cx, cy))
                                }
                                if (block.points.size >= 2) {
                                    drawPath(
                                        path = path,
                                        color = primaryColor,
                                        style = Stroke(width = 4f),
                                    )
                                }
                            }
                        }

                        Row(modifier = Modifier.fillMaxWidth()) {
                            block.points.forEach { pt ->
                                Column(
                                    modifier = Modifier.weight(1f),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        text = "${formatAxisNumber(pt.value)}$unitSuffix",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                        color = colorScheme.onSurface,
                                        maxLines = 1,
                                        textAlign = TextAlign.Center,
                                    )
                                    Text(
                                        text = pt.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatAxisNumber(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()
