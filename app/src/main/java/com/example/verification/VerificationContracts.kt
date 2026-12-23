package com.example.verification

import com.example.ai.ExtractedTableSpec
import com.example.ai.VisualUnderstandingResult
import com.example.camera.ImageQualityAssessment
import com.example.data.SolvedQuestion
import com.example.domains.AggregatedDomainIntelligence
import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.ConsolidatedVerificationStatus
import com.example.orchestrator.ProblemInput
import com.example.orchestrator.ProblemUnderstanding
import com.example.tools.DefaultToolRegistryFactory
import com.example.tools.ToolExecutionContext
import com.example.tools.ToolExecutionManager
import com.example.tools.ToolProvenance
import com.example.tools.ToolRegistry
import org.json.JSONObject

enum class VerificationLayer(val key: String, val displayName: String) {
    STRUCTURAL("structural", "Layer A — Structural Verification"),
    METHODOLOGY("methodology", "Layer B — Methodology Verification"),
    NUMERICAL("numerical", "Layer C — Numerical Verification"),
    DOMAIN_SPECIFIC("domain_specific", "Layer D — Domain-Specific Verification"),
    CROSS_STEP_CONSISTENCY("cross_step_consistency", "Layer E — Cross-Step Consistency"),
    VISUAL_RELIABILITY("visual_reliability", "Visual & Table Reliability"),
    EVIDENCE_SUMMARY("evidence_summary", "Layer F — Evidence & Reliability Summary"),
}

enum class EvidenceReliability(val key: String, val isIndependent: Boolean) {
    INDEPENDENT_DETERMINISTIC("independent_deterministic", true),
    STRUCTURAL_CONSISTENCY_ONLY("structural_consistency_only", false),
    HEURISTIC_ASSESSMENT("heuristic_assessment", false),
    UNVERIFIED_TOOL_UNAVAILABLE("unverified_tool_unavailable", false),
    LLM_SELF_CHECK_NON_INDEPENDENT("llm_self_check_non_independent", false),
}

enum class VerificationSeverity {
    INFO,
    WARNING,
    CRITICAL,
}

data class VerificationPolicy(
    val maxCorrectionAttempts: Int = 1,
    val numericTolerance: Double = 1e-6,
    val relativeTolerance: Double = 1e-4,
    val requireIndependentEvidenceForVerified: Boolean = true,
    val allowSpeculativeCorrection: Boolean = false,
    val blockVerificationOnVisualUncertainty: Boolean = true,
    val toolTimeoutOverrideMs: Long? = null,
    val stopOnBudgetExhausted: Boolean = true,
    val enableCrossStepCheck: Boolean = true,
    val enableDomainVerifiers: Boolean = true,
) {
    init {
        require(maxCorrectionAttempts >= 0) { "maxCorrectionAttempts must be >= 0." }
        require(numericTolerance >= 0.0) { "numericTolerance must be >= 0." }
        require(relativeTolerance >= 0.0) { "relativeTolerance must be >= 0." }
    }
}

data class SolutionClaim(
    val claimId: String,
    val label: String,
    val expressionOrText: String,
    val leftExpression: String? = null,
    val claimedValue: String? = null,
    val claimedNumeric: Double? = null,
    val unit: String = "",
    val stepIndex: Int? = null,
    val isCritical: Boolean = true,
    val isFinalAnswer: Boolean = false,
    val source: String = "solution",
)

data class SolutionStepTarget(
    val stepIndex: Int,
    val rawText: String,
    val equations: List<String> = emptyList(),
    val variableAssignments: Map<String, Pair<Double, String>> = emptyMap(),
    val units: List<String> = emptyList(),
    val isFinalStep: Boolean = false,
)

data class CandidateSolution(
    val questionText: String,
    val steps: List<String> = emptyList(),
    val finalAnswer: String = "",
    val methodologyUsed: String = "",
    val assumptions: List<String> = emptyList(),
    val sourceQuestion: SolvedQuestion? = null,
    val explicitClaims: List<SolutionClaim> = emptyList(),
    val codeSnippets: List<String> = emptyList(),
    val tables: List<ExtractedTableSpec> = emptyList(),
    val metadata: Map<String, String> = emptyMap(),
    val structuredToolPayloads: Map<String, String> = emptyMap(),
) {
    fun toSolvedQuestion(number: String = "Q1", questionType: String = ""): SolvedQuestion =
        sourceQuestion?.copy(
            questionText = sourceQuestion.questionText.ifBlank { questionText },
            steps = steps.ifEmpty { sourceQuestion.steps },
            finalAnswer = finalAnswer.ifBlank { sourceQuestion.finalAnswer },
        ) ?: SolvedQuestion(
            number = number,
            questionText = questionText,
            steps = steps,
            finalAnswer = finalAnswer,
            questionType = questionType,
        )
}

data class VerificationContext(
    val problemInput: ProblemInput,
    val understanding: ProblemUnderstanding,
    val domainIntelligence: AggregatedDomainIntelligence? = null,
    val solution: CandidateSolution,
    val policy: VerificationPolicy = VerificationPolicy(),
    val toolRegistry: ToolRegistry = DefaultToolRegistryFactory.createDefault(),
    val toolExecutionManager: ToolExecutionManager? = null,
    val visualResult: VisualUnderstandingResult? = problemInput.visualResult,
    val imageQuality: ImageQualityAssessment? = problemInput.imageQuality,
    val mathVerificationJson: JSONObject? = null,
    val programmingVerificationJson: JSONObject? = null,
    val visualExtractionJson: JSONObject? = null,
    val toolExecutionContext: ToolExecutionContext = ToolExecutionContext(),
    val attemptNumber: Int = 0,
    val isCorrectedPass: Boolean = false,
    val metadata: Map<String, String> = emptyMap(),
)

data class VerificationEvidence(
    val evidenceId: String,
    val layer: VerificationLayer,
    val targetId: String,
    val whatWasChecked: String,
    val verificationMethod: String,
    val inputs: Map<String, String> = emptyMap(),
    val expectedConditions: String = "",
    val actualResult: String = "",
    val supportingDetail: String = "",
    val provenance: String,
    val limitations: List<String> = emptyList(),
    val reliability: EvidenceReliability,
    val independentlyVerified: Boolean = reliability.isIndependent,
    val status: ConsolidatedVerificationStatus,
    val severity: VerificationSeverity = VerificationSeverity.INFO,
    val toolProvenance: ToolProvenance? = null,
)

data class ClaimVerificationResult(
    val claimId: String,
    val label: String,
    val status: ConsolidatedVerificationStatus,
    val severity: VerificationSeverity,
    val evidenceIds: List<String>,
    val summary: String,
    val expectedValue: String? = null,
    val actualValue: String? = null,
    val independentlyVerified: Boolean,
    val isCritical: Boolean,
)

data class StepVerificationResult(
    val stepIndex: Int,
    val stepText: String,
    val status: ConsolidatedVerificationStatus,
    val completenessOk: Boolean,
    val issues: List<String>,
    val evidenceIds: List<String>,
    val claimResults: List<ClaimVerificationResult>,
    val isCritical: Boolean = true,
)

data class LayerVerificationOutcome(
    val layer: VerificationLayer,
    val status: ConsolidatedVerificationStatus,
    val summary: String,
    val evidence: List<VerificationEvidence> = emptyList(),
    val issues: List<String> = emptyList(),
    val limitations: List<String> = emptyList(),
    val executed: Boolean = true,
    val independentlyVerified: Boolean = false,
)

data class VerificationReport(
    val reportId: String,
    val attemptNumber: Int,
    val overallStatus: ConsolidatedVerificationStatus,
    val isComplete: Boolean,
    val canClaimIndependentlyVerified: Boolean,
    val isVisualAccuracyIndependentlyVerified: Boolean = false,
    val layerOutcomes: List<LayerVerificationOutcome>,
    val stepResults: List<StepVerificationResult>,
    val claimResults: List<ClaimVerificationResult>,
    val evidenceList: List<VerificationEvidence>,
    val toolProvenance: List<ToolProvenance> = emptyList(),
    val verifiedScope: List<String> = emptyList(),
    val unverifiedScope: List<String> = emptyList(),
    val invalidFindings: List<String> = emptyList(),
    val missingDataFindings: List<String> = emptyList(),
    val limitations: List<String> = emptyList(),
    val recommendedCorrectionTrigger: Boolean = false,
    val originalSolutionSnapshot: CandidateSolution,
    val statusReason: String,
)

data class CorrectionChange(
    val component: String,
    val targetId: String,
    val beforeValue: String,
    val afterValue: String,
    val reason: String,
)

data class CorrectionProposal(
    val proposalId: String,
    val attemptNumber: Int,
    val triggerEvidenceIds: List<String>,
    val reason: String,
    val changes: List<CorrectionChange>,
    val correctedSolution: CandidateSolution,
    val requiresExternalInput: Boolean = false,
    val isSpeculative: Boolean = false,
)

data class CorrectionAttemptRecord(
    val attemptNumber: Int,
    val proposal: CorrectionProposal,
    val beforeReport: VerificationReport,
    val afterReport: VerificationReport,
    val applied: Boolean,
    val outcomeSummary: String,
)

data class CorrectionHistory(
    val originalSolution: CandidateSolution,
    val originalReport: VerificationReport,
    val attempts: List<CorrectionAttemptRecord>,
    val finalSolution: CandidateSolution,
    val finalReport: VerificationReport,
    val stoppedReason: String,
    val budgetExhausted: Boolean,
) {
    val totalCorrectionsAttempted: Int get() = attempts.size
    val totalCorrectionsApplied: Int get() = attempts.count { it.applied }
    val wasCorrected: Boolean get() = totalCorrectionsApplied > 0
}

/**
 * Pluggable Layer D domain-specific verifier contract.
 * Adding new academic domain verifiers requires registering an implementation in
 * [DomainVerifierRegistry] without editing [UniversalVerificationEngine].
 */
interface DomainVerifier {
    val verifierId: String
    val displayName: String
    val supportedDomains: Set<AcademicDomain>

    fun isApplicable(context: VerificationContext): Boolean

    fun verify(context: VerificationContext): DomainVerifierResult
}

data class DomainVerifierResult(
    val verifierId: String,
    val domain: AcademicDomain,
    val status: ConsolidatedVerificationStatus,
    val summary: String,
    val evidence: List<VerificationEvidence> = emptyList(),
    val issues: List<String> = emptyList(),
    val limitations: List<String> = emptyList(),
    val independentlyVerified: Boolean = false,
    val toolProvenance: List<ToolProvenance> = emptyList(),
)

/**
 * Thread-safe registry for pluggable Layer D [DomainVerifier] implementations.
 */
class DomainVerifierRegistry {

    private val verifiers = linkedMapOf<String, DomainVerifier>()

    @Synchronized
    fun register(verifier: DomainVerifier) {
        if (verifier.verifierId.isBlank()) {
            throw IllegalArgumentException("Domain verifierId must be non-blank.")
        }
        if (verifiers.containsKey(verifier.verifierId)) {
            throw IllegalStateException("Domain verifier '${verifier.verifierId}' is already registered.")
        }
        verifiers[verifier.verifierId] = verifier
    }

    @Synchronized
    fun registerAll(vararg items: DomainVerifier) {
        items.forEach(::register)
    }

    @Synchronized
    fun unregister(verifierId: String): Boolean = verifiers.remove(verifierId) != null

    @Synchronized
    fun get(verifierId: String): DomainVerifier? = verifiers[verifierId]

    @Synchronized
    fun all(): List<DomainVerifier> = verifiers.values.toList()

    @Synchronized
    fun ids(): Set<String> = verifiers.keys.toSet()
}

/**
 * Pluggable evidence-driven self-correction strategy.
 */
interface CorrectionStrategy {
    val strategyId: String

    fun propose(
        context: VerificationContext,
        report: VerificationReport,
        attemptNumber: Int,
    ): CorrectionProposal?
}
