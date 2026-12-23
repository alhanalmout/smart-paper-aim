package com.example.ui.solution.renderers

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.example.ui.solution.AdaptiveSolutionParser
import com.example.ui.solution.SolutionBlock
import com.example.ui.solution.SolutionBlockRegistry
import com.example.ui.solution.SolutionBlockRenderer

/**
 * Builds and caches the default [SolutionBlockRegistry] wiring all 12 adaptive block renderers.
 * Any future unregistered block type degrades cleanly to [FallbackBlockView] using readable text.
 */
@Composable
fun rememberDefaultSolutionBlockRegistry(
    onCopyText: (label: String, text: String) -> Unit = { _, _ -> },
): SolutionBlockRegistry = remember(onCopyText) {
    createDefaultSolutionBlockRegistry(onCopyText)
}

fun createDefaultSolutionBlockRegistry(
    onCopyText: (label: String, text: String) -> Unit = { _, _ -> },
): SolutionBlockRegistry = SolutionBlockRegistry.builder()
    .register(
        SolutionBlock.TYPE_HEADING,
        SolutionBlockRenderer<SolutionBlock.Heading> { block ->
            HeadingBlockView(block = block)
        }
    )
    .register(
        SolutionBlock.TYPE_PARAGRAPH,
        SolutionBlockRenderer<SolutionBlock.Paragraph> { block ->
            ParagraphBlockView(block = block)
        }
    )
    .register(
        SolutionBlock.TYPE_LIST,
        SolutionBlockRenderer<SolutionBlock.ListBlock> { block ->
            ListBlockView(block = block)
        }
    )
    .register(
        SolutionBlock.TYPE_CALLOUT,
        SolutionBlockRenderer<SolutionBlock.Callout> { block ->
            CalloutBlockView(block = block)
        }
    )
    .register(
        SolutionBlock.TYPE_FORMULA,
        SolutionBlockRenderer<SolutionBlock.Formula> { block ->
            FormulaBlockView(
                block = block,
                onCopyLatex = { latex -> onCopyText("Formula", latex) }
            )
        }
    )
    .register(
        SolutionBlock.TYPE_SUBSTITUTION,
        SolutionBlockRenderer<SolutionBlock.Substitution> { block ->
            SubstitutionBlockView(
                block = block,
                onCopyResult = { result -> onCopyText("Result", result) }
            )
        }
    )
    .register(
        SolutionBlock.TYPE_CODE,
        SolutionBlockRenderer<SolutionBlock.Code> { block ->
            CodeBlockView(
                block = block,
                onCopyCode = { code -> onCopyText("Code", code) }
            )
        }
    )
    .register(
        SolutionBlock.TYPE_TABLE,
        SolutionBlockRenderer<SolutionBlock.Table> { block ->
            TableBlockView(
                block = block,
                onCopyTable = { tableText -> onCopyText("Table", tableText) }
            )
        }
    )
    .register(
        SolutionBlock.TYPE_GANTT,
        SolutionBlockRenderer<SolutionBlock.Gantt> { block ->
            GanttBlockView(block = block)
        }
    )
    .register(
        SolutionBlock.TYPE_MCQ,
        SolutionBlockRenderer<SolutionBlock.Mcq> { block ->
            McqBlockView(block = block)
        }
    )
    .register(
        SolutionBlock.TYPE_CHART,
        SolutionBlockRenderer<SolutionBlock.Chart> { block ->
            ChartBlockView(block = block)
        }
    )
    .register(
        SolutionBlock.TYPE_FALLBACK,
        SolutionBlockRenderer<SolutionBlock.FallbackText> { block ->
            FallbackBlockView(block = block)
        }
    )
    .setFallback { block ->
        val readable = AdaptiveSolutionParser.toReadableText(listOf(block))
        if (readable.isNotBlank()) {
            FallbackBlockView(
                block = SolutionBlock.FallbackText(
                    text = readable,
                    originalType = block.typeKey,
                    direction = block.direction,
                )
            )
        }
    }
    .build()
