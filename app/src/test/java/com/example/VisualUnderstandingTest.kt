package com.example

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.ExifInterface
import com.example.ai.GeminiPaperSolver
import com.example.ai.SolverAttemptMode
import com.example.ai.SolverStreamOutcome
import com.example.ai.VisualContentKind
import com.example.ai.VisualUncertaintyLevel
import com.example.ai.VisualUnderstandingValidator
import com.example.ai.VisualValidationStatus
import com.example.camera.PaperImageProcessor
import com.example.camera.VisualInputQualityLevel
import com.example.data.PreferredLanguage
import com.example.data.SolvedQuestion
import com.example.ui.solution.AdaptiveSolutionParser
import com.example.ui.solution.QuestionDomain
import com.example.ui.solution.SolutionBlock
import com.google.firebase.ai.type.FinishReason
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VisualUnderstandingTest {

    private fun testBitmap(): Bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)

    private fun createSyntheticWorksheetBitmap(
        width: Int = 1800,
        height: Int = 2400,
        drawMarginContent: Boolean = false,
        drawCenteredSheetOnDesk: Boolean = false,
        lowContrastBlur: Boolean = false,
    ): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        if (lowContrastBlur) {
            canvas.drawColor(Color.rgb(205, 205, 205))
            return bmp
        }
        if (drawCenteredSheetOnDesk) {
            canvas.drawColor(Color.rgb(35, 35, 40))
            val sheetPaint = Paint().apply { color = Color.rgb(245, 245, 242) }
            val left = width * 0.18f
            val top = height * 0.18f
            val right = width * 0.82f
            val bottom = height * 0.82f
            canvas.drawRect(left, top, right, bottom, sheetPaint)
            val ink = Paint().apply {
                color = Color.BLACK
                strokeWidth = 4f
            }
            for (y in 0 until 8) {
                val lineY = top + (bottom - top) * (0.15f + y * 0.09f)
                canvas.drawLine(left + 40f, lineY, right - 40f, lineY, ink)
            }
        } else {
            canvas.drawColor(Color.WHITE)
            val ink = Paint().apply {
                color = Color.BLACK
                strokeWidth = 3f
            }
            val startY = if (drawMarginContent) 20f else height * 0.12f
            val endY = if (drawMarginContent) height - 20f else height * 0.85f
            for (i in 0 until 12) {
                val y = startY + (endY - startY) * (i / 12f)
                val x0 = if (drawMarginContent) 10f else width * 0.12f
                val x1 = if (drawMarginContent) width - 10f else width * 0.88f
                canvas.drawLine(x0, y, x1, y, ink)
            }
        }
        return bmp
    }

    @Test
    fun adaptiveSchema_visualExtractionIsOptionalAndBackwardCompatible() {
        val solver = GeminiPaperSolver()
        val questionsObj = solver.adaptiveSolutionSchema.properties?.get("questions")?.items
        val required = questionsObj?.required.orEmpty().toSet()

        assertFalse(required.contains("visualExtraction"))
        assertTrue(questionsObj?.properties?.containsKey("visualExtraction") == true)
    }

    // 1. Mathematical question with equations, superscripts, and fractions
    @Test
    fun mathQuestionWithEquationsSuperscriptsAndFractions_preservesFormulaAndOrder() {
        val json = """
            {
              "summaryTitle": "Quadratic and Fractional Equation",
              "subject": "Mathematics",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "Solve (x^2 - 9) / (x - 3) = 5 for x != 3.",
                  "finalAnswer": "x = 2",
                  "steps": ["Factor numerator: (x-3)(x+3)/(x-3) = x+3", "Solve x + 3 = 5 -> x = 2"],
                  "confidenceNote": "",
                  "questionType": "mathematics",
                  "visualExtraction": {
                    "overallUncertainty": "clear",
                    "canProceedWithReliableData": true,
                    "visualElements": [
                      { "readingOrder": 1, "kind": "question_text", "confidence": "clear", "label": "Prompt" },
                      { "readingOrder": 2, "kind": "mathematical_formula", "confidence": "clear", "label": "Equation 1" }
                    ]
                  },
                  "blocks": [
                    { "type": "formula", "label": "Original", "latex": "\\frac{x^2 - 9}{x - 3} = 5" },
                    { "type": "list", "ordered": true, "items": ["Factor x^2 - 9", "Cancel (x - 3) for x != 3", "x + 3 = 5 gives x = 2"] }
                  ]
                }
              ]
            }
        """.trimIndent()

        val outcome = GeminiPaperSolver.parseAndValidateSolutionJson(json, "gemini-4-hydrogen")
        val visual = outcome.visualValidations.single()
        assertEquals(VisualValidationStatus.VERIFIED, visual.status)
        assertEquals(VisualUncertaintyLevel.CLEAR, visual.overallUncertainty)
        assertEquals(listOf(VisualContentKind.QUESTION_TEXT, VisualContentKind.MATHEMATICAL_FORMULA), visual.elements.map { it.kind })

        val q = outcome.result.questions.single()
        val parsed = AdaptiveSolutionParser.parse(q.blocksJson, q.steps, q.finalAnswer, q.questionText, q.questionType)
        assertEquals(QuestionDomain.MATHEMATICS, parsed.domain)
        val formula = parsed.blocks.filterIsInstance<SolutionBlock.Formula>().single()
        assertTrue(formula.latex.contains("\\frac{x^2 - 9}{x - 3}"))
    }

    // 2. Programming question containing both code and natural-language text
    @Test
    fun programmingQuestionWithCodeAndProse_preservesBothElementsWithoutCrossInterference() {
        val json = """
            {
              "summaryTitle": "Java Method Trace",
              "subject": "Programming",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q2",
                  "questionText": "Determine what the printed output of the Java snippet is and explain why.",
                  "finalAnswer": "14",
                  "steps": ["a starts at 4", "b becomes 4 + 10 = 14"],
                  "confidenceNote": "",
                  "questionType": "programming",
                  "visualExtraction": {
                    "overallUncertainty": "clear",
                    "canProceedWithReliableData": true,
                    "visualElements": [
                      { "readingOrder": 1, "kind": "question_text", "confidence": "clear", "label": "Instruction" },
                      { "readingOrder": 2, "kind": "code", "confidence": "clear", "label": "Snippet" }
                    ]
                  },
                  "blocks": [
                    { "type": "paragraph", "text": "Trace the variable assignment sequentially." },
                    { "type": "code", "language": "java", "code": "int a = 4;\nint b = a + 10;\nSystem.out.println(b);" },
                    { "type": "callout", "variant": "key_result", "title": "Expected Output", "text": "14" }
                  ]
                }
              ]
            }
        """.trimIndent()

        val outcome = GeminiPaperSolver.parseAndValidateSolutionJson(json, "gemini-4-hydrogen")
        assertEquals(VisualValidationStatus.VERIFIED, outcome.visualValidations.single().status)
        assertEquals(2, outcome.visualValidations.single().elements.size)
        assertEquals(VisualContentKind.CODE, outcome.visualValidations.single().elements[1].kind)
        val parsed = AdaptiveSolutionParser.parse(outcome.result.questions.single().blocksJson)
        assertTrue(parsed.blocks.any { it is SolutionBlock.Paragraph })
        assertTrue(parsed.blocks.any { it is SolutionBlock.Code })
    }

    // 3. Complete table with multiple rows, columns, and preserved empty cells
    @Test
    fun completeTableWithEmptyAndMergedCellMetadata_preservesEveryRowColumnAndPosition() {
        val json = """
            {
              "summaryTitle": "Experiment Measurements",
              "subject": "Physics",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "Using the table below, compute the mean acceleration.",
                  "finalAnswer": "2.0 m/s^2",
                  "steps": ["Inspect all 3 trials cleanly", "Average values = 2.0 m/s^2"],
                  "confidenceNote": "",
                  "questionType": "physics",
                  "visualExtraction": {
                    "overallUncertainty": "clear",
                    "canProceedWithReliableData": true,
                    "visualElements": [
                      { "readingOrder": 1, "kind": "question_text", "confidence": "clear", "label": "Q1", "referencedElementLabels": ["Table 1"] },
                      { "readingOrder": 2, "kind": "table", "confidence": "clear", "label": "Table 1", "linkedQuestionNumber": "Q1" }
                    ],
                    "tables": [
                      {
                        "title": "Table 1",
                        "linkedQuestionNumber": "Q1",
                        "headers": ["Trial", "Mass (kg)", "Notes", "Accel (m/s^2)"],
                        "rows": [
                          { "cells": ["T1", "2.0", "", "1.9"] },
                          { "cells": ["T2", "2.0", "steady", "2.0"] },
                          { "cells": ["T3", "2.0", "", "2.1"] }
                        ],
                        "mergedCellNotes": ["Header spans Trials 1-3"],
                        "unreadableCellsPresent": false
                      }
                    ]
                  },
                  "blocks": [
                    {
                      "type": "table",
                      "title": "Table 1",
                      "headers": ["Trial", "Mass (kg)", "Notes", "Accel (m/s^2)"],
                      "rows": [
                        { "cells": ["T1", "2.0", "", "1.9"] },
                        { "cells": ["T2", "2.0", "steady", "2.0"] },
                        { "cells": ["T3", "2.0", "", "2.1"] }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val outcome = GeminiPaperSolver.parseAndValidateSolutionJson(json, "gemini-4-hydrogen")
        val visual = outcome.visualValidations.single()
        assertEquals(VisualValidationStatus.VERIFIED, visual.status)
        assertEquals(1, visual.tables.size)
        assertEquals(3, visual.tables.single().rowCount)
        assertEquals(4, visual.tables.single().columnCount)
        assertEquals(2, visual.tables.single().emptyCellCount)

        // Verify empty cell at index 2 stayed in index 2 (did NOT shift "1.9" left!)
        val parsed = AdaptiveSolutionParser.parse(outcome.result.questions.single().blocksJson)
        val table = parsed.blocks.filterIsInstance<SolutionBlock.Table>().single()
        assertEquals(listOf("T1", "2.0", "", "1.9"), table.rows[0])
        assertEquals(listOf("T3", "2.0", "", "2.1"), table.rows[2])
    }

    // 4. Table containing an unreadable cell: preserve [UNREADABLE], reject silent guessing / false completeness, trigger retry
    @Test
    fun tableWithUnreadableCell_rejectsFalseCompletenessAndTriggersBoundedVisualRetry() = runTest {
        val dishonestJson = """
            {
              "summaryTitle": "Lab Table",
              "subject": "Chemistry",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "Read the table values.",
                  "finalAnswer": "Table was completely extracted with no issues.",
                  "steps": ["All cells were clearly read."],
                  "confidenceNote": "",
                  "questionType": "general",
                  "visualExtraction": {
                    "overallUncertainty": "unreadable",
                    "uncertaintyReason": "Ink smudge obscures row 2 column 2.",
                    "canProceedWithReliableData": true,
                    "tables": [
                      {
                        "title": "Sample Data",
                        "headers": ["Sample", "pH"],
                        "rows": [
                          { "cells": ["A", "7.0"] },
                          { "cells": ["B", "[UNREADABLE]"] }
                        ],
                        "unreadableCellsPresent": true
                      }
                    ]
                  },
                  "blocks": [
                    {
                      "type": "table",
                      "title": "Sample Data",
                      "headers": ["Sample", "pH"],
                      "rows": [
                        { "cells": ["A", "7.0"] },
                        { "cells": ["B", "6.8"] }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val honestCorrectedJson = """
            {
              "summaryTitle": "Lab Table",
              "subject": "Chemistry",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "Read the table values.",
                  "finalAnswer": "Sample A has pH 7.0; Sample B pH is [UNREADABLE].",
                  "steps": ["Row 1: Sample A = 7.0", "Row 2: Sample B pH is [UNREADABLE] due to smudge."],
                  "confidenceNote": "Row 2 column 2 is [UNREADABLE] due to ink smudge.",
                  "questionType": "general",
                  "visualExtraction": {
                    "overallUncertainty": "unreadable",
                    "uncertaintyReason": "Ink smudge obscures row 2 column 2.",
                    "canProceedWithReliableData": true,
                    "tables": [
                      {
                        "title": "Sample Data",
                        "headers": ["Sample", "pH"],
                        "rows": [
                          { "cells": ["A", "7.0"] },
                          { "cells": ["B", "[UNREADABLE]"] }
                        ],
                        "unreadableCellsPresent": true
                      }
                    ]
                  },
                  "blocks": [
                    {
                      "type": "table",
                      "title": "Sample Data",
                      "headers": ["Sample", "pH"],
                      "rows": [
                        { "cells": ["A", "7.0"] },
                        { "cells": ["B", "[UNREADABLE]"] }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val attempts = mutableListOf<SolverAttemptMode>()
        val solver = GeminiPaperSolver { mode, _, _ ->
            attempts.add(mode)
            when (mode) {
                SolverAttemptMode.PRIMARY_ADAPTIVE -> SolverStreamOutcome(dishonestJson, FinishReason.STOP, mode.modelName)
                SolverAttemptMode.PRIMARY_VISUAL_CORRECTION -> SolverStreamOutcome(honestCorrectedJson, FinishReason.STOP, mode.modelName)
                else -> error("Unexpected mode: $mode")
            }
        }

        val solved = solver.solvePaperImage(testBitmap(), PreferredLanguage.ENGLISH).getOrThrow()
        assertEquals(
            listOf(SolverAttemptMode.PRIMARY_ADAPTIVE, SolverAttemptMode.PRIMARY_VISUAL_CORRECTION),
            attempts,
        )
        val q = solved.questions.single()
        assertTrue(q.confidenceNote.contains("UNREADABLE", ignoreCase = true))
        val parsed = AdaptiveSolutionParser.parse(q.blocksJson)
        val table = parsed.blocks.filterIsInstance<SolutionBlock.Table>().single()
        assertEquals("[UNREADABLE]", table.rows[1][1])
    }

    // 5. Image containing both a table and a chart
    @Test
    fun imageWithBothTableAndChart_preservesBothStructuredBlocksInReadingOrder() {
        val json = """
            {
              "summaryTitle": "Sales Table and Bar Chart",
              "subject": "General Academic",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "Compare Q1-Q3 revenue from the table and bar chart.",
                  "finalAnswer": "Highest revenue was in Q3 (150).",
                  "steps": ["Extract quarterly table values", "Verify peak in chart at Q3 = 150"],
                  "confidenceNote": "",
                  "questionType": "general",
                  "visualExtraction": {
                    "overallUncertainty": "clear",
                    "visualElements": [
                      { "readingOrder": 1, "kind": "table", "confidence": "clear", "label": "Revenue Table" },
                      { "readingOrder": 2, "kind": "chart", "confidence": "clear", "label": "Revenue Chart" }
                    ],
                    "tables": [
                      {
                        "title": "Revenue Table",
                        "headers": ["Quarter", "Revenue"],
                        "rows": [
                          { "cells": ["Q1", "100"] },
                          { "cells": ["Q2", "120"] },
                          { "cells": ["Q3", "150"] }
                        ]
                      }
                    ]
                  },
                  "blocks": [
                    {
                      "type": "table",
                      "title": "Revenue Table",
                      "headers": ["Quarter", "Revenue"],
                      "rows": [
                        { "cells": ["Q1", "100"] },
                        { "cells": ["Q2", "120"] },
                        { "cells": ["Q3", "150"] }
                      ]
                    },
                    {
                      "type": "chart",
                      "title": "Revenue Chart",
                      "chartType": "bar",
                      "points": [
                        { "label": "Q1", "value": 100.0 },
                        { "label": "Q2", "value": 120.0 },
                        { "label": "Q3", "value": 150.0 }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val outcome = GeminiPaperSolver.parseAndValidateSolutionJson(json, "gemini-4-hydrogen")
        assertEquals(VisualValidationStatus.VERIFIED, outcome.visualValidations.single().status)
        val parsed = AdaptiveSolutionParser.parse(outcome.result.questions.single().blocksJson)
        assertTrue(parsed.blocks.any { it is SolutionBlock.Table })
        assertTrue(parsed.blocks.any { it is SolutionBlock.Chart })
    }

    // 6. Rotated image requiring EXIF orientation correction
    @Test
    fun rotatedImageWithExifOrientation_rotatesUprightAcrossFormats() {
        // Wide landscape raw bitmap (800x400) whose EXIF says ORIENTATION_ROTATE_90 -> upright should be 400x800
        val wideRaw = createSyntheticWorksheetBitmap(width = 800, height = 400)
        val tempFile = File.createTempFile("exif_rot90_", ".jpg")
        try {
            tempFile.outputStream().use { out ->
                wideRaw.compress(Bitmap.CompressFormat.JPEG, 95, out)
            }
            ExifInterface(tempFile.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }

            val decodedFromFile = PaperImageProcessor.decodeFileToScaledBitmap(tempFile.absolutePath)
            assertNotNull(decodedFromFile)
            assertEquals(400, decodedFromFile!!.width)
            assertEquals(800, decodedFromFile.height)

            val bytes = tempFile.readBytes()
            val decodedFromBytes = PaperImageProcessor.decodeBitmapFromBytesWithExif(bytes)
            assertNotNull(decodedFromBytes)
            assertEquals(400, decodedFromBytes!!.width)
            assertEquals(800, decodedFromBytes.height)
        } finally {
            tempFile.delete()
            wideRaw.recycle()
        }
    }

    // 7. Image containing small text & adaptive crop margin safety
    @Test
    fun smallTextHighResImageAndMarginContent_preserves2048ClarityWithoutCroppingEdgeText() {
        val highRes = createSyntheticWorksheetBitmap(width = 2400, height = 3200, drawMarginContent = true)
        val prepared = PaperImageProcessor.prepareImageForUnderstanding(highRes)

        // Scaled cleanly to 2048 max dimension (NOT crushed down to 1440px), keeping small symbols crisp
        assertEquals(2048, prepared.processedHeight)
        assertEquals(1536, prepared.processedWidth)
        // Because text edges extend close to margins, safe adaptive cropping must NOT trim margins
        assertFalse(prepared.wasAdaptivelyCropped)
        assertEquals(1536, prepared.originalWidth)
        assertEquals(2048, prepared.originalHeight)

        // Centered page on dark desk with clean margins preserves originalBitmap reference alongside safe crop
        val onDesk = createSyntheticWorksheetBitmap(width = 1600, height = 1600, drawCenteredSheetOnDesk = true)
        val preparedDesk = PaperImageProcessor.prepareImageForUnderstanding(onDesk)
        assertEquals(1600, preparedDesk.originalWidth)
        assertEquals(1600, preparedDesk.originalHeight)
        assertTrue(preparedDesk.cropRegionInOriginal.left >= 0f && preparedDesk.cropRegionInOriginal.right <= 1f)
    }

    // 8. Handwritten annotations uncertainty handling
    @Test
    fun handwrittenAnnotations_surfacesLowConfidenceWithoutFabrication() {
        val q = SolvedQuestion(
            number = "Q4",
            questionText = "Evaluate f(x) with handwritten margin note 'ignore constant?'.",
            finalAnswer = "Partial evaluation assuming original printed equation; handwritten margin note unclear.",
            steps = listOf("Used printed f(x) = 2x + 3", "Flagged faint handwritten annotation"),
            confidenceNote = "",
            questionType = "mathematics",
        )
        val visualJson = JSONObject("""
            {
              "overallUncertainty": "low_confidence",
              "uncertaintyReason": "Faint handwritten note near margin could alter the constant term.",
              "canProceedWithReliableData": true,
              "visualElements": [
                { "readingOrder": 1, "kind": "question_text", "confidence": "clear", "label": "Printed prompt" },
                { "readingOrder": 2, "kind": "handwritten_annotation", "confidence": "low_confidence", "label": "Margin note" }
              ]
            }
        """.trimIndent())

        val res = VisualUnderstandingValidator.validateQuestion(q, visualJson)
        assertEquals(VisualValidationStatus.VERIFIED_WITH_UNCERTAINTY, res.status)
        assertEquals(VisualUncertaintyLevel.LOW_CONFIDENCE, res.overallUncertainty)
        assertTrue(res.uncertaintyWarnings.any { "low" in it.lowercase() || "handwritten" in it.lowercase() })
    }

    // 9. Electrical circuit / scientific diagram
    @Test
    fun electricalCircuitDiagram_preservedAsVisualDiagramWithoutForcingMathOrCode() {
        val json = """
            {
              "summaryTitle": "Series Resistor Circuit",
              "subject": "Physics",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q3",
                  "questionText": "Find the total current I in the series circuit shown below (V = 12V, R1 = 2 ohm, R2 = 4 ohm).",
                  "finalAnswer": "I = 2 A",
                  "steps": ["Sum series resistances: R_total = 2 + 4 = 6 ohm", "Apply Ohm's law: I = V / R_total = 12 / 6 = 2 A"],
                  "confidenceNote": "",
                  "questionType": "physics",
                  "visualExtraction": {
                    "overallUncertainty": "clear",
                    "canProceedWithReliableData": true,
                    "visualElements": [
                      { "readingOrder": 1, "kind": "question_text", "confidence": "clear", "label": "Q3", "referencedElementLabels": ["Circuit Diagram"] },
                      { "readingOrder": 2, "kind": "diagram", "confidence": "clear", "label": "Circuit Diagram", "note": "12V DC source in series with R1=2Ω and R2=4Ω" }
                    ]
                  },
                  "blocks": [
                    { "type": "list", "ordered": true, "title": "Observed Circuit", "items": ["Source: 12 V", "Series resistors: R1 = 2 Ω, R2 = 4 Ω"] },
                    { "type": "substitution", "law": "I = V / (R1 + R2)", "substitution": "I = 12 / (2 + 4)", "result": "2", "unit": "A" }
                  ]
                }
              ]
            }
        """.trimIndent()

        val outcome = GeminiPaperSolver.parseAndValidateSolutionJson(json, "gemini-4-hydrogen")
        assertEquals(VisualValidationStatus.VERIFIED, outcome.visualValidations.single().status)
        assertEquals(VisualContentKind.DIAGRAM, outcome.visualValidations.single().elements[1].kind)
    }

    // 10. Cropped image where part of the question is missing
    @Test
    fun croppedIncompleteImage_reportsMissingBoundaryAndRequiresNotice() {
        val visualCropped = JSONObject("""
            {
              "overallUncertainty": "cropped_incomplete",
              "uncertaintyReason": "Right side of the table and equation constraint is cut off by image border.",
              "canProceedWithReliableData": false,
              "tables": [
                {
                  "headers": ["x", "f(x)"],
                  "rows": [{ "cells": ["1", "[UNREADABLE]"] }],
                  "hasCroppedBorder": true,
                  "unreadableCellsPresent": true
                }
              ]
            }
        """.trimIndent())

        // If Gemini answers without mentioning the cropped limitation while canProceed=false -> REQUIRES_CORRECTION
        val unacknowledged = SolvedQuestion(
            number = "Q1",
            questionText = "Find f(2)",
            finalAnswer = "5",
            confidenceNote = "",
        )
        val failRes = VisualUnderstandingValidator.validateQuestion(unacknowledged, visualCropped)
        assertEquals(VisualValidationStatus.REQUIRES_CORRECTION, failRes.status)

        // When limitation is explicitly stated -> proceeds with clear uncertainty notice
        val acknowledged = unacknowledged.copy(
            finalAnswer = "Cannot solve reliably: right boundary is cropped.",
            confidenceNote = "Right edge of the image is cropped; critical f(x) values are missing.",
            blocksJson = JSONArray().put(JSONObject().apply {
                put("type", "table")
                put("headers", JSONArray(listOf("x", "f(x)")))
                put("rows", JSONArray().put(JSONObject().put("cells", JSONArray(listOf("1", "[UNREADABLE]")))))
            }).toString(),
        )
        val warnRes = VisualUnderstandingValidator.validateQuestion(acknowledged, visualCropped)
        assertEquals(VisualValidationStatus.VERIFIED_WITH_UNCERTAINTY, warnRes.status)
        assertEquals(VisualUncertaintyLevel.UNREADABLE, warnRes.overallUncertainty)
    }

    // 11. Low-quality image where reliable extraction is impossible
    @Test
    fun lowQualityUnreadableImage_detectedByImageQualityAndPreservedWithoutGuessing() = runTest {
        val blurryBlank = createSyntheticWorksheetBitmap(width = 160, height = 120, lowContrastBlur = true)
        val prepared = PaperImageProcessor.prepareImageForUnderstanding(blurryBlank)

        assertEquals(VisualInputQualityLevel.LOW_QUALITY, prepared.quality.qualityLevel)
        assertTrue(prepared.quality.isUnreadableLikely)
        assertTrue(prepared.quality.warnings.isNotEmpty())

        val solver = GeminiPaperSolver { mode, _, _ ->
            SolverStreamOutcome(
                text = """
                    {
                      "summaryTitle": "Unreadable Image",
                      "subject": "General Academic",
                      "detectedLanguage": "ENGLISH",
                      "questions": [
                        {
                          "questionNumber": "Q1",
                          "questionText": "[UNREADABLE]",
                          "finalAnswer": "Reliable extraction is impossible due to low image resolution and contrast.",
                          "steps": ["Image lacks sufficient sharpness/contrast to read characters reliably."],
                          "confidenceNote": "Low quality blurry capture; please retake photo in brighter lighting.",
                          "questionType": "general",
                          "visualExtraction": {
                            "overallUncertainty": "unreadable",
                            "uncertaintyReason": "Severe blur and low contrast across entire frame.",
                            "canProceedWithReliableData": false
                          }
                        }
                      ]
                    }
                """.trimIndent(),
                finishReason = FinishReason.STOP,
                modelUsed = mode.modelName,
            )
        }

        val solved = solver.solvePaperImage(blurryBlank, PreferredLanguage.ENGLISH).getOrThrow()
        assertTrue(solved.questions.single().confidenceNote.contains("Low quality", ignoreCase = true))
        assertTrue(solved.questions.single().finalAnswer.contains("impossible", ignoreCase = true))
    }

    // 12. Image containing multiple independent questions
    @Test
    fun multipleIndependentQuestionsOnSinglePage_groupedIndependentlyWithoutDuplication() {
        val multiJson = """
            {
              "summaryTitle": "Midterm Worksheet Q1-Q3",
              "subject": "General Academic",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "Compute 12 * 15.",
                  "finalAnswer": "180",
                  "steps": ["12 * 10 + 12 * 5 = 180"],
                  "confidenceNote": "",
                  "questionType": "mathematics",
                  "visualExtraction": {
                    "overallUncertainty": "clear",
                    "visualElements": [
                      { "readingOrder": 1, "kind": "question_text", "confidence": "clear", "linkedQuestionNumber": "Q1" }
                    ]
                  }
                },
                {
                  "questionNumber": "Q2",
                  "questionText": "What does FIFO stand for in operating systems?",
                  "finalAnswer": "First-In, First-Out",
                  "steps": ["FIFO processes tasks in exact arrival order."],
                  "confidenceNote": "",
                  "questionType": "theory",
                  "visualExtraction": {
                    "overallUncertainty": "clear",
                    "visualElements": [
                      { "readingOrder": 2, "kind": "question_text", "confidence": "clear", "linkedQuestionNumber": "Q2" }
                    ]
                  }
                },
                {
                  "questionNumber": "Q3",
                  "questionText": "Given the table below, state which node has the lowest latency.",
                  "finalAnswer": "Node B (8 ms)",
                  "steps": ["Compare Node A (14 ms) and Node B (8 ms)."],
                  "confidenceNote": "",
                  "questionType": "networking",
                  "visualExtraction": {
                    "overallUncertainty": "clear",
                    "visualElements": [
                      { "readingOrder": 3, "kind": "question_text", "confidence": "clear", "linkedQuestionNumber": "Q3" },
                      { "readingOrder": 4, "kind": "table", "confidence": "clear", "linkedQuestionNumber": "Q3" }
                    ],
                    "tables": [
                      {
                        "title": "Latency Table",
                        "linkedQuestionNumber": "Q3",
                        "headers": ["Node", "Latency (ms)"],
                        "rows": [
                          { "cells": ["Node A", "14"] },
                          { "cells": ["Node B", "8"] }
                        ]
                      }
                    ]
                  },
                  "blocks": [
                    {
                      "type": "table",
                      "title": "Latency Table",
                      "headers": ["Node", "Latency (ms)"],
                      "rows": [
                        { "cells": ["Node A", "14"] },
                        { "cells": ["Node B", "8"] }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val outcome = GeminiPaperSolver.parseAndValidateSolutionJson(multiJson, "gemini-4-hydrogen")
        assertEquals(3, outcome.result.questions.size)
        assertTrue(outcome.visualValidations.all { it.status == VisualValidationStatus.VERIFIED })
        assertEquals("Q1", outcome.result.questions[0].number)
        assertEquals("Q2", outcome.result.questions[1].number)
        assertEquals("Q3", outcome.result.questions[2].number)
        assertEquals("Q3", outcome.visualValidations[2].tables.single().linkedQuestionNumber)
    }

    @Test
    fun nonTableVisualElements_validateChartsDiagramsCodeTablesAndReferences() {
        // 1. Readable chart dropped -> REQUIRES_CORRECTION
        val droppedChartJson = JSONObject("""
            {
              "overallUncertainty": "clear",
              "visualElements": [
                { "readingOrder": 1, "kind": "chart", "confidence": "clear", "label": "Bar Chart A" }
              ]
            }
        """.trimIndent())
        val plainQ = SolvedQuestion(
            number = "Q1",
            questionText = "Read Bar Chart A.",
            finalAnswer = "42",
            steps = listOf("Read the value."),
        )
        assertEquals(
            VisualValidationStatus.REQUIRES_CORRECTION,
            VisualUnderstandingValidator.validateQuestion(plainQ, droppedChartJson).status,
        )

        // 2. Cropped chart acknowledged -> VERIFIED_WITH_UNCERTAINTY; unacknowledged -> REQUIRES_CORRECTION
        val croppedChartJson = JSONObject("""
            {
              "overallUncertainty": "cropped_incomplete",
              "visualElements": [
                { "readingOrder": 1, "kind": "chart", "confidence": "cropped_incomplete", "label": "Line Plot" }
              ]
            }
        """.trimIndent())
        assertEquals(
            VisualValidationStatus.REQUIRES_CORRECTION,
            VisualUnderstandingValidator.validateQuestion(plainQ, croppedChartJson).status,
        )
        val acknowledgedChartQ = plainQ.copy(confidenceNote = "Line Plot is cropped on the right edge.")
        assertEquals(
            VisualValidationStatus.VERIFIED_WITH_UNCERTAINTY,
            VisualUnderstandingValidator.validateQuestion(acknowledgedChartQ, croppedChartJson).status,
        )

        // 3. Unacknowledged unreadable diagram -> REQUIRES_CORRECTION
        val unreadableDiagramJson = JSONObject("""
            {
              "overallUncertainty": "unreadable",
              "visualElements": [
                { "readingOrder": 1, "kind": "diagram", "confidence": "unreadable", "label": "Pulley Schematic" }
              ]
            }
        """.trimIndent())
        assertEquals(
            VisualValidationStatus.REQUIRES_CORRECTION,
            VisualUnderstandingValidator.validateQuestion(plainQ, unreadableDiagramJson).status,
        )

        // 4. Referenced diagram omitted from solution text -> uncertaintyWarnings non-empty
        val omittedRefDiagramJson = JSONObject("""
            {
              "overallUncertainty": "clear",
              "visualElements": [
                { "readingOrder": 1, "kind": "question_text", "confidence": "clear", "label": "Q1", "referencedElementLabels": ["Thermistor Bridge"] },
                { "readingOrder": 2, "kind": "diagram", "confidence": "clear", "label": "Thermistor Bridge", "note": "Wheatstone resistor layout" }
              ]
            }
        """.trimIndent())
        val omittedDiagramRes = VisualUnderstandingValidator.validateQuestion(plainQ, omittedRefDiagramJson)
        assertEquals(VisualValidationStatus.VERIFIED_WITH_UNCERTAINTY, omittedDiagramRes.status)
        assertTrue(omittedDiagramRes.uncertaintyWarnings.any { it.contains("Thermistor Bridge") })

        // 5. Dangling referencedElementLabels -> uncertaintyWarnings non-empty
        val danglingRefJson = JSONObject("""
            {
              "overallUncertainty": "clear",
              "visualElements": [
                { "readingOrder": 1, "kind": "question_text", "confidence": "clear", "label": "Q1", "referencedElementLabels": ["Missing Figure 9"] }
              ]
            }
        """.trimIndent())
        val danglingRes = VisualUnderstandingValidator.validateQuestion(plainQ, danglingRefJson)
        assertEquals(VisualValidationStatus.VERIFIED_WITH_UNCERTAINTY, danglingRes.status)
        assertTrue(danglingRes.uncertaintyWarnings.any { it.contains("Missing Figure 9") })

        // 6. Readable code element dropped without code block or syntax -> REQUIRES_CORRECTION
        val droppedCodeJson = JSONObject("""
            {
              "overallUncertainty": "clear",
              "visualElements": [
                { "readingOrder": 1, "kind": "code", "confidence": "clear", "label": "Snippet 1" }
              ]
            }
        """.trimIndent())
        assertEquals(
            VisualValidationStatus.REQUIRES_CORRECTION,
            VisualUnderstandingValidator.validateQuestion(plainQ, droppedCodeJson).status,
        )

        // 7. Readable table element with no table spec and no table block -> REQUIRES_CORRECTION
        val tableElementOnlyJson = JSONObject("""
            {
              "overallUncertainty": "clear",
              "visualElements": [
                { "readingOrder": 1, "kind": "table", "confidence": "clear", "label": "Results Table" }
              ]
            }
        """.trimIndent())
        assertEquals(
            VisualValidationStatus.REQUIRES_CORRECTION,
            VisualUnderstandingValidator.validateQuestion(plainQ, tableElementOnlyJson).status,
        )
    }

    @Test
    fun q5TruthTablesOmittedFromBlocks_promotedLosslesslyAndClearVisualMismatch() {
        val rawJson = """
            {
              "summaryTitle": "Logic Gates Truth Tables",
              "subject": "General Academic",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "5",
                  "questionText": "Write the truth table of AND, OR and NOT gates.",
                  "finalAnswer": "AND outputs 1 only if both inputs are 1; OR outputs 1 if either input is 1; NOT inverts its input.",
                  "steps": ["AND gate output is 1 only when both inputs are 1.", "OR gate output is 1 if at least one input is 1.", "NOT gate inverts the single input."],
                  "confidenceNote": "",
                  "questionType": "theory",
                  "visualExtraction": {
                    "overallUncertainty": "clear",
                    "tables": [
                      { "title": "AND Gate", "headers": ["A", "B", "A AND B"], "rows": [{"cells": ["0", "0", "0"]}, {"cells": ["0", "1", "0"]}, {"cells": ["1", "0", "0"]}, {"cells": ["1", "1", "1"]}] },
                      { "title": "OR Gate", "headers": ["A", "B", "A OR B"], "rows": [{"cells": ["0", "0", "0"]}, {"cells": ["0", "1", "1"]}, {"cells": ["1", "0", "1"]}, {"cells": ["1", "1", "1"]}] },
                      { "title": "NOT Gate", "headers": ["A", "NOT A"], "rows": [{"cells": ["0", "1"]}, {"cells": ["1", "0"]}] }
                    ]
                  },
                  "blocks": []
                }
              ]
            }
        """.trimIndent()

        val outcome = GeminiPaperSolver.parseAndValidateSolutionJson(rawJson, "gemini-4-hydrogen")
        val visual = outcome.visualValidations.single()
        assertEquals(VisualValidationStatus.VERIFIED, visual.status)

        val q = outcome.result.questions.single()
        val parsed = AdaptiveSolutionParser.parse(q.blocksJson)
        val tables = parsed.blocks.filterIsInstance<SolutionBlock.Table>()
        assertEquals(3, tables.size)
        assertEquals("AND Gate", tables[0].title)
        assertEquals("OR Gate", tables[1].title)
        assertEquals("NOT Gate", tables[2].title)
    }

    @Test
    fun unescapedLatexInJson_repairedBeforeJsonObjectParsing() {
        val singleBackslashJson = """{"summaryTitle":"Base Conversion","subject":"Mathematics","detectedLanguage":"ENGLISH","questions":[{"questionNumber":"1","questionText":"Convert","finalAnswer":"${'$'}6\times64 + \frac{1}{2}${'$'}","steps":["Use ${'$'}0.225_{10}\times2 = 0.45${'$'}"],"confidenceNote":"","questionType":"mathematics"}]}"""
        val outcome = GeminiPaperSolver.parseAndValidateSolutionJson(singleBackslashJson, "gemini-4-hydrogen")
        val q = outcome.result.questions.single()
        assertTrue("Expected \\times in step: ${q.steps.single()}", q.steps.single().contains("\\times"))
        assertFalse(q.steps.single().contains('\t'))
        assertTrue("Expected \\times in finalAnswer: ${q.finalAnswer}", q.finalAnswer.contains("\\times"))
        assertTrue("Expected \\frac in finalAnswer: ${q.finalAnswer}", q.finalAnswer.contains("\\frac"))
        assertFalse(q.finalAnswer.contains('\u000C'))
    }
}
