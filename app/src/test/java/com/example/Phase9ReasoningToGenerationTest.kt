package com.example

import android.graphics.Bitmap
import com.example.ai.PaperSolutionResult
import com.example.ai.VisualUncertaintyLevel
import com.example.ai.VisualUnderstandingResult
import com.example.ai.VisualValidationStatus
import com.example.data.PreferredLanguage
import com.example.data.SolvedQuestion
import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.ConsolidatedVerificationStatus
import com.example.pipeline.GenerationGuidanceBundle
import com.example.pipeline.PaperSolverGateway
import com.example.pipeline.PipelineStage
import com.example.pipeline.PipelineStageStatus
import com.example.pipeline.SmartPaperPipelineCoordinator
import com.example.presentation.AdaptivePresentationEngine
import com.example.presentation.DefaultDomainPresentationRegistryFactory
import com.example.presentation.DomainPresentationAdapter
import com.example.presentation.DomainPresentationRegistry
import com.example.presentation.PresentationContext
import com.example.presentation.PresentationSectionRole
import com.example.tools.ToolIds
import com.example.ui.solution.AdaptiveSolutionParser
import com.example.ui.solution.ParsedSolution
import com.example.ui.solution.SolutionBlock
import com.example.verification.BoundedSelfCorrectionEngine
import com.example.verification.DefaultDomainVerifierRegistryFactory
import com.example.verification.DomainVerifier
import com.example.verification.DomainVerifierResult
import com.example.verification.UniversalVerificationEngine
import com.example.verification.VerificationContext
import com.example.verification.VerificationCoordinator
import com.example.verification.VerificationPolicy
import com.example.verification.VerificationReport
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Deterministic integration tests proving the Phase 9 Reasoning-to-Generation architecture:
 * - Orchestration, domain intelligence, reasoning plan, and executed tool outputs reach Gemini's
 *   conditional guided generation request.
 * - Direct/simple conceptual and unreadable inputs skip the second Gemini call.
 * - Irrelevant tools are not executed.
 * - The guided Gemini output is what enters parsing, verification, correction, re-verification,
 *   and presentation.
 * - Failures never produce a false successful trace and never silently drop questions.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase9ReasoningToGenerationTest {

    private class CapturingGuidedGateway(
        private val onExtract: suspend () -> Result<PaperSolutionResult>,
        private val onGuided: suspend (GenerationGuidanceBundle) -> Result<PaperSolutionResult>,
    ) : PaperSolverGateway {
        val extractCalls = AtomicInteger(0)
        val guidedCalls = AtomicInteger(0)
        var capturedGuidance: GenerationGuidanceBundle? = null
        var capturedPrompt: String? = null

        override suspend fun solvePaperImage(
            bitmap: Bitmap,
            preferredLanguage: PreferredLanguage,
            onProgress: (String) -> Unit,
        ): Result<PaperSolutionResult> {
            extractCalls.incrementAndGet()
            return onExtract()
        }

        override suspend fun generateGuidedSolution(
            bitmap: Bitmap,
            preferredLanguage: PreferredLanguage,
            guidance: GenerationGuidanceBundle,
            onProgress: (String) -> Unit,
        ): Result<PaperSolutionResult> {
            guidedCalls.incrementAndGet()
            capturedGuidance = guidance
            capturedPrompt = guidance.toPromptInstruction("Respond in English.")
            return onGuided(guidance)
        }
    }

    private fun observerVerifier(onEnter: (VerificationContext) -> Unit): DomainVerifier =
        object : DomainVerifier {
            override val verifierId = "r2g_observer_verifier"
            override val displayName = "R2G Observer Verifier"
            override val supportedDomains = AcademicDomain.entries.toSet()
            override fun isApplicable(context: VerificationContext): Boolean {
                onEnter(context)
                return false
            }
            override fun verify(context: VerificationContext): DomainVerifierResult =
                error("Observer verifier must not execute verify()")
        }

    private fun observerPresentationRegistry(onEnter: (PresentationContext) -> Unit): DomainPresentationRegistry {
        val defaults = DefaultDomainPresentationRegistryFactory.createDefault()
        val recorded = AtomicBoolean(false)
        return DomainPresentationRegistry().apply {
            defaults.all().forEach { delegate ->
                register(
                    object : DomainPresentationAdapter by delegate {
                        override val supportedDomains: Set<AcademicDomain> = delegate.supportedDomains
                        override fun isApplicable(context: PresentationContext): Boolean {
                            if (recorded.compareAndSet(false, true)) onEnter(context)
                            return delegate.isApplicable(context)
                        }
                        override fun classifyBlock(
                            block: SolutionBlock,
                            blockIndex: Int,
                            context: PresentationContext,
                        ): PresentationSectionRole {
                            if (recorded.compareAndSet(false, true)) onEnter(context)
                            return delegate.classifyBlock(block, blockIndex, context)
                        }
                    }
                )
            }
        }
    }

    @Test
    fun test01_orchestratorAndToolOutputs_reachGuidedGeminiRequest_andGuidedAnswerIsVerified() = runTest {
        val events = mutableListOf<String>()
        var verifiedAnswer: String? = null
        var presentedAnswer: String? = null
        var presentedReport: VerificationReport? = null

        val initialDraft = Phase9Fixtures.paperOf(
            subject = "Mathematics",
            questionType = "mathematics",
            questionText = "Evaluate 12 * 8 + 4.",
            finalAnswer = "99",
            steps = listOf("Draft guess: 99"),
            blocksJson = """[{"type":"paragraph","text":"Draft guess: 99"}]""",
        )
        val guidedFinal = Phase9Fixtures.paperOf(
            subject = "Mathematics",
            questionType = "mathematics",
            questionText = "Evaluate 12 * 8 + 4.",
            finalAnswer = "100",
            steps = listOf("12 * 8 = 96", "96 + 4 = 100"),
            blocksJson = """[{"type":"formula","latex":"12 \\times 8 + 4 = 100"}]""",
        )

        val gateway = CapturingGuidedGateway(
            onExtract = {
                events.add("initial_extract")
                Result.success(initialDraft)
            },
            onGuided = { guidance ->
                events.add("guided_generate")
                // Use the actual tool result inside the simulated guided generation
                val toolVal = guidance.questions.single().executedTools
                    .firstOrNull { it.toolId == ToolIds.NUMERICAL_COMPUTATION }
                    ?.keyNumericValues?.get("result")
                assertEquals("100", toolVal)
                Result.success(guidedFinal)
            },
        )

        val verRegistry = DefaultDomainVerifierRegistryFactory.createDefault().apply {
            register(observerVerifier { ctx ->
                verifiedAnswer = ctx.solution.finalAnswer
                events.add("verify:${ctx.solution.finalAnswer}")
            })
        }
        val presRegistry = observerPresentationRegistry { ctx ->
            presentedAnswer = ctx.question.finalAnswer
            presentedReport = ctx.verificationReport
            events.add("present:${ctx.question.finalAnswer}:${ctx.verificationReport?.overallStatus?.key}")
        }

        val coordinator = SmartPaperPipelineCoordinator(
            solver = gateway,
            verificationCoordinator = VerificationCoordinator(
                engine = UniversalVerificationEngine(verifierRegistry = verRegistry),
            ),
            presentationEngine = AdaptivePresentationEngine(registry = presRegistry),
        )

        val result = coordinator.execute(Phase9Fixtures.tinyBitmap(), PreferredLanguage.ENGLISH).getOrThrow()
        val qr = result.questionResults.single()

        // Both extraction and conditional guided generation ran
        assertEquals(1, gateway.extractCalls.get())
        assertEquals(1, gateway.guidedCalls.get())
        assertEquals(2, result.trace.geminiCallCount)
        assertTrue(result.trace.guidedPassExecuted)
        assertTrue(result.trace.guidedPassTriggerReason.contains("executed_tool_output"))

        // Structured context delivered to Gemini carries real orchestration, planning, and tool output
        val g = gateway.capturedGuidance
        assertNotNull(g)
        val qg = g!!.questions.single()
        assertEquals("mathematics", qg.primaryDomain)
        assertEquals("calculation", qg.taskIntent)
        assertTrue(qg.reasoningSteps.isNotEmpty())
        assertTrue(qg.executedTools.any { it.toolId == ToolIds.NUMERICAL_COMPUTATION && it.executedActually })
        val promptText = gateway.capturedPrompt.orEmpty()
        assertTrue(promptText.contains("STRUCTURED_GENERATION_CONTEXT_JSON"))
        assertTrue(promptText.contains("tool_numerical_computation"))
        assertTrue(promptText.contains("100"))
        assertFalse(promptText.contains("AIza"))

        // Exact runtime ordering: initial -> guided -> verify (guided answer!) -> present
        assertEquals(
            listOf("initial_extract", "guided_generate", "verify:100", "present:100:verified"),
            events,
        )
        assertEquals("100", verifiedAnswer)
        assertEquals("100", presentedAnswer)
        assertEquals("100", qr.question.finalAnswer)
        assertEquals(ConsolidatedVerificationStatus.VERIFIED, presentedReport?.overallStatus)
        assertSame(qr.verificationReport, presentedReport)

        // Verify PipelineTrace stage order places orchestration/tools BEFORE guided generation & verification
        val stageOrder = result.trace.stages.map { it.stage }
        val idxExtract = stageOrder.indexOf(PipelineStage.INITIAL_EXTRACTION)
        val idxOrch = stageOrder.indexOf(PipelineStage.AUTONOMOUS_ORCHESTRATION)
        val idxTool = stageOrder.indexOf(PipelineStage.TOOL_SELECTION_AND_EXECUTION)
        val idxGuided = stageOrder.indexOf(PipelineStage.GUIDED_SOLUTION_GENERATION)
        val idxVerify = stageOrder.indexOf(PipelineStage.UNIVERSAL_VERIFICATION)
        val idxPresent = stageOrder.indexOf(PipelineStage.ADAPTIVE_PRESENTATION)
        assertTrue(idxExtract in 0 until idxOrch)
        assertTrue(idxOrch < idxTool)
        assertTrue(idxTool < idxGuided)
        assertTrue(idxGuided < idxVerify)
        assertTrue(idxVerify < idxPresent)
        assertEquals(
            PipelineStageStatus.EXECUTED,
            result.trace.stages[idxGuided].status,
        )
    }

    @Test
    fun test02_directConceptualQuestion_skipsSecondGeminiCall_andDoesNotRunIrrelevantTools() = runTest {
        val conceptualPaper = Phase9Fixtures.paperOf(
            subject = "Computer Science",
            questionType = "theoretical",
            questionText = "Explain what encapsulation means in object-oriented design.",
            finalAnswer = "Hiding internal object state behind a controlled public interface.",
            steps = listOf("Define private state and public methods."),
            blocksJson = """[{"type":"paragraph","text":"Encapsulation restricts direct access to object state."}]""",
        )
        val gateway = CapturingGuidedGateway(
            onExtract = { Result.success(conceptualPaper) },
            onGuided = { error("Direct conceptual question must NOT trigger a second Gemini call") },
        )

        val result = SmartPaperPipelineCoordinator(solver = gateway)
            .execute(Phase9Fixtures.tinyBitmap(), PreferredLanguage.ENGLISH)
            .getOrThrow()

        assertEquals(1, gateway.extractCalls.get())
        assertEquals(0, gateway.guidedCalls.get())
        assertEquals(1, result.trace.geminiCallCount)
        assertFalse(result.trace.guidedPassExecuted)
        assertFalse(result.trace.toolIdsUsed.contains(ToolIds.NUMERICAL_COMPUTATION))

        val guidedRecord = result.trace.stages.first { it.stage == PipelineStage.GUIDED_SOLUTION_GENERATION }
        assertEquals(PipelineStageStatus.SKIPPED, guidedRecord.status)
        assertEquals("direct_single_pass_sufficient", guidedRecord.reason)
        assertNull(result.trace.failedStage)
    }

    @Test
    fun test03_guidedOutputWithArithmeticError_triggersBoundedCorrectionAndReVerification() = runTest {
        val events = mutableListOf<String>()
        var lastParsed: ParsedSolution? = null
        var presentedParsed: ParsedSolution? = null
        var presentedReport: VerificationReport? = null

        val draft = Phase9Fixtures.paperOf(
            subject = "Mathematics",
            questionType = "mathematics",
            questionText = "Evaluate 12 * 8 + 8.",
            finalAnswer = "100",
            steps = listOf("Draft: 12 * 8 + 8 = 100"),
        )
        val guidedWrong = Phase9Fixtures.paperOf(
            subject = "Mathematics",
            questionType = "mathematics",
            questionText = "Evaluate 12 * 8 + 8.",
            finalAnswer = "100",
            steps = listOf("12 * 8 + 8 = 100"),
        )

        val gateway = CapturingGuidedGateway(
            onExtract = {
                events.add("extract")
                Result.success(draft)
            },
            onGuided = {
                events.add("guided")
                Result.success(guidedWrong)
            },
        )
        val verRegistry = DefaultDomainVerifierRegistryFactory.createDefault().apply {
            register(observerVerifier { ctx ->
                events.add("verify_${ctx.attemptNumber}:${ctx.solution.steps.single()}")
            })
        }
        val presRegistry = observerPresentationRegistry { ctx ->
            presentedParsed = ctx.parsedSolution
            presentedReport = ctx.verificationReport
            events.add("present:${ctx.verificationReport?.overallStatus?.key}")
        }

        val result = SmartPaperPipelineCoordinator(
            solver = gateway,
            verificationCoordinator = VerificationCoordinator(
                engine = UniversalVerificationEngine(verifierRegistry = verRegistry),
                correctionEngine = BoundedSelfCorrectionEngine(),
            ),
            presentationEngine = AdaptivePresentationEngine(registry = presRegistry),
            verificationPolicy = VerificationPolicy(maxCorrectionAttempts = 1),
            solutionParser = { q ->
                AdaptiveSolutionParser.parse(q.blocksJson, q.steps, q.finalAnswer, q.questionText, q.questionType)
                    .also { lastParsed = it }
            },
        ).execute(Phase9Fixtures.tinyBitmap(), PreferredLanguage.ENGLISH).getOrThrow()

        val qr = result.questionResults.single()
        assertEquals(
            listOf(
                "extract",
                "guided",
                "verify_0:12 * 8 + 8 = 100",
                "verify_1:12 * 8 + 8 = 104",
                "present:verified",
            ),
            events,
        )
        assertEquals(ConsolidatedVerificationStatus.INVALID, qr.correctionHistory.originalReport.overallStatus)
        assertEquals(ConsolidatedVerificationStatus.VERIFIED, qr.verificationReport.overallStatus)
        assertEquals(listOf("12 * 8 + 8 = 104"), qr.question.steps)
        assertSame(lastParsed, presentedParsed)
        assertSame(qr.verificationReport, presentedReport)
    }

    @Test
    fun test04_guidedGenerationFailure_neverProducesFalseSuccessTrace_andPreservesDraft() = runTest {
        val draft = Phase9Fixtures.paperOf(
            subject = "Mathematics",
            questionType = "mathematics",
            questionText = "Evaluate 12 * 8 + 4.",
            finalAnswer = "100",
            steps = listOf("12 * 8 + 4 = 100"),
        )
        val gateway = CapturingGuidedGateway(
            onExtract = { Result.success(draft) },
            onGuided = { Result.failure(IllegalStateException("Simulated guided timeout")) },
        )

        val result = SmartPaperPipelineCoordinator(solver = gateway)
            .execute(Phase9Fixtures.tinyBitmap(), PreferredLanguage.ENGLISH)
            .getOrThrow()

        assertFalse(result.trace.guidedPassExecuted)
        assertEquals(PipelineStage.GUIDED_SOLUTION_GENERATION, result.trace.failedStage)
        val guidedRecord = result.trace.stages.first { it.stage == PipelineStage.GUIDED_SOLUTION_GENERATION }
        assertEquals(PipelineStageStatus.FAILED, guidedRecord.status)
        assertEquals("IllegalStateException", guidedRecord.reason)
        // Initial extracted draft is preserved (no silent data loss)
        assertEquals("100", result.questionResults.single().question.finalAnswer)
    }

    @Test
    fun test05_insufficientOrUnreadableInput_doesNotInvokeGuidedGeminiCall() = runTest {
        val unreadable = VisualUnderstandingResult(
            status = VisualValidationStatus.VERIFIED_WITH_UNCERTAINTY,
            overallUncertainty = VisualUncertaintyLevel.UNREADABLE,
            canProceedWithReliableData = false,
            imageAccuracyIndependentlyVerified = false,
            uncertaintyWarnings = listOf("Heavily blurred."),
            summaryMessage = "Unreadable image.",
        )
        val paper = Phase9Fixtures.paperOf(
            subject = "Mathematics",
            questionText = "Blurry unreadable question",
            finalAnswer = "Unable to read reliably",
            steps = listOf("Input blurred"),
            visualResult = unreadable,
            imageQuality = Phase9Fixtures.lowQualityAssessment(),
        )
        val gateway = CapturingGuidedGateway(
            onExtract = { Result.success(paper) },
            onGuided = { error("Unreadable input must NOT invoke guided generation") },
        )

        val result = SmartPaperPipelineCoordinator(solver = gateway)
            .execute(Phase9Fixtures.tinyBitmap(), PreferredLanguage.ENGLISH)
            .getOrThrow()

        assertEquals(0, gateway.guidedCalls.get())
        assertEquals(1, result.trace.geminiCallCount)
        assertFalse(result.trace.guidedPassExecuted)
        assertEquals(ConsolidatedVerificationStatus.INSUFFICIENT_DATA, result.questionResults.single().verificationReport.overallStatus)
        assertFalse(result.questionResults.single().verificationReport.canClaimIndependentlyVerified)
    }

    @Test
    fun test06_domainIntelligenceAndDecomposition_reachGuidedRequest() = runTest {
        val mixedPaper = Phase9Fixtures.paperOf(
            subject = "General Academic",
            questionText = "(a) Compute force F = m * a for m = 5 kg and a = 4 m/s^2. (b) Write a Python function to compute force and print the result.",
            finalAnswer = "F = 20 N",
            steps = listOf("F = 5 * 4 = 20 N", "def force(m, a): return m * a"),
        )
        val gateway = CapturingGuidedGateway(
            onExtract = { Result.success(mixedPaper) },
            onGuided = { Result.success(mixedPaper) },
        )

        val result = SmartPaperPipelineCoordinator(solver = gateway)
            .execute(Phase9Fixtures.tinyBitmap(), PreferredLanguage.ENGLISH)
            .getOrThrow()

        val g = gateway.capturedGuidance
        assertNotNull(g)
        val qg = g!!.questions.single()
        assertTrue(qg.selectedMethodologies.isNotEmpty())
        assertTrue(qg.subproblems.size >= 2)
        assertTrue(qg.triggerReasons.contains("decomposed_problem"))
        assertTrue(result.trace.guidedPassExecuted)
        assertTrue(result.trace.domainEnginesUsed.size >= 2)
    }

    @Test
    fun test07_multiQuestionPaper_preservesUnmatchedQuestionsVerbatim() = runTest {
        val q1Draft = SolvedQuestion(
            number = "Q1",
            questionType = "mathematics",
            questionText = "Evaluate 12 * 8 + 4.",
            finalAnswer = "99",
            steps = listOf("Draft: 99"),
        )
        val q2Draft = SolvedQuestion(
            number = "Q2",
            questionType = "theoretical",
            questionText = "Explain what encapsulation means in object-oriented design.",
            finalAnswer = "Hiding internal state behind a public interface.",
            steps = listOf("Use private fields and public methods."),
        )
        val draftPaper = PaperSolutionResult(
            title = "Two Question Paper",
            subject = "General",
            detectedLanguage = PreferredLanguage.ENGLISH,
            questions = listOf(q1Draft, q2Draft),
            modelUsed = "fake-extract",
        )
        val guidedOnlyQ1 = PaperSolutionResult(
            title = "Two Question Paper",
            subject = "General",
            detectedLanguage = PreferredLanguage.ENGLISH,
            questions = listOf(
                q1Draft.copy(finalAnswer = "100", steps = listOf("12 * 8 + 4 = 100")),
            ),
            modelUsed = "fake-guided",
        )

        val gateway = CapturingGuidedGateway(
            onExtract = { Result.success(draftPaper) },
            onGuided = { Result.success(guidedOnlyQ1) },
        )

        val result = SmartPaperPipelineCoordinator(solver = gateway)
            .execute(Phase9Fixtures.tinyBitmap(), PreferredLanguage.ENGLISH)
            .getOrThrow()

        assertEquals(2, result.questionResults.size)
        assertEquals("100", result.questionResults[0].question.finalAnswer)
        assertEquals("Hiding internal state behind a public interface.", result.questionResults[1].question.finalAnswer)
        assertTrue(result.questionResults.all { it.presentationPlan.integrityReport.isValid })
    }

    @Test
    fun test08_guidedPassChangingQuestionAndDomain_reOrchestratesDeterministicallyWithZeroExtraGeminiCalls() = runTest {
        var verifiedDomain: AcademicDomain? = null
        val draftPaper = Phase9Fixtures.paperOf(
            subject = "Mathematics",
            questionType = "mathematics",
            questionText = "Evaluate 12 * 8 + 4.",
            finalAnswer = "100",
            steps = listOf("Draft: 12 * 8 + 4 = 100"),
        )
        val guidedChangedToPython = Phase9Fixtures.paperOf(
            subject = "Computer Science",
            questionType = "programming",
            questionText = "Write a Python function add(a, b) that returns a + b.",
            finalAnswer = "def add(a, b): return a + b",
            steps = listOf("Define add(a, b) returning the sum of a and b."),
            blocksJson = """[{"type":"code","language":"python","title":"add function","code":"def add(a, b):\n    return a + b"}]""",
        )

        val gateway = CapturingGuidedGateway(
            onExtract = { Result.success(draftPaper) },
            onGuided = { Result.success(guidedChangedToPython) },
        )
        val verRegistry = DefaultDomainVerifierRegistryFactory.createDefault().apply {
            register(observerVerifier { ctx ->
                verifiedDomain = ctx.understanding.primaryDomain
            })
        }

        val result = SmartPaperPipelineCoordinator(
            solver = gateway,
            verificationCoordinator = VerificationCoordinator(
                engine = UniversalVerificationEngine(verifierRegistry = verRegistry),
                correctionEngine = BoundedSelfCorrectionEngine(),
            ),
        ).execute(Phase9Fixtures.tinyBitmap(), PreferredLanguage.ENGLISH).getOrThrow()

        assertEquals(1, gateway.extractCalls.get())
        assertEquals(1, gateway.guidedCalls.get())
        assertEquals(2, result.trace.geminiCallCount)
        assertTrue(result.trace.guidedPassExecuted)

        val reOrchRecords = result.trace.stages.filter {
            it.stage == PipelineStage.AUTONOMOUS_ORCHESTRATION &&
                it.reason.contains("reorchestrated_after_guided")
        }
        assertEquals(1, reOrchRecords.size)
        assertEquals(AcademicDomain.PYTHON, verifiedDomain)
        assertEquals(listOf(AcademicDomain.PYTHON.key), result.trace.primaryDomains)
    }
}
