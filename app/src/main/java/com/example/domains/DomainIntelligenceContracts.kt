package com.example.domains

import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.ProblemUnderstanding
import com.example.orchestrator.TaskIntent
import com.example.tools.ToolAvailability

object DomainEngineIds {
    const val MATHEMATICS = "domain_engine_mathematics"
    const val PHYSICS_ELECTRONICS = "domain_engine_physics_electronics"
    const val STATISTICS_PROBABILITY = "domain_engine_statistics_probability"
    const val OPERATIONS_RESEARCH = "domain_engine_operations_research"
    const val PROGRAMMING_DSA = "domain_engine_programming_dsa"
    const val DIGITAL_LOGIC_DISCRETE = "domain_engine_digital_logic_discrete"
    const val COMPUTER_NETWORKS = "domain_engine_computer_networks"
    const val CHEMISTRY_BIOLOGY = "domain_engine_chemistry_biology"
}

enum class DomainConfidenceLevel(val key: String) {
    HIGH("high"),
    MEDIUM("medium"),
    LOW("low"),
    INSUFFICIENT("insufficient"),
}

data class DomainQuantity(
    val symbol: String,
    val value: String? = null,
    val unit: String = "",
    val isUnknown: Boolean = false,
    val source: String = "problem_text",
)

data class DomainUnitCheck(
    val category: String,
    val detectedUnits: List<String>,
    val hasInconsistency: Boolean,
    val note: String,
)

data class DomainAssumption(
    val id: String,
    val statement: String,
    val sourceEngineId: String,
    val category: String = "general",
    val isConflictSensitive: Boolean = false,
)

data class CandidateMethodology(
    val methodId: String,
    val name: String,
    val description: String,
    val applicableConditions: List<String>,
    val requiredInputs: List<String>,
    val expectedOutputs: List<String>,
    val preconditions: List<String>,
    val limitations: List<String>,
    val requiredCapabilitiesOrTools: List<String>,
    val verificationStrategy: String,
    val suitabilityScore: Double,
    val selected: Boolean,
    val decisionReason: String,
)

data class DomainStepBlueprint(
    val order: Int,
    val title: String,
    val description: String,
    val dependsOnOrders: List<Int> = emptyList(),
    val expectedOutput: String,
)

data class DomainVerificationRequirement(
    val checkId: String,
    val title: String,
    val requiredCapabilityOrValidator: String,
    val mandatory: Boolean,
    val rationale: String,
    val avoidsFalseClaim: String,
)

data class RecommendedToolRef(
    val toolId: String,
    val operationHint: String = "",
    val required: Boolean = false,
    val expectedAvailability: ToolAvailability,
    val rationale: String,
)

data class DomainEngineEvaluation(
    val engineId: String,
    val domain: AcademicDomain,
    val relevanceScore: Double,
    val confidence: DomainConfidenceLevel,
    val reason: String,
    val isPrimaryCandidate: Boolean = false,
)

data class DomainAnalysisResult(
    val engineId: String,
    val domain: AcademicDomain,
    val subdisciplines: List<String>,
    val confidence: DomainConfidenceLevel,
    val confidenceScore: Double,
    val taskIntent: TaskIntent,
    val relevantConcepts: List<String>,
    val requiredFacts: List<String>,
    val knownQuantities: List<DomainQuantity>,
    val unknownQuantities: List<DomainQuantity>,
    val unitChecks: List<DomainUnitCheck>,
    val constraints: List<String>,
    val assumptions: List<DomainAssumption>,
    val applicableLawsOrFormulas: List<String>,
    val candidateMethodologies: List<CandidateMethodology>,
    val stepBlueprints: List<DomainStepBlueprint>,
    val missingInformation: List<String>,
    val ambiguities: List<String>,
    val edgeCases: List<String> = emptyList(),
    val recommendedTools: List<RecommendedToolRef>,
    val verificationRequirements: List<DomainVerificationRequirement>,
    val unsupportedOrUncertainConditions: List<String>,
    val domainSpecificMetadata: Map<String, String> = emptyMap(),
)

data class MixedDomainDependency(
    val fromEngineId: String,
    val toEngineId: String,
    val artifactTransferred: String,
    val reason: String,
)

data class MixedDomainConflict(
    val conflictId: String,
    val engineIds: List<String>,
    val description: String,
    val severity: String = "warning",
)

data class AggregatedDomainIntelligence(
    val primaryDomain: AcademicDomain,
    val supportingDomains: List<AcademicDomain>,
    val isMixedDomain: Boolean,
    val isUnknownDomain: Boolean,
    val isAmbiguous: Boolean,
    val evaluations: List<DomainEngineEvaluation>,
    val engineResults: List<DomainAnalysisResult>,
    val dependencies: List<MixedDomainDependency>,
    val conflicts: List<MixedDomainConflict>,
    val allCandidateMethodologies: List<CandidateMethodology>,
    val allRecommendedTools: List<RecommendedToolRef>,
    val allVerificationRequirements: List<DomainVerificationRequirement>,
    val aggregatedMissingInfo: List<String>,
    val aggregatedUnsupportedConditions: List<String>,
)

/**
 * Shared contract implemented by every Phase 6 Domain Intelligence Engine.
 * Engines analyze general problem structures without hardcoding textbook problems or answers.
 */
interface DomainIntelligenceEngine {
    val engineId: String
    val displayName: String
    val supportedDomains: Set<AcademicDomain>

    fun evaluateRelevance(understanding: ProblemUnderstanding): DomainEngineEvaluation?

    fun analyze(understanding: ProblemUnderstanding): DomainAnalysisResult
}

/**
 * Thread-safe extensible registry for Phase 6 Domain Intelligence Engines.
 * Adding a new engine does not require modifying [com.example.orchestrator.AutonomousDecisionEngine].
 */
class DomainEngineRegistry {

    private val engines = linkedMapOf<String, DomainIntelligenceEngine>()

    @Synchronized
    fun register(engine: DomainIntelligenceEngine) {
        if (engine.engineId.isBlank()) {
            throw IllegalArgumentException("Domain engineId must be non-blank.")
        }
        if (engines.containsKey(engine.engineId)) {
            throw IllegalStateException("Domain engine '${engine.engineId}' is already registered.")
        }
        engines[engine.engineId] = engine
    }

    @Synchronized
    fun registerAll(vararg items: DomainIntelligenceEngine) {
        items.forEach(::register)
    }

    @Synchronized
    fun unregister(engineId: String): Boolean = engines.remove(engineId) != null

    @Synchronized
    fun get(engineId: String): DomainIntelligenceEngine? = engines[engineId]

    @Synchronized
    fun all(): List<DomainIntelligenceEngine> = engines.values.toList()

    @Synchronized
    fun ids(): Set<String> = engines.keys.toSet()
}
