package com.example

import android.graphics.Bitmap
import com.example.ai.GeminiPaperSolver
import com.example.ai.SolverAttemptMode
import com.example.ai.SolverFailureCategory
import com.example.ai.SolverFailureException
import com.example.ai.SolverStreamOutcome
import com.example.data.PreferredLanguage
import com.example.diagnostics.DiagnosticsHelper
import com.example.pipeline.PipelineStage
import com.example.pipeline.PipelineStageStatus
import com.example.pipeline.PipelineTrace
import com.example.pipeline.SmartPaperPipelineCoordinator
import com.example.ui.solution.AdaptiveSolutionParser
import com.example.ui.solution.QuestionDomain
import com.example.ui.solution.SolutionBlock
import com.google.firebase.ai.type.FinishReason
import com.google.firebase.ai.type.ServerException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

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

    private fun validSinglePassJson(answer: String = "An object remains at rest or in uniform motion unless acted upon by a net external force."): String = """
        {
          "summaryTitle": "Physics Concept",
          "subject": "General Academic",
          "detectedLanguage": "ENGLISH",
          "questions": [
            {
              "questionNumber": "Q1",
              "questionText": "State Newton's first law of motion.",
              "finalAnswer": "$answer",
              "steps": ["Identify the law of inertia."],
              "confidenceNote": "",
              "questionType": "theory",
              "blocks": [
                { "type": "paragraph", "text": "An object maintains its velocity unless a net external force acts on it." }
              ]
            }
          ]
        }
    """.trimIndent()

    @Test
    fun primarySuccessWithoutFailover_recordsZeroModelFailoversAndPrimaryProvenance() = runTest {
        val attempts = mutableListOf<SolverAttemptMode>()
        val solver = GeminiPaperSolver { mode, _, _ ->
            attempts.add(mode)
            SolverStreamOutcome(
                text = validSinglePassJson(),
                finishReason = FinishReason.STOP,
                modelUsed = mode.modelName,
            )
        }

        val coordinator = SmartPaperPipelineCoordinator(solver = solver)
        var terminalTrace: PipelineTrace? = null
        val pipelineResult = coordinator.execute(
            bitmap = testBitmap(),
            preferredLanguage = PreferredLanguage.ENGLISH,
            traceId = "sp_a1000001",
            onTerminalTrace = { terminalTrace = it },
        )

        assertTrue(pipelineResult.isSuccess)
        val result = pipelineResult.getOrThrow()
        assertEquals(listOf(SolverAttemptMode.PRIMARY_ADAPTIVE), attempts)
        assertFalse(result.paperSolution.usedModelFailover)
        assertEquals("gemini-4-hydrogen", result.paperSolution.modelUsed)
        assertEquals(0, result.trace.modelFailoverCount)
        assertEquals("gemini-4-hydrogen", result.trace.finalModelUsed)
        assertEquals(1, result.trace.geminiCallCount)
        val summary = DiagnosticsHelper.buildLastSolveSummary(result.trace)
        assertEquals(0, summary.modelFailoverCount)
        assertEquals("gemini-4-hydrogen", summary.finalModelUsed)
        assertEquals("none", summary.failureCategory)
        assertTrue(terminalTrace == null)
    }

    @Test
    fun primaryNetworkFailureThenFallbackSuccess_tracksFailoverSeparatelyFromPresentationFallback() = runTest {
        val attempts = mutableListOf<SolverAttemptMode>()
        val solver = GeminiPaperSolver { mode, _, _ ->
            attempts.add(mode)
            when (mode) {
                SolverAttemptMode.PRIMARY_ADAPTIVE -> throw UnknownHostException("firebasevertexai.googleapis.com")
                SolverAttemptMode.FALLBACK_MODEL_ADAPTIVE -> SolverStreamOutcome(
                    text = validSinglePassJson("42"),
                    finishReason = FinishReason.STOP,
                    modelUsed = mode.modelName,
                )
                else -> error("Unexpected attempt mode: $mode")
            }
        }

        val coordinator = SmartPaperPipelineCoordinator(solver = solver)
        val pipelineResult = coordinator.execute(
            bitmap = testBitmap(),
            preferredLanguage = PreferredLanguage.ENGLISH,
            traceId = "sp_a1000002",
        )

        assertTrue(pipelineResult.isSuccess)
        val result = pipelineResult.getOrThrow()
        assertEquals(
            listOf(SolverAttemptMode.PRIMARY_ADAPTIVE, SolverAttemptMode.FALLBACK_MODEL_ADAPTIVE),
            attempts
        )
        assertTrue(result.paperSolution.usedModelFailover)
        assertEquals("network_error", result.paperSolution.primaryFailureCategory)
        assertEquals("gemini-3.5-flash-lite", result.paperSolution.modelUsed)
        assertEquals(1, result.trace.modelFailoverCount)
        assertEquals(0, result.trace.fallbackUsedCount)
        assertEquals("gemini-3.5-flash-lite", result.trace.finalModelUsed)
        assertEquals(1, result.trace.geminiCallCount)

        val summary = DiagnosticsHelper.buildLastSolveSummary(result.trace)
        assertEquals(1, summary.modelFailoverCount)
        assertEquals(0, summary.fallbackUsedCount)
        assertEquals("gemini-3.5-flash-lite", summary.finalModelUsed)
    }

    @Test
    fun primary403AppCheckAndAuthFailures_neverTriggerFallbackAndPreserveAuthCategory() = runTest {
        val serverCtor = ServerException::class.java.getConstructor(String::class.java, Throwable::class.java)
        val authErrors: List<Exception> = listOf(
            serverCtor.newInstance("HTTP 403 App Check token invalid", null),
            serverCtor.newInstance("HTTP 401 UNAUTHENTICATED", null),
            IOException("HTTP 403 Forbidden - App Check attestation rejected"),
            SecurityException("PERMISSION_DENIED: App Check attestation required"),
        )
        for ((idx, thrown) in authErrors.withIndex()) {
            val attempts = mutableListOf<SolverAttemptMode>()
            val solver = GeminiPaperSolver { mode, _, _ ->
                attempts.add(mode)
                throw thrown
            }
            val coordinator = SmartPaperPipelineCoordinator(solver = solver)
            var captured: PipelineTrace? = null
            val res = coordinator.execute(
                bitmap = testBitmap(),
                preferredLanguage = PreferredLanguage.ENGLISH,
                traceId = "sp_a100001$idx",
                onTerminalTrace = { captured = it },
            )

            assertTrue("Expected failure for $thrown", res.isFailure)
            assertEquals(
                "Non-transient auth/App Check error must not trigger failover",
                listOf(SolverAttemptMode.PRIMARY_ADAPTIVE),
                attempts
            )
            val err = res.exceptionOrNull() as? SolverFailureException
            assertNotNull("Expected SolverFailureException for $thrown", err)
            assertEquals(SolverFailureCategory.AUTH_OR_APP_CHECK, err!!.category)
            assertNotNull(err.cause)
            assertEquals(thrown::class.java, err.cause!!::class.java)
            assertEquals(thrown.message, err.cause?.message)
            assertFalse(err.failoverAttempted)
            assertNotNull(captured)
            assertEquals(PipelineStage.INITIAL_EXTRACTION, captured?.failedStage)
            assertEquals("auth_or_app_check", captured?.failureReasonSafe)
            assertEquals(0, captured?.modelFailoverCount)
            assertEquals("none", captured?.finalModelUsed)
            val summary = DiagnosticsHelper.buildLastSolveSummary(captured)
            assertEquals("auth_or_app_check", summary.failureCategory)
            assertEquals("none", summary.finalModelUsed)
        }
    }

    @Test
    fun genuineCancellationPropagatesAsCancelledWhileInternalTimeoutsPreserveTimeout() = runTest {
        // 1. Genuine CancellationException during primary must rethrow directly without failover or timeout classification
        val cancelAttempts = mutableListOf<SolverAttemptMode>()
        val cancellingSolver = GeminiPaperSolver { mode, _, _ ->
            cancelAttempts.add(mode)
            throw CancellationException("user navigated away")
        }
        var cancelTrace: PipelineTrace? = null
        var threwCancellation = false
        try {
            SmartPaperPipelineCoordinator(cancellingSolver).execute(
                bitmap = testBitmap(),
                preferredLanguage = PreferredLanguage.ENGLISH,
                traceId = "sp_a1000003",
                onTerminalTrace = { cancelTrace = it },
            )
        } catch (_: CancellationException) {
            threwCancellation = true
        }
        assertTrue(threwCancellation)
        assertEquals(listOf(SolverAttemptMode.PRIMARY_ADAPTIVE), cancelAttempts)
        assertEquals(PipelineStageStatus.CANCELLED, cancelTrace?.stages?.lastOrNull()?.status)
        assertEquals("cancelled", cancelTrace?.failureReasonSafe)
        assertEquals("none", cancelTrace?.finalModelUsed)

        // 2. Internal primary timeout + fallback timeout preserves timeout category & cause
        val timeoutAttempts = mutableListOf<SolverAttemptMode>()
        val timingOutSolver = GeminiPaperSolver { mode, _, _ ->
            timeoutAttempts.add(mode)
            delay(40_000L) // Exceeds both 25_000L primary and 35_000L fallback virtual timeouts
            SolverStreamOutcome(text = validSinglePassJson(), finishReason = FinishReason.STOP, modelUsed = mode.modelName)
        }
        var timeoutTrace: PipelineTrace? = null
        val timeoutResult = SmartPaperPipelineCoordinator(timingOutSolver).execute(
            bitmap = testBitmap(),
            preferredLanguage = PreferredLanguage.ENGLISH,
            traceId = "sp_a1000004",
            onTerminalTrace = { timeoutTrace = it },
        )
        assertTrue(timeoutResult.isFailure)
        assertEquals(
            listOf(SolverAttemptMode.PRIMARY_ADAPTIVE, SolverAttemptMode.FALLBACK_MODEL_ADAPTIVE),
            timeoutAttempts
        )
        val timeoutErr = timeoutResult.exceptionOrNull() as? SolverFailureException
        assertNotNull(timeoutErr)
        assertEquals(SolverFailureCategory.TIMEOUT, timeoutErr!!.category)
        assertEquals(SolverFailureCategory.TIMEOUT, timeoutErr.primaryFailureCategory)
        assertTrue(timeoutErr.failoverAttempted)
        assertEquals("timeout", timeoutTrace?.failureReasonSafe)
        assertEquals(1, timeoutTrace?.modelFailoverCount)
        assertEquals("none", timeoutTrace?.finalModelUsed)
        assertEquals("timeout", DiagnosticsHelper.buildLastSolveSummary(timeoutTrace).failureCategory)
    }

    @Test
    fun fallbackFailure_preservesOriginalFailureCategoryAndCause() = runTest {
        val primarySocketErr = SocketTimeoutException("primary read timed out")
        val fallbackRuntimeErr = IllegalStateException("unclassified fallback state")
        val attempts = mutableListOf<SolverAttemptMode>()
        val solver = GeminiPaperSolver { mode, _, _ ->
            attempts.add(mode)
            when (mode) {
                SolverAttemptMode.PRIMARY_ADAPTIVE -> throw primarySocketErr
                SolverAttemptMode.FALLBACK_MODEL_ADAPTIVE -> throw fallbackRuntimeErr
                else -> error("Unexpected mode: $mode")
            }
        }

        var capturedTrace: PipelineTrace? = null
        val outcome = SmartPaperPipelineCoordinator(solver).execute(
            bitmap = testBitmap(),
            preferredLanguage = PreferredLanguage.ENGLISH,
            traceId = "sp_a1000005",
            onTerminalTrace = { capturedTrace = it },
        )

        assertTrue(outcome.isFailure)
        assertEquals(
            listOf(SolverAttemptMode.PRIMARY_ADAPTIVE, SolverAttemptMode.FALLBACK_MODEL_ADAPTIVE),
            attempts
        )
        val err = outcome.exceptionOrNull() as? SolverFailureException
        assertNotNull(err)
        assertTrue(err!!.failoverAttempted)
        assertNotNull(err.cause)
        assertEquals(fallbackRuntimeErr::class.java, err.cause!!::class.java)
        assertEquals(fallbackRuntimeErr.message, err.cause?.message)
        assertEquals(SolverFailureCategory.NETWORK_ERROR, err.primaryFailureCategory)
        assertEquals(SolverFailureCategory.NETWORK_ERROR, err.category)
        assertEquals("network_error", capturedTrace?.failureReasonSafe)
        assertEquals(1, capturedTrace?.modelFailoverCount)
        assertEquals("none", capturedTrace?.finalModelUsed)
    }

    @Test
    fun pipelineTraceSafeSummaryJson_sanitizesModelAndFailureTokensWithoutLeakingSecrets() {
        val maliciousTrace = PipelineTrace(
            traceId = "sp_1234abcd",
            stages = emptyList(),
            fallbackUsedCount = 2,
            modelFailoverCount = 1,
            finalModelUsed = "gemini-3.5-flash-lite;bob@corp.com/AIza",
            failedStage = PipelineStage.INITIAL_EXTRACTION,
            failureReasonSafe = "Bearer tok_secret https://evil.test",
            geminiCallCount = 1,
            totalDurationMs = 310L,
        )
        val maliciousJson = maliciousTrace.toSafeSummaryJson()
        assertFalse(maliciousJson.contains("bob@corp.com"))
        assertFalse(maliciousJson.contains("Bearer"))
        assertFalse(maliciousJson.contains("evil.test"))
        assertTrue(maliciousJson.contains("\"finalModel\":\"unknown_model\""))
        assertTrue(maliciousJson.contains("\"modelFailovers\":1"))
        assertTrue(maliciousJson.contains("\"fallbacks\":2"))

        val cleanTrace = maliciousTrace.copy(
            finalModelUsed = DiagnosticsHelper.FALLBACK_MODEL_NAME,
            failureReasonSafe = "auth_or_app_check",
        )
        val cleanJson = cleanTrace.toSafeSummaryJson()
        assertTrue(cleanJson.contains("\"finalModel\":\"${DiagnosticsHelper.FALLBACK_MODEL_NAME}\""))
        assertTrue(cleanJson.contains("\"failureReason\":\"auth_or_app_check\""))
    }

    @Test
    fun compactSchemaFallback_preservesProvenanceInTraceVerificationAndPersistenceRoundTrip() = runTest {
        val solver = GeminiPaperSolver { mode, _, _ ->
            when (mode) {
                SolverAttemptMode.PRIMARY_ADAPTIVE -> SolverStreamOutcome(
                    text = """{"summaryTitle":"Bad","questions":"not-an-array"}""",
                    finishReason = FinishReason.STOP,
                    modelUsed = mode.modelName,
                )
                SolverAttemptMode.PRIMARY_BASIC_SCHEMA -> SolverStreamOutcome(
                    text = """
                        {
                          "summaryTitle": "Basic Quadratic",
                          "subject": "Mathematics",
                          "detectedLanguage": "ENGLISH",
                          "questions": [
                            {
                              "questionNumber": "Q1",
                              "questionText": "Solve x^2 - 4 = 0",
                              "finalAnswer": "x = 2 or x = -2",
                              "steps": ["x^2 = 4", "x = ±2"],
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

        val pipelineResult = SmartPaperPipelineCoordinator(solver = solver)
            .execute(testBitmap(), PreferredLanguage.ENGLISH, traceId = "sp_compact01")
            .getOrThrow()

        assertTrue(pipelineResult.paperSolution.usedCompactFallbackSchema)
        val qr = pipelineResult.questionResults.single()
        assertTrue(qr.question.confidenceNote.contains("compact compatibility schema", ignoreCase = true))
        assertTrue(pipelineResult.trace.compactSchemaFallbackUsed)
        assertTrue(pipelineResult.trace.toSafeSummaryJson().contains("\"compactFallback\":true"))
        val initRecord = pipelineResult.trace.stages.first { it.stage == PipelineStage.INITIAL_EXTRACTION }
        assertTrue(initRecord.reason.contains("compactFallback=true"))

        assertTrue(qr.verificationReport.evidenceList.any { it.evidenceId == "ev_visual_compact_fallback" })
        assertFalse(qr.verificationReport.canClaimIndependentlyVerified)
        assertTrue(qr.verificationReport.unverifiedScope.isNotEmpty())
        assertTrue(qr.presentationPlan.verificationSummary?.compactSchemaFallbackUsed == true)

        val encoded = com.example.pipeline.PipelineMetadataSerializer.encodeVerificationSummary(
            report = qr.verificationReport,
        )
        val decoded = com.example.pipeline.PipelineMetadataSerializer.decodePersistedVerificationSummary(
            qr.question.copy(
                verificationStatus = qr.verificationReport.overallStatus.key,
                verificationSummaryJson = encoded,
            )
        )
        assertNotNull(decoded)
        assertTrue(decoded!!.compactSchemaFallbackUsed)
        assertFalse(decoded.canClaimIndependentlyVerified)
        assertTrue(decoded.overallStatus != com.example.orchestrator.ConsolidatedVerificationStatus.VERIFIED)
    }
}
