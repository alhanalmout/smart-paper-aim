package com.example.orchestrator

import java.util.Locale
import kotlin.math.abs

class ProblemDecomposer(
    private val understandingEngine: ProblemUnderstandingEngine = ProblemUnderstandingEngine(),
) {
    /**
     * Domain-independent decomposition: splits only when genuinely needed (multi-part clauses,
     * mixed-domain workflows, or explicit multi-stage dependencies) and avoids unnecessary splits
     * on simple single-intent problems.
     */
    fun decompose(
        understanding: ProblemUnderstanding,
        analysis: ProblemAnalysis,
    ): DecompositionPlan {
        if (!understanding.isInformationSufficient) {
            return DecompositionPlan(
                wasDecomposed = false,
                reason = "Problem has insufficient information; decomposition skipped until missing inputs are resolved.",
                subproblems = emptyList(),
            )
        }

        if (!analysis.needsDecomposition) {
            val single = SubproblemNode(
                id = "sub_1",
                orderIndex = 1,
                title = "Primary ${understanding.primaryDomain.displayName} Task",
                promptFragment = understanding.originalStatement,
                domain = understanding.primaryDomain,
                intent = understanding.taskIntent,
                dependsOn = emptyList(),
                parallelGroup = 0,
                expectedOutput = understanding.expectedAnswerFormat.key,
                verificationCriteria = listOf(analysis.verificationStrategySummary),
            )
            return DecompositionPlan(
                wasDecomposed = false,
                reason = "Single focused problem can be solved without splitting.",
                subproblems = listOf(single),
            )
        }

        // Strategy 1: Explicit lettered/numbered clauses: (a)/(b) or 1./2.
        val clauseSplits = extractExplicitSubClauses(understanding.originalStatement)
        if (clauseSplits.size >= 2) {
            val nodes = mutableListOf<SubproblemNode>()
            clauseSplits.forEachIndexed { idx, clause ->
                val subU = understandingEngine.understand(
                    ProblemInput(
                        questionNumber = "${understanding.questionNumber}.${idx + 1}",
                        problemText = clause,
                        subjectHint = understanding.primaryDomain.key,
                    )
                )
                val referencesPrev = idx > 0 && DEPENDS_ON_PREVIOUS_REGEX.containsMatchIn(clause)
                val deps = if (referencesPrev) listOf(nodes.last().id) else emptyList()
                val group = if (deps.isEmpty()) 0 else nodes.last().parallelGroup + 1
                nodes.add(
                    SubproblemNode(
                        id = "sub_${idx + 1}",
                        orderIndex = idx + 1,
                        title = "Part ${idx + 1}: ${subU.primaryDomain.displayName}",
                        promptFragment = clause,
                        domain = if (subU.primaryDomain == AcademicDomain.UNKNOWN_DOMAIN) understanding.primaryDomain else subU.primaryDomain,
                        intent = subU.taskIntent,
                        dependsOn = deps,
                        parallelGroup = group,
                        expectedOutput = subU.expectedAnswerFormat.key,
                        verificationCriteria = listOf("Verify Part ${idx + 1} (${subU.taskIntent.key}) consistency"),
                    )
                )
            }
            return DecompositionPlan(
                wasDecomposed = true,
                reason = "Decomposed explicit multi-part prompt into ${nodes.size} tracked subproblems.",
                subproblems = nodes,
            )
        }

        // Strategy 2: Mixed-domain or multi-stage pipeline decomposition (e.g., Data/Math -> Code, or sequential stages)
        if (understanding.primaryDomain == AcademicDomain.MIXED_DOMAIN && understanding.secondaryDomains.size >= 2) {
            val stageDomains = orderDomainsByNaturalDependency(understanding.secondaryDomains, understanding.originalStatement)
            val nodes = stageDomains.mapIndexed { idx, dom ->
                val subIntent = inferStageIntent(dom, understanding.taskIntent)
                val deps = if (idx == 0) emptyList() else listOf("sub_$idx")
                SubproblemNode(
                    id = "sub_${idx + 1}",
                    orderIndex = idx + 1,
                    title = "Stage ${idx + 1}: ${dom.displayName}",
                    promptFragment = understanding.originalStatement,
                    domain = dom,
                    intent = subIntent,
                    dependsOn = deps,
                    parallelGroup = idx,
                    expectedOutput = "${dom.key}_stage_output",
                    verificationCriteria = listOf("Verify ${dom.displayName} constraints and output consistency"),
                )
            }
            return DecompositionPlan(
                wasDecomposed = true,
                reason = "Decomposed mixed-domain problem across ${stageDomains.joinToString(" -> ") { it.displayName }}.",
                subproblems = nodes,
            )
        }

        // Strategy 3: Generic multi-stage decomposition (Data Extraction -> Core Computation -> Verification/Synthesis)
        val stage1 = SubproblemNode(
            id = "sub_1",
            orderIndex = 1,
            title = "Stage 1: Extract & Validate Known Parameters",
            promptFragment = understanding.originalStatement,
            domain = understanding.primaryDomain,
            intent = if (understanding.artifacts.hasTables) TaskIntent.DATA_ANALYSIS else understanding.taskIntent,
            dependsOn = emptyList(),
            parallelGroup = 0,
            expectedOutput = "verified_known_parameters",
            verificationCriteria = listOf("Confirm all input quantities, units, and table values are preserved without guessing"),
        )
        val stage2 = SubproblemNode(
            id = "sub_2",
            orderIndex = 2,
            title = "Stage 2: Solve Target Unknowns",
            promptFragment = understanding.originalStatement,
            domain = understanding.primaryDomain,
            intent = understanding.taskIntent,
            dependsOn = listOf("sub_1"),
            parallelGroup = 1,
            expectedOutput = understanding.expectedAnswerFormat.key,
            verificationCriteria = listOf("Confirm derived values satisfy governing laws/constraints"),
        )
        return DecompositionPlan(
            wasDecomposed = true,
            reason = "Multi-step analytical problem decomposed into parameter validation followed by target resolution.",
            subproblems = listOf(stage1, stage2),
        )
    }

    /**
     * Detects conflicting conclusions, failing subproblems, or contradictory numeric assignments
     * for the same symbol across subproblem outputs.
     */
    fun detectContradictions(results: List<SubproblemResult>): ContradictionReport {
        if (results.size <= 1) return ContradictionReport(hasContradictions = false)

        val descriptions = mutableListOf<String>()
        val seenNumericByKey = linkedMapOf<String, Pair<String, Double>>()

        results.forEach { res ->
            res.keyValues.forEach { (rawKey, rawVal) ->
                val normKey = rawKey.trim().lowercase(Locale.ROOT)
                val numeric = rawVal.trim().toDoubleOrNull()
                if (normKey.isNotEmpty() && numeric != null && numeric.isFinite()) {
                    val prev = seenNumericByKey[normKey]
                    if (prev != null && abs(prev.second - numeric) > 1e-4) {
                        descriptions.add(
                            "Conflicting values for '$rawKey': ${prev.first} produced ${prev.second}, whereas ${res.subproblemId} produced $numeric."
                        )
                    } else if (prev == null) {
                        seenNumericByKey[normKey] = res.subproblemId to numeric
                    }
                }
            }
        }

        val hasInvalid = results.any { it.status == ConsolidatedVerificationStatus.INVALID }
        val hasVerified = results.any { it.status == ConsolidatedVerificationStatus.VERIFIED }
        if (hasInvalid && hasVerified) {
            val invalidIds = results.filter { it.status == ConsolidatedVerificationStatus.INVALID }.joinToString { it.subproblemId }
            descriptions.add("Subproblem(s) [$invalidIds] failed verification while sibling subproblems reported verified status.")
        }

        return ContradictionReport(
            hasContradictions = descriptions.isNotEmpty(),
            descriptions = descriptions,
        )
    }

    private fun extractExplicitSubClauses(text: String): List<String> {
        val markerMatches = CLAUSE_MARKER_REGEX.findAll(text).toList()
        if (markerMatches.size >= 2) {
            val clauses = mutableListOf<String>()
            for (i in markerMatches.indices) {
                val start = markerMatches[i].range.last + 1
                val end = if (i + 1 < markerMatches.size) markerMatches[i + 1].range.first else text.length
                val snippet = text.substring(start, end).trim().trimEnd(',', ';')
                if (snippet.length >= 6) clauses.add(snippet)
            }
            if (clauses.size >= 2) return clauses
        }
        val seqSplit = SEQUENCE_SPLIT_REGEX.split(text).map { it.trim() }.filter { it.length >= 8 }
        if (seqSplit.size >= 2) return seqSplit
        return emptyList()
    }

    private fun orderDomainsByNaturalDependency(
        domains: List<AcademicDomain>,
        statement: String,
    ): List<AcademicDomain> {
        val programmingSet = setOf(AcademicDomain.CPP, AcademicDomain.JAVA, AcademicDomain.PYTHON, AcademicDomain.DATA_STRUCTURES_ALGORITHMS)
        val nonProg = domains.filterNot { it in programmingSet }
        val prog = domains.filter { it in programmingSet }
        val lower = statement.lowercase(Locale.ROOT)
        // Unless prompt explicitly puts implementation first, quantitative/physics/LP/stats feeds code
        return if (nonProg.isNotEmpty() && prog.isNotEmpty() && !lower.startsWith("write ")) {
            nonProg + prog
        } else {
            domains
        }
    }

    private fun inferStageIntent(domain: AcademicDomain, overallIntent: TaskIntent): TaskIntent =
        when (domain) {
            AcademicDomain.CPP, AcademicDomain.JAVA, AcademicDomain.PYTHON, AcademicDomain.DATA_STRUCTURES_ALGORITHMS ->
                when (overallIntent) {
                    TaskIntent.PROGRAMMING_DEBUGGING -> TaskIntent.PROGRAMMING_DEBUGGING
                    TaskIntent.OUTPUT_TRACING -> TaskIntent.OUTPUT_TRACING
                    else -> TaskIntent.PROGRAMMING_IMPLEMENTATION
                }
            AcademicDomain.STATISTICS, AcademicDomain.PROBABILITY -> TaskIntent.CALCULATION
            AcademicDomain.LINEAR_PROGRAMMING, AcademicDomain.INTEGER_PROGRAMMING,
            AcademicDomain.PHYSICS, AcademicDomain.ELECTRONICS, AcademicDomain.MATHEMATICS,
            AcademicDomain.COMPUTER_NETWORKS, AcademicDomain.OPERATIONS_RESEARCH -> TaskIntent.CALCULATION
            else -> overallIntent
        }

    private companion object {
        private val CLAUSE_MARKER_REGEX = Regex("(?:^|\\n|\\s)(?:\\([a-eA-E1-5]\\)|[1-5][.)](?=\\s+[A-Za-z\\u0600-\\u06FF]))")
        private val SEQUENCE_SPLIT_REGEX = Regex("\\s+(?:and\\s+then|after\\s+that,?)\\s+", RegexOption.IGNORE_CASE)
        private val DEPENDS_ON_PREVIOUS_REGEX = Regex("\\b(?:using\\s+(?:that|the|this)\\s+result|from\\s+part\\s+(?:a|1)|then\\s+(?:compute|use|store|print|verify)|hence|therefore)\\b", RegexOption.IGNORE_CASE)
    }
}
