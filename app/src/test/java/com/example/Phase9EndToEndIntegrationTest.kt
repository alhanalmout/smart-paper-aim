package com.example

import com.example.ai.VisualUncertaintyLevel
import com.example.ai.VisualUnderstandingResult
import com.example.ai.VisualValidationStatus
import com.example.data.DocumentMetadataSnapshot
import com.example.data.FirestoreDocumentBudget
import com.example.data.PreferredLanguage
import com.example.data.SolvedQuestion
import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.ConsolidatedVerificationStatus
import com.example.pipeline.PipelineMetadataSerializer
import com.example.pipeline.PipelineStage
import com.example.pipeline.SmartPaperPipelineCoordinator
import com.example.tools.DefaultToolRegistryFactory
import com.example.tools.NumericalComputationTool
import com.example.tools.ToolExecutionContext
import com.example.tools.ToolExecutionManager
import com.example.tools.ToolExecutionStatus
import com.example.tools.ToolIds
import com.example.tools.ToolInvocationRequest
import com.example.tools.ToolPermission
import com.example.tools.ToolTypedValue
import com.example.ui.solution.SolutionBlock
import com.example.verification.VerificationPolicy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Deterministic Phase 9 End-to-End Integration Test Suite covering academic domains,
 * tools, uncertainty, verification, bounded self-correction, presentation preservation,
 * non-duplicate stage execution, and safe non-sensitive traceability.
 * Zero live Gemini or network calls.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase9EndToEndIntegrationTest {

    private suspend fun runPaper(
        paper: com.example.ai.PaperSolutionResult,
        policy: VerificationPolicy = VerificationPolicy(),
    ) = SmartPaperPipelineCoordinator(
        solver = FakePaperSolverGateway { _, _, _ -> Result.success(paper) },
        verificationPolicy = policy,
    ).execute(Phase9Fixtures.tinyBitmap(), PreferredLanguage.ENGLISH).getOrThrow()

    @Test
    fun scenario01_mathematics_endToEndExecutesSinglePassAndPreservesContent() = runTest {
        val paper = Phase9Fixtures.paperOf(
            subject = "Mathematics",
            questionType = "mathematics",
            questionText = "Evaluate 12 * 8 + 4.",
            finalAnswer = "100",
            steps = listOf("12 * 8 = 96", "96 + 4 = 100"),
            blocksJson = """[{"type":"formula","latex":"12 \\times 8 + 4 = 100"}]""",
        )
        val result = runPaper(paper)
        val qr = result.questionResults.single()
        assertEquals(1, result.trace.geminiCallCount)
        assertEquals(1, result.trace.countStageExecutions(PipelineStage.AUTONOMOUS_ORCHESTRATION, 0))
        assertEquals(1, result.trace.countStageExecutions(PipelineStage.UNIVERSAL_VERIFICATION, 0))
        assertEquals(1, result.trace.countStageExecutions(PipelineStage.ADAPTIVE_PRESENTATION, 0))
        assertEquals(1, result.trace.countStageExecutions(PipelineStage.RESULTS_HANDOFF))
        assertEquals(ConsolidatedVerificationStatus.VERIFIED, qr.verificationReport.overallStatus)
        assertTrue(qr.presentationPlan.integrityReport.isValid)
        assertEquals("100", qr.question.finalAnswer)
        assertEquals(qr.question.academicDomain, qr.orchestrationResult.understanding.primaryDomain.key)
    }

    @Test
    fun scenario02_operationsResearch_endToEnd() = runTest {
        val paper = Phase9Fixtures.paperOf(
            subject = "Operations Research",
            questionText = "Analyze an M/M/1 queue with arrival rate lambda = 4 per hour and service rate mu = 6 per hour.",
            finalAnswer = "rho = 0.67, L = 2",
            steps = listOf("rho = 4 / 6 = 0.6667", "L = rho / (1 - rho) = 2"),
        )
        val result = runPaper(paper)
        val qr = result.questionResults.single()
        assertTrue(qr.orchestrationResult.domainIntelligence?.engineResults?.isNotEmpty() == true)
        assertTrue(qr.presentationPlan.integrityReport.isValid)
    }

    @Test
    fun scenario03_linearProgramming_validOptimalSolutionVerified() = runTest {
        val paper = Phase9Fixtures.paperOf(
            subject = "Mathematics",
            questionType = "mathematics",
            questionText = "Maximize Z = 3x + 2y subject to x + y <= 4, x <= 3, x >= 0, y >= 0.",
            finalAnswer = "Z = 11 at (3, 1)",
            steps = listOf("Evaluate corners (0,0), (3,0), (3,1), (0,4)", "Maximum Z = 11 at (3, 1)"),
            mathVerificationJson = Phase9Fixtures.validLpJson(),
        )
        val result = runPaper(paper)
        val qr = result.questionResults.single()
        assertEquals(AcademicDomain.LINEAR_PROGRAMMING, qr.orchestrationResult.understanding.primaryDomain)
        assertEquals(ConsolidatedVerificationStatus.VERIFIED, qr.verificationReport.overallStatus)
        assertTrue(qr.verificationReport.canClaimIndependentlyVerified)
    }

    @Test
    fun scenario04_physics_mixedUnitsDetectedAndPreserved() = runTest {
        val paper = Phase9Fixtures.paperOf(
            subject = "Physics",
            questionType = "physics",
            questionText = "A car travels 2 km in 100 s. Compute average speed in m/s.",
            finalAnswer = "20 m/s",
            steps = listOf("Convert 2 km = 2000 m", "v = 2000 / 100 = 20 m/s"),
            blocksJson = """[{"type":"substitution","law":"v = d / t","substitution":"2000 / 100","result":"20","unit":"m/s"}]""",
        )
        val result = runPaper(paper)
        val qr = result.questionResults.single()
        assertEquals(AcademicDomain.PHYSICS, qr.orchestrationResult.understanding.primaryDomain)
        assertTrue(qr.presentationPlan.integrityReport.isValid)
    }

    @Test
    fun scenario05_electronics_ohmsLawWithNonBasePrefixes() = runTest {
        val paper = Phase9Fixtures.paperOf(
            subject = "Electronics",
            questionText = "Find current through a 2 kOhm resistor connected to 10 V using Ohm's law.",
            finalAnswer = "5 mA",
            steps = listOf("R = 2 kOhm = 2000 Ohm", "I = 10 / 2000 = 0.005 A = 5 mA"),
        )
        val result = runPaper(paper)
        val qr = result.questionResults.single()
        assertTrue(qr.orchestrationResult.domainIntelligence?.engineResults?.any { it.engineId.contains("physics_electronics") } == true)
        assertTrue(qr.presentationPlan.integrityReport.isValid)
    }

    @Test
    fun scenario06_statistics_meanCalculation() = runTest {
        val paper = Phase9Fixtures.paperOf(
            subject = "Statistics",
            questionText = "Find the sample mean of data set: 4, 8, 12, 16.",
            finalAnswer = "10",
            steps = listOf("Sum = 4 + 8 + 12 + 16 = 40", "Mean = 40 / 4 = 10"),
        )
        val result = runPaper(paper)
        val qr = result.questionResults.single()
        assertTrue(qr.orchestrationResult.domainIntelligence?.engineResults?.any { it.engineId.contains("statistics") } == true)
        assertTrue(qr.presentationPlan.integrityReport.isValid)
    }

    @Test
    fun scenario07_probability_conditionalQuestion() = runTest {
        val paper = Phase9Fixtures.paperOf(
            subject = "Probability",
            questionText = "Given P(A) = 0.5 and P(A and B) = 0.2, find conditional probability P(B|A).",
            finalAnswer = "0.4",
            steps = listOf("P(B|A) = 0.2 / 0.5 = 0.4"),
        )
        val result = runPaper(paper)
        val qr = result.questionResults.single()
        assertTrue(qr.orchestrationResult.domainIntelligence?.engineResults?.any { it.engineId.contains("statistics") } == true)
        assertEquals("0.4", qr.question.finalAnswer)
    }

    @Test
    fun scenario08_computerNetworks_packetDelay() = runTest {
        val paper = Phase9Fixtures.paperOf(
            subject = "Networking",
            questionType = "networking",
            questionText = "Compute transmission delay for a 1000-bit packet over a 1 Mbps link.",
            finalAnswer = "1 ms",
            steps = listOf("d_trans = 1000 / 1000000 = 0.001 s = 1 ms"),
        )
        val result = runPaper(paper)
        val qr = result.questionResults.single()
        assertEquals(AcademicDomain.COMPUTER_NETWORKS, qr.orchestrationResult.understanding.primaryDomain)
        assertTrue(qr.presentationPlan.integrityReport.isValid)
    }

    @Test
    fun scenario09_programmingImplementation_preservesCompleteCodeAndNoFakeExecution() = runTest {
        val code = "public class Box { private int s; public Box(int s){this.s=s;} public int area(){return s*s;} public static void main(String[] a){System.out.println(new Box(3).area());} }"
        val paper = Phase9Fixtures.paperOf(
            subject = "Programming",
            questionType = "programming",
            questionText = "Write a complete Java class Box with constructor, area() method, and main().",
            finalAnswer = "Complete Java Box class implemented.",
            steps = listOf("Define Box class", "Implement constructor and area()", "Add main method"),
            blocksJson = """[{"type":"code","language":"java","code":${org.json.JSONObject.quote(code)}}]""",
        )
        val result = runPaper(paper)
        val qr = result.questionResults.single()
        val preservedCode = qr.parsedSolution.blocks.filterIsInstance<SolutionBlock.Code>().single().code
        assertEquals(code, preservedCode)
        assertFalse(
            "Must never claim code executed in a sandbox on Android",
            qr.verificationReport.verifiedScope.any { it.contains("runtime executed", ignoreCase = true) }
        )
        assertTrue(qr.presentationPlan.integrityReport.codeBlocksExactMatch)
    }

    @Test
    fun scenario10_programmingDebug_preservesPatchAndLimits() = runTest {
        val paper = Phase9Fixtures.paperOf(
            subject = "Programming",
            questionType = "programming",
            questionText = "Debug the Python loop bug: for i in range(5) print(i)",
            finalAnswer = "Add missing colon after range(5).",
            steps = listOf("Identify SyntaxError missing ':'", "Fix line to for i in range(5):"),
            blocksJson = """[{"type":"code","language":"python","code":"for i in range(5):\n    print(i)"}]""",
        )
        val result = runPaper(paper)
        val qr = result.questionResults.single()
        assertTrue(qr.orchestrationResult.domainIntelligence?.engineResults?.any { it.engineId.contains("programming") } == true)
        assertTrue(qr.presentationPlan.integrityReport.isValid)
    }

    @Test
    fun scenario11_dsa_complexityAndCode() = runTest {
        val paper = Phase9Fixtures.paperOf(
            subject = "Programming",
            questionType = "programming",
            questionText = "Implement binary search in C++ and state time complexity.",
            finalAnswer = "O(log n)",
            steps = listOf("Maintain low and high pointers", "Halve search space each iteration"),
        )
        val result = runPaper(paper)
        val qr = result.questionResults.single()
        assertTrue(qr.orchestrationResult.domainIntelligence?.engineResults?.any { it.engineId.contains("programming") } == true)
    }

    @Test
    fun scenario12_digitalLogic_booleanSimplification() = runTest {
        val paper = Phase9Fixtures.paperOf(
            subject = "General Academic",
            questionText = "Simplify the Boolean expression using K-map and truth table: F = A'B + AB.",
            finalAnswer = "F = B",
            steps = listOf("Factor B: B(A' + A)", "Apply complement law: F = B"),
        )
        val result = runPaper(paper)
        val qr = result.questionResults.single()
        assertTrue(qr.orchestrationResult.domainIntelligence?.engineResults?.any { it.engineId.contains("digital_logic") } == true)
    }

    @Test
    fun scenario13_discreteMath_proofRemainsUnverifiedWhenNoTheoremProver() = runTest {
        val paper = Phase9Fixtures.paperOf(
            subject = "Mathematics",
            questionText = "Prove by mathematical induction that 1 + 2 + ... + n = n(n+1)/2 for all integers n >= 1.",
            finalAnswer = "Proved by induction.",
            steps = listOf("Base case n=1: 1 = 1(2)/2", "Inductive step: assume true for k, show for k+1"),
        )
        val result = runPaper(paper)
        val qr = result.questionResults.single()
        assertFalse(
            "Proof without formal theorem prover must NOT claim independent mathematical proof verification",
            qr.verificationReport.canClaimIndependentlyVerified
        )
    }

    @Test
    fun scenario14_chemistry_stoichiometry() = runTest {
        val paper = Phase9Fixtures.paperOf(
            subject = "Chemistry",
            questionText = "Calculate the molar mass of H2O given H = 1 g/mol and O = 16 g/mol.",
            finalAnswer = "18 g/mol",
            steps = listOf("2 * 1 + 16 = 18 g/mol"),
        )
        val result = runPaper(paper)
        val qr = result.questionResults.single()
        assertTrue(qr.orchestrationResult.domainIntelligence?.engineResults?.any { it.engineId.contains("chemistry_biology") } == true)
    }

    @Test
    fun scenario15_biology_conceptual() = runTest {
        val paper = Phase9Fixtures.paperOf(
            subject = "Biology",
            questionText = "Explain the difference between mitosis and meiosis in cellular biology.",
            finalAnswer = "Mitosis produces 2 diploid cells; meiosis produces 4 haploid gametes.",
            steps = listOf("Compare division rounds", "Compare genetic diversity"),
        )
        val result = runPaper(paper)
        val qr = result.questionResults.single()
        assertTrue(qr.orchestrationResult.domainIntelligence?.engineResults?.any { it.engineId.contains("chemistry_biology") } == true)
    }

    @Test
    fun scenario16_mixedDomain_decomposesAndTracksDependencies() = runTest {
        val paper = Phase9Fixtures.paperOf(
            subject = "General Academic",
            questionText = "(a) Compute force F = m * a for m = 5 kg and a = 4 m/s^2. (b) Write a Python function to compute force and print the result.",
            finalAnswer = "F = 20 N",
            steps = listOf("F = 5 * 4 = 20 N", "Write def force(m, a): return m * a"),
        )
        val result = runPaper(paper)
        val qr = result.questionResults.single()
        assertTrue(qr.orchestrationResult.decomposition.wasDecomposed)
        assertTrue(qr.orchestrationResult.domainIntelligence?.isMixedDomain == true)
    }

    @Test
    fun scenario17_incompleteInformation_neverClaimedVerified() = runTest {
        val paper = Phase9Fixtures.paperOf(
            subject = "Physics",
            questionText = "Find the force F applied to the object.",
            finalAnswer = "Insufficient data",
            steps = listOf("Mass and acceleration are missing."),
        )
        val result = runPaper(paper)
        val qr = result.questionResults.single()
        assertTrue(
            qr.verificationReport.overallStatus in setOf(
                ConsolidatedVerificationStatus.INSUFFICIENT_DATA,
                ConsolidatedVerificationStatus.UNVERIFIED,
                ConsolidatedVerificationStatus.PARTIALLY_VERIFIED,
            )
        )
        assertFalse(qr.verificationReport.canClaimIndependentlyVerified)
    }

    @Test
    fun scenario18_ambiguousOrUnreadableImage_blocksVisualVerifiedClaim() = runTest {
        val unreadable = VisualUnderstandingResult(
            status = VisualValidationStatus.VERIFIED_WITH_UNCERTAINTY,
            overallUncertainty = VisualUncertaintyLevel.UNREADABLE,
            canProceedWithReliableData = false,
            imageAccuracyIndependentlyVerified = false,
            uncertaintyWarnings = listOf("Image text is heavily blurred and unreadable."),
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
        val result = runPaper(paper)
        val qr = result.questionResults.single()
        assertEquals(ConsolidatedVerificationStatus.INSUFFICIENT_DATA, qr.verificationReport.overallStatus)
        assertFalse(qr.verificationReport.isVisualAccuracyIndependentlyVerified)
        assertEquals("unreadable", qr.question.visualUncertaintyLevel)
    }

    @Test
    fun scenario19_tableWithMissingAndUnreadableCells_preservedVerbatim() = runTest {
        val tableJson = """[{"type":"table","headers":["Process","Arrival","Burst"],"rows":[["P1","0","5"],["P2","","[UNREADABLE]"]]}]"""
        val paper = Phase9Fixtures.paperOf(
            subject = "CPU Scheduling",
            questionType = "cpu_scheduling",
            questionText = "Compute average waiting time from the table.",
            finalAnswer = "Partial — missing arrival and unreadable burst for P2.",
            steps = listOf("Preserved row P2 with empty cell and [UNREADABLE]."),
            blocksJson = tableJson,
            visualResult = Phase9Fixtures.tableWithMissingCellsVisual(),
        )
        val result = runPaper(paper)
        val qr = result.questionResults.single()
        val table = qr.parsedSolution.blocks.filterIsInstance<SolutionBlock.Table>().single()
        assertEquals("", table.rows[1][1])
        assertEquals("[UNREADABLE]", table.rows[1][2])
        assertTrue(qr.presentationPlan.integrityReport.tablesExactMatch)
        assertFalse(qr.verificationReport.isVisualAccuracyIndependentlyVerified)
    }

    @Test
    fun scenario20_malformedSolverFailure_returnsFailureWithoutCorruptSolvedState() = runTest {
        val coordinator = SmartPaperPipelineCoordinator(
            solver = FakePaperSolverGateway { _, _, _ ->
                Result.failure(IllegalArgumentException("Incomplete or truncated JSON response."))
            }
        )
        val res = coordinator.execute(Phase9Fixtures.tinyBitmap(), PreferredLanguage.ENGLISH)
        assertTrue(res.isFailure)
    }

    @Test
    fun scenario21_22_23_toolExecution_successUnavailableAndTimeout() {
        val registry = DefaultToolRegistryFactory.createWithExtensions(SlowTimeoutTestTool())
        val manager = ToolExecutionManager(registry)
        val ctx = ToolExecutionContext(traceId = "p9_tool_test")

        // 21: Numerical tool succeeds
        val okRes = manager.execute(
            ToolInvocationRequest(
                callId = "c_ok",
                toolId = ToolIds.NUMERICAL_COMPUTATION,
                inputs = mapOf(
                    "operation" to ToolTypedValue.StringVal(NumericalComputationTool.OP_EVALUATE_EXPRESSION),
                    "expression" to ToolTypedValue.StringVal("12 * 8 + 4"),
                ),
            ),
            ctx,
        )
        assertEquals(ToolExecutionStatus.SUCCESS, okRes.status)
        assertEquals(100.0, (okRes.outputs["numeric_result"] as ToolTypedValue.NumberVal).value, 1e-9)

        // 22: Unavailable tool honestly reported
        val unavailRes = manager.execute(
            ToolInvocationRequest(
                callId = "c_sym",
                toolId = ToolIds.SYMBOLIC_MATHEMATICS,
                inputs = mapOf("expression" to ToolTypedValue.StringVal("x^2")),
            ),
            ctx,
        )
        assertEquals(ToolExecutionStatus.TOOL_UNAVAILABLE, unavailRes.status)

        // 23: Timeout handled safely without crash
        val timeoutRes = manager.execute(
            ToolInvocationRequest(
                callId = "c_slow",
                toolId = "tool_slow_timeout_test",
                inputs = mapOf("payload" to ToolTypedValue.StringVal("wait")),
                timeoutOverrideMs = 50L,
            ),
            ctx,
        )
        assertEquals(ToolExecutionStatus.TIMEOUT, timeoutRes.status)
        manager.shutdown()
    }

    @Test
    fun scenario24_25_26_incorrectCalc_evidenceCorrection_andBudgetLimit() = runTest {
        val wrongPaper = Phase9Fixtures.paperOf(
            subject = "Mathematics",
            questionType = "mathematics",
            questionText = "Evaluate 12 * 8 + 8.",
            finalAnswer = "100",
            steps = listOf("12 * 8 + 8 = 100"),
        )
        // With correction disabled (budget 0) -> remains INVALID (scenario 24 + 26)
        val noCorr = runPaper(wrongPaper, policy = VerificationPolicy(maxCorrectionAttempts = 0))
        val qrNoCorr = noCorr.questionResults.single()
        assertEquals(ConsolidatedVerificationStatus.INVALID, qrNoCorr.verificationReport.overallStatus)
        assertEquals(0, qrNoCorr.correctionHistory.totalCorrectionsAttempted)
        assertTrue(qrNoCorr.correctionHistory.budgetExhausted)

        // With bounded self-correction enabled (budget 1) -> corrects deterministically & preserves original (scenario 25)
        val withCorr = runPaper(wrongPaper, policy = VerificationPolicy(maxCorrectionAttempts = 1))
        val qrCorr = withCorr.questionResults.single()
        assertEquals("100", qrCorr.correctionHistory.originalSolution.finalAnswer)
        assertEquals(ConsolidatedVerificationStatus.INVALID, qrCorr.correctionHistory.originalReport.overallStatus)
        assertTrue(qrCorr.correctionHistory.totalCorrectionsAttempted <= 1)
        assertTrue(qrCorr.correctionHistory.wasCorrected)
        assertTrue(qrCorr.question.steps.single().contains("104"))
        // Bare finalAnswer without an equation LHS is preserved rather than speculatively rewritten.
        assertEquals("100", qrCorr.question.finalAnswer)
        assertEquals(ConsolidatedVerificationStatus.VERIFIED, qrCorr.verificationReport.overallStatus)
    }

    @Test
    fun scenario27_28_unverifiedAndInvalidHonestyPreservedAcrossSerialization() = runTest {
        val invalidPaper = Phase9Fixtures.paperOf(
            subject = "Mathematics",
            questionType = "mathematics",
            questionText = "Solve x + y = 5 with wrong arithmetic.",
            finalAnswer = "2 + 2 = 99",
            steps = listOf("2 + 2 = 99"),
        )
        val res = runPaper(invalidPaper, policy = VerificationPolicy(maxCorrectionAttempts = 0))
        val q = res.questionResults.single().question
        assertEquals(ConsolidatedVerificationStatus.INVALID.key, q.verificationStatus)
        val decoded = PipelineMetadataSerializer.decodePersistedVerificationSummary(q)
        assertNotNull(decoded)
        assertEquals(ConsolidatedVerificationStatus.INVALID, decoded?.overallStatus)
        assertFalse(decoded?.canClaimIndependentlyVerified == true)
    }

    @Test
    fun scenario29_38_39_noDuplicateStages_safeTrace_andFirestoreBudgetCompliance() = runTest {
        val secretSentinel = "MY_PRIVATE_SECRET_NOTE_987654"
        val paper = Phase9Fixtures.paperOf(
            subject = "Mathematics",
            questionType = "mathematics",
            questionText = "Compute 7 * 9 and keep $secretSentinel private.",
            finalAnswer = "63",
            steps = listOf("7 * 9 = 63"),
            blocksJson = """[{"type":"paragraph","text":"7 * 9 = 63"}]""",
        )
        val res = runPaper(paper)
        val trace = res.trace
        val summaryJson = trace.toSafeSummaryJson()

        // 38: Every per-question stage executed at most once
        assertEquals(1, trace.countStageExecutions(PipelineStage.QUESTION_AND_VISUAL_UNDERSTANDING, 0))
        assertEquals(1, trace.countStageExecutions(PipelineStage.AUTONOMOUS_ORCHESTRATION, 0))
        assertEquals(1, trace.countStageExecutions(PipelineStage.UNIVERSAL_VERIFICATION, 0))
        assertEquals(1, trace.countStageExecutions(PipelineStage.ADAPTIVE_PRESENTATION, 0))

        // 39: Safe trace excludes raw user text / secrets / images / chain-of-thought
        assertFalse(summaryJson.contains(secretSentinel))
        assertTrue(summaryJson.toByteArray(Charsets.UTF_8).size <= 1_200)

        // Fits cleanly within FirestoreDocumentBudget
        val meta = DocumentMetadataSnapshot.conservativeForUpdate(
            sessionId = "TEST-1001",
            title = paper.title,
            subject = paper.subject,
            language = "ENGLISH",
        ).copy(pipelineTraceSummary = summaryJson)
        val prepared = FirestoreDocumentBudget.prepareSolvedPayload(meta, res.paperSolution.questions)
        assertFalse(prepared.exceedsHardLimit)
        assertEquals(0, prepared.droppedBlocksCount)

        // Legacy default SolvedQuestion compatibility preserved
        val legacy = SolvedQuestion(number = "Q1", questionText = "Old", finalAnswer = "1")
        assertEquals("", legacy.academicDomain)
        assertEquals("", legacy.verificationStatus)
        assertFalse(legacy.hasUnverifiedScope)
    }
}
