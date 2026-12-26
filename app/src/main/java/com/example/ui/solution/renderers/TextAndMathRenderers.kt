package com.example.ui.solution.renderers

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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.WarningAmber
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.solution.BlockDirection
import com.example.ui.solution.CalloutVariant
import com.example.ui.solution.MathExpressionParser
import com.example.ui.solution.SolutionBlock
import com.example.ui.theme.ArabicFontFamily
import com.example.ui.theme.BodyFontFamily
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.containsArabic

private val INLINE_SPAN_REGEX = Regex("(\\*\\*[^*]+\\*\\*|\\*[^*]+\\*|`[^`]+`)")
private val TRUE_FALSE_ITEM_REGEX = Regex(
    "^(.+?)\\s*(?:->|→|←)\\s*\\*{0,2}\\s*(true|false|صح|صحيح|صواب|خطأ|خاطئ)\\s*\\*{0,2}(?:\\s*\\((.*)\\)|\\s*[:—–\\-]\\s*(.*))?\\s*$",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)

private data class ParsedTrueFalseItem(
    val statement: String,
    val badgeLabel: String,
    val isTrue: Boolean,
    val explanation: String,
)

private fun parseTrueFalseListItem(item: String): ParsedTrueFalseItem? {
    val match = TRUE_FALSE_ITEM_REGEX.matchEntire(item.trim()) ?: return null
    val statement = match.groupValues[1].trim()
    val rawVerdict = match.groupValues[2].trim()
    val isTrue = when (rawVerdict.lowercase()) {
        "true", "صح", "صحيح", "صواب" -> true
        "false", "خطأ", "خاطئ" -> false
        else -> return null
    }
    val explanation = (match.groupValues.getOrNull(3).orEmpty().ifBlank {
        match.groupValues.getOrNull(4).orEmpty()
    }).trim()
    return ParsedTrueFalseItem(
        statement = statement,
        badgeLabel = rawVerdict,
        isTrue = isTrue,
        explanation = explanation,
    )
}

internal fun BlockDirection.toLayoutDirection(): LayoutDirection =
    if (this == BlockDirection.RTL) LayoutDirection.Rtl else LayoutDirection.Ltr

internal fun BlockDirection.textFontFamily(): FontFamily =
    if (this == BlockDirection.RTL) ArabicFontFamily else BodyFontFamily

internal fun formatInlineMarkdown(
    raw: String,
    codeBackground: androidx.compose.ui.graphics.Color,
    codeColor: androidx.compose.ui.graphics.Color,
): AnnotatedString = buildAnnotatedString {
    var cursor = 0
    for (match in INLINE_SPAN_REGEX.findAll(raw)) {
        if (match.range.first > cursor) {
            append(raw.substring(cursor, match.range.first))
        }
        val token = match.value
        when {
            token.startsWith("**") && token.endsWith("**") && token.length > 4 -> {
                pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                append(token.substring(2, token.length - 2))
                pop()
            }
            token.startsWith("*") && token.endsWith("*") && token.length > 2 -> {
                pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                append(token.substring(1, token.length - 1))
                pop()
            }
            token.startsWith("`") && token.endsWith("`") && token.length > 2 -> {
                pushStyle(
                    SpanStyle(
                        fontFamily = MonoFontFamily,
                        background = codeBackground,
                        color = codeColor,
                    )
                )
                append(token.substring(1, token.length - 1))
                pop()
            }
            else -> append(token)
        }
        cursor = match.range.last + 1
    }
    if (cursor < raw.length) {
        append(raw.substring(cursor))
    }
}

@Composable
fun HeadingBlockView(
    block: SolutionBlock.Heading,
    modifier: Modifier = Modifier,
) {
    val style = when (block.level) {
        1 -> MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
        2 -> MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
        else -> MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
    }
    CompositionLocalProvider(LocalLayoutDirection provides block.direction.toLayoutDirection()) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .padding(top = if (block.level == 1) 8.dp else 4.dp, bottom = 2.dp)
                .testTag("solution_block_heading")
        ) {
            SafeMathText(
                text = block.text,
                style = style.copy(fontFamily = block.direction.textFontFamily()),
                color = MaterialTheme.colorScheme.onSurface,
                direction = block.direction,
                enableMarkdown = true,
            )
            if (block.level == 1) {
                Spacer(Modifier.height(4.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }
}

@Composable
fun ParagraphBlockView(
    block: SolutionBlock.Paragraph,
    modifier: Modifier = Modifier,
) {
    val codeBg = MaterialTheme.colorScheme.surfaceVariant
    val codeColor = MaterialTheme.colorScheme.primary
    CompositionLocalProvider(LocalLayoutDirection provides block.direction.toLayoutDirection()) {
        SafeMathText(
            text = block.text,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = block.direction.textFontFamily(),
                lineHeight = 22.sp,
            ),
            color = MaterialTheme.colorScheme.onSurface,
            direction = block.direction,
            enableMarkdown = true,
            codeBackground = codeBg,
            codeColor = codeColor,
            selectable = true,
            modifier = modifier
                .fillMaxWidth()
                .testTag("solution_block_paragraph"),
        )
    }
}

@Composable
fun ListBlockView(
    block: SolutionBlock.ListBlock,
    modifier: Modifier = Modifier,
) {
    val codeBg = MaterialTheme.colorScheme.surfaceVariant
    val codeColor = MaterialTheme.colorScheme.primary
    val fontFamily = block.direction.textFontFamily()

    CompositionLocalProvider(LocalLayoutDirection provides block.direction.toLayoutDirection()) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .testTag("solution_block_list"),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (block.title.isNotBlank()) {
                SafeMathText(
                    text = block.title,
                    style = MaterialTheme.typography.labelLarge.copy(fontFamily = fontFamily),
                    color = MaterialTheme.colorScheme.onSurface,
                    direction = block.direction,
                    enableMarkdown = true,
                )
            }
            block.items.forEachIndexed { idx, item ->
                val itemDirection = if (containsArabic(item)) BlockDirection.RTL else BlockDirection.LTR
                val itemFontFamily = itemDirection.textFontFamily()
                val tfParsed = remember(item) { parseTrueFalseListItem(item) }
                CompositionLocalProvider(LocalLayoutDirection provides itemDirection.toLayoutDirection()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        if (block.ordered) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(6.dp),
                            ) {
                                Text(
                                    text = "${idx + 1}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .padding(top = 8.dp)
                                    .size(6.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(MaterialTheme.colorScheme.primary)
                            )
                        }
                        if (tfParsed != null) {
                            val badgeBg = if (tfParsed.isTrue) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.errorContainer
                            }
                            val badgeFg = if (tfParsed.isTrue) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                MaterialTheme.colorScheme.onErrorContainer
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    SafeMathText(
                                        text = tfParsed.statement,
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontFamily = itemFontFamily,
                                            lineHeight = 22.sp,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        direction = itemDirection,
                                        enableMarkdown = true,
                                        codeBackground = codeBg,
                                        codeColor = codeColor,
                                        selectable = true,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Surface(
                                        color = badgeBg,
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.testTag(
                                            if (tfParsed.isTrue) "tf_badge_true_$idx" else "tf_badge_false_$idx"
                                        ),
                                    ) {
                                        Text(
                                            text = tfParsed.badgeLabel,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = if (containsArabic(tfParsed.badgeLabel)) ArabicFontFamily else BodyFontFamily,
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                            color = badgeFg,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        )
                                    }
                                }
                                if (tfParsed.explanation.isNotBlank()) {
                                    SafeMathText(
                                        text = tfParsed.explanation,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = itemFontFamily,
                                            lineHeight = 18.sp,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        direction = itemDirection,
                                        enableMarkdown = true,
                                        codeBackground = codeBg,
                                        codeColor = codeColor,
                                        selectable = true,
                                    )
                                }
                            }
                        } else {
                            SafeMathText(
                                text = item,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontFamily = itemFontFamily,
                                    lineHeight = 22.sp,
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                direction = itemDirection,
                                enableMarkdown = true,
                                codeBackground = codeBg,
                                codeColor = codeColor,
                                selectable = true,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CalloutBlockView(
    block: SolutionBlock.Callout,
    modifier: Modifier = Modifier,
) {
    val (container, content, accent, icon) = when (block.variant) {
        CalloutVariant.TIP -> Quad(
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
            MaterialTheme.colorScheme.onSecondaryContainer,
            MaterialTheme.colorScheme.secondary,
            Icons.Rounded.Lightbulb,
        )
        CalloutVariant.WARNING -> Quad(
            MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.72f),
            MaterialTheme.colorScheme.onTertiaryContainer,
            MaterialTheme.colorScheme.tertiary,
            Icons.Rounded.WarningAmber,
        )
        CalloutVariant.KEY_RESULT -> Quad(
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
            MaterialTheme.colorScheme.onPrimaryContainer,
            MaterialTheme.colorScheme.primary,
            Icons.Rounded.CheckCircle,
        )
        CalloutVariant.INFO -> Quad(
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f),
            MaterialTheme.colorScheme.onSurfaceVariant,
            MaterialTheme.colorScheme.primary,
            Icons.Rounded.Info,
        )
    }

    val codeBg = MaterialTheme.colorScheme.surface.copy(alpha = 0.6f)

    CompositionLocalProvider(LocalLayoutDirection provides block.direction.toLayoutDirection()) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(container)
                .padding(12.dp)
                .drawBehind {
                    val barWidthPx = 4.dp.toPx()
                    val radiusPx = 2.dp.toPx()
                    val x = if (layoutDirection == LayoutDirection.Rtl) size.width - barWidthPx else 0f
                    drawRoundRect(
                        color = accent,
                        topLeft = Offset(x, 0f),
                        size = Size(barWidthPx, size.height),
                        cornerRadius = CornerRadius(radiusPx, radiusPx),
                    )
                }
                .padding(start = 14.dp)
                .testTag("solution_block_callout"),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = icon,
                contentDescription = block.variant.key,
                tint = accent,
                modifier = Modifier.size(18.dp).padding(top = 2.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (block.title.isNotBlank()) {
                    SafeMathText(
                        text = block.title,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontFamily = block.direction.textFontFamily(),
                        ),
                        color = content,
                        direction = block.direction,
                        enableMarkdown = true,
                    )
                }
                SafeMathText(
                    text = block.text,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = block.direction.textFontFamily(),
                        lineHeight = 20.sp,
                    ),
                    color = content,
                    direction = block.direction,
                    enableMarkdown = true,
                    codeBackground = codeBg,
                    codeColor = accent,
                    selectable = true,
                )
            }
        }
    }
}

@Composable
fun FormulaBlockView(
    block: SolutionBlock.Formula,
    onCopyLatex: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme

    // Formulas are always rendered LTR so fractions, roots, integrals, and matrices stay accurate.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Surface(
            color = colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(14.dp),
            modifier = modifier
                .fillMaxWidth()
                .border(1.dp, colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                .semantics { contentDescription = "Formula: ${block.latex}" }
                .testTag("solution_block_formula")
        ) {
            Column(
                modifier = Modifier.padding(start = 12.dp, top = 6.dp, bottom = 12.dp, end = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = block.label.ifBlank { "FORMULA" },
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.onSurfaceVariant,
                    )
                    IconButton(
                        onClick = { onCopyLatex(block.latex) },
                        modifier = Modifier.testTag("copy_formula_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "Copy formula LaTeX",
                            tint = colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                SafeDisplayFormula(
                    latex = block.latex,
                    rawOriginal = block.latex,
                    color = colorScheme.onSurface,
                    fontSize = if (block.displayMode) 17.sp else 15.sp,
                    fallbackStyle = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(end = 8.dp),
                    testTagPrefix = "formula",
                )
            }
        }
    }
}

@Composable
fun SubstitutionBlockView(
    block: SolutionBlock.Substitution,
    onCopyResult: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val isRtl = block.direction == BlockDirection.RTL
    val textFont = block.direction.textFontFamily()

    CompositionLocalProvider(LocalLayoutDirection provides block.direction.toLayoutDirection()) {
        Surface(
            color = colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(14.dp),
            modifier = modifier
                .fillMaxWidth()
                .border(1.dp, colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                .testTag("solution_block_substitution")
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (block.title.isNotBlank()) {
                    SafeMathText(
                        text = block.title,
                        style = MaterialTheme.typography.titleSmall.copy(fontFamily = textFont),
                        color = colorScheme.onSurface,
                        direction = block.direction,
                        enableMarkdown = true,
                    )
                }

                if (block.law.isNotBlank()) {
                    SubstitutionStepRow(
                        stepLabel = if (isRtl) "القانون" else "LAW",
                        value = block.law,
                        accent = colorScheme.primary,
                    )
                }
                if (block.substitution.isNotBlank()) {
                    SubstitutionStepRow(
                        stepLabel = if (isRtl) "التعويض" else "SUBSTITUTION",
                        value = block.substitution,
                        accent = colorScheme.tertiary,
                    )
                }
                if (block.result.isNotBlank()) {
                    val resultWithUnit = if (block.unit.isNotBlank()) {
                        "${block.result} ${block.unit}"
                    } else {
                        block.result
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(colorScheme.secondaryContainer.copy(alpha = 0.72f))
                            .padding(start = 10.dp, top = 4.dp, bottom = 4.dp, end = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = if (isRtl) "الناتج" else "RESULT",
                                style = MaterialTheme.typography.labelSmall,
                                color = colorScheme.onSecondaryContainer.copy(alpha = 0.8f),
                            )
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                SafeMathText(
                                    text = resultWithUnit,
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        fontFamily = MonoFontFamily,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = colorScheme.onSecondaryContainer,
                                    direction = BlockDirection.LTR,
                                    enableMarkdown = false,
                                    selectable = true,
                                )
                            }
                        }
                        IconButton(
                            onClick = { onCopyResult(resultWithUnit) },
                            modifier = Modifier.testTag("copy_substitution_result_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = "Copy calculation result",
                                tint = colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
                if (block.note.isNotBlank()) {
                    SafeMathText(
                        text = block.note,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = textFont),
                        color = colorScheme.onSurfaceVariant,
                        direction = block.direction,
                        enableMarkdown = true,
                    )
                }
            }
        }
    }
}

@Composable
private fun SubstitutionStepRow(
    stepLabel: String,
    value: String,
    accent: androidx.compose.ui.graphics.Color,
) {
    val renderAsWholeFormula = remember(value) {
        MathExpressionParser.shouldRenderWholeStructuredFormula(value)
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = stepLabel,
            style = MaterialTheme.typography.labelSmall,
            color = accent,
        )
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            if (renderAsWholeFormula) {
                SafeDisplayFormula(
                    latex = value,
                    rawOriginal = value,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 15.sp,
                    fallbackStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFontFamily),
                    testTagPrefix = "substitution_formula",
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                ) {
                    SafeMathText(
                        text = value,
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFontFamily),
                        color = MaterialTheme.colorScheme.onSurface,
                        direction = BlockDirection.LTR,
                        enableMarkdown = false,
                        selectable = true,
                    )
                }
            }
        }
    }
}

@Composable
fun FallbackBlockView(
    block: SolutionBlock.FallbackText,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    CompositionLocalProvider(LocalLayoutDirection provides block.direction.toLayoutDirection()) {
        Surface(
            color = colorScheme.surfaceVariant.copy(alpha = 0.55f),
            shape = RoundedCornerShape(12.dp),
            modifier = modifier
                .fillMaxWidth()
                .testTag("solution_block_fallback")
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (block.title.isNotBlank()) {
                    SafeMathText(
                        text = block.title,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontFamily = block.direction.textFontFamily(),
                        ),
                        color = colorScheme.onSurface,
                        direction = block.direction,
                        enableMarkdown = true,
                    )
                }
                SafeMathText(
                    text = block.text,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = block.direction.textFontFamily(),
                        lineHeight = 20.sp,
                    ),
                    color = colorScheme.onSurface,
                    direction = block.direction,
                    enableMarkdown = true,
                    selectable = true,
                )
            }
        }
    }
}

private data class Quad<A, B, C, D>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D,
)
