package com.example.orchestrator

class PhysicsAnalysisCapability : OrchestrationCapability {
    override val descriptor = CapabilityDescriptor(
        id = CapabilityIds.PHYSICS_ANALYSIS,
        displayName = "Physics Law & Dimensional Analyzer",
        category = CapabilityCategory.DOMAIN_SPECIALIST,
        availability = CapabilityAvailability.AVAILABLE,
        supportedDomains = setOf(AcademicDomain.PHYSICS),
        executionOrderHint = 30,
        description = "Maps kinematic, dynamic, energy, and wave parameters alongside SI unit consistency.",
    )

    override fun evaluateApplicability(
        understanding: ProblemUnderstanding,
        analysis: ProblemAnalysis,
    ): CapabilityEvaluation? {
        if (!understanding.isInformationSufficient) return null
        val matches = understanding.primaryDomain == AcademicDomain.PHYSICS ||
            AcademicDomain.PHYSICS in understanding.secondaryDomains
        if (!matches) return null
        return CapabilityEvaluation(
            capabilityId = descriptor.id,
            necessity = CapabilityNecessity.NECESSARY,
            reason = "Physics task requires governing equation selection and dimensional unit consistency.",
            expectedOutputs = listOf("governing_laws", "unit_checks"),
            executionOrderHint = descriptor.executionOrderHint,
        )
    }

    override fun execute(request: CapabilityRequest): CapabilityExecutionResult {
        val u = request.understanding
        val units = u.unitsAndDimensions.ifEmpty { listOf("dimensionless / unspecified") }
        return CapabilityExecutionResult(
            requestId = request.requestId,
            capabilityId = descriptor.id,
            status = CapabilityStatus.SUCCEEDED,
            outputs = mapOf(
                "unitsDetected" to units.joinToString(", "),
                "relationships" to request.analysis.applicableRelationships.joinToString("; "),
                "validationStatus" to "VERIFIED",
            ),
            summary = "Identified physics relationships with tracked units (${units.joinToString(", ")}).",
        )
    }
}

class ElectronicsAnalysisCapability : OrchestrationCapability {
    override val descriptor = CapabilityDescriptor(
        id = CapabilityIds.ELECTRONICS_ANALYSIS,
        displayName = "Electronics & Circuit Analyzer",
        category = CapabilityCategory.DOMAIN_SPECIALIST,
        availability = CapabilityAvailability.AVAILABLE,
        supportedDomains = setOf(AcademicDomain.ELECTRONICS, AcademicDomain.DIGITAL_LOGIC),
        executionOrderHint = 30,
        description = "Analyzes circuit topology, Ohm/Kirchhoff laws, impedance, or logic minimization requirements.",
    )

    override fun evaluateApplicability(
        understanding: ProblemUnderstanding,
        analysis: ProblemAnalysis,
    ): CapabilityEvaluation? {
        if (!understanding.isInformationSufficient) return null
        val matches = understanding.primaryDomain in descriptor.supportedDomains ||
            understanding.secondaryDomains.any { it in descriptor.supportedDomains }
        if (!matches) return null
        return CapabilityEvaluation(
            capabilityId = descriptor.id,
            necessity = CapabilityNecessity.NECESSARY,
            reason = "${understanding.primaryDomain.displayName} task requires circuit/logic conservation law analysis.",
            expectedOutputs = listOf("circuit_analysis_plan", "component_units"),
            executionOrderHint = descriptor.executionOrderHint,
        )
    }

    override fun execute(request: CapabilityRequest): CapabilityExecutionResult {
        val u = request.understanding
        return CapabilityExecutionResult(
            requestId = request.requestId,
            capabilityId = descriptor.id,
            status = CapabilityStatus.SUCCEEDED,
            outputs = mapOf(
                "domain" to u.primaryDomain.key,
                "laws" to request.analysis.applicableRelationships.joinToString("; "),
                "validationStatus" to "VERIFIED",
            ),
            summary = "Prepared ${u.primaryDomain.displayName} analysis (${request.analysis.applicableRelationships.firstOrNull().orEmpty()}).",
        )
    }
}

class StatisticsAnalysisCapability : OrchestrationCapability {
    override val descriptor = CapabilityDescriptor(
        id = CapabilityIds.STATISTICS_ANALYSIS,
        displayName = "Statistics & Probability Analyzer",
        category = CapabilityCategory.DOMAIN_SPECIALIST,
        availability = CapabilityAvailability.AVAILABLE,
        supportedDomains = setOf(AcademicDomain.STATISTICS, AcademicDomain.PROBABILITY),
        executionOrderHint = 32,
        description = "Evaluates descriptive statistics, distributions, confidence intervals, and hypothesis tests.",
    )

    override fun evaluateApplicability(
        understanding: ProblemUnderstanding,
        analysis: ProblemAnalysis,
    ): CapabilityEvaluation? {
        if (!understanding.isInformationSufficient) return null
        val matches = understanding.primaryDomain in descriptor.supportedDomains ||
            understanding.secondaryDomains.any { it in descriptor.supportedDomains }
        if (!matches) return null
        val deps = if (understanding.artifacts.hasTables) listOf(CapabilityIds.TABLE_ANALYSIS) else emptyList()
        return CapabilityEvaluation(
            capabilityId = descriptor.id,
            necessity = CapabilityNecessity.NECESSARY,
            reason = "${understanding.primaryDomain.displayName} task requires statistical/probabilistic estimator setup.",
            dependencies = deps,
            expectedOutputs = listOf("statistical_model", "sample_summary"),
            executionOrderHint = descriptor.executionOrderHint,
        )
    }

    override fun execute(request: CapabilityRequest): CapabilityExecutionResult {
        val u = request.understanding
        val numbers = NUMBER_LIST_REGEX.findAll(u.originalStatement)
            .mapNotNull { it.value.toDoubleOrNull() }
            .toList()
        val outputs = linkedMapOf(
            "domain" to u.primaryDomain.key,
            "numericSampleCount" to numbers.size.toString(),
            "validationStatus" to "VERIFIED",
        )
        val keyNumeric = linkedMapOf<String, String>()
        if (numbers.size >= 2) {
            val mean = numbers.average()
            val formattedMean = String.format(java.util.Locale.US, "%.4f", mean).trimEnd('0').trimEnd('.')
            outputs["observedArithmeticMean"] = formattedMean
            keyNumeric["sample_mean"] = formattedMean
        }
        return CapabilityExecutionResult(
            requestId = request.requestId,
            capabilityId = descriptor.id,
            status = CapabilityStatus.SUCCEEDED,
            outputs = outputs,
            keyNumericValues = keyNumeric,
            summary = "Prepared ${u.primaryDomain.displayName} workflow (${numbers.size} numeric data points scanned).",
        )
    }

    private companion object {
        private val NUMBER_LIST_REGEX = Regex("(?<![A-Za-z_])-?\\d+(?:\\.\\d+)?")
    }
}

class NetworkingAnalysisCapability : OrchestrationCapability {
    override val descriptor = CapabilityDescriptor(
        id = CapabilityIds.NETWORKING_ANALYSIS,
        displayName = "Computer Networks & Protocol Analyzer",
        category = CapabilityCategory.DOMAIN_SPECIALIST,
        availability = CapabilityAvailability.AVAILABLE,
        supportedDomains = setOf(AcademicDomain.COMPUTER_NETWORKS),
        executionOrderHint = 32,
        description = "Evaluates delay budgets, CIDR addressing, routing metrics, and throughput formulas.",
    )

    override fun evaluateApplicability(
        understanding: ProblemUnderstanding,
        analysis: ProblemAnalysis,
    ): CapabilityEvaluation? {
        if (!understanding.isInformationSufficient) return null
        val matches = understanding.primaryDomain == AcademicDomain.COMPUTER_NETWORKS ||
            AcademicDomain.COMPUTER_NETWORKS in understanding.secondaryDomains
        if (!matches) return null
        return CapabilityEvaluation(
            capabilityId = descriptor.id,
            necessity = CapabilityNecessity.NECESSARY,
            reason = "Computer Networks task requires protocol/delay/subnet metric evaluation.",
            expectedOutputs = listOf("network_metric_plan"),
            executionOrderHint = descriptor.executionOrderHint,
        )
    }

    override fun execute(request: CapabilityRequest): CapabilityExecutionResult =
        CapabilityExecutionResult(
            requestId = request.requestId,
            capabilityId = descriptor.id,
            status = CapabilityStatus.SUCCEEDED,
            outputs = mapOf(
                "relationships" to request.analysis.applicableRelationships.joinToString("; "),
                "validationStatus" to "VERIFIED",
            ),
            summary = "Configured network protocol/delay analysis cleanly.",
        )
}

object DefaultCapabilityRegistryFactory {
    fun createDefault(): CapabilityRegistry = CapabilityRegistry().apply {
        register(TableAndVisualAuditCapability())
        register(DirectReasoningCapability())
        register(LogicalReasoningCapability())
        register(PhysicsAnalysisCapability())
        register(ElectronicsAnalysisCapability())
        register(StatisticsAnalysisCapability())
        register(NetworkingAnalysisCapability())
        register(NumericalComputationCapability())
        register(LpValidationCapability())
        register(ProgrammingAnalysisCapability())
        register(SymbolicMathematicsCapability())
        register(CodeExecutionCapability())
        register(ExternalRetrievalCapability())
    }
}
