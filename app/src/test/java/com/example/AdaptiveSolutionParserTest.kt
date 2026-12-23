package com.example

import com.example.ui.solution.AdaptiveSolutionParser
import com.example.ui.solution.BlockDirection
import com.example.ui.solution.CalloutVariant
import com.example.ui.solution.ChartType
import com.example.ui.solution.QuestionDomain
import com.example.ui.solution.SolutionBlock
import com.example.ui.solution.SolutionBlockRegistry
import com.example.ui.solution.SolutionBlockRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AdaptiveSolutionParserTest {

    @Test
    fun parseStructuredJson_supportsHeadingParagraphAndLists() {
        val json = """
            {
              "questionType": "theory",
              "blocks": [
                { "type": "heading", "level": 1, "text": "Operating System Concepts" },
                { "type": "heading", "level": 9, "text": "Clamped Subheading" },
                { "type": "paragraph", "text": "A process is a program in execution." },
                { "type": "list", "ordered": false, "title": "Components", "items": ["Stack", "Heap", "Code"] },
                { "type": "ordered_list", "items": ["Fetch", "Decode", "Execute"] }
              ]
            }
        """.trimIndent()

        val result = AdaptiveSolutionParser.parse(blocksJson = json)
        assertEquals(QuestionDomain.THEORY, result.domain)
        assertFalse(result.usedFallback)
        assertEquals(5, result.blocks.size)

        val h1 = result.blocks[0] as SolutionBlock.Heading
        assertEquals(1, h1.level)
        assertEquals(BlockDirection.LTR, h1.direction)

        val clamped = result.blocks[1] as SolutionBlock.Heading
        assertEquals(3, clamped.level)

        val p = result.blocks[2] as SolutionBlock.Paragraph
        assertEquals("A process is a program in execution.", p.text)

        val bullet = result.blocks[3] as SolutionBlock.ListBlock
        assertFalse(bullet.ordered)
        assertEquals("Components", bullet.title)
        assertEquals(listOf("Stack", "Heap", "Code"), bullet.items)

        val ordered = result.blocks[4] as SolutionBlock.ListBlock
        assertTrue(ordered.ordered)
        assertEquals(listOf("Fetch", "Decode", "Execute"), ordered.items)
    }

    @Test
    fun parseStructuredJson_supportsFormulaWithComplexLatexAlwaysLtr() {
        val json = """
            [
              {
                "type": "formula",
                "label": "النتيجة",
                "latex": "$$\\int_{0}^{1} \\frac{\\sqrt{x^2 + 1}}{x + 1}\\,dx + \\begin{pmatrix} 1 & 2 \\\\ 3 & 4 \\end{pmatrix}$$"
              }
            ]
        """.trimIndent()

        val result = AdaptiveSolutionParser.parse(blocksJson = json, questionType = "mathematics")
        assertEquals(QuestionDomain.MATHEMATICS, result.domain)
        assertFalse(result.usedFallback)
        val formula = result.blocks.single() as SolutionBlock.Formula
        assertEquals(BlockDirection.LTR, formula.direction)
        assertFalse(formula.latex.startsWith("$$"))
        assertTrue(formula.latex.contains("\\int_{0}^{1}"))
        assertTrue(formula.latex.contains("\\frac"))
        assertTrue(formula.latex.contains("\\sqrt"))
        assertTrue(formula.latex.contains("\\begin{pmatrix}"))
        assertEquals("النتيجة", formula.label)
    }

    @Test
    fun parseStructuredJson_supportsSubstitutionForPhysicsAndNetworking() {
        val json = """
            [
              {
                "type": "substitution",
                "title": "Newton's Second Law",
                "law": "F = m * a",
                "substitution": "F = 5 kg * 3 m/s^2",
                "result": "15",
                "unit": "N",
                "note": "Force acts in the direction of acceleration."
              }
            ]
        """.trimIndent()

        val result = AdaptiveSolutionParser.parse(blocksJson = json, questionType = "physics")
        assertEquals(QuestionDomain.PHYSICS, result.domain)
        val sub = result.blocks.single() as SolutionBlock.Substitution
        assertEquals("F = m * a", sub.law)
        assertEquals("F = 5 kg * 3 m/s^2", sub.substitution)
        assertEquals("15", sub.result)
        assertEquals("N", sub.unit)
        assertEquals(BlockDirection.LTR, sub.direction)
    }

    @Test
    fun parseStructuredJson_supportsCodeBlockAndStripsFencesAlwaysLtr() {
        val json = """
            [
              {
                "type": "code",
                "title": "حساب المضروب",
                "language": "kotlin",
                "code": "```kotlin\nfun fact(n: Int): Int = if (n <= 1) 1 else n * fact(n - 1)\n```"
              }
            ]
        """.trimIndent()

        val result = AdaptiveSolutionParser.parse(blocksJson = json, questionType = "programming")
        assertEquals(QuestionDomain.PROGRAMMING, result.domain)
        val code = result.blocks.single() as SolutionBlock.Code
        assertEquals("kotlin", code.language)
        assertEquals(BlockDirection.LTR, code.direction)
        assertFalse(code.code.startsWith("```"))
        assertTrue(code.code.contains("fun fact(n: Int)"))
    }

    @Test
    fun parseStructuredJson_supportsTableObjectsAndNestedArraysWithNormalization() {
        val json = """
            [
              {
                "type": "table",
                "title": "Results",
                "headers": ["Process", "Burst", "Waiting"],
                "rows": [
                  { "cells": ["P1", "5", "0"] },
                  { "cells": ["P2", "3"] }
                ]
              },
              {
                "type": "table",
                "headers": ["المفهوم", "الوصف"],
                "rows": [
                  ["الذاكرة", "تخزين مؤقت للبيانات"]
                ]
              }
            ]
        """.trimIndent()

        val result = AdaptiveSolutionParser.parse(blocksJson = json)
        assertEquals(2, result.blocks.size)

        val numericTable = result.blocks[0] as SolutionBlock.Table
        assertEquals(BlockDirection.LTR, numericTable.direction)
        assertEquals(3, numericTable.rows[1].size)
        assertEquals("", numericTable.rows[1][2])

        val arabicTable = result.blocks[1] as SolutionBlock.Table
        assertEquals(BlockDirection.RTL, arabicTable.direction)
        assertEquals("المفهوم", arabicTable.headers[0])
    }

    @Test
    fun parseStructuredJson_supportsGanttChartAlwaysLtr() {
        val json = """
            {
              "questionType": "cpu_scheduling",
              "blocks": [
                {
                  "type": "gantt",
                  "title": "مخطط جانت",
                  "unit": "ms",
                  "segments": [
                    { "label": "P1", "start": 0, "end": 4, "note": "First" },
                    { "label": "P2", "start": 4, "end": 9 }
                  ]
                }
              ]
            }
        """.trimIndent()

        val result = AdaptiveSolutionParser.parse(blocksJson = json)
        assertEquals(QuestionDomain.CPU_SCHEDULING, result.domain)
        val gantt = result.blocks.single() as SolutionBlock.Gantt
        assertEquals(BlockDirection.LTR, gantt.direction)
        assertEquals("ms", gantt.unit)
        assertEquals(2, gantt.segments.size)
        assertEquals(0.0, gantt.segments[0].start, 0.001)
        assertEquals(9.0, gantt.segments[1].end, 0.001)
    }

    @Test
    fun parseStructuredJson_supportsMcqChartAndCallout() {
        val json = """
            [
              {
                "type": "mcq",
                "question": "Which protocol is connection-oriented?",
                "options": [
                  { "label": "A", "text": "UDP", "isCorrect": false },
                  { "label": "B", "text": "TCP", "isCorrect": true }
                ],
                "explanation": "TCP establishes a three-way handshake."
              },
              {
                "type": "chart",
                "title": "Latency Comparison",
                "chartType": "line",
                "unit": "ms",
                "points": [
                  { "label": "Hop 1", "value": 12.5 },
                  { "label": "Hop 2", "value": 24.0 }
                ]
              },
              {
                "type": "callout",
                "title": "تنبيه مهم",
                "variant": "warning",
                "text": "تحقق من الوحدات قبل التعويض."
              }
            ]
        """.trimIndent()

        val result = AdaptiveSolutionParser.parse(blocksJson = json)
        assertEquals(3, result.blocks.size)

        val mcq = result.blocks[0] as SolutionBlock.Mcq
        assertEquals(2, mcq.options.size)
        assertTrue(mcq.options[1].isCorrect)
        assertEquals("TCP", mcq.options[1].text)

        val chart = result.blocks[1] as SolutionBlock.Chart
        assertEquals(ChartType.LINE, chart.chartType)
        assertEquals(BlockDirection.LTR, chart.direction)
        assertEquals(2, chart.points.size)

        val callout = result.blocks[2] as SolutionBlock.Callout
        assertEquals(CalloutVariant.WARNING, callout.variant)
        assertEquals(BlockDirection.RTL, callout.direction)
    }

    @Test
    fun parseStructuredJson_preservesUnknownBlockTypeAsFallbackWithoutContentLoss() {
        val json = """
            [
              {
                "type": "circuit_diagram_v9",
                "title": "Series Circuit",
                "components": ["R1 = 10Ω", "R2 = 20Ω"],
                "summary": "Total resistance equals 30Ω"
              }
            ]
        """.trimIndent()

        val result = AdaptiveSolutionParser.parse(blocksJson = json)
        val fallback = result.blocks.single() as SolutionBlock.FallbackText
        assertEquals("circuit_diagram_v9", fallback.originalType)
        assertEquals("Series Circuit", fallback.title)
        assertTrue(fallback.text.contains("R1 = 10Ω"))
        assertTrue(fallback.text.contains("R2 = 20Ω"))
        assertTrue(fallback.text.contains("Total resistance equals 30Ω"))
        assertFalse(AdaptiveSolutionParser.isLikelyRawJson(fallback.text))
    }

    @Test
    fun parseStructuredJson_degradesInvalidInvariantsGracefully() {
        val json = """
            [
              {
                "type": "gantt",
                "title": "Broken Gantt",
                "segments": [
                  { "label": "P1", "start": 5, "end": 5 },
                  { "label": "P2", "start": 8, "end": 3 }
                ]
              },
              {
                "type": "chart",
                "title": "Broken Chart",
                "points": [
                  { "label": "Bad", "value": "NaN" }
                ]
              },
              {
                "type": "mcq",
                "question": "Incomplete MCQ",
                "options": [
                  { "label": "A", "text": "Only one option", "isCorrect": true }
                ],
                "explanation": "Missing other options"
              },
              {
                "type": "table",
                "headers": [],
                "rows": []
              }
            ]
        """.trimIndent()

        val result = AdaptiveSolutionParser.parse(blocksJson = json)
        assertTrue(result.blocks.none { it is SolutionBlock.Gantt })
        assertTrue(result.blocks.none { it is SolutionBlock.Chart })
        assertTrue(result.blocks.none { it is SolutionBlock.Mcq })
        assertTrue(result.blocks.none { it is SolutionBlock.Table })
        assertEquals(3, result.blocks.size)
        assertTrue(result.blocks.all { it is SolutionBlock.FallbackText })
        assertTrue(result.warnings.isNotEmpty())
    }

    @Test
    fun parseLegacySteps_detectsMarkdownStructuresWithoutFabricatingGanttOrChart() {
        val steps = listOf(
            "# Solution Overview",
            "Law: v = d / t\nSubstitution: v = 100 / 20\nResult: 5 m/s",
            "$$\n\\frac{d}{dx}(x^2) = 2x\n$$",
            "```python\nprint('hello')\n```",
            "| Name | Time |\n| --- | --- |\n| P1 | 4 |\n| P2 | 6 |",
            "A) 10\nB) 20 ✓\nC) 30",
            "> Remember to verify SI units.",
            "- First point\n- Second point",
            "1. Step one\n2. Step two"
        )

        val result = AdaptiveSolutionParser.parse(
            blocksJson = "",
            steps = steps,
            finalAnswer = "5 m/s"
        )

        assertTrue(result.usedFallback)
        assertTrue(result.blocks.any { it is SolutionBlock.Heading })
        assertTrue(result.blocks.any { it is SolutionBlock.Substitution })
        assertTrue(result.blocks.any { it is SolutionBlock.Formula })
        assertTrue(result.blocks.any { it is SolutionBlock.Code })
        assertTrue(result.blocks.any { it is SolutionBlock.Table })
        assertTrue(result.blocks.any { it is SolutionBlock.Mcq && it.options[1].isCorrect })
        assertTrue(result.blocks.any { it is SolutionBlock.Callout })
        assertTrue(result.blocks.any { it is SolutionBlock.ListBlock && !it.ordered })
        assertTrue(result.blocks.any { it is SolutionBlock.ListBlock && it.ordered })
        assertTrue(result.blocks.none { it is SolutionBlock.Gantt })
        assertTrue(result.blocks.none { it is SolutionBlock.Chart })
    }

    @Test
    fun parseLegacySteps_handlesArabicOnlyFinalAnswerAndArabicMcq() {
        val steps = listOf(
            "أ) الذاكرة الثانوية",
            "ب) الذاكرة العشوائية RAM (صحيح)",
            "ج) القرص الصلب",
            "ملاحظة: الذاكرة العشوائية أسرع بكثير من التخزين الثانوي."
        )

        val result = AdaptiveSolutionParser.parse(blocksJson = "", steps = steps, finalAnswer = "ب) الذاكرة العشوائية RAM")
        val mcq = result.blocks.filterIsInstance<SolutionBlock.Mcq>().single()
        assertEquals(BlockDirection.RTL, mcq.direction)
        assertTrue(mcq.options[1].isCorrect)
        assertEquals("ب", mcq.options[1].label)

        val callout = result.blocks.filterIsInstance<SolutionBlock.Callout>().single()
        assertEquals(BlockDirection.RTL, callout.direction)

        val answerOnly = AdaptiveSolutionParser.parse(blocksJson = "", steps = emptyList(), finalAnswer = "x = 42")
        val keyResult = answerOnly.blocks.single() as SolutionBlock.Callout
        assertEquals(CalloutVariant.KEY_RESULT, keyResult.variant)
        assertEquals("x = 42", keyResult.text)
    }

    @Test
    fun parseCorruptedJson_fallsBackToStepsWithoutCrashOrRawJsonLeak() {
        val corrupted = """[{"type":"paragraph","text":"partial"""
        val steps = listOf("Apply the quadratic formula.", "x = 2 or x = -3")

        val result = AdaptiveSolutionParser.parse(
            blocksJson = corrupted,
            steps = steps,
            finalAnswer = "x = 2, -3"
        )

        assertTrue(result.usedFallback)
        assertEquals("invalid_blocks_json_fallback_to_steps", result.fallbackReason)
        assertEquals(2, result.blocks.size)
        val combined = AdaptiveSolutionParser.toReadableText(result.blocks)
        assertFalse(AdaptiveSolutionParser.isLikelyRawJson(combined))
        assertTrue(combined.contains("Apply the quadratic formula."))
        assertTrue(combined.contains("x = 2 or x = -3"))
    }

    @Test
    fun parseTruncatedJsonWithoutSteps_salvagesCompleteBlocksAndDropsBrokenTail() {
        val truncated = """
            [
              {"type":"heading","level":2,"text":"Step 1"},
              {"type":"formula","latex":"E = mc^2"},
              {"type":"paragraph","text":"Truncated tail
        """.trimIndent()

        val result = AdaptiveSolutionParser.parse(blocksJson = truncated)
        assertTrue(result.usedFallback)
        assertEquals("recovered_partial_blocks_json", result.fallbackReason)
        assertEquals(2, result.blocks.size)
        assertTrue(result.blocks[0] is SolutionBlock.Heading)
        assertTrue(result.blocks[1] is SolutionBlock.Formula)
    }

    @Test
    fun parseCompletelyBrokenJsonWithoutSteps_extractsReadableTextWithoutRawJson() {
        val broken = """{"type":"paragraph","text":"Important answer text","broken":"""
        val result = AdaptiveSolutionParser.parse(blocksJson = broken)
        assertTrue(result.usedFallback)
        assertTrue(result.blocks.isNotEmpty())
        val readable = AdaptiveSolutionParser.toReadableText(result.blocks)
        assertTrue(readable.contains("Important answer text"))
        assertFalse(readable.contains("{\"type\""))
    }

    @Test
    fun detectDirection_handlesMixedArabicAndEnglishAccurately() {
        assertEquals(
            BlockDirection.RTL,
            AdaptiveSolutionParser.detectDirection("نحسب قيمة Turnaround Time باستخدام الصيغة التالية")
        )
        assertEquals(
            BlockDirection.LTR,
            AdaptiveSolutionParser.detectDirection("Compute the derivative of f(x) = x^2 + 3x")
        )
        assertEquals(
            BlockDirection.LTR,
            AdaptiveSolutionParser.detectDirection("النص العربي مع إجبار الاتجاه", forceLtr = true)
        )
    }

    @Test
    fun readableConversionAndFormatQuestionAsText_preserveAllContentWithoutRawJson() {
        val json = """
            [
              { "type": "heading", "level": 2, "text": "Scheduling Summary" },
              { "type": "gantt", "unit": "ms", "segments": [{ "label": "P1", "start": 0, "end": 5 }] },
              { "type": "table", "headers": ["P", "TAT"], "rows": [{ "cells": ["P1", "5"] }] },
              { "type": "code", "language": "kotlin", "code": "val tat = 5" }
            ]
        """.trimIndent()

        val parsed = AdaptiveSolutionParser.parse(blocksJson = json)
        val stepsText = AdaptiveSolutionParser.toReadableSteps(parsed.blocks)
        assertEquals(4, stepsText.size)

        val formatted = AdaptiveSolutionParser.formatQuestionAsText(
            number = "Q1",
            questionText = "Find Turnaround Time",
            finalAnswer = "5 ms",
            blocks = parsed.blocks,
            confidenceNote = "Clear scan"
        )
        assertTrue(formatted.contains("Q1: Find Turnaround Time"))
        assertTrue(formatted.contains("Answer: 5 ms"))
        assertTrue(formatted.contains("P1: 0–5 ms"))
        assertTrue(formatted.contains("P | TAT"))
        assertTrue(formatted.contains("val tat = 5"))
        assertTrue(formatted.contains("Note: Clear scan"))
        assertFalse(AdaptiveSolutionParser.isLikelyRawJson(formatted))
    }

    @Test
    fun solutionBlockRegistry_registersTypesAndExposesSafeLookup() {
        val empty = SolutionBlockRegistry.empty()
        assertFalse(empty.hasRenderer(SolutionBlock.TYPE_FORMULA))
        assertTrue(empty.registeredTypes().isEmpty())

        val registry = SolutionBlockRegistry.builder()
            .register(
                SolutionBlock.TYPE_FORMULA,
                SolutionBlockRenderer<SolutionBlock.Formula> { _ -> }
            )
            .register(
                SolutionBlock.TYPE_CODE,
                SolutionBlockRenderer<SolutionBlock.Code> { _ -> }
            )
            .build()

        assertTrue(registry.hasRenderer(SolutionBlock.TYPE_FORMULA))
        assertTrue(registry.hasRenderer(SolutionBlock.TYPE_CODE))
        assertFalse(registry.hasRenderer(SolutionBlock.TYPE_GANTT))
        assertEquals(setOf(SolutionBlock.TYPE_FORMULA, SolutionBlock.TYPE_CODE), registry.registeredTypes())
        assertNotNull(registry)
    }
}
