package com.example

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import com.example.ui.solution.BlockDirection
import com.example.ui.solution.CalloutVariant
import com.example.ui.solution.ChartPoint
import com.example.ui.solution.ChartType
import com.example.ui.solution.GanttSegment
import com.example.ui.solution.McqOption
import com.example.ui.solution.SolutionBlock
import com.example.ui.solution.renderers.CodeBlockView
import com.example.ui.solution.renderers.FormulaBlockView
import com.example.ui.solution.renderers.GanttBlockView
import com.example.ui.solution.renderers.McqBlockView
import com.example.ui.solution.renderers.SubstitutionBlockView
import com.example.ui.solution.renderers.TableBlockView
import com.example.ui.solution.renderers.ChartBlockView
import com.example.ui.solution.renderers.createDefaultSolutionBlockRegistry
import com.example.ui.theme.SmartPaperTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class AdaptiveSolutionRenderersTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun defaultRegistry_registersAllTwelveBlockTypes() {
        val registry = createDefaultSolutionBlockRegistry()
        val expectedTypes = setOf(
            SolutionBlock.TYPE_HEADING,
            SolutionBlock.TYPE_PARAGRAPH,
            SolutionBlock.TYPE_LIST,
            SolutionBlock.TYPE_CALLOUT,
            SolutionBlock.TYPE_FORMULA,
            SolutionBlock.TYPE_SUBSTITUTION,
            SolutionBlock.TYPE_CODE,
            SolutionBlock.TYPE_TABLE,
            SolutionBlock.TYPE_GANTT,
            SolutionBlock.TYPE_MCQ,
            SolutionBlock.TYPE_CHART,
            SolutionBlock.TYPE_FALLBACK,
        )
        assertEquals(expectedTypes, registry.registeredTypes())
    }

    @Test
    fun formulaBlockView_rendersComplexLatexAndCopiesSource() {
        val complexLatex = "\\int_{0}^{1} \\frac{\\sqrt{x^2 + 1}}{x + 1}\\,dx + \\begin{pmatrix} 1 & 2 \\\\ 3 & 4 \\end{pmatrix}"
        var copied = ""

        composeTestRule.setContent {
            SmartPaperTheme {
                // Force parent RTL to prove FormulaBlockView still isolates itself to LTR.
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    FormulaBlockView(
                        block = SolutionBlock.Formula(
                            latex = complexLatex,
                            label = "Integral & Matrix",
                        ),
                        onCopyLatex = { copied = it }
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("solution_block_formula").assertIsDisplayed()
        composeTestRule.onNodeWithText("Integral & Matrix").assertIsDisplayed()
        composeTestRule.onNodeWithTag("copy_formula_button").performClick()
        assertEquals(complexLatex, copied)
    }

    @Test
    fun formulaBlockView_degradesSafelyOnEmptyOrUnusualLatex() {
        composeTestRule.setContent {
            SmartPaperTheme {
                FormulaBlockView(
                    block = SolutionBlock.Formula(
                        latex = "\\frac{1}{2} + \\sqrt{9}",
                        label = "Basic Math",
                    )
                )
            }
        }
        composeTestRule.onNodeWithTag("solution_block_formula").assertIsDisplayed()
        composeTestRule.onNodeWithText("Basic Math").assertIsDisplayed()
    }

    @Test
    fun substitutionBlockView_rendersFlowAndCopiesResult() {
        var copied = ""

        composeTestRule.setContent {
            SmartPaperTheme {
                SubstitutionBlockView(
                    block = SolutionBlock.Substitution(
                        title = "Ohm's Law",
                        law = "V = I * R",
                        substitution = "V = 2 * 5",
                        result = "10",
                        unit = "V",
                        note = "Voltage across resistor",
                        direction = BlockDirection.LTR,
                    ),
                    onCopyResult = { copied = it }
                )
            }
        }

        composeTestRule.onNodeWithTag("solution_block_substitution").assertIsDisplayed()
        composeTestRule.onNodeWithText("V = I * R").assertIsDisplayed()
        composeTestRule.onNodeWithText("10 V").assertIsDisplayed()
        composeTestRule.onNodeWithTag("copy_substitution_result_button").performClick()
        assertEquals("10 V", copied)
    }

    @Test
    fun codeBlockView_rendersLanguageAndCopiesCode() {
        var copied = ""
        val snippet = "fun add(a: Int, b: Int) = a + b"

        composeTestRule.setContent {
            SmartPaperTheme {
                CodeBlockView(
                    block = SolutionBlock.Code(
                        code = snippet,
                        language = "kotlin",
                        title = "Sum Helper",
                    ),
                    onCopyCode = { copied = it }
                )
            }
        }

        composeTestRule.onNodeWithTag("solution_block_code").assertIsDisplayed()
        composeTestRule.onNodeWithText("KOTLIN").assertIsDisplayed()
        composeTestRule.onNodeWithText("Sum Helper").assertIsDisplayed()
        composeTestRule.onNodeWithTag("copy_code_button").performClick()
        assertEquals(snippet, copied)
    }

    @Test
    fun mcqBlockView_highlightsCorrectOptionAndRendersArabicExplanation() {
        composeTestRule.setContent {
            SmartPaperTheme {
                McqBlockView(
                    block = SolutionBlock.Mcq(
                        question = "أي بروتوكول يضمن وصول الحزم؟",
                        options = listOf(
                            McqOption("أ", "UDP", isCorrect = false),
                            McqOption("ب", "TCP", isCorrect = true),
                        ),
                        explanation = "لأن TCP يعتمد على المصافحة الثلاثية.",
                        direction = BlockDirection.RTL,
                    )
                )
            }
        }

        composeTestRule.onNodeWithTag("solution_block_mcq").assertIsDisplayed()
        composeTestRule.onNodeWithTag("mcq_option_correct").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Correct option").assertIsDisplayed()
        composeTestRule.onNodeWithText("لأن TCP يعتمد على المصافحة الثلاثية.").assertIsDisplayed()
    }

    @Test
    fun tableBlockView_rendersCellsAndExportsTsv() {
        var copied = ""

        composeTestRule.setContent {
            SmartPaperTheme {
                TableBlockView(
                    block = SolutionBlock.Table(
                        title = "CPU Metrics",
                        headers = listOf("Process", "WT", "TAT"),
                        rows = listOf(
                            listOf("P1", "0", "4"),
                            listOf("P2", "4", "9"),
                        ),
                        direction = BlockDirection.LTR,
                    ),
                    onCopyTable = { copied = it }
                )
            }
        }

        composeTestRule.onNodeWithTag("solution_block_table").assertIsDisplayed()
        composeTestRule.onNodeWithText("Process").assertIsDisplayed()
        composeTestRule.onNodeWithText("P1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("copy_table_button").performClick()
        assertTrue(copied.contains("Process\tWT\tTAT"))
        assertTrue(copied.contains("P2\t4\t9"))
    }

    @Test
    fun ganttBlockView_rendersSegmentsAndTimeBounds() {
        composeTestRule.setContent {
            SmartPaperTheme {
                GanttBlockView(
                    block = SolutionBlock.Gantt(
                        title = "FCFS Gantt",
                        unit = "ms",
                        segments = listOf(
                            GanttSegment("P1", 0.0, 4.0),
                            GanttSegment("P2", 4.0, 9.0),
                        )
                    )
                )
            }
        }

        composeTestRule.onNodeWithTag("solution_block_gantt").assertIsDisplayed()
        composeTestRule.onNodeWithText("FCFS Gantt").assertIsDisplayed()
        composeTestRule.onNodeWithText("0 ms").assertIsDisplayed()
        composeTestRule.onNodeWithText("9 ms").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("P1 (0–4)").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun chartBlockView_rendersBarAndLineCharts() {
        composeTestRule.setContent {
            SmartPaperTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    ChartBlockView(
                        block = SolutionBlock.Chart(
                            title = "Throughput",
                            chartType = ChartType.BAR,
                            unit = "Mbps",
                            points = listOf(ChartPoint("Link A", 10.0), ChartPoint("Link B", 25.0)),
                        )
                    )
                    ChartBlockView(
                        block = SolutionBlock.Chart(
                            title = "Latency",
                            chartType = ChartType.LINE,
                            unit = "ms",
                            points = listOf(ChartPoint("T1", 12.0), ChartPoint("T2", 8.0)),
                        )
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Throughput").assertIsDisplayed()
        composeTestRule.onNodeWithText("Link A").assertIsDisplayed()
        composeTestRule.onNodeWithText("Latency").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("T2").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun registry_dispatchesTextBlocksAndFallbackCleanly() {
        val registry = createDefaultSolutionBlockRegistry()

        composeTestRule.setContent {
            SmartPaperTheme {
                Column {
                    registry.RenderBlock(
                        SolutionBlock.Heading(level = 2, text = "Main Title", direction = BlockDirection.LTR)
                    )
                    registry.RenderBlock(
                        SolutionBlock.Paragraph(text = "Explanation with **bold** text", direction = BlockDirection.LTR)
                    )
                    registry.RenderBlock(
                        SolutionBlock.ListBlock(
                            items = listOf("Alpha", "Beta"),
                            ordered = true,
                            direction = BlockDirection.LTR,
                        )
                    )
                    registry.RenderBlock(
                        SolutionBlock.Callout(
                            title = "Tip",
                            text = "Check units.",
                            variant = CalloutVariant.TIP,
                            direction = BlockDirection.LTR,
                        )
                    )
                    registry.RenderBlock(
                        SolutionBlock.FallbackText(
                            text = "Preserved custom content",
                            originalType = "future_block",
                            direction = BlockDirection.LTR,
                        ),
                        defaultFallback = { Text("unused") }
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Main Title").assertIsDisplayed()
        composeTestRule.onNodeWithText("Explanation with bold text").assertIsDisplayed()
        composeTestRule.onNodeWithText("Alpha").assertIsDisplayed()
        composeTestRule.onNodeWithText("Check units.").assertIsDisplayed()
        composeTestRule.onNodeWithText("Preserved custom content").assertIsDisplayed()
    }

    @Test
    fun trueFalseListBlock_rendersVerdictBadgesAndExplanations() {
        val registry = createDefaultSolutionBlockRegistry()

        composeTestRule.setContent {
            SmartPaperTheme {
                Column {
                    registry.RenderBlock(
                        SolutionBlock.ListBlock(
                            items = listOf(
                                "Statement A → True (Valid reason)",
                                "Statement B -> False (Wrong claim)",
                                "العبارة الثالثة ← صح (تفسير عربي)",
                                "العبارة الرابعة ← خطأ (سبب آخر)",
                            ),
                            ordered = true,
                            direction = BlockDirection.LTR,
                        )
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Statement A").assertIsDisplayed()
        composeTestRule.onNodeWithText("True").assertIsDisplayed()
        composeTestRule.onNodeWithText("Valid reason").assertIsDisplayed()
        composeTestRule.onNodeWithText("Statement B").assertIsDisplayed()
        composeTestRule.onNodeWithText("False").assertIsDisplayed()
        composeTestRule.onNodeWithText("Wrong claim").assertIsDisplayed()
        composeTestRule.onNodeWithText("العبارة الثالثة").assertIsDisplayed()
        composeTestRule.onNodeWithText("صح").assertIsDisplayed()
        composeTestRule.onNodeWithText("تفسير عربي").assertIsDisplayed()
        composeTestRule.onNodeWithText("العبارة الرابعة").assertIsDisplayed()
        composeTestRule.onNodeWithText("خطأ").assertIsDisplayed()
        composeTestRule.onNodeWithText("سبب آخر").assertIsDisplayed()
    }
}
