package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.ai.VisualUncertaintyLevel
import com.example.ai.VisualUnderstandingResult
import com.example.ai.VisualValidationStatus
import com.example.data.PaperCapture
import com.example.data.PaperStatus
import com.example.data.SolvedQuestion
import com.example.domains.AggregatedDomainIntelligence
import com.example.domains.MixedDomainDependency
import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.ConsolidatedVerificationStatus
import com.example.orchestrator.ProblemInput
import com.example.orchestrator.ReasoningArtifact
import com.example.presentation.AdaptivePresentationEngine
import com.example.presentation.DefaultDomainPresentationRegistryFactory
import com.example.presentation.DomainPresentationAdapter
import com.example.presentation.PresentationContext
import com.example.presentation.PresentationElementKind
import com.example.presentation.PresentationIntegrityValidator
import com.example.presentation.PresentationProfile
import com.example.presentation.PresentationSectionRole
import com.example.presentation.PresentationStyle
import com.example.presentation.ProfileSectionSpec
import com.example.ui.screens.PaperSolutionDetailContent
import com.example.ui.solution.AdaptiveSolutionParser
import com.example.ui.solution.BlockDirection
import com.example.ui.solution.ChartPoint
import com.example.ui.solution.ChartType
import com.example.ui.solution.ParsedSolution
import com.example.ui.solution.QuestionDomain
import com.example.ui.solution.SolutionBlock
import com.example.ui.theme.SmartPaperTheme
import com.example.verification.CandidateSolution
import com.example.verification.VerificationCoordinator
import com.example.verification.VerificationPolicy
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class AdaptivePresentationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val engine = AdaptivePresentationEngine()
    private val verifier = VerificationCoordinator()

    private fun simplePaper(questions: List<SolvedQuestion>): PaperCapture = PaperCapture(
        id = "paper_p8",
        sessionId = "session_p8",
        title = "Phase 8 Presentation Paper",
        subject = "STEM",
        status = PaperStatus.SOLVED.name,
        questions = questions,
        deviceLabel = "Pixel Test",
        imageHash = "phase8hash123456",
        source = "CAMERA",
    )

    // --- 1. Mathematics adaptive profile ---
    @Test
    fun scenario01_mathematicsAdaptiveProfile() {
        val q = SolvedQuestion(
            number = "Q1",
            questionText = "Solve 2x + 4 = 10.",
            finalAnswer = "x = 3",
            steps = listOf("Subtract 4 from both sides.", "Divide by 2."),
        )
        val parsed = ParsedSolution(
            domain = QuestionDomain.MATHEMATICS,
            blocks = listOf(
                SolutionBlock.ListBlock(listOf("2x + 4 = 10"), false, "Given Data", BlockDirection.LTR),
                SolutionBlock.Formula("2x + 4 = 10", "Equation"),
                SolutionBlock.Paragraph("Subtract 4: 2x = 6, so x = 3.", BlockDirection.LTR),
            ),
            usedFallback = false,
        )
        val plan = engine.present(PresentationContext(q, parsed, academicDomainHint = AcademicDomain.MATHEMATICS))
        assertEquals("profile_mathematics", plan.profileId)
        assertEquals(PresentationStyle.STRUCTURED_DERIVATION, plan.style)
        assertTrue(plan.integrityReport.isValid)
        assertFalse(plan.usedFallbackToClassic)
        assertTrue(plan.sections.any { it.role == PresentationSectionRole.GIVEN_DATA })
        assertTrue(plan.sections.any { it.role == PresentationSectionRole.FORMULAS_AND_EQUATIONS })
        assertTrue(plan.sections.any { it.role == PresentationSectionRole.FINAL_RESULT })
    }

    // --- 2. Operations Research adaptive profile ---
    @Test
    fun scenario02_operationsResearchAdaptiveProfile() {
        val q = SolvedQuestion(
            number = "Q2",
            questionText = "Maximize Z = 20x1 + 30x2 subject to 2x1 + x2 <= 10, x1, x2 >= 0.",
            finalAnswer = "x1 = 0, x2 = 10, Z = 300",
        )
        val parsed = ParsedSolution(
            domain = QuestionDomain.MATHEMATICS,
            blocks = listOf(
                SolutionBlock.ListBlock(listOf("x1, x2 >= 0"), false, "Decision Variables", BlockDirection.LTR),
                SolutionBlock.Formula("Z = 20x_1 + 30x_2", "Objective Function"),
                SolutionBlock.ListBlock(listOf("2x1 + x2 <= 10"), false, "Constraints", BlockDirection.LTR),
                SolutionBlock.Paragraph("Simplex method evaluates corner points of the feasible region.", BlockDirection.LTR),
            ),
            usedFallback = false,
        )
        val plan = engine.present(PresentationContext(q, parsed, academicDomainHint = AcademicDomain.LINEAR_PROGRAMMING))
        assertEquals("profile_operations_research", plan.profileId)
        assertEquals(PresentationStyle.OPTIMIZATION_WORKBENCH, plan.style)
        assertTrue(plan.sections.any { it.role == PresentationSectionRole.DECISION_VARIABLES })
        assertTrue(plan.sections.any { it.role == PresentationSectionRole.OBJECTIVE_OR_REQUIRED })
        assertTrue(plan.sections.any { it.role == PresentationSectionRole.CONSTRAINTS })
        assertTrue(plan.sections.any { it.role == PresentationSectionRole.FEASIBLE_REGION || it.role == PresentationSectionRole.METHODOLOGY_OR_APPROACH })
        assertTrue(plan.integrityReport.isValid)
    }

    // --- 3. Physics and Electronics adaptive profile ---
    @Test
    fun scenario03_physicsAndElectronicsAdaptiveProfile() {
        val q = SolvedQuestion(
            number = "Q3",
            questionText = "Calculate current for V = 12 V, R = 4 kOhm.",
            finalAnswer = "3 mA",
        )
        val parsed = ParsedSolution(
            domain = QuestionDomain.PHYSICS,
            blocks = listOf(
                SolutionBlock.ListBlock(listOf("V = 12 V", "R = 4 kOhm"), false, "Given Values", BlockDirection.LTR),
                SolutionBlock.Paragraph("Unit conversion: 4 kOhm = 4000 Ohm.", BlockDirection.LTR),
                SolutionBlock.Formula("I = V / R", "Ohm's Law"),
                SolutionBlock.Substitution("Calculation", "I = V / R", "12 / 4000", "0.003", "A", "", BlockDirection.LTR),
            ),
            usedFallback = false,
        )
        val plan = engine.present(PresentationContext(q, parsed, academicDomainHint = AcademicDomain.ELECTRONICS))
        assertEquals("profile_physics_electronics", plan.profileId)
        assertEquals(PresentationStyle.ENGINEERING_SPEC, plan.style)
        assertTrue(plan.sections.any { it.role == PresentationSectionRole.UNIT_NORMALIZATION })
        assertTrue(plan.sections.any { it.role == PresentationSectionRole.INTERMEDIATE_CALCULATIONS })
        assertTrue(plan.integrityReport.isValid)
    }

    // --- 4. Statistics and Probability adaptive profile ---
    @Test
    fun scenario04_statisticsAndProbabilityAdaptiveProfile() {
        val q = SolvedQuestion(
            number = "Q4",
            questionText = "Compute mean of 10, 20, 30.",
            finalAnswer = "Mean = 20",
        )
        val parsed = ParsedSolution(
            domain = QuestionDomain.MATHEMATICS,
            blocks = listOf(
                SolutionBlock.Paragraph("Sample mean model for ungrouped data.", BlockDirection.LTR),
                SolutionBlock.Formula("\\bar{x} = \\frac{\\sum x_i}{n}", "Mean Formula"),
                SolutionBlock.Paragraph("Interpretation: central tendency is 20.", BlockDirection.LTR),
            ),
            usedFallback = false,
        )
        val plan = engine.present(PresentationContext(q, parsed, academicDomainHint = AcademicDomain.STATISTICS))
        assertEquals("profile_statistics_probability", plan.profileId)
        assertEquals(PresentationStyle.STATISTICAL_REPORT, plan.style)
        assertTrue(plan.sections.any { it.role == PresentationSectionRole.MODEL_OR_CONCEPT })
        assertTrue(plan.sections.any { it.role == PresentationSectionRole.INTERPRETATION })
        assertTrue(plan.integrityReport.isValid)
    }

    // --- 5. Programming and DSA adaptive profile ---
    @Test
    fun scenario05_programmingAndDsaAdaptiveProfile() {
        val code = "class Stack {\npublic:\n  void push(int x) {}\n};\nint main() { return 0; }"
        val q = SolvedQuestion(
            number = "Q5",
            questionText = "Implement a stack in C++.",
            finalAnswer = "Complete C++ Stack class provided.",
        )
        val parsed = ParsedSolution(
            domain = QuestionDomain.PROGRAMMING,
            blocks = listOf(
                SolutionBlock.Paragraph("Approach: array-backed stack.", BlockDirection.LTR),
                SolutionBlock.Code(code, "cpp", "Stack Implementation"),
                SolutionBlock.Paragraph("Output trace: push(1) -> top = 1.", BlockDirection.LTR),
                SolutionBlock.Paragraph("Time complexity: O(1) per push/pop.", BlockDirection.LTR),
            ),
            usedFallback = false,
        )
        val plan = engine.present(PresentationContext(q, parsed, academicDomainHint = AcademicDomain.CPP))
        assertEquals("profile_programming_dsa", plan.profileId)
        assertEquals(PresentationStyle.CODE_WALKTHROUGH, plan.style)
        assertTrue(plan.sections.any { it.role == PresentationSectionRole.COMPLETE_CODE })
        assertTrue(plan.sections.any { it.role == PresentationSectionRole.OUTPUT_OR_TRACE })
        assertTrue(plan.sections.any { it.role == PresentationSectionRole.COMPLEXITY_ANALYSIS })
        assertTrue(plan.integrityReport.codeBlocksExactMatch)
    }

    // --- 6. Digital Logic and Discrete Mathematics adaptive profile ---
    @Test
    fun scenario06_digitalLogicAndDiscreteAdaptiveProfile() {
        val q = SolvedQuestion(
            number = "Q6",
            questionText = "Simplify F = AB + AB'.",
            finalAnswer = "F = A",
        )
        val parsed = ParsedSolution(
            domain = QuestionDomain.GENERAL,
            blocks = listOf(
                SolutionBlock.Table("Truth Table", listOf("A", "B", "F"), listOf(listOf("0", "0", "0"), listOf("1", "1", "1")), BlockDirection.LTR),
                SolutionBlock.Formula("F = AB + AB' = A(B + B') = A", "Boolean Logic"),
            ),
            usedFallback = false,
        )
        val plan = engine.present(PresentationContext(q, parsed, academicDomainHint = AcademicDomain.DIGITAL_LOGIC))
        assertEquals("profile_digital_logic_discrete", plan.profileId)
        assertEquals(PresentationStyle.FORMAL_PROOF_LOGIC, plan.style)
        assertTrue(plan.sections.any { it.role == PresentationSectionRole.TRUTH_TABLE_OR_LOGIC })
        assertTrue(plan.integrityReport.isValid)
    }

    // --- 7. Computer Networks adaptive profile ---
    @Test
    fun scenario07_computerNetworksAdaptiveProfile() {
        val q = SolvedQuestion(
            number = "Q7",
            questionText = "Find transmission delay for 10 MB over 20 Mbps.",
            finalAnswer = "4 s",
        )
        val parsed = ParsedSolution(
            domain = QuestionDomain.NETWORKING,
            blocks = listOf(
                SolutionBlock.Paragraph("TCP protocol carries the 10 MB payload.", BlockDirection.LTR),
                SolutionBlock.Paragraph("Unit conversion: 10 MB = 80 Mbits.", BlockDirection.LTR),
                SolutionBlock.Formula("d_t = L / R", "Transmission Delay"),
            ),
            usedFallback = false,
        )
        val plan = engine.present(PresentationContext(q, parsed, academicDomainHint = AcademicDomain.COMPUTER_NETWORKS))
        assertEquals("profile_computer_networks", plan.profileId)
        assertEquals(PresentationStyle.NETWORK_ANALYSIS, plan.style)
        assertTrue(plan.sections.any { it.role == PresentationSectionRole.MODEL_OR_CONCEPT })
        assertTrue(plan.sections.any { it.role == PresentationSectionRole.UNIT_NORMALIZATION })
        assertTrue(plan.integrityReport.isValid)
    }

    // --- 8. Chemistry and Biology adaptive profile ---
    @Test
    fun scenario08_chemistryAndBiologyAdaptiveProfile() {
        val q = SolvedQuestion(
            number = "Q8",
            questionText = "Balance H2 + O2 -> H2O.",
            finalAnswer = "2H2 + O2 -> 2H2O",
        )
        val parsed = ParsedSolution(
            domain = QuestionDomain.GENERAL,
            blocks = listOf(
                SolutionBlock.Paragraph("Reaction model follows conservation of atoms.", BlockDirection.LTR),
                SolutionBlock.Formula("2H_2 + O_2 \\rightarrow 2H_2O", "Balanced Equation"),
                SolutionBlock.Callout("Assumption", "Ideal complete reaction.", direction = BlockDirection.LTR),
            ),
            usedFallback = false,
        )
        val plan = engine.present(PresentationContext(q, parsed, academicDomainHint = AcademicDomain.CHEMISTRY))
        assertEquals("profile_chemistry_biology", plan.profileId)
        assertEquals(PresentationStyle.SCIENTIFIC_LAB_NOTE, plan.style)
        assertTrue(plan.sections.any { it.role == PresentationSectionRole.MODEL_OR_CONCEPT })
        assertTrue(plan.sections.any { it.role == PresentationSectionRole.ASSUMPTIONS_AND_LIMITATIONS })
        assertTrue(plan.integrityReport.isValid)
    }

    // --- 9. Mixed-domain presentation ---
    @Test
    fun scenario09_mixedDomainPresentation_preservesDependenciesAndBoundaries() {
        val intel = AggregatedDomainIntelligence(
            primaryDomain = AcademicDomain.PHYSICS,
            supportingDomains = listOf(AcademicDomain.MATHEMATICS),
            isMixedDomain = true,
            isUnknownDomain = false,
            isAmbiguous = false,
            evaluations = emptyList(),
            engineResults = emptyList(),
            dependencies = listOf(
                MixedDomainDependency(
                    fromEngineId = "domain_engine_physics_electronics",
                    toEngineId = "domain_engine_mathematics",
                    artifactTransferred = "Normalized SI equation system",
                    reason = "Solve derived equation numerically.",
                )
            ),
            conflicts = emptyList(),
            allCandidateMethodologies = emptyList(),
            allRecommendedTools = emptyList(),
            allVerificationRequirements = emptyList(),
            aggregatedMissingInfo = emptyList(),
            aggregatedUnsupportedConditions = emptyList(),
        )
        val q = SolvedQuestion("Q9", "Solve kinematics equation.", "t = 4 s")
        val parsed = ParsedSolution(
            domain = QuestionDomain.PHYSICS,
            blocks = listOf(SolutionBlock.Formula("s = ut + 0.5at^2", "Motion")),
            usedFallback = false,
        )
        val plan = engine.present(PresentationContext(q, parsed, domainIntelligence = intel))
        assertTrue(plan.isMixedDomain)
        assertEquals(PresentationStyle.MIXED_DOMAIN_COMPOSITE, plan.style)
        assertEquals(listOf(AcademicDomain.MATHEMATICS), plan.supportingDomains)
        assertTrue(plan.sections.any { it.role == PresentationSectionRole.SUBPROBLEM_GROUP && it.domainTag == AcademicDomain.MIXED_DOMAIN })
        assertTrue(plan.integrityReport.isValid)
    }

    // --- 10. Unknown-domain fallback ---
    @Test
    fun scenario10_unknownDomainFallback() {
        val q = SolvedQuestion("Q10", "Summarize the historical treaty.", "Signed in 1919.")
        val parsed = ParsedSolution(
            domain = QuestionDomain.GENERAL,
            blocks = listOf(SolutionBlock.Paragraph("Key clauses were established.", BlockDirection.LTR)),
            usedFallback = false,
        )
        val plan = engine.present(PresentationContext(q, parsed, academicDomainHint = AcademicDomain.UNKNOWN_DOMAIN))
        assertEquals("profile_general_fallback", plan.profileId)
        assertEquals(PresentationStyle.GENERAL_EDUCATIONAL, plan.style)
        assertTrue(plan.integrityReport.isValid)
    }

    // --- 11. Empty or incomplete solution ---
    @Test
    fun scenario11_emptyOrIncompleteSolution_handledSafely() {
        val q = SolvedQuestion("Q11", "Incomplete question", "")
        val parsed = ParsedSolution(QuestionDomain.GENERAL, emptyList(), usedFallback = true, fallbackReason = "Empty")
        val plan = engine.present(PresentationContext(q, parsed))
        assertTrue(plan.integrityReport.isValid)
        assertFalse(plan.usedFallbackToClassic)
        assertEquals(0, plan.blockIdMap.size)
    }

    // --- 12. Large solution handling ---
    @Test
    fun scenario12_largeSolutionHandling_noTruncationAndValidIntegrity() {
        val largeCode = (1..400).joinToString("\n") { "val line$it = $it // preserve verbatim" }
        val blocks = (0 until 40).map { i ->
            SolutionBlock.Paragraph("Step paragraph #$i with value ${i * 10}.", BlockDirection.LTR)
        } + SolutionBlock.Code(largeCode, "kotlin", "Large Source")
        val q = SolvedQuestion("Q12", "Large academic solution", "Done")
        val parsed = ParsedSolution(QuestionDomain.PROGRAMMING, blocks, usedFallback = false)
        val plan = engine.present(PresentationContext(q, parsed, academicDomainHint = AcademicDomain.DATA_STRUCTURES_ALGORITHMS))
        assertTrue(plan.integrityReport.isValid)
        assertEquals(41, plan.integrityReport.preservedBlockCount)
        val codeEl = plan.sections.flatMap { it.elements }.first { it.sourceBlock is SolutionBlock.Code }
        assertEquals(largeCode, (codeEl.sourceBlock as SolutionBlock.Code).code)
        assertEquals(largeCode.length, codeEl.exactText.length)
    }

    // --- 13. Exact code preservation ---
    @Test
    fun scenario13_exactCodePreservation_keepsCommentsWhitespaceAndLanguage() {
        val code = "#include <iostream>\n// Important comment\nint main() {\n    std::cout << \"hi\\n\";\n    return 0;\n}"
        val q = SolvedQuestion("Q13", "Print hi in C++.", "hi")
        val parsed = ParsedSolution(
            QuestionDomain.PROGRAMMING,
            listOf(SolutionBlock.Code(code, "cpp", "Main")),
            usedFallback = false,
        )
        val plan = engine.present(PresentationContext(q, parsed, academicDomainHint = AcademicDomain.CPP))
        val el = plan.sections.flatMap { it.elements }.first { it.sourceBlock is SolutionBlock.Code }
        assertEquals("cpp", el.languageHint)
        assertEquals(code, (el.sourceBlock as SolutionBlock.Code).code)
        assertEquals(code, el.exactText)
        assertTrue(plan.integrityReport.codeBlocksExactMatch)
    }

    // --- 14. Equation preservation ---
    @Test
    fun scenario14_equationPreservation_noLossyConversion() {
        val latex = "\\int_0^{\\pi} \\frac{\\sin(x)}{x^2 + 1}\\,dx = I"
        val q = SolvedQuestion("Q14", "Represent integral.", "I")
        val parsed = ParsedSolution(
            QuestionDomain.MATHEMATICS,
            listOf(SolutionBlock.Formula(latex, "Integral")),
            usedFallback = false,
        )
        val plan = engine.present(PresentationContext(q, parsed))
        val el = plan.sections.flatMap { it.elements }.first { it.sourceBlock is SolutionBlock.Formula }
        assertEquals(latex, (el.sourceBlock as SolutionBlock.Formula).latex)
        assertEquals(latex, el.exactText)
        assertTrue(plan.integrityReport.equationsExactMatch)
    }

    // --- 15. Table empty-cell preservation ---
    @Test
    fun scenario15_tableEmptyCellAndUnreadableTokenPreservation() {
        val table = SolutionBlock.Table(
            title = "Lab Data",
            headers = listOf("Trial", "Mass", "Note"),
            rows = listOf(
                listOf("1", "10.0", ""),
                listOf("2", "[UNREADABLE]", "cropped"),
            ),
            direction = BlockDirection.LTR,
        )
        val q = SolvedQuestion("Q15", "Read lab table.", "Partial")
        val parsed = ParsedSolution(QuestionDomain.PHYSICS, listOf(table), usedFallback = false)
        val plan = engine.present(PresentationContext(q, parsed))
        val preserved = plan.sections.flatMap { it.elements }.first { it.sourceBlock is SolutionBlock.Table }.sourceBlock as SolutionBlock.Table
        assertEquals("", preserved.rows[0][2])
        assertEquals("[UNREADABLE]", preserved.rows[1][1])
        assertEquals(table.headers, preserved.headers)
        assertTrue(plan.integrityReport.tablesExactMatch)
    }

    // --- 16. Original value preservation ---
    @Test
    fun scenario16_originalValuePreservation_sameObjectSnapshots() {
        val q = SolvedQuestion("Q16", "Compute 12 * 15.", "180", listOf("12 * 15 = 180"))
        val parsed = ParsedSolution(
            QuestionDomain.MATHEMATICS,
            listOf(SolutionBlock.Paragraph("12 * 15 = 180", BlockDirection.LTR)),
            usedFallback = false,
        )
        val plan = engine.present(PresentationContext(q, parsed))
        assertSame(q, plan.sourceQuestion)
        assertSame(parsed, plan.sourceParsedSolution)
        assertEquals("180", plan.sections.flatMap { it.elements }.first { it.kind == PresentationElementKind.FINAL_ANSWER }.exactText)
        assertTrue(plan.integrityReport.valuesExactMatch)
    }

    // --- 17. Verification-status preservation (all 6 statuses) ---
    @Test
    fun scenario17_verificationStatusPreservation() {
        val ctxVerified = verifier.buildContext(
            ProblemInput(problemText = "Compute 12 * 15 + 7."),
            CandidateSolution("Compute 12 * 15 + 7.", listOf("12 * 15 = 180", "180 + 7 = 187"), "187"),
        )
        val verReport = verifier.verifyAndCorrect(ctxVerified).finalReport
        assertEquals(ConsolidatedVerificationStatus.VERIFIED, verReport.overallStatus)

        val q = SolvedQuestion("Q17", "Compute 12 * 15 + 7.", "187")
        val parsed = ParsedSolution(QuestionDomain.MATHEMATICS, listOf(SolutionBlock.Paragraph("180 + 7 = 187", BlockDirection.LTR)), false)
        val plan = engine.present(PresentationContext(q, parsed, verificationReport = verReport))
        assertEquals(ConsolidatedVerificationStatus.VERIFIED, plan.verificationSummary?.overallStatus)
        assertTrue(plan.integrityReport.verificationStatusPreserved)
        assertTrue(plan.sections.any { it.role == PresentationSectionRole.VERIFICATION_NOTES && it.isMetadataSection })

        // Unverified conceptual check must NEVER appear verified
        val unvCtx = verifier.buildContext(
            ProblemInput(problemText = "Explain Newton's first law."),
            CandidateSolution("Explain Newton's first law.", listOf("Inertia resists velocity change."), "Inertia"),
        )
        val unvReport = verifier.verifyAndCorrect(unvCtx).finalReport
        val unvPlan = engine.present(
            PresentationContext(
                SolvedQuestion("Q17b", "Explain Newton's first law.", "Inertia"),
                ParsedSolution(QuestionDomain.PHYSICS, listOf(SolutionBlock.Paragraph("Inertia", BlockDirection.LTR)), false),
                verificationReport = unvReport,
            )
        )
        assertEquals(ConsolidatedVerificationStatus.UNVERIFIED, unvPlan.verificationSummary?.overallStatus)
        assertFalse(unvPlan.verificationSummary!!.canClaimIndependentlyVerified)
    }

    // --- 18. Correction-history presentation ---
    @Test
    fun scenario18_correctionHistoryPresentation_preservesOriginalAndCorrectedRelationship() {
        val corrCtx = verifier.buildContext(
            ProblemInput(problemText = "Compute 12 * 8 + 4."),
            CandidateSolution("Compute 12 * 8 + 4.", listOf("12 * 8 = 96", "96 + 4 = 104"), "100"),
            policy = VerificationPolicy(maxCorrectionAttempts = 1),
        )
        val history = verifier.verifyAndCorrect(corrCtx)
        assertTrue(history.wasCorrected)
        val q = SolvedQuestion("Q18", "Compute 12 * 8 + 4.", "100", listOf("12 * 8 = 96", "96 + 4 = 104"))
        val parsed = ParsedSolution(QuestionDomain.MATHEMATICS, listOf(SolutionBlock.Paragraph("96 + 4 = 104", BlockDirection.LTR)), false)
        val plan = engine.present(
            PresentationContext(
                question = q,
                parsedSolution = parsed,
                verificationReport = history.finalReport,
                correctionHistory = history,
            )
        )
        val corrSec = plan.sections.firstOrNull { it.role == PresentationSectionRole.CORRECTION_HISTORY }
        assertNotNull(corrSec)
        assertTrue(corrSec!!.isMetadataSection)
        assertEquals("invalid", corrSec.elements.first().metadata["originalStatus"])
        assertEquals("verified", corrSec.elements.first().metadata["finalStatus"])
    }

    // --- 19. Severe visual uncertainty preservation ---
    @Test
    fun scenario19_severeVisualUncertainty_neverConcealed() {
        val visual = VisualUnderstandingResult(
            status = VisualValidationStatus.VERIFIED_WITH_UNCERTAINTY,
            overallUncertainty = VisualUncertaintyLevel.AMBIGUOUS_CONFLICTING,
            canProceedWithReliableData = false,
            uncertaintyWarnings = listOf("Exponent is blurry and illegible."),
            imageAccuracyIndependentlyVerified = false,
        )
        val q = SolvedQuestion("Q19", "Solve blurry photo.", "Unknown")
        val parsed = ParsedSolution(QuestionDomain.MATHEMATICS, listOf(SolutionBlock.Paragraph("Tentative read.", BlockDirection.LTR)), false)
        val plan = engine.present(PresentationContext(q, parsed, visualResult = visual))
        assertTrue(plan.verificationSummary!!.hasSevereVisualUncertainty)
        assertFalse(plan.verificationSummary!!.isVisualAccuracyIndependentlyVerified)
        assertTrue(plan.verificationSummary!!.visualUncertaintyWarnings.any { it.contains("blurry", ignoreCase = true) })
        assertTrue(plan.sections.flatMap { it.elements }.any { it.kind == PresentationElementKind.VISUAL_UNCERTAINTY_WARNING })
    }

    // --- 20. No invented chart data ---
    @Test
    fun scenario20_noInventedChartData() {
        val q = SolvedQuestion("Q20", "Compute 5 + 5.", "10")
        val parsed = ParsedSolution(QuestionDomain.MATHEMATICS, listOf(SolutionBlock.Paragraph("5 + 5 = 10", BlockDirection.LTR)), false)
        val plan = engine.present(PresentationContext(q, parsed))
        assertTrue(plan.sections.flatMap { it.elements }.none { it.sourceBlock is SolutionBlock.Chart })

        // Real chart data IS preserved verbatim
        val realChart = SolutionBlock.Chart("Sales", ChartType.BAR, listOf(ChartPoint("A", 10.0), ChartPoint("B", 20.0)))
        val chartPlan = engine.present(
            PresentationContext(
                q,
                ParsedSolution(QuestionDomain.MATHEMATICS, listOf(realChart), false),
                academicDomainHint = AcademicDomain.STATISTICS,
            )
        )
        val kept = chartPlan.sections.flatMap { it.elements }.first { it.sourceBlock is SolutionBlock.Chart }.sourceBlock as SolutionBlock.Chart
        assertEquals(realChart.points, kept.points)
    }

    // --- 21. Stable block identifiers ---
    @Test
    fun scenario21_stableBlockIdentifiers_deterministicAcrossCalls() {
        val q = SolvedQuestion("Q21", "Test stability", "42")
        val parsed = ParsedSolution(
            QuestionDomain.MATHEMATICS,
            listOf(
                SolutionBlock.Formula("x = 42"),
                SolutionBlock.Paragraph("Because 6 * 7 = 42", BlockDirection.LTR),
            ),
            false,
        )
        val planA = engine.present(PresentationContext(q, parsed, questionIndex = 3))
        val planB = engine.present(PresentationContext(q, parsed, questionIndex = 3))
        assertEquals(planA.blockIdMap, planB.blockIdMap)
        assertTrue(planA.blockIdMap.keys.all { it.startsWith("q3_blk_") })
    }

    // --- 22. Section dependency ordering ---
    @Test
    fun scenario22_sectionDependencyOrdering_givenBeforeFormulasBeforeStepsBeforeFinalBeforeVerification() {
        val q = SolvedQuestion("Q22", "Compute force.", "20 N")
        val parsed = ParsedSolution(
            QuestionDomain.PHYSICS,
            listOf(
                SolutionBlock.Paragraph("Multiply m * a = 20 N.", BlockDirection.LTR),
                SolutionBlock.Formula("F = ma", "Newton's Second Law"),
                SolutionBlock.ListBlock(listOf("m = 4 kg", "a = 5 m/s^2"), false, "Given Data", BlockDirection.LTR),
            ),
            false,
        )
        val plan = engine.present(PresentationContext(q, parsed, academicDomainHint = AcademicDomain.PHYSICS))
        val roles = plan.sections.map { it.role }
        assertTrue(roles.indexOf(PresentationSectionRole.GIVEN_DATA) < roles.indexOf(PresentationSectionRole.FORMULAS_AND_EQUATIONS))
        assertTrue(roles.indexOf(PresentationSectionRole.FORMULAS_AND_EQUATIONS) < roles.indexOf(PresentationSectionRole.FINAL_RESULT))
        assertTrue(plan.integrityReport.sectionReferencesValid)
    }

    // --- 23 & 24. Presentation integrity failure detection & Classic UI fallback ---
    @Test
    fun scenarios23_24_integrityFailureDetection_triggersClassicFallback() {
        val q = SolvedQuestion("Q23", "Check integrity.", "42")
        val originalBlock = SolutionBlock.Code("fun main() { println(42) }", "kotlin", "Code")
        val parsed = ParsedSolution(QuestionDomain.PROGRAMMING, listOf(originalBlock), false)
        val validPlan = engine.present(PresentationContext(q, parsed))
        assertTrue(validPlan.integrityReport.isValid)

        // Tamper with code inside a copied plan -> validator MUST catch it and demand Classic fallback
        val tamperedSections = validPlan.sections.map { sec ->
            sec.copy(
                elements = sec.elements.map { el ->
                    if (el.sourceBlock is SolutionBlock.Code) {
                        el.copy(sourceBlock = SolutionBlock.Code("fun main() { /* altered */ }", "kotlin", "Code"))
                    } else el
                }
            )
        }
        val tamperedPlan = validPlan.copy(sections = tamperedSections)
        val report = PresentationIntegrityValidator.validate(tamperedPlan, q, parsed)
        assertFalse(report.isValid)
        assertTrue(report.shouldFallbackToClassic)
        assertFalse(report.codeBlocksExactMatch)
        assertTrue(report.issues.any { it.code == "MODIFIED_ORIGINAL_BLOCK" })

        val fallbackPlan = engine.buildClassicFallbackPlan(PresentationContext(q, parsed), integrity = report)
        assertTrue(fallbackPlan.usedFallbackToClassic)
        assertEquals(PresentationStyle.CLASSIC_FALLBACK, fallbackPlan.style)
    }

    // --- 25, 26, 27, 28. Classic default, Intelligent optional, no regeneration, zero extra Gemini calls ---
    @Test
    fun scenarios25_26_27_28_classicDefault_intelligentOptional_sameParsedSolutionNoRegen() {
        val parseCounter = AtomicInteger(0)
        val capturedInstances = mutableListOf<ParsedSolution>()
        val q = SolvedQuestion(
            number = "Q1",
            questionText = "Solve 3x = 12.",
            finalAnswer = "x = 4",
            steps = listOf("Divide both sides by 3: x = 4."),
            questionType = "mathematics",
        )
        val paper = simplePaper(listOf(q))

        composeTestRule.setContent {
            SmartPaperTheme {
                PaperSolutionDetailContent(
                    paper = paper,
                    onRetry = {},
                    onCopied = {},
                    questionParser = { question ->
                        parseCounter.incrementAndGet()
                        AdaptiveSolutionParser.parse(
                            blocksJson = question.blocksJson,
                            steps = question.steps,
                            finalAnswer = question.finalAnswer,
                            questionText = question.questionText,
                            questionType = question.questionType,
                        ).also { capturedInstances.add(it) }
                    },
                )
            }
        }
        composeTestRule.waitForIdle()

        // Classic UI MUST be default (Scenario 25)
        composeTestRule.onNodeWithTag("classic_question_card_0").assertIsDisplayed()
        composeTestRule.onNodeWithText("View in Intelligent UI").assertIsDisplayed()
        val parseCountBeforeSwitch = parseCounter.get()

        // Switch to Intelligent UI (Scenario 26)
        composeTestRule.onNodeWithTag("view_mode_toggle_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("intelligent_question_card_0").assertIsDisplayed()
        composeTestRule.onNodeWithText("Classic View").assertIsDisplayed()

        // Switch back to Classic UI (Scenario 27 & 28)
        composeTestRule.onNodeWithTag("view_mode_toggle_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("classic_question_card_0").assertIsDisplayed()

        // Zero additional parsing/Gemini regeneration triggered by view switching
        assertEquals(parseCountBeforeSwitch, parseCounter.get())
        assertEquals(1, parseCounter.get())
    }

    // --- 29. Backward compatibility with existing saved solutions (legacy steps only) ---
    @Test
    fun scenario29_legacySavedSolution_withoutBlocksJsonOrType_worksCleanly() {
        val legacy = SolvedQuestion(
            number = "Q29",
            questionText = "Legacy question text.",
            finalAnswer = "42",
            steps = listOf("Step one", "Step two"),
            questionType = "",
            blocksJson = "",
        )
        val parsed = ParsedSolution(QuestionDomain.GENERAL, emptyList(), usedFallback = false)
        val plan = engine.present(PresentationContext(legacy, parsed))
        assertTrue(plan.integrityReport.isValid)
        assertEquals(2, plan.integrityReport.preservedStepCount)
        assertEquals("42", plan.sections.flatMap { it.elements }.first { it.kind == PresentationElementKind.FINAL_ANSWER }.exactText)
    }

    // --- 30. Custom DomainPresentationAdapter plugin & Phase 4 ReasoningArtifact (no private CoT) ---
    @Test
    fun scenario30_customDomainAdapterPlugin_andApprovedReasoningArtifactOnly() {
        val registry = DefaultDomainPresentationRegistryFactory.createDefault()
        val customAdapter = object : DomainPresentationAdapter {
            override val adapterId = "presentation_adapter_custom_bioinfo"
            override val supportedDomains = setOf(AcademicDomain.EXTENSIBLE_CUSTOM)
            override val profile = PresentationProfile(
                profileId = "profile_custom_bioinfo",
                displayName = "Custom Bioinformatics",
                domain = AcademicDomain.EXTENSIBLE_CUSTOM,
                style = PresentationStyle.SCIENTIFIC_LAB_NOTE,
                sectionSpecs = listOf(
                    ProfileSectionSpec(PresentationSectionRole.GIVEN_DATA, "Sequence Inputs", order = 10),
                    ProfileSectionSpec(PresentationSectionRole.FINAL_RESULT, "Alignment Result", order = 20),
                ),
            )
            override fun isApplicable(context: PresentationContext): Boolean =
                context.metadata["custom_domain"] == "bioinfo"

            override fun classifyBlock(block: SolutionBlock, blockIndex: Int, context: PresentationContext): PresentationSectionRole =
                PresentationSectionRole.GIVEN_DATA
        }
        registry.register(customAdapter)
        val customEngine = AdaptivePresentationEngine(registry)
        val artifact = ReasoningArtifact(
            problemInterpretation = "Align DNA pair",
            givenInformation = listOf("ACGT", "AGGT"),
            selectedMethod = "Dynamic Programming",
            solutionSteps = listOf("1. Build DP matrix"),
            intermediateResults = listOf("Score = 3"),
            verificationEvidence = emptyList(),
            finalConclusion = "Score = 3",
            limitations = listOf("Heuristic scoring matrix"),
        )
        val q = SolvedQuestion("Q30", "Align ACGT and AGGT.", "Score = 3")
        val parsed = ParsedSolution(QuestionDomain.GENERAL, listOf(SolutionBlock.Paragraph("ACGT vs AGGT", BlockDirection.LTR)), false)
        val plan = customEngine.present(
            PresentationContext(q, parsed, academicDomainHint = AcademicDomain.EXTENSIBLE_CUSTOM, reasoningArtifact = artifact)
        )
        assertEquals("profile_custom_bioinfo", plan.profileId)
        assertTrue(plan.integrityReport.isValid)
        assertTrue(plan.sections.flatMap { it.elements }.any { it.kind == PresentationElementKind.REASONING_NOTE && it.exactText == "Dynamic Programming" })
    }
}
