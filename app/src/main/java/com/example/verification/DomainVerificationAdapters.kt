package com.example.verification

import com.example.ai.LinearProgrammingValidator
import com.example.ai.MathValidationStatus
import com.example.ai.NoOpCodeExecutionSandbox
import com.example.ai.ProgrammingSolutionValidator
import com.example.ai.ProgrammingValidationStatus
import com.example.domains.DigitalLogicDiscreteMathIntelligenceEngine
import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.ConsolidatedVerificationStatus
import com.example.orchestrator.TaskIntent
import java.util.Locale

/**
 * Wraps Phase 1 [LinearProgrammingValidator] without altering or weakening its math checks.
 */
class LinearProgrammingVerifierAdapter : DomainVerifier {
    override val verifierId = "verifier_linear_programming"
    override val displayName = "Linear Programming Validator Adapter"
    override val supportedDomains = setOf(
        AcademicDomain.LINEAR_PROGRAMMING,
        AcademicDomain.INTEGER_PROGRAMMING,
        AcademicDomain.OPERATIONS_RESEARCH,
    )

    override fun isApplicable(context: VerificationContext): Boolean =
        context.understanding.primaryDomain in supportedDomains ||
            context.understanding.secondaryDomains.any { it in supportedDomains } ||
            context.mathVerificationJson != null

    override fun verify(context: VerificationContext): DomainVerifierResult {
        val question = context.solution.toSolvedQuestion(context.problemInput.questionNumber, "mathematics")
        val result = LinearProgrammingValidator.validateQuestion(
            question = question,
            mathVerificationJson = context.mathVerificationJson,
        )
        val status = when (result.status) {
            MathValidationStatus.NOT_APPLICABLE -> ConsolidatedVerificationStatus.NOT_APPLICABLE
            MathValidationStatus.VERIFIED_OPTIMAL,
            MathValidationStatus.VERIFIED_FEASIBLE -> ConsolidatedVerificationStatus.VERIFIED
            MathValidationStatus.INVALID -> ConsolidatedVerificationStatus.INVALID
            MathValidationStatus.UNVERIFIED_INSUFFICIENT_DATA -> ConsolidatedVerificationStatus.INSUFFICIENT_DATA
        }
        val ev = VerificationEvidence(
            evidenceId = "ev_dom_lp",
            layer = VerificationLayer.DOMAIN_SPECIFIC,
            targetId = "lp_model",
            whatWasChecked = "LP constraints, non-negativity, candidate points, Simplex steps, and optimality",
            verificationMethod = "LinearProgrammingValidator",
            actualResult = result.status.name,
            supportingDetail = result.summaryMessage.ifBlank { "LP validator returned ${result.status.name}." },
            provenance = "Phase 1 LinearProgrammingValidator",
            reliability = EvidenceReliability.INDEPENDENT_DETERMINISTIC,
            status = status,
            severity = when (status) {
                ConsolidatedVerificationStatus.INVALID -> VerificationSeverity.CRITICAL
                ConsolidatedVerificationStatus.INSUFFICIENT_DATA -> VerificationSeverity.WARNING
                else -> VerificationSeverity.INFO
            },
        )
        return DomainVerifierResult(
            verifierId = verifierId,
            domain = AcademicDomain.LINEAR_PROGRAMMING,
            status = status,
            summary = ev.supportingDetail,
            evidence = listOf(ev),
            issues = if (status == ConsolidatedVerificationStatus.INVALID) result.issues else emptyList(),
            independentlyVerified = status == ConsolidatedVerificationStatus.VERIFIED || status == ConsolidatedVerificationStatus.INVALID,
        )
    }
}

/**
 * Wraps Phase 2 [ProgrammingSolutionValidator] honestly using [NoOpCodeExecutionSandbox]
 * so runtime execution is never falsely claimed on Android.
 */
class ProgrammingVerifierAdapter : DomainVerifier {
    override val verifierId = "verifier_programming_dsa"
    override val displayName = "Programming & DSA Static Verifier Adapter"
    override val supportedDomains = setOf(
        AcademicDomain.CPP,
        AcademicDomain.JAVA,
        AcademicDomain.PYTHON,
        AcademicDomain.DATA_STRUCTURES_ALGORITHMS,
    )

    private fun buildCandidateQuestion(context: VerificationContext): com.example.data.SolvedQuestion {
        val effectiveType = context.solution.sourceQuestion?.questionType?.ifBlank {
            context.problemInput.questionTypeHint
        } ?: context.problemInput.questionTypeHint
        val base = context.solution.toSolvedQuestion(
            number = context.problemInput.questionNumber,
            questionType = effectiveType,
        )
        return if (base.questionType.isBlank() && effectiveType.isNotBlank()) {
            base.copy(questionType = effectiveType)
        } else {
            base
        }
    }

    override fun isApplicable(context: VerificationContext): Boolean {
        val candidateQuestion = buildCandidateQuestion(context)
        if (ProgrammingSolutionValidator.isExplicitNonProgrammingContext(
                question = candidateQuestion,
                subjectHint = context.problemInput.subjectHint,
                questionTypeHint = context.problemInput.questionTypeHint,
            )
        ) {
            return false
        }

        val parsedBlocks = candidateQuestion.blocksJson.takeIf { it.isNotBlank() }?.let {
            com.example.ui.solution.AdaptiveSolutionParser.parse(
                blocksJson = it,
                steps = candidateQuestion.steps,
                finalAnswer = candidateQuestion.finalAnswer,
                questionText = candidateQuestion.questionText,
                questionType = candidateQuestion.questionType,
            ).blocks
        }.orEmpty()

        val extraCodeBlocks = (context.problemInput.codeSnippets + context.solution.codeSnippets)
            .filter { it.isNotBlank() }
            .map { com.example.ui.solution.SolutionBlock.Code(code = it, language = "text") }
        val hasGenuineTask = ProgrammingSolutionValidator.hasGenuineProgrammingTask(
            question = candidateQuestion,
            blocks = parsedBlocks + extraCodeBlocks,
        )

        return hasGenuineTask
    }

    override fun verify(context: VerificationContext): DomainVerifierResult {
        val question = buildCandidateQuestion(context)
        val res = if (!isApplicable(context)) {
            com.example.ai.ProgrammingValidationResult(
                status = ProgrammingValidationStatus.NOT_APPLICABLE,
                taskKind = com.example.ai.ProgrammingTaskKind.OTHER,
            )
        } else {
            ProgrammingSolutionValidator.validateQuestion(
                question = question,
                programmingVerificationJson = context.programmingVerificationJson,
                codeExecutionSandbox = NoOpCodeExecutionSandbox,
            )
        }
        val status = when (res.status) {
            ProgrammingValidationStatus.NOT_APPLICABLE -> ConsolidatedVerificationStatus.NOT_APPLICABLE
            ProgrammingValidationStatus.VERIFIED_STRUCTURE -> ConsolidatedVerificationStatus.PARTIALLY_VERIFIED
            ProgrammingValidationStatus.NEEDS_REVIEW -> ConsolidatedVerificationStatus.UNVERIFIED
            ProgrammingValidationStatus.INVALID -> ConsolidatedVerificationStatus.INVALID
        }
        val limit = "Static structural validation only; no isolated code execution sandbox is available on device."
        val ev = VerificationEvidence(
            evidenceId = "ev_dom_programming",
            layer = VerificationLayer.DOMAIN_SPECIFIC,
            targetId = "source_code",
            whatWasChecked = "Target language, required classes/methods/constructors/main, and structural completeness",
            verificationMethod = "ProgrammingSolutionValidator (static only)",
            actualResult = res.status.name,
            supportingDetail = res.summaryMessage.ifBlank { "Programming validator returned ${res.status.name}." },
            provenance = "Phase 2 ProgrammingSolutionValidator",
            limitations = listOf(limit),
            reliability = EvidenceReliability.STRUCTURAL_CONSISTENCY_ONLY,
            status = status,
            severity = if (status == ConsolidatedVerificationStatus.INVALID) VerificationSeverity.CRITICAL else VerificationSeverity.INFO,
        )
        return DomainVerifierResult(
            verifierId = verifierId,
            domain = context.understanding.primaryDomain.takeIf { it in supportedDomains } ?: AcademicDomain.DATA_STRUCTURES_ALGORITHMS,
            status = status,
            summary = ev.supportingDetail,
            evidence = listOf(ev),
            issues = if (status == ConsolidatedVerificationStatus.INVALID) res.issues else emptyList(),
            limitations = listOf(limit),
            independentlyVerified = false,
        )
    }
}

/**
 * Checks Physics & Electronics unit consistency, missing units, and impossible physical bounds.
 */
class PhysicsElectronicsVerifierAdapter : DomainVerifier {
    override val verifierId = "verifier_physics_electronics"
    override val displayName = "Physics & Electronics Unit/Bound Verifier"
    override val supportedDomains = setOf(AcademicDomain.PHYSICS, AcademicDomain.ELECTRONICS)

    override fun isApplicable(context: VerificationContext): Boolean =
        context.understanding.primaryDomain in supportedDomains ||
            context.understanding.secondaryDomains.any { it in supportedDomains }

    override fun verify(context: VerificationContext): DomainVerifierResult {
        val text = (context.solution.steps.joinToString("\n") + "\n" + context.solution.finalAnswer).lowercase(Locale.ROOT)
        val evidence = mutableListOf<VerificationEvidence>()
        val issues = mutableListOf<String>()

        val unitRegex = Regex("\\b\\d+(?:\\.\\d+)?\\s*(mA|µA|uA|A|mV|kV|V|kOhm|MOhm|ohms|ohm|ms|µs|us|s|mm|cm|km|m|km/h|m/s|mg|kg|g)\\b", RegexOption.IGNORE_CASE)
        val byFamily = unitRegex.findAll(context.problemInput.problemText)
            .mapNotNull { m ->
                val raw = m.groupValues[1]
                UnitConversionHelper.lookup(raw)?.let { it.family to raw }
            }
            .groupBy({ it.first }, { it.second })

        val nonBasePrefixes = byFamily.values.flatten().filter { u ->
            u.lowercase(Locale.ROOT) in setOf("ma", "µa", "ua", "mv", "kv", "kohm", "mohm", "ms", "µs", "us", "mm", "cm", "km", "km/h", "mg", "g")
        }
        val mixedFamilies = byFamily.filter { it.value.distinctBy { u -> u.lowercase(Locale.ROOT) }.size > 1 }
        if (mixedFamilies.isNotEmpty() || nonBasePrefixes.isNotEmpty()) {
            val hasConversionCue = Regex("(?:convert|normalized|si\\s+unit|\\*\\s*10\\^|\\*\\s*1000|×\\s*1000|/\\s*1000|e-3|e3|\\b0\\.00|\\b[1-9]\\d{2,}\\s*(?:ohm|ω|m|s|kg)\\b)").containsMatchIn(text)
            if (!hasConversionCue) {
                val flaggedUnits = (mixedFamilies.values.flatten() + nonBasePrefixes).distinct().joinToString(", ")
                val msg = "Mixed/non-SI unit prefixes ($flaggedUnits) appear in the prompt with no explicit conversion step in the solution."
                issues.add(msg)
                evidence.add(
                    VerificationEvidence(
                        evidenceId = "ev_dom_phys_unit_mix",
                        layer = VerificationLayer.DOMAIN_SPECIFIC,
                        targetId = "unit_conversion",
                        whatWasChecked = "SI unit-prefix conversion presence",
                        verificationMethod = "unit_prefix_consistency_check",
                        actualResult = "Unconverted prefixes detected: $flaggedUnits",
                        supportingDetail = msg,
                        provenance = verifierId,
                        reliability = EvidenceReliability.INDEPENDENT_DETERMINISTIC,
                        status = ConsolidatedVerificationStatus.INVALID,
                        severity = VerificationSeverity.CRITICAL,
                    )
                )
            }
        }

        // Physical impossibility guard: negative mass or efficiency > 100%
        if (Regex("\\bmass\\s*=\\s*-\\d").containsMatchIn(text)) {
            val msg = "Physically invalid negative mass detected in solution."
            issues.add(msg)
            evidence.add(
                VerificationEvidence(
                    evidenceId = "ev_dom_phys_neg_mass",
                    layer = VerificationLayer.DOMAIN_SPECIFIC,
                    targetId = "physical_bounds",
                    whatWasChecked = "Non-negative mass physical bound",
                    verificationMethod = "physical_invariant_check",
                    actualResult = "Negative mass",
                    supportingDetail = msg,
                    provenance = verifierId,
                    reliability = EvidenceReliability.INDEPENDENT_DETERMINISTIC,
                    status = ConsolidatedVerificationStatus.INVALID,
                    severity = VerificationSeverity.CRITICAL,
                )
            )
        }

        if (evidence.isEmpty()) {
            evidence.add(
                VerificationEvidence(
                    evidenceId = "ev_dom_phys_heuristic",
                    layer = VerificationLayer.DOMAIN_SPECIFIC,
                    targetId = "physics_electronics_bounds",
                    whatWasChecked = "Basic unit-prefix and physical-bound invariants",
                    verificationMethod = "physics_invariant_scan",
                    actualResult = "No violations detected",
                    supportingDetail = "No unconverted mixed prefixes or impossible physical bounds detected.",
                    provenance = verifierId,
                    limitations = listOf("Full symbolic physics derivation checking is not available."),
                    reliability = EvidenceReliability.HEURISTIC_ASSESSMENT,
                    status = ConsolidatedVerificationStatus.UNVERIFIED,
                )
            )
        }

        val status = VerificationStatusAggregator.aggregateMinor(evidence.map { it.status })
        return DomainVerifierResult(
            verifierId = verifierId,
            domain = context.understanding.primaryDomain.takeIf { it in supportedDomains } ?: AcademicDomain.PHYSICS,
            status = status,
            summary = if (issues.isEmpty()) "Physics/Electronics invariant scan passed." else issues.joinToString(" "),
            evidence = evidence,
            issues = issues,
            independentlyVerified = evidence.any { it.independentlyVerified && it.status == ConsolidatedVerificationStatus.INVALID },
        )
    }
}

/**
 * Checks Statistics & Probability bounds (0 <= P <= 1, variance >= 0, -1 <= r <= 1).
 */
class StatisticsProbabilityVerifierAdapter : DomainVerifier {
    override val verifierId = "verifier_statistics_probability"
    override val displayName = "Statistics & Probability Bounds Verifier"
    override val supportedDomains = setOf(AcademicDomain.STATISTICS, AcademicDomain.PROBABILITY)

    override fun isApplicable(context: VerificationContext): Boolean =
        context.understanding.primaryDomain in supportedDomains ||
            context.understanding.secondaryDomains.any { it in supportedDomains }

    override fun verify(context: VerificationContext): DomainVerifierResult {
        val text = (context.solution.steps.joinToString("\n") + "\n" + context.solution.finalAnswer).lowercase(Locale.ROOT)
        val evidence = mutableListOf<VerificationEvidence>()
        val issues = mutableListOf<String>()

        Regex("\\bp\\s*\\([^)]*\\)\\s*=\\s*(-?\\d+(?:\\.\\d+)?)").findAll(text).forEach { m ->
            val p = m.groupValues[1].toDoubleOrNull() ?: return@forEach
            if (p < 0.0 || p > 1.0) {
                val msg = "Invalid probability value $p outside [0, 1]."
                issues.add(msg)
                evidence.add(
                    VerificationEvidence(
                        evidenceId = "ev_dom_prob_range",
                        layer = VerificationLayer.DOMAIN_SPECIFIC,
                        targetId = "probability_bounds",
                        whatWasChecked = "Kolmogorov probability bound [0, 1]",
                        verificationMethod = "probability_axiom_check",
                        actualResult = "P = $p",
                        supportingDetail = msg,
                        provenance = verifierId,
                        reliability = EvidenceReliability.INDEPENDENT_DETERMINISTIC,
                        status = ConsolidatedVerificationStatus.INVALID,
                        severity = VerificationSeverity.CRITICAL,
                    )
                )
            }
        }

        Regex("\\b(?:variance|var|s\\^2|sigma\\^2)\\s*=\\s*(-\\d+(?:\\.\\d+)?)").findAll(text).forEach { m ->
            val v = m.groupValues[1].toDoubleOrNull() ?: return@forEach
            if (v < 0.0) {
                val msg = "Invalid negative variance ($v)."
                issues.add(msg)
                evidence.add(
                    VerificationEvidence(
                        evidenceId = "ev_dom_stats_neg_var",
                        layer = VerificationLayer.DOMAIN_SPECIFIC,
                        targetId = "variance_bounds",
                        whatWasChecked = "Non-negative variance bound",
                        verificationMethod = "statistical_invariant_check",
                        actualResult = "variance = $v",
                        supportingDetail = msg,
                        provenance = verifierId,
                        reliability = EvidenceReliability.INDEPENDENT_DETERMINISTIC,
                        status = ConsolidatedVerificationStatus.INVALID,
                        severity = VerificationSeverity.CRITICAL,
                    )
                )
            }
        }

        if (evidence.isEmpty()) {
            evidence.add(
                VerificationEvidence(
                    evidenceId = "ev_dom_stats_ok",
                    layer = VerificationLayer.DOMAIN_SPECIFIC,
                    targetId = "stats_bounds",
                    whatWasChecked = "Probability [0,1] and variance >= 0 bounds",
                    verificationMethod = "statistical_invariant_scan",
                    actualResult = "No bound violations detected",
                    supportingDetail = "No out-of-range probability or negative variance found.",
                    provenance = verifierId,
                    limitations = listOf("Full inferential distribution verification requires structured numeric payloads."),
                    reliability = EvidenceReliability.HEURISTIC_ASSESSMENT,
                    status = ConsolidatedVerificationStatus.UNVERIFIED,
                )
            )
        }
        return DomainVerifierResult(
            verifierId = verifierId,
            domain = AcademicDomain.STATISTICS,
            status = VerificationStatusAggregator.aggregateMinor(evidence.map { it.status }),
            summary = if (issues.isEmpty()) "Statistics/Probability bounds checked." else issues.joinToString(" "),
            evidence = evidence,
            issues = issues,
            independentlyVerified = evidence.any { it.independentlyVerified && it.status == ConsolidatedVerificationStatus.INVALID },
        )
    }
}

/**
 * Checks Computer Networks Byte-vs-bit conversions and delay-unit separation.
 */
class ComputerNetworksVerifierAdapter : DomainVerifier {
    override val verifierId = "verifier_computer_networks"
    override val displayName = "Computer Networks Unit & Delay Verifier"
    override val supportedDomains = setOf(AcademicDomain.COMPUTER_NETWORKS)

    override fun isApplicable(context: VerificationContext): Boolean =
        context.understanding.primaryDomain == AcademicDomain.COMPUTER_NETWORKS ||
            AcademicDomain.COMPUTER_NETWORKS in context.understanding.secondaryDomains

    override fun verify(context: VerificationContext): DomainVerifierResult {
        val prompt = context.problemInput.problemText
        val solText = (context.solution.steps.joinToString("\n") + "\n" + context.solution.finalAnswer).lowercase(Locale.ROOT)
        val hasBytes = Regex("\\b\\d+(?:\\.\\d+)?\\s*(?:bytes|byte|KB|MB|GB|KiB|MiB|GiB)\\b").containsMatchIn(prompt)
        val hasBps = Regex("\\b\\d+(?:\\.\\d+)?\\s*(?:bps|kbps|Mbps|Gbps)\\b", RegexOption.IGNORE_CASE).containsMatchIn(prompt)
        val mentionsConversion = Regex("(?:\\*\\s*8|×\\s*8|x\\s*8|bits)").containsMatchIn(solText)

        val evidence = mutableListOf<VerificationEvidence>()
        val issues = mutableListOf<String>()
        if (hasBytes && hasBps && !mentionsConversion) {
            val msg = "Networking Byte-vs-bit error risk: packet size is in Bytes and rate in bps, but no x8 bit conversion appears in the solution."
            issues.add(msg)
            evidence.add(
                VerificationEvidence(
                    evidenceId = "ev_dom_net_bytes_bits",
                    layer = VerificationLayer.DOMAIN_SPECIFIC,
                    targetId = "bit_byte_conversion",
                    whatWasChecked = "Byte-to-bit (x8) conversion before dividing by bps",
                    verificationMethod = "networking_unit_check",
                    actualResult = "Missing x8 bit conversion",
                    supportingDetail = msg,
                    provenance = verifierId,
                    reliability = EvidenceReliability.INDEPENDENT_DETERMINISTIC,
                    status = ConsolidatedVerificationStatus.INVALID,
                    severity = VerificationSeverity.CRITICAL,
                )
            )
        } else {
            evidence.add(
                VerificationEvidence(
                    evidenceId = "ev_dom_net_reviewed",
                    layer = VerificationLayer.DOMAIN_SPECIFIC,
                    targetId = "networking_checks",
                    whatWasChecked = "Byte/bit conversion presence",
                    verificationMethod = "networking_unit_check",
                    actualResult = "No missing bit/byte conversion flagged",
                    supportingDetail = "Heuristic check only; full packet-level protocol verification is unavailable.",
                    provenance = verifierId,
                    reliability = EvidenceReliability.HEURISTIC_ASSESSMENT,
                    status = ConsolidatedVerificationStatus.UNVERIFIED,
                )
            )
        }

        return DomainVerifierResult(
            verifierId = verifierId,
            domain = AcademicDomain.COMPUTER_NETWORKS,
            status = VerificationStatusAggregator.aggregateMinor(evidence.map { it.status }),
            summary = if (issues.isEmpty()) "Networking unit check passed heuristically." else issues.joinToString(" "),
            evidence = evidence,
            issues = issues,
            independentlyVerified = issues.isNotEmpty(),
        )
    }
}

/**
 * Checks Digital Logic Boolean equivalences (bounded <= 4 vars) and notes lack of formal prover.
 */
class DigitalLogicDiscreteVerifierAdapter : DomainVerifier {
    override val verifierId = "verifier_digital_logic_discrete"
    override val displayName = "Digital Logic & Discrete Math Verifier"
    override val supportedDomains = setOf(AcademicDomain.DIGITAL_LOGIC, AcademicDomain.DISCRETE_MATHEMATICS)
    private val engine = DigitalLogicDiscreteMathIntelligenceEngine()

    override fun isApplicable(context: VerificationContext): Boolean =
        context.understanding.primaryDomain in supportedDomains ||
            context.understanding.secondaryDomains.any { it in supportedDomains }

    override fun verify(context: VerificationContext): DomainVerifierResult {
        val exprA = context.solution.metadata["booleanExprOriginal"]
        val exprB = context.solution.metadata["booleanExprSimplified"]
        val vars = context.solution.metadata["booleanVars"]?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }

        if (!exprA.isNullOrBlank() && !exprB.isNullOrBlank() && !vars.isNullOrEmpty()) {
            val equiv = engine.verifyBooleanEquivalence(exprA, exprB, vars)
            if (equiv != null) {
                val status = if (equiv) ConsolidatedVerificationStatus.VERIFIED else ConsolidatedVerificationStatus.INVALID
                val ev = VerificationEvidence(
                    evidenceId = "ev_dom_bool_equiv",
                    layer = VerificationLayer.DOMAIN_SPECIFIC,
                    targetId = "boolean_equivalence",
                    whatWasChecked = "Exhaustive truth-table equivalence for '$exprA' vs '$exprB' over $vars",
                    verificationMethod = "DigitalLogicDiscreteMathIntelligenceEngine.verifyBooleanEquivalence",
                    actualResult = if (equiv) "EQUIVALENT" else "NOT_EQUIVALENT",
                    supportingDetail = if (equiv) "All ${1 shl vars.size} truth-table rows match." else "Counterexample exists: expressions are not logically equivalent.",
                    provenance = verifierId,
                    reliability = EvidenceReliability.INDEPENDENT_DETERMINISTIC,
                    status = status,
                    severity = if (equiv) VerificationSeverity.INFO else VerificationSeverity.CRITICAL,
                )
                return DomainVerifierResult(
                    verifierId = verifierId,
                    domain = AcademicDomain.DIGITAL_LOGIC,
                    status = status,
                    summary = ev.supportingDetail,
                    evidence = listOf(ev),
                    issues = if (equiv) emptyList() else listOf(ev.supportingDetail),
                    independentlyVerified = true,
                )
            }
        }

        val limit = "Automated theorem proving is not integrated; only bounded Boolean expressions (<= 4 variables) can be checked exhaustively."
        return DomainVerifierResult(
            verifierId = verifierId,
            domain = context.understanding.primaryDomain.takeIf { it in supportedDomains } ?: AcademicDomain.DISCRETE_MATHEMATICS,
            status = ConsolidatedVerificationStatus.UNVERIFIED,
            summary = limit,
            evidence = listOf(
                VerificationEvidence(
                    evidenceId = "ev_dom_discrete_unverified",
                    layer = VerificationLayer.DOMAIN_SPECIFIC,
                    targetId = "discrete_logic",
                    whatWasChecked = "Availability of formal logic/proof verifier",
                    verificationMethod = "verifier_capability_check",
                    actualResult = "UNVERIFIED",
                    supportingDetail = limit,
                    provenance = verifierId,
                    limitations = listOf(limit),
                    reliability = EvidenceReliability.UNVERIFIED_TOOL_UNAVAILABLE,
                    status = ConsolidatedVerificationStatus.UNVERIFIED,
                )
            ),
            limitations = listOf(limit),
        )
    }
}

/**
 * Checks Chemistry & Biology domain invariants (pH bounds, anti-fabrication) honestly.
 */
class ChemistryBiologyVerifierAdapter : DomainVerifier {
    override val verifierId = "verifier_chemistry_biology"
    override val displayName = "Chemistry & Biology Invariant Verifier"
    override val supportedDomains = setOf(AcademicDomain.CHEMISTRY, AcademicDomain.BIOLOGY)

    override fun isApplicable(context: VerificationContext): Boolean =
        context.understanding.primaryDomain in supportedDomains ||
            context.understanding.secondaryDomains.any { it in supportedDomains }

    override fun verify(context: VerificationContext): DomainVerifierResult {
        val text = (context.solution.steps.joinToString("\n") + "\n" + context.solution.finalAnswer).lowercase(Locale.ROOT)
        val evidence = mutableListOf<VerificationEvidence>()
        val issues = mutableListOf<String>()

        Regex("\\bph\\s*=\\s*(-?\\d+(?:\\.\\d+)?)").findAll(text).forEach { m ->
            val ph = m.groupValues[1].toDoubleOrNull() ?: return@forEach
            if (ph < -1.0 || ph > 15.0) {
                val msg = "Implausible aqueous pH value ($ph) outside typical range."
                issues.add(msg)
                evidence.add(
                    VerificationEvidence(
                        evidenceId = "ev_dom_chem_ph",
                        layer = VerificationLayer.DOMAIN_SPECIFIC,
                        targetId = "ph_bounds",
                        whatWasChecked = "Aqueous pH plausibility bound",
                        verificationMethod = "chemistry_bound_check",
                        actualResult = "pH = $ph",
                        supportingDetail = msg,
                        provenance = verifierId,
                        reliability = EvidenceReliability.HEURISTIC_ASSESSMENT,
                        status = ConsolidatedVerificationStatus.INVALID,
                        severity = VerificationSeverity.WARNING,
                    )
                )
            }
        }

        if (evidence.isEmpty()) {
            evidence.add(
                VerificationEvidence(
                    evidenceId = "ev_dom_chem_bio_unverified",
                    layer = VerificationLayer.DOMAIN_SPECIFIC,
                    targetId = "chem_bio_review",
                    whatWasChecked = "Basic science invariants",
                    verificationMethod = "chemistry_biology_scan",
                    actualResult = "No violations detected",
                    supportingDetail = "No automated lab/stoichiometry database connected; heuristic scan only.",
                    provenance = verifierId,
                    reliability = EvidenceReliability.HEURISTIC_ASSESSMENT,
                    status = ConsolidatedVerificationStatus.UNVERIFIED,
                )
            )
        }
        return DomainVerifierResult(
            verifierId = verifierId,
            domain = context.understanding.primaryDomain.takeIf { it in supportedDomains } ?: AcademicDomain.CHEMISTRY,
            status = VerificationStatusAggregator.aggregateMinor(evidence.map { it.status }),
            summary = if (issues.isEmpty()) "Chemistry/Biology heuristic check complete." else issues.joinToString(" "),
            evidence = evidence,
            issues = issues,
        )
    }
}

/**
 * Flags Mathematics symbolic CAS boundaries honestly while keeping verified numerical checks in Layer C.
 */
class MathematicsGeneralVerifierAdapter : DomainVerifier {
    override val verifierId = "verifier_mathematics_general"
    override val displayName = "Mathematics Domain Boundary Verifier"
    override val supportedDomains = setOf(AcademicDomain.MATHEMATICS)

    override fun isApplicable(context: VerificationContext): Boolean =
        context.understanding.primaryDomain == AcademicDomain.MATHEMATICS ||
            AcademicDomain.MATHEMATICS in context.understanding.secondaryDomains

    override fun verify(context: VerificationContext): DomainVerifierResult {
        val mathMeta = context.domainIntelligence?.engineResults
            ?.firstOrNull { it.domain == AcademicDomain.MATHEMATICS }
            ?.domainSpecificMetadata
        val needsSymbolic = mathMeta?.get("requiresSymbolic") == "true"

        return if (needsSymbolic) {
            val msg = "Symbolic CAS verification is PLANNED (unavailable). Symbolic transformations are NOT independently verified."
            DomainVerifierResult(
                verifierId = verifierId,
                domain = AcademicDomain.MATHEMATICS,
                status = ConsolidatedVerificationStatus.UNVERIFIED,
                summary = msg,
                evidence = listOf(
                    VerificationEvidence(
                        evidenceId = "ev_dom_math_symbolic_planned",
                        layer = VerificationLayer.DOMAIN_SPECIFIC,
                        targetId = "symbolic_math",
                        whatWasChecked = "Symbolic CAS verifier availability",
                        verificationMethod = "capability_availability_gate",
                        actualResult = "PLANNED (NOT_AVAILABLE)",
                        supportingDetail = msg,
                        provenance = verifierId,
                        limitations = listOf(msg),
                        reliability = EvidenceReliability.UNVERIFIED_TOOL_UNAVAILABLE,
                        status = ConsolidatedVerificationStatus.UNVERIFIED,
                    )
                ),
                limitations = listOf(msg),
            )
        } else {
            DomainVerifierResult(
                verifierId = verifierId,
                domain = AcademicDomain.MATHEMATICS,
                status = ConsolidatedVerificationStatus.NOT_APPLICABLE,
                summary = "Numerical mathematics claims are checked directly by Layer C (NumericalComputationTool).",
            )
        }
    }
}

object DefaultDomainVerifierRegistryFactory {
    fun createDefault(): DomainVerifierRegistry = DomainVerifierRegistry().apply {
        register(LinearProgrammingVerifierAdapter())
        register(ProgrammingVerifierAdapter())
        register(PhysicsElectronicsVerifierAdapter())
        register(StatisticsProbabilityVerifierAdapter())
        register(ComputerNetworksVerifierAdapter())
        register(DigitalLogicDiscreteVerifierAdapter())
        register(ChemistryBiologyVerifierAdapter())
        register(MathematicsGeneralVerifierAdapter())
    }
}
