package com.example.domains

import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.CapabilityIds
import com.example.orchestrator.ProblemUnderstanding
import com.example.orchestrator.TaskIntent
import com.example.tools.ToolAvailability
import com.example.tools.ToolIds
import java.util.Locale

class DigitalLogicDiscreteMathIntelligenceEngine : DomainIntelligenceEngine {

    override val engineId = DomainEngineIds.DIGITAL_LOGIC_DISCRETE
    override val displayName = "Digital Logic & Discrete Mathematics Intelligence Engine"
    override val supportedDomains = setOf(
        AcademicDomain.DIGITAL_LOGIC,
        AcademicDomain.DISCRETE_MATHEMATICS,
    )

    override fun evaluateRelevance(understanding: ProblemUnderstanding): DomainEngineEvaluation? {
        if (!understanding.isInformationSufficient) return null
        val lower = understanding.originalStatement.lowercase(Locale.ROOT)
        val logicTopics = detectDigitalLogicTopics(lower)
        val discreteTopics = detectDiscreteMathTopics(lower)
        val matches = understanding.primaryDomain in supportedDomains ||
            understanding.secondaryDomains.any { it in supportedDomains } ||
            logicTopics.isNotEmpty() || discreteTopics.isNotEmpty()
        if (!matches) return null

        val domain = when {
            logicTopics.size >= discreteTopics.size && logicTopics.isNotEmpty() -> AcademicDomain.DIGITAL_LOGIC
            discreteTopics.isNotEmpty() -> AcademicDomain.DISCRETE_MATHEMATICS
            else -> understanding.primaryDomain
        }
        val score = (if (understanding.primaryDomain in supportedDomains) 0.78 else 0.42) +
            ((logicTopics.size + discreteTopics.size) * 0.10).coerceAtMost(0.22)
        return DomainEngineEvaluation(
            engineId = engineId,
            domain = domain,
            relevanceScore = score.coerceIn(0.0, 1.0),
            confidence = if (score >= 0.75) DomainConfidenceLevel.HIGH else DomainConfidenceLevel.MEDIUM,
            reason = "Detected ${(logicTopics + discreteTopics).ifEmpty { listOf("logic_discrete") }.joinToString(", ")}.",
            isPrimaryCandidate = understanding.primaryDomain in supportedDomains,
        )
    }

    override fun analyze(understanding: ProblemUnderstanding): DomainAnalysisResult {
        val text = understanding.originalStatement
        val lower = text.lowercase(Locale.ROOT)
        val logicTopics = detectDigitalLogicTopics(lower)
        val discreteTopics = detectDiscreteMathTopics(lower)
        val allTopics = (logicTopics + discreteTopics).distinct().ifEmpty { listOf("boolean_algebra") }
        val isDigitalLogic = logicTopics.isNotEmpty() && logicTopics.size >= discreteTopics.size
        val primaryDomain = if (isDigitalLogic) AcademicDomain.DIGITAL_LOGIC else AcademicDomain.DISCRETE_MATHEMATICS
        val isProof = "proof_techniques" in discreteTopics || understanding.taskIntent == TaskIntent.PROOF_OR_DERIVATION

        val vars = BOOLEAN_VAR_REGEX.findAll(text)
            .map { it.groupValues[1] }
            .filter { it !in setOf("AND", "OR", "NOT", "XOR", "NAND", "NOR", "SOP", "POS", "K") }
            .distinct()
            .take(6)
            .toList()

        val laws = buildList {
            if ("boolean_algebra" in logicTopics || "truth_table" in logicTopics || "k_map" in logicTopics) {
                add("De Morgan's Laws, Distributive/Absorption laws, SOP/POS canonical forms")
            }
            if ("number_systems" in logicTopics) add("Positional radix conversion and two's complement binary arithmetic")
            if ("sequential_circuits" in logicTopics) add("Flip-flop excitation/characteristic tables & state transition diagrams")
            if ("combinatorics" in discreteTopics) add("Permutations P(n,r) = n!/(n-r)!, Combinations C(n,r) = n!/(r!(n-r)!), Pigeonhole Principle")
            if ("graph_theory" in discreteTopics) add("Handshaking Lemma sum(deg) = 2|E|; Euler/Hamiltonian/bipartite criteria")
            if ("proof_techniques" in discreteTopics) add("Mathematical induction (base case + inductive step), contradiction, contrapositive")
            if (isEmpty()) add("Logical equivalence laws and set-theoretic identities")
        }

        val methodologies = buildList {
            if ("truth_table" in logicTopics || "boolean_algebra" in logicTopics) {
                add(
                    CandidateMethodology(
                        methodId = "logic_truth_table_verification",
                        name = "Exhaustive Truth-Table Equivalence Check",
                        description = "Enumerates all 2^k input assignments (bounded k <= 6) to verify Boolean equivalence or tautology.",
                        applicableConditions = listOf("Boolean expression with <= 6 variables"),
                        requiredInputs = listOf("Boolean formula(s)", "Variable list"),
                        expectedOutputs = listOf("Truth table", "Tautology / satisfiability / equivalence verdict"),
                        preconditions = listOf("Unambiguous Boolean operator precedence"),
                        limitations = listOf("Exponential scaling beyond 6 variables; bounded safely"),
                        requiredCapabilitiesOrTools = listOf(CapabilityIds.LOGICAL_REASONING),
                        verificationStrategy = "Evaluate every row of the truth table consistently.",
                        suitabilityScore = 0.92,
                        selected = true,
                        decisionReason = "Exhaustive check guarantees logical soundness for small variable counts.",
                    )
                )
            }
            if ("k_map" in logicTopics) {
                add(
                    CandidateMethodology(
                        methodId = "logic_kmap_minimization",
                        name = "Karnaugh Map (K-Map) Implicant Grouping",
                        description = "Maps minterms/don't-cares in Gray-code order and forms minimal power-of-two groups.",
                        applicableConditions = listOf("2 to 4 (max 5) Boolean variables"),
                        requiredInputs = listOf("Minterms/maxterms and any don't-care terms"),
                        expectedOutputs = listOf("Minimal SOP or POS expression"),
                        preconditions = listOf("Minterm indices within 0..2^n - 1"),
                        limitations = listOf("Must verify simplified expression against original truth table"),
                        requiredCapabilitiesOrTools = listOf(CapabilityIds.LOGICAL_REASONING),
                        verificationStrategy = "Cross-check simplified expression against every input minterm.",
                        suitabilityScore = 0.90,
                        selected = true,
                        decisionReason = "Standard minimal-gate synthesis method.",
                    )
                )
            }
            if (isProof) {
                add(
                    CandidateMethodology(
                        methodId = "discrete_formal_proof",
                        name = "Structured Discrete Proof (Direct / Induction / Contradiction)",
                        description = "Clearly separates base/inductive hypothesis or negation assumption from logical deduction.",
                        applicableConditions = listOf("Prove/show/verify discrete statement"),
                        requiredInputs = listOf("Statement, quantifiers, and domain"),
                        expectedOutputs = listOf("Complete structured proof"),
                        preconditions = listOf("Domain (N, Z, graphs, sets) defined"),
                        limitations = listOf("No automated theorem prover available"),
                        requiredCapabilitiesOrTools = listOf(CapabilityIds.LOGICAL_REASONING),
                        verificationStrategy = "Verify base case, inductive step, and quantifier order.",
                        suitabilityScore = 0.89,
                        selected = true,
                        decisionReason = "Distinguishes theoretical proof from numerical computation.",
                    )
                )
            }
            if ("number_systems" in logicTopics || "combinatorics" in discreteTopics) {
                add(
                    CandidateMethodology(
                        methodId = "discrete_exact_counting_radix",
                        name = "Exact Counting / Radix Conversion",
                        description = "Applies positional weights or factorial/binomial formulas using exact numerical evaluation.",
                        applicableConditions = listOf("Explicit bit-width, radix, or counting parameters"),
                        requiredInputs = listOf("Base/bit-width or n, r values"),
                        expectedOutputs = listOf("Converted representation or exact count"),
                        preconditions = listOf("Non-negative integers; sign representation stated if signed"),
                        limitations = listOf("Signed vs unsigned bit representation must be explicit"),
                        requiredCapabilitiesOrTools = listOf(ToolIds.NUMERICAL_COMPUTATION),
                        verificationStrategy = "Convert back to original radix or check complement bounds.",
                        suitabilityScore = 0.88,
                        selected = !isProof,
                        decisionReason = "Deterministic numerical evaluation supported cleanly.",
                    )
                )
            }
        }

        val verifications = buildList {
            add(
                DomainVerificationRequirement(
                    checkId = "logic_chk_consistency",
                    title = if (isDigitalLogic) "Truth-Table & Logic Equivalence Check" else "Deductive & Quantifier Consistency Check",
                    requiredCapabilityOrValidator = CapabilityIds.LOGICAL_REASONING,
                    mandatory = true,
                    rationale = "Ensure Boolean simplifications match original minterms or proof steps preserve quantifiers.",
                    avoidsFalseClaim = "Prevents invalid De Morgan flips or broken induction base cases.",
                )
            )
        }

        val tools = if ("number_systems" in logicTopics || "combinatorics" in discreteTopics) {
            listOf(
                RecommendedToolRef(
                    toolId = ToolIds.NUMERICAL_COMPUTATION,
                    operationHint = "evaluate_expression",
                    required = false,
                    expectedAvailability = ToolAvailability.AVAILABLE,
                    rationale = "Compute exact radix/combinatorial values safely.",
                )
            )
        } else {
            emptyList()
        }

        return DomainAnalysisResult(
            engineId = engineId,
            domain = primaryDomain,
            subdisciplines = allTopics,
            confidence = DomainConfidenceLevel.HIGH,
            confidenceScore = 0.84,
            taskIntent = understanding.taskIntent,
            relevantConcepts = allTopics.map { it.replace('_', ' ') },
            requiredFacts = listOf("Variables/domain", "Operator conventions (SOP/POS, signed/unsigned, quantifier domain)"),
            knownQuantities = understanding.knownData.map { DomainQuantity(it.name, it.value, it.unit, false, it.source) },
            unknownQuantities = vars.map { DomainQuantity(it, isUnknown = true) },
            unitChecks = emptyList(),
            constraints = understanding.constraints,
            assumptions = listOf(
                DomainAssumption("logic_two_valued", "Standard two-valued Boolean logic {0, 1} / {False, True}.", engineId, "logic_semantics", true)
            ),
            applicableLawsOrFormulas = laws,
            candidateMethodologies = methodologies,
            stepBlueprints = listOf(
                DomainStepBlueprint(1, "Extract Variables & Formal Form", "Identify Boolean/logical variables, sets, or radix specifications.", expectedOutput = "formal_spec"),
                DomainStepBlueprint(2, "Apply Logic/Discrete Rules", "Construct truth table, K-map groups, proof steps, or counting formula.", dependsOnOrders = listOf(1), expectedOutput = "derived_result"),
                DomainStepBlueprint(3, "Verify Equivalence / Bounds", "Confirm consistency across all rows or boundary cases.", dependsOnOrders = listOf(2), expectedOutput = "verified_logic_output"),
            ),
            missingInformation = buildList {
                val involvesBinaryArithmetic = BINARY_ARITHMETIC_REGEX.containsMatchIn(lower)
                val hasRepresentationSpec = REPRESENTATION_SPEC_REGEX.containsMatchIn(lower)
                if ("number_systems" in logicTopics &&
                    "binary" in lower &&
                    involvesBinaryArithmetic &&
                    !hasRepresentationSpec
                ) {
                    add("Signed vs unsigned representation or bit-width not specified for binary arithmetic.")
                }
            },
            ambiguities = emptyList(),
            edgeCases = listOf("Don't-care terms in K-map", "Empty set base case", "Signed overflow in two's complement"),
            recommendedTools = tools,
            verificationRequirements = verifications,
            unsupportedOrUncertainConditions = if (isProof) listOf("Formal proof checker unavailable; logical review only.") else emptyList(),
        )
    }

    /**
     * Bounded truth-table consistency evaluator for simple Boolean expressions (AND, OR, NOT, XOR, &, |, !).
     * Never executes arbitrary code; capped at 4 variables (16 rows).
     */
    fun verifyBooleanEquivalence(exprA: String, exprB: String, variables: List<String>): Boolean? {
        if (variables.isEmpty() || variables.size > 4) return null
        val rows = 1 shl variables.size
        for (mask in 0 until rows) {
            val env = variables.mapIndexed { idx, v -> v.uppercase(Locale.ROOT) to (((mask shr idx) and 1) == 1) }.toMap()
            val va = evalBoolean(exprA, env) ?: return null
            val vb = evalBoolean(exprB, env) ?: return null
            if (va != vb) return false
        }
        return true
    }

    private fun evalBoolean(raw: String, env: Map<String, Boolean>): Boolean? {
        val norm = raw.uppercase(Locale.ROOT)
            .replace("AND", "&")
            .replace("XOR", "^")
            .replace("OR", "|")
            .replace("NOT", "!")
            .replace("~", "!")
            .replace("\\s+".toRegex(), "")
        if (norm.isEmpty() || norm.length > 120) return null
        return runCatching {
            val p = BoolParser(norm, env)
            val v = p.parseOr()
            if (p.isAtEnd()) v else null
        }.getOrNull()
    }

    private class BoolParser(private val s: String, private val env: Map<String, Boolean>) {
        private var pos = 0
        fun isAtEnd() = pos >= s.length
        private fun peek() = s.getOrNull(pos)
        fun parseOr(): Boolean {
            var v = parseXor()
            while (peek() == '|') {
                pos++
                val rhs = parseXor()
                v = v || rhs
            }
            return v
        }
        private fun parseXor(): Boolean {
            var v = parseAnd()
            while (peek() == '^') {
                pos++
                val rhs = parseAnd()
                v = v xor rhs
            }
            return v
        }
        private fun parseAnd(): Boolean {
            var v = parseNot()
            while (peek() == '&') {
                pos++
                val rhs = parseNot()
                v = v && rhs
            }
            return v
        }
        private fun parseNot(): Boolean =
            if (peek() == '!') { pos++; !parseNot() } else parseAtom()
        private fun parseAtom(): Boolean {
            val ch = peek() ?: error("EOF")
            return when {
                ch == '(' -> {
                    pos++
                    val v = parseOr()
                    if (peek() != ')') error("unclosed")
                    pos++
                    v
                }
                ch == '1' -> { pos++; true }
                ch == '0' -> { pos++; false }
                ch.isLetter() -> {
                    pos++
                    env[ch.toString()] ?: error("unknown var")
                }
                else -> error("unexpected char")
            }
        }
    }

    private fun detectDigitalLogicTopics(lower: String): List<String> = buildList {
        if (Regex("\\b(?:boolean\\s+algebra|boolean\\s+simplification|logic\\s+gate|nand|nor|xor|sop|pos|de\\s+morgan)\\b").containsMatchIn(lower)) add("boolean_algebra")
        if (Regex("\\b(?:truth\\s+table|tautology|logical\\s+equivalence)\\b").containsMatchIn(lower)) add("truth_table")
        if (Regex("\\b(?:karnaugh|k-?map|minterm|maxterm)\\b").containsMatchIn(lower)) add("k_map")
        if (Regex("\\b(?:multiplexer|mux|decoder|encoder|adder|combinational\\s+circuit)\\b").containsMatchIn(lower)) add("combinational_circuits")
        if (Regex("\\b(?:flip[-\\s]?flop|latch|counter|state\\s+machine|sequential\\s+circuit)\\b").containsMatchIn(lower)) add("sequential_circuits")
        if (Regex("\\b(?:binary|hexadecimal|octal|two'?s\\s+complement|radix|number\\s+system)\\b").containsMatchIn(lower)) add("number_systems")
    }

    private fun detectDiscreteMathTopics(lower: String): List<String> = buildList {
        if (Regex("\\b(?:set\\s+theory|power\\s+set|equivalence\\s+relation|bijection|injection|surjection|relation)\\b").containsMatchIn(lower)) add("sets_relations_functions")
        if (Regex("\\b(?:propositional\\s+logic|predicate\\s+logic|quantifier|modus\\s+ponens)\\b").containsMatchIn(lower)) add("logic_propositions")
        if (Regex("\\b(?:mathematical\\s+induction|proof\\s+by\\s+contradiction|contrapositive|prove\\s+that)\\b").containsMatchIn(lower)) add("proof_techniques")
        if (Regex("\\b(?:permutation|combination|pigeonhole|combinatoric\\w*|combinatorial|recurrence\\s+relation)\\b").containsMatchIn(lower)) add("combinatorics")
        if (Regex("\\b(?:graph\\s+theory|eulerian|hamiltonian|bipartite|isomorphic|chromatic|planar\\s+graph)\\b").containsMatchIn(lower)) add("graph_theory")
    }

    private companion object {
        private val BOOLEAN_VAR_REGEX = Regex("\\b([A-Z])\\b")
        private val BINARY_ARITHMETIC_REGEX = Regex(
            "\\b(?:add(?:ition)?|subtract(?:ion)?|multipl(?:y|ication)|divid(?:e|sion)|overflow|borrow|carry|arithmetic\\s+shift|twos?\\s+complement|2'?s\\s+complement|1'?s\\s+complement|signed\\s+range)\\b|[+\\-*/×÷]"
        )
        private val REPRESENTATION_SPEC_REGEX = Regex("\\b(?:signed|unsigned|complement|bits?)\\b")
    }
}
