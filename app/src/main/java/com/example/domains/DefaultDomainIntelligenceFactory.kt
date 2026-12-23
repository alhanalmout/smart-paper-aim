package com.example.domains

import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.ProblemUnderstanding

/**
 * Coordinates extensible [DomainIntelligenceEngine] selection, mixed-domain dependency mapping,
 * and cross-engine assumption conflict detection without invoking irrelevant engines.
 */
class DomainIntelligenceCoordinator(
    private val registry: DomainEngineRegistry = DefaultDomainEngineRegistryFactory.createDefault(),
) {

    fun analyze(understanding: ProblemUnderstanding): AggregatedDomainIntelligence {
        if (!understanding.isInformationSufficient) {
            return AggregatedDomainIntelligence(
                primaryDomain = AcademicDomain.INSUFFICIENT_INFORMATION,
                supportingDomains = emptyList(),
                isMixedDomain = false,
                isUnknownDomain = false,
                isAmbiguous = false,
                evaluations = emptyList(),
                engineResults = emptyList(),
                dependencies = emptyList(),
                conflicts = emptyList(),
                allCandidateMethodologies = emptyList(),
                allRecommendedTools = emptyList(),
                allVerificationRequirements = emptyList(),
                aggregatedMissingInfo = understanding.missingOrAmbiguousInfo,
                aggregatedUnsupportedConditions = listOf("Critical input missing or unreadable; no domain engine executed."),
            )
        }

        // 1. Dynamically evaluate relevance across registered domain engines
        val relevantEvals = registry.all()
            .mapNotNull { engine -> engine.evaluateRelevance(understanding) }
            .sortedByDescending { it.relevanceScore }

        if (relevantEvals.isEmpty()) {
            return AggregatedDomainIntelligence(
                primaryDomain = AcademicDomain.UNKNOWN_DOMAIN,
                supportingDomains = emptyList(),
                isMixedDomain = false,
                isUnknownDomain = true,
                isAmbiguous = false,
                evaluations = emptyList(),
                engineResults = emptyList(),
                dependencies = emptyList(),
                conflicts = emptyList(),
                allCandidateMethodologies = emptyList(),
                allRecommendedTools = emptyList(),
                allVerificationRequirements = emptyList(),
                aggregatedMissingInfo = understanding.missingOrAmbiguousInfo,
                aggregatedUnsupportedConditions = listOf("No registered domain engine matched this problem strongly enough; using general reasoning fallback."),
            )
        }

        // 2. Select primary + genuinely supporting engines (do NOT run every engine for every question)
        val topScore = relevantEvals.first().relevanceScore
        val selectedEvals = relevantEvals.filterIndexed { idx, eval ->
            idx == 0 ||
                eval.isPrimaryCandidate ||
                (understanding.primaryDomain == AcademicDomain.MIXED_DOMAIN && eval.relevanceScore >= 0.40) ||
                (eval.relevanceScore >= 0.48 && eval.relevanceScore >= topScore - 0.48)
        }.take(4)

        val engineResults = selectedEvals.mapNotNull { eval ->
            registry.get(eval.engineId)?.analyze(understanding)
        }

        val distinctDomains = engineResults.map { it.domain }.distinct()
        val isMixed = distinctDomains.size >= 2 || understanding.primaryDomain == AcademicDomain.MIXED_DOMAIN
        val primaryDomain = if (isMixed) {
            AcademicDomain.MIXED_DOMAIN
        } else {
            engineResults.first().domain
        }
        val supportingDomains = if (isMixed) {
            distinctDomains
        } else {
            engineResults.drop(1).map { it.domain }.distinct()
        }

        // Detect ambiguity when top two competing non-mixed engines score almost identically with conflicting assumptions
        val isAmbiguous = selectedEvals.size >= 2 &&
            kotlin.math.abs(selectedEvals[0].relevanceScore - selectedEvals[1].relevanceScore) <= 0.08 &&
            understanding.primaryDomain != AcademicDomain.MIXED_DOMAIN

        val dependencies = inferMixedDomainDependencies(engineResults)
        val conflicts = detectAssumptionConflicts(engineResults)

        return AggregatedDomainIntelligence(
            primaryDomain = primaryDomain,
            supportingDomains = supportingDomains,
            isMixedDomain = isMixed,
            isUnknownDomain = false,
            isAmbiguous = isAmbiguous || engineResults.any { it.ambiguities.isNotEmpty() },
            evaluations = selectedEvals,
            engineResults = engineResults,
            dependencies = dependencies,
            conflicts = conflicts,
            allCandidateMethodologies = engineResults.flatMap { it.candidateMethodologies },
            allRecommendedTools = engineResults.flatMap { it.recommendedTools }.distinctBy { "${it.toolId}:${it.operationHint}" },
            allVerificationRequirements = engineResults.flatMap { it.verificationRequirements }.distinctBy { it.checkId },
            aggregatedMissingInfo = (understanding.missingOrAmbiguousInfo + engineResults.flatMap { it.missingInformation }).distinct(),
            aggregatedUnsupportedConditions = engineResults.flatMap { it.unsupportedOrUncertainConditions }.distinct(),
        )
    }

    private fun inferMixedDomainDependencies(results: List<DomainAnalysisResult>): List<MixedDomainDependency> {
        if (results.size < 2) return emptyList()
        val deps = mutableListOf<MixedDomainDependency>()
        val byEngine = results.associateBy { it.engineId }

        val prog = byEngine[DomainEngineIds.PROGRAMMING_DSA]
        val stats = byEngine[DomainEngineIds.STATISTICS_PROBABILITY]
        val phys = byEngine[DomainEngineIds.PHYSICS_ELECTRONICS]
        val math = byEngine[DomainEngineIds.MATHEMATICS]
        val orEng = byEngine[DomainEngineIds.OPERATIONS_RESEARCH]
        val net = byEngine[DomainEngineIds.COMPUTER_NETWORKS]
        val chem = byEngine[DomainEngineIds.CHEMISTRY_BIOLOGY]

        if (phys != null && math != null) {
            deps.add(
                MixedDomainDependency(
                    fromEngineId = phys.engineId,
                    toEngineId = math.engineId,
                    artifactTransferred = "unit_normalized_governing_equations",
                    reason = "Physics/Electronics sets up coherent SI equations before mathematical solving.",
                )
            )
        }
        if (stats != null && prog != null) {
            deps.add(
                MixedDomainDependency(
                    fromEngineId = stats.engineId,
                    toEngineId = prog.engineId,
                    artifactTransferred = "statistical_formula_and_edge_cases",
                    reason = "Statistical definition (sample vs population) informs the code implementation.",
                )
            )
        }
        if (phys != null && prog != null) {
            deps.add(
                MixedDomainDependency(
                    fromEngineId = phys.engineId,
                    toEngineId = prog.engineId,
                    artifactTransferred = "physical_equation_and_units",
                    reason = "Physical equation feeds the requested program/function.",
                )
            )
        }
        if (orEng != null && stats != null) {
            deps.add(
                MixedDomainDependency(
                    fromEngineId = stats.engineId,
                    toEngineId = orEng.engineId,
                    artifactTransferred = "estimated_parameters_or_probabilities",
                    reason = "Statistical/probabilistic estimates parameterize the optimization/decision model.",
                )
            )
        }
        if (net != null && math != null) {
            deps.add(
                MixedDomainDependency(
                    fromEngineId = net.engineId,
                    toEngineId = math.engineId,
                    artifactTransferred = "bit_normalized_delay_or_cidr_expressions",
                    reason = "Networking normalizes bits/bytes and delay terms prior to numerical solving.",
                )
            )
        }
        if (chem != null && math != null) {
            deps.add(
                MixedDomainDependency(
                    fromEngineId = chem.engineId,
                    toEngineId = math.engineId,
                    artifactTransferred = "stoichiometric_or_equilibrium_equations",
                    reason = "Chemistry defines balanced relations prior to algebraic/numerical solving.",
                )
            )
        }
        return deps
    }

    private fun detectAssumptionConflicts(results: List<DomainAnalysisResult>): List<MixedDomainConflict> {
        if (results.size < 2) return emptyList()
        val conflicts = mutableListOf<MixedDomainConflict>()

        // Detect conflicting SI vs non-SI or continuous vs integer assumptions across engines
        val allAssumptions = results.flatMap { it.assumptions }
        val byCategory = allAssumptions.filter { it.isConflictSensitive }.groupBy { it.category }
        byCategory.forEach { (category, list) ->
            val distinctStatements = list.map { it.statement }.distinct()
            if (distinctStatements.size > 1) {
                conflicts.add(
                    MixedDomainConflict(
                        conflictId = "conflict_$category",
                        engineIds = list.map { it.sourceEngineId }.distinct(),
                        description = "Conflicting assumptions in category '$category': ${distinctStatements.joinToString(" VS ")}",
                    )
                )
            }
        }

        // Cross-engine conflict: Operations Research requiring integer domain vs Math assuming continuous reals
        val orMeta = results.firstOrNull { it.engineId == DomainEngineIds.OPERATIONS_RESEARCH }?.domainSpecificMetadata
        val mathMeta = results.firstOrNull { it.engineId == DomainEngineIds.MATHEMATICS }?.domainSpecificMetadata
        if (orMeta?.get("modelClass") in setOf("ILP", "MILP") && mathMeta?.get("requiresSymbolic") == "true") {
            conflicts.add(
                MixedDomainConflict(
                    conflictId = "conflict_continuous_vs_integer",
                    engineIds = listOf(DomainEngineIds.OPERATIONS_RESEARCH, DomainEngineIds.MATHEMATICS),
                    description = "Integer-constrained optimization model combined with continuous symbolic calculus cues; verify domain restrictions per variable.",
                )
            )
        }
        return conflicts
    }
}

object DefaultDomainEngineRegistryFactory {
    fun createDefault(): DomainEngineRegistry = DomainEngineRegistry().apply {
        register(OperationsResearchIntelligenceEngine())
        register(ProgrammingAndDsaIntelligenceEngine())
        register(PhysicsElectronicsIntelligenceEngine())
        register(StatisticsProbabilityIntelligenceEngine())
        register(DigitalLogicDiscreteMathIntelligenceEngine())
        register(ComputerNetworksIntelligenceEngine())
        register(ChemistryBiologyIntelligenceEngine())
        register(MathematicsIntelligenceEngine())
    }

    fun createCoordinator(
        registry: DomainEngineRegistry = createDefault(),
    ): DomainIntelligenceCoordinator = DomainIntelligenceCoordinator(registry)
}
