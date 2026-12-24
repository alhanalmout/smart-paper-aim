package com.example.ui.solution.renderers

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.solution.BlockDirection
import com.example.ui.solution.SolutionBlock
import com.example.ui.theme.MonoFontFamily

private val CODE_TOKEN_REGEX = Regex(
    "(//[^\\n]*|#[^\\n]*|\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|\\b\\d+(?:\\.\\d+)?\\b|\\b(?:fun|val|var|if|else|when|for|while|return|class|data|object|import|package|def|public|private|static|void|int|double|float|boolean|bool|string|String|Int|Double|Boolean|const|let|async|await|try|catch|true|false|null|None|True|False|SELECT|FROM|WHERE|JOIN|INSERT|UPDATE|DELETE)\\b)"
)

internal fun highlightCode(
    code: String,
    keywordColor: Color,
    stringColor: Color,
    commentColor: Color,
    numberColor: Color,
): AnnotatedString = buildAnnotatedString {
    var cursor = 0
    for (match in CODE_TOKEN_REGEX.findAll(code)) {
        if (match.range.first > cursor) {
            append(code.substring(cursor, match.range.first))
        }
        val token = match.value
        val style = when {
            token.startsWith("//") || token.startsWith("#") -> SpanStyle(color = commentColor)
            token.startsWith("\"") || token.startsWith("'") -> SpanStyle(color = stringColor)
            token[0].isDigit() -> SpanStyle(color = numberColor)
            else -> SpanStyle(color = keywordColor, fontWeight = FontWeight.SemiBold)
        }
        pushStyle(style)
        append(token)
        pop()
        cursor = match.range.last + 1
    }
    if (cursor < code.length) {
        append(code.substring(cursor))
    }
}

@Composable
fun CodeBlockView(
    block: SolutionBlock.Code,
    onCopyCode: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val surfaceBg = colorScheme.inverseSurface
    val textColor = colorScheme.inverseOnSurface
    val keywordColor = colorScheme.inversePrimary
    val stringColor = colorScheme.secondaryContainer
    val commentColor = colorScheme.outlineVariant
    val numberColor = colorScheme.tertiaryContainer

    val highlighted = remember(block.code, keywordColor, stringColor, commentColor, numberColor) {
        highlightCode(
            code = block.code,
            keywordColor = keywordColor,
            stringColor = stringColor,
            commentColor = commentColor,
            numberColor = numberColor,
        )
    }

    // Code blocks always render LTR with monospace font.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Surface(
            color = surfaceBg,
            shape = RoundedCornerShape(14.dp),
            modifier = modifier
                .fillMaxWidth()
                .testTag("solution_block_code")
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colorScheme.onSurface.copy(alpha = 0.08f))
                        .padding(start = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            color = keywordColor.copy(alpha = 0.22f),
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                text = block.language.uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                color = keywordColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                        if (block.title.isNotBlank()) {
                            Text(
                                text = block.title,
                                style = MaterialTheme.typography.labelMedium,
                                color = textColor.copy(alpha = 0.85f),
                            )
                        }
                    }
                    IconButton(
                        onClick = { onCopyCode(block.code) },
                        modifier = Modifier.testTag("copy_code_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "Copy code snippet",
                            tint = textColor.copy(alpha = 0.85f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(12.dp)
                        .testTag("code_scroll_container")
                ) {
                    SelectionContainer {
                        Text(
                            text = highlighted,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = MonoFontFamily,
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                            ),
                            color = textColor,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun McqBlockView(
    block: SolutionBlock.Mcq,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val isRtl = block.direction == BlockDirection.RTL
    val textFont = block.direction.textFontFamily()

    CompositionLocalProvider(LocalLayoutDirection provides block.direction.toLayoutDirection()) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .testTag("solution_block_mcq"),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (block.question.isNotBlank()) {
                SafeMathText(
                    text = block.question,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontFamily = textFont,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = colorScheme.onSurface,
                    direction = block.direction,
                    enableMarkdown = true,
                )
            }
            block.options.forEach { option ->
                val bg = if (option.isCorrect) {
                    colorScheme.secondaryContainer.copy(alpha = 0.78f)
                } else {
                    colorScheme.surfaceContainerLow
                }
                val borderColor = if (option.isCorrect) {
                    colorScheme.secondary
                } else {
                    colorScheme.outlineVariant
                }
                val textColor = if (option.isCorrect) {
                    colorScheme.onSecondaryContainer
                } else {
                    colorScheme.onSurface
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(bg)
                        .border(1.dp, borderColor, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .testTag(if (option.isCorrect) "mcq_option_correct" else "mcq_option_${option.label}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        color = if (option.isCorrect) colorScheme.secondary else colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text(
                            text = option.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (option.isCorrect) colorScheme.onSecondary else colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    SafeMathText(
                        text = option.text,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = textFont,
                            fontWeight = if (option.isCorrect) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                        color = textColor,
                        direction = block.direction,
                        enableMarkdown = true,
                        modifier = Modifier.weight(1f),
                    )
                    if (option.isCorrect) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = "Correct option",
                            tint = colorScheme.secondary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            if (block.explanation.isNotBlank()) {
                Surface(
                    color = colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = if (isRtl) "التفسير" else "EXPLANATION",
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant,
                        )
                        SafeMathText(
                            text = block.explanation,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = textFont,
                                lineHeight = 19.sp,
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
    }
}
