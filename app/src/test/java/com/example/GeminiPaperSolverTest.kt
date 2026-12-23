package com.example

import android.graphics.Bitmap
import com.example.ai.GeminiPaperSolver
import com.example.ai.SolverAttemptMode
import com.example.ai.SolverStreamOutcome
import com.example.data.PreferredLanguage
import com.example.ui.solution.AdaptiveSolutionParser
import com.example.ui.solution.QuestionDomain
import com.example.ui.solution.SolutionBlock
import com.google.firebase.ai.type.FinishReason
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GeminiPaperSolverTest {

    private fun testBitmap(): Bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)

    @Test
    fun adaptiveSchema_keepsBasicFieldsRequiredAndAdaptiveFieldsOptional() {
        val solver = GeminiPaperSolver()
        val questionsObj = solver.adaptiveSolutionSchema.properties?.get("questions")?.items
        val requiredFields = questionsObj?.required.orEmpty().toSet()

        assertTrue(requiredFields.contains("questionNumber"))
        assertTrue(requiredFields.contains("questionText"))
        assertTrue(requiredFields.contains("finalAnswer"))
        assertTrue(requiredFields.contains("steps"))
        assertTrue(requiredFields.contains("confidenceNote"))
        assertFalse(requiredFields.contains("questionType"))
        assertFalse(requiredFields.contains("blocks"))

        val basicRequired = solver.basicSolutionSchema.properties?.get("questions")?.items?.required.orEmpty().toSet()
        assertTrue(basicRequired.contains("finalAnswer"))
        assertTrue(basicRequired.contains("steps"))
    }

    @Test
    fun responseWithQuestionTypeAndBlocks_parsesAndIntegratesWithAdaptiveParser() {
        val json = """
            {
              "summaryTitle": "Round Robin Scheduling",
              "subject": "CPU Scheduling",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "Compute turnaround time for P1 and P2.",
                  "finalAnswer": "Avg TAT = 6.5 ms",
                  "steps": ["Draw Gantt chart from 0 to 9 ms", "Compute completion minus arrival"],
                  "confidenceNote": "",
                  "questionType": "cpu_scheduling",
                  "blocks": [
                    {
                      "type": "gantt",
                      "title": "CPU Timeline",
                      "unit": "ms",
                      "segments": [
                        { "label": "P1", "start": 0.0, "end": 4.0 },
                        { "label": "P2", "start": 4.0, "end": 9.0 }
                      ]
                    },
                    {
                      "type": "table",
                      "headers": ["Process", "TAT"],
                      "rows": [
                        { "cells": ["P1", "4"] },
                        { "cells": ["P2", "9"] }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val result = GeminiPaperSolver.parseSolutionJson(json, "gemini-4-hydrogen")
        assertEquals("Round Robin Scheduling", result.title)
        assertEquals(1, result.questions.size)

        val q = result.questions.single()
        assertEquals("Avg TAT = 6.5 ms", q.finalAnswer)
        assertEquals(2, q.steps.size)
        assertEquals("cpu_scheduling", q.questionType)
        assertTrue(q.blocksJson.isNotBlank())

        val parsed = AdaptiveSolutionParser.parse(
            blocksJson = q.blocksJson,
            steps = q.steps,
            finalAnswer = q.finalAnswer,
            questionText = q.questionText,
            questionType = q.questionType,
        )
        assertEquals(QuestionDomain.CPU_SCHEDULING, parsed.domain)
        assertFalse(parsed.usedFallback)
        assertEquals(2, parsed.blocks.size)
    }

    @Test
    fun legacyResponseWithStepsAndFinalAnswerOnly_preservesBehaviorCleanly() {
        val legacyJson = """
            {
              "summaryTitle": "Linear Equation",
              "subject": "Mathematics",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "Solve 3x + 6 = 15",
                  "finalAnswer": "x = 3",
                  "steps": ["3x = 9", "x = 3"],
                  "confidenceNote": ""
                }
              ]
            }
        """.trimIndent()

        val result = GeminiPaperSolver.parseSolutionJson(legacyJson, "gemini-4-hydrogen")
        val q = result.questions.single()
        assertEquals("x = 3", q.finalAnswer)
        assertEquals(listOf("3x = 9", "x = 3"), q.steps)
        assertEquals("", q.questionType)
        assertEquals("", q.blocksJson)

        val parsed = AdaptiveSolutionParser.parse(
            blocksJson = q.blocksJson,
            steps = q.steps,
            finalAnswer = q.finalAnswer,
        )
        assertTrue(parsed.usedFallback)
        assertEquals(2, parsed.blocks.size)
    }

    @Test
    fun mixedValidAndCorruptedBlocks_isolatesBrokenBlockWithoutLosingValidBlocksOrCoreAnswer() {
        val json = """
            {
              "summaryTitle": "Mixed Physics",
              "subject": "Physics",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "Find kinetic energy for m=2kg, v=3m/s",
                  "finalAnswer": "9 J",
                  "steps": ["Use KE = 0.5 * m * v^2", "KE = 0.5 * 2 * 9 = 9 J"],
                  "confidenceNote": "",
                  "questionType": "physics",
                  "blocks": [
                    {
                      "type": "formula",
                      "label": "Kinetic Energy",
                      "latex": "KE = \\frac{1}{2}mv^2"
                    },
                    {
                      "type": "gantt",
                      "title": "Invalid Gantt Hallucination",
                      "segments": [
                        { "label": "Invalid Interval", "start": 5.0, "end": 2.0 }
                      ]
                    },
                    "non-object-corrupt-entry",
                    {
                      "type": "substitution",
                      "law": "KE = 0.5 * m * v^2",
                      "substitution": "KE = 0.5 * 2 * 3^2",
                      "result": "9",
                      "unit": "J"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val result = GeminiPaperSolver.parseSolutionJson(json, "gemini-4-hydrogen")
        val q = result.questions.single()
        assertEquals("9 J", q.finalAnswer)
        assertEquals(2, q.steps.size)

        val parsed = AdaptiveSolutionParser.parse(
            blocksJson = q.blocksJson,
            steps = q.steps,
            finalAnswer = q.finalAnswer,
            questionType = q.questionType,
        )
        assertTrue(parsed.blocks.any { it is SolutionBlock.Formula })
        assertTrue(parsed.blocks.any { it is SolutionBlock.Substitution })
        assertTrue(parsed.blocks.none { it is SolutionBlock.Gantt })
    }

    @Test
    fun incompleteOrInvalidJson_isRejectedAndNeverTreatedAsComplete() = runTest {
        val solver = GeminiPaperSolver { mode, _, _ ->
            SolverStreamOutcome(
                text = """{"summaryTitle":"Broken","questions":[{"questionNumber":"Q1""",
                finishReason = FinishReason.STOP,
                modelUsed = mode.modelName,
            )
        }

        val outcome = solver.solvePaperImage(testBitmap(), PreferredLanguage.ENGLISH)
        assertTrue("Incomplete/invalid JSON must never return Result.success", outcome.isFailure)
    }

    @Test
    fun normalFinishReasonStop_succeedsInSingleAttemptWithoutFallback() = runTest {
        val attempts = mutableListOf<SolverAttemptMode>()
        val validJson = """
            {
              "summaryTitle": "Derivative Problem",
              "subject": "Mathematics",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "d/dx(x^3)",
                  "finalAnswer": "3x^2",
                  "steps": ["Apply power rule"],
                  "confidenceNote": "",
                  "questionType": "mathematics",
                  "blocks": [
                    { "type": "formula", "latex": "\\frac{d}{dx}(x^3) = 3x^2" }
                  ]
                }
              ]
            }
        """.trimIndent()

        val solver = GeminiPaperSolver { mode, _, _ ->
            attempts.add(mode)
            SolverStreamOutcome(text = validJson, finishReason = FinishReason.STOP, modelUsed = mode.modelName)
        }

        val outcome = solver.solvePaperImage(testBitmap(), PreferredLanguage.ENGLISH)
        assertTrue(outcome.isSuccess)
        assertEquals(listOf(SolverAttemptMode.PRIMARY_ADAPTIVE), attempts)
        assertEquals("3x^2", outcome.getOrThrow().questions.single().finalAnswer)
    }

    @Test
    fun finishReasonMaxTokens_notTreatedAsComplete_retriesOnceWithBasicSchemaAndPreservesCoreSolution() = runTest {
        val attempts = mutableListOf<SolverAttemptMode>()
        val compactBasicJson = """
            {
              "summaryTitle": "Calculus Worksheet",
              "subject": "Mathematics",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "Integrate x dx",
                  "finalAnswer": "x^2 / 2 + C",
                  "steps": ["Increase exponent by 1 and divide by 2"],
                  "confidenceNote": ""
                }
              ]
            }
        """.trimIndent()

        val solver = GeminiPaperSolver { mode, _, _ ->
            attempts.add(mode)
            when (mode) {
                SolverAttemptMode.PRIMARY_ADAPTIVE -> SolverStreamOutcome(
                    text = """{"summaryTitle":"Partial","questions":[{"questionNumber":"Q1","finalAnswer":"truncated""",
                    finishReason = FinishReason.MAX_TOKENS,
                    modelUsed = mode.modelName,
                    stoppedByException = true,
                )
                SolverAttemptMode.PRIMARY_BASIC_SCHEMA -> SolverStreamOutcome(
                    text = compactBasicJson,
                    finishReason = FinishReason.STOP,
                    modelUsed = mode.modelName,
                )
                else -> error("Unexpected attempt mode: $mode")
            }
        }

        val outcome = solver.solvePaperImage(testBitmap(), PreferredLanguage.ENGLISH)
        assertTrue(outcome.isSuccess)
        assertEquals(
            listOf(SolverAttemptMode.PRIMARY_ADAPTIVE, SolverAttemptMode.PRIMARY_BASIC_SCHEMA),
            attempts
        )
        val q = outcome.getOrThrow().questions.single()
        assertEquals("x^2 / 2 + C", q.finalAnswer)
        assertEquals(listOf("Increase exponent by 1 and divide by 2"), q.steps)
        assertEquals("", q.blocksJson)
    }

    @Test
    fun maxTokensTwiceInARow_failsCleanlyWithoutReturningTruncatedOutput() = runTest {
        val attempts = mutableListOf<SolverAttemptMode>()
        val solver = GeminiPaperSolver { mode, _, _ ->
            attempts.add(mode)
            SolverStreamOutcome(
                text = """{"summaryTitle":"Too Long","questions":[{"finalAnswer":"halfway""",
                finishReason = FinishReason.MAX_TOKENS,
                modelUsed = mode.modelName,
            )
        }

        val outcome = solver.solvePaperImage(testBitmap(), PreferredLanguage.ENGLISH)
        assertTrue(outcome.isFailure)
        assertEquals(
            listOf(SolverAttemptMode.PRIMARY_ADAPTIVE, SolverAttemptMode.PRIMARY_BASIC_SCHEMA),
            attempts
        )
        assertTrue(outcome.exceptionOrNull()?.message.orEmpty().contains("MAX_TOKENS"))
    }

    @Test
    fun finishReasonSafetyRecitationAndAuthErrors_neverTriggerBasicSchemaFallback() = runTest {
        for (blockedReason in listOf(FinishReason.SAFETY, FinishReason.RECITATION, FinishReason.PROHIBITED_CONTENT)) {
            val attempts = mutableListOf<SolverAttemptMode>()
            val solver = GeminiPaperSolver { mode, _, _ ->
                attempts.add(mode)
                SolverStreamOutcome(
                    text = """{"summaryTitle":"ShouldNotPass"}""",
                    finishReason = blockedReason,
                    modelUsed = mode.modelName,
                    stoppedByException = true,
                )
            }
            val outcome = solver.solvePaperImage(testBitmap(), PreferredLanguage.ENGLISH)
            assertTrue("Blocked reason $blockedReason must fail", outcome.isFailure)
            assertEquals(listOf(SolverAttemptMode.PRIMARY_ADAPTIVE), attempts)
        }

        val authAttempts = mutableListOf<SolverAttemptMode>()
        val authSolver = GeminiPaperSolver { mode, _, _ ->
            authAttempts.add(mode)
            throw IllegalStateException("HTTP 403 App Check token invalid")
        }
        val authOutcome = authSolver.solvePaperImage(testBitmap(), PreferredLanguage.ENGLISH)
        assertTrue(authOutcome.isFailure)
        assertEquals(listOf(SolverAttemptMode.PRIMARY_ADAPTIVE), authAttempts)
    }

    @Test
    fun structuredParseFailure_fallsBackToValidBasicSchemaWithoutLosingCoreContent() = runTest {
        val attempts = mutableListOf<SolverAttemptMode>()
        val solver = GeminiPaperSolver { mode, _, _ ->
            attempts.add(mode)
            when (mode) {
                SolverAttemptMode.PRIMARY_ADAPTIVE -> SolverStreamOutcome(
                    text = """{"summaryTitle":"Bad","questions":"not-an-array"}""",
                    finishReason = FinishReason.STOP,
                    modelUsed = mode.modelName,
                )
                SolverAttemptMode.PRIMARY_BASIC_SCHEMA -> SolverStreamOutcome(
                    text = """
                        {
                          "summaryTitle": "المعادلة التربيعية",
                          "subject": "Mathematics",
                          "detectedLanguage": "ARABIC",
                          "questions": [
                            {
                              "questionNumber": "س١",
                              "questionText": "حل المعادلة x^2 - 4 = 0",
                              "finalAnswer": "x = 2 أو x = -2",
                              "steps": ["x^2 = 4", "بأخذ الجذر التربيعي للطرفين: x = ±2"],
                              "confidenceNote": ""
                            }
                          ]
                        }
                    """.trimIndent(),
                    finishReason = FinishReason.STOP,
                    modelUsed = mode.modelName,
                )
                else -> error("Unexpected mode: $mode")
            }
        }

        val outcome = solver.solvePaperImage(testBitmap(), PreferredLanguage.ARABIC)
        assertTrue(outcome.isSuccess)
        assertEquals(
            listOf(SolverAttemptMode.PRIMARY_ADAPTIVE, SolverAttemptMode.PRIMARY_BASIC_SCHEMA),
            attempts
        )
        val solved = outcome.getOrThrow()
        assertEquals(PreferredLanguage.ARABIC, solved.detectedLanguage)
        assertEquals("x = 2 أو x = -2", solved.questions.single().finalAnswer)
        assertEquals(2, solved.questions.single().steps.size)
    }
}
