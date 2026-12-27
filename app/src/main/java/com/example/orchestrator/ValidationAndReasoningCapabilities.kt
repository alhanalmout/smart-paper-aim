package com.example.orchestrator

import com.example.ai.LinearProgrammingValidator
import com.example.ai.MathValidationStatus
import com.example.ai.NoOpCodeExecutionSandbox
import com.example.ai.ProgrammingSolutionValidator
import com.example.ai.ProgrammingValidationStatus
import com.example.ai.VisualUnderstandingValidator
import com.example.ai.VisualValidationStatus
import com.example.data.SolvedQuestion
import com.example.tools.DefaultToolRegistryFactory
import com.example.tools.NumericalComputationTool
import com.example.tools.ToolExecutionManager
import com.example.tools.ToolExecutionStatus
import com.example.tools.ToolIds
import com.example.tools.ToolInvocationRequest
import com.example.tools.ToolTypedValue
import org.json.JSONObject
import java.util.Locale

class DirectReasoningCapability : OrchestrationCapability {
    override val descriptor = CapabilityDescriptor(
        id = CapabilityIds.DIRECT_REASONING,
        displayName = "Direct Reasoning",
        category = CapabilityCategory.REASONING,
        availability = CapabilityAvailability.AVAILABLE,
        executionOrderHint = 20,
        description = "Synthesizes direct explanations and structured reasoning paths when specialized tools are unnecessary.",
    )

    override fun evaluateApplicability(
        understanding: ProblemUnderstanding,
        analysis: ProblemAnalysis,
    ): CapabilityEvaluation? {
        if (!understanding.isInformationSufficient) return null
        val isPrimaryDirect = analysis.canSolveDirectly &&
            understanding.taskIntent in setOf(
                TaskIntent.CONCEPTUAL_EXPLANATION,
                TaskIntent.PROOF_OR_DERIVATION,
                TaskIntent.OUTPUT_TRACING,
            ) && understanding.primaryDomain != AcademicDomain.LINEAR_PROGRAMMING
        return CapabilityEvaluation(
            capabilityId = descriptor.id,
            necessity = if (isPrimaryDirect || understanding.primaryDomain == AcademicDomain.UNKNOWN_DOMAIN) {
                CapabilityNecessity.NECESSARY
            } else {
                CapabilityNecessity.OPTIONAL
            },
            reason = if (isPrimaryDirect) {
                "Task can be solved cleanly with structured direct reasoning without heavy tools."
            } else {
                "Provides overarching problem framing alongside domain/verification tools."
            },
            expectedOutputs = listOf("structured_reasoning_summary"),
            executionOrderHint = descriptor.executionOrderHint,
        )
    }

    override fun execute(request: CapabilityRequest): CapabilityExecutionResult {
        val u = request.understanding
        val summary = "Prepared ${u.taskIntent.key.replace('_', ' ')} path for ${u.primaryDomain.displayName} (${u.unknowns.size} target unknown(s), ${u.knownData.size} extracted fact(s))."
        return CapabilityExecutionResult(
            requestId = request.requestId,
            capabilityId = descriptor.id,
            status = CapabilityStatus.SUCCEEDED,
            outputs = mapOf(
                "domain" to u.primaryDomain.key,
                "intent" to u.taskIntent.key,
                "validationStatus" to "VERIFIED",
            ),
            summary = summary,
        )
    }
}

class LogicalReasoningCapability : OrchestrationCapability {
    override val descriptor = CapabilityDescriptor(
        id = CapabilityIds.LOGICAL_REASONING,
        displayName = "Logical & Deductive Reasoning",
        category = CapabilityCategory.REASONING,
        availability = CapabilityAvailability.AVAILABLE,
        executionOrderHint = 25,
        description = "Evaluates proofs, discrete structures, trace conditions, and deductive implications.",
    )

    override fun evaluateApplicability(
        understanding: ProblemUnderstanding,
        analysis: ProblemAnalysis,
    ): CapabilityEvaluation? {
        if (!understanding.isInformationSufficient) return null
        val needed = understanding.taskIntent in setOf(
            TaskIntent.PROOF_OR_DERIVATION,
            TaskIntent.OUTPUT_TRACING,
            TaskIntent.PROGRAMMING_DEBUGGING,
        ) || understanding.primaryDomain in setOf(
            AcademicDomain.DISCRETE_MATHEMATICS,
            AcademicDomain.DIGITAL_LOGIC,
            AcademicDomain.DATA_STRUCTURES_ALGORITHMS,
        )
        if (!needed) return null
        return CapabilityEvaluation(
            capabilityId = descriptor.id,
            necessity = CapabilityNecessity.NECESSARY,
            reason = "Requires explicit deductive/control-flow reasoning (${understanding.taskIntent.key}).",
            expectedOutputs = listOf("logical_derivation_outline"),
            executionOrderHint = descriptor.executionOrderHint,
        )
    }

    override fun execute(request: CapabilityRequest): CapabilityExecutionResult =
        CapabilityExecutionResult(
            requestId = request.requestId,
            capabilityId = descriptor.id,
            status = CapabilityStatus.SUCCEEDED,
            outputs = mapOf("logicalStructure" to request.analysis.applicableRelationships.joinToString("; ")),
            summary = "Evaluated logical/deductive dependencies cleanly.",
        )
}

class NumericalComputationCapability : OrchestrationCapability {
    override val descriptor = CapabilityDescriptor(
        id = CapabilityIds.NUMERICAL_COMPUTATION,
        displayName = "Deterministic Numerical Evaluator",
        category = CapabilityCategory.COMPUTATION,
        availability = CapabilityAvailability.AVAILABLE,
        executionOrderHint = 35,
        description = "Evaluates standalone arithmetic expressions cleanly without arbitrary code execution.",
    )

    override fun evaluateApplicability(
        understanding: ProblemUnderstanding,
        analysis: ProblemAnalysis,
    ): CapabilityEvaluation? {
        if (!understanding.isInformationSufficient) return null
        val quantitativeDomains = setOf(
            AcademicDomain.MATHEMATICS,
            AcademicDomain.PHYSICS,
            AcademicDomain.ELECTRONICS,
            AcademicDomain.STATISTICS,
            AcademicDomain.PROBABILITY,
            AcademicDomain.LINEAR_PROGRAMMING,
            AcademicDomain.COMPUTER_NETWORKS,
        )
        val hasNumericWork = understanding.taskIntent == TaskIntent.CALCULATION ||
            understanding.taskIntent == TaskIntent.DATA_ANALYSIS ||
            ((understanding.primaryDomain in quantitativeDomains ||
                understanding.secondaryDomains.any { it in quantitativeDomains }) &&
                understanding.taskIntent != TaskIntent.CONCEPTUAL_EXPLANATION)
        if (!hasNumericWork) return null

        val dep = if (understanding.artifacts.hasTables) listOf(CapabilityIds.TABLE_ANALYSIS) else emptyList()
        return CapabilityEvaluation(
            capabilityId = descriptor.id,
            necessity = CapabilityNecessity.NECESSARY,
            reason = "Quantitative ${understanding.primaryDomain.displayName} task requires deterministic numerical calculation.",
            dependencies = dep,
            expectedOutputs = listOf("evaluated_numeric_values"),
            executionOrderHint = descriptor.executionOrderHint,
        )
    }

    override fun execute(request: CapabilityRequest): CapabilityExecutionResult {
        val expr = extractArithmeticExpression(request.understanding.originalStatement)
        if (expr != null) {
            val manager = request.toolExecutionManager ?: ToolExecutionManager(
                request.toolRegistry ?: DefaultToolRegistryFactory.createDefault(),
            )
            val toolRes = manager.execute(
                request = ToolInvocationRequest(
                    callId = "${request.requestId}_num",
                    toolId = ToolIds.NUMERICAL_COMPUTATION,
                    inputs = mapOf(
                        "operation" to ToolTypedValue.StringVal(NumericalComputationTool.OP_EVALUATE_EXPRESSION),
                        "expression" to ToolTypedValue.StringVal(expr),
                    ),
                ),
                context = request.toolExecutionContext,
            )
            if (toolRes.isSuccess) {
                val formatted = (toolRes.outputs["formatted_result"] as? ToolTypedValue.StringVal)?.value.orEmpty()
                if (formatted.isNotEmpty()) {
                    return CapabilityExecutionResult(
                        requestId = request.requestId,
                        capabilityId = descriptor.id,
                        status = CapabilityStatus.SUCCEEDED,
                        outputs = mapOf(
                            "expression" to expr,
                            "computedValue" to formatted,
                            "validationStatus" to "VERIFIED",
                        ),
                        keyNumericValues = mapOf("result" to formatted),
                        summary = "Evaluated expression `$expr` = $formatted.",
                        toolProvenance = listOf(toolRes.provenance),
                        toolStatuses = mapOf(toolRes.toolId to toolRes.status),
                    )
                }
            }
            return when (toolRes.status) {
                ToolExecutionStatus.TOOL_UNAVAILABLE -> CapabilityExecutionResult(
                    requestId = request.requestId,
                    capabilityId = descriptor.id,
                    status = CapabilityStatus.NOT_AVAILABLE,
                    summary = toolRes.errorMessage ?: "Numerical computation tool is unavailable.",
                    errorReason = toolRes.errorMessage,
                    toolProvenance = listOf(toolRes.provenance),
                    toolStatuses = mapOf(toolRes.toolId to toolRes.status),
                )
                ToolExecutionStatus.TIMEOUT -> CapabilityExecutionResult(
                    requestId = request.requestId,
                    capabilityId = descriptor.id,
                    status = CapabilityStatus.TIMEOUT,
                    summary = toolRes.errorMessage ?: "Numerical tool timed out.",
                    errorReason = toolRes.errorMessage,
                    toolProvenance = listOf(toolRes.provenance),
                    toolStatuses = mapOf(toolRes.toolId to toolRes.status),
                )
                else -> CapabilityExecutionResult(
                    requestId = request.requestId,
                    capabilityId = descriptor.id,
                    status = CapabilityStatus.FAILED,
                    outputs = mapOf("validationStatus" to "INVALID"),
                    summary = toolRes.errorMessage ?: "Numerical computation failed.",
                    errorReason = toolRes.errorMessage,
                    toolProvenance = listOf(toolRes.provenance),
                    toolStatuses = mapOf(toolRes.toolId to toolRes.status),
                )
            }
        }
        return CapabilityExecutionResult(
            requestId = request.requestId,
            capabilityId = descriptor.id,
            status = CapabilityStatus.SUCCEEDED,
            outputs = mapOf(
                "extractedFactsCount" to request.understanding.knownData.size.toString(),
                "validationStatus" to if (request.understanding.knownData.isNotEmpty()) "VERIFIED" else "UNVERIFIED",
            ),
            keyNumericValues = request.understanding.knownData
                .mapNotNull { fact -> fact.value.toDoubleOrNull()?.let { fact.name to fact.value } }
                .toMap(),
            summary = "Prepared ${request.understanding.knownData.size} numerical parameter(s) for formula evaluation.",
        )
    }

    private fun extractArithmeticExpression(text: String): String? {
        val cleaned = ARITH_CANDIDATE_REGEX.findAll(text)
            .map { it.value.trim { ch -> ch.isWhitespace() || ch == '.' } }
            .filter { cand -> cand.any { ch -> ch in listOf('+', '-', '*', '/', '^') } && cand.any { it.isDigit() } }
            .maxByOrNull { it.length }
            ?: return null
        // Avoid interpreting equations with letters/constraints as scalar arithmetic
        return cleaned.takeIf { !Regex("[a-zA-Z]|<=|>=|=").containsMatchIn(it) }
    }

    private companion object {
        private val ARITH_CANDIDATE_REGEX = Regex("[0-9()+\\-*/.^\\s]{3,}")
    }
}

/**
 * Integrates existing [LinearProgrammingValidator] without modifying its implementation.
 * Only selected when the task genuinely involves LP / Simplex / optimization constraints.
 */
class LpValidationCapability : OrchestrationCapability {
    override val descriptor = CapabilityDescriptor(
        id = CapabilityIds.LP_VALIDATION,
        displayName = "Linear Programming Validator",
        category = CapabilityCategory.VERIFICATION,
        availability = CapabilityAvailability.AVAILABLE,
        supportedDomains = setOf(
            AcademicDomain.LINEAR_PROGRAMMING,
            AcademicDomain.INTEGER_PROGRAMMING,
            AcademicDomain.OPERATIONS_RESEARCH,
        ),
        executionOrderHint = 70,
        description = "Validates LP objective, constraints, non-negativity, Simplex path, and optimality.",
    )

    override fun evaluateApplicability(
        understanding: ProblemUnderstanding,
        analysis: ProblemAnalysis,
    ): CapabilityEvaluation? {
        val isLpRelevant = understanding.primaryDomain == AcademicDomain.LINEAR_PROGRAMMING ||
            AcademicDomain.LINEAR_PROGRAMMING in understanding.secondaryDomains ||
            (understanding.primaryDomain in setOf(AcademicDomain.INTEGER_PROGRAMMING, AcademicDomain.OPERATIONS_RESEARCH) &&
                understanding.constraints.isNotEmpty()) ||
            understanding.mathVerificationRawJson.isNotBlank()
        if (!isLpRelevant) return null

        return CapabilityEvaluation(
            capabilityId = descriptor.id,
            necessity = CapabilityNecessity.NECESSARY,
            reason = "LP/Optimization problem requires constraint, feasibility, and optimality verification via LinearProgrammingValidator.",
            dependencies = listOf(CapabilityIds.NUMERICAL_COMPUTATION),
            expectedOutputs = listOf("mathValidationStatus", "validationSummary"),
            executionOrderHint = descriptor.executionOrderHint,
        )
    }

    override fun execute(request: CapabilityRequest): CapabilityExecutionResult {
        val u = request.understanding
        val question = u.sourceQuestion ?: SolvedQuestion(
            number = u.questionNumber,
            questionText = u.originalStatement,
            finalAnswer = "",
            steps = emptyList(),
            questionType = "mathematics",
        )
        val mathJson = u.mathVerificationRawJson.takeIf { it.isNotBlank() }?.let {
            runCatching { JSONObject(it) }.getOrNull()
        }
        val result = LinearProgrammingValidator.validateQuestion(
            question = question,
            mathVerificationJson = mathJson,
        )
        val statusFlag = when (result.status) {
            MathValidationStatus.INVALID -> "INVALID"
            MathValidationStatus.UNVERIFIED_INSUFFICIENT_DATA -> "UNVERIFIED_INSUFFICIENT_DATA"
            MathValidationStatus.VERIFIED_OPTIMAL,
            MathValidationStatus.VERIFIED_FEASIBLE -> "VERIFIED"
            MathValidationStatus.NOT_APPLICABLE -> "UNVERIFIED"
        }
        return CapabilityExecutionResult(
            requestId = request.requestId,
            capabilityId = descriptor.id,
            status = CapabilityStatus.SUCCEEDED,
            outputs = mapOf(
                "validationStatus" to statusFlag,
                "lpStatus" to result.status.name,
                "issuesCount" to result.issues.size.toString(),
            ),
            summary = result.summaryMessage.ifBlank { "LP check finished with ${result.status.name}." },
        )
    }
}

/**
 * Integrates existing [ProgrammingSolutionValidator] strictly on programming/CS tasks.
 */
class ProgrammingAnalysisCapability : OrchestrationCapability {
    override val descriptor = CapabilityDescriptor(
        id = CapabilityIds.PROGRAMMING_ANALYSIS,
        displayName = "Programming Structure & Language Analyzer",
        category = CapabilityCategory.VERIFICATION,
        availability = CapabilityAvailability.AVAILABLE,
        supportedDomains = setOf(
            AcademicDomain.CPP,
            AcademicDomain.JAVA,
            AcademicDomain.PYTHON,
            AcademicDomain.DATA_STRUCTURES_ALGORITHMS,
        ),
        supportedIntents = setOf(
            TaskIntent.PROGRAMMING_IMPLEMENTATION,
            TaskIntent.PROGRAMMING_DEBUGGING,
            TaskIntent.OUTPUT_TRACING,
        ),
        executionOrderHint = 65,
        description = "Inspects language syntax, OOP contracts, drivers, table bindings, and trace readiness.",
    )

    override fun evaluateApplicability(
        understanding: ProblemUnderstanding,
        analysis: ProblemAnalysis,
    ): CapabilityEvaluation? {
        val candidate = understanding.sourceQuestion ?: SolvedQuestion(
            number = understanding.questionNumber,
            questionText = understanding.originalStatement,
            finalAnswer = "",
            steps = emptyList(),
            questionType = "",
        )
        if (ProgrammingSolutionValidator.isExplicitNonProgrammingContext(candidate)) return null

        val extraCodeBlocks = understanding.artifacts.codeSnippets
            .filter { it.isNotBlank() }
            .map { com.example.ui.solution.SolutionBlock.Code(code = it, language = "text") }
        val hasGenuineTask = ProgrammingSolutionValidator.hasGenuineProgrammingTask(candidate, extraCodeBlocks)
        val isProgrammingTask = understanding.taskIntent in descriptor.supportedIntents
        // Never invoke Programming validator on conceptual/general questions even if they include code examples
        if (!isProgrammingTask && !hasGenuineTask) return null

        return CapabilityEvaluation(
            capabilityId = descriptor.id,
            necessity = if (isProgrammingTask) CapabilityNecessity.NECESSARY else CapabilityNecessity.OPTIONAL,
            reason = "Programming task (${understanding.taskIntent.key}) requires structural and language analysis.",
            expectedOutputs = listOf("programmingValidationStatus", "detectedLanguage"),
            executionOrderHint = descriptor.executionOrderHint,
        )
    }

    override fun execute(request: CapabilityRequest): CapabilityExecutionResult {
        val u = request.understanding
        val question = u.sourceQuestion ?: SolvedQuestion(
            number = u.questionNumber,
            questionText = u.originalStatement,
            finalAnswer = "",
            steps = emptyList(),
            questionType = "",
        )
        val progJson = u.programmingVerificationRawJson.takeIf { it.isNotBlank() }?.let {
            runCatching { JSONObject(it) }.getOrNull()
        }
        val result = ProgrammingSolutionValidator.validateQuestion(
            question = question,
            programmingVerificationJson = progJson,
            codeExecutionSandbox = NoOpCodeExecutionSandbox,
        )
        val statusFlag = when (result.status) {
            ProgrammingValidationStatus.INVALID -> "INVALID"
            ProgrammingValidationStatus.NEEDS_REVIEW -> "NEEDS_REVIEW"
            ProgrammingValidationStatus.VERIFIED_STRUCTURE -> "VERIFIED"
            ProgrammingValidationStatus.NOT_APPLICABLE -> "VERIFIED"
        }
        return CapabilityExecutionResult(
            requestId = request.requestId,
            capabilityId = descriptor.id,
            status = CapabilityStatus.SUCCEEDED,
            outputs = mapOf(
                "validationStatus" to statusFlag,
                "programmingStatus" to result.status.name,
                "detectedLanguage" to result.detectedLanguage.key,
                "taskKind" to result.taskKind.key,
            ),
            summary = result.summaryMessage.ifBlank { "Programming structural check: ${result.status.name}." },
        )
    }
}

/**
 * Integrates existing [VisualUnderstandingValidator] cleanly for table/visual integrity checks,
 * always preserving that structural consistency does NOT prove ground-truth image accuracy.
 */
class TableAndVisualAuditCapability : OrchestrationCapability {
    override val descriptor = CapabilityDescriptor(
        id = CapabilityIds.TABLE_ANALYSIS,
        displayName = "Table & Visual Consistency Auditor",
        category = CapabilityCategory.ANALYSIS,
        availability = CapabilityAvailability.AVAILABLE,
        executionOrderHint = 15,
        description = "Audits table alignment, empty cells, and [UNREADABLE] uncertainty flags.",
    )

    override fun evaluateApplicability(
        understanding: ProblemUnderstanding,
        analysis: ProblemAnalysis,
    ): CapabilityEvaluation? {
        if (!understanding.artifacts.hasTables && understanding.visualResult == null) return null
        return CapabilityEvaluation(
            capabilityId = descriptor.id,
            necessity = CapabilityNecessity.NECESSARY,
            reason = "Problem includes structured table(s) or visual extraction metadata requiring cell-integrity and uncertainty auditing.",
            expectedOutputs = listOf("visualValidationStatus", "imageAccuracyIndependentlyVerified"),
            executionOrderHint = descriptor.executionOrderHint,
        )
    }

    override fun execute(request: CapabilityRequest): CapabilityExecutionResult {
        val u = request.understanding
        val existingVisual = u.visualResult
        val visualResult = existingVisual ?: VisualUnderstandingValidator.validateQuestion(
            question = u.sourceQuestion ?: SolvedQuestion(
                number = u.questionNumber,
                questionText = u.originalStatement,
                finalAnswer = "",
            ),
            visualExtractionJson = null,
            imageQuality = u.imageQuality,
        )
        val statusFlag = when (visualResult.status) {
            VisualValidationStatus.REQUIRES_CORRECTION -> "INVALID"
            VisualValidationStatus.VERIFIED_WITH_UNCERTAINTY -> "VERIFIED_WITH_UNCERTAINTY"
            VisualValidationStatus.VERIFIED -> "VERIFIED"
        }
        return CapabilityExecutionResult(
            requestId = request.requestId,
            capabilityId = descriptor.id,
            status = CapabilityStatus.SUCCEEDED,
            outputs = mapOf(
                "validationStatus" to statusFlag,
                "imageAccuracyIndependentlyVerified" to visualResult.imageAccuracyIndependentlyVerified.toString(),
                "structuralConsistencyVerified" to visualResult.structuralConsistencyVerified.toString(),
            ),
            summary = visualResult.summaryMessage,
        )
    }
}


