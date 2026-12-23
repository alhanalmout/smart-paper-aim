package com.example.orchestrator

import com.example.tools.DefaultToolRegistryFactory
import com.example.tools.ExpressionEvalOutcome
import com.example.tools.SafeExpressionEvaluator
import com.example.tools.ToolAvailability
import com.example.tools.ToolExecutionManager
import com.example.tools.ToolExecutionStatus
import com.example.tools.ToolIds
import com.example.tools.ToolInvocationRequest
import com.example.tools.ToolTypedValue
import java.util.Locale

/**
 * Planned/deferred capabilities wired cleanly to Phase 5 [ToolRegistry] & [ToolExecutionManager].
 * Honestly preserve [CapabilityStatus.NOT_AVAILABLE] or [CapabilityStatus.PLANNED] when no
 * approved backend/sandbox/library is present.
 */
class CodeExecutionCapability : OrchestrationCapability {
    override val descriptor = CapabilityDescriptor(
        id = CapabilityIds.CODE_EXECUTION,
        displayName = "Isolated Code Execution Sandbox",
        category = CapabilityCategory.EXECUTION,
        availability = CapabilityAvailability.NOT_AVAILABLE,
        supportedDomains = setOf(AcademicDomain.CPP, AcademicDomain.JAVA, AcademicDomain.PYTHON),
        supportedIntents = setOf(TaskIntent.PROGRAMMING_DEBUGGING, TaskIntent.PROGRAMMING_IMPLEMENTATION),
        executionOrderHint = 80,
        description = "Compiles and executes code inside an isolated remote sandbox via Phase 5 Tool Registry.",
    )

    override fun evaluateApplicability(
        understanding: ProblemUnderstanding,
        analysis: ProblemAnalysis,
    ): CapabilityEvaluation? {
        if (!understanding.isInformationSufficient) return null
        if (understanding.taskIntent == TaskIntent.OUTPUT_TRACING ||
            understanding.taskIntent == TaskIntent.CONCEPTUAL_EXPLANATION
        ) return null

        val lower = understanding.originalStatement.lowercase(Locale.ROOT)
        val explicitlyRequestsRun = "compile and run" in lower || "execute" in lower || "test output" in lower
        val isDebugging = understanding.taskIntent == TaskIntent.PROGRAMMING_DEBUGGING

        if (!isDebugging && !(understanding.taskIntent == TaskIntent.PROGRAMMING_IMPLEMENTATION && explicitlyRequestsRun)) {
            return null
        }

        return CapabilityEvaluation(
            capabilityId = descriptor.id,
            necessity = CapabilityNecessity.OPTIONAL,
            reason = "Debugging/execution verification would benefit from a real isolated sandbox when available.",
            dependencies = listOf(CapabilityIds.PROGRAMMING_ANALYSIS),
            expectedOutputs = listOf("sandbox_stdout", "exit_code"),
            executionOrderHint = descriptor.executionOrderHint,
        )
    }

    override fun execute(request: CapabilityRequest): CapabilityExecutionResult {
        val manager = request.toolExecutionManager ?: ToolExecutionManager(
            request.toolRegistry ?: DefaultToolRegistryFactory.createDefault(),
        )
        val snippet = request.understanding.artifacts.codeSnippets.firstOrNull() ?: request.understanding.originalStatement
        val lang = when (request.understanding.primaryDomain) {
            AcademicDomain.CPP -> "cpp"
            AcademicDomain.JAVA -> "java"
            AcademicDomain.PYTHON -> "python"
            else -> "python"
        }
        val toolRes = manager.execute(
            request = ToolInvocationRequest(
                callId = "${request.requestId}_code_exec",
                toolId = ToolIds.CODE_EXECUTION,
                inputs = mapOf(
                    "language" to ToolTypedValue.StringVal(lang),
                    "source_code" to ToolTypedValue.StringVal(snippet),
                ),
            ),
            context = request.toolExecutionContext,
        )
        return CapabilityExecutionResult(
            requestId = request.requestId,
            capabilityId = descriptor.id,
            status = CapabilityStatus.NOT_AVAILABLE,
            summary = toolRes.errorMessage ?: "Code execution sandbox is NOT_AVAILABLE.",
            confidenceNote = "Static structural analysis was used instead; code was not compiled or executed.",
            toolProvenance = listOf(toolRes.provenance),
            toolStatuses = mapOf(toolRes.toolId to toolRes.status),
        )
    }
}

class ExternalRetrievalCapability : OrchestrationCapability {
    override val descriptor = CapabilityDescriptor(
        id = CapabilityIds.EXTERNAL_RETRIEVAL,
        displayName = "External Information Retrieval",
        category = CapabilityCategory.RETRIEVAL,
        availability = CapabilityAvailability.NOT_AVAILABLE,
        executionOrderHint = 10,
        description = "Retrieves current/live external facts through an approved Phase 5 ExternalRetrievalProvider when configured.",
    )

    override fun evaluateApplicability(
        understanding: ProblemUnderstanding,
        analysis: ProblemAnalysis,
    ): CapabilityEvaluation? {
        val lower = understanding.originalStatement.lowercase(Locale.ROOT)
        val needsExternal = EXTERNAL_FACT_REGEX.containsMatchIn(lower)
        if (!needsExternal) return null

        return CapabilityEvaluation(
            capabilityId = descriptor.id,
            necessity = CapabilityNecessity.OPTIONAL,
            reason = "Prompt appears to reference current/external real-world data not contained in the captured paper.",
            expectedOutputs = listOf("external_reference_facts"),
            executionOrderHint = descriptor.executionOrderHint,
        )
    }

    override fun execute(request: CapabilityRequest): CapabilityExecutionResult {
        val registry = request.toolRegistry ?: DefaultToolRegistryFactory.createDefault()
        val manager = request.toolExecutionManager ?: ToolExecutionManager(registry)
        val toolRes = manager.execute(
            request = ToolInvocationRequest(
                callId = "${request.requestId}_ext_retrieval",
                toolId = ToolIds.EXTERNAL_RETRIEVAL,
                inputs = mapOf("query" to ToolTypedValue.StringVal(request.understanding.originalStatement.take(500))),
            ),
            context = request.toolExecutionContext,
        )
        val capStatus = when (toolRes.status) {
            ToolExecutionStatus.SUCCESS, ToolExecutionStatus.PARTIAL_SUCCESS -> CapabilityStatus.SUCCEEDED
            ToolExecutionStatus.TOOL_UNAVAILABLE -> CapabilityStatus.NOT_AVAILABLE
            ToolExecutionStatus.TIMEOUT -> CapabilityStatus.TIMEOUT
            else -> CapabilityStatus.FAILED
        }
        return CapabilityExecutionResult(
            requestId = request.requestId,
            capabilityId = descriptor.id,
            status = capStatus,
            summary = toolRes.summary,
            errorReason = toolRes.errorMessage,
            toolProvenance = listOf(toolRes.provenance),
            toolStatuses = mapOf(toolRes.toolId to toolRes.status),
        )
    }

    private companion object {
        private val EXTERNAL_FACT_REGEX = Regex(
            "\\b(?:current\\s+(?:price|president|version|year)|latest\\s+(?:[a-z0-9-]+\\s+)?(?:rfc|release|standard)|search\\s+online|look\\s+up)\\b",
            RegexOption.IGNORE_CASE,
        )
    }
}

class SymbolicMathematicsCapability : OrchestrationCapability {
    override val descriptor = CapabilityDescriptor(
        id = CapabilityIds.SYMBOLIC_MATHEMATICS,
        displayName = "Symbolic Algebra & Calculus Engine",
        category = CapabilityCategory.COMPUTATION,
        availability = CapabilityAvailability.PLANNED,
        supportedDomains = setOf(AcademicDomain.MATHEMATICS, AcademicDomain.PHYSICS),
        executionOrderHint = 30,
        description = "Performs symbolic differentiation, integration, and algebraic simplification (PLANNED in ToolRegistry).",
    )

    override fun evaluateApplicability(
        understanding: ProblemUnderstanding,
        analysis: ProblemAnalysis,
    ): CapabilityEvaluation? {
        if (!understanding.isInformationSufficient) return null
        val lower = understanding.originalStatement.lowercase(Locale.ROOT)
        val symbolicCue = Regex(
            "\\b(?:integrate|integral|differentiate|derivative|symbolic|eigenvalue|differential\\s+equation)\\b",
            RegexOption.IGNORE_CASE,
        ).containsMatchIn(lower)
        if (!symbolicCue) return null
        return CapabilityEvaluation(
            capabilityId = descriptor.id,
            necessity = CapabilityNecessity.OPTIONAL,
            reason = "Symbolic manipulation detected; CAS backend is PLANNED.",
            expectedOutputs = listOf("symbolic_expression"),
            executionOrderHint = descriptor.executionOrderHint,
        )
    }

    override fun execute(request: CapabilityRequest): CapabilityExecutionResult {
        val registry = request.toolRegistry ?: DefaultToolRegistryFactory.createDefault()
        val manager = request.toolExecutionManager ?: ToolExecutionManager(registry)
        val toolDesc = registry.getDescriptor(ToolIds.SYMBOLIC_MATHEMATICS)
        val toolRes = manager.execute(
            request = ToolInvocationRequest(
                callId = "${request.requestId}_symbolic",
                toolId = ToolIds.SYMBOLIC_MATHEMATICS,
                inputs = mapOf(
                    "operation" to ToolTypedValue.StringVal("simplify"),
                    "expression" to ToolTypedValue.StringVal(request.understanding.originalStatement.take(500)),
                ),
            ),
            context = request.toolExecutionContext,
        )
        val capStatus = if (toolDesc?.availability == ToolAvailability.AVAILABLE && toolRes.isSuccess) {
            CapabilityStatus.SUCCEEDED
        } else {
            CapabilityStatus.PLANNED
        }
        return CapabilityExecutionResult(
            requestId = request.requestId,
            capabilityId = descriptor.id,
            status = capStatus,
            summary = toolRes.summary,
            errorReason = toolRes.errorMessage,
            toolProvenance = listOf(toolRes.provenance),
            toolStatuses = mapOf(toolRes.toolId to toolRes.status),
        )
    }
}

/**
 * Pure deterministic arithmetic helper delegating cleanly to [SafeExpressionEvaluator].
 */
object SafeArithmeticEvaluator {
    fun evaluate(expression: String): Double? =
        when (val outcome = SafeExpressionEvaluator.evaluate(expression)) {
            is ExpressionEvalOutcome.Success -> outcome.numericValue.takeIf { it.isFinite() }
            else -> null
        }
}
