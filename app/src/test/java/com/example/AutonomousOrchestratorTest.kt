package com.example

import com.example.ai.ExtractedTableSpec
import com.example.ai.LinearProgrammingValidator
import com.example.ai.MathValidationStatus
import com.example.ai.ProgrammingSolutionValidator
import com.example.ai.ProgrammingValidationStatus
import com.example.ai.VisualUncertaintyLevel
import com.example.ai.VisualUnderstandingResult
import com.example.ai.VisualUnderstandingValidator
import com.example.ai.VisualValidationStatus
import com.example.data.SolvedQuestion
import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.AutonomousDecisionEngine
import com.example.orchestrator.CapabilityAvailability
import com.example.orchestrator.CapabilityCategory
import com.example.orchestrator.CapabilityDescriptor
import com.example.orchestrator.CapabilityEvaluation
import com.example.orchestrator.CapabilityExecutionResult
import com.example.orchestrator.CapabilityIds
import com.example.orchestrator.CapabilityNecessity
import com.example.orchestrator.CapabilityRequest
import com.example.orchestrator.CapabilityStatus
import com.example.orchestrator.ConsolidatedVerificationStatus
import com.example.orchestrator.DefaultCapabilityRegistryFactory
import com.example.orchestrator.DomainClassifierExtension
import com.example.orchestrator.DomainScore
import com.example.orchestrator.OrchestrationCapability
import com.example.orchestrator.ProblemAnalysis
import com.example.orchestrator.ProblemComplexity
import com.example.orchestrator.ProblemInput
import com.example.orchestrator.ProblemUnderstanding
import com.example.orchestrator.ProblemUnderstandingEngine
import com.example.orchestrator.SubproblemResult
import com.example.orchestrator.TaskIntent
import com.example.ui.solution.AdaptiveSolutionParser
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
class AutonomousOrchestratorTest {

    private fun engine() = AutonomousDecisionEngine()

    // 1. Simple theoretical question requiring direct reasoning only
    @Test
    fun simpleTheoreticalQuestion_usesDirectReasoningWithoutHeavyValidators() {
        val result = engine().orchestrate(
            ProblemInput(
                problemText = "Explain the difference between volatile memory and non-volatile memory.",
                subjectHint = "Theory",
            )
        )

        assertEquals(AcademicDomain.THEORETICAL, result.understanding.primaryDomain)
        assertEquals(TaskIntent.CONCEPTUAL_EXPLANATION, result.understanding.taskIntent)
        assertTrue(result.analysis.canSolveDirectly)
        assertFalse(result.decomposition.wasDecomposed)
        assertTrue(result.reasoningPlan.isDirectPath)

        val selectedIds = result.orchestrationPlan.selectedCapabilities.map { it.descriptor.id }
        assertTrue(CapabilityIds.DIRECT_REASONING in selectedIds)
        assertFalse(CapabilityIds.LP_VALIDATION in selectedIds)
        assertFalse(CapabilityIds.PROGRAMMING_ANALYSIS in selectedIds)
        assertFalse(CapabilityIds.CODE_EXECUTION in selectedIds)
        assertFalse(CapabilityIds.EXTERNAL_RETRIEVAL in selectedIds)

        // Verify output blocks stay compatible with AdaptiveSolutionParser
        val parsed = AdaptiveSolutionParser.parse(result.parsedCompatibleBlocksJson)
        assertFalse(parsed.usedFallback)
        assertTrue(parsed.blocks.isNotEmpty())
    }

    // 2. Basic numerical calculation requiring numerical computation
    @Test
    fun basicNumericalCalculation_selectsNumericalComputationAndEvaluatesExpression() {
        val result = engine().orchestrate(
            ProblemInput(
                problemText = "Calculate (25 * 4) + (18 / 3).",
            )
        )

        assertEquals(TaskIntent.CALCULATION, result.understanding.taskIntent)
        val selectedIds = result.orchestrationPlan.selectedCapabilities.map { it.descriptor.id }
        assertTrue(CapabilityIds.NUMERICAL_COMPUTATION in selectedIds)

        val numRes = result.capabilityResults[CapabilityIds.NUMERICAL_COMPUTATION]
        assertNotNull(numRes)
        assertEquals(CapabilityStatus.SUCCEEDED, numRes!!.status)
        assertEquals("106", numRes.keyNumericValues["result"])
    }

    // 3. Linear Programming question selecting existing LP validator
    @Test
    fun linearProgrammingQuestion_selectsAndExecutesLpValidator() {
        val lpQuestion = SolvedQuestion(
            number = "Q1",
            questionText = """
                Maximize Z = 20x1 + 30x2
                Subject to:
                2x1 + x2 <= 10
                3x1 + 3x2 <= 20
                2x1 + 4x2 <= 20
                x1, x2 >= 0
            """.trimIndent(),
            finalAnswer = "Optimal solution at x1 = 10/3, x2 = 10/3, Z = 500/3",
            steps = listOf("Evaluate corners (0,0), (5,0), (10/3,10/3), (0,5)"),
        )
        val result = engine().orchestrate(
            ProblemInput(
                problemText = lpQuestion.questionText,
                sourceQuestion = lpQuestion,
            )
        )

        assertEquals(AcademicDomain.LINEAR_PROGRAMMING, result.understanding.primaryDomain)
        val selectedIds = result.orchestrationPlan.selectedCapabilities.map { it.descriptor.id }
        assertTrue(CapabilityIds.LP_VALIDATION in selectedIds)
        assertFalse(CapabilityIds.PROGRAMMING_ANALYSIS in selectedIds)
        assertEquals(CapabilityStatus.SUCCEEDED, result.capabilityResults[CapabilityIds.LP_VALIDATION]?.status)
        assertEquals("VERIFIED", result.capabilityResults[CapabilityIds.LP_VALIDATION]?.outputs?.get("validationStatus"))
        assertTrue(result.canPresentAsVerified)
    }

    // 4. Programming implementation question selecting programming analysis
    @Test
    fun programmingImplementationQuestion_selectsProgrammingAnalysisWithoutLp() {
        val javaCode = """
            public class Box {
                private int width;
                public Box(int w) { this.width = w; }
                public int getWidth() { return width; }
                public static void main(String[] args) {
                    System.out.println(new Box(5).getWidth());
                }
            }
        """.trimIndent()
        val result = engine().orchestrate(
            ProblemInput(
                problemText = "Write a complete Java class Box with a constructor, getWidth method, and main() method.",
                sourceQuestion = SolvedQuestion(
                    number = "Q2",
                    questionText = "Write a complete Java class Box with a constructor, getWidth method, and main() method.",
                    finalAnswer = "Class Box implemented.",
                    questionType = "programming",
                    blocksJson = """[{"type":"code","language":"java","code":${org.json.JSONObject.quote(javaCode)}}]""",
                ),
            )
        )

        assertEquals(AcademicDomain.JAVA, result.understanding.primaryDomain)
        assertEquals(TaskIntent.PROGRAMMING_IMPLEMENTATION, result.understanding.taskIntent)
        val selectedIds = result.orchestrationPlan.selectedCapabilities.map { it.descriptor.id }
        assertTrue(CapabilityIds.PROGRAMMING_ANALYSIS in selectedIds)
        assertFalse(CapabilityIds.LP_VALIDATION in selectedIds)
        assertEquals(CapabilityStatus.SUCCEEDED, result.capabilityResults[CapabilityIds.PROGRAMMING_ANALYSIS]?.status)
    }

    // 5. Programming debugging question identifying appropriate analysis capabilities
    @Test
    fun programmingDebuggingQuestion_identifiesProgrammingAnalysisAndLogicalReasoning() {
        val buggyCpp = """
            #include <iostream>
            int main() {
                int* ptr = nullptr;
                std::cout << *ptr;
                return 0;
            }
        """.trimIndent()
        val result = engine().orchestrate(
            ProblemInput(
                problemText = "Debug and fix the bug causing a crash in this C++ code:\n$buggyCpp",
                codeSnippets = listOf(buggyCpp),
            )
        )

        assertEquals(AcademicDomain.CPP, result.understanding.primaryDomain)
        assertEquals(TaskIntent.PROGRAMMING_DEBUGGING, result.understanding.taskIntent)
        val selectedIds = result.orchestrationPlan.selectedCapabilities.map { it.descriptor.id }
        assertTrue(CapabilityIds.PROGRAMMING_ANALYSIS in selectedIds)
        assertTrue(CapabilityIds.LOGICAL_REASONING in selectedIds)
        assertTrue(CapabilityIds.CODE_EXECUTION in selectedIds)
        assertEquals(CapabilityStatus.NOT_AVAILABLE, result.capabilityResults[CapabilityIds.CODE_EXECUTION]?.status)
    }

    // 6. Output-tracing question without unnecessary code execution
    @Test
    fun outputTracingQuestion_analyzesWithoutTriggeringCodeExecutionTool() {
        val pySnippet = """
            x = 3
            for i in range(3):
                x += i
            print(x)
        """.trimIndent()
        val result = engine().orchestrate(
            ProblemInput(
                problemText = "Trace the Python code and state what the printed output is:\n$pySnippet",
                codeSnippets = listOf(pySnippet),
            )
        )

        assertEquals(AcademicDomain.PYTHON, result.understanding.primaryDomain)
        assertEquals(TaskIntent.OUTPUT_TRACING, result.understanding.taskIntent)

        val selectedIds = result.orchestrationPlan.selectedCapabilities.map { it.descriptor.id }
        val unnecessaryIds = result.orchestrationPlan.unnecessaryCapabilities.map { it.descriptor.id }
        assertTrue(CapabilityIds.LOGICAL_REASONING in selectedIds)
        assertTrue(CapabilityIds.PROGRAMMING_ANALYSIS in selectedIds)
        assertFalse(CapabilityIds.CODE_EXECUTION in selectedIds)
        assertTrue(CapabilityIds.CODE_EXECUTION in unnecessaryIds)
    }

    // 7. Physics problem requiring multi-step calculation plan
    @Test
    fun physicsProblem_buildsMultiStepPlanTrackingUnitsAndLaws() {
        val result = engine().orchestrate(
            ProblemInput(
                problemText = "A block of mass m = 5 kg starts from rest under net force F = 20 N. " +
                    "Find its acceleration a (in m/s^2) and velocity v after t = 4 s.",
            )
        )

        assertEquals(AcademicDomain.PHYSICS, result.understanding.primaryDomain)
        assertEquals(TaskIntent.CALCULATION, result.understanding.taskIntent)
        assertTrue(result.understanding.unitsAndDimensions.any { it.equals("kg", ignoreCase = true) })
        assertTrue(result.understanding.unitsAndDimensions.any { it.equals("N", ignoreCase = true) })
        assertTrue(result.reasoningPlan.steps.size >= 3)
        assertTrue(CapabilityIds.PHYSICS_ANALYSIS in result.orchestrationPlan.executionOrder)
        assertTrue(CapabilityIds.NUMERICAL_COMPUTATION in result.orchestrationPlan.executionOrder)
    }

    // 8. Electronics problem requiring domain-specific reasoning
    @Test
    fun electronicsProblem_selectsElectronicsAnalysisAndCircuitRelationships() {
        val result = engine().orchestrate(
            ProblemInput(
                problemText = "Using Ohm's law and Kirchhoff's Voltage Law (KVL), find the total current I " +
                    "in a series circuit with V = 12 V, R1 = 2 ohm, and R2 = 4 ohm.",
            )
        )

        assertEquals(AcademicDomain.ELECTRONICS, result.understanding.primaryDomain)
        assertTrue(CapabilityIds.ELECTRONICS_ANALYSIS in result.orchestrationPlan.executionOrder)
        assertEquals(CapabilityStatus.SUCCEEDED, result.capabilityResults[CapabilityIds.ELECTRONICS_ANALYSIS]?.status)
        assertTrue(
            result.analysis.applicableRelationships.any { "Ohm" in it || "Kirchhoff" in it }
        )
    }

    // 9. Statistics problem involving data and calculations
    @Test
    fun statisticsProblemWithTable_selectsStatisticsTableAndNumericalCapabilities() {
        val table = ExtractedTableSpec(
            title = "Sample Scores",
            headers = listOf("Student", "Score"),
            rows = listOf(listOf("S1", "80"), listOf("S2", "90"), listOf("S3", "100")),
        )
        val result = engine().orchestrate(
            ProblemInput(
                problemText = "Compute the sample mean and standard deviation from the table values 80, 90, 100.",
                extraTables = listOf(table),
            )
        )

        assertEquals(AcademicDomain.STATISTICS, result.understanding.primaryDomain)
        val order = result.orchestrationPlan.executionOrder
        assertTrue(CapabilityIds.TABLE_ANALYSIS in order)
        assertTrue(CapabilityIds.STATISTICS_ANALYSIS in order)
        assertTrue(CapabilityIds.NUMERICAL_COMPUTATION in order)
        // Table analysis precedes numerical computation in dependency order
        assertTrue(order.indexOf(CapabilityIds.TABLE_ANALYSIS) < order.indexOf(CapabilityIds.NUMERICAL_COMPUTATION))
    }

    // 10. Question containing a table with uncertain information
    @Test
    fun tableWithUncertainCell_preservesUncertaintyAndBlocksFullVerifiedClaim() {
        val table = ExtractedTableSpec(
            title = "Lab Table",
            headers = listOf("Trial", "Temp"),
            rows = listOf(listOf("1", "22.5"), listOf("2", "[UNREADABLE]")),
            unreadableCellsPresent = true,
        )
        val visual = VisualUnderstandingResult(
            status = VisualValidationStatus.VERIFIED_WITH_UNCERTAINTY,
            overallUncertainty = VisualUncertaintyLevel.LOW_CONFIDENCE,
            tables = listOf(table),
            canProceedWithReliableData = true,
            structuralConsistencyVerified = true,
            imageAccuracyIndependentlyVerified = false,
            uncertaintyWarnings = listOf("Row 2 col 2 is [UNREADABLE]."),
            summaryMessage = "Table contains an unreadable cell.",
        )

        val result = engine().orchestrate(
            ProblemInput(
                problemText = "Analyze the measurements for Trial 1 (remaining rows partially obscured).",
                visualResult = visual,
            )
        )

        assertFalse(result.canPresentAsVerified)
        assertTrue(
            result.verificationOutcome.overallStatus in setOf(
                ConsolidatedVerificationStatus.PARTIALLY_VERIFIED,
                ConsolidatedVerificationStatus.UNVERIFIED,
            )
        )
        assertTrue(result.unresolvedLimitations.any { "UNREADABLE" in it || "unreadable" in it.lowercase() })
    }

    // 11. Mixed-domain question requiring multiple capabilities
    @Test
    fun mixedDomainQuestion_selectsCapabilitiesAcrossBothDomains() {
        val result = engine().orchestrate(
            ProblemInput(
                problemText = "Calculate the kinetic energy (in J) for mass m = 4 kg and velocity v = 5 m/s, " +
                    "and then write a Python function compute_energy(m, v) returning the result.",
            )
        )

        assertEquals(AcademicDomain.MIXED_DOMAIN, result.understanding.primaryDomain)
        assertTrue(AcademicDomain.PHYSICS in result.understanding.secondaryDomains)
        assertTrue(AcademicDomain.PYTHON in result.understanding.secondaryDomains)
        assertEquals(TaskIntent.MULTI_STEP_INTERDISCIPLINARY, result.understanding.taskIntent)

        val selected = result.orchestrationPlan.selectedCapabilities.map { it.descriptor.id }
        assertTrue(CapabilityIds.PHYSICS_ANALYSIS in selected)
        assertTrue(CapabilityIds.PROGRAMMING_ANALYSIS in selected)
        assertTrue(CapabilityIds.NUMERICAL_COMPUTATION in selected)
    }

    // 12. Complex problem requiring decomposition into dependent subproblems
    @Test
    fun complexMultiPartProblem_decomposesIntoOrderedDependentSubproblems() {
        val result = engine().orchestrate(
            ProblemInput(
                problemText = "(a) Compute the equivalent resistance of resistors R1 = 4 ohm and R2 = 6 ohm in series. " +
                    "(b) Using that result, calculate the current drawn from V = 20 V.",
            )
        )

        assertTrue(result.analysis.needsDecomposition)
        assertEquals(ProblemComplexity.DECOMPOSED, result.analysis.complexity)
        assertTrue(result.decomposition.wasDecomposed)
        assertEquals(2, result.decomposition.subproblems.size)
        assertEquals("sub_1", result.decomposition.subproblems[0].id)
        assertEquals("sub_2", result.decomposition.subproblems[1].id)
        assertTrue("sub_1" in result.decomposition.subproblems[1].dependsOn)
        assertEquals(2, result.subproblemResults.size)
    }

    // 13. Simple question must not trigger unnecessary tools
    @Test
    fun simpleDefinitionQuestion_explicitlyMarksSpecializedToolsUnnecessary() {
        val result = engine().orchestrate(
            ProblemInput(
                problemText = "What is encapsulation?",
                subjectHint = "Theory",
            )
        )

        val unnecessaryIds = result.orchestrationPlan.unnecessaryCapabilities.map { it.descriptor.id }.toSet()
        assertTrue(CapabilityIds.LP_VALIDATION in unnecessaryIds)
        assertTrue(CapabilityIds.CODE_EXECUTION in unnecessaryIds)
        assertTrue(CapabilityIds.EXTERNAL_RETRIEVAL in unnecessaryIds)
        assertTrue(CapabilityIds.PROGRAMMING_ANALYSIS in unnecessaryIds)
        assertTrue(CapabilityIds.NUMERICAL_COMPUTATION in unnecessaryIds)
    }

    // 14. Unknown domain handled without crashing or inventing a domain
    @Test
    fun unknownDomain_fallsBackGracefullyWithoutInventingDomain() {
        val result = engine().orchestrate(
            ProblemInput(
                problemText = "Describe the aesthetic symbolism of blue curtains in a short story.",
            )
        )

        assertEquals(AcademicDomain.UNKNOWN_DOMAIN, result.understanding.primaryDomain)
        assertTrue(result.understanding.isInformationSufficient)
        assertTrue(CapabilityIds.DIRECT_REASONING in result.orchestrationPlan.executionOrder)
        assertEquals(CapabilityStatus.SUCCEEDED, result.capabilityResults[CapabilityIds.DIRECT_REASONING]?.status)
    }

    // 15. Insufficient information handled explicitly
    @Test
    fun insufficientInformation_haltsInsteadOfFabricatingSolution() {
        val blockedVisual = VisualUnderstandingResult(
            status = VisualValidationStatus.VERIFIED_WITH_UNCERTAINTY,
            overallUncertainty = VisualUncertaintyLevel.CROPPED_INCOMPLETE,
            canProceedWithReliableData = false,
            uncertaintyWarnings = listOf("Right side equation constraint cut off."),
            summaryMessage = "Cropped input.",
        )
        val result = engine().orchestrate(
            ProblemInput(
                problemText = "Find x using the missing diagram value.",
                visualResult = blockedVisual,
            )
        )

        assertEquals(AcademicDomain.INSUFFICIENT_INFORMATION, result.understanding.primaryDomain)
        assertEquals(TaskIntent.INSUFFICIENT_DATA, result.understanding.taskIntent)
        assertFalse(result.understanding.isInformationSufficient)
        assertEquals(ConsolidatedVerificationStatus.INSUFFICIENT_DATA, result.verificationOutcome.overallStatus)
        assertFalse(result.verificationOutcome.correctionDirective.shouldAttemptCorrection)
        assertFalse(result.canPresentAsVerified)
    }

    // 16. Selected but unavailable tool represented honestly as NOT_AVAILABLE
    @Test
    fun selectedUnavailableTool_reportedAsNotAvailableNeverSucceeded() {
        val result = engine().orchestrate(
            ProblemInput(
                problemText = "Look up the latest 2026 RFC standard revision online and summarize its changes.",
            )
        )

        val retrievalRes = result.capabilityResults[CapabilityIds.EXTERNAL_RETRIEVAL]
        assertNotNull(retrievalRes)
        assertEquals(CapabilityStatus.NOT_AVAILABLE, retrievalRes!!.status)
        assertFalse(retrievalRes.isAvailableAndExecuted)
        assertFalse(result.canPresentAsVerified)
    }

    // 17. Verification failure causing bounded correction, then explicit failure
    @Test
    fun verificationFailure_triggersBoundedCorrectionThenStopsExplicitly() {
        val invalidLpQuestion = SolvedQuestion(
            number = "Q1",
            questionText = """
                Maximize Z = 2x1 + 3x2
                Subject to:
                x1 + x2 <= 5
                x1, x2 >= 0
            """.trimIndent(),
            finalAnswer = "Optimal at (4, 2) with Z = 14",
            steps = listOf("Simplex pivot moved to (4, 2)"),
        )
        val input = ProblemInput(
            problemText = invalidLpQuestion.questionText,
            sourceQuestion = invalidLpQuestion,
        )

        val firstAttempt = engine().orchestrate(input, priorCorrectionAttempts = 0)
        assertEquals(ConsolidatedVerificationStatus.INVALID, firstAttempt.verificationOutcome.overallStatus)
        assertTrue(firstAttempt.verificationOutcome.correctionDirective.shouldAttemptCorrection)
        assertEquals(1, firstAttempt.verificationOutcome.correctionDirective.currentAttempt)

        val exhausted = engine().orchestrate(
            input,
            priorCorrectionAttempts = firstAttempt.verificationOutcome.verificationAttemptsBudget(),
        )
        assertEquals(ConsolidatedVerificationStatus.INVALID, exhausted.verificationOutcome.overallStatus)
        assertFalse(exhausted.verificationOutcome.correctionDirective.shouldAttemptCorrection)
        assertTrue("bounded" in exhausted.verificationOutcome.correctionDirective.reason.lowercase())
    }

    // 18. Conflicting subproblem results detected by the orchestrator
    @Test
    fun conflictingSubproblemResults_detectedAndBlocksVerifiedPresentation() {
        val result = engine().orchestrate(
            input = ProblemInput(
                problemText = "(a) Compute total resistance R_eq for series 4 ohm and 6 ohm. " +
                    "(b) Verify R_eq using branch current ratio.",
            ),
            injectedSubproblemResults = listOf(
                SubproblemResult(
                    subproblemId = "sub_1",
                    status = ConsolidatedVerificationStatus.VERIFIED,
                    summaryOutput = "R_eq = 10 ohm",
                    keyValues = mapOf("R_eq" to "10"),
                ),
                SubproblemResult(
                    subproblemId = "sub_2",
                    status = ConsolidatedVerificationStatus.VERIFIED,
                    summaryOutput = "R_eq = 18 ohm",
                    keyValues = mapOf("R_eq" to "18"),
                ),
            ),
        )

        assertTrue(result.contradictions.hasContradictions)
        assertTrue(result.contradictions.descriptions.any { "R_eq" in it && "10" in it && "18" in it })
        assertEquals(ConsolidatedVerificationStatus.INVALID, result.verificationOutcome.overallStatus)
        assertFalse(result.canPresentAsVerified)
    }

    // 19. Capability registration extended without modifying orchestrator's core implementation
    @Test
    fun customCapabilityAndDomainExtension_registeredDynamicallyWithoutEditingOrchestrator() {
        val understandingEngine = ProblemUnderstandingEngine().apply {
            registerDomainClassifier(
                DomainClassifierExtension { _, lower ->
                    if ("thermodynamic cycle" in lower || "carnot efficiency" in lower) {
                        DomainScore(
                            domain = AcademicDomain.EXTENSIBLE_CUSTOM,
                            score = 10,
                            subdomainHint = "Thermodynamics Engineering",
                            customDomainId = "thermodynamics_custom",
                        )
                    } else null
                }
            )
        }

        val customCapId = "carnot_cycle_analyzer"
        val customCapability = object : OrchestrationCapability {
            override val descriptor = CapabilityDescriptor(
                id = customCapId,
                displayName = "Carnot Efficiency Analyzer",
                category = CapabilityCategory.DOMAIN_SPECIALIST,
                availability = CapabilityAvailability.AVAILABLE,
                executionOrderHint = 28,
            )

            override fun evaluateApplicability(
                understanding: ProblemUnderstanding,
                analysis: ProblemAnalysis,
            ): CapabilityEvaluation? {
                if (understanding.customDomainId != "thermodynamics_custom") return null
                return CapabilityEvaluation(
                    capabilityId = customCapId,
                    necessity = CapabilityNecessity.NECESSARY,
                    reason = "Custom thermodynamics extension handles Carnot efficiency.",
                    expectedOutputs = listOf("carnot_eta"),
                    executionOrderHint = descriptor.executionOrderHint,
                )
            }

            override fun execute(request: CapabilityRequest): CapabilityExecutionResult =
                CapabilityExecutionResult(
                    requestId = request.requestId,
                    capabilityId = customCapId,
                    status = CapabilityStatus.SUCCEEDED,
                    outputs = mapOf("eta" to "0.5", "validationStatus" to "VERIFIED"),
                    summary = "Carnot formula eta = 1 - Tc/Th configured.",
                )
        }

        val registry = DefaultCapabilityRegistryFactory.createDefault().apply {
            register(customCapability)
        }
        val extensibleEngine = AutonomousDecisionEngine(
            capabilityRegistry = registry,
            understandingEngine = understandingEngine,
        )

        val result = extensibleEngine.orchestrate(
            ProblemInput(problemText = "Compute the Carnot efficiency of a thermodynamic cycle between 600 K and 300 K.")
        )

        assertEquals("thermodynamics_custom", result.understanding.customDomainId)
        assertTrue(customCapId in result.orchestrationPlan.executionOrder)
        assertEquals(CapabilityStatus.SUCCEEDED, result.capabilityResults[customCapId]?.status)
        assertEquals("0.5", result.capabilityResults[customCapId]?.outputs?.get("eta"))
    }

    // 20. Existing validators remain independently functional
    @Test
    fun existingValidators_remainIndependentlyFunctionalWithoutOrchestrator() {
        val lpStandalone = LinearProgrammingValidator.validateQuestion(
            SolvedQuestion(
                number = "Q1",
                questionText = """
                    Maximize Z = 2x + 3y
                    Subject to:
                    x + y <= 4
                    x, y >= 0
                """.trimIndent(),
                finalAnswer = "Optimal solution at x = 0, y = 4, Z = 12",
                steps = listOf("Evaluate corners (0,0), (4,0), (0,4): max Z = 12 at (0, 4)"),
            )
        )
        assertEquals(MathValidationStatus.VERIFIED_OPTIMAL, lpStandalone.status)

        val progStandalone = ProgrammingSolutionValidator.validateQuestion(
            SolvedQuestion(
                number = "Q2",
                questionText = "Write a Python function square(n) that prints its result.",
                finalAnswer = "Function implemented.",
                blocksJson = """[{"type":"code","language":"python","code":"def square(n):\n    return n * n\nprint(square(5))"}]""",
            )
        )
        assertEquals(ProgrammingValidationStatus.VERIFIED_STRUCTURE, progStandalone.status)

        val visualStandalone = VisualUnderstandingValidator.validateQuestion(
            SolvedQuestion(
                number = "Q3",
                questionText = "Read table",
                finalAnswer = "A = 1",
                blocksJson = """[{"type":"table","headers":["K","V"],"rows":[{"cells":["A","1"]}]}]""",
            )
        )
        assertEquals(VisualValidationStatus.VERIFIED, visualStandalone.status)
    }

    private fun com.example.orchestrator.VerificationOutcome.verificationAttemptsBudget(): Int =
        correctionDirective.maxAttempts
}
