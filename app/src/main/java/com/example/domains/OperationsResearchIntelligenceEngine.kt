package com.example.domains

import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.CapabilityIds
import com.example.orchestrator.ProblemUnderstanding
import com.example.tools.ToolAvailability
import com.example.tools.ToolIds
import java.util.Locale

class OperationsResearchIntelligenceEngine : DomainIntelligenceEngine {

    override val engineId = DomainEngineIds.OPERATIONS_RESEARCH
    override val displayName = "Operations Research & Optimization Intelligence Engine"
    override val supportedDomains = setOf(
        AcademicDomain.LINEAR_PROGRAMMING,
        AcademicDomain.INTEGER_PROGRAMMING,
        AcademicDomain.OPERATIONS_RESEARCH,
    )

    override fun evaluateRelevance(understanding: ProblemUnderstanding): DomainEngineEvaluation? {
        if (!understanding.isInformationSufficient) return null
        val lower = understanding.originalStatement.lowercase(Locale.ROOT)
        val topics = detectSubdisciplines(lower)
        val matchesDomain = understanding.primaryDomain in supportedDomains ||
            understanding.secondaryDomains.any { it in supportedDomains } ||
            understanding.mathVerificationRawJson.isNotBlank()
        if (!matchesDomain && topics.isEmpty()) return null

        val resolvedDomain = when {
            "integer_programming" in topics || "milp" in topics -> AcademicDomain.INTEGER_PROGRAMMING
            "linear_programming" in topics || "simplex" in topics || "graphical_method" in topics ->
                AcademicDomain.LINEAR_PROGRAMMING
            else -> AcademicDomain.OPERATIONS_RESEARCH
        }
        val score = (if (understanding.primaryDomain in supportedDomains) 0.78 else 0.45) +
            (topics.size * 0.08).coerceAtMost(0.22)
        return DomainEngineEvaluation(
            engineId = engineId,
            domain = resolvedDomain,
            relevanceScore = score.coerceIn(0.0, 1.0),
            confidence = if (score >= 0.75) DomainConfidenceLevel.HIGH else DomainConfidenceLevel.MEDIUM,
            reason = "Detected optimization/OR structure (${topics.ifEmpty { listOf("optimization") }.joinToString(", ")}).",
            isPrimaryCandidate = understanding.primaryDomain in supportedDomains,
        )
    }

    override fun analyze(understanding: ProblemUnderstanding): DomainAnalysisResult {
        val text = understanding.originalStatement
        val lower = text.lowercase(Locale.ROOT)
        val topics = detectSubdisciplines(lower).ifEmpty { listOf("linear_programming") }

        val isNonlinear = Regex("\\b(?:nonlinear|quadratic\\s+programming|x\\d*\\^2|x\\s*\\*\\s*y)\\b").containsMatchIn(lower)
        val isMilp = "milp" in topics
        val isIlp = "integer_programming" in topics && !isMilp
        val isStandardLp = !isNonlinear && !isIlp && !isMilp &&
            (topics.any { it in setOf("linear_programming", "simplex", "graphical_method") } ||
                understanding.primaryDomain == AcademicDomain.LINEAR_PROGRAMMING)

        val primaryDomain = when {
            isIlp || isMilp -> AcademicDomain.INTEGER_PROGRAMMING
            isStandardLp -> AcademicDomain.LINEAR_PROGRAMMING
            else -> AcademicDomain.OPERATIONS_RESEARCH
        }

        val objSense = when {
            Regex("\\b(?:maximize|maximise|max\\s+z)\\b").containsMatchIn(lower) -> "MAXIMIZE"
            Regex("\\b(?:minimize|minimise|min\\s+z)\\b").containsMatchIn(lower) -> "MINIMIZE"
            else -> "UNSPECIFIED"
        }

        val decisionVars = DECISION_VAR_REGEX.findAll(text)
            .map { it.value.lowercase(Locale.ROOT) }
            .filterNot { it in setOf("z", "subject", "to", "max", "min") }
            .distinct()
            .take(10)
            .toList()

        val hasNonNegativity = Regex("(?:>=|≥)\\s*0|non-?negative").containsMatchIn(lower)
        val hasIntegrality = Regex("\\b(?:integer|binary|0-1|whole\\s+numbers?)\\b").containsMatchIn(lower)
        val effectiveConstraints = understanding.constraints
            .filterNot { Regex("^\\s*(?:(?:maximize|maximise|minimize|minimise)\\s+)?z\\s*=", RegexOption.IGNORE_CASE).containsMatchIn(it) }
            .ifEmpty { extractInlineConstraints(text) }
        val infeasibilityCue = Regex("\\b(?:infeasible|contradictory|no\\s+feasible)\\b").containsMatchIn(lower)
        val hasUpperBoundConstraint = effectiveConstraints.any {
            Regex("<=|≤|(?<![<>!])=(?![=<>])").containsMatchIn(it)
        }
        val unboundedCue = objSense == "MAXIMIZE" && effectiveConstraints.isNotEmpty() &&
            !hasUpperBoundConstraint &&
            !infeasibilityCue

        val missing = buildList {
            if (objSense == "UNSPECIFIED" && (isStandardLp || isIlp || isMilp)) {
                add("Objective direction (maximize vs minimize) is not explicitly specified.")
            }
            if (effectiveConstraints.isEmpty() && (isStandardLp || isIlp || isMilp)) {
                add("No explicit linear constraints were extracted.")
            }
            if (!hasNonNegativity && (isStandardLp || isIlp || isMilp)) {
                add("Variable non-negativity/domain bounds (e.g., x >= 0) not explicitly stated.")
            }
        }

        val methodologies = buildList {
            if ("simplex" in topics || (isStandardLp && decisionVars.size > 2)) {
                add(
                    CandidateMethodology(
                        methodId = "or_simplex_method",
                        name = "Simplex Method with Constraint & Pivot Verification",
                        description = "Converts inequalities with slack/surplus/artificial variables and moves only along feasible adjacent extreme vertices.",
                        applicableConditions = listOf("Linear objective and linear constraints", "Continuous variables"),
                        requiredInputs = listOf("Objective sense & coefficients", "All constraints", "Non-negativity bounds"),
                        expectedOutputs = listOf("Feasible vertex sequence", "Optimal solution & objective Z"),
                        preconditions = listOf("Standard LP (not nonlinear, not integer-only)"),
                        limitations = listOf("Does not enforce integrality without branch-and-bound"),
                        requiredCapabilitiesOrTools = listOf(CapabilityIds.LP_VALIDATION, ToolIds.NUMERICAL_COMPUTATION),
                        verificationStrategy = "Validate every step, constraint, non-negativity, adjacency, and optimality via LinearProgrammingValidator.",
                        suitabilityScore = 0.94,
                        selected = "simplex" in topics || decisionVars.size > 2,
                        decisionReason = "Preserves exact Phase 1 LP/Simplex mathematical validation.",
                    )
                )
            }
            if ("graphical_method" in topics || (isStandardLp && decisionVars.size <= 2)) {
                add(
                    CandidateMethodology(
                        methodId = "or_graphical_method",
                        name = "Graphical Feasible-Region Vertex Evaluation",
                        description = "Determines bounding lines, feasible corner points, and evaluates objective Z at every feasible vertex.",
                        applicableConditions = listOf("2 decision variables", "Linear objective and constraints"),
                        requiredInputs = listOf("2-variable objective and constraints"),
                        expectedOutputs = listOf("Feasible polygon vertices", "Optimal vertex and Z"),
                        preconditions = listOf("Exactly 2 decision variables"),
                        limitations = listOf("Not applicable beyond 2 variables"),
                        requiredCapabilitiesOrTools = listOf(CapabilityIds.LP_VALIDATION, ToolIds.NUMERICAL_COMPUTATION),
                        verificationStrategy = "Check every candidate vertex against ALL constraints and verify optimality over full feasible set.",
                        suitabilityScore = 0.91,
                        selected = "graphical_method" in topics || ("simplex" !in topics && decisionVars.size <= 2),
                        decisionReason = "Ideal for 2-variable linear programming models.",
                    )
                )
            }
            if (isIlp || isMilp) {
                add(
                    CandidateMethodology(
                        methodId = "or_branch_and_bound",
                        name = "Branch-and-Bound / Cutting-Plane Integer Optimization",
                        description = "Solves LP relaxation and branches on fractional integer-constrained variables while pruning inferior bounds.",
                        applicableConditions = listOf("Integer or mixed-integer variable restrictions"),
                        requiredInputs = listOf("Objective", "Constraints", "Set of integer/binary variables"),
                        expectedOutputs = listOf("Integer-feasible optimal solution"),
                        preconditions = listOf("LP relaxation bounded/feasible"),
                        limitations = listOf("LP relaxation optimum alone is invalid if fractional variables violate integrality"),
                        requiredCapabilitiesOrTools = listOf(CapabilityIds.LP_VALIDATION, ToolIds.NUMERICAL_COMPUTATION),
                        verificationStrategy = "Verify BOTH linear constraints AND integrality of constrained variables.",
                        suitabilityScore = 0.92,
                        selected = true,
                        decisionReason = "Explicitly separates ILP/MILP from continuous LP.",
                    )
                )
            }
            if (isNonlinear) {
                add(
                    CandidateMethodology(
                        methodId = "or_nonlinear_kkt",
                        name = "Nonlinear Optimization (KKT / Calculus Critical Points)",
                        description = "Analyzes convexity, stationary points, and KKT conditions rather than assuming linear Simplex.",
                        applicableConditions = listOf("Nonlinear objective or constraints"),
                        requiredInputs = listOf("Nonlinear objective/constraints"),
                        expectedOutputs = listOf("Candidate local/global optima"),
                        preconditions = listOf("Differentiability / convexity checks"),
                        limitations = listOf("Phase 1 LinearProgrammingValidator applies ONLY to linear problems; symbolic solver is PLANNED."),
                        requiredCapabilitiesOrTools = listOf(ToolIds.NUMERICAL_COMPUTATION),
                        verificationStrategy = "Do not apply LP vertex theorem; evaluate constraints and boundary candidates.",
                        suitabilityScore = 0.85,
                        selected = true,
                        decisionReason = "Prevents misclassifying nonlinear optimization as standard LP.",
                    )
                )
            }
            if ("transportation_assignment" in topics || "network_optimization" in topics || "decision_analysis" in topics) {
                add(
                    CandidateMethodology(
                        methodId = "or_specialized_network_decision",
                        name = "Specialized OR Model (Transportation / Assignment / Network / Decision)",
                        description = "Applies balance checks (supply=demand), Hungarian/shortest-path/max-flow, or payoff/EMV criterion.",
                        applicableConditions = listOf("Structured OR domain problem"),
                        requiredInputs = listOf("Cost/capacity/payoff table and objective criterion"),
                        expectedOutputs = listOf("Optimal assignment/flow/decision and total cost/value"),
                        preconditions = listOf("Complete table values and balance constraints"),
                        limitations = listOf("Unbalanced problems require dummy rows/columns explicitly"),
                        requiredCapabilitiesOrTools = listOf(ToolIds.NUMERICAL_COMPUTATION),
                        verificationStrategy = "Verify row/column supply-demand or flow conservation equations.",
                        suitabilityScore = 0.88,
                        selected = !isStandardLp && !isIlp && !isMilp && !isNonlinear,
                        decisionReason = "Matches specialized OR problem class.",
                    )
                )
            }
        }

        val tools = buildList {
            add(
                RecommendedToolRef(
                    toolId = ToolIds.NUMERICAL_COMPUTATION,
                    operationHint = "evaluate_expression",
                    required = true,
                    expectedAvailability = ToolAvailability.AVAILABLE,
                    rationale = "Evaluate objective Z and constraint LHS/RHS accurately.",
                )
            )
        }

        val verifications = buildList {
            if (isStandardLp || isIlp || isMilp) {
                add(
                    DomainVerificationRequirement(
                        checkId = "or_chk_lp_validator",
                        title = "Phase 1 LinearProgrammingValidator Verification",
                        requiredCapabilityOrValidator = CapabilityIds.LP_VALIDATION,
                        mandatory = true,
                        rationale = "Verify all constraints, non-negativity, Simplex transitions, and optimality strictly via LinearProgrammingValidator.",
                        avoidsFalseClaim = "Blocks infeasible vertices and false optimality claims.",
                    )
                )
            }
            if (isIlp || isMilp || hasIntegrality) {
                add(
                    DomainVerificationRequirement(
                        checkId = "or_chk_integrality",
                        title = "Integer / Binary Domain Check",
                        requiredCapabilityOrValidator = CapabilityIds.LOGICAL_REASONING,
                        mandatory = true,
                        rationale = "Confirm every integer-restricted variable takes an integer value.",
                        avoidsFalseClaim = "Prevents returning continuous fractional LP solutions for ILP/MILP.",
                    )
                )
            }
        }

        val unsupported = buildList {
            if (isNonlinear) {
                add("Nonlinear optimization cannot be verified by the linear Phase 1 LP validator.")
            }
            if (unboundedCue) {
                add("Potential unboundedness detected: maximization lacks upper-bounding <= or = constraints.")
            }
        }

        return DomainAnalysisResult(
            engineId = engineId,
            domain = primaryDomain,
            subdisciplines = topics,
            confidence = if (missing.isEmpty()) DomainConfidenceLevel.HIGH else DomainConfidenceLevel.MEDIUM,
            confidenceScore = if (missing.isEmpty()) 0.90 else 0.70,
            taskIntent = understanding.taskIntent,
            relevantConcepts = topics.map { it.replace('_', ' ') },
            requiredFacts = listOf("Decision variables", "Objective sense & coefficients", "All constraints and domain bounds"),
            knownQuantities = understanding.knownData.map { DomainQuantity(it.name, it.value, it.unit, false, it.source) },
            unknownQuantities = decisionVars.map { DomainQuantity(it, isUnknown = true) }.ifEmpty {
                understanding.unknowns.map { DomainQuantity(it, isUnknown = true) }
            },
            unitChecks = emptyList(),
            constraints = understanding.constraints,
            assumptions = listOf(
                DomainAssumption(
                    id = "or_var_domain",
                    statement = if (hasIntegrality) "Integer/MILP variable restrictions apply." else "Continuous decision variables unless integrality is stated.",
                    sourceEngineId = engineId,
                    category = "variable_domain",
                    isConflictSensitive = true,
                )
            ),
            applicableLawsOrFormulas = listOf("Optimize Z = c^T x subject to Ax (<=, >=, =) b and domain bounds"),
            candidateMethodologies = methodologies,
            stepBlueprints = listOf(
                DomainStepBlueprint(1, "Classify Optimization Model", "Distinguish LP, ILP, MILP, Nonlinear, or specialized OR formulation.", expectedOutput = "model_class"),
                DomainStepBlueprint(2, "Formulate Objective & Constraints", "List decision variables, objective direction ($objSense), and all constraints.", dependsOnOrders = listOf(1), expectedOutput = "canonical_model"),
                DomainStepBlueprint(3, "Solve & Run Feasibility/Optimality Verification", "Apply selected method and validate with LinearProgrammingValidator when linear.", dependsOnOrders = listOf(2), expectedOutput = "verified_optimal_solution"),
            ),
            missingInformation = missing,
            ambiguities = if (isNonlinear && isStandardLp) listOf("Conflicting linear and nonlinear optimization cues.") else emptyList(),
            edgeCases = listOf("Infeasible constraint set", "Unbounded feasible region", "Degenerate/multiple optimal vertices", "Integrality gap for ILP"),
            recommendedTools = tools,
            verificationRequirements = verifications,
            unsupportedOrUncertainConditions = unsupported,
            domainSpecificMetadata = mapOf(
                "modelClass" to when {
                    isNonlinear -> "NONLINEAR"
                    isMilp -> "MILP"
                    isIlp -> "ILP"
                    isStandardLp -> "LP"
                    else -> "OR_SPECIALIZED"
                },
                "objectiveSense" to objSense,
                "unboundedIndicator" to unboundedCue.toString(),
                "hasNonNegativity" to hasNonNegativity.toString(),
            ),
        )
    }

    private fun detectSubdisciplines(lower: String): List<String> = buildList {
        if (Regex("\\b(?:mixed\\s+integer|milp)\\b").containsMatchIn(lower)) add("milp")
        if (Regex("\\b(?:integer\\s+programming|ilp|branch\\s+and\\s+bound|cutting\\s+plane|must\\s+be\\s+integer|binary\\s+variable)\\b").containsMatchIn(lower)) add("integer_programming")
        if (Regex("\\b(?:simplex|pivot|tableau|slack\\s+variable|artificial\\s+variable)\\b").containsMatchIn(lower)) add("simplex")
        if (Regex("\\b(?:graphical\\s+method|feasible\\s+region|corner\\s+point|iso-profit)\\b").containsMatchIn(lower)) add("graphical_method")
        if (Regex("\\b(?:linear\\s+programming|maximize\\s+z|minimize\\s+z|subject\\s+to|objective\\s+function|dual\\s+problem)\\b").containsMatchIn(lower)) add("linear_programming")
        if (Regex("\\b(?:transportation\\s+problem|assignment\\s+problem|hungarian\\s+method|northwest\\s+corner|vogel)\\b").containsMatchIn(lower)) add("transportation_assignment")
        if (Regex("\\b(?:max\\s+flow|min\\s+cut|shortest\\s+path|critical\\s+path|pert|cpm|network\\s+flow)\\b").containsMatchIn(lower)) add("network_optimization")
        if (Regex("\\b(?:decision\\s+tree|expected\\s+monetary\\s+value|emv|minimax|maximin|payoff\\s+matrix)\\b").containsMatchIn(lower)) add("decision_analysis")
        if (Regex("\\b(?:nonlinear|quadratic\\s+programming|kkt)\\b").containsMatchIn(lower)) add("nonlinear_optimization")
    }

    private fun extractInlineConstraints(text: String): List<String> {
        val afterSt = Regex("(?:subject\\s+to|s\\.t\\.)[:\\s]*(.+)", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(text)?.groupValues?.getOrNull(1) ?: text
        return afterSt
            .split(Regex("[,;\\n]+"))
            .map { it.trim().trimEnd('.') }
            .filter { clause ->
                clause.isNotBlank() &&
                    Regex("(?:<=|>=|≤|≥|(?<![<>!])=(?![=<>]))").containsMatchIn(clause) &&
                    !Regex("^\\s*[zZ]\\s*=").containsMatchIn(clause)
            }
    }

    private companion object {
        private val DECISION_VAR_REGEX = Regex("\\b[xy](?:_?\\d+)?\\b", RegexOption.IGNORE_CASE)
    }
}
