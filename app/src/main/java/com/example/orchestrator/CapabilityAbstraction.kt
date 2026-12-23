package com.example.orchestrator

import com.example.tools.ToolExecutionContext
import com.example.tools.ToolExecutionManager
import com.example.tools.ToolExecutionStatus
import com.example.tools.ToolProvenance
import com.example.tools.ToolRegistry

/**
 * Standard capability identifiers. Capabilities use open string IDs so Phase 5 and third-party
 * or domain-specific extensions can register new IDs without altering core orchestrator types.
 */
object CapabilityIds {
    const val DIRECT_REASONING = "direct_reasoning"
    const val LOGICAL_REASONING = "logical_reasoning"
    const val NUMERICAL_COMPUTATION = "numerical_computation"
    const val SYMBOLIC_MATHEMATICS = "symbolic_mathematics"
    const val MATHEMATICAL_VERIFICATION = "mathematical_verification"
    const val LP_VALIDATION = "lp_validation"
    const val PROGRAMMING_ANALYSIS = "programming_analysis"
    const val CODE_EXECUTION = "code_execution"
    const val TABLE_ANALYSIS = "table_analysis"
    const val IMAGE_UNDERSTANDING = "image_understanding"
    const val PATTERN_ANALYSIS = "pattern_analysis"
    const val EXTERNAL_RETRIEVAL = "external_retrieval"
    const val PHYSICS_ANALYSIS = "physics_analysis"
    const val ELECTRONICS_ANALYSIS = "electronics_analysis"
    const val STATISTICS_ANALYSIS = "statistics_analysis"
    const val NETWORKING_ANALYSIS = "networking_analysis"
}

enum class CapabilityCategory {
    REASONING,
    COMPUTATION,
    VERIFICATION,
    EXECUTION,
    ANALYSIS,
    RETRIEVAL,
    DOMAIN_SPECIALIST,
}

enum class CapabilityAvailability {
    AVAILABLE,
    NOT_AVAILABLE,
    PLANNED,
    DISABLED,
}

enum class CapabilityNecessity {
    NECESSARY,
    OPTIONAL,
    UNNECESSARY,
}

enum class CapabilityStatus {
    SUCCEEDED,
    NOT_AVAILABLE,
    PLANNED,
    SKIPPED,
    FAILED,
    TIMEOUT,
    BLOCKED_DEPENDENCY,
}

data class CapabilityDescriptor(
    val id: String,
    val displayName: String,
    val category: CapabilityCategory,
    val availability: CapabilityAvailability,
    val supportedDomains: Set<AcademicDomain> = emptySet(),
    val supportedIntents: Set<TaskIntent> = emptySet(),
    val executionOrderHint: Int = 50,
    val description: String = "",
)

data class CapabilityEvaluation(
    val capabilityId: String,
    val necessity: CapabilityNecessity,
    val reason: String,
    val dependencies: List<String> = emptyList(),
    val expectedOutputs: List<String> = emptyList(),
    val executionOrderHint: Int = 50,
)

data class CapabilityRequest(
    val requestId: String,
    val capabilityId: String,
    val operationName: String,
    val understanding: ProblemUnderstanding,
    val analysis: ProblemAnalysis,
    val subproblem: SubproblemNode? = null,
    val inputs: Map<String, String> = emptyMap(),
    val expectedOutputs: List<String> = emptyList(),
    val dependencies: List<String> = emptyList(),
    val timeoutMs: Long = 5_000L,
    val toolRegistry: ToolRegistry? = null,
    val toolExecutionManager: ToolExecutionManager? = null,
    val toolExecutionContext: ToolExecutionContext = ToolExecutionContext(),
)

data class CapabilityExecutionResult(
    val requestId: String,
    val capabilityId: String,
    val status: CapabilityStatus,
    val outputs: Map<String, String> = emptyMap(),
    val keyNumericValues: Map<String, String> = emptyMap(),
    val summary: String = "",
    val confidenceNote: String = "",
    val errorReason: String? = null,
    val durationMs: Long = 0L,
    val isAvailableAndExecuted: Boolean = status == CapabilityStatus.SUCCEEDED,
    val toolProvenance: List<ToolProvenance> = emptyList(),
    val toolStatuses: Map<String, ToolExecutionStatus> = emptyMap(),
)

/**
 * Extensible Phase 4/Phase 5 capability contract.
 * Implementations self-describe their applicability so new capabilities can be plugged into
 * [CapabilityRegistry] without modifying [AutonomousDecisionEngine].
 */
interface OrchestrationCapability {
    val descriptor: CapabilityDescriptor

    fun evaluateApplicability(
        understanding: ProblemUnderstanding,
        analysis: ProblemAnalysis,
    ): CapabilityEvaluation?

    fun execute(request: CapabilityRequest): CapabilityExecutionResult
}

data class CapabilityDecisionEntry(
    val descriptor: CapabilityDescriptor,
    val necessity: CapabilityNecessity,
    val reason: String,
    val dependencies: List<String>,
    val expectedOutputs: List<String>,
    val parallelGroup: Int,
)

data class OrchestrationPlan(
    val selectedCapabilities: List<CapabilityDecisionEntry>,
    val unnecessaryCapabilities: List<CapabilityDecisionEntry>,
    val executionOrder: List<String>,
    val dependencyGraph: Map<String, List<String>>,
    val parallelGroups: List<List<String>>,
    val verificationRequirements: VerificationPlan,
    val expectedOutputs: List<String>,
    val stopConditions: List<String>,
    val unresolvedLimitations: List<String>,
    val isDirectReasoningOnly: Boolean,
)

data class OrchestrationResult(
    val understanding: ProblemUnderstanding,
    val analysis: ProblemAnalysis,
    val decomposition: DecompositionPlan,
    val reasoningPlan: ReasoningPlan,
    val orchestrationPlan: OrchestrationPlan,
    val capabilityResults: Map<String, CapabilityExecutionResult>,
    val subproblemResults: List<SubproblemResult>,
    val contradictions: ContradictionReport,
    val verificationOutcome: VerificationOutcome,
    val reasoningArtifact: ReasoningArtifact,
    val parsedCompatibleBlocksJson: String,
    val canPresentAsVerified: Boolean,
    val unresolvedLimitations: List<String>,
    val toolProvenance: List<ToolProvenance> = emptyList(),
    val domainIntelligence: com.example.domains.AggregatedDomainIntelligence? = null,
    val verificationReport: com.example.verification.VerificationReport? = null,
    val correctionHistory: com.example.verification.CorrectionHistory? = null,
)

/**
 * Mutable, thread-safe registry holding both Phase 4 built-in capabilities/placeholders
 * and dynamically registered Phase 5 tools or custom domain engines.
 */
class CapabilityRegistry {

    private val capabilities = linkedMapOf<String, OrchestrationCapability>()

    @Synchronized
    fun register(capability: OrchestrationCapability) {
        capabilities[capability.descriptor.id] = capability
    }

    @Synchronized
    fun unregister(capabilityId: String) {
        capabilities.remove(capabilityId)
    }

    @Synchronized
    fun get(capabilityId: String): OrchestrationCapability? = capabilities[capabilityId]

    @Synchronized
    fun all(): List<OrchestrationCapability> = capabilities.values.toList()

    @Synchronized
    fun availableIds(): Set<String> = capabilities.values
        .filter { it.descriptor.availability == CapabilityAvailability.AVAILABLE }
        .map { it.descriptor.id }
        .toSet()
}
