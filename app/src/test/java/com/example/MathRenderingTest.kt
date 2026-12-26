package com.example

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import com.example.data.PaperCapture
import com.example.data.PaperStatus
import com.example.data.SolvedQuestion
import com.example.ui.screens.PaperSolutionDetailContent
import com.example.ui.solution.AdaptiveSolutionParser
import com.example.ui.solution.BlockDirection
import com.example.ui.solution.MathExpressionParser
import com.example.ui.solution.MathSegment
import com.example.ui.solution.ParsedSolution
import com.example.ui.solution.SolutionBlock
import com.example.ui.solution.renderers.CodeBlockView
import com.example.ui.solution.renderers.FormulaBlockView
import com.example.ui.solution.renderers.McqBlockView
import com.example.ui.solution.renderers.ParagraphBlockView
import com.example.ui.solution.renderers.SafeDisplayFormula
import com.example.ui.solution.renderers.SafeMathText
import com.example.ui.solution.McqOption
import com.example.ui.theme.SmartPaperTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

/**
 * Phase 3 regression tests for mathematical expression detection, LaTeX validation,
 * safe fallback, RTL/LTR mixing, non-math preservation, and Classic/Intelligent UI parity.
 *
 * Scope honesty: these JVM/Robolectric tests verify parsing, diagnostics validation,
 * Compose tree/semantics behavior, fallback correctness, and reference parity; visual glyph
 * pixel output on physical hardware is not executed here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class MathRenderingTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun buildPaper(questions: List<SolvedQuestion>): PaperCapture = PaperCapture(
        id = "math_paper_1",
        sessionId = "sess_math",
        title = "Physics & Networks Exam",
        subject = "STEM",
        status = PaperStatus.SOLVED.name,
        questions = questions,
        deviceLabel = "Galaxy Tab A7",
        imageHash = "mathhash12345678",
        source = "CAMERA",
    )

    // 1. Valid inline LaTeX
    @Test
    fun scenario01_validInlineLatex_segmentedValidatedAndRenderedInCompose() {
        val input = "Compute \$x^2 + \\frac{1}{2}\$ and also \\(y_1 + y_2\\)."
        val segments = MathExpressionParser.segmentTextWithMath(input)
        val inlineSegments = segments.filterIsInstance<MathSegment.InlineMath>()
        assertEquals(2, inlineSegments.size)
        assertEquals("x^2 + \\frac{1}{2}", inlineSegments[0].latex)
        assertEquals("y_1 + y_2", inlineSegments[1].latex)
        assertTrue(MathExpressionParser.validateForLatexRenderer(inlineSegments[0].latex).isValidForLatexRenderer)
        assertTrue(MathExpressionParser.validateForLatexRenderer(inlineSegments[1].latex).isValidForLatexRenderer)

        composeTestRule.setContent {
            SmartPaperTheme {
                ParagraphBlockView(
                    block = SolutionBlock.Paragraph(text = input, direction = BlockDirection.LTR)
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("solution_block_paragraph").assertIsDisplayed()
    }

    // 2. Valid display LaTeX
    @Test
    fun scenario02_validDisplayLatex_segmentedAndRenderedWithoutFallback() {
        val input = "Result:\n\$\$\\int_{0}^{1} \\frac{\\sqrt{x^2 + 1}}{x + 1}\\,dx\$\$\nAnd \\[a^2 + b^2 = c^2\\]"
        val segments = MathExpressionParser.segmentTextWithMath(input)
        val displaySegments = segments.filterIsInstance<MathSegment.DisplayMath>()
        assertEquals(2, displaySegments.size)
        assertTrue(MathExpressionParser.validateForLatexRenderer(displaySegments[0].latex).isValidForLatexRenderer)
        assertTrue(MathExpressionParser.validateForLatexRenderer(displaySegments[1].latex).isValidForLatexRenderer)

        composeTestRule.setContent {
            SmartPaperTheme {
                Column {
                    SafeDisplayFormula(
                        latex = displaySegments[0].latex,
                        testTagPrefix = "test_display",
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("test_display_latex").assertIsDisplayed()
        assertTrue(composeTestRule.onAllNodesWithTag("test_display_fallback_text").fetchSemanticsNodes().isEmpty())
    }

    // 3. Fractions, superscripts, subscripts, summations, roots, Greek letters
    @Test
    fun scenario03_richMathNotation_fractionsSummationsRootsScriptsGreek_validatedCleanly() {
        val expressions = listOf(
            """\frac{-b \pm \sqrt{b^2 - 4ac}}{2a}""",
            """T = \sum_{i=1}^{n} RTT_i + 2 \cdot RTT_0""",
            """\alpha + \beta = \gamma \cdot \Omega""",
            """\sqrt[3]{x^{n+1} + y_{k-1}}""",
        )
        expressions.forEach { expr ->
            val validation = MathExpressionParser.validateForLatexRenderer(expr)
            assertTrue("Expected valid LaTeX for '$expr', rejected: ${validation.rejectionReason}", validation.isValidForLatexRenderer)
        }

        composeTestRule.setContent {
            SmartPaperTheme {
                Column {
                    expressions.forEachIndexed { idx, expr ->
                        FormulaBlockView(
                            block = SolutionBlock.Formula(latex = expr, label = "Expr $idx"),
                            modifier = Modifier.testTag("formula_card_$idx"),
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        assertEquals(4, composeTestRule.onAllNodesWithTag("formula_latex").fetchSemanticsNodes().size)
        assertTrue(composeTestRule.onAllNodesWithTag("formula_fallback_text").fetchSemanticsNodes().isEmpty())
    }

    // 4. Scientific notation and units
    @Test
    fun scenario04_scientificNotationAndPhysicalUnits_renderedCleanly() {
        val rawSpeed = "Speed is 2.4 * 10^8 m/s and wavelength is 5.0 × 10^-7 m with a = 9.8 m/s^2"
        val segments = MathExpressionParser.segmentTextWithMath(rawSpeed)
        val inline = segments.filterIsInstance<MathSegment.InlineMath>()
        assertEquals(3, inline.size)
        assertEquals("2.4 \\times 10^{8}", inline[0].latex)
        assertEquals("2.4 * 10^8", inline[0].rawOriginal)
        assertEquals("5.0 \\times 10^{-7}", inline[1].latex)
        assertEquals("\\mathrm{m/s}^{2}", inline[2].latex)
        inline.forEach {
            assertTrue(MathExpressionParser.validateForLatexRenderer(it.latex).isValidForLatexRenderer)
        }

        composeTestRule.setContent {
            SmartPaperTheme {
                SafeMathText(
                    text = rawSpeed,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("sci_text"),
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("sci_text").assertIsDisplayed()
    }

    // 5. Arabic RTL prose mixed with LTR math expressions
    @Test
    fun scenario05_arabicRtlProseMixedWithLtrMath_isolatesDirectionAndPreservesOrder() {
        val arabicMixed = "الزمن الكلي للإرسال يساوي \$T = \\sum_{i=1}^{n} RTT_i + 2 \\cdot RTT_0\$ ثانية، والسرعة \$2.4 \\times 10^8\\text{ m/s}\$."
        val segments = MathExpressionParser.segmentTextWithMath(arabicMixed)
        assertEquals(5, segments.size)
        assertTrue(segments[0] is MathSegment.PlainText)
        assertTrue(segments[1] is MathSegment.InlineMath)
        assertTrue(segments[2] is MathSegment.PlainText)
        assertTrue(segments[3] is MathSegment.InlineMath)
        assertTrue(segments[4] is MathSegment.PlainText)

        var capturedOuterDir: LayoutDirection? = null
        composeTestRule.setContent {
            SmartPaperTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    capturedOuterDir = LocalLayoutDirection.current
                    Column {
                        ParagraphBlockView(
                            block = SolutionBlock.Paragraph(
                                text = arabicMixed,
                                direction = BlockDirection.RTL,
                            )
                        )
                        FormulaBlockView(
                            block = SolutionBlock.Formula(
                                latex = "T = \\sum_{i=1}^{n} RTT_i + 2 \\cdot RTT_0",
                                label = "الزمن الكلي",
                            )
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        assertEquals(LayoutDirection.Rtl, capturedOuterDir)
        composeTestRule.onNodeWithTag("solution_block_paragraph").assertIsDisplayed()
        composeTestRule.onNodeWithTag("formula_latex").assertIsDisplayed()
    }

    // 6. Malformed LaTeX fallback
    @Test
    fun scenario06_malformedLatex_fallsBackToExactOriginalTextWithoutCrashing() {
        val malformed = """\frac{1}{ + \sqrt{"""
        val validation = MathExpressionParser.validateForLatexRenderer(malformed)
        assertFalse(validation.isValidForLatexRenderer)
        assertEquals(malformed, validation.originalExpression)

        val mismatchedEnv = """\begin{pmatrix} 1 & 2"""
        assertFalse(MathExpressionParser.validateForLatexRenderer(mismatchedEnv).isValidForLatexRenderer)

        val unbalancedLeft = """\left( x + 1"""
        assertFalse(MathExpressionParser.validateForLatexRenderer(unbalancedLeft).isValidForLatexRenderer)

        composeTestRule.setContent {
            SmartPaperTheme {
                FormulaBlockView(
                    block = SolutionBlock.Formula(latex = malformed, label = "Broken")
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("formula_fallback_text").assertIsDisplayed()
        composeTestRule.onNodeWithText(malformed).assertIsDisplayed()
    }

    // 7. Unsupported LaTeX fallback
    @Test
    fun scenario07_unsupportedLatexCommand_detectedAndFallsBackGracefully() {
        val unsupported = """\totallyunknowncommand{x} + \fakeoperator{y}"""
        val validation = MathExpressionParser.validateForLatexRenderer(unsupported)
        assertFalse(
            "Unsupported command must fall back rather than rendering broken/blank",
            validation.isValidForLatexRenderer,
        )
        assertEquals(unsupported, validation.originalExpression)

        composeTestRule.setContent {
            SmartPaperTheme {
                Column {
                    SafeDisplayFormula(latex = unsupported, testTagPrefix = "unsupported")
                    SafeMathText(
                        text = "Result is ${'$'}${'$'}$unsupported${'$'}${'$'} verified.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    SafeMathText(
                        text = "Inline: ${'$'}$unsupported${'$'} end",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("unsupported_fallback_text").assertIsDisplayed()
        composeTestRule.onNodeWithTag("inline_promoted_formula_fallback_text").assertIsDisplayed()
        composeTestRule.onNodeWithText("Inline: ${'$'}$unsupported${'$'} end").assertIsDisplayed()
    }

    // 8. Empty and excessively long expression fallback
    @Test
    fun scenario08_emptyAndExcessivelyLongExpressions_handledSafelyWithFallback() {
        assertFalse(MathExpressionParser.validateForLatexRenderer("").isValidForLatexRenderer)
        assertFalse(MathExpressionParser.validateForLatexRenderer("   \n\t  ").isValidForLatexRenderer)

        val oversized = "\\frac{1}{2} + ".repeat(150) + "x"
        assertTrue(oversized.length > MathExpressionParser.MAX_LATEX_LENGTH)
        val longValidation = MathExpressionParser.validateForLatexRenderer(oversized)
        assertFalse(longValidation.isValidForLatexRenderer)
        assertEquals("exceeds_max_length", longValidation.rejectionReason)
        assertEquals(oversized, longValidation.originalExpression)

        composeTestRule.setContent {
            SmartPaperTheme {
                Column {
                    SafeDisplayFormula(latex = "   ", rawOriginal = "(empty)", testTagPrefix = "empty_f")
                    SafeDisplayFormula(latex = oversized, testTagPrefix = "long_f")
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("empty_f_fallback_text").assertIsDisplayed()
        composeTestRule.onNodeWithTag("long_f_fallback_text").assertIsDisplayed()
    }

    // 9. Ordinary prose untouched
    @Test
    fun scenario09_ordinaryProseAndCurrency_neverConvertedToLatex() {
        val proseSamples = listOf(
            "The packet arrives in 12 ms.",
            "Total cost is \$50 and shipping is \$10 today.",
            "Balance remaining: \$50.",
            "V = I * R",
            "Use path C:\\Users\\student\\notes.txt cleanly.",
            "Average throughput = 25 Mbps across 4 links.",
        )
        proseSamples.forEach { sample ->
            val segments = MathExpressionParser.segmentTextWithMath(sample)
            assertFalse("Prose '$sample' should not detect math segments: $segments", MathExpressionParser.containsPotentialMath(segments))
            assertEquals(sample, segments.joinToString("") { (it as MathSegment.PlainText).text })
        }

        composeTestRule.setContent {
            SmartPaperTheme {
                SafeMathText(
                    text = proseSamples[1],
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(proseSamples[1]).assertIsDisplayed()
    }

    // 10. Programming code, URLs, and identifiers with _, ^, *, / untouched
    @Test
    fun scenario10_codeIdentifiersAndUrls_withUnderscoreCaretStarSlash_remainUntouched() {
        val nonMathSamples = listOf(
            "Check `total_bytes = payload_size * 8 / bandwidth ^ mask` before sending.",
            "See https://example.com/math_docs/a/b^2?var_1=10*2 for details.",
            "Compute bitwise xor using x ^ y and variable packet_count_1.",
            "Ratio a / b * c stays prose when no LaTeX is present.",
        )
        nonMathSamples.forEach { sample ->
            val segments = MathExpressionParser.segmentTextWithMath(sample)
            assertFalse("Non-math '$sample' triggered math detection: $segments", MathExpressionParser.containsPotentialMath(segments))
        }

        val codeSnippet = "fun mask(x_1: Int, y_2: Int) = (x_1 ^ y_2) * 10 / 2 // \$not_latex\$"
        composeTestRule.setContent {
            SmartPaperTheme {
                CodeBlockView(
                    block = SolutionBlock.Code(
                        code = codeSnippet,
                        language = "kotlin",
                        title = "Bitwise Helper",
                    )
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("solution_block_code").assertIsDisplayed()
        composeTestRule.onNodeWithText(codeSnippet).assertIsDisplayed()
    }

    // 11. Original-expression preservation on parse failure & clipboard copy
    @Test
    fun scenario11_originalExpressionPreservedOnParseFailureAndCopy() {
        val broken = """\frac{a}{b + \unknownOp{c}"""
        var copiedSource = ""
        composeTestRule.setContent {
            SmartPaperTheme {
                FormulaBlockView(
                    block = SolutionBlock.Formula(latex = broken, label = "Unparsed Formula"),
                    onCopyLatex = { copiedSource = it },
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("formula_fallback_text").assertTextContains(broken)
        composeTestRule.onNodeWithTag("copy_formula_button").performClick()
        assertEquals(broken, copiedSource)
    }

    // 12 & 13. Classic vs Intelligent UI parity from same ParsedSolution + zero mutation/regeneration on mode switching
    @Test
    fun scenarios12_13_classicAndIntelligentUiParity_andModeSwitchingWithoutRegenOrMutation() {
        val question = SolvedQuestion(
            number = "Q1",
            questionType = "networking",
            questionText = "Find delay when speed is \$2.4 \\times 10^8\\text{ m/s}\$ and RTT sum is \$\\sum_{i=1}^{n} RTT_i\$.",
            finalAnswer = "Total Time = \$\\sum_{i=1}^{n} RTT_i + 2 \\cdot RTT_0\$ at 2.4 * 10^8 m/s",
            steps = listOf(
                "Propagation speed = 2.4 * 10^8 m/s.",
                "Total Time = \$\\sum_{i=1}^{n} RTT_i + 2 \\cdot RTT_0\$.",
            ),
            blocksJson = """
                {
                  "questionType": "networking",
                  "blocks": [
                    {
                      "type": "formula",
                      "label": "Total Time",
                      "latex": "\\text{Total Time} = \\sum_{i=1}^{n} RTT_i + 2 \\cdot RTT_0"
                    },
                    {
                      "type": "substitution",
                      "title": "Propagation Delay",
                      "law": "t = \\frac{d}{v}",
                      "substitution": "t = \\frac{1200}{2.4 \\times 10^8}",
                      "result": "5.0 * 10^-6",
                      "unit": "s"
                    },
                    {
                      "type": "paragraph",
                      "text": "Notice speed is \$2.4 \\times 10^8\\text{ m/s}\$ and fallback stays clean: \$\\invalidcmd{z}\$."
                    }
                  ]
                }
            """.trimIndent(),
            confidenceNote = "Verified with \$c = 2.4 \\times 10^8\$ m/s.",
        )

        val parseCalls = AtomicInteger(0)
        val producedInstances = mutableListOf<ParsedSolution>()
        var latestParsedMap: Map<Int, ParsedSolution> = emptyMap()

        composeTestRule.setContent {
            SmartPaperTheme {
                PaperSolutionDetailContent(
                    paper = buildPaper(listOf(question)),
                    onRetry = {},
                    onCopied = {},
                    questionParser = { q ->
                        parseCalls.incrementAndGet()
                        AdaptiveSolutionParser.parse(
                            blocksJson = q.blocksJson,
                            steps = q.steps,
                            finalAnswer = q.finalAnswer,
                            questionText = q.questionText,
                            questionType = q.questionType,
                        ).also { producedInstances.add(it) }
                    },
                    onParsedSolutionsReady = { latestParsedMap = it },
                )
            }
        }
        composeTestRule.waitForIdle()

        // Classic UI renders first and shares single ParsedSolution
        composeTestRule.onNodeWithTag("classic_question_card_0").assertIsDisplayed()
        assertEquals(1, parseCalls.get())
        val initialParsed = latestParsedMap[0]
        assertNotNull(initialParsed)
        val snapshotBlocks = initialParsed!!.blocks.toList()

        // Switch to Intelligent UI
        composeTestRule.onNodeWithTag("view_mode_toggle_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("intelligent_question_card_0").assertIsDisplayed()
        composeTestRule.onNodeWithTag("solution_block_formula").assertIsDisplayed()
        composeTestRule.onNodeWithTag("formula_latex").assertIsDisplayed()
        composeTestRule.onNodeWithTag("solution_block_substitution").assertIsDisplayed()
        assertEquals(2, composeTestRule.onAllNodesWithTag("substitution_formula_latex").fetchSemanticsNodes().size)
        composeTestRule.onNodeWithTag("solution_block_paragraph").assertIsDisplayed()

        // Same ParsedSolution instance, zero regeneration, zero mutation
        assertEquals(1, parseCalls.get())
        assertSame(initialParsed, latestParsedMap[0])
        assertEquals(snapshotBlocks, latestParsedMap[0]?.blocks)

        // Switch back to Classic UI
        composeTestRule.onNodeWithTag("view_mode_toggle_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("classic_question_card_0").assertIsDisplayed()
        assertEquals(1, parseCalls.get())
        assertSame(initialParsed, latestParsedMap[0])
    }

    // 14. Regression test for user-reported screenshot: numeric/hex literals wrapped in $...$
    // must NOT retain raw '$' signs and must NOT cross-pair across prose like ", Hexadecimal:" or ", and to hexadecimal is".
    @Test
    fun scenario14_radixConversionInlineDollars_renderCleanlyWithoutRawDollarsOrCrossPairProseMangling() {
        val questionText = "Convert the following numbers from the given base to the bases indicated:\n" +
            "(a) decimal \$225.225\$ to binary, octal, and hexadecimal.\n" +
            "(b) binary \$11010111.110\$ to decimal, octal, and hexadecimal.\n" +
            "(c) octal \$623.77\$ to decimal, binary, and hexadecimal.\n" +
            "(d) hexadecimal \$2AC5.D\$ to decimal, octal, and binary."
        val finalAnswer = "(a) Binary: \$11100001.00111\$, Octal: \$341.162\$, Hexadecimal: \$E1.39\$\n" +
            "(b) Decimal: \$215.75\$, Octal: \$327.6\$, Hexadecimal: \$D7.C\$\n" +
            "(c) Decimal: \$403.984375\$, Binary: \$110010011.11111\$, Hexadecimal: \$193.FC\$\n" +
            "(d) Decimal: \$10949.8125\$, Octal: \$25275.4\$, Binary: \$101010110101.1101\$"
        val step2 = "For part (b), binary \$11010111.110\$ to decimal is \$215.75\$, to octal is \$327.6\$, and to hexadecimal is \$D7.C\$."

        val expectedQuestion = questionText.replace("$", "")
        val expectedAnswer = finalAnswer.replace("$", "")
        val expectedStep2 = step2.replace("$", "")

        val qSegs = MathExpressionParser.segmentTextWithMath(questionText)
        assertFalse(MathExpressionParser.containsPotentialMath(qSegs))
        assertEquals(expectedQuestion, qSegs.joinToString("") { (it as MathSegment.PlainText).text })

        val aSegs = MathExpressionParser.segmentTextWithMath(finalAnswer)
        assertFalse(MathExpressionParser.containsPotentialMath(aSegs))
        assertEquals(expectedAnswer, aSegs.joinToString("") { (it as MathSegment.PlainText).text })

        val s2Segs = MathExpressionParser.segmentTextWithMath(step2)
        assertFalse(MathExpressionParser.containsPotentialMath(s2Segs))
        assertEquals(expectedStep2, s2Segs.joinToString("") { (it as MathSegment.PlainText).text })

        // Verify broken unbalanced '$' still does not swallow prose into math mode
        val broken = "Octal: \$341.162, Hexadecimal: \$E1.39\$"
        val brokenSegs = MathExpressionParser.segmentTextWithMath(broken)
        assertFalse(MathExpressionParser.containsPotentialMath(brokenSegs))
        assertEquals("Octal: \$341.162, Hexadecimal: E1.39", brokenSegs.joinToString("") { (it as MathSegment.PlainText).text })

        // Verify algebraic variables and subscripts stay InlineMath
        val algebraSegs = MathExpressionParser.segmentTextWithMath("Convert \$225_{10}\$ and solve for \$a\$ with \$2a\$")
        assertEquals(3, algebraSegs.filterIsInstance<MathSegment.InlineMath>().size)

        // Verify Compose UI actually renders clean unwrapped text (fast path must not echo raw '$')
        composeTestRule.setContent {
            SmartPaperTheme {
                Column {
                    SafeMathText(
                        text = step2,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.testTag("radix_step2"),
                    )
                    SafeMathText(
                        text = finalAnswer,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.testTag("radix_answer"),
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(expectedStep2).assertIsDisplayed()
        composeTestRule.onNodeWithText(expectedAnswer).assertIsDisplayed()
    }

    // 15. Regression test for corrupted LaTeX escapes (\times -> \t+imes or stripped `imes`)
    // and long multi-term equations promoting to horizontally scrollable display formulas.
    @Test
    fun scenario15_corruptedLatexTimesAndLongEquationPromotion_repairedWithoutBreakingProse() {
        val corruptedTabTimes = "\$0.225_{10}\times2 = 0.45(0)\$, \$6\times64 + 2\times8 + 3\times1 + 7\times8^{-1} + 7\times8^{-2} = 384 + 16 + 3 + 0.875 + 0.109375\$."
        val corruptedStrippedImes = "\$0.225_{10}imes2 = 0.45(0)\$, \$6imes64 + 2imes8 = 400\$"
        val corruptedOther = "\$\u000Crac{1}{2} + \text{m/s} + \u0008eta\$"

        val tabSegs = MathExpressionParser.segmentTextWithMath(corruptedTabTimes)
        val tabMath = tabSegs.filterIsInstance<MathSegment.InlineMath>()
        assertEquals(2, tabMath.size)
        assertTrue("Expected \\times in '${tabMath[0].latex}'", tabMath[0].latex.contains("\\times"))
        assertTrue("Expected \\times in '${tabMath[1].latex}'", tabMath[1].latex.contains("\\times"))
        assertFalse(tabMath[1].latex.contains('\t'))

        val strippedSegs = MathExpressionParser.segmentTextWithMath(corruptedStrippedImes)
        val strippedMath = strippedSegs.filterIsInstance<MathSegment.InlineMath>()
        assertEquals(2, strippedMath.size)
        assertTrue(strippedMath[0].latex.contains("\\times"))
        assertTrue(strippedMath[1].latex.contains("\\times"))

        val otherSegs = MathExpressionParser.segmentTextWithMath(corruptedOther)
        val otherMath = otherSegs.filterIsInstance<MathSegment.InlineMath>().single()
        assertTrue(otherMath.latex.contains("\\frac{1}{2}"))
        assertTrue(otherMath.latex.contains("\\text{m/s}"))
        assertTrue(otherMath.latex.contains("\\beta"))

        // Ordinary English words containing "imes" must stay untouched
        val englishProse = "Sometimes primes and crimes appear many times."
        val proseSegs = MathExpressionParser.segmentTextWithMath(englishProse)
        assertFalse(MathExpressionParser.containsPotentialMath(proseSegs))
        assertEquals(englishProse, proseSegs.joinToString("") { (it as MathSegment.PlainText).text })

        // Long multi-term equation must promote to scrollable SafeDisplayFormula (no clipping)
        composeTestRule.setContent {
            SmartPaperTheme {
                SafeMathText(
                    text = "1. (c) Octal 623.77 to Decimal: \$6imes64 + 2imes8 + 3imes1 + 7imes8^{-1} + 7imes8^{-2} = 384 + 16 + 3 + 0.875 + 0.109375\$.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("inline_promoted_formula_scroll_container").assertIsDisplayed()
        composeTestRule.onNodeWithTag("inline_promoted_formula_latex").assertIsDisplayed()
    }
}
