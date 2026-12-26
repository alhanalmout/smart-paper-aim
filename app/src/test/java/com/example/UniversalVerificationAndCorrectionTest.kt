package com.example

import com.example.ai.ExtractedTableSpec
import com.example.ai.LinearProgrammingValidator
import com.example.ai.MathValidationStatus
import com.example.ai.ProgrammingSolutionValidator
import com.example.ai.VisualUncertaintyLevel
import com.example.ai.VisualUnderstandingResult
import com.example.ai.VisualUnderstandingValidator
import com.example.ai.VisualValidationStatus
import com.example.data.SolvedQuestion
import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.AutonomousDecisionEngine
import com.example.orchestrator.ConsolidatedVerificationStatus
import com.example.orchestrator.ProblemInput
import com.example.tools.DefaultToolRegistryFactory
import com.example.tools.RegisteredTool
import com.example.tools.ToolAvailability
import com.example.tools.ToolCategory
import com.example.tools.ToolDescriptor
import com.example.tools.ToolExecutionContext
import com.example.tools.ToolExecutionRequirements
import com.example.tools.ToolExecutionResult
import com.example.tools.ToolExecutionStatus
import com.example.tools.ToolFieldSpec
import com.example.tools.ToolFieldType
import com.example.tools.ToolIds
import com.example.tools.ToolInvocationRequest
import com.example.tools.ToolPermission
import com.example.tools.ToolProvenance
import com.example.tools.ToolRegistry
import com.example.tools.ToolSchema
import com.example.tools.ToolTypedValue
import com.example.verification.CandidateSolution
import com.example.verification.CrossStepConsistencyLayer
import com.example.verification.DefaultDomainVerifierRegistryFactory
import com.example.verification.DomainVerifier
import com.example.verification.DomainVerifierResult
import com.example.verification.EvidenceReliability
import com.example.verification.UniversalVerificationEngine
import com.example.verification.VerificationContext
import com.example.verification.VerificationCoordinator
import com.example.verification.VerificationEvidence
import com.example.verification.VerificationLayer
import com.example.verification.VerificationPolicy
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UniversalVerificationAndCorrectionTest {

    private val coordinator = VerificationCoordinator()
    private val engine = UniversalVerificationEngine()

    // --- 1. Correct numerical solution ---
    @Test
    fun scenario01_correctNumericalSolution_isVerified() {
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Compute 12 * 15 + 7."),
            solution = CandidateSolution(
                questionText = "Compute 12 * 15 + 7.",
                steps = listOf("12 * 15 = 180", "180 + 7 = 187"),
                finalAnswer = "187",
            ),
        )
        val report = engine.verify(ctx)
        assertEquals(ConsolidatedVerificationStatus.VERIFIED, report.overallStatus)
        assertTrue(report.canClaimIndependentlyVerified)
        assertTrue(report.verifiedScope.isNotEmpty())
        assertTrue(report.invalidFindings.isEmpty())
        assertTrue(report.toolProvenance.isNotEmpty())
    }

    // --- 2. Incorrect arithmetic ---
    @Test
    fun scenario02_incorrectArithmetic_isInvalidWithToolEvidence() {
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Calculate 24 * 6 + 10."),
            solution = CandidateSolution(
                questionText = "Calculate 24 * 6 + 10.",
                steps = listOf("24 * 6 = 144", "144 + 10 = 158"),
                finalAnswer = "158",
            ),
        )
        val report = engine.verify(ctx)
        assertEquals(ConsolidatedVerificationStatus.INVALID, report.overallStatus)
        assertFalse(report.canClaimIndependentlyVerified)
        assertTrue(report.claimResults.any { it.status == ConsolidatedVerificationStatus.INVALID && it.expectedValue == "154" })
        assertTrue(report.evidenceList.any { it.layer == VerificationLayer.NUMERICAL && it.independentlyVerified && it.status == ConsolidatedVerificationStatus.INVALID })
    }

    // --- 3. Incorrect intermediate calculation with correct-looking final answer ---
    @Test
    fun scenario03_wrongIntermediateWithCorrectLookingFinal_isInvalid() {
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Calculate (10 + 5) * 4."),
            solution = CandidateSolution(
                questionText = "Calculate (10 + 5) * 4.",
                steps = listOf(
                    "10 + 5 = 18",
                    "15 * 4 = 60",
                ),
                finalAnswer = "60",
            ),
        )
        val report = engine.verify(ctx)
        assertEquals(ConsolidatedVerificationStatus.INVALID, report.overallStatus)
        assertTrue(report.evidenceList.any { it.evidenceId == "ev_xstep_invalid_intermediate" })
        assertTrue(report.stepResults.first().status == ConsolidatedVerificationStatus.INVALID)
    }

    // --- 4. Missing required solution steps (incomplete != incorrect) ---
    @Test
    fun scenario04_missingSolutionSteps_isIncompleteNotInvalid() {
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Calculate 8 * 9 and show your work."),
            solution = CandidateSolution(
                questionText = "Calculate 8 * 9 and show your work.",
                steps = emptyList(),
                finalAnswer = "72",
            ),
        )
        val report = engine.verify(ctx)
        assertTrue(report.overallStatus != ConsolidatedVerificationStatus.INVALID)
        assertTrue(report.overallStatus != ConsolidatedVerificationStatus.VERIFIED)
        assertFalse(report.isComplete)
        assertTrue(report.evidenceList.any { it.evidenceId == "ev_struct_steps_missing" })
    }

    // --- 5. Question-intent mismatch ---
    @Test
    fun scenario05_questionIntentMismatch_codeRequestedButProseOnly_isInvalid() {
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Write a complete C++ program implementing a stack class with push and pop."),
            solution = CandidateSolution(
                questionText = "Write a complete C++ program implementing a stack class with push and pop.",
                steps = listOf("A stack follows Last-In First-Out (LIFO) ordering."),
                finalAnswer = "Use push to insert on top and pop to remove from top.",
            ),
        )
        val report = engine.verify(ctx)
        assertEquals(ConsolidatedVerificationStatus.INVALID, report.overallStatus)
        assertTrue(
            report.evidenceList.any {
                (it.evidenceId == "ev_struct_intent_code_missing" || it.evidenceId == "ev_dom_programming") &&
                    it.status == ConsolidatedVerificationStatus.INVALID
            }
        )
    }

    @Test
    fun scenario05b_questionIntentMismatch_calculationRequestedWithNonNumericAnswer_isInvalid() {
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Calculate the velocity of a car moving 100 m in 5 s."),
            solution = CandidateSolution(
                questionText = "Calculate the velocity of a car moving 100 m in 5 s.",
                steps = listOf("Use v = d / t."),
                finalAnswer = "The car is moving steadily forward.",
            ),
        )
        val report = engine.verify(ctx)
        assertEquals(ConsolidatedVerificationStatus.INVALID, report.overallStatus)
        assertTrue(report.evidenceList.any { it.evidenceId == "ev_struct_intent_numeric_missing" })
    }

    // --- 6. Unit mismatch ---
    @Test
    fun scenario06_crossStepUnitConversionMismatch_isInvalid() {
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Convert 2 km to meters and compute speed over 100 s."),
            solution = CandidateSolution(
                questionText = "Convert 2 km to meters and compute speed over 100 s.",
                steps = listOf(
                    "d = 2 km",
                    "d = 200 m",
                    "200 / 100 = 2",
                ),
                finalAnswer = "2 m/s",
            ),
        )
        val report = engine.verify(ctx)
        assertEquals(ConsolidatedVerificationStatus.INVALID, report.overallStatus)
        assertTrue(report.evidenceList.any { it.evidenceId.startsWith("ev_xstep_unit_conv_") })
    }

    @Test
    fun scenario06b_physicsUnconvertedMixedPrefixes_isInvalid() {
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "A circuit has voltage 12 V and resistance 4 kOhm with current 3 mA. Calculate power dissipated in watts."),
            solution = CandidateSolution(
                questionText = "A circuit has voltage 12 V and resistance 4 kOhm with current 3 mA. Calculate power dissipated in watts.",
                steps = listOf("Multiply voltage by resistance directly."),
                finalAnswer = "48 W",
            ),
        )
        val report = engine.verify(ctx)
        assertEquals(ConsolidatedVerificationStatus.INVALID, report.overallStatus)
        assertTrue(report.evidenceList.any { it.evidenceId == "ev_dom_phys_unit_mix" })
    }

    // --- 7. Missing or ambiguous units ---
    @Test
    fun scenario07_missingUnitsInQuantitativePhysicsAnswer_preventsVerified() {
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "A force of 20 N acts on a mass of 4 kg. Calculate acceleration."),
            solution = CandidateSolution(
                questionText = "A force of 20 N acts on a mass of 4 kg. Calculate acceleration.",
                steps = listOf("20 / 4 = 5"),
                finalAnswer = "5",
            ),
        )
        val report = engine.verify(ctx)
        assertTrue(report.overallStatus != ConsolidatedVerificationStatus.VERIFIED)
        assertTrue(report.evidenceList.any { it.evidenceId == "ev_struct_missing_units" })
    }

    // --- 8. Contradictory assumptions ---
    @Test
    fun scenario08_contradictoryAssumptionsInsideSolution_isInvalid() {
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Compute the variance of a dataset."),
            solution = CandidateSolution(
                questionText = "Compute the variance of a dataset.",
                steps = listOf("Apply variance formula."),
                finalAnswer = "4.0",
                assumptions = listOf("Assume sample variance (n-1)", "Assume population variance (N)"),
            ),
        )
        val report = engine.verify(ctx)
        assertEquals(ConsolidatedVerificationStatus.INVALID, report.overallStatus)
        assertTrue(report.evidenceList.any { it.evidenceId.startsWith("ev_xstep_assumption_conflict_") })
    }

    // --- 9. Invalid constraints (LP infeasible point via Phase 1 LinearProgrammingValidator) ---
    @Test
    fun scenario09_invalidLpConstraintPoint_isRejectedAsInvalid() {
        val lpJson = JSONObject(
            """
            {
              "problemKind": "linear_programming",
              "objective": {
                "sense": "maximize",
                "coefficients": [
                  {"variable": "x1", "coefficient": 2},
                  {"variable": "x2", "coefficient": 3}
                ]
              },
              "constraints": [
                {"label": "C1", "terms": [{"variable": "x1", "coefficient": -3}, {"variable": "x2", "coefficient": 1}], "relation": "<=", "rhs": 1},
                {"label": "C2", "terms": [{"variable": "x1", "coefficient": 4}, {"variable": "x2", "coefficient": 2}], "relation": "<=", "rhs": 20},
                {"label": "C3", "terms": [{"variable": "x1", "coefficient": 4}, {"variable": "x2", "coefficient": -1}], "relation": "<=", "rhs": 10},
                {"label": "C4", "terms": [{"variable": "x1", "coefficient": -1}, {"variable": "x2", "coefficient": 2}], "relation": "<=", "rhs": 5}
              ],
              "assumeNonNegative": true,
              "candidatePoints": [
                {
                  "label": "Claimed Vertex",
                  "role": "optimal",
                  "coordinates": [{"variable": "x1", "value": 4}, {"variable": "x2", "value": 2}],
                  "reportedObjective": 14,
                  "claimedFeasible": true
                }
              ],
              "reportedFinalPoint": {
                "label": "Final Solution",
                "role": "optimal",
                "coordinates": [{"variable": "x1", "value": 4}, {"variable": "x2", "value": 2}],
                "reportedObjective": 14,
                "claimedFeasible": true
              }
            }
            """.trimIndent()
        )
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Maximize Z = 2x1 + 3x2 subject to -3x1 + x2 <= 1, 4x1 + 2x2 <= 20, x1, x2 >= 0."),
            solution = CandidateSolution(
                questionText = "Maximize Z = 2x1 + 3x2 subject to -3x1 + x2 <= 1, 4x1 + 2x2 <= 20, x1, x2 >= 0.",
                steps = listOf("Test point (4, 2) giving Z = 14."),
                finalAnswer = "Optimal at (4, 2) with Z = 14",
            ),
            mathVerificationJson = lpJson,
        )
        val report = engine.verify(ctx)
        assertEquals(ConsolidatedVerificationStatus.INVALID, report.overallStatus)
        assertTrue(report.evidenceList.any { it.evidenceId == "ev_dom_lp" && it.status == ConsolidatedVerificationStatus.INVALID })
    }

    // --- 10. Unsupported methodology ---
    @Test
    fun scenario10_unsupportedMethodology_linearSimplexOnNonlinearProblem_isInvalid() {
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Minimize f(x) = x^2 + 3x + 2 subject to x^2 <= 16."),
            solution = CandidateSolution(
                questionText = "Minimize f(x) = x^2 + 3x + 2 subject to x^2 <= 16.",
                steps = listOf("Set up linear simplex tableau."),
                finalAnswer = "x = -1.5",
                methodologyUsed = "Simplex Method",
            ),
        )
        val report = engine.verify(ctx)
        assertEquals(ConsolidatedVerificationStatus.INVALID, report.overallStatus)
        assertTrue(report.evidenceList.any { it.evidenceId == "ev_method_nonlinear_simplex" })
    }

    @Test
    fun scenario10b_unsupportedMethodology_continuousSimplexOnIlp_isInvalid() {
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Maximize Z = 5x1 + 4x2 subject to x1 + x2 <= 5, x1, x2 >= 0, x1 and x2 must be integer."),
            solution = CandidateSolution(
                questionText = "Maximize Z = 5x1 + 4x2 subject to x1 + x2 <= 5, x1, x2 >= 0, x1 and x2 must be integer.",
                steps = listOf("Run continuous simplex tableau to optimum."),
                finalAnswer = "x1 = 5, x2 = 0, Z = 25",
                methodologyUsed = "Simplex",
            ),
        )
        val report = engine.verify(ctx)
        assertEquals(ConsolidatedVerificationStatus.INVALID, report.overallStatus)
        assertTrue(report.evidenceList.any { it.evidenceId == "ev_method_ilp_simplex" })
    }

    // --- 11. Unavailable verification tools ---
    @Test
    fun scenario11_unavailableNumericalTool_returnsUnverifiedNeverFabricated() {
        val emptyRegistry = ToolRegistry()
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Calculate 17 * 19."),
            solution = CandidateSolution(
                questionText = "Calculate 17 * 19.",
                steps = listOf("17 * 19 = 323"),
                finalAnswer = "323",
            ),
            toolRegistry = emptyRegistry,
        )
        val report = engine.verify(ctx)
        assertEquals(ConsolidatedVerificationStatus.UNVERIFIED, report.overallStatus)
        assertFalse(report.canClaimIndependentlyVerified)
        assertTrue(report.evidenceList.any { it.evidenceId.startsWith("ev_num_unavail_") && it.status == ConsolidatedVerificationStatus.UNVERIFIED })
    }

    // --- 12. Tool execution timeout ---
    @Test
    fun scenario12_toolExecutionTimeout_recordedHonestlyAsUnverified() {
        val slowTool = object : RegisteredTool {
            override val descriptor = ToolDescriptor(
                id = ToolIds.NUMERICAL_COMPUTATION,
                name = "Slow Numerical Stub",
                description = "Test tool simulating timeout.",
                category = ToolCategory.NUMERICAL,
                version = "1.0.0",
                availability = ToolAvailability.AVAILABLE,
                inputSchema = ToolSchema(
                    fields = listOf(
                        ToolFieldSpec("operation", ToolFieldType.STRING, required = true),
                        ToolFieldSpec("expression", ToolFieldType.STRING, required = false),
                    ),
                    allowAdditionalFields = true,
                ),
                outputContract = ToolSchema(
                    fields = listOf(ToolFieldSpec("numeric_result", ToolFieldType.NUMBER, required = false)),
                    allowAdditionalFields = true,
                ),
                requirements = ToolExecutionRequirements(timeoutMs = 50L),
            )

            override fun execute(request: ToolInvocationRequest, context: ToolExecutionContext): ToolExecutionResult {
                Thread.sleep(350L)
                return ToolExecutionResult(
                    callId = request.callId,
                    toolId = descriptor.id,
                    status = ToolExecutionStatus.SUCCESS,
                    outputs = mapOf("numeric_result" to ToolTypedValue.NumberVal(42.0)),
                    summary = "Delayed output",
                    provenance = ToolProvenance(
                        callId = request.callId,
                        toolId = descriptor.id,
                        toolVersion = descriptor.version,
                        category = descriptor.category,
                        executedActually = true,
                        attemptCount = 1,
                        durationMs = 350L,
                    ),
                )
            }
        }
        val registry = ToolRegistry().apply { register(slowTool) }
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Calculate 6 * 7."),
            solution = CandidateSolution(
                questionText = "Calculate 6 * 7.",
                steps = listOf("6 * 7 = 42"),
                finalAnswer = "42",
            ),
            policy = VerificationPolicy(toolTimeoutOverrideMs = 50L),
            toolRegistry = registry,
        )
        val report = engine.verify(ctx)
        assertEquals(ConsolidatedVerificationStatus.UNVERIFIED, report.overallStatus)
        assertTrue(report.limitations.any { it.contains("TIMEOUT", ignoreCase = true) })
        assertTrue(report.evidenceList.any { it.actualResult == ToolExecutionStatus.TIMEOUT.name })
    }

    // --- 13. Tool output validation failure ---
    @Test
    fun scenario13_toolOutputContractViolation_returnsUnverified() {
        val badOutputTool = object : RegisteredTool {
            override val descriptor = ToolDescriptor(
                id = ToolIds.NUMERICAL_COMPUTATION,
                name = "Bad Output Numerical Stub",
                description = "Test tool returning invalid schema output.",
                category = ToolCategory.NUMERICAL,
                version = "1.0.0",
                availability = ToolAvailability.AVAILABLE,
                inputSchema = ToolSchema(
                    fields = listOf(
                        ToolFieldSpec("operation", ToolFieldType.STRING, required = true),
                        ToolFieldSpec("expression", ToolFieldType.STRING, required = false),
                    ),
                    allowAdditionalFields = true,
                ),
                outputContract = ToolSchema(
                    fields = listOf(ToolFieldSpec("numeric_result", ToolFieldType.NUMBER, required = true)),
                    allowAdditionalFields = false,
                ),
            )

            override fun execute(request: ToolInvocationRequest, context: ToolExecutionContext): ToolExecutionResult =
                ToolExecutionResult(
                    callId = request.callId,
                    toolId = descriptor.id,
                    status = ToolExecutionStatus.SUCCESS,
                    outputs = mapOf("unexpected" to ToolTypedValue.StringVal("corrupt")),
                    summary = "Corrupt output",
                    provenance = ToolProvenance(
                        callId = request.callId,
                        toolId = descriptor.id,
                        toolVersion = descriptor.version,
                        category = descriptor.category,
                        executedActually = true,
                        attemptCount = 1,
                        durationMs = 1L,
                    ),
                )
        }
        val registry = ToolRegistry().apply { register(badOutputTool) }
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Calculate 9 + 9."),
            solution = CandidateSolution(
                questionText = "Calculate 9 + 9.",
                steps = listOf("9 + 9 = 18"),
                finalAnswer = "18",
            ),
            toolRegistry = registry,
        )
        val report = engine.verify(ctx)
        assertEquals(ConsolidatedVerificationStatus.UNVERIFIED, report.overallStatus)
        assertFalse(report.canClaimIndependentlyVerified)
        assertTrue(report.limitations.any { it.contains("EXECUTION_ERROR") || it.contains("INVALID") || it.contains("output", ignoreCase = true) })
    }

    // --- 14. Uncertain visual extraction ---
    @Test
    fun scenario14_uncertainVisualExtraction_returnsInsufficientDataAndNeverClaimsImageProof() {
        val visual = VisualUnderstandingResult(
            status = VisualValidationStatus.VERIFIED_WITH_UNCERTAINTY,
            overallUncertainty = VisualUncertaintyLevel.AMBIGUOUS_CONFLICTING,
            canProceedWithReliableData = false,
            uncertaintyWarnings = listOf("Blurry exponent in equation line 2."),
            summaryMessage = "Image contains ambiguous mathematical symbols.",
        )
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(
                problemText = "Solve the equation shown in the photo.",
                visualResult = visual,
            ),
            solution = CandidateSolution(
                questionText = "Solve the equation shown in the photo.",
                steps = listOf("2 + 3 = 6"),
                finalAnswer = "6",
            ),
        )
        val history = coordinator.verifyAndCorrect(ctx)
        assertEquals(ConsolidatedVerificationStatus.INSUFFICIENT_DATA, history.finalReport.overallStatus)
        assertFalse(history.finalReport.isVisualAccuracyIndependentlyVerified)
        assertTrue(history.attempts.isEmpty())
    }

    // --- 15. Missing table values ---
    @Test
    fun scenario15_missingOrUnreadableTableValues_returnsInsufficientData() {
        val table = ExtractedTableSpec(
            title = "Cost Table",
            headers = listOf("Item", "Cost"),
            rows = listOf(
                listOf("A", "10"),
                listOf("B", "[UNREADABLE]"),
            ),
            unreadableCellsPresent = true,
        )
        val visual = VisualUnderstandingResult(
            status = VisualValidationStatus.VERIFIED_WITH_UNCERTAINTY,
            overallUncertainty = VisualUncertaintyLevel.LOW_CONFIDENCE,
            canProceedWithReliableData = true,
            tables = listOf(table),
        )
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(
                problemText = "Sum the costs in the table.",
                visualResult = visual,
            ),
            solution = CandidateSolution(
                questionText = "Sum the costs in the table.",
                steps = listOf("10 + 20 = 30"),
                finalAnswer = "30",
                tables = listOf(table),
            ),
        )
        val report = engine.verify(ctx)
        assertEquals(ConsolidatedVerificationStatus.INSUFFICIENT_DATA, report.overallStatus)
        assertFalse(report.isVisualAccuracyIndependentlyVerified)
        assertTrue(report.evidenceList.any { it.evidenceId == "ev_visual_table_incomplete" })
    }

    // --- 16. Mixed-domain contradictions ---
    @Test
    fun scenario16_mixedDomain_computerNetworksMissingByteToBitConversion_isInvalid() {
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "A 10 MB file is transmitted over a 20 Mbps link. Calculate transmission delay in seconds."),
            solution = CandidateSolution(
                questionText = "A 10 MB file is transmitted over a 20 Mbps link. Calculate transmission delay in seconds.",
                steps = listOf("Delay = 10 / 20 = 0.5"),
                finalAnswer = "0.5 s",
            ),
        )
        val report = engine.verify(ctx)
        assertEquals(ConsolidatedVerificationStatus.INVALID, report.overallStatus)
        assertTrue(report.evidenceList.any { it.evidenceId == "ev_dom_net_bytes_bits" })
    }

    @Test
    fun scenario16b_mixedDomain_statisticsPayloadVerifiedWithNumericalTool() {
        val statsJson = """{"numbers":[10,20,30,40],"claimedMean":25}"""
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Find the sample mean of 10, 20, 30, 40."),
            solution = CandidateSolution(
                questionText = "Find the sample mean of 10, 20, 30, 40.",
                steps = listOf("(10 + 20 + 30 + 40) / 4 = 25"),
                finalAnswer = "25",
                structuredToolPayloads = mapOf("descriptive_stats" to statsJson),
            ),
        )
        val report = engine.verify(ctx)
        assertTrue(report.claimResults.any { it.claimId == "stats_mean" && it.status == ConsolidatedVerificationStatus.VERIFIED })
        assertTrue(report.invalidFindings.isEmpty())
    }

    // --- 17 & 18 & 21. Correctable error, re-verification to VERIFIED, original preserved ---
    @Test
    fun scenarios17_18_21_correctableArithmeticError_reverifiedAndOriginalPreserved() {
        val original = CandidateSolution(
            questionText = "Compute 12 * 8 + 4.",
            steps = listOf("12 * 8 = 96", "96 + 4 = 104"),
            finalAnswer = "100",
        )
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Compute 12 * 8 + 4."),
            solution = original,
            policy = VerificationPolicy(maxCorrectionAttempts = 1),
        )
        val history = coordinator.verifyAndCorrect(ctx)

        // Original preserved intact (Scenario 21)
        assertEquals(original, history.originalSolution)
        assertEquals("96 + 4 = 104", history.originalSolution.steps[1])
        assertEquals(ConsolidatedVerificationStatus.INVALID, history.originalReport.overallStatus)

        // Proposal generated with evidence IDs (Scenario 17)
        assertEquals(1, history.attempts.size)
        val attempt = history.attempts.first()
        assertTrue(attempt.applied)
        assertTrue(attempt.proposal.triggerEvidenceIds.isNotEmpty())
        assertTrue(attempt.proposal.changes.isNotEmpty())
        assertFalse(attempt.proposal.isSpeculative)

        // Re-verification succeeds (Scenario 18)
        assertEquals("96 + 4 = 100", history.finalSolution.steps[1])
        assertEquals(ConsolidatedVerificationStatus.VERIFIED, history.finalReport.overallStatus)
        assertTrue(history.wasCorrected)
    }

    // --- 19. Correction attempt limit enforcement ---
    @Test
    fun scenario19_correctionAttemptLimit_enforcedStrictly() {
        val original = CandidateSolution(
            questionText = "Compute 7 * 6.",
            steps = listOf("7 * 6 = 48"),
            finalAnswer = "48",
        )
        val ctxZero = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Compute 7 * 6."),
            solution = original,
            policy = VerificationPolicy(maxCorrectionAttempts = 0),
        )
        val histZero = coordinator.verifyAndCorrect(ctxZero)
        assertEquals(0, histZero.attempts.size)
        assertTrue(histZero.budgetExhausted)
        assertEquals(ConsolidatedVerificationStatus.INVALID, histZero.finalReport.overallStatus)
        assertTrue(histZero.stoppedReason.contains("disabled", ignoreCase = true))
    }

    // --- 20. No correction without sufficient evidence ---
    @Test
    fun scenario20_noSpeculativeCorrectionOnUnverifiedSolution() {
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Explain the difference between TCP and UDP."),
            solution = CandidateSolution(
                questionText = "Explain the difference between TCP and UDP.",
                steps = listOf("TCP is connection-oriented; UDP is connectionless."),
                finalAnswer = "Use TCP for reliable delivery and UDP for low latency.",
            ),
        )
        val history = coordinator.verifyAndCorrect(ctx)
        assertTrue(history.attempts.isEmpty())
        assertFalse(history.wasCorrected)
        assertTrue(history.finalReport.overallStatus != ConsolidatedVerificationStatus.VERIFIED)
    }

    // --- 22. False VERIFIED status prevention ---
    @Test
    fun scenario22_absenceOfErrorsWithoutIndependentEvidence_neverReturnsVerified() {
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Prove that the square root of 2 is irrational."),
            solution = CandidateSolution(
                questionText = "Prove that the square root of 2 is irrational.",
                steps = listOf("Assume sqrt(2) = p/q in lowest terms.", "Then p^2 = 2q^2, contradiction."),
                finalAnswer = "Therefore sqrt(2) is irrational.",
            ),
        )
        val report = engine.verify(ctx)
        assertTrue(report.overallStatus != ConsolidatedVerificationStatus.VERIFIED)
        assertFalse(report.canClaimIndependentlyVerified)
    }

    // --- 23. Distinguishing INVALID from UNVERIFIED ---
    @Test
    fun scenario23_distinguishesInvalidFromUnverified() {
        val invalidCtx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Compute 5 * 5."),
            solution = CandidateSolution(
                questionText = "Compute 5 * 5.",
                steps = listOf("5 * 5 = 30"),
                finalAnswer = "30",
            ),
        )
        val unverifiedCtx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Explain Newton's first law of motion."),
            solution = CandidateSolution(
                questionText = "Explain Newton's first law of motion.",
                steps = listOf("An object maintains velocity unless acted upon by a net external force."),
                finalAnswer = "Inertia resists changes in motion.",
            ),
        )
        val invalidReport = engine.verify(invalidCtx)
        val unverifiedReport = engine.verify(unverifiedCtx)
        assertEquals(ConsolidatedVerificationStatus.INVALID, invalidReport.overallStatus)
        assertEquals(ConsolidatedVerificationStatus.UNVERIFIED, unverifiedReport.overallStatus)
    }

    // --- 24. Backward compatibility with Phases 1-6 & pluggable custom verifier ---
    @Test
    fun scenario24_backwardCompatibilityWithPhases1To6_andCustomVerifierPlugin() {
        // Phase 1 check still works identically
        val lpRes = LinearProgrammingValidator.validateQuestion(
            SolvedQuestion(number = "Q1", questionText = "Explain polymorphism in Java.", steps = emptyList(), finalAnswer = "Polymorphism allows one interface with many forms.")
        )
        assertEquals(MathValidationStatus.NOT_APPLICABLE, lpRes.status)

        // Phase 2 check still works identically
        val progRes = ProgrammingSolutionValidator.validateQuestion(
            SolvedQuestion(number = "Q2", questionText = "Define encapsulation.", steps = emptyList(), finalAnswer = "Hiding internal state.")
        )
        assertNotNull(progRes)

        // Phase 3 check still never claims pixel-level verification
        val visualRes = VisualUnderstandingValidator.validateQuestion(
            question = SolvedQuestion(number = "Q3", questionText = "Read table.", steps = emptyList(), finalAnswer = "Done."),
        )
        assertFalse(visualRes.imageAccuracyIndependentlyVerified)

        // Phase 4-6 Orchestration bridge
        val decisionEngine = AutonomousDecisionEngine()
        val orchRes = decisionEngine.orchestrate(ProblemInput(problemText = "Compute 15 * 4 + 10."))
        val bridgedHistory = coordinator.verifyFromOrchestration(
            result = orchRes,
            solution = CandidateSolution(
                questionText = "Compute 15 * 4 + 10.",
                steps = listOf("15 * 4 = 60", "60 + 10 = 70"),
                finalAnswer = "70",
            ),
        )
        assertEquals(ConsolidatedVerificationStatus.VERIFIED, bridgedHistory.finalReport.overallStatus)

        // Custom DomainVerifier plugin registration without changing UniversalVerificationEngine
        val registry = DefaultDomainVerifierRegistryFactory.createDefault()
        val customVerifier = object : DomainVerifier {
            override val verifierId = "verifier_custom_test_domain"
            override val displayName = "Custom Test Plugin Verifier"
            override val supportedDomains = setOf(AcademicDomain.MATHEMATICS)
            override fun isApplicable(context: VerificationContext): Boolean =
                context.metadata["run_custom_verifier"] == "true"

            override fun verify(context: VerificationContext): DomainVerifierResult =
                DomainVerifierResult(
                    verifierId = verifierId,
                    domain = AcademicDomain.MATHEMATICS,
                    status = ConsolidatedVerificationStatus.VERIFIED,
                    summary = "Custom plugin executed successfully.",
                    evidence = listOf(
                        VerificationEvidence(
                            evidenceId = "ev_custom_plugin",
                            layer = VerificationLayer.DOMAIN_SPECIFIC,
                            targetId = "custom_invariant",
                            whatWasChecked = "Custom domain plugin check",
                            verificationMethod = verifierId,
                            actualResult = "PASS",
                            supportingDetail = "Plugin verified custom invariant.",
                            provenance = verifierId,
                            reliability = EvidenceReliability.INDEPENDENT_DETERMINISTIC,
                            status = ConsolidatedVerificationStatus.VERIFIED,
                        )
                    ),
                    independentlyVerified = true,
                )
        }
        registry.register(customVerifier)
        val pluginEngine = UniversalVerificationEngine(verifierRegistry = registry)
        val pluginCtx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Compute 3 + 4."),
            solution = CandidateSolution(
                questionText = "Compute 3 + 4.",
                steps = listOf("3 + 4 = 7"),
                finalAnswer = "7",
            ),
        ).copy(metadata = mapOf("run_custom_verifier" to "true"))
        val pluginReport = pluginEngine.verify(pluginCtx)
        assertTrue(pluginReport.evidenceList.any { it.evidenceId == "ev_custom_plugin" })
        assertEquals(ConsolidatedVerificationStatus.VERIFIED, pluginReport.overallStatus)
    }

    // --- Extra: Unit conversion self-correction ---
    @Test
    fun extra_unitConversionMismatch_correctedAndReverified() {
        val original = CandidateSolution(
            questionText = "Convert 3 km to meters.",
            steps = listOf(
                "d = 3 km",
                "d = 300 m",
            ),
            finalAnswer = "3000 m",
        )
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Convert 3 km to meters."),
            solution = original,
            policy = VerificationPolicy(maxCorrectionAttempts = 1),
        )
        val history = coordinator.verifyAndCorrect(ctx)
        assertEquals(ConsolidatedVerificationStatus.INVALID, history.originalReport.overallStatus)
        assertTrue(history.wasCorrected)
        assertTrue(history.finalSolution.steps[1].contains("3000 m"))
        assertEquals(original.steps[1], "d = 300 m")
    }

    @Test
    fun binaryTwosComplementSubtraction_skipsFalseBase10ArithmeticError_whileCheckingDecimalSteps() {
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(
                problemText = "Perform subtraction on the given unsigned binary numbers using 2's complement: (a) 11001 - 10010, (b) 1100 - 111100, (d) 1100011 - 10001."
            ),
            solution = CandidateSolution(
                questionText = "Perform subtraction on the given unsigned binary numbers using 2's complement: (a) 11001 - 10010, (b) 1100 - 111100, (d) 1100011 - 10001.",
                steps = listOf(
                    "For (a) 11001 - 10010: 2's complement is 01110. Add: 11001 + 01110 = 12111. Discard carry-out to get 00111.",
                    "For (b) 1100 - 111100: Pad minuend to 001100. 2's complement of 111100 is 000100. Add: 001100 + 000100 = 010000 (decimal check: 12 - 60 = -48).",
                    "For (d) 1100011 - 10001: Add: 1100011 + 1101111 = 2201122. Discard carry-out to get 1000010.",
                ),
                finalAnswer = "(a) 00111, (b) -110000, (d) 1000010",
            ),
        )
        val report = engine.verify(ctx)
        assertTrue(
            "Binary equations must not be mis-evaluated in base 10",
            report.invalidFindings.none { it.contains("1200") || it.contains("001100 + 000100") || it.contains("11001 + 01110") || it.contains("1100011 + 1101111") },
        )
        assertTrue(
            "Valid decimal check 12 - 60 = -48 should still be extracted and verified",
            report.claimResults.any {
                it.label.contains("12 - 60") &&
                    it.actualValue?.toDoubleOrNull() == -48.0 &&
                    it.status == ConsolidatedVerificationStatus.VERIFIED
            },
        )
    }

    @Test
    fun decimalArithmeticError_insideBinaryProblem_isStillCaught() {
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Binary subtraction using 2's complement: 1100 - 111100."),
            solution = CandidateSolution(
                questionText = "Binary subtraction using 2's complement: 1100 - 111100.",
                steps = listOf("Check in decimal: 12 - 60 = -40."),
                finalAnswer = "-110000",
            ),
        )
        val report = engine.verify(ctx)
        assertEquals(ConsolidatedVerificationStatus.INVALID, report.overallStatus)
        assertTrue(report.claimResults.any { it.label.contains("12 - 60") && it.expectedValue == "-48" })
    }

    @Test
    fun trueFalseAudit_22ItemScreenshotContradictionAndMissing_flaggedInvalid() {
        val falseItems = setOf(3, 4, 5, 7, 9, 10, 12, 14, 15, 20, 21, 22)
        val steps = (1..22).map { n ->
            val verdict = if (n in falseItems) "False" else "True"
            "$n. Statement $n → $verdict (Reason for item $n)"
        }
        val finalAnswer = "False for 3, 5, 6, 7, 12, 14, 15, 22."
        val audit = CrossStepConsistencyLayer.detectTrueFalseDiscrepancies(steps, finalAnswer)
        assertNotNull(audit)
        assertFalse(audit!!.isConsistent)
        assertEquals(listOf(6), audit.contradictingTrueClaimedFalse)
        assertEquals(emptyList<Int>(), audit.contradictingFalseClaimedTrue)
        assertEquals(listOf(4, 9, 10, 20, 21), audit.missingFalseItems)
        assertEquals("False for 3, 4, 5, 7, 9, 10, 12, 14, 15, 20, 21, 22.", audit.expectedFalseSummary)

        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Evaluate statements 1-22 as True or False."),
            solution = CandidateSolution(
                questionText = "Evaluate statements 1-22 as True or False.",
                steps = steps,
                finalAnswer = finalAnswer,
            ),
        )
        val outcome = CrossStepConsistencyLayer.verify(ctx, emptyList(), emptyList())
        assertEquals(ConsolidatedVerificationStatus.INVALID, outcome.status)
        assertTrue(outcome.evidence.any { it.evidenceId == "ev_xstep_tf_contradiction" })
    }

    @Test
    fun trueFalseAudit_consistentSummary_passesWithoutErrors() {
        val falseItems = setOf(3, 4, 5, 7, 9, 10, 12, 14, 15, 20, 21, 22)
        val steps = (1..22).map { n ->
            val verdict = if (n in falseItems) "False" else "True"
            "$n. Statement $n → $verdict"
        }
        val audit = CrossStepConsistencyLayer.detectTrueFalseDiscrepancies(
            steps = steps,
            finalAnswer = "False for 3, 4, 5, 7, 9, 10, 12, 14, 15, 20, 21, 22.",
        )
        assertNotNull(audit)
        assertTrue(audit!!.isConsistent)
    }

    @Test
    fun trueFalseAudit_arabicNumeralsAndRange_detectsContradiction() {
        val steps = listOf(
            "١. الحاسب المدمج له غرض محدد ← صح",
            "٢. الذاكرة المؤقتة أبطأ من القرص الصلب ← خطأ",
            "٣. النظام المدمج يحتاج دائمًا شاشة كبيرة ← خطأ",
            "٤. وحدة المعالجة المركزية تنفذ التعليمات ← صح",
        )
        val audit = CrossStepConsistencyLayer.detectTrueFalseDiscrepancies(
            steps = steps,
            finalAnswer = "خطأ: ٢-٣، ٤",
        )
        assertNotNull(audit)
        assertFalse(audit!!.isConsistent)
        assertEquals(listOf(4), audit.contradictingTrueClaimedFalse)
        assertEquals(emptyList<Int>(), audit.missingFalseItems)
    }

    @Test
    fun trueFalseAudit_proseFalsePositiveGuard_returnsNull() {
        val steps = listOf(
            "1. Premise A holds → True",
            "2. Premise B fails → False",
        )
        val audit = CrossStepConsistencyLayer.detectTrueFalseDiscrepancies(
            steps = steps,
            finalAnswer = "This theorem is true for 2 reasons.",
        )
        assertNull(audit)
    }
}
