package com.example

import com.example.ai.PaperSolutionResult
import com.example.data.PreferredLanguage
import com.example.data.SolvedQuestion
import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.ConsolidatedVerificationStatus
import com.example.pipeline.PipelineStage
import com.example.pipeline.PipelineStageStatus
import com.example.pipeline.SmartPaperPipelineCoordinator
import com.example.presentation.AdaptivePresentationEngine
import com.example.presentation.DefaultDomainPresentationRegistryFactory
import com.example.presentation.DomainPresentationAdapter
import com.example.presentation.DomainPresentationRegistry
import com.example.presentation.PresentationContext
import com.example.presentation.PresentationProfile
import com.example.presentation.PresentationSectionRole
import com.example.presentation.PresentationStyle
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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Focused Phase 9 runtime integration audit tests verifying actual production execution order,
 * instrumented invocation counts, Gemini-output propagation, correction/re-verification ordering,
 * parser/presentation identity reuse, and accurate PipelineTrace statuses using real engines
 * instrumented via their pluggable registry contracts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase9RuntimeOrderAuditTest {

    private fun recordingVerifier(onEnter: (VerificationContext) -> Unit): DomainVerifier =
        object : DomainVerifier {
            override val verifierId = "audit_spy_verifier"
            override val displayName = "Audit Spy Verifier"
            override val supportedDomains = AcademicDomain.entries.toSet()
            override fun isApplicable(context: VerificationContext): Boolean {
                onEnter(context)
                return false // Observe only; do not alter real verification outcome
            }
            override fun verify(context: VerificationContext): DomainVerifierResult =
                error("Observer verifier must not be invoked")
        }

    private fun recordingPresentationRegistry(onEnter: (PresentationContext) -> Unit): DomainPresentationRegistry {
        val defaults = DefaultDomainPresentationRegistryFactory.createDefault()
        val recorded = java.util.concurrent.atomic.AtomicBoolean(false)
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
    fun audit01_actualCoordinatorOrder_noCorrection_singleParseAndSameInstanceToPresentation() = runTest {
        val events = mutableListOf<String>()
        var solverCalls = 0
        var parseCalls = 0
        var verifyCalls = 0
        var presentCalls = 0
        var lastParsedFromParser: ParsedSolution? = null
        var parsedReceivedByPresentation: ParsedSolution? = null
        var verifiedFinalAnswer: String? = null
        var presentationFinalAnswer: String? = null

        val paper = Phase9Fixtures.paperOf(
            subject = "Mathematics",
            questionType = "mathematics",
            questionText = "Evaluate 12 * 8 + 4.",
            finalAnswer = "100",
            steps = listOf("12 * 8 = 96", "96 + 4 = 100"),
            blocksJson = """[{"type":"formula","latex":"12 \\times 8 + 4 = 100"}]""",
        )

        val verRegistry = DefaultDomainVerifierRegistryFactory.createDefault().apply {
            register(recordingVerifier { ctx ->
                verifyCalls++
                verifiedFinalAnswer = ctx.solution.finalAnswer
                events.add("verify_pass_${ctx.attemptNumber}:${ctx.solution.finalAnswer}")
            })
        }
        val presRegistry = recordingPresentationRegistry { ctx ->
            presentCalls++
            parsedReceivedByPresentation = ctx.parsedSolution
            presentationFinalAnswer = ctx.question.finalAnswer
            events.add("present:${ctx.verificationReport?.overallStatus?.key}")
        }

        val coordinator = SmartPaperPipelineCoordinator(
            solver = FakePaperSolverGateway { _, _, _ ->
                solverCalls++
                events.add("solver")
                Result.success(paper)
            },
            verificationCoordinator = VerificationCoordinator(
                engine = UniversalVerificationEngine(verifierRegistry = verRegistry),
            ),
            presentationEngine = AdaptivePresentationEngine(registry = presRegistry),
            solutionParser = { q ->
                parseCalls++
                events.add("parse_$parseCalls:${q.finalAnswer}")
                AdaptiveSolutionParser.parse(q.blocksJson, q.steps, q.finalAnswer, q.questionText, q.questionType)
                    .also { lastParsedFromParser = it }
            },
        )

        val result = coordinator.execute(Phase9Fixtures.tinyBitmap(), PreferredLanguage.ENGLISH).getOrThrow()

        assertEquals(1, solverCalls)
        assertEquals(1, parseCalls)
        assertEquals(1, verifyCalls)
        assertEquals(1, presentCalls)
        assertEquals(listOf("solver", "parse_1:100", "verify_pass_0:100", "present:verified"), events)
        assertEquals("100", verifiedFinalAnswer)
        assertEquals("100", presentationFinalAnswer)
        assertSame(lastParsedFromParser, parsedReceivedByPresentation)
        assertSame(lastParsedFromParser, result.questionResults.single().parsedSolution)
        // imageQuality was null on the fake result -> IMAGE_PROCESSING must NOT falsely report EXECUTED
        val imgRecord = result.trace.stages.first { it.stage == PipelineStage.IMAGE_PROCESSING }
        assertEquals(PipelineStageStatus.SKIPPED, imgRecord.status)
    }

    @Test
    fun audit02_correctionSequence_verifiesOriginal_corrects_reVerifies_reParses_andPresentsFreshState() = runTest {
        val events = mutableListOf<String>()
        var verifyCalls = 0
        var parseCalls = 0
        var presentedReport: VerificationReport? = null
        var presentedSteps: List<String> = emptyList()
        var presentedParsed: ParsedSolution? = null
        var lastParsed: ParsedSolution? = null

        val wrongPaper = Phase9Fixtures.paperOf(
            subject = "Mathematics",
            questionType = "mathematics",
            questionText = "Evaluate 12 * 8 + 8.",
            finalAnswer = "100",
            steps = listOf("12 * 8 + 8 = 100"),
        )

        val verRegistry = DefaultDomainVerifierRegistryFactory.createDefault().apply {
            register(recordingVerifier { ctx ->
                verifyCalls++
                events.add("verify_${ctx.attemptNumber}:${ctx.solution.steps.joinToString("|")}")
            })
        }
        val presRegistry = recordingPresentationRegistry { ctx ->
            presentedReport = ctx.verificationReport
            presentedSteps = ctx.question.steps
            presentedParsed = ctx.parsedSolution
            events.add("present:${ctx.verificationReport?.overallStatus?.key}")
        }

        val coordinator = SmartPaperPipelineCoordinator(
            solver = FakePaperSolverGateway { _, _, _ ->
                events.add("solver")
                Result.success(wrongPaper)
            },
            verificationCoordinator = VerificationCoordinator(
                engine = UniversalVerificationEngine(verifierRegistry = verRegistry),
                correctionEngine = BoundedSelfCorrectionEngine(),
            ),
            presentationEngine = AdaptivePresentationEngine(registry = presRegistry),
            verificationPolicy = VerificationPolicy(maxCorrectionAttempts = 1),
            solutionParser = { q ->
                parseCalls++
                events.add("parse_$parseCalls:${q.steps.joinToString("|")}")
                AdaptiveSolutionParser.parse(q.blocksJson, q.steps, q.finalAnswer, q.questionText, q.questionType)
                    .also { lastParsed = it }
            },
        )

        val result = coordinator.execute(Phase9Fixtures.tinyBitmap(), PreferredLanguage.ENGLISH).getOrThrow()
        val qr = result.questionResults.single()

        assertEquals(2, verifyCalls)
        assertEquals(2, parseCalls)
        assertEquals(
            listOf(
                "solver",
                "parse_1:12 * 8 + 8 = 100",
                "verify_0:12 * 8 + 8 = 100",
                "verify_1:12 * 8 + 8 = 104",
                "parse_2:12 * 8 + 8 = 104",
                "present:verified",
            ),
            events,
        )
        // Original solution & report preserved
        assertEquals(listOf("12 * 8 + 8 = 100"), qr.correctionHistory.originalSolution.steps)
        assertEquals(ConsolidatedVerificationStatus.INVALID, qr.correctionHistory.originalReport.overallStatus)
        // Presented solution & report reflect the fresh post-correction state (no stale state)
        assertEquals(listOf("12 * 8 + 8 = 104"), presentedSteps)
        assertEquals(ConsolidatedVerificationStatus.VERIFIED, presentedReport?.overallStatus)
        assertSame(lastParsed, presentedParsed)
        assertSame(qr.verificationReport, presentedReport)
    }

    @Test
    fun audit03_solverFailure_returnsFailureWithoutSuccessfulPipelineTrace() = runTest {
        val coordinator = SmartPaperPipelineCoordinator(
            solver = FakePaperSolverGateway { _, _, _ ->
                Result.failure(IllegalStateException("Simulated failure"))
            },
        )
        val res = coordinator.execute(Phase9Fixtures.tinyBitmap(), PreferredLanguage.ENGLISH)
        assertTrue(res.isFailure)
    }

    @Test
    fun audit04_multiQuestionTrace_doesNotLeakToolExecutionStatusAcrossQuestions() = runTest {
        val q0UsesTool = SolvedQuestion(
            number = "Q1",
            questionType = "mathematics",
            questionText = "Evaluate 12 * 8 + 4.",
            finalAnswer = "100",
            steps = listOf("12 * 8 + 4 = 100"),
        )
        val q1NoTool = SolvedQuestion(
            number = "Q2",
            questionType = "theoretical",
            questionText = "Explain what encapsulation means in object-oriented design.",
            finalAnswer = "Hiding internal object state behind a controlled public interface.",
            steps = listOf("Define private state and public accessors."),
        )
        val paper = PaperSolutionResult(
            title = "Mixed Paper",
            subject = "General",
            detectedLanguage = PreferredLanguage.ENGLISH,
            questions = listOf(q0UsesTool, q1NoTool),
            modelUsed = "fake-model",
            imageQuality = Phase9Fixtures.lowQualityAssessment(),
        )

        val res = SmartPaperPipelineCoordinator(
            solver = FakePaperSolverGateway { _, _, _ -> Result.success(paper) },
        ).execute(Phase9Fixtures.tinyBitmap(), PreferredLanguage.ENGLISH).getOrThrow()

        val imgRecord = res.trace.stages.first { it.stage == PipelineStage.IMAGE_PROCESSING }
        assertEquals(PipelineStageStatus.EXECUTED, imgRecord.status)

        val q1ToolRecord = res.trace.stages.first {
            it.stage == PipelineStage.TOOL_SELECTION_AND_EXECUTION && it.questionIndex == 1
        }
        assertFalse(
            "Trace must never report EXECUTED with zero recorded tools/statuses",
            q1ToolRecord.status == PipelineStageStatus.EXECUTED &&
                q1ToolRecord.reason == "tools_recorded=0;status_count=0",
        )
        if (q1ToolRecord.reason == "tools_recorded=0;status_count=0") {
            assertEquals(PipelineStageStatus.SKIPPED, q1ToolRecord.status)
        }
    }
}
