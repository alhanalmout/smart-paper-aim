package com.example.ui.solution.renderers

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForwardIos
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.solution.BlockDirection
import com.example.ui.solution.MathExpressionParser
import com.example.ui.solution.MathSegment
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.containsArabic
import com.hrm.latex.renderer.Latex
import com.hrm.latex.renderer.measure.rememberLatexMeasurer
import com.hrm.latex.renderer.model.LatexConfig
import com.hrm.latex.renderer.model.LatexTheme
import kotlin.math.ceil

private sealed interface RenderedLineChunk {
    data class InlineRun(val parts: List<MathSegment>) : RenderedLineChunk
    data class BlockFormula(
        val latex: String,
        val rawOriginal: String,
        val trailingPunctuation: String = "",
    ) : RenderedLineChunk
}

private val TRAILING_PUNCTUATION_ONLY_REGEX = Regex("""^\s*([.,;:!?]+)\s*$""")

private fun shouldAutoPromoteLongEquation(latex: String): Boolean {
    if (latex.length < 28) return false
    val hasEquals = '=' in latex
    val operatorCount = latex.count { it == '+' || it == '-' || it == '=' } +
        Regex("""\\times|\\cdot""").findAll(latex).count()
    return (hasEquals && operatorCount >= 3) || operatorCount >= 5
}

/**
 * Renders a standalone/display mathematical expression safely via `latex-renderer`,
 * enforcing LTR math layout, horizontal scroll for wide equations, and exact fallback
 * to original readable text when malformed, unsupported, empty, or oversized.
 */
@Composable
fun SafeDisplayFormula(
    latex: String,
    rawOriginal: String = latex,
    color: Color = MaterialTheme.colorScheme.onSurface,
    fontSize: TextUnit = 16.sp,
    fallbackStyle: TextStyle = MaterialTheme.typography.bodyMedium,
    trailingPunctuation: String = "",
    modifier: Modifier = Modifier,
    testTagPrefix: String = "display_formula",
) {
    val validation = remember(latex) { MathExpressionParser.validateForLatexRenderer(latex) }
    val isDarkTheme = isSystemInDarkTheme()
    val scrollState = rememberScrollState()
    val canScrollRight by remember {
        derivedStateOf { scrollState.maxValue > 0 && scrollState.value < scrollState.maxValue - 2 }
    }
    val latexConfig = remember(fontSize, color) {
        LatexConfig(
            fontSize = fontSize,
            theme = LatexTheme.light(
                color = color,
                backgroundColor = Color.Transparent,
            ),
            enableLayoutCache = true,
        )
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            modifier = modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.weight(1f)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(scrollState)
                        .padding(end = if (canScrollRight) 20.dp else 0.dp)
                        .semantics { contentDescription = "Formula: $rawOriginal" }
                        .testTag("${testTagPrefix}_scroll_container"),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (validation.isValidForLatexRenderer) {
                        Latex(
                            latex = validation.normalizedLatex,
                            config = latexConfig,
                            isDarkTheme = isDarkTheme,
                            modifier = Modifier.testTag("${testTagPrefix}_latex"),
                        )
                    } else {
                        SelectionContainer {
                            Text(
                                text = rawOriginal,
                                style = fallbackStyle.copy(fontFamily = MonoFontFamily),
                                color = color,
                                modifier = Modifier.testTag("${testTagPrefix}_fallback_text"),
                            )
                        }
                    }
                }
                if (canScrollRight) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 2.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowForwardIos,
                            contentDescription = "Scroll formula horizontally",
                            tint = color.copy(alpha = 0.45f),
                            modifier = Modifier.size(12.dp),
                        )
                    }
                }
            }
            if (trailingPunctuation.isNotEmpty()) {
                Text(
                    text = trailingPunctuation,
                    style = fallbackStyle,
                    color = color,
                    modifier = Modifier.padding(start = 2.dp),
                )
            }
        }
    }
}

/**
 * Renders mixed prose and mathematical expressions safely across both Classic UI and Intelligent UI.
 *
 * - Fast-paths ordinary prose (and optional inline Markdown) directly to `Text` with zero LaTeX overhead.
 * - Renders inline math (`$...$`, `\(...\)`, safe LaTeX commands, scientific notation) inline via
 *   `InlineTextContent` when compact, and promotes wide or display math (`$$...$$`, `\[...\]`,
 *   `\begin{...}`) to scrollable LTR `SafeDisplayFormula` blocks.
 * - Preserves Arabic RTL prose flow around LTR math islands.
 * - Falls back per-expression to exact original readable text on any parse or measurement failure.
 */
@Composable
fun SafeMathText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    direction: BlockDirection? = null,
    enableMarkdown: Boolean = true,
    detectBareMath: Boolean = true,
    codeBackground: Color = MaterialTheme.colorScheme.surfaceVariant,
    codeColor: Color = MaterialTheme.colorScheme.primary,
    selectable: Boolean = false,
) {
    val resolvedDirection = direction ?: if (containsArabic(text)) {
        BlockDirection.RTL
    } else {
        BlockDirection.LTR
    }
    val segments = remember(text, detectBareMath) {
        MathExpressionParser.segmentTextWithMath(text, detectBareMath = detectBareMath)
    }

    CompositionLocalProvider(LocalLayoutDirection provides resolvedDirection.toLayoutDirection()) {
        if (!MathExpressionParser.containsPotentialMath(segments)) {
            val plainText = remember(segments, text) {
                if (segments.isEmpty()) {
                    text
                } else {
                    segments.joinToString("") { (it as? MathSegment.PlainText)?.text.orEmpty() }
                }
            }
            val formatted = remember(plainText, enableMarkdown, codeBackground, codeColor) {
                if (enableMarkdown) {
                    formatInlineMarkdown(plainText, codeBackground, codeColor)
                } else {
                    null
                }
            }
            val renderPlain: @Composable () -> Unit = {
                if (formatted != null) {
                    Text(
                        text = formatted,
                        style = style,
                        color = color,
                        modifier = modifier,
                    )
                } else {
                    Text(
                        text = plainText,
                        style = style,
                        color = color,
                        modifier = modifier,
                    )
                }
            }
            if (selectable) {
                SelectionContainer { renderPlain() }
            } else {
                renderPlain()
            }
            return@CompositionLocalProvider
        }

        val isDarkTheme = isSystemInDarkTheme()
        val inlineFontSize = if (style.fontSize != TextUnit.Unspecified) style.fontSize else 15.sp
        val displayFontSize = (inlineFontSize.value + 1f).sp
        val inlineConfig = remember(inlineFontSize, color) {
            LatexConfig(
                fontSize = inlineFontSize,
                theme = LatexTheme.light(
                    color = color,
                    backgroundColor = Color.Transparent,
                ),
                enableLayoutCache = true,
            )
        }
        val measurer = rememberLatexMeasurer(inlineConfig)
        val density = LocalDensity.current

        BoxWithConstraints(modifier = modifier) {
            val maxInlineWidthPx = if (constraints.hasBoundedWidth && constraints.maxWidth > 0) {
                constraints.maxWidth * 0.78f
            } else {
                Float.POSITIVE_INFINITY
            }

            val measuredMap = remember(segments, inlineConfig, isDarkTheme, maxInlineWidthPx) {
                buildMap {
                    segments.forEachIndexed { idx, segment ->
                        if (segment is MathSegment.InlineMath) {
                            val validation = MathExpressionParser.validateForLatexRenderer(segment.latex)
                            if (validation.isValidForLatexRenderer) {
                                val dims = runCatching {
                                    measurer.measure(validation.normalizedLatex, inlineConfig, isDarkTheme)
                                }.getOrNull()
                                if (dims != null &&
                                    dims.widthPx.isFinite() &&
                                    dims.heightPx.isFinite() &&
                                    dims.widthPx > 0f &&
                                    dims.heightPx > 0f
                                ) {
                                    put(idx, validation.normalizedLatex to dims)
                                }
                            }
                        }
                    }
                }
            }

            val chunks = remember(segments, measuredMap, maxInlineWidthPx) {
                val out = mutableListOf<RenderedLineChunk>()
                val currentRun = mutableListOf<MathSegment>()

                fun flushRun() {
                    if (currentRun.isNotEmpty()) {
                        out.add(RenderedLineChunk.InlineRun(currentRun.toList()))
                        currentRun.clear()
                    }
                }

                var i = 0
                while (i < segments.size) {
                    val segment = segments[i]
                    when (segment) {
                        is MathSegment.PlainText -> {
                            val punctMatch = TRAILING_PUNCTUATION_ONLY_REGEX.matchEntire(segment.text)
                            val prevBlock = out.lastOrNull() as? RenderedLineChunk.BlockFormula
                            if (punctMatch != null && currentRun.isEmpty() && prevBlock != null && prevBlock.trailingPunctuation.isEmpty()) {
                                out[out.lastIndex] = prevBlock.copy(trailingPunctuation = punctMatch.groupValues[1])
                            } else {
                                currentRun.add(segment)
                            }
                        }
                        is MathSegment.DisplayMath -> {
                            flushRun()
                            out.add(RenderedLineChunk.BlockFormula(segment.latex, segment.rawOriginal))
                        }
                        is MathSegment.InlineMath -> {
                            val measured = measuredMap[i]
                            val safeWidthPx = measured?.second?.widthPx?.let { it * 1.08f + 6f } ?: 0f
                            val isLongEquation = measured != null && shouldAutoPromoteLongEquation(measured.first)
                            if (measured != null && (safeWidthPx > maxInlineWidthPx || isLongEquation)) {
                                flushRun()
                                out.add(RenderedLineChunk.BlockFormula(measured.first, segment.rawOriginal))
                            } else {
                                currentRun.add(segment)
                            }
                        }
                    }
                    i++
                }
                flushRun()
                out
            }

            if (chunks.size == 1 && chunks.first() is RenderedLineChunk.InlineRun) {
                RenderInlineMathRun(
                    parts = (chunks.first() as RenderedLineChunk.InlineRun).parts,
                    style = style,
                    color = color,
                    enableMarkdown = enableMarkdown,
                    codeBackground = codeBackground,
                    codeColor = codeColor,
                    inlineConfig = inlineConfig,
                    isDarkTheme = isDarkTheme,
                    measurer = measurer,
                    density = density,
                    selectable = selectable,
                )
            } else {
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    chunks.forEach { chunk ->
                        when (chunk) {
                            is RenderedLineChunk.InlineRun -> {
                                RenderInlineMathRun(
                                    parts = chunk.parts,
                                    style = style,
                                    color = color,
                                    enableMarkdown = enableMarkdown,
                                    codeBackground = codeBackground,
                                    codeColor = codeColor,
                                    inlineConfig = inlineConfig,
                                    isDarkTheme = isDarkTheme,
                                    measurer = measurer,
                                    density = density,
                                    selectable = selectable,
                                )
                            }
                            is RenderedLineChunk.BlockFormula -> {
                                SafeDisplayFormula(
                                    latex = chunk.latex,
                                    rawOriginal = chunk.rawOriginal,
                                    color = color,
                                    fontSize = displayFontSize,
                                    fallbackStyle = style,
                                    trailingPunctuation = chunk.trailingPunctuation,
                                    modifier = Modifier.padding(vertical = 2.dp),
                                    testTagPrefix = "inline_promoted_formula",
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RenderInlineMathRun(
    parts: List<MathSegment>,
    style: TextStyle,
    color: Color,
    enableMarkdown: Boolean,
    codeBackground: Color,
    codeColor: Color,
    inlineConfig: LatexConfig,
    isDarkTheme: Boolean,
    measurer: com.hrm.latex.renderer.measure.LatexMeasurerState,
    density: androidx.compose.ui.unit.Density,
    selectable: Boolean,
) {
    val inlineContentMap = remember(parts, inlineConfig, isDarkTheme) {
        mutableMapOf<String, InlineTextContent>()
    }

    val annotated = remember(parts, enableMarkdown, codeBackground, codeColor, inlineConfig, isDarkTheme, density) {
        inlineContentMap.clear()
        buildAnnotatedString {
            parts.forEachIndexed { idx, part ->
                when (part) {
                    is MathSegment.PlainText -> {
                        if (enableMarkdown) {
                            append(formatInlineMarkdown(part.text, codeBackground, codeColor))
                        } else {
                            append(part.text)
                        }
                    }
                    is MathSegment.InlineMath -> {
                        val validation = MathExpressionParser.validateForLatexRenderer(part.latex)
                        val dims = if (validation.isValidForLatexRenderer) {
                            runCatching {
                                measurer.measure(validation.normalizedLatex, inlineConfig, isDarkTheme)
                            }.getOrNull()
                        } else {
                            null
                        }

                        if (dims != null &&
                            dims.widthPx.isFinite() &&
                            dims.heightPx.isFinite() &&
                            dims.widthPx > 0f &&
                            dims.heightPx > 0f
                        ) {
                            val id = "math_$idx"
                            val widthSp = with(density) { ceil(dims.widthPx + 6f).toSp() }
                            val heightSp = with(density) { ceil(dims.heightPx + 3f).toSp() }
                            val normalizedLatex = validation.normalizedLatex
                            val rawOriginal = part.rawOriginal
                            inlineContentMap[id] = InlineTextContent(
                                placeholder = Placeholder(
                                    width = widthSp,
                                    height = heightSp,
                                    placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
                                ),
                                children = {
                                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                        Box(
                                            modifier = Modifier.semantics {
                                                contentDescription = rawOriginal
                                            },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Latex(
                                                latex = normalizedLatex,
                                                config = inlineConfig,
                                                isDarkTheme = isDarkTheme,
                                            )
                                        }
                                    }
                                },
                            )
                            appendInlineContent(id = id, alternateText = rawOriginal)
                        } else {
                            // Graceful per-expression fallback: keep original readable text untouched.
                            pushStyle(
                                SpanStyle(
                                    fontFamily = if (part.latex.contains('\\')) MonoFontFamily else style.fontFamily,
                                    fontStyle = FontStyle.Normal,
                                    fontWeight = FontWeight.Normal,
                                )
                            )
                            append(part.rawOriginal)
                            pop()
                        }
                    }
                    is MathSegment.DisplayMath -> append(part.rawOriginal)
                }
            }
        }
    }

    val textComposable: @Composable () -> Unit = {
        Text(
            text = annotated,
            inlineContent = inlineContentMap,
            style = style,
            color = color,
        )
    }

    if (selectable) {
        SelectionContainer { textComposable() }
    } else {
        textComposable()
    }
}
