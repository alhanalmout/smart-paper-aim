package com.example.verification

import com.example.orchestrator.ConsolidatedVerificationStatus
import java.util.Locale
import kotlin.math.abs

/**
 * Conservative verification status aggregator ensuring invalid critical steps are never hidden
 * and VERIFIED is never granted merely because no error was detected.
 */
object VerificationStatusAggregator {

    fun aggregate(
        layerOutcomes: List<LayerVerificationOutcome>,
        claimResults: List<ClaimVerificationResult>,
        evidenceList: List<VerificationEvidence>,
        policy: VerificationPolicy,
    ): Pair<ConsolidatedVerificationStatus, String> {
        // If the input or visual source itself is unreadable/insufficient, downstream extracted claims
        // cannot be trusted as definitively INVALID or speculatively corrected.
        val severeInputInsufficiency = evidenceList.any { ev ->
            ev.status == ConsolidatedVerificationStatus.INSUFFICIENT_DATA &&
                ev.severity == VerificationSeverity.CRITICAL &&
                (ev.layer == VerificationLayer.VISUAL_RELIABILITY || ev.evidenceId == "ev_struct_missing_input")
        }
        if (severeInputInsufficiency) {
            val detail = evidenceList.filter { it.status == ConsolidatedVerificationStatus.INSUFFICIENT_DATA }
                .map { it.supportingDetail.ifBlank { it.whatWasChecked } }
                .distinct()
                .take(3)
                .joinToString("; ")
                .ifBlank { "Input or visual information is insufficient to verify." }
            return ConsolidatedVerificationStatus.INSUFFICIENT_DATA to detail
        }

        val criticalInvalidEvidence = evidenceList.filter {
            it.status == ConsolidatedVerificationStatus.INVALID && it.severity == VerificationSeverity.CRITICAL
        }
        val criticalInvalidClaims = claimResults.filter {
            it.status == ConsolidatedVerificationStatus.INVALID && it.isCritical
        }
        if (criticalInvalidEvidence.isNotEmpty() || criticalInvalidClaims.isNotEmpty()) {
            val detail = (criticalInvalidEvidence.map { it.supportingDetail.ifBlank { it.whatWasChecked } } +
                criticalInvalidClaims.map { it.summary })
                .distinct()
                .take(3)
                .joinToString("; ")
            return ConsolidatedVerificationStatus.INVALID to "Critical invalid finding(s): $detail"
        }

        val hasInsufficientData = evidenceList.any {
            it.status == ConsolidatedVerificationStatus.INSUFFICIENT_DATA && it.severity == VerificationSeverity.CRITICAL
        } || layerOutcomes.any {
            it.status == ConsolidatedVerificationStatus.INSUFFICIENT_DATA
        }
        if (hasInsufficientData) {
            val detail = evidenceList.filter { it.status == ConsolidatedVerificationStatus.INSUFFICIENT_DATA }
                .map { it.supportingDetail.ifBlank { it.whatWasChecked } }
                .distinct()
                .take(3)
                .joinToString("; ")
                .ifBlank { "Required problem or visual information is missing." }
            return ConsolidatedVerificationStatus.INSUFFICIENT_DATA to detail
        }

        val applicableLayers = layerOutcomes.filter { it.status != ConsolidatedVerificationStatus.NOT_APPLICABLE }
        if (applicableLayers.isEmpty()) {
            return ConsolidatedVerificationStatus.NOT_APPLICABLE to "No verification layer applied to this input."
        }

        val verifiedIndependentCount = evidenceList.count {
            it.status == ConsolidatedVerificationStatus.VERIFIED && it.independentlyVerified
        }
        val verifiedSubstantiveNonIndependentCount = evidenceList.count {
            it.status == ConsolidatedVerificationStatus.VERIFIED &&
                !it.independentlyVerified &&
                it.evidenceId != "ev_struct_conclusion"
        }
        val verifiedAnyCount = evidenceList.count {
            it.status == ConsolidatedVerificationStatus.VERIFIED
        }
        val hasAnyInvalid = evidenceList.any { it.status == ConsolidatedVerificationStatus.INVALID } ||
            claimResults.any { it.status == ConsolidatedVerificationStatus.INVALID }
        val nonBlockingReviewIds = setOf("ev_xstep_ok", "ev_method_reviewed")
        val hasSubstantiveUnverifiedOrPartial = evidenceList.any { ev ->
            val isUnvOrPart = ev.status == ConsolidatedVerificationStatus.UNVERIFIED ||
                ev.status == ConsolidatedVerificationStatus.PARTIALLY_VERIFIED
            isUnvOrPart && !(ev.evidenceId in nonBlockingReviewIds && ev.severity == VerificationSeverity.INFO && ev.limitations.none { it.contains("unavailable", ignoreCase = true) })
        } || layerOutcomes.any { layer ->
            val isUnvOrPart = layer.status == ConsolidatedVerificationStatus.UNVERIFIED ||
                layer.status == ConsolidatedVerificationStatus.PARTIALLY_VERIFIED
            isUnvOrPart && (layer.evidence.isEmpty() || layer.evidence.any { ev ->
                (ev.status == ConsolidatedVerificationStatus.UNVERIFIED || ev.status == ConsolidatedVerificationStatus.PARTIALLY_VERIFIED) &&
                    !(ev.evidenceId in nonBlockingReviewIds && ev.severity == VerificationSeverity.INFO)
            })
        }

        if (policy.requireIndependentEvidenceForVerified && verifiedIndependentCount == 0) {
            if (hasAnyInvalid) {
                return ConsolidatedVerificationStatus.INVALID to
                    "Invalid finding detected without independent verified evidence to clear it."
            }
            if (verifiedSubstantiveNonIndependentCount > 0 && hasSubstantiveUnverifiedOrPartial) {
                return ConsolidatedVerificationStatus.PARTIALLY_VERIFIED to
                    "Only non-independent/structural checks passed; remaining scope is unverified."
            }
            return ConsolidatedVerificationStatus.UNVERIFIED to
                "No independent deterministic evidence verified the solution scope (absence of errors is not proof)."
        }

        if (verifiedAnyCount == 0) {
            return ConsolidatedVerificationStatus.UNVERIFIED to
                "No verification check succeeded with sufficient evidence."
        }

        if (hasAnyInvalid || hasSubstantiveUnverifiedOrPartial) {
            val reasons = buildList {
                if (hasAnyInvalid) add("non-critical invalid finding(s)")
                if (hasSubstantiveUnverifiedOrPartial) add("unverified or partial component(s)")
            }.joinToString(" and ")
            return ConsolidatedVerificationStatus.PARTIALLY_VERIFIED to
                "Some components were verified, but $reasons remain."
        }

        return ConsolidatedVerificationStatus.VERIFIED to
            "All applicable verification layers passed with sufficient supporting evidence."
    }

    fun aggregateMinor(statuses: List<ConsolidatedVerificationStatus>): ConsolidatedVerificationStatus {
        if (statuses.isEmpty()) return ConsolidatedVerificationStatus.NOT_APPLICABLE
        val nonNa = statuses.filter { it != ConsolidatedVerificationStatus.NOT_APPLICABLE }
        if (nonNa.isEmpty()) return ConsolidatedVerificationStatus.NOT_APPLICABLE
        return when {
            ConsolidatedVerificationStatus.INVALID in nonNa -> ConsolidatedVerificationStatus.INVALID
            ConsolidatedVerificationStatus.INSUFFICIENT_DATA in nonNa -> ConsolidatedVerificationStatus.INSUFFICIENT_DATA
            nonNa.all { it == ConsolidatedVerificationStatus.VERIFIED } -> ConsolidatedVerificationStatus.VERIFIED
            ConsolidatedVerificationStatus.VERIFIED in nonNa || ConsolidatedVerificationStatus.PARTIALLY_VERIFIED in nonNa ->
                ConsolidatedVerificationStatus.PARTIALLY_VERIFIED
            else -> ConsolidatedVerificationStatus.UNVERIFIED
        }
    }
}

/**
 * Deterministic extractor producing traceable [SolutionStepTarget] and [SolutionClaim] items
 * from steps and final answers without hardcoding specific exercises.
 */
object SolutionTargetExtractor {

    private val ARITH_EQ_REGEX = Regex(
        "([0-9][0-9.,+\\-*/^()\\s]*(?:sqrt|abs|sin|cos|tan|log|ln)?[0-9.,+\\-*/^()\\s]*)\\s*=\\s*(-?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?)\\s*([a-zA-ZµΩ°/%^23/]+)?",
    )
    private val VAR_ASSIGN_REGEX = Regex(
        "\\b([a-zA-Z][a-zA-Z0-9_]{0,8})\\s*=\\s*(-?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?)\\s*(mm|cm|km|m/s|km/h|m|mg|kg|g|ms|µs|us|ns|min|hours|hr|h|s|mA|µA|uA|A|mV|kV|V|kOhm|MOhm|ohms|ohm|kΩ|Ω|mL|L|Mbps|Gbps|kbps|bps|MiB|GiB|KiB|MB|GB|KB|bytes|byte|bits|bit|J|N|W|Hz|%)?",
        RegexOption.IGNORE_CASE,
    )
    private val STANDALONE_NUM_UNIT_REGEX = Regex(
        "(-?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?)\\s*(mm|cm|km|m/s|km/h|m|mg|kg|g|ms|µs|us|ns|min|hours|hr|h|s|mA|µA|uA|A|mV|kV|V|kOhm|MOhm|ohms|ohm|kΩ|Ω|mL|L|Mbps|Gbps|kbps|bps|MiB|GiB|KiB|MB|GB|KB|bytes|byte|bits|bit|J|N|W|Hz|%)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val HAS_OPERATOR_REGEX = Regex("[+\\-*/^()]")
    private val MULTI_NUM_EXPR_REGEX = Regex("\\d+(?:\\.\\d+)?\\s*[+\\-*/^]\\s*(?:\\(|-?\\d)")

    fun extractSteps(solution: CandidateSolution): List<SolutionStepTarget> =
        solution.steps.mapIndexed { idx, raw ->
            val equations = ARITH_EQ_REGEX.findAll(raw)
                .map { it.value.trim() }
                .toList()
            val vars = linkedMapOf<String, Pair<Double, String>>()
            VAR_ASSIGN_REGEX.findAll(raw).forEach { m ->
                val name = m.groupValues[1].lowercase(Locale.ROOT)
                val num = m.groupValues[2].toDoubleOrNull()
                val unit = m.groupValues[3]
                if (num != null && name !in RESERVED_NON_VARS) {
                    vars[name] = num to unit
                }
            }
            val units = STANDALONE_NUM_UNIT_REGEX.findAll(raw)
                .map { it.groupValues[2] }
                .distinct()
                .toList()
            SolutionStepTarget(
                stepIndex = idx,
                rawText = raw,
                equations = equations,
                variableAssignments = vars,
                units = units,
                isFinalStep = idx == solution.steps.lastIndex,
            )
        }

    fun extractClaims(
        solution: CandidateSolution,
        stepTargets: List<SolutionStepTarget>,
    ): List<SolutionClaim> {
        val claims = mutableListOf<SolutionClaim>()
        claims.addAll(solution.explicitClaims)
        var eqCounter = 1

        val isBinaryContext = isBinaryOrRadixContext(
            questionText = solution.questionText,
            finalAnswer = solution.finalAnswer,
            steps = solution.steps,
        )

        // Extract calculable equality claims from every step (handles chained a = b = c cleanly)
        stepTargets.forEach { step ->
            val cleaned = step.rawText
            val stepIsBinaryContext = isBinaryContext || isBinaryOrRadixContext(step.rawText, "", emptyList())
            ARITH_EQ_REGEX.findAll(cleaned).forEach { m ->
                val lhsRaw = m.groupValues[1].trim()
                    .replace(",", "")
                    .trimEnd('.', ';', ',')
                val rhsRaw = m.groupValues[2].trim()
                val rhsNum = rhsRaw.toDoubleOrNull() ?: return@forEach
                val unit = m.groupValues[3].trim()
                    .takeIf { it.isNotBlank() && UnitConversionHelper.isKnownUnit(it) }
                    .orEmpty()
                if (HAS_OPERATOR_REGEX.containsMatchIn(lhsRaw) && MULTI_NUM_EXPR_REGEX.containsMatchIn(lhsRaw)) {
                    // Strip trailing label digits separated by colon/space before expression
                    val expr = sanitizeCandidateExpression(lhsRaw)
                    if (expr.isNotBlank() && MULTI_NUM_EXPR_REGEX.containsMatchIn(expr)) {
                        // Never send binary / base-2 equations (e.g. 001100 + 000100 = 010000) to the base-10 evaluator.
                        if (shouldSkipDecimalEvaluationForBinary(expr, rhsRaw, stepIsBinaryContext)) {
                            return@forEach
                        }
                        claims.add(
                            SolutionClaim(
                                claimId = "claim_step_${step.stepIndex}_eq_${eqCounter++}",
                                label = "Step ${step.stepIndex + 1}: $expr = $rhsRaw${if (unit.isNotBlank()) " $unit" else ""}",
                                expressionOrText = m.value.trim(),
                                leftExpression = expr,
                                claimedValue = rhsRaw,
                                claimedNumeric = rhsNum,
                                unit = unit,
                                stepIndex = step.stepIndex,
                                isCritical = true,
                                isFinalAnswer = false,
                                source = "step_${step.stepIndex}",
                            )
                        )
                    }
                }
            }
        }

        // Extract equality or numeric claims from finalAnswer
        if (solution.finalAnswer.isNotBlank()) {
            var foundEqInFinal = false
            ARITH_EQ_REGEX.findAll(solution.finalAnswer).forEach { m ->
                val lhsRaw = m.groupValues[1].trim().replace(",", "")
                val rhsRaw = m.groupValues[2].trim()
                val rhsNum = rhsRaw.toDoubleOrNull() ?: return@forEach
                val unit = m.groupValues[3].trim()
                    .takeIf { it.isNotBlank() && UnitConversionHelper.isKnownUnit(it) }
                    .orEmpty()
                val expr = sanitizeCandidateExpression(lhsRaw)
                if (expr.isNotBlank() && MULTI_NUM_EXPR_REGEX.containsMatchIn(expr)) {
                    if (shouldSkipDecimalEvaluationForBinary(expr, rhsRaw, isBinaryContext)) {
                        return@forEach
                    }
                    foundEqInFinal = true
                    claims.add(
                        SolutionClaim(
                            claimId = "claim_final_eq_${eqCounter++}",
                            label = "Final Answer: $expr = $rhsRaw${if (unit.isNotBlank()) " $unit" else ""}",
                            expressionOrText = m.value.trim(),
                            leftExpression = expr,
                            claimedValue = rhsRaw,
                            claimedNumeric = rhsNum,
                            unit = unit,
                            stepIndex = null,
                            isCritical = true,
                            isFinalAnswer = true,
                            source = "final_answer",
                        )
                    )
                }
            }
            if (!foundEqInFinal) {
                VAR_ASSIGN_REGEX.findAll(solution.finalAnswer).forEach { m ->
                    val name = m.groupValues[1]
                    val rhsRaw = m.groupValues[2]
                    val rhsNum = rhsRaw.toDoubleOrNull() ?: return@forEach
                    val unit = m.groupValues[3]
                    if (name.lowercase(Locale.ROOT) !in RESERVED_NON_VARS) {
                        claims.add(
                            SolutionClaim(
                                claimId = "claim_final_var_${name.lowercase(Locale.ROOT)}_${eqCounter++}",
                                label = "Final Answer: $name = $rhsRaw${if (unit.isNotBlank()) " $unit" else ""}",
                                expressionOrText = m.value.trim(),
                                leftExpression = null,
                                claimedValue = rhsRaw,
                                claimedNumeric = rhsNum,
                                unit = unit,
                                stepIndex = null,
                                isCritical = true,
                                isFinalAnswer = true,
                                source = "final_answer",
                            )
                        )
                    }
                }
            }
        }
        return claims.distinctBy { it.claimId }
    }

    private fun sanitizeCandidateExpression(raw: String): String {
        val afterColon = raw.substringAfterLast(':').trim()
        val afterEquals = afterColon.substringAfterLast('=').trim()
        return afterEquals
            .replace('×', '*')
            .replace('÷', '/')
            .replace('−', '-')
            .replace(Regex("^[^0-9(+-]+"), "")
            .trim()
    }

    private val BINARY_CONTEXT_REGEX = Regex(
        """\b(?:binary|2'?s\s+complement|two'?s\s+complement|1'?s\s+complement|one'?s\s+complement|base[\s-]*2|radix|octal|hexadecimal)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val BINARY_OPERAND_REGEX = Regex("""\b[01]{4,}\b|\b0[01]+\b""")
    private val BINARY_INVALID_RESULT_REGEX = Regex("""^[0-2]+$""")

    internal fun isBinaryOrRadixContext(
        questionText: String,
        finalAnswer: String,
        steps: List<String>,
    ): Boolean {
        val combined = buildString {
            append(questionText).append(' ')
            append(finalAnswer).append(' ')
            steps.forEach { append(it).append(' ') }
        }
        return BINARY_CONTEXT_REGEX.containsMatchIn(combined)
    }

    internal fun shouldSkipDecimalEvaluationForBinary(
        expr: String,
        rhsRaw: String,
        isBinaryContext: Boolean,
    ): Boolean {
        val operandsLookBinary = BINARY_OPERAND_REGEX.containsMatchIn(expr) ||
            (rhsRaw.length >= 4 && rhsRaw.startsWith("0") && rhsRaw.all { it == '0' || it == '1' })
        if (!operandsLookBinary) return false
        if (isBinaryContext) return true
        // Even without explicit keywords, leading-zero multi-bit binary operands (e.g. "001100 + 000100")
        // should never be evaluated as decimal 1100 + 100.
        return Regex("""\b0[01]{3,}\b""").containsMatchIn(expr) && BINARY_INVALID_RESULT_REGEX.matches(rhsRaw)
    }

    private val RESERVED_NON_VARS = setOf("step", "part", "row", "col", "case", "line", "eq", "q", "no", "id")
}

/**
 * Deterministic SI & data-rate unit conversion and dimensional consistency helper.
 */
object UnitConversionHelper {

    data class UnitSpec(
        val family: String,
        val factorToBase: Double,
        val baseUnit: String,
        val canonicalDisplay: String,
    )

    private val UNIT_TABLE: Map<String, UnitSpec> = mapOf(
        // Length -> meters
        "mm" to UnitSpec("length", 1e-3, "m", "mm"),
        "cm" to UnitSpec("length", 1e-2, "m", "cm"),
        "m" to UnitSpec("length", 1.0, "m", "m"),
        "km" to UnitSpec("length", 1e3, "m", "km"),
        // Mass -> kg
        "mg" to UnitSpec("mass", 1e-6, "kg", "mg"),
        "g" to UnitSpec("mass", 1e-3, "kg", "g"),
        "kg" to UnitSpec("mass", 1.0, "kg", "kg"),
        // Time -> s
        "ns" to UnitSpec("time", 1e-9, "s", "ns"),
        "us" to UnitSpec("time", 1e-6, "s", "us"),
        "µs" to UnitSpec("time", 1e-6, "s", "µs"),
        "ms" to UnitSpec("time", 1e-3, "s", "ms"),
        "s" to UnitSpec("time", 1.0, "s", "s"),
        "min" to UnitSpec("time", 60.0, "s", "min"),
        "h" to UnitSpec("time", 3600.0, "s", "h"),
        "hr" to UnitSpec("time", 3600.0, "s", "hr"),
        "hours" to UnitSpec("time", 3600.0, "s", "hours"),
        // Velocity -> m/s
        "m/s" to UnitSpec("velocity", 1.0, "m/s", "m/s"),
        "km/h" to UnitSpec("velocity", 1.0 / 3.6, "m/s", "km/h"),
        // Current -> A
        "ua" to UnitSpec("current", 1e-6, "A", "uA"),
        "µa" to UnitSpec("current", 1e-6, "A", "µA"),
        "ma" to UnitSpec("current", 1e-3, "A", "mA"),
        "a" to UnitSpec("current", 1.0, "A", "A"),
        // Voltage -> V
        "mv" to UnitSpec("voltage", 1e-3, "V", "mV"),
        "v" to UnitSpec("voltage", 1.0, "V", "V"),
        "kv" to UnitSpec("voltage", 1e3, "V", "kV"),
        // Resistance -> ohm
        "ohm" to UnitSpec("resistance", 1.0, "ohm", "ohm"),
        "ohms" to UnitSpec("resistance", 1.0, "ohm", "ohms"),
        "ω" to UnitSpec("resistance", 1.0, "ohm", "Ω"),
        "kohm" to UnitSpec("resistance", 1e3, "ohm", "kOhm"),
        "kω" to UnitSpec("resistance", 1e3, "ohm", "kΩ"),
        "mohm" to UnitSpec("resistance", 1e6, "ohm", "MOhm"),
        // Volume -> L
        "ml" to UnitSpec("volume", 1e-3, "L", "mL"),
        "l" to UnitSpec("volume", 1.0, "L", "L"),
        // Force / Energy / Power / Freq
        "n" to UnitSpec("force", 1.0, "N", "N"),
        "j" to UnitSpec("energy", 1.0, "J", "J"),
        "w" to UnitSpec("power", 1.0, "W", "W"),
        "hz" to UnitSpec("frequency", 1.0, "Hz", "Hz"),
        // Data size -> bits (case-sensitive check handled in lookup)
        "bit" to UnitSpec("data_size", 1.0, "bit", "bit"),
        "bits" to UnitSpec("data_size", 1.0, "bit", "bits"),
        "byte" to UnitSpec("data_size", 8.0, "bit", "byte"),
        "bytes" to UnitSpec("data_size", 8.0, "bit", "bytes"),
        "kb" to UnitSpec("data_size", 1e3, "bit", "kb"),
        "kB" to UnitSpec("data_size", 8e3, "bit", "kB"),
        "KB" to UnitSpec("data_size", 8e3, "bit", "KB"),
        "KiB" to UnitSpec("data_size", 8.0 * 1024.0, "bit", "KiB"),
        "mb" to UnitSpec("data_size", 1e6, "bit", "mb"),
        "MB" to UnitSpec("data_size", 8e6, "bit", "MB"),
        "MiB" to UnitSpec("data_size", 8.0 * 1024.0 * 1024.0, "bit", "MiB"),
        "gb" to UnitSpec("data_size", 1e9, "bit", "gb"),
        "GB" to UnitSpec("data_size", 8e9, "bit", "GB"),
        "GiB" to UnitSpec("data_size", 8.0 * 1024.0 * 1024.0 * 1024.0, "bit", "GiB"),
        // Data rate -> bps
        "bps" to UnitSpec("data_rate", 1.0, "bps", "bps"),
        "kbps" to UnitSpec("data_rate", 1e3, "bps", "kbps"),
        "mbps" to UnitSpec("data_rate", 1e6, "bps", "Mbps"),
        "gbps" to UnitSpec("data_rate", 1e9, "bps", "Gbps"),
    )

    fun lookup(rawUnit: String): UnitSpec? {
        val trimmed = rawUnit.trim()
        if (trimmed.isEmpty()) return null
        UNIT_TABLE[trimmed]?.let { return it }
        return UNIT_TABLE[trimmed.lowercase(Locale.ROOT)]
    }

    fun isKnownUnit(rawUnit: String): Boolean = lookup(rawUnit) != null

    fun convert(value: Double, fromUnit: String, toUnit: String): Double? {
        val from = lookup(fromUnit) ?: return null
        val to = lookup(toUnit) ?: return null
        if (from.family != to.family) return null
        return value * (from.factorToBase / to.factorToBase)
    }

    fun valuesMatchWithinTolerance(
        expected: Double,
        actual: Double,
        absTol: Double = 1e-6,
        relTol: Double = 1e-4,
    ): Boolean {
        if (!expected.isFinite() || !actual.isFinite()) return false
        val diff = abs(expected - actual)
        if (diff <= absTol) return true
        val scale = maxOf(abs(expected), abs(actual), 1.0)
        return diff <= relTol * scale
    }
}
