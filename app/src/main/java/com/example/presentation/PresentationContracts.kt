package com.example.presentation

import com.example.ai.VisualUnderstandingResult
import com.example.data.SolvedQuestion
import com.example.domains.AggregatedDomainIntelligence
import com.example.domains.MixedDomainDependency
import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.ConsolidatedVerificationStatus
import com.example.orchestrator.ReasoningArtifact
import com.example.orchestrator.TaskIntent
import com.example.ui.solution.BlockDirection
import com.example.ui.solution.ParsedSolution
import com.example.ui.solution.QuestionDomain
import com.example.ui.solution.SolutionBlock
import com.example.verification.CorrectionHistory
import com.example.verification.EvidenceReliability
import com.example.verification.VerificationReport

/**
 * Presentation layout style hint guiding how an optional UI layer displays a [PresentationPlan].
 * Does not alter underlying content or trigger AI regeneration.
 */
enum class PresentationStyle(val key: String) {
    CLASSIC_FALLBACK("classic_fallback"),
    STRUCTURED_DERIVATION("structured_derivation"),
    OPTIMIZATION_WORKBENCH("optimization_workbench"),
    ENGINEERING_SPEC("engineering_spec"),
    STATISTICAL_REPORT("statistical_report"),
    CODE_WALKTHROUGH("code_walkthrough"),
    FORMAL_PROOF_LOGIC("formal_proof_logic"),
    NETWORK_ANALYSIS("network_analysis"),
    SCIENTIFIC_LAB_NOTE("scientific_lab_note"),
    MIXED_DOMAIN_COMPOSITE("mixed_domain_composite"),
    GENERAL_EDUCATIONAL("general_educational"),
}

/**
 * Domain-agnostic semantic role for an organized section inside a [PresentationPlan].
 */
enum class PresentationSectionRole(val key: String) {
    PROBLEM_STATEMENT("problem_statement"),
    GIVEN_DATA("given_data"),
    OBJECTIVE_OR_REQUIRED("objective_or_required"),
    DECISION_VARIABLES("decision_variables"),
    CONSTRAINTS("constraints"),
    FEASIBLE_REGION("feasible_region"),
    MODEL_OR_CONCEPT("model_or_concept"),
    FORMULAS_AND_EQUATIONS("formulas_and_equations"),
    UNIT_NORMALIZATION("unit_normalization"),
    METHODOLOGY_OR_APPROACH("methodology_or_approach"),
    ALGORITHM_OR_REPRESENTATION("algorithm_or_representation"),
    TRUTH_TABLE_OR_LOGIC("truth_table_or_logic"),
    COMPLETE_CODE("complete_code"),
    CODE_EXPLANATION("code_explanation"),
    STEP_BY_STEP_DERIVATION("step_by_step_derivation"),
    INTERMEDIATE_CALCULATIONS("intermediate_calculations"),
    OUTPUT_OR_TRACE("output_or_trace"),
    COMPLEXITY_ANALYSIS("complexity_analysis"),
    TABLES_AND_DATA("tables_and_data"),
    VISUALS_AND_CHARTS("visuals_and_charts"),
    INTERPRETATION("interpretation"),
    ASSUMPTIONS_AND_LIMITATIONS("assumptions_and_limitations"),
    FINAL_RESULT("final_result"),
    VERIFICATION_NOTES("verification_notes"),
    CORRECTION_HISTORY("correction_history"),
    SUBPROBLEM_GROUP("subproblem_group"),
    ADDITIONAL_CONTENT("additional_content"),
}

/**
 * Explicit element kinds inside a [PresentationSection], preserving exact source references.
 */
enum class PresentationElementKind(val key: String) {
    SOLUTION_BLOCK("solution_block"),
    STEP_TEXT("step_text"),
    FINAL_ANSWER("final_answer"),
    REASONING_NOTE("reasoning_note"),
    VERIFICATION_BADGE("verification_badge"),
    VERIFICATION_FINDING("verification_finding"),
    CORRECTION_RECORD("correction_record"),
    VISUAL_UNCERTAINTY_WARNING("visual_uncertainty_warning"),
    ASSUMPTION_NOTE("assumption_note"),
    DEPENDENCY_LINK("dependency_link"),
}

/**
 * Single traceable item inside a [PresentationSection].
 * When wrapping a [SolutionBlock], [sourceBlock] holds the exact original reference without copying
 * or mutating its code, equation, table, or chart values.
 */
data class PresentationElement(
    val elementId: String,
    val kind: PresentationElementKind,
    val sourceBlockId: String? = null,
    val sourceBlock: SolutionBlock? = null,
    val sourceStepIndex: Int? = null,
    val label: String = "",
    val exactText: String = "",
    val direction: BlockDirection = BlockDirection.LTR,
    val languageHint: String = "",
    val stepNumber: Int? = null,
    val isVerified: Boolean? = null,
    val verificationStatus: ConsolidatedVerificationStatus? = null,
    val warnings: List<String> = emptyList(),
    val metadata: Map<String, String> = emptyMap(),
)

/**
 * Ordered educational section within a [PresentationPlan].
 * Supports mixed-domain boundary tagging and explicit upstream section dependencies.
 */
data class PresentationSection(
    val sectionId: String,
    val role: PresentationSectionRole,
    val title: String,
    val arabicTitle: String = "",
    val order: Int,
    val domainTag: AcademicDomain? = null,
    val dependsOnSectionIds: List<String> = emptyList(),
    val elements: List<PresentationElement> = emptyList(),
    val isMetadataSection: Boolean = false,
    val collapsibleByDefault: Boolean = false,
    val notes: List<String> = emptyList(),
) {
    val isEmpty: Boolean get() = elements.isEmpty() && notes.isEmpty()
}

/**
 * Definition of a single section slot inside a [PresentationProfile].
 */
data class ProfileSectionSpec(
    val role: PresentationSectionRole,
    val title: String,
    val arabicTitle: String = "",
    val order: Int,
    val collapsibleByDefault: Boolean = false,
)

/**
 * Domain-aware presentation profile describing section order, labeling, and layout style.
 * Profiles organize existing solution content; they never invent missing answers or values.
 */
data class PresentationProfile(
    val profileId: String,
    val displayName: String,
    val domain: AcademicDomain,
    val style: PresentationStyle,
    val sectionSpecs: List<ProfileSectionSpec>,
    val supportsMixedDomain: Boolean = true,
)

/**
 * Separated verification summary derived from Phase 7 [VerificationReport] and [CorrectionHistory].
 * Never merged into or allowed to mutate original solution content.
 */
data class PresentationVerificationSummary(
    val overallStatus: ConsolidatedVerificationStatus,
    val canClaimIndependentlyVerified: Boolean,
    val isVisualAccuracyIndependentlyVerified: Boolean,
    val statusLabel: String,
    val statusExplanation: String,
    val verifiedScope: List<String> = emptyList(),
    val unverifiedScope: List<String> = emptyList(),
    val invalidFindings: List<String> = emptyList(),
    val missingDataFindings: List<String> = emptyList(),
    val limitations: List<String> = emptyList(),
    val stepStatuses: Map<Int, ConsolidatedVerificationStatus> = emptyMap(),
    val hasSevereVisualUncertainty: Boolean = false,
    val visualUncertaintyWarnings: List<String> = emptyList(),
    val correctionWasApplied: Boolean = false,
    val correctionAttemptCount: Int = 0,
    val correctionBudgetExhausted: Boolean = false,
    val correctionStoppedReason: String = "",
    val highestReliability: EvidenceReliability? = null,
    val isHeuristicOnly: Boolean = false,
    val compactSchemaFallbackUsed: Boolean = false,
)

/**
 * Deterministic issue emitted by [PresentationIntegrityValidator] when a transformed presentation
 * risks losing, altering, inventing, or misrepresenting original solution data.
 */
data class PresentationIntegrityIssue(
    val code: String,
    val message: String,
    val targetId: String = "",
    val isCritical: Boolean = true,
)

/**
 * Result of validating a [PresentationPlan] against its source [SolvedQuestion] and [ParsedSolution].
 */
data class PresentationIntegrityReport(
    val isValid: Boolean,
    val shouldFallbackToClassic: Boolean,
    val issues: List<PresentationIntegrityIssue> = emptyList(),
    val originalBlockCount: Int = 0,
    val preservedBlockCount: Int = 0,
    val originalStepCount: Int = 0,
    val preservedStepCount: Int = 0,
    val codeBlocksExactMatch: Boolean = true,
    val equationsExactMatch: Boolean = true,
    val tablesExactMatch: Boolean = true,
    val valuesExactMatch: Boolean = true,
    val verificationStatusPreserved: Boolean = true,
    val sectionReferencesValid: Boolean = true,
    val noUnsupportedContentAdded: Boolean = true,
)

/**
 * Complete read-only presentation plan produced by [AdaptivePresentationEngine].
 * Keeps original [sourceQuestion] and [sourceParsedSolution] references intact alongside separated
 * verification metadata and deterministic integrity status.
 */
data class PresentationPlan(
    val planId: String,
    val profileId: String,
    val primaryDomain: AcademicDomain,
    val supportingDomains: List<AcademicDomain> = emptyList(),
    val isMixedDomain: Boolean = false,
    val style: PresentationStyle,
    val sections: List<PresentationSection>,
    val blockIdMap: Map<String, Int>,
    val sectionDependencyGraph: Map<String, List<String>> = emptyMap(),
    val verificationSummary: PresentationVerificationSummary? = null,
    val correctionHistory: CorrectionHistory? = null,
    val integrityReport: PresentationIntegrityReport,
    val usedFallbackToClassic: Boolean = false,
    val fallbackReason: String? = null,
    val warnings: List<String> = emptyList(),
    val sourceQuestion: SolvedQuestion,
    val sourceParsedSolution: ParsedSolution,
)

/**
 * Inputs entering [AdaptivePresentationEngine].
 * Uses existing Phase 3/4/6/7 models directly without duplicating them.
 */
data class PresentationContext(
    val question: SolvedQuestion,
    val parsedSolution: ParsedSolution,
    val academicDomainHint: AcademicDomain? = null,
    val taskIntent: TaskIntent? = null,
    val domainIntelligence: AggregatedDomainIntelligence? = null,
    val reasoningArtifact: ReasoningArtifact? = null,
    val verificationReport: VerificationReport? = null,
    val correctionHistory: CorrectionHistory? = null,
    val visualResult: VisualUnderstandingResult? = null,
    val mixedDomainDependencies: List<MixedDomainDependency> = domainIntelligence?.dependencies.orEmpty(),
    val preferredStyle: PresentationStyle? = null,
    val questionIndex: Int = 0,
    val metadata: Map<String, String> = emptyMap(),
) {
    /**
     * Resolves the effective primary [AcademicDomain] using explicit hints and Phase 6 metadata
     * before falling back to [ParsedSolution.domain].
     */
    fun resolvePrimaryDomain(): AcademicDomain {
        academicDomainHint?.let { return it }
        domainIntelligence?.primaryDomain?.let { return it }
        return when (parsedSolution.domain) {
            QuestionDomain.MATHEMATICS -> AcademicDomain.MATHEMATICS
            QuestionDomain.PHYSICS -> AcademicDomain.PHYSICS
            QuestionDomain.PROGRAMMING -> AcademicDomain.DATA_STRUCTURES_ALGORITHMS
            QuestionDomain.CPU_SCHEDULING -> AcademicDomain.OPERATIONS_RESEARCH
            QuestionDomain.NETWORKING -> AcademicDomain.COMPUTER_NETWORKS
            QuestionDomain.MULTIPLE_CHOICE -> AcademicDomain.UNKNOWN_DOMAIN
            QuestionDomain.TRUE_FALSE -> AcademicDomain.UNKNOWN_DOMAIN
            QuestionDomain.THEORY -> AcademicDomain.THEORETICAL
            QuestionDomain.GENERAL -> AcademicDomain.UNKNOWN_DOMAIN
        }
    }
}

/**
 * Pluggable domain presentation adapter contract.
 * New academic domains can register an implementation inside [DomainPresentationRegistry]
 * without modifying [AdaptivePresentationEngine].
 */
interface DomainPresentationAdapter {
    val adapterId: String
    val supportedDomains: Set<AcademicDomain>
    val profile: PresentationProfile

    fun isApplicable(context: PresentationContext): Boolean

    /**
     * Classifies a single source [SolutionBlock] into the most suitable [PresentationSectionRole]
     * for this domain without modifying or dropping the block.
     */
    fun classifyBlock(
        block: SolutionBlock,
        blockIndex: Int,
        context: PresentationContext,
    ): PresentationSectionRole
}

/**
 * Thread-safe registry for pluggable [DomainPresentationAdapter] implementations.
 */
class DomainPresentationRegistry {
    private val adapters = linkedMapOf<String, DomainPresentationAdapter>()

    @Synchronized
    fun register(adapter: DomainPresentationAdapter) {
        require(adapter.adapterId.isNotBlank()) { "Adapter ID must be non-blank." }
        adapters[adapter.adapterId] = adapter
    }

    @Synchronized
    fun registerAll(vararg items: DomainPresentationAdapter) {
        items.forEach(::register)
    }

    @Synchronized
    fun unregister(adapterId: String): Boolean = adapters.remove(adapterId) != null

    @Synchronized
    fun get(adapterId: String): DomainPresentationAdapter? = adapters[adapterId]

    @Synchronized
    fun all(): List<DomainPresentationAdapter> = adapters.values.toList()

    @Synchronized
    fun findForDomain(domain: AcademicDomain): DomainPresentationAdapter? =
        adapters.values.firstOrNull { domain in it.supportedDomains }

    @Synchronized
    fun findApplicable(context: PresentationContext): DomainPresentationAdapter? {
        val domain = context.resolvePrimaryDomain()
        return findForDomain(domain) ?: adapters.values.firstOrNull { it.isApplicable(context) }
    }
}
