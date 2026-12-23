package com.example.ai

import com.example.data.SolvedQuestion
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max

enum class LpProblemKind(val key: String) {
    LINEAR_PROGRAMMING("linear_programming"),
    GRAPHICAL_METHOD("graphical_method"),
    SIMPLEX_METHOD("simplex_method"),
    GENERAL_MATH("general_math"),
    OTHER("other");

    companion object {
        fun fromRaw(raw: String?): LpProblemKind =
            when (raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_')) {
                "linear_programming", "lp" -> LINEAR_PROGRAMMING
                "graphical_method", "graphical" -> GRAPHICAL_METHOD
                "simplex_method", "simplex" -> SIMPLEX_METHOD
                "general_math", "mathematics", "math" -> GENERAL_MATH
                else -> OTHER
            }
    }
}

enum class ObjectiveSense {
    MAXIMIZE,
    MINIMIZE;

    companion object {
        fun fromRaw(raw: String?): ObjectiveSense? =
            when (raw?.trim()?.lowercase()) {
                "max", "maximize", "maximise", "maximum" -> MAXIMIZE
                "min", "minimize", "minimise", "minimum" -> MINIMIZE
                else -> null
            }
    }
}

enum class ConstraintRelation(val symbol: String) {
    LE("<="),
    GE(">="),
    EQ("=");

    companion object {
        fun fromRaw(raw: String?): ConstraintRelation? =
            when (raw?.trim()) {
                "<=", "≤", "le" -> LE
                ">=", "≥", "ge" -> GE
                "=", "==", "eq" -> EQ
                else -> null
            }
    }
}

enum class CandidatePointRole {
    FEASIBLE,
    INFEASIBLE,
    CORNER,
    EDGE_ADJACENT,
    SIMPLEX_STEP,
    OPTIMAL,
    CANDIDATE;

    companion object {
        fun fromRaw(raw: String?): CandidatePointRole =
            when (raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_')) {
                "feasible" -> FEASIBLE
                "infeasible" -> INFEASIBLE
                "corner", "vertex", "extreme_point" -> CORNER
                "edge_adjacent", "adjacent" -> EDGE_ADJACENT
                "simplex_step", "simplex", "pivot_step" -> SIMPLEX_STEP
                "optimal", "optimum", "solution" -> OPTIMAL
                else -> CANDIDATE
            }
    }
}

enum class PointClassification {
    FEASIBLE,
    INFEASIBLE,
    EDGE_ADJACENT,
    OPTIMAL,
}

enum class MathValidationStatus {
    NOT_APPLICABLE,
    VERIFIED_OPTIMAL,
    VERIFIED_FEASIBLE,
    INVALID,
    UNVERIFIED_INSUFFICIENT_DATA,
}

data class LinearObjective(
    val sense: ObjectiveSense,
    val coefficients: Map<String, Double>,
    val constant: Double = 0.0,
)

data class LinearConstraint(
    val label: String,
    val coefficients: Map<String, Double>,
    val relation: ConstraintRelation,
    val rhs: Double,
)

data class CandidatePointInput(
    val label: String,
    val coordinates: Map<String, Double>,
    val role: CandidatePointRole = CandidatePointRole.CANDIDATE,
    val stepOrder: Int? = null,
    val reportedObjective: Double? = null,
    val claimedFeasible: Boolean = true,
    val basisVariables: Set<String> = emptySet(),
)

data class LinearProgrammingProblemSpec(
    val kind: LpProblemKind,
    val objective: LinearObjective?,
    val constraints: List<LinearConstraint>,
    val nonNegativeVariables: Set<String>,
    val assumeNonNegative: Boolean = true,
    val candidatePoints: List<CandidatePointInput>,
    val reportedFinalPoint: CandidatePointInput?,
    val requiresIntegerSolution: Boolean = false,
)

data class ConstraintViolation(
    val constraintLabel: String,
    val expression: String,
    val lhsValue: Double,
    val rhsValue: Double,
    val relation: ConstraintRelation,
)

data class EvaluatedPointResult(
    val label: String,
    val coordinates: Map<String, Double>,
    val classification: PointClassification,
    val isFeasible: Boolean,
    val isEdgeAdjacentToPrevious: Boolean?,
    val isOptimal: Boolean,
    val computedObjective: Double?,
    val reportedObjective: Double?,
    val objectiveMatches: Boolean?,
    val violatedConstraints: List<ConstraintViolation>,
    val violatedNonNegativity: List<String>,
)

data class SimplexValidationSummary(
    val totalStepsChecked: Int,
    val hasInfeasibleStep: Boolean,
    val hasObjectiveRegression: Boolean,
    val transitionPathProven: Boolean,
    val unverifiedReason: String? = null,
    val edgeAdjacencyVerified: Boolean = transitionPathProven,
)

data class MathValidationResult(
    val status: MathValidationStatus,
    val kind: LpProblemKind,
    val evaluatedPoints: List<EvaluatedPointResult> = emptyList(),
    val finalPointEvaluation: EvaluatedPointResult? = null,
    val optimalComputedObjective: Double? = null,
    val simplexSummary: SimplexValidationSummary? = null,
    val issues: List<String> = emptyList(),
    val summaryMessage: String = "",
)

/**
 * Deterministic validation engine for Linear Programming, Graphical Method, and Simplex Method
 * solutions. Never invents replacement solutions; either verifies mathematical validity or flags
 * exact violations / insufficient verification data.
 */
object LinearProgrammingValidator {

    private const val CONSTRAINT_EPS = 1e-6
    private const val OBJECTIVE_EPS = 1e-4
    private const val PIVOT_EPS = 1e-9
    private const val MAX_VERTEX_ENUM_VARS = 4
    private const val MAX_VERTEX_ENUM_INEQUALITIES = 14

    private val LP_KEYWORD_REGEX = Regex(
        "(linear\\s+programming|simplex|feasible\\s+region|graphical\\s+method|" +
            "objective\\s+function|maximize\\s+z|minimize\\s+z|subject\\s+to|" +
            "برمجة\\s+خطية|البرمجة\\s+الخطية|سمبلكس|المنطقة\\s+الممكنة|دالة\\s+الهدف)",
        RegexOption.IGNORE_CASE,
    )
    private val INTEGER_LP_KEYWORD_REGEX = Regex(
        "(integer\\s+(?:linear\\s+)?programming|mixed\\s+integer|\\bmilp\\b|\\bilp\\b|" +
            "branch\\s+and\\s+bound|cutting\\s+plane|must\\s+be\\s+integers?|" +
            "برمجة\\s+خطية\\s+صحيحة|أعداد\\s+صحيحة)",
        RegexOption.IGNORE_CASE,
    )
    private val UNRESTRICTED_KEYWORD_REGEX = Regex(
        "(unrestricted\\s+in\\s+sign|free\\s+in\\s+sign|غير\\s+مقيد\\s+الإشارة)",
        RegexOption.IGNORE_CASE,
    )
    private val OBJECTIVE_TEXT_REGEX = Regex(
        "(max(?:imize|imise)?|min(?:imize|imise)?)\\s+(?:z\\s*=\\s*)?([^\\n.;]+)",
        RegexOption.IGNORE_CASE,
    )
    private val NUMBER_TOKEN = "-?\\d+(?:\\.\\d+)?(?:\\s*/\\s*-?\\d+(?:\\.\\d+)?)?"
    private val COEFF_TOKEN = "(?:\\d+(?:\\.\\d+)?(?:/\\d+(?:\\.\\d+)?)?)"
    private val CONSTRAINT_TEXT_REGEX = Regex(
        "([+-]?\\s*(?:$COEFF_TOKEN)?\\s*[a-zA-Z]\\w*(?:\\s*[+-]\\s*(?:$COEFF_TOKEN)?\\s*[a-zA-Z]\\w*)*)\\s*(<=|>=|≤|≥|=)\\s*($NUMBER_TOKEN)"
    )
    private val TERM_TEXT_REGEX = Regex("([+-]?)\\s*($COEFF_TOKEN?)\\s*([a-zA-Z]\\w*)")
    private val COORD_PAIR_REGEX = Regex("\\(\\s*($NUMBER_TOKEN)\\s*,\\s*($NUMBER_TOKEN)\\s*\\)")
    private val VAR_ASSIGNMENT_REGEX = Regex("([a-zA-Z]\\w*)\\s*=\\s*($NUMBER_TOKEN)")

    fun isLpProblem(
        question: SolvedQuestion,
        structuredJson: JSONObject? = null,
    ): Boolean {
        val declaredKind = structuredJson?.optString("problemKind")
            ?.takeIf { it.isNotBlank() }
            ?.let { LpProblemKind.fromRaw(it) }
        if (declaredKind == LpProblemKind.LINEAR_PROGRAMMING ||
            declaredKind == LpProblemKind.GRAPHICAL_METHOD ||
            declaredKind == LpProblemKind.SIMPLEX_METHOD
        ) {
            return true
        }
        val combined = buildString {
            append(question.questionText)
            append('\n')
            append(question.finalAnswer)
            append('\n')
            question.steps.forEach {
                append(it)
                append('\n')
            }
        }
        return LP_KEYWORD_REGEX.containsMatchIn(combined)
    }

    fun parseStructuredSpec(obj: JSONObject): LinearProgrammingProblemSpec {
        val kind = LpProblemKind.fromRaw(obj.optString("problemKind"))

        val objectiveObj = obj.optJSONObject("objective")
        val objective = if (objectiveObj != null) {
            val sense = ObjectiveSense.fromRaw(objectiveObj.optString("sense"))
            val coeffs = parseVariableValueArray(objectiveObj.optJSONArray("coefficients"), "variable", "coefficient")
            val constant = objectiveObj.optDouble("constant", 0.0).takeIf { it.isFinite() } ?: 0.0
            if (sense != null && coeffs.isNotEmpty()) {
                LinearObjective(sense = sense, coefficients = coeffs, constant = constant)
            } else null
        } else null

        val constraintsArr = obj.optJSONArray("constraints")
        val constraints = buildList {
            if (constraintsArr != null) {
                for (i in 0 until constraintsArr.length()) {
                    val cObj = constraintsArr.optJSONObject(i) ?: continue
                    val terms = parseVariableValueArray(cObj.optJSONArray("terms"), "variable", "coefficient")
                    val relation = ConstraintRelation.fromRaw(cObj.optString("relation"))
                    val rhs = readFiniteDouble(cObj, "rhs")
                    if (terms.isNotEmpty() && relation != null && rhs != null) {
                        val label = cObj.optString("label").trim().ifBlank { "C${i + 1}" }
                        add(LinearConstraint(label = label, coefficients = terms, relation = relation, rhs = rhs))
                    }
                }
            }
        }

        val nonNegVars = mutableSetOf<String>()
        val nonNegArr = obj.optJSONArray("nonNegativeVariables")
        if (nonNegArr != null) {
            for (i in 0 until nonNegArr.length()) {
                val name = normalizeVarName(nonNegArr.optString(i))
                if (name.isNotEmpty()) nonNegVars.add(name)
            }
        }
        val assumeNonNegative = obj.optBoolean("assumeNonNegative", true)

        val candidatesArr = obj.optJSONArray("candidatePoints")
        val candidatePoints = buildList {
            if (candidatesArr != null) {
                for (i in 0 until candidatesArr.length()) {
                    val pObj = candidatesArr.optJSONObject(i) ?: continue
                    parseCandidatePoint(pObj, defaultLabel = "P${i + 1}")?.let(::add)
                }
            }
        }

        val reportedFinalPoint = obj.optJSONObject("reportedFinalPoint")?.let { pObj ->
            parseCandidatePoint(pObj, defaultLabel = "Final Solution", defaultRole = CandidatePointRole.OPTIMAL)
        }
        val requiresInteger = obj.optBoolean("integerProgramming", false)

        return LinearProgrammingProblemSpec(
            kind = kind,
            objective = objective,
            constraints = constraints,
            nonNegativeVariables = nonNegVars,
            assumeNonNegative = assumeNonNegative,
            candidatePoints = candidatePoints,
            reportedFinalPoint = reportedFinalPoint,
            requiresIntegerSolution = requiresInteger,
        )
    }

    fun validateQuestion(
        question: SolvedQuestion,
        mathVerificationJson: JSONObject? = null,
    ): MathValidationResult {
        if (!isLpProblem(question, mathVerificationJson)) {
            return MathValidationResult(
                status = MathValidationStatus.NOT_APPLICABLE,
                kind = LpProblemKind.OTHER,
            )
        }

        val combinedText = buildString {
            append(question.questionText)
            append('\n')
            append(question.finalAnswer)
            append('\n')
            question.steps.forEach { append(it).append('\n') }
        }
        val textRequiresInteger = INTEGER_LP_KEYWORD_REGEX.containsMatchIn(combinedText)

        val spec = if (mathVerificationJson != null) {
            parseStructuredSpec(mathVerificationJson).let { parsed ->
                if (textRequiresInteger) parsed.copy(requiresIntegerSolution = true) else parsed
            }
        } else {
            extractSpecFromLegacyQuestion(question).let { parsed ->
                if (textRequiresInteger) parsed.copy(requiresIntegerSolution = true) else parsed
            }
        }

        return validateSpec(spec)
    }

    fun validateSpec(spec: LinearProgrammingProblemSpec): MathValidationResult {
        val kind = if (spec.kind == LpProblemKind.OTHER) LpProblemKind.LINEAR_PROGRAMMING else spec.kind
        val allVars = collectAllVariables(spec)

        // Insufficient structural data: cannot fabricate a proof or claim validity.
        if (spec.constraints.isEmpty() || spec.objective == null || allVars.isEmpty()) {
            val missing = buildList {
                if (spec.objective == null) add("objective function")
                if (spec.constraints.isEmpty()) add("linear constraints")
                if (allVars.isEmpty()) add("decision variables")
            }.joinToString(", ")
            val reason = "Unverified: insufficient structured LP data ($missing) to verify mathematically."
            return MathValidationResult(
                status = MathValidationStatus.UNVERIFIED_INSUFFICIENT_DATA,
                kind = kind,
                issues = listOf(reason),
                summaryMessage = reason,
            )
        }

        val nonNegVars: Set<String> = if (spec.nonNegativeVariables.isNotEmpty()) {
            spec.nonNegativeVariables.map(::normalizeVarName).toSet()
        } else if (spec.assumeNonNegative) {
            allVars.toSet()
        } else {
            emptySet()
        }

        val issues = mutableListOf<String>()

        // 1. Compute exact feasible corner points (if problem dimensionality & inequality count allow)
        val inequalities = buildNormalizedInequalities(allVars, spec.constraints, nonNegVars)
        val vertexAnalysis = analyzeFeasibleVertices(allVars, inequalities, spec.objective)

        // 2. Determine if a Simplex path is present
        val isSimplex = kind == LpProblemKind.SIMPLEX_METHOD ||
            spec.candidatePoints.any { it.role == CandidatePointRole.SIMPLEX_STEP || it.stepOrder != null }

        val orderedCandidates = if (isSimplex) {
            spec.candidatePoints.sortedWith(
                compareBy<CandidatePointInput> { it.stepOrder ?: Int.MAX_VALUE }
            )
        } else {
            spec.candidatePoints
        }

        // 3. Evaluate every candidate point independently
        val evaluatedCandidates = mutableListOf<EvaluatedPointResult>()
        var previousSimplexCandidate: CandidatePointInput? = null
        var hasInfeasibleSimplexStep = false
        var hasObjectiveRegression = false
        var allSimplexEdgesAdjacent = isSimplex && orderedCandidates.size >= 2
        var allSimplexPivotsProven = isSimplex && orderedCandidates.size >= 2
        var simplexUnverifiedReason: String? = null

        for (candidate in orderedCandidates) {
            val isSimplexStep = candidate.role == CandidatePointRole.SIMPLEX_STEP || candidate.stepOrder != null
            val stepPivotCheck = if (isSimplexStep && previousSimplexCandidate != null) {
                evaluateSimplexTransition(
                    prev = previousSimplexCandidate,
                    curr = candidate,
                    variables = allVars,
                    inequalities = inequalities,
                    feasibleVertices = vertexAnalysis.feasibleVertices,
                    vertexAnalysisComplete = vertexAnalysis.complete,
                    objective = spec.objective,
                )
            } else {
                null
            }

            val eval = evaluatePoint(
                point = candidate,
                constraints = spec.constraints,
                nonNegVars = nonNegVars,
                objective = spec.objective,
                isEdgeAdjacent = stepPivotCheck?.isEdgeAdjacent,
                isOptimal = false,
            )

            // Check if a point claimed feasible / part of Simplex actually violates constraints
            if (!eval.isFeasible && (candidate.claimedFeasible || isSimplexStep || candidate.role == CandidatePointRole.OPTIMAL)) {
                val violationText = formatPointViolationSummary(eval)
                issues.add(violationText)
                if (isSimplexStep) {
                    hasInfeasibleSimplexStep = true
                }
            }

            // Even the initial Simplex step must be a true feasible vertex when structure permits checking
            if (isSimplexStep && previousSimplexCandidate == null && eval.isFeasible && vertexAnalysis.complete) {
                val startCoords = allVars.map { candidate.coordinates[it] ?: 0.0 }.toDoubleArray()
                if (!isExtremeVertex(startCoords, inequalities, allVars.size)) {
                    allSimplexEdgesAdjacent = false
                    allSimplexPivotsProven = false
                    if (simplexUnverifiedReason == null) {
                        simplexUnverifiedReason = "Initial Simplex point ${candidate.label} is not an extreme feasible vertex."
                    }
                }
            }

            if (eval.objectiveMatches == false) {
                issues.add(
                    "Objective value mismatch at ${eval.label}: reported ${formatNum(eval.reportedObjective!!)}, " +
                        "computed ${formatNum(eval.computedObjective!!)}."
                )
            }

            if (isSimplexStep && stepPivotCheck != null) {
                if (stepPivotCheck.objectiveRegressed) {
                    hasObjectiveRegression = true
                    val prevZ = computeObjective(spec.objective, previousSimplexCandidate!!.coordinates)
                    val currZ = eval.computedObjective ?: computeObjective(spec.objective, candidate.coordinates)
                    issues.add(
                        "Simplex objective moved in wrong direction at ${eval.label}: " +
                            "${formatNum(prevZ)} -> ${formatNum(currZ)} for ${spec.objective.sense.name}."
                    )
                }
                if (stepPivotCheck.basisContradiction != null) {
                    issues.add(stepPivotCheck.basisContradiction)
                }
                if (stepPivotCheck.isEdgeAdjacent != true) {
                    allSimplexEdgesAdjacent = false
                }
                if (!stepPivotCheck.pivotProven) {
                    allSimplexPivotsProven = false
                    if (simplexUnverifiedReason == null && stepPivotCheck.unverifiedReason != null) {
                        simplexUnverifiedReason = stepPivotCheck.unverifiedReason
                    }
                }
            }

            evaluatedCandidates.add(eval)
            if (isSimplexStep && eval.isFeasible) {
                previousSimplexCandidate = candidate
            } else if (isSimplexStep) {
                // Broken Simplex chain once an infeasible step occurs
                allSimplexEdgesAdjacent = false
                allSimplexPivotsProven = false
            }
        }

        // 4. Evaluate final reported solution
        val finalCandidate = spec.reportedFinalPoint
            ?: spec.candidatePoints.lastOrNull { it.role == CandidatePointRole.OPTIMAL }

        if (finalCandidate == null && evaluatedCandidates.isEmpty()) {
            val reason = "Unverified: no candidate points or final solution coordinates provided for verification."
            return MathValidationResult(
                status = MathValidationStatus.UNVERIFIED_INSUFFICIENT_DATA,
                kind = kind,
                issues = listOf(reason),
                summaryMessage = reason,
            )
        }

        var finalEval = finalCandidate?.let {
            evaluatePoint(
                point = it,
                constraints = spec.constraints,
                nonNegVars = nonNegVars,
                objective = spec.objective,
                isEdgeAdjacent = null,
                isOptimal = false,
            )
        }

        if (finalEval != null) {
            if (!finalEval.isFeasible) {
                issues.add(formatPointViolationSummary(finalEval))
            }
            if (finalEval.objectiveMatches == false) {
                issues.add(
                    "Final objective value mismatch: reported ${formatNum(finalEval.reportedObjective!!)}, " +
                        "computed ${formatNum(finalEval.computedObjective!!)}."
                )
            }
        }

        // 5. Compare against all feasible candidates & exact feasible vertices (when computable)
        val feasibleCandidateBestZ = evaluatedCandidates
            .filter { it.isFeasible }
            .mapNotNull { it.computedObjective }
            .let { list ->
                if (list.isEmpty()) null
                else if (spec.objective.sense == ObjectiveSense.MAXIMIZE) list.max() else list.min()
            }

        // If vertex enumeration was incomplete (e.g., parallel constraints with rank < n),
        // still test unboundedness starting from any verified feasible point.
        val unboundedWithIncompleteVertices = !vertexAnalysis.complete &&
            (finalEval?.isFeasible == true || evaluatedCandidates.any { it.isFeasible }) &&
            checkRayUnbounded(allVars, inequalities, spec.objective)

        val effectiveUnbounded = vertexAnalysis.isUnbounded || unboundedWithIncompleteVertices

        val exactOptimalZ = if (vertexAnalysis.complete && !effectiveUnbounded && vertexAnalysis.feasibleVertices.isNotEmpty()) {
            val vertexValues = vertexAnalysis.feasibleVertices.map { computeObjective(spec.objective, it) }
            if (spec.objective.sense == ObjectiveSense.MAXIMIZE) vertexValues.max() else vertexValues.min()
        } else {
            null
        }

        if (effectiveUnbounded) {
            issues.add("Linear program is unbounded in the ${spec.objective.sense.name} direction; no finite optimal solution exists.")
        } else if (vertexAnalysis.complete && vertexAnalysis.feasibleVertices.isEmpty() && finalEval != null) {
            issues.add("Feasible region is empty; no feasible optimal solution exists.")
        }

        val benchmarkBestZ = listOfNotNull(exactOptimalZ, feasibleCandidateBestZ).let { values ->
            if (values.isEmpty()) null
            else if (spec.objective.sense == ObjectiveSense.MAXIMIZE) values.max() else values.min()
        }

        var finalIsProvenOptimal = false
        if (finalEval != null && finalEval.isFeasible && finalEval.computedObjective != null && benchmarkBestZ != null) {
            val zFinal = finalEval.computedObjective
            val tol = objectiveTolerance(benchmarkBestZ)
            val beaten = when (spec.objective.sense) {
                ObjectiveSense.MAXIMIZE -> benchmarkBestZ > zFinal + tol
                ObjectiveSense.MINIMIZE -> benchmarkBestZ < zFinal - tol
            }
            if (beaten) {
                issues.add(
                    "Reported final solution (${formatNum(zFinal)}) is not optimal; feasible point achieves ${formatNum(benchmarkBestZ)}."
                )
            } else if (!spec.requiresIntegerSolution &&
                exactOptimalZ != null &&
                abs(zFinal - exactOptimalZ) <= objectiveTolerance(exactOptimalZ) &&
                !hasInfeasibleSimplexStep &&
                !hasObjectiveRegression
            ) {
                finalIsProvenOptimal = true
                finalEval = finalEval.copy(
                    isOptimal = true,
                    classification = PointClassification.OPTIMAL,
                )
            }
        }

        // Update OPTIMAL tag on candidate points that match proven optimum
        val finalCandidates = evaluatedCandidates.map { pt ->
            if (finalIsProvenOptimal &&
                pt.isFeasible &&
                pt.computedObjective != null &&
                exactOptimalZ != null &&
                abs(pt.computedObjective - exactOptimalZ) <= objectiveTolerance(exactOptimalZ)
            ) {
                pt.copy(isOptimal = true, classification = PointClassification.OPTIMAL)
            } else {
                pt
            }
        }

        val simplexSummary = if (isSimplex) {
            val stepCount = orderedCandidates.count { it.role == CandidatePointRole.SIMPLEX_STEP || it.stepOrder != null }
                .let { if (it > 0) it else orderedCandidates.size }
            val pivotOk = allSimplexPivotsProven && !hasInfeasibleSimplexStep && !hasObjectiveRegression
            SimplexValidationSummary(
                totalStepsChecked = stepCount,
                hasInfeasibleStep = hasInfeasibleSimplexStep,
                hasObjectiveRegression = hasObjectiveRegression,
                transitionPathProven = pivotOk,
                unverifiedReason = when {
                    hasInfeasibleSimplexStep -> "Simplex path contains at least one infeasible point."
                    hasObjectiveRegression -> "Simplex objective value moved away from optimum."
                    !vertexAnalysis.complete -> "Insufficient dimensionality/constraint structure to prove Simplex edge adjacency and pivots."
                    !pivotOk -> simplexUnverifiedReason ?: "Consecutive Simplex steps could not be proven as valid edge pivots."
                    else -> null
                },
                edgeAdjacencyVerified = allSimplexEdgesAdjacent && !hasInfeasibleSimplexStep,
            )
        } else null

        if (issues.isNotEmpty()) {
            return MathValidationResult(
                status = MathValidationStatus.INVALID,
                kind = kind,
                evaluatedPoints = finalCandidates,
                finalPointEvaluation = finalEval,
                optimalComputedObjective = exactOptimalZ ?: benchmarkBestZ,
                simplexSummary = simplexSummary,
                issues = issues,
                summaryMessage = issues.joinToString(" "),
            )
        }

        if (spec.requiresIntegerSolution) {
            val reason = "Unverified: integer linear programming optimality cannot be proven by continuous LP vertex enumeration."
            return MathValidationResult(
                status = MathValidationStatus.UNVERIFIED_INSUFFICIENT_DATA,
                kind = kind,
                evaluatedPoints = finalCandidates,
                finalPointEvaluation = finalEval,
                optimalComputedObjective = null,
                simplexSummary = simplexSummary,
                issues = listOf(reason),
                summaryMessage = reason,
            )
        }

        if (isSimplex && simplexSummary != null && !simplexSummary.transitionPathProven) {
            val reason = "Unverified Simplex transition: ${simplexSummary.unverifiedReason ?: "cannot prove valid Simplex pivot path"}"
            return MathValidationResult(
                status = MathValidationStatus.UNVERIFIED_INSUFFICIENT_DATA,
                kind = kind,
                evaluatedPoints = finalCandidates,
                finalPointEvaluation = finalEval,
                optimalComputedObjective = exactOptimalZ ?: benchmarkBestZ,
                simplexSummary = simplexSummary,
                issues = listOf(reason),
                summaryMessage = reason,
            )
        }

        return when {
            finalIsProvenOptimal -> MathValidationResult(
                status = MathValidationStatus.VERIFIED_OPTIMAL,
                kind = kind,
                evaluatedPoints = finalCandidates,
                finalPointEvaluation = finalEval,
                optimalComputedObjective = exactOptimalZ,
                simplexSummary = simplexSummary,
                summaryMessage = "Verified: constraints, feasibility, objective Z=${formatNum(exactOptimalZ!!)}, and optimality confirmed.",
            )
            finalEval != null && finalEval.isFeasible && !vertexAnalysis.complete -> {
                val reason = "Unverified optimality: reported point is feasible and objective matches, " +
                    "but global optimality across all corners cannot be proven for this size/form."
                MathValidationResult(
                    status = MathValidationStatus.UNVERIFIED_INSUFFICIENT_DATA,
                    kind = kind,
                    evaluatedPoints = finalCandidates,
                    finalPointEvaluation = finalEval,
                    optimalComputedObjective = benchmarkBestZ,
                    simplexSummary = simplexSummary,
                    issues = listOf(reason),
                    summaryMessage = reason,
                )
            }
            finalEval == null && finalCandidates.any { it.isFeasible } -> {
                val reason = "Unverified final answer: candidate points were feasible, but no final optimal point was specified."
                MathValidationResult(
                    status = MathValidationStatus.UNVERIFIED_INSUFFICIENT_DATA,
                    kind = kind,
                    evaluatedPoints = finalCandidates,
                    finalPointEvaluation = null,
                    optimalComputedObjective = exactOptimalZ ?: benchmarkBestZ,
                    simplexSummary = simplexSummary,
                    issues = listOf(reason),
                    summaryMessage = reason,
                )
            }
            else -> {
                val reason = "Unverified: insufficient data to prove optimal LP solution."
                MathValidationResult(
                    status = MathValidationStatus.UNVERIFIED_INSUFFICIENT_DATA,
                    kind = kind,
                    evaluatedPoints = finalCandidates,
                    finalPointEvaluation = finalEval,
                    optimalComputedObjective = exactOptimalZ ?: benchmarkBestZ,
                    simplexSummary = simplexSummary,
                    issues = listOf(reason),
                    summaryMessage = reason,
                )
            }
        }
    }

    internal fun evaluatePoint(
        point: CandidatePointInput,
        constraints: List<LinearConstraint>,
        nonNegVars: Set<String>,
        objective: LinearObjective?,
        isEdgeAdjacent: Boolean? = null,
        isOptimal: Boolean = false,
    ): EvaluatedPointResult {
        val normalizedCoords = point.coordinates.entries.associate { (k, v) -> normalizeVarName(k) to v }
        val nonNegViolations = mutableListOf<String>()
        for (vName in nonNegVars) {
            val value = normalizedCoords[vName] ?: 0.0
            if (value < -CONSTRAINT_EPS) {
                nonNegViolations.add("$vName = ${formatNum(value)} < 0")
            }
        }

        val constraintViolations = mutableListOf<ConstraintViolation>()
        for (c in constraints) {
            val lhs = c.coefficients.entries.sumOf { (varName, coeff) ->
                coeff * (normalizedCoords[normalizeVarName(varName)] ?: 0.0)
            }
            val tol = constraintTolerance(c.rhs)
            val satisfied = when (c.relation) {
                ConstraintRelation.LE -> lhs <= c.rhs + tol
                ConstraintRelation.GE -> lhs >= c.rhs - tol
                ConstraintRelation.EQ -> abs(lhs - c.rhs) <= tol
            }
            if (!satisfied) {
                constraintViolations.add(
                    ConstraintViolation(
                        constraintLabel = c.label,
                        expression = formatConstraint(c),
                        lhsValue = lhs,
                        rhsValue = c.rhs,
                        relation = c.relation,
                    )
                )
            }
        }

        val isFeasible = nonNegViolations.isEmpty() && constraintViolations.isEmpty()
        val computedZ = objective?.let { computeObjective(it, normalizedCoords) }
        val objMatches = if (computedZ != null && point.reportedObjective != null) {
            abs(computedZ - point.reportedObjective) <= objectiveTolerance(computedZ)
        } else {
            null
        }

        val classification = when {
            !isFeasible -> PointClassification.INFEASIBLE
            isOptimal -> PointClassification.OPTIMAL
            isEdgeAdjacent == true -> PointClassification.EDGE_ADJACENT
            else -> PointClassification.FEASIBLE
        }

        return EvaluatedPointResult(
            label = point.label,
            coordinates = normalizedCoords,
            classification = classification,
            isFeasible = isFeasible,
            isEdgeAdjacentToPrevious = isEdgeAdjacent,
            isOptimal = isFeasible && isOptimal,
            computedObjective = computedZ,
            reportedObjective = point.reportedObjective,
            objectiveMatches = objMatches,
            violatedConstraints = constraintViolations,
            violatedNonNegativity = nonNegViolations,
        )
    }

    internal fun computeObjective(
        objective: LinearObjective,
        coordinates: Map<String, Double>,
    ): Double {
        val normCoords = coordinates.entries.associate { (k, v) -> normalizeVarName(k) to v }
        val sum = objective.coefficients.entries.sumOf { (vName, coeff) ->
            coeff * (normCoords[normalizeVarName(vName)] ?: 0.0)
        }
        return objective.constant + sum
    }

    /**
     * Best-effort fallback extraction from legacy free-text questions (no `mathVerification` JSON).
     * Never invents missing constraints or points; if ambiguity exists, validation cleanly yields
     * [MathValidationStatus.UNVERIFIED_INSUFFICIENT_DATA].
     */
    internal fun extractSpecFromLegacyQuestion(question: SolvedQuestion): LinearProgrammingProblemSpec {
        val text = question.questionText
        val lower = text.lowercase()
        val kind = when {
            "simplex" in lower || "سمبلكس" in text -> LpProblemKind.SIMPLEX_METHOD
            "graphical" in lower -> LpProblemKind.GRAPHICAL_METHOD
            else -> LpProblemKind.LINEAR_PROGRAMMING
        }

        val objMatch = OBJECTIVE_TEXT_REGEX.find(text)
        val objective = if (objMatch != null) {
            val sense = ObjectiveSense.fromRaw(objMatch.groupValues[1])
            val coeffs = parseLinearTermsFromText(objMatch.groupValues[2])
            if (sense != null && coeffs.isNotEmpty()) {
                LinearObjective(sense = sense, coefficients = coeffs)
            } else null
        } else null

        val constraints = mutableListOf<LinearConstraint>()
        var idx = 1
        for (line in text.lines()) {
            val cleaned = line.trim()
            if (cleaned.isEmpty() || OBJECTIVE_TEXT_REGEX.containsMatchIn(cleaned)) continue
            val m = CONSTRAINT_TEXT_REGEX.find(cleaned) ?: continue
            val coeffs = parseLinearTermsFromText(m.groupValues[1])
            val rel = ConstraintRelation.fromRaw(m.groupValues[2])
            val rhs = m.groupValues[3].toDoubleOrNull()
            // Skip plain non-negativity declarations like x >= 0, y >= 0
            if (coeffs.size == 1 && rel == ConstraintRelation.GE && rhs != null && abs(rhs) <= CONSTRAINT_EPS) {
                continue
            }
            if (coeffs.isNotEmpty() && rel != null && rhs != null) {
                constraints.add(
                    LinearConstraint(
                        label = "C${idx++}",
                        coefficients = coeffs,
                        relation = rel,
                        rhs = rhs,
                    )
                )
            }
        }

        val assumesNonNegative = !UNRESTRICTED_KEYWORD_REGEX.containsMatchIn(text)
        val orderedVars = ((objective?.coefficients?.keys ?: emptySet()) + constraints.flatMap { it.coefficients.keys })
            .distinct()
            .sorted()

        val finalCoords = if (orderedVars.size == 2) {
            val pairMatch = COORD_PAIR_REGEX.find(question.finalAnswer)
            if (pairMatch != null) {
                val v0 = parseNumberOrFraction(pairMatch.groupValues[1])
                val v1 = parseNumberOrFraction(pairMatch.groupValues[2])
                if (v0 != null && v1 != null) {
                    mapOf(orderedVars[0] to v0, orderedVars[1] to v1)
                } else null
            } else {
                val assigned = linkedMapOf<String, Double>()
                for (m in VAR_ASSIGNMENT_REGEX.findAll(question.finalAnswer)) {
                    val vName = normalizeVarName(m.groupValues[1])
                    val vVal = parseNumberOrFraction(m.groupValues[2])
                    if (vName in orderedVars && vVal != null) {
                        assigned[vName] = vVal
                    }
                }
                if (orderedVars.all { it in assigned }) assigned else null
            }
        } else null

        val finalPoint = finalCoords?.let {
            CandidatePointInput(
                label = "Final Answer",
                coordinates = it,
                role = CandidatePointRole.OPTIMAL,
                claimedFeasible = true,
            )
        }

        return LinearProgrammingProblemSpec(
            kind = kind,
            objective = objective,
            constraints = constraints,
            nonNegativeVariables = if (assumesNonNegative) orderedVars.toSet() else emptySet(),
            assumeNonNegative = assumesNonNegative,
            candidatePoints = emptyList(),
            reportedFinalPoint = finalPoint,
            requiresIntegerSolution = INTEGER_LP_KEYWORD_REGEX.containsMatchIn(text),
        )
    }

    private data class Inequality(
        val label: String,
        val rawRow: DoubleArray, // coefficients aligned to `variables`
        val unitRow: DoubleArray,
        val relation: ConstraintRelation,
        val rhs: Double,
        val unitRhs: Double,
        val isZeroRow: Boolean,
    )

    private data class VertexAnalysis(
        val complete: Boolean,
        val feasibleVertices: List<Map<String, Double>>,
        val isUnbounded: Boolean,
    )

    private data class SimplexTransitionCheck(
        val isEdgeAdjacent: Boolean?,
        val pivotProven: Boolean,
        val objectiveRegressed: Boolean,
        val basisContradiction: String? = null,
        val unverifiedReason: String? = null,
    )

    private fun analyzeFeasibleVertices(
        variables: List<String>,
        inequalities: List<Inequality>,
        objective: LinearObjective,
    ): VertexAnalysis {
        val n = variables.size
        if (n !in 1..MAX_VERTEX_ENUM_VARS) {
            return VertexAnalysis(complete = false, feasibleVertices = emptyList(), isUnbounded = false)
        }

        // Handle degenerate zero-coefficient constraints upfront (e.g. 0 <= -1 or 0 <= 5)
        for (ineq in inequalities) {
            if (ineq.isZeroRow) {
                val tol = constraintTolerance(ineq.rhs)
                val ok = when (ineq.relation) {
                    ConstraintRelation.LE -> 0.0 <= ineq.rhs + tol
                    ConstraintRelation.GE -> 0.0 >= ineq.rhs - tol
                    ConstraintRelation.EQ -> abs(ineq.rhs) <= tol
                }
                if (!ok) {
                    return VertexAnalysis(complete = true, feasibleVertices = emptyList(), isUnbounded = false)
                }
            }
        }

        val activeInequalities = inequalities.filterNot { it.isZeroRow }
        if (activeInequalities.size < n || activeInequalities.size > MAX_VERTEX_ENUM_INEQUALITIES) {
            return VertexAnalysis(complete = false, feasibleVertices = emptyList(), isUnbounded = false)
        }

        // If constraint rows span less than dimension n (e.g., all constraints are parallel),
        // extreme vertices do not exist; vertex enumeration cannot claim emptiness or optimality.
        if (matrixRank(activeInequalities.map { it.unitRow }) < n) {
            return VertexAnalysis(complete = false, feasibleVertices = emptyList(), isUnbounded = false)
        }

        val vertices = mutableListOf<Map<String, Double>>()
        val combinations = indexCombinations(activeInequalities.size, n)

        for (combo in combinations) {
            val matrix = Array(n) { r -> activeInequalities[combo[r]].unitRow.copyOf() }
            val rhsVec = DoubleArray(n) { r -> activeInequalities[combo[r]].unitRhs }
            val sol = solveLinearSystem(matrix, rhsVec) ?: continue
            val pointMap = variables.indices.associate { idx -> variables[idx] to sol[idx] }
            if (satisfiesAllInequalities(sol, inequalities)) {
                val alreadyExists = vertices.any { existing ->
                    variables.all { v -> abs((existing[v] ?: 0.0) - (pointMap[v] ?: 0.0)) <= 1e-5 }
                }
                if (!alreadyExists) {
                    vertices.add(pointMap)
                }
            }
        }

        val unbounded = if (vertices.isNotEmpty()) {
            checkRayUnbounded(variables, activeInequalities, objective)
        } else {
            false
        }
        return VertexAnalysis(
            complete = true,
            feasibleVertices = vertices,
            isUnbounded = unbounded,
        )
    }

    private fun checkRayUnbounded(
        variables: List<String>,
        inequalities: List<Inequality>,
        objective: LinearObjective,
    ): Boolean {
        val active = inequalities.filterNot { it.isZeroRow }
        val n = variables.size
        val cVec = DoubleArray(n) { idx ->
            objective.coefficients[variables[idx]] ?: objective.coefficients.entries.firstOrNull {
                normalizeVarName(it.key) == variables[idx]
            }?.value ?: 0.0
        }

        val candidateRays = mutableListOf<DoubleArray>()
        for (i in 0 until n) {
            candidateRays.add(DoubleArray(n) { j -> if (i == j) 1.0 else 0.0 })
            candidateRays.add(DoubleArray(n) { j -> if (i == j) -1.0 else 0.0 })
        }
        candidateRays.add(cVec)
        candidateRays.add(DoubleArray(n) { i -> -cVec[i] })

        if (n >= 2 && active.size >= n - 1 && active.size <= MAX_VERTEX_ENUM_INEQUALITIES) {
            val subCombos = indexCombinations(active.size, n - 1)
            for (combo in subCombos) {
                for (freeCol in 0 until n) {
                    val subMat = Array(n - 1) { r ->
                        var cOut = 0
                        DoubleArray(n - 1).also { rowOut ->
                            for (c in 0 until n) {
                                if (c != freeCol) {
                                    rowOut[cOut++] = active[combo[r]].unitRow[c]
                                }
                            }
                        }
                    }
                    val subRhs = DoubleArray(n - 1) { r -> -active[combo[r]].unitRow[freeCol] }
                    val solved = solveLinearSystem(subMat, subRhs) ?: continue
                    val fullRay = DoubleArray(n)
                    var cIn = 0
                    for (c in 0 until n) {
                        fullRay[c] = if (c == freeCol) 1.0 else solved[cIn++]
                    }
                    candidateRays.add(fullRay)
                    candidateRays.add(DoubleArray(n) { idx -> -fullRay[idx] })
                }
            }
        }

        val cNorm = vectorNorm(cVec).coerceAtLeast(1.0)
        for (rawRay in candidateRays) {
            val rayNorm = vectorNorm(rawRay)
            if (rayNorm < PIVOT_EPS) continue
            val d = DoubleArray(n) { idx -> rawRay[idx] / rayNorm }
            val objDelta = dot(cVec, d) / cNorm
            val strictlyImproves = when (objective.sense) {
                ObjectiveSense.MAXIMIZE -> objDelta > PIVOT_EPS
                ObjectiveSense.MINIMIZE -> objDelta < -PIVOT_EPS
            }
            if (!strictlyImproves) continue
            val inRecessionCone = active.all { ineq ->
                val ad = dot(ineq.unitRow, d)
                when (ineq.relation) {
                    ConstraintRelation.LE -> ad <= CONSTRAINT_EPS
                    ConstraintRelation.GE -> ad >= -CONSTRAINT_EPS
                    ConstraintRelation.EQ -> abs(ad) <= CONSTRAINT_EPS
                }
            }
            if (inRecessionCone) {
                return true
            }
        }
        return false
    }

    private fun evaluateSimplexTransition(
        prev: CandidatePointInput,
        curr: CandidatePointInput,
        variables: List<String>,
        inequalities: List<Inequality>,
        feasibleVertices: List<Map<String, Double>>,
        vertexAnalysisComplete: Boolean,
        objective: LinearObjective,
    ): SimplexTransitionCheck {
        val prevZ = computeObjective(objective, prev.coordinates)
        val currZ = computeObjective(objective, curr.coordinates)
        val objTol = objectiveTolerance(max(abs(prevZ), abs(currZ)))
        val regressed = when (objective.sense) {
            ObjectiveSense.MAXIMIZE -> currZ < prevZ - objTol
            ObjectiveSense.MINIMIZE -> currZ > prevZ + objTol
        }
        val strictlyImproved = when (objective.sense) {
            ObjectiveSense.MAXIMIZE -> currZ > prevZ + objTol
            ObjectiveSense.MINIMIZE -> currZ < prevZ - objTol
        }

        var basisSwapValid: Boolean? = null
        var basisContradiction: String? = null
        if (prev.basisVariables.isNotEmpty() && curr.basisVariables.isNotEmpty()) {
            val prevNorm = prev.basisVariables.map(::normalizeVarName).toSet()
            val currNorm = curr.basisVariables.map(::normalizeVarName).toSet()
            val leaving = prevNorm - currNorm
            val entering = currNorm - prevNorm
            if (leaving.size == 1 && entering.size == 1 && prevNorm.size == currNorm.size) {
                basisSwapValid = true
            } else {
                basisSwapValid = false
                basisContradiction =
                    "Simplex basis contradiction between ${prev.label} and ${curr.label}: " +
                        "pivot must exchange exactly 1 entering and 1 leaving variable."
            }
        }

        if (!vertexAnalysisComplete) {
            return SimplexTransitionCheck(
                isEdgeAdjacent = null,
                pivotProven = false,
                objectiveRegressed = regressed,
                basisContradiction = basisContradiction,
                unverifiedReason = "Insufficient dimensionality/constraint structure to prove Simplex vertex adjacency and pivots.",
            )
        }

        val n = variables.size
        val vecA = variables.map { prev.coordinates[it] ?: 0.0 }.toDoubleArray()
        val vecB = variables.map { curr.coordinates[it] ?: 0.0 }.toDoubleArray()
        val samePoint = (0 until n).all { abs(vecA[it] - vecB[it]) <= 1e-5 }
        val activeInequalities = inequalities.filterNot { it.isZeroRow }

        // Degenerate zero-displacement pivot: geometric coordinates alone cannot prove validity without basis swap.
        if (samePoint) {
            val provenByBasis = basisSwapValid == true &&
                satisfiesAllInequalities(vecA, inequalities) &&
                isExtremeVertex(vecA, activeInequalities, n)
            return SimplexTransitionCheck(
                isEdgeAdjacent = false,
                pivotProven = provenByBasis,
                objectiveRegressed = regressed,
                basisContradiction = basisContradiction,
                unverifiedReason = if (provenByBasis) null else {
                    "Zero-step Simplex move at ${curr.label} cannot be proven without verified single-variable basis exchange."
                },
            )
        }

        val edgeAdjacent = areEdgeAdjacentVertices(
            a = prev.coordinates,
            b = curr.coordinates,
            variables = variables,
            inequalities = inequalities,
            feasibleVertices = feasibleVertices,
        )
        if (!edgeAdjacent) {
            return SimplexTransitionCheck(
                isEdgeAdjacent = false,
                pivotProven = false,
                objectiveRegressed = regressed,
                basisContradiction = basisContradiction,
                unverifiedReason = "Steps ${prev.label} -> ${curr.label} are not edge-adjacent extreme feasible vertices.",
            )
        }

        // Geometric edge adjacency alone is NOT sufficient if:
        // (1) objective did not strictly improve (flat move) without explicit valid basis exchange, OR
        // (2) departing from a degenerate vertex (multiple bases share same corner) without explicit basis verification.
        val tightAtA = activeInequalities.filter { isTightAtPoint(it, vecA) }
        val tightAtB = activeInequalities.filter { isTightAtPoint(it, vecB) }
        val departingDegenerate = tightAtA.size > n
        val hasEnteringLeavingChange = tightAtA.any { !isTightAtPoint(it, vecB) } &&
            tightAtB.any { !isTightAtPoint(it, vecA) }

        if (!hasEnteringLeavingChange) {
            return SimplexTransitionCheck(
                isEdgeAdjacent = true,
                pivotProven = false,
                objectiveRegressed = regressed,
                basisContradiction = basisContradiction,
                unverifiedReason = "Steps ${prev.label} -> ${curr.label} lack distinct leaving/entering active constraints.",
            )
        }

        if (departingDegenerate && basisSwapValid != true) {
            return SimplexTransitionCheck(
                isEdgeAdjacent = true,
                pivotProven = false,
                objectiveRegressed = regressed,
                basisContradiction = basisContradiction,
                unverifiedReason = "Departing degenerate vertex ${prev.label} requires explicit basis verification; geometric adjacency alone is insufficient.",
            )
        }

        if (!strictlyImproved && !regressed && basisSwapValid != true) {
            return SimplexTransitionCheck(
                isEdgeAdjacent = true,
                pivotProven = false,
                objectiveRegressed = false,
                basisContradiction = basisContradiction,
                unverifiedReason = "Zero objective change between ${prev.label} and ${curr.label} cannot be proven as a valid pivot from geometric adjacency alone.",
            )
        }

        val pivotOk = !regressed && basisSwapValid != false
        return SimplexTransitionCheck(
            isEdgeAdjacent = true,
            pivotProven = pivotOk,
            objectiveRegressed = regressed,
            basisContradiction = basisContradiction,
            unverifiedReason = if (pivotOk) null else basisContradiction ?: "Simplex pivot conditions could not be proven.",
        )
    }

    private fun isExtremeVertex(
        point: DoubleArray,
        activeInequalities: List<Inequality>,
        n: Int,
    ): Boolean {
        val tightRows = activeInequalities.filter { isTightAtPoint(it, point) }.map { it.unitRow }
        return matrixRank(tightRows) >= n
    }

    private fun isTightAtPoint(ineq: Inequality, point: DoubleArray): Boolean {
        if (ineq.isZeroRow) return false
        val lhs = dot(ineq.unitRow, point)
        return abs(lhs - ineq.unitRhs) <= 1e-5 * max(1.0, abs(ineq.unitRhs))
    }

    private fun areEdgeAdjacentVertices(
        a: Map<String, Double>,
        b: Map<String, Double>,
        variables: List<String>,
        inequalities: List<Inequality>,
        feasibleVertices: List<Map<String, Double>>,
    ): Boolean {
        val n = variables.size
        if (n <= 0) return false
        val normA = variables.map { a[it] ?: 0.0 }.toDoubleArray()
        val normB = variables.map { b[it] ?: 0.0 }.toDoubleArray()
        val diff = DoubleArray(n) { i -> normB[i] - normA[i] }
        val distSq = dot(diff, diff)
        if (distSq <= 1e-10) return false

        if (!satisfiesAllInequalities(normA, inequalities) || !satisfiesAllInequalities(normB, inequalities)) {
            return false
        }

        val active = inequalities.filterNot { it.isZeroRow }
        // Both endpoints MUST individually be extreme feasible vertices (rank n tight constraints)
        if (!isExtremeVertex(normA, active, n) || !isExtremeVertex(normB, active, n)) {
            return false
        }

        // Midpoint of any edge on a convex polytope stays feasible
        val midpoint = DoubleArray(n) { i -> 0.5 * (normA[i] + normB[i]) }
        if (!satisfiesAllInequalities(midpoint, inequalities)) return false

        // Verify no third feasible vertex lies strictly between A and B on the open segment
        for (vMap in feasibleVertices) {
            val v = variables.map { vMap[it] ?: 0.0 }.toDoubleArray()
            val vMinusA = DoubleArray(n) { i -> v[i] - normA[i] }
            val t = dot(vMinusA, diff) / distSq
            if (t <= 1e-4 || t >= 1.0 - 1e-4) continue
            val projDistSq = (0 until n).sumOf { i ->
                val residual = vMinusA[i] - t * diff[i]
                residual * residual
            }
            if (projDistSq <= 1e-8 * max(1.0, distSq)) {
                return false
            }
        }

        if (n == 1) return true

        val sharedTightRows = active.filter { ineq ->
            isTightAtPoint(ineq, normA) && isTightAtPoint(ineq, normB)
        }
        return matrixRank(sharedTightRows.map { it.unitRow }) == n - 1
    }

    private fun buildNormalizedInequalities(
        variables: List<String>,
        constraints: List<LinearConstraint>,
        nonNegVars: Set<String>,
    ): List<Inequality> {
        val rawList = buildList {
            constraints.forEach { c ->
                val row = DoubleArray(variables.size) { idx ->
                    c.coefficients[variables[idx]] ?: c.coefficients.entries.firstOrNull {
                        normalizeVarName(it.key) == variables[idx]
                    }?.value ?: 0.0
                }
                val norm = vectorNorm(row)
                val isZero = norm < PIVOT_EPS
                val unitRow = if (isZero) row else DoubleArray(row.size) { i -> row[i] / norm }
                val unitRhs = if (isZero) c.rhs else c.rhs / norm
                add(Inequality(c.label, row, unitRow, c.relation, c.rhs, unitRhs, isZero))
            }
            nonNegVars.forEach { v ->
                val vIdx = variables.indexOf(normalizeVarName(v))
                if (vIdx >= 0) {
                    val row = DoubleArray(variables.size) { idx -> if (idx == vIdx) 1.0 else 0.0 }
                    add(Inequality("$v >= 0", row, row.copyOf(), ConstraintRelation.GE, 0.0, 0.0, false))
                }
            }
        }

        // Deduplicate identical or positively-scaled parallel inequalities (keeping distinct directions/RHS)
        val deduped = mutableListOf<Inequality>()
        for (ineq in rawList) {
            if (ineq.isZeroRow) {
                deduped.add(ineq)
                continue
            }
            val duplicate = deduped.any { existing ->
                !existing.isZeroRow &&
                    existing.relation == ineq.relation &&
                    abs(existing.unitRhs - ineq.unitRhs) <= 1e-8 &&
                    existing.unitRow.indices.all { i -> abs(existing.unitRow[i] - ineq.unitRow[i]) <= 1e-8 }
            }
            if (!duplicate) {
                deduped.add(ineq)
            }
        }
        return deduped
    }

    private fun satisfiesAllInequalities(point: DoubleArray, inequalities: List<Inequality>): Boolean {
        return inequalities.all { ineq ->
            val lhs = dot(ineq.rawRow, point)
            val tol = constraintTolerance(ineq.rhs)
            when (ineq.relation) {
                ConstraintRelation.LE -> lhs <= ineq.rhs + tol
                ConstraintRelation.GE -> lhs >= ineq.rhs - tol
                ConstraintRelation.EQ -> abs(lhs - ineq.rhs) <= tol
            }
        }
    }

    private fun solveLinearSystem(a: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
        val n = b.size
        for (col in 0 until n) {
            var pivotRow = col
            var maxVal = abs(a[col][col])
            for (r in col + 1 until n) {
                val candidate = abs(a[r][col])
                if (candidate > maxVal) {
                    maxVal = candidate
                    pivotRow = r
                }
            }
            if (maxVal < PIVOT_EPS) return null

            if (pivotRow != col) {
                val tmpRow = a[col]
                a[col] = a[pivotRow]
                a[pivotRow] = tmpRow
                val tmpB = b[col]
                b[col] = b[pivotRow]
                b[pivotRow] = tmpB
            }

            val pivot = a[col][col]
            for (r in col + 1 until n) {
                val factor = a[r][col] / pivot
                if (factor == 0.0) continue
                for (c in col until n) {
                    a[r][c] -= factor * a[col][c]
                }
                b[r] -= factor * b[col]
            }
        }

        val x = DoubleArray(n)
        for (r in n - 1 downTo 0) {
            var sum = b[r]
            for (c in r + 1 until n) {
                sum -= a[r][c] * x[c]
            }
            x[r] = sum / a[r][r]
            if (!x[r].isFinite()) return null
        }
        return x
    }

    private fun matrixRank(rows: List<DoubleArray>): Int {
        if (rows.isEmpty()) return 0
        val cols = rows.first().size
        val work = rows.map { it.copyOf() }.toMutableList()
        var rank = 0
        for (c in 0 until cols) {
            val pivotIdx = (rank until work.size).maxByOrNull { abs(work[it][c]) } ?: break
            if (abs(work[pivotIdx][c]) < PIVOT_EPS) continue
            val tmp = work[rank]
            work[rank] = work[pivotIdx]
            work[pivotIdx] = tmp

            val pivot = work[rank][c]
            for (r in rank + 1 until work.size) {
                val factor = work[r][c] / pivot
                for (j in c until cols) {
                    work[r][j] -= factor * work[rank][j]
                }
            }
            rank++
        }
        return rank
    }

    private fun indexCombinations(m: Int, k: Int): List<IntArray> {
        val result = mutableListOf<IntArray>()
        val current = IntArray(k)
        fun backtrack(start: Int, depth: Int) {
            if (depth == k) {
                result.add(current.copyOf())
                return
            }
            val limit = m - (k - depth)
            for (i in start..limit) {
                current[depth] = i
                backtrack(i + 1, depth + 1)
            }
        }
        if (m >= k && k > 0) backtrack(0, 0)
        return result
    }

    private fun dot(a: DoubleArray, b: DoubleArray): Double {
        var sum = 0.0
        for (i in a.indices) sum += a[i] * b[i]
        return sum
    }

    private fun vectorNorm(v: DoubleArray): Double = kotlin.math.sqrt(dot(v, v))

    private fun constraintTolerance(rhs: Double): Double = CONSTRAINT_EPS * max(1.0, abs(rhs))

    private fun objectiveTolerance(reference: Double): Double = OBJECTIVE_EPS * max(1.0, abs(reference))

    private fun collectAllVariables(spec: LinearProgrammingProblemSpec): List<String> {
        val vars = linkedSetOf<String>()
        spec.objective?.coefficients?.keys?.forEach { vars.add(normalizeVarName(it)) }
        spec.constraints.forEach { c -> c.coefficients.keys.forEach { vars.add(normalizeVarName(it)) } }
        spec.nonNegativeVariables.forEach { vars.add(normalizeVarName(it)) }
        spec.candidatePoints.forEach { p -> p.coordinates.keys.forEach { vars.add(normalizeVarName(it)) } }
        spec.reportedFinalPoint?.coordinates?.keys?.forEach { vars.add(normalizeVarName(it)) }
        return vars.filter { it.isNotEmpty() }.sorted()
    }

    private fun parseVariableValueArray(
        arr: JSONArray?,
        varKey: String,
        valKey: String,
    ): Map<String, Double> {
        if (arr == null) return emptyMap()
        val result = linkedMapOf<String, Double>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val vName = normalizeVarName(item.optString(varKey))
            val value = readFiniteDouble(item, valKey)
            if (vName.isNotEmpty() && value != null) {
                result[vName] = (result[vName] ?: 0.0) + value
            }
        }
        return result
    }

    private fun parseCandidatePoint(
        obj: JSONObject,
        defaultLabel: String,
        defaultRole: CandidatePointRole = CandidatePointRole.CANDIDATE,
    ): CandidatePointInput? {
        val coords = parseVariableValueArray(obj.optJSONArray("coordinates"), "variable", "value")
        if (coords.isEmpty()) return null
        val label = obj.optString("label").trim().ifBlank { defaultLabel }
        val role = if (obj.has("role")) CandidatePointRole.fromRaw(obj.optString("role")) else defaultRole
        val stepOrder = if (obj.has("stepOrder") && !obj.isNull("stepOrder")) obj.optInt("stepOrder") else null
        val reportedObj = readFiniteDouble(obj, "reportedObjective")
        val claimedFeasible = obj.optBoolean("claimedFeasible", role != CandidatePointRole.INFEASIBLE)
        val basisArr = obj.optJSONArray("basisVariables")
        val basisVars = buildSet {
            if (basisArr != null) {
                for (i in 0 until basisArr.length()) {
                    val v = normalizeVarName(basisArr.optString(i))
                    if (v.isNotEmpty()) add(v)
                }
            }
        }
        return CandidatePointInput(
            label = label,
            coordinates = coords,
            role = role,
            stepOrder = stepOrder,
            reportedObjective = reportedObj,
            claimedFeasible = claimedFeasible,
            basisVariables = basisVars,
        )
    }

    private fun parseLinearTermsFromText(expr: String): Map<String, Double> {
        val result = linkedMapOf<String, Double>()
        for (match in TERM_TEXT_REGEX.findAll(expr)) {
            val sign = if (match.groupValues[1] == "-") -1.0 else 1.0
            val magRaw = match.groupValues[2]
            val mag = if (magRaw.isEmpty()) 1.0 else parseNumberOrFraction(magRaw) ?: continue
            val vName = normalizeVarName(match.groupValues[3])
            if (vName.isNotEmpty()) {
                result[vName] = (result[vName] ?: 0.0) + sign * mag
            }
        }
        return result
    }

    private fun formatPointViolationSummary(eval: EvaluatedPointResult): String {
        val coordsStr = eval.coordinates.entries.joinToString(", ") { "${it.key}=${formatNum(it.value)}" }
        val parts = mutableListOf<String>()
        if (eval.violatedNonNegativity.isNotEmpty()) {
            parts.add("non-negativity [${eval.violatedNonNegativity.joinToString(", ")}]")
        }
        if (eval.violatedConstraints.isNotEmpty()) {
            val cStr = eval.violatedConstraints.joinToString("; ") {
                "${it.constraintLabel}: ${formatNum(it.lhsValue)} violates ${it.relation.symbol} ${formatNum(it.rhsValue)}"
            }
            parts.add("constraints [$cStr]")
        }
        return "Point ${eval.label} ($coordsStr) is infeasible: violates ${parts.joinToString(" and ")}."
    }

    private fun formatConstraint(c: LinearConstraint): String {
        val lhs = c.coefficients.entries.joinToString(" + ") { "${formatNum(it.value)}${it.key}" }
        return "$lhs ${c.relation.symbol} ${formatNum(c.rhs)}"
    }

    private fun normalizeVarName(raw: String): String =
        raw.trim().lowercase().replace("_", "")

    private fun parseNumberOrFraction(raw: String): Double? {
        val cleaned = raw.trim()
        if (cleaned.isEmpty()) return null
        if ('/' in cleaned) {
            val parts = cleaned.split('/')
            if (parts.size != 2) return null
            val num = parts[0].trim().toDoubleOrNull() ?: return null
            val den = parts[1].trim().toDoubleOrNull() ?: return null
            if (!num.isFinite() || !den.isFinite() || abs(den) < PIVOT_EPS) return null
            return (num / den).takeIf { it.isFinite() }
        }
        return cleaned.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    private fun readFiniteDouble(obj: JSONObject, key: String): Double? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val raw: Any? = obj.opt(key)
        val parsed = when (raw) {
            is Number -> raw.toDouble()
            is String -> parseNumberOrFraction(raw)
            else -> null
        }
        return parsed?.takeIf { it.isFinite() }
    }

    private fun formatNum(value: Double): String {
        val rounded = kotlin.math.round(value * 10_000.0) / 10_000.0
        return if (rounded == rounded.toLong().toDouble()) {
            rounded.toLong().toString()
        } else {
            rounded.toString()
        }
    }
}
