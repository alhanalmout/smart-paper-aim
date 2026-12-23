package com.example.tools

/**
 * Symbolic Mathematics Tool contract.
 * Registered honestly as [ToolAvailability.PLANNED] because the verified project dependencies
 * contain no symbolic CAS library (e.g., Symja) and numerical evaluation must never be misrepresented
 * as symbolic manipulation.
 */
class SymbolicMathematicsTool : RegisteredTool {

    override val descriptor = ToolDescriptor(
        id = ToolIds.SYMBOLIC_MATHEMATICS,
        name = "Symbolic Algebra & Calculus Engine",
        description = "Symbolic simplification, differentiation, integration, and equation transformation.",
        category = ToolCategory.SYMBOLIC_MATH,
        version = "0.1.0",
        availability = ToolAvailability.PLANNED,
        unavailableReason = "No approved symbolic computer-algebra library (e.g., Symja) is included in current Gradle dependencies; adding external libraries requires explicit approval.",
        inputSchema = ToolSchema(
            fields = listOf(
                ToolFieldSpec(
                    name = "operation",
                    type = ToolFieldType.STRING,
                    required = true,
                    allowedEnumValues = setOf("simplify", "differentiate", "integrate", "transform_equation"),
                ),
                ToolFieldSpec(name = "expression", type = ToolFieldType.STRING, required = true, maxLength = 512),
                ToolFieldSpec(name = "variable", type = ToolFieldType.STRING, required = false, maxLength = 32),
            ),
            allowAdditionalFields = false,
        ),
        outputContract = ToolSchema(
            fields = listOf(
                ToolFieldSpec(name = "symbolic_result", type = ToolFieldType.STRING, required = true),
            ),
            allowAdditionalFields = false,
        ),
        requirements = ToolExecutionRequirements(
            timeoutMs = 4_000L,
            maxRetries = 0,
            isRetrySafe = true,
            requiredPermissions = setOf(ToolPermission.PURE_COMPUTATION),
        ),
    )

    override fun execute(
        request: ToolInvocationRequest,
        context: ToolExecutionContext,
    ): ToolExecutionResult = ToolExecutionResult(
        callId = request.callId,
        toolId = descriptor.id,
        status = ToolExecutionStatus.TOOL_UNAVAILABLE,
        summary = descriptor.unavailableReason,
        errorCode = "TOOL_PLANNED",
        errorMessage = descriptor.unavailableReason,
        provenance = ToolProvenance(
            callId = request.callId,
            toolId = descriptor.id,
            toolVersion = descriptor.version,
            category = descriptor.category,
            executedActually = false,
            attemptCount = 0,
            durationMs = 0L,
        ),
    )
}

/**
 * Isolated Code Execution Tool contract.
 * Security-critical: registered as [ToolAvailability.NOT_AVAILABLE] because no approved isolated
 * remote sandbox exists, and executing arbitrary code inside the Android process (Runtime.exec,
 * ProcessBuilder, eval, etc.) is strictly prohibited.
 */
class CodeExecutionTool : RegisteredTool {

    override val descriptor = ToolDescriptor(
        id = ToolIds.CODE_EXECUTION,
        name = "Isolated Code Execution Sandbox",
        description = "Compiles and executes source code inside an isolated remote sandbox (never runs locally inside Android).",
        category = ToolCategory.CODE_EXECUTION,
        version = "0.1.0",
        availability = ToolAvailability.NOT_AVAILABLE,
        unavailableReason = "No approved isolated server-side sandbox service is configured in this project; on-device execution via Runtime.exec/ProcessBuilder/eval is strictly prohibited and static analysis is not code execution.",
        inputSchema = ToolSchema(
            fields = listOf(
                ToolFieldSpec(
                    name = "language",
                    type = ToolFieldType.STRING,
                    required = true,
                    allowedEnumValues = setOf("python", "java", "cpp", "c", "kotlin"),
                ),
                ToolFieldSpec(name = "source_code", type = ToolFieldType.STRING, required = true, maxLength = 32_768),
                ToolFieldSpec(name = "stdin", type = ToolFieldType.STRING, required = false, maxLength = 8_192),
            ),
            allowAdditionalFields = false,
        ),
        outputContract = ToolSchema(
            fields = listOf(
                ToolFieldSpec(name = "stdout", type = ToolFieldType.STRING, required = true),
                ToolFieldSpec(name = "stderr", type = ToolFieldType.STRING, required = true),
                ToolFieldSpec(name = "exit_code", type = ToolFieldType.INTEGER, required = true),
            ),
            allowAdditionalFields = false,
        ),
        requirements = ToolExecutionRequirements(
            timeoutMs = 10_000L,
            maxRetries = 0,
            isRetrySafe = false,
            requiredPermissions = setOf(ToolPermission.ISOLATED_CODE_EXECUTION),
        ),
    )

    override fun execute(
        request: ToolInvocationRequest,
        context: ToolExecutionContext,
    ): ToolExecutionResult = ToolExecutionResult(
        callId = request.callId,
        toolId = descriptor.id,
        status = ToolExecutionStatus.TOOL_UNAVAILABLE,
        summary = descriptor.unavailableReason,
        errorCode = "SANDBOX_NOT_AVAILABLE",
        errorMessage = descriptor.unavailableReason,
        provenance = ToolProvenance(
            callId = request.callId,
            toolId = descriptor.id,
            toolVersion = descriptor.version,
            category = descriptor.category,
            executedActually = false,
            attemptCount = 0,
            durationMs = 0L,
        ),
    )
}
