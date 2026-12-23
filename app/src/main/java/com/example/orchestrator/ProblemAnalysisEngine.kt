package com.example.orchestrator

import com.example.domains.DefaultDomainEngineRegistryFactory
import com.example.domains.DomainIntelligenceCoordinator
import java.util.Locale

class ProblemAnalysisEngine(
    private val domainCoordinator: DomainIntelligenceCoordinator = DefaultDomainEngineRegistryFactory.createCoordinator(),
) {

    fun analyze(understanding: ProblemUnderstanding): ProblemAnalysis {
        val domainIntel = domainCoordinator.analyze(understanding)
        val whatToSolve = buildWhatToSolve(understanding)
        val availableSummary = buildAvailableSummary(understanding)
        val missingInfo = (understanding.missingOrAmbiguousInfo + domainIntel.aggregatedMissingInfo).distinct()
        val domainLaws = domainIntel.engineResults.flatMap { it.applicableLawsOrFormulas }
        val relationships = (identifyApplicableRelationships(understanding) + domainLaws).distinct()
        val domainMethods = buildList {
            val selected = domainIntel.allCandidateMethodologies.filter { it.selected }
                .sortedByDescending { it.suitabilityScore }
            val alternatives = domainIntel.allCandidateMethodologies.filter { !it.selected }
                .sortedByDescending { it.suitabilityScore }
            selected.forEach { method ->
                add(
                    SolutionMethodRecommendation(
                        methodName = method.name,
                        rationale = method.decisionReason.ifBlank { method.description },
                        priority = 1,
                        methodologyId = method.methodId,
                    )
                )
            }
            alternatives.forEachIndexed { idx, method ->
                add(
                    SolutionMethodRecommendation(
                        methodName = method.name,
                        rationale = method.decisionReason.ifBlank { method.description },
                        priority = idx + 2,
                        methodologyId = method.methodId,
                    )
                )
            }
        }
        val methods = domainMethods.ifEmpty { recommendMethods(understanding, relationships) }
        val domainRisks = buildList {
            domainIntel.conflicts.forEach { add("Domain conflict: ${it.description}") }
            domainIntel.engineResults.flatMap { it.ambiguities }.forEach { add("Ambiguity: $it") }
            addAll(domainIntel.aggregatedUnsupportedConditions)
        }
        val failureRisks = (identifyFailureRisks(understanding, missingInfo) + domainRisks).distinct()

        val multiPartSignals = detectMultiPartCount(understanding.originalStatement)
        val needsDecomposition = understanding.isInformationSufficient && (
            understanding.primaryDomain == AcademicDomain.MIXED_DOMAIN ||
                understanding.taskIntent == TaskIntent.MULTI_STEP_INTERDISCIPLINARY ||
                multiPartSignals >= 2 ||
                (understanding.artifacts.hasTables &&
                    understanding.taskIntent == TaskIntent.PROGRAMMING_IMPLEMENTATION) ||
                (understanding.primaryDomain in setOf(AcademicDomain.PHYSICS, AcademicDomain.ELECTRONICS) &&
                    understanding.knownData.size >= 3 &&
                    understanding.unknowns.size >= 2)
            )

        val canSolveDirectly = understanding.isInformationSufficient && !needsDecomposition &&
            understanding.primaryDomain != AcademicDomain.MIXED_DOMAIN

        val complexity = when {
            !understanding.isInformationSufficient -> ProblemComplexity.MULTI_STAGE
            needsDecomposition -> ProblemComplexity.DECOMPOSED
            understanding.taskIntent in setOf(
                TaskIntent.CALCULATION,
                TaskIntent.PROGRAMMING_IMPLEMENTATION,
                TaskIntent.PROGRAMMING_DEBUGGING,
                TaskIntent.DATA_ANALYSIS,
            ) && (understanding.constraints.isNotEmpty() || understanding.knownData.size >= 2 || understanding.artifacts.hasTables) ->
                ProblemComplexity.MULTI_STAGE
            understanding.taskIntent == TaskIntent.CONCEPTUAL_EXPLANATION &&
                understanding.primaryDomain == AcademicDomain.THEORETICAL -> ProblemComplexity.DIRECT
            canSolveDirectly && understanding.knownData.size <= 1 && !understanding.artifacts.hasTables -> ProblemComplexity.DIRECT
            else -> ProblemComplexity.MODERATE
        }

        val verificationSummary = when (understanding.requiredVerificationLevel) {
            VerificationLevel.BLOCKED_UNVERIFIABLE ->
                "Critical input missing or unreadable; halt before claiming a verified solution and report missing gaps."
            VerificationLevel.VISUAL_UNCERTAINTY_AUDIT ->
                "Audit table/visual extraction integrity first, preserve [UNREADABLE] markers, and block completeness claims."
            VerificationLevel.MATHEMATICAL_CONSTRAINT_CHECK ->
                "Verify every original constraint, non-negativity, point feasibility, objective Z, and optimality evidence."
            VerificationLevel.PROGRAMMING_STRUCTURAL_AND_TRACE_CHECK ->
                "Verify language compliance, requested classes/methods/driver structure, and trace behavior without fabricating compilation."
            VerificationLevel.MULTI_SUBPROBLEM_CONSISTENCY ->
                "Verify each subproblem output independently and detect cross-subproblem or cross-domain contradictions."
            VerificationLevel.NUMERICAL_CROSS_CHECK ->
                "Cross-check arithmetic evaluation, intermediate steps, and dimensional/unit consistency."
            VerificationLevel.LIGHT_CONSISTENCY ->
                "Check logical coherence against question prompt without invoking heavy numeric/code validators."
        }

        return ProblemAnalysis(
            whatToSolve = whatToSolve,
            availableInformationSummary = availableSummary,
            missingInformation = missingInfo,
            applicableRelationships = relationships,
            canSolveDirectly = canSolveDirectly,
            needsDecomposition = needsDecomposition,
            complexity = complexity,
            applicableMethods = methods,
            failureRisks = failureRisks,
            verificationStrategySummary = verificationSummary,
            domainIntelligence = domainIntel,
        )
    }

    private fun buildWhatToSolve(u: ProblemUnderstanding): String = when {
        !u.isInformationSufficient ->
            "Clarify or recover missing information before solving: ${u.missingOrAmbiguousInfo.firstOrNull() ?: "incomplete input"}."
        u.unknowns.isNotEmpty() ->
            "Determine: ${u.unknowns.joinToString("; ")} (expected format: ${u.expectedAnswerFormat.key})."
        else ->
            "Address ${u.taskIntent.key.replace('_', ' ')} in ${u.primaryDomain.displayName}: ${u.originalStatement.take(120)}"
    }

    private fun buildAvailableSummary(u: ProblemUnderstanding): String = buildString {
        append("Domain=${u.primaryDomain.displayName}")
        if (u.knownData.isNotEmpty()) {
            append("; Facts=${u.knownData.joinToString(", ") { "${it.name}=${it.value}${if (it.unit.isNotBlank()) " ${it.unit}" else ""}" }}")
        }
        if (u.constraints.isNotEmpty()) append("; Constraints=${u.constraints.size}")
        if (u.artifacts.hasTables) append("; Tables=${u.artifacts.tables.size}")
        if (u.artifacts.codeSnippets.isNotEmpty()) append("; CodeSnippets=${u.artifacts.codeSnippets.size}")
        if (u.unitsAndDimensions.isNotEmpty()) append("; Units=${u.unitsAndDimensions.joinToString(",")}")
    }

    private fun identifyApplicableRelationships(u: ProblemUnderstanding): List<String> {
        val lower = u.originalStatement.lowercase(Locale.ROOT)
        return buildList {
            when (u.primaryDomain) {
                AcademicDomain.LINEAR_PROGRAMMING, AcademicDomain.INTEGER_PROGRAMMING -> {
                    add("Linear objective Z evaluation & half-space constraint inequalities (Ax <= b, >= b, = b)")
                    add("Non-negativity x >= 0 and extreme-point / Simplex optimality conditions")
                }
                AcademicDomain.OPERATIONS_RESEARCH -> {
                    add("Optimization / network flow / queuing balance equations")
                }
                AcademicDomain.PHYSICS -> {
                    add("Dimensional consistency and governing conservation / kinematic / dynamic laws")
                }
                AcademicDomain.ELECTRONICS -> {
                    if ("ohm" in lower || "resistor" in lower || "voltage" in lower || "current" in lower) {
                        add("Ohm's Law (V = I * R) and series/parallel equivalent impedance")
                    }
                    if ("kirchhoff" in lower || "kvl" in lower || "kcl" in lower || "loop" in lower || "node" in lower) {
                        add("Kirchhoff's Voltage Law (KVL) and Current Law (KCL)")
                    }
                    if (isEmpty()) add("Circuit conservation laws and component V-I characteristics")
                }
                AcademicDomain.DIGITAL_LOGIC -> {
                    add("Boolean algebra identities, truth-table equivalence, and K-map minimization rules")
                }
                AcademicDomain.DISCRETE_MATHEMATICS -> {
                    add("Logical equivalence, induction base/inductive steps, or combinatorial counting principles")
                }
                AcademicDomain.STATISTICS -> {
                    add("Sample summary estimators (mean, variance, std dev), test statistics, and confidence bounds")
                }
                AcademicDomain.PROBABILITY -> {
                    add("Kolmogorov probability axioms, conditional probability, and expectation identities")
                }
                AcademicDomain.COMPUTER_NETWORKS -> {
                    add("Packet delay decomposition (transmission + propagation + queuing), CIDR subnetting, or throughput bounds")
                }
                AcademicDomain.CPP, AcademicDomain.JAVA, AcademicDomain.PYTHON, AcademicDomain.DATA_STRUCTURES_ALGORITHMS -> {
                    add("Language syntax/type rules, control/data flow, and structural API contracts")
                }
                AcademicDomain.MATHEMATICS -> {
                    add("Algebraic/calculus equivalence and exact arithmetic substitution")
                }
                AcademicDomain.MIXED_DOMAIN -> {
                    add("Cross-domain data handoff between quantitative analysis and structural/programmatic outputs")
                }
                AcademicDomain.UNKNOWN_DOMAIN -> {
                    add("General logical consistency and textual evidence grounded strictly in the prompt")
                }
                AcademicDomain.INSUFFICIENT_INFORMATION -> {
                    add("None — required premises or variables are missing")
                }
                else -> add("Domain definitions and logical cause-effect relationships")
            }
        }
    }

    private fun recommendMethods(
        u: ProblemUnderstanding,
        relationships: List<String>,
    ): List<SolutionMethodRecommendation> {
        if (!u.isInformationSufficient) {
            return listOf(
                SolutionMethodRecommendation(
                    methodName = "Halt & Surface Missing Information",
                    rationale = "Critical data is missing or unreadable; guessing values would corrupt correctness.",
                    priority = 1,
                )
            )
        }
        return buildList {
            when (u.taskIntent) {
                TaskIntent.CONCEPTUAL_EXPLANATION ->
                    add(SolutionMethodRecommendation("Direct Conceptual Reasoning", "Theoretical prompt needs clear structured explanation without unnecessary tool runs.", 1))
                TaskIntent.OUTPUT_TRACING ->
                    add(SolutionMethodRecommendation("Static Step-by-Step State Trace", "Track variable assignments and control flow deterministically without claiming sandbox execution.", 1))
                TaskIntent.PROGRAMMING_DEBUGGING ->
                    add(SolutionMethodRecommendation("Static Defect Diagnosis & Targeted Patch", "Isolate syntax/logic errors against language rules and plan verification.", 1))
                TaskIntent.PROGRAMMING_IMPLEMENTATION ->
                    add(SolutionMethodRecommendation("Requirement-Driven Complete Code Synthesis", "Map every requested class/method/table row to complete source code and validate structure.", 1))
                TaskIntent.PROOF_OR_DERIVATION ->
                    add(SolutionMethodRecommendation("Structured Deductive Derivation", "Establish assumptions, apply logical/mathematical transformations, and state Q.E.D. conclusion.", 1))
                TaskIntent.DATA_ANALYSIS ->
                    add(SolutionMethodRecommendation("Structured Table Audit + Quantitative Evaluation", "Inspect table integrity and compute metrics cleanly from verified cells.", 1))
                TaskIntent.MULTI_STEP_INTERDISCIPLINARY ->
                    add(SolutionMethodRecommendation("Decomposed Multi-Domain Execution Plan", "Split into dependent domain subproblems, execute per-stage checks, and reconcile results.", 1))
                TaskIntent.CALCULATION -> {
                    if (u.primaryDomain == AcademicDomain.LINEAR_PROGRAMMING) {
                        add(SolutionMethodRecommendation("Simplex / Vertex Enumeration + Constraint Verification", "Evaluate candidate vertices/pivots against all constraints and optimality.", 1))
                    } else {
                        add(SolutionMethodRecommendation("Law/Formula Setup + Verified Numerical Evaluation", "Substitute extracted quantities cleanly (${relationships.firstOrNull().orEmpty()}) and verify units.", 1))
                    }
                }
                TaskIntent.INSUFFICIENT_DATA ->
                    add(SolutionMethodRecommendation("Report Unsolvable Gaps", "Missing inputs prevent reliable solving.", 1))
            }
        }
    }

    private fun identifyFailureRisks(
        u: ProblemUnderstanding,
        missingInfo: List<String>,
    ): List<String> = buildList {
        if (missingInfo.isNotEmpty()) {
            add("Incomplete or unreadable inputs may cause fabricated assumptions if not flagged.")
        }
        if (u.primaryDomain == AcademicDomain.LINEAR_PROGRAMMING || u.primaryDomain == AcademicDomain.INTEGER_PROGRAMMING) {
            add("Selecting an infeasible corner point or claiming optimality while a better feasible vertex exists.")
        }
        if (u.primaryDomain in setOf(AcademicDomain.PHYSICS, AcademicDomain.ELECTRONICS, AcademicDomain.COMPUTER_NETWORKS) &&
            u.unitsAndDimensions.isNotEmpty()
        ) {
            add("Unit mismatch (e.g., mA vs A, ms vs s, kOhm vs Ohm) distorting numeric magnitudes.")
        }
        if (u.taskIntent == TaskIntent.PROGRAMMING_IMPLEMENTATION || u.taskIntent == TaskIntent.PROGRAMMING_DEBUGGING) {
            add("Omitting requested methods/constructors, wrong target language syntax, or claiming runtime execution without a sandbox.")
        }
        if (u.artifacts.hasTables) {
            add("Dropping empty cells, shifting column indices, or silently overwriting [UNREADABLE] entries.")
        }
        if (u.primaryDomain == AcademicDomain.MIXED_DOMAIN) {
            add("Inconsistency between values computed in one subproblem and values consumed in another.")
        }
    }

    private fun detectMultiPartCount(text: String): Int {
        val lettered = Regex("(?:^|\\n|\\s)\\([a-dA-D1-4]\\)|(?:^|\\n)\\s*[a-dA-D1-4][.)]\\s+").findAll(text).count()
        val sequenceConnectors = Regex("\\b(?:and\\s+then|subsequently|part\\s+1|part\\s+2|part\\s+a|part\\s+b|first[,\\s]+.*second[,\\s]+)\\b", RegexOption.IGNORE_CASE)
            .findAll(text).count()
        return maxOf(lettered, if (sequenceConnectors > 0) 2 else 0)
    }
}
