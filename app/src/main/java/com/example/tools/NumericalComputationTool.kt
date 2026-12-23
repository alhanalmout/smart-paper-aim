package com.example.tools

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * General-purpose deterministic numerical tool (Phase 5 Required Tool).
 * Supports expression evaluation, bounded matrix algebra, linear system solving (Ax = b) with
 * residual verification, and descriptive statistics without arbitrary code execution.
 */
class NumericalComputationTool : RegisteredTool {

    override val descriptor = ToolDescriptor(
        id = ToolIds.NUMERICAL_COMPUTATION,
        name = "Deterministic Numerical Computation Engine",
        description = "Evaluates mathematical expressions safely, performs bounded matrix operations, solves linear systems Ax = b, and computes descriptive statistics.",
        category = ToolCategory.NUMERICAL,
        version = "1.0.0",
        availability = ToolAvailability.AVAILABLE,
        inputSchema = ToolSchema(
            fields = listOf(
                ToolFieldSpec(
                    name = "operation",
                    type = ToolFieldType.STRING,
                    required = true,
                    allowedEnumValues = setOf(
                        OP_EVALUATE_EXPRESSION,
                        OP_MATRIX_OPERATION,
                        OP_SOLVE_LINEAR_SYSTEM,
                        OP_DESCRIPTIVE_STATS,
                    ),
                ),
                ToolFieldSpec(
                    name = "expression",
                    type = ToolFieldType.STRING,
                    required = false,
                    maxLength = SafeExpressionEvaluator.DEFAULT_MAX_LENGTH,
                ),
                ToolFieldSpec(
                    name = "precision",
                    type = ToolFieldType.INTEGER,
                    required = false,
                    minNumber = 0.0,
                    maxNumber = 12.0,
                ),
                ToolFieldSpec(
                    name = "matrix_op",
                    type = ToolFieldType.STRING,
                    required = false,
                    allowedEnumValues = setOf("add", "subtract", "multiply", "transpose", "determinant", "inverse", "trace"),
                ),
                ToolFieldSpec(
                    name = "matrix_a",
                    type = ToolFieldType.MATRIX,
                    required = false,
                    maxItems = MAX_MATRIX_CELLS,
                ),
                ToolFieldSpec(
                    name = "matrix_b",
                    type = ToolFieldType.MATRIX,
                    required = false,
                    maxItems = MAX_MATRIX_CELLS,
                ),
                ToolFieldSpec(
                    name = "vector_b",
                    type = ToolFieldType.NUMBER_LIST,
                    required = false,
                    maxItems = MAX_MATRIX_DIM,
                ),
                ToolFieldSpec(
                    name = "numbers",
                    type = ToolFieldType.NUMBER_LIST,
                    required = false,
                    maxItems = 5_000,
                ),
            ),
            allowAdditionalFields = false,
        ),
        outputContract = ToolSchema(
            fields = listOf(
                ToolFieldSpec(name = "operation", type = ToolFieldType.STRING, required = true),
                ToolFieldSpec(name = "formatted_result", type = ToolFieldType.STRING, required = true),
                ToolFieldSpec(name = "numeric_result", type = ToolFieldType.NUMBER, required = false),
                ToolFieldSpec(name = "vector_result", type = ToolFieldType.NUMBER_LIST, required = false),
                ToolFieldSpec(name = "matrix_result", type = ToolFieldType.MATRIX, required = false),
                ToolFieldSpec(name = "residual_norm", type = ToolFieldType.NUMBER, required = false),
                ToolFieldSpec(name = "details", type = ToolFieldType.OBJECT, required = false),
            ),
            allowAdditionalFields = false,
        ),
        requirements = ToolExecutionRequirements(
            timeoutMs = 3_000L,
            maxRetries = 0,
            isRetrySafe = true,
            requiredPermissions = setOf(ToolPermission.PURE_COMPUTATION),
            resourceLimits = ToolResourceLimits(
                maxInputBytes = 64 * 1024,
                maxOutputBytes = 128 * 1024,
                maxItemsOrCells = 5_000,
                maxNestingDepth = SafeExpressionEvaluator.DEFAULT_MAX_DEPTH,
            ),
        ),
    )

    override fun execute(
        request: ToolInvocationRequest,
        context: ToolExecutionContext,
    ): ToolExecutionResult {
        val op = (request.inputs["operation"] as? ToolTypedValue.StringVal)?.value
            ?: return errorResult(request, ToolExecutionStatus.INVALID_INPUT, "MISSING_OPERATION", "Operation is required.")

        return when (op) {
            OP_EVALUATE_EXPRESSION -> handleEvaluateExpression(request)
            OP_MATRIX_OPERATION -> handleMatrixOperation(request)
            OP_SOLVE_LINEAR_SYSTEM -> handleSolveLinearSystem(request)
            OP_DESCRIPTIVE_STATS -> handleDescriptiveStats(request)
            else -> errorResult(request, ToolExecutionStatus.INVALID_INPUT, "UNSUPPORTED_OPERATION", "Unsupported operation '$op'.")
        }
    }

    private fun handleEvaluateExpression(request: ToolInvocationRequest): ToolExecutionResult {
        val expr = (request.inputs["expression"] as? ToolTypedValue.StringVal)?.value
            ?: return errorResult(request, ToolExecutionStatus.INVALID_INPUT, "MISSING_EXPRESSION", "Field 'expression' is required.")
        val precision = (request.inputs["precision"] as? ToolTypedValue.IntVal)?.value ?: 10

        return when (val outcome = SafeExpressionEvaluator.evaluate(expr, precision = precision)) {
            is ExpressionEvalOutcome.Success -> successResult(
                request = request,
                outputs = mapOf(
                    "operation" to ToolTypedValue.StringVal(OP_EVALUATE_EXPRESSION),
                    "formatted_result" to ToolTypedValue.StringVal(outcome.formatted),
                    "numeric_result" to ToolTypedValue.NumberVal(outcome.numericValue),
                ),
                summary = "Evaluated expression to ${outcome.formatted}.",
            )
            is ExpressionEvalOutcome.ResourceLimitError -> errorResult(
                request, ToolExecutionStatus.RESOURCE_LIMIT_EXCEEDED, outcome.code, outcome.message,
            )
            is ExpressionEvalOutcome.MathOrSyntaxError -> errorResult(
                request, ToolExecutionStatus.INVALID_INPUT, outcome.code, outcome.message,
            )
        }
    }

    private fun handleMatrixOperation(request: ToolInvocationRequest): ToolExecutionResult {
        val matOp = (request.inputs["matrix_op"] as? ToolTypedValue.StringVal)?.value
            ?: return errorResult(request, ToolExecutionStatus.INVALID_INPUT, "MISSING_MATRIX_OP", "Field 'matrix_op' is required.")
        val a = (request.inputs["matrix_a"] as? ToolTypedValue.MatrixVal)?.rows
            ?: return errorResult(request, ToolExecutionStatus.INVALID_INPUT, "MISSING_MATRIX_A", "Field 'matrix_a' is required.")
        val b = (request.inputs["matrix_b"] as? ToolTypedValue.MatrixVal)?.rows

        if (a.size > MAX_MATRIX_DIM || a.first().size > MAX_MATRIX_DIM) {
            return errorResult(
                request, ToolExecutionStatus.RESOURCE_LIMIT_EXCEEDED, "MATRIX_DIMENSION_EXCEEDED",
                "Matrix A dimensions ${a.size}x${a.first().size} exceed $MAX_MATRIX_DIM x $MAX_MATRIX_DIM bound.",
            )
        }
        if (b != null && (b.size > MAX_MATRIX_DIM || b.first().size > MAX_MATRIX_DIM)) {
            return errorResult(
                request, ToolExecutionStatus.RESOURCE_LIMIT_EXCEEDED, "MATRIX_DIMENSION_EXCEEDED",
                "Matrix B dimensions ${b.size}x${b.first().size} exceed $MAX_MATRIX_DIM x $MAX_MATRIX_DIM bound.",
            )
        }

        return when (matOp) {
            "transpose" -> {
                val res = transpose(a)
                matrixSuccess(request, res, "Transposed ${a.size}x${a.first().size} matrix.")
            }
            "trace" -> {
                if (a.size != a.first().size) {
                    return errorResult(request, ToolExecutionStatus.INVALID_INPUT, "NON_SQUARE_MATRIX", "Trace requires a square matrix.")
                }
                val tr = (0 until a.size).sumOf { idx -> a[idx][idx] }
                scalarMatrixSuccess(request, tr, "Computed trace = ${formatNum(tr)}.")
            }
            "determinant" -> {
                if (a.size != a.first().size) {
                    return errorResult(request, ToolExecutionStatus.INVALID_INPUT, "NON_SQUARE_MATRIX", "Determinant requires a square matrix.")
                }
                val det = determinant(a)
                scalarMatrixSuccess(request, det, "Computed determinant = ${formatNum(det)}.")
            }
            "inverse" -> {
                if (a.size != a.first().size) {
                    return errorResult(request, ToolExecutionStatus.INVALID_INPUT, "NON_SQUARE_MATRIX", "Inverse requires a square matrix.")
                }
                val inv = invertMatrix(a)
                    ?: return errorResult(request, ToolExecutionStatus.EXECUTION_ERROR, "SINGULAR_MATRIX", "Matrix is singular and not invertible.")
                matrixSuccess(request, inv, "Computed ${a.size}x${a.size} matrix inverse.")
            }
            "add", "subtract" -> {
                if (b == null) {
                    return errorResult(request, ToolExecutionStatus.INVALID_INPUT, "MISSING_MATRIX_B", "Field 'matrix_b' is required for $matOp.")
                }
                if (a.size != b.size || a.first().size != b.first().size) {
                    return errorResult(
                        request, ToolExecutionStatus.INVALID_INPUT, "DIMENSION_MISMATCH",
                        "Matrix dimensions ${a.size}x${a.first().size} and ${b.size}x${b.first().size} do not match for $matOp.",
                    )
                }
                val sign = if (matOp == "add") 1.0 else -1.0
                val res = List(a.size) { r -> List(a[r].size) { c -> a[r][c] + sign * b[r][c] } }
                matrixSuccess(request, res, "Computed matrix $matOp.")
            }
            "multiply" -> {
                if (b == null) {
                    return errorResult(request, ToolExecutionStatus.INVALID_INPUT, "MISSING_MATRIX_B", "Field 'matrix_b' is required for multiply.")
                }
                if (a.first().size != b.size) {
                    return errorResult(
                        request, ToolExecutionStatus.INVALID_INPUT, "DIMENSION_MISMATCH",
                        "Cannot multiply ${a.size}x${a.first().size} by ${b.size}x${b.first().size}.",
                    )
                }
                val rows = a.size
                val cols = b.first().size
                val inner = b.size
                val res = List(rows) { r ->
                    List(cols) { c ->
                        var sum = 0.0
                        for (k in 0 until inner) sum += a[r][k] * b[k][c]
                        cleanFloatNoise(sum)
                    }
                }
                matrixSuccess(request, res, "Multiplied ${a.size}x$inner by ${b.size}x$cols matrices.")
            }
            else -> errorResult(request, ToolExecutionStatus.INVALID_INPUT, "UNSUPPORTED_MATRIX_OP", "Unsupported matrix operation '$matOp'.")
        }
    }

    private fun handleSolveLinearSystem(request: ToolInvocationRequest): ToolExecutionResult {
        val a = (request.inputs["matrix_a"] as? ToolTypedValue.MatrixVal)?.rows
            ?: return errorResult(request, ToolExecutionStatus.INVALID_INPUT, "MISSING_MATRIX_A", "Field 'matrix_a' is required.")
        val b = (request.inputs["vector_b"] as? ToolTypedValue.NumberListVal)?.values
            ?: return errorResult(request, ToolExecutionStatus.INVALID_INPUT, "MISSING_VECTOR_B", "Field 'vector_b' is required.")

        val n = a.size
        if (n > MAX_MATRIX_DIM || a.first().size > MAX_MATRIX_DIM) {
            return errorResult(request, ToolExecutionStatus.RESOURCE_LIMIT_EXCEEDED, "SYSTEM_TOO_LARGE", "System size exceeds $MAX_MATRIX_DIM.")
        }
        if (a.first().size != n || b.size != n) {
            return errorResult(
                request, ToolExecutionStatus.INVALID_INPUT, "DIMENSION_MISMATCH",
                "Linear system requires square ${n}x$n matrix_a and length-$n vector_b.",
            )
        }

        // Gaussian elimination with partial pivoting on augmented [A | b]
        val aug = Array(n) { r -> DoubleArray(n + 1) { c -> if (c < n) a[r][c] else b[r] } }
        var rankA = 0
        var pivotRow = 0
        for (col in 0 until n) {
            if (pivotRow >= n) break
            var best = pivotRow
            for (r in pivotRow + 1 until n) {
                if (abs(aug[r][col]) > abs(aug[best][col])) best = r
            }
            if (abs(aug[best][col]) < EPSILON) continue

            val tmp = aug[pivotRow]
            aug[pivotRow] = aug[best]
            aug[best] = tmp

            val div = aug[pivotRow][col]
            for (c in col..n) aug[pivotRow][c] /= div

            for (r in 0 until n) {
                if (r != pivotRow && abs(aug[r][col]) > EPSILON) {
                    val factor = aug[r][col]
                    for (c in col..n) aug[r][c] -= factor * aug[pivotRow][c]
                }
            }
            rankA++
            pivotRow++
        }

        // Check consistency of any remaining zero-coefficient rows
        for (r in rankA until n) {
            if (abs(aug[r][n]) > 1e-8) {
                return errorResult(
                    request, ToolExecutionStatus.EXECUTION_ERROR, "NO_SOLUTION",
                    "Linear system is inconsistent (no solution).",
                )
            }
        }
        if (rankA < n) {
            return errorResult(
                request, ToolExecutionStatus.EXECUTION_ERROR, "INFINITELY_MANY_SOLUTIONS",
                "Coefficient matrix is singular (rank $rankA < $n); system does not have a unique solution.",
            )
        }

        val solution = List(n) { idx -> cleanFloatNoise(aug[idx][n]) }
        var maxResidual = 0.0
        for (r in 0 until n) {
            var lhs = 0.0
            for (c in 0 until n) lhs += a[r][c] * solution[c]
            maxResidual = max(maxResidual, abs(lhs - b[r]))
        }

        val formatted = solution.joinToString(prefix = "[", postfix = "]") { formatNum(it) }
        return successResult(
            request = request,
            outputs = mapOf(
                "operation" to ToolTypedValue.StringVal(OP_SOLVE_LINEAR_SYSTEM),
                "formatted_result" to ToolTypedValue.StringVal(formatted),
                "vector_result" to ToolTypedValue.NumberListVal(solution),
                "residual_norm" to ToolTypedValue.NumberVal(maxResidual),
            ),
            summary = "Solved ${n}x$n linear system cleanly: x = $formatted (max residual = $maxResidual).",
        )
    }

    private fun handleDescriptiveStats(request: ToolInvocationRequest): ToolExecutionResult {
        val nums = (request.inputs["numbers"] as? ToolTypedValue.NumberListVal)?.values
            ?: return errorResult(request, ToolExecutionStatus.INVALID_INPUT, "MISSING_NUMBERS", "Field 'numbers' is required.")
        if (nums.isEmpty()) {
            return errorResult(request, ToolExecutionStatus.INVALID_INPUT, "EMPTY_NUMBERS", "Field 'numbers' must contain at least one value.")
        }

        val count = nums.size
        val sum = nums.sum()
        val mean = sum / count
        val sorted = nums.sorted()
        val median = if (count % 2 == 1) sorted[count / 2] else (sorted[count / 2 - 1] + sorted[count / 2]) / 2.0
        val minVal = sorted.first()
        val maxVal = sorted.last()
        val sqSum = nums.sumOf { (it - mean) * (it - mean) }
        val popVar = sqSum / count
        val popStd = sqrt(popVar)
        val sampleVar = if (count > 1) sqSum / (count - 1) else 0.0
        val sampleStd = sqrt(sampleVar)

        val details = ToolTypedValue.ObjectVal(
            mapOf(
                "count" to ToolTypedValue.IntVal(count),
                "sum" to ToolTypedValue.NumberVal(cleanFloatNoise(sum)),
                "mean" to ToolTypedValue.NumberVal(cleanFloatNoise(mean)),
                "median" to ToolTypedValue.NumberVal(cleanFloatNoise(median)),
                "min" to ToolTypedValue.NumberVal(minVal),
                "max" to ToolTypedValue.NumberVal(maxVal),
                "population_variance" to ToolTypedValue.NumberVal(cleanFloatNoise(popVar)),
                "population_std_dev" to ToolTypedValue.NumberVal(cleanFloatNoise(popStd)),
                "sample_variance" to ToolTypedValue.NumberVal(cleanFloatNoise(sampleVar)),
                "sample_std_dev" to ToolTypedValue.NumberVal(cleanFloatNoise(sampleStd)),
            )
        )
        val summaryText = "mean=${formatNum(mean)}, sample_sd=${formatNum(sampleStd)}, median=${formatNum(median)} (n=$count)"
        return successResult(
            request = request,
            outputs = mapOf(
                "operation" to ToolTypedValue.StringVal(OP_DESCRIPTIVE_STATS),
                "formatted_result" to ToolTypedValue.StringVal(summaryText),
                "numeric_result" to ToolTypedValue.NumberVal(cleanFloatNoise(mean)),
                "details" to details,
            ),
            summary = "Computed descriptive statistics: $summaryText.",
        )
    }

    private fun transpose(m: List<List<Double>>): List<List<Double>> {
        val rows = m.size
        val cols = m.first().size
        return List(cols) { c -> List(rows) { r -> m[r][c] } }
    }

    private fun determinant(m: List<List<Double>>): Double {
        val n = m.size
        val a = Array(n) { r -> m[r].toDoubleArray() }
        var det = 1.0
        for (i in 0 until n) {
            var pivot = i
            for (r in i + 1 until n) {
                if (abs(a[r][i]) > abs(a[pivot][i])) pivot = r
            }
            if (abs(a[pivot][i]) < EPSILON) return 0.0
            if (pivot != i) {
                val tmp = a[i]
                a[i] = a[pivot]
                a[pivot] = tmp
                det = -det
            }
            det *= a[i][i]
            for (r in i + 1 until n) {
                val factor = a[r][i] / a[i][i]
                for (c in i until n) a[r][c] -= factor * a[i][c]
            }
        }
        return cleanFloatNoise(det)
    }

    private fun invertMatrix(m: List<List<Double>>): List<List<Double>>? {
        val n = m.size
        val aug = Array(n) { r ->
            DoubleArray(2 * n) { c ->
                when {
                    c < n -> m[r][c]
                    c - n == r -> 1.0
                    else -> 0.0
                }
            }
        }
        for (col in 0 until n) {
            var pivot = col
            for (r in col + 1 until n) {
                if (abs(aug[r][col]) > abs(aug[pivot][col])) pivot = r
            }
            if (abs(aug[pivot][col]) < EPSILON) return null
            val tmp = aug[col]
            aug[col] = aug[pivot]
            aug[pivot] = tmp
            val div = aug[col][col]
            for (c in 0 until 2 * n) aug[col][c] /= div
            for (r in 0 until n) {
                if (r != col) {
                    val factor = aug[r][col]
                    for (c in 0 until 2 * n) aug[r][c] -= factor * aug[col][c]
                }
            }
        }
        return List(n) { r -> List(n) { c -> cleanFloatNoise(aug[r][c + n]) } }
    }

    private fun cleanFloatNoise(v: Double): Double =
        if (abs(v) < 1e-12) 0.0 else v

    private fun formatNum(v: Double): String {
        val clean = cleanFloatNoise(v)
        return if (clean % 1.0 == 0.0 && abs(clean) < 1e12) {
            clean.toLong().toString()
        } else {
            String.format(Locale.US, "%.6f", clean).trimEnd('0').trimEnd('.')
        }
    }

    private fun matrixSuccess(request: ToolInvocationRequest, m: List<List<Double>>, summary: String): ToolExecutionResult {
        val formatted = m.joinToString(prefix = "[", postfix = "]") { row ->
            row.joinToString(prefix = "[", postfix = "]") { formatNum(it) }
        }
        return successResult(
            request,
            mapOf(
                "operation" to ToolTypedValue.StringVal(OP_MATRIX_OPERATION),
                "formatted_result" to ToolTypedValue.StringVal(formatted),
                "matrix_result" to ToolTypedValue.MatrixVal(m),
            ),
            summary,
        )
    }

    private fun scalarMatrixSuccess(request: ToolInvocationRequest, v: Double, summary: String): ToolExecutionResult =
        successResult(
            request,
            mapOf(
                "operation" to ToolTypedValue.StringVal(OP_MATRIX_OPERATION),
                "formatted_result" to ToolTypedValue.StringVal(formatNum(v)),
                "numeric_result" to ToolTypedValue.NumberVal(cleanFloatNoise(v)),
            ),
            summary,
        )

    private fun successResult(
        request: ToolInvocationRequest,
        outputs: Map<String, ToolTypedValue>,
        summary: String,
    ): ToolExecutionResult = ToolExecutionResult(
        callId = request.callId,
        toolId = descriptor.id,
        status = ToolExecutionStatus.SUCCESS,
        outputs = outputs,
        summary = summary,
        provenance = ToolProvenance(
            callId = request.callId,
            toolId = descriptor.id,
            toolVersion = descriptor.version,
            category = descriptor.category,
            executedActually = true,
            attemptCount = 1,
            durationMs = 0L,
        ),
    )

    private fun errorResult(
        request: ToolInvocationRequest,
        status: ToolExecutionStatus,
        code: String,
        message: String,
    ): ToolExecutionResult = ToolExecutionResult(
        callId = request.callId,
        toolId = descriptor.id,
        status = status,
        summary = message,
        errorCode = code,
        errorMessage = message,
        provenance = ToolProvenance(
            callId = request.callId,
            toolId = descriptor.id,
            toolVersion = descriptor.version,
            category = descriptor.category,
            executedActually = true,
            attemptCount = 1,
            durationMs = 0L,
        ),
    )

    companion object {
        const val OP_EVALUATE_EXPRESSION = "evaluate_expression"
        const val OP_MATRIX_OPERATION = "matrix_operation"
        const val OP_SOLVE_LINEAR_SYSTEM = "solve_linear_system"
        const val OP_DESCRIPTIVE_STATS = "descriptive_stats"
        const val MAX_MATRIX_DIM = 12
        const val MAX_MATRIX_CELLS = MAX_MATRIX_DIM * MAX_MATRIX_DIM
        private const val EPSILON = 1e-11
    }
}
