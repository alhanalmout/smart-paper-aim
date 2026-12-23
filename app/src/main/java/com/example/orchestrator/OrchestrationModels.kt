package com.example.orchestrator

import com.example.ai.ExtractedTableSpec
import com.example.ai.VisualUncertaintyLevel
import com.example.ai.VisualUnderstandingResult
import com.example.camera.ImageQualityAssessment
import com.example.data.SolvedQuestion

/**
 * General-purpose academic domains supported out of the box, with explicit support for
 * [UNKNOWN_DOMAIN], [MIXED_DOMAIN], [INSUFFICIENT_INFORMATION], and runtime-registered
 * [EXTENSIBLE_CUSTOM] domains without altering orchestrator core logic.
 */
enum class AcademicDomain(val key: String, val displayName: String) {
    MATHEMATICS("mathematics", "Mathematics"),
    LINEAR_PROGRAMMING("linear_programming", "Linear Programming"),
    INTEGER_PROGRAMMING("integer_programming", "Integer Programming"),
    PHYSICS("physics", "Physics"),
    ELECTRONICS("electronics", "Electronics"),
    STATISTICS("statistics", "Statistics"),
    PROBABILITY("probability", "Probability"),
    CPP("cpp", "C++"),
    JAVA("java", "Java"),
    PYTHON("python", "Python"),
    DATA_STRUCTURES_ALGORITHMS("data_structures_algorithms", "Data Structures & Algorithms"),
    DIGITAL_LOGIC("digital_logic", "Digital Logic"),
    DISCRETE_MATHEMATICS("discrete_mathematics", "Discrete Mathematics"),
    COMPUTER_NETWORKS("computer_networks", "Computer Networks"),
    OPERATIONS_RESEARCH("operations_research", "Operations Research"),
    THEORETICAL("theoretical", "Theoretical Question"),
    CHEMISTRY("chemistry", "Chemistry"),
    BIOLOGY("biology", "Biology"),
    UNKNOWN_DOMAIN("unknown_domain", "Unknown Domain"),
    MIXED_DOMAIN("mixed_domain", "Mixed Domain"),
    INSUFFICIENT_INFORMATION("insufficient_information", "Insufficient Information"),
    EXTENSIBLE_CUSTOM("extensible_custom", "Custom Registered Domain");

    companion object {
        fun fromKey(raw: String?): AcademicDomain? {
            val norm = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_').orEmpty()
            if (norm.isEmpty()) return null
            return entries.firstOrNull { it.key == norm }
        }
    }
}

enum class TaskIntent(val key: String) {
    CALCULATION("calculation"),
    PROOF_OR_DERIVATION("proof_or_derivation"),
    PROGRAMMING_IMPLEMENTATION("programming_implementation"),
    PROGRAMMING_DEBUGGING("programming_debugging"),
    OUTPUT_TRACING("output_tracing"),
    CONCEPTUAL_EXPLANATION("conceptual_explanation"),
    DATA_ANALYSIS("data_analysis"),
    MULTI_STEP_INTERDISCIPLINARY("multi_step_interdisciplinary"),
    INSUFFICIENT_DATA("insufficient_data"),
}

enum class ExpectedAnswerFormat(val key: String) {
    NUMERIC_WITH_UNITS("numeric_with_units"),
    EXACT_EXPRESSION("exact_expression"),
    OPTIMAL_SOLUTION("optimal_solution"),
    SOURCE_CODE("source_code"),
    DEBUG_PATCH("debug_patch"),
    PROGRAM_OUTPUT("program_output"),
    CONCEPTUAL_TEXT("conceptual_text"),
    PROOF_DERIVATION("proof_derivation"),
    TABLE_ANALYSIS_SUMMARY("table_analysis_summary"),
    MULTI_PART("multi_part"),
    PARTIAL_OR_UNABLE_TO_SOLVE("partial_or_unable_to_solve"),
}

enum class VerificationLevel(val key: String, val severity: Int) {
    LIGHT_CONSISTENCY("light_consistency", 0),
    NUMERICAL_CROSS_CHECK("numerical_cross_check", 1),
    MATHEMATICAL_CONSTRAINT_CHECK("mathematical_constraint_check", 2),
    PROGRAMMING_STRUCTURAL_AND_TRACE_CHECK("programming_structural_and_trace_check", 2),
    VISUAL_UNCERTAINTY_AUDIT("visual_uncertainty_audit", 3),
    MULTI_SUBPROBLEM_CONSISTENCY("multi_subproblem_consistency", 3),
    BLOCKED_UNVERIFIABLE("blocked_unverifiable", 4),
}

enum class ProblemComplexity {
    DIRECT,
    MODERATE,
    MULTI_STAGE,
    DECOMPOSED,
}

enum class ConsolidatedVerificationStatus(val key: String) {
    VERIFIED("verified"),
    PARTIALLY_VERIFIED("partially_verified"),
    UNVERIFIED("unverified"),
    INVALID("invalid"),
    INSUFFICIENT_DATA("insufficient_data"),
    NOT_APPLICABLE("not_applicable"),
}

data class ExtractedFact(
    val name: String,
    val value: String,
    val unit: String = "",
    val source: String = "question_text",
)

data class AttachedVisualArtifacts(
    val tables: List<ExtractedTableSpec> = emptyList(),
    val formulaSnippets: List<String> = emptyList(),
    val codeSnippets: List<String> = emptyList(),
    val diagramNotes: List<String> = emptyList(),
    val chartCount: Int = 0,
) {
    val hasTables: Boolean get() = tables.isNotEmpty()
    val hasUnreadableTableData: Boolean
        get() = tables.any { it.unreadableCellsPresent || it.unreadableCoordinates.isNotEmpty() || it.hasCroppedBorder }
}

/**
 * Raw problem bundle entering Phase 4 orchestration.
 * Preserves original text, extracted artifacts, and visual uncertainty metadata intact.
 */
data class ProblemInput(
    val questionNumber: String = "Q1",
    val problemText: String,
    val subjectHint: String = "",
    val questionTypeHint: String = "",
    val sourceQuestion: SolvedQuestion? = null,
    val visualResult: VisualUnderstandingResult? = null,
    val imageQuality: ImageQualityAssessment? = null,
    val mathVerificationRawJson: String = "",
    val programmingVerificationRawJson: String = "",
    val extraTables: List<ExtractedTableSpec> = emptyList(),
    val codeSnippets: List<String> = emptyList(),
    val contextMetadata: Map<String, String> = emptyMap(),
)

data class ProblemUnderstanding(
    val originalStatement: String,
    val questionNumber: String,
    val primaryDomain: AcademicDomain,
    val secondaryDomains: List<AcademicDomain> = emptyList(),
    val customDomainId: String? = null,
    val subdomain: String = "",
    val taskIntent: TaskIntent,
    val knownData: List<ExtractedFact> = emptyList(),
    val unknowns: List<String> = emptyList(),
    val constraints: List<String> = emptyList(),
    val unitsAndDimensions: List<String> = emptyList(),
    val expectedAnswerFormat: ExpectedAnswerFormat,
    val artifacts: AttachedVisualArtifacts = AttachedVisualArtifacts(),
    val missingOrAmbiguousInfo: List<String> = emptyList(),
    val visualUncertainty: VisualUncertaintyLevel = VisualUncertaintyLevel.CLEAR,
    val isInformationSufficient: Boolean = true,
    val requiredVerificationLevel: VerificationLevel = VerificationLevel.LIGHT_CONSISTENCY,
    val sourceQuestion: SolvedQuestion? = null,
    val mathVerificationRawJson: String = "",
    val programmingVerificationRawJson: String = "",
    val visualResult: VisualUnderstandingResult? = null,
    val imageQuality: ImageQualityAssessment? = null,
)

data class SolutionMethodRecommendation(
    val methodName: String,
    val rationale: String,
    val priority: Int = 1,
    val methodologyId: String? = null,
)

data class ProblemAnalysis(
    val whatToSolve: String,
    val availableInformationSummary: String,
    val missingInformation: List<String>,
    val applicableRelationships: List<String>,
    val canSolveDirectly: Boolean,
    val needsDecomposition: Boolean,
    val complexity: ProblemComplexity,
    val applicableMethods: List<SolutionMethodRecommendation>,
    val failureRisks: List<String>,
    val verificationStrategySummary: String,
    val domainIntelligence: com.example.domains.AggregatedDomainIntelligence? = null,
)

data class ReasoningStepPlan(
    val stepOrder: Int,
    val title: String,
    val purpose: String,
    val expectedArtifact: String,
    val requiredCapabilities: List<String> = emptyList(),
    val verificationCheckpoint: String = "",
)

data class ReasoningPlan(
    val strategyName: String,
    val isDirectPath: Boolean,
    val steps: List<ReasoningStepPlan>,
    val adaptationReason: String,
)

/**
 * Concise, user-safe reasoning transparency record (never exposes hidden chain-of-thought).
 */
data class ReasoningArtifact(
    val problemInterpretation: String,
    val givenInformation: List<String>,
    val selectedMethod: String,
    val solutionSteps: List<String>,
    val intermediateResults: List<String>,
    val verificationEvidence: List<String>,
    val finalConclusion: String,
    val limitations: List<String> = emptyList(),
)

data class SubproblemNode(
    val id: String,
    val orderIndex: Int,
    val title: String,
    val promptFragment: String,
    val domain: AcademicDomain,
    val intent: TaskIntent,
    val dependsOn: List<String> = emptyList(),
    val parallelGroup: Int = 0,
    val expectedOutput: String,
    val verificationCriteria: List<String>,
)

data class DecompositionPlan(
    val wasDecomposed: Boolean,
    val reason: String,
    val subproblems: List<SubproblemNode>,
)

data class SubproblemResult(
    val subproblemId: String,
    val status: ConsolidatedVerificationStatus,
    val summaryOutput: String,
    val keyValues: Map<String, String> = emptyMap(),
    val issues: List<String> = emptyList(),
)

data class ContradictionReport(
    val hasContradictions: Boolean,
    val descriptions: List<String> = emptyList(),
)

data class VerificationCheckItem(
    val checkId: String,
    val capabilityId: String,
    val title: String,
    val required: Boolean,
    val reason: String,
    val avoidsFalseAccuracyClaim: String,
)

data class VerificationPlan(
    val level: VerificationLevel,
    val checks: List<VerificationCheckItem>,
    val maxCorrectionAttempts: Int = 1,
    val stopConditions: List<String>,
)

data class CorrectionDirective(
    val shouldAttemptCorrection: Boolean,
    val currentAttempt: Int,
    val maxAttempts: Int,
    val reason: String,
    val correctiveFocus: List<String> = emptyList(),
)

data class VerificationOutcome(
    val overallStatus: ConsolidatedVerificationStatus,
    val checkResults: Map<String, CapabilityExecutionResult>,
    val verifiedClaims: List<String>,
    val unverifiedClaims: List<String>,
    val invalidFindings: List<String>,
    val correctionDirective: CorrectionDirective,
    val summaryMessage: String,
)
