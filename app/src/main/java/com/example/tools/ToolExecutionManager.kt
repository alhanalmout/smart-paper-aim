package com.example.tools

import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

data class ToolCallNode(
    val callId: String,
    val toolId: String,
    val inputs: Map<String, ToolTypedValue>,
    val dependsOn: List<String> = emptyList(),
    val timeoutOverrideMs: Long? = null,
    val maxAttemptsOverride: Int? = null,
)

data class ToolBatchResult(
    val resultsByCallId: Map<String, ToolExecutionResult>,
    val executionLevels: List<List<String>>,
    val allSucceeded: Boolean,
)

/**
 * Centralized Phase 5 Tool Execution Manager enforcing availability, non-escalating permissions,
 * typed input/output schema validation, strict resource bounds, timeouts, cancellation,
 * bounded safe retries, dependency-aware DAG scheduling, and structured provenance.
 */
class ToolExecutionManager(
    private val registry: ToolRegistry,
    workerThreads: Int = 4,
) {
    private val threadCounter = AtomicInteger(1)
    private val executor: ExecutorService = Executors.newFixedThreadPool(
        workerThreads.coerceIn(1, 8),
        ThreadFactory { runnable ->
            Thread(runnable, "smartpaper-tool-exec-${threadCounter.getAndIncrement()}").apply {
                isDaemon = true
            }
        },
    )
    private val batchCoordinatorExecutor: ExecutorService = Executors.newCachedThreadPool(
        ThreadFactory { runnable ->
            Thread(runnable, "smartpaper-batch-coord-${threadCounter.getAndIncrement()}").apply {
                isDaemon = true
            }
        },
    )

    fun execute(
        request: ToolInvocationRequest,
        context: ToolExecutionContext = ToolExecutionContext(),
        parallelGroup: Int = 0,
        upstreamCallIds: List<String> = emptyList(),
    ): ToolExecutionResult {
        val startedMs = System.currentTimeMillis()

        fun failWithoutExecution(
            status: ToolExecutionStatus,
            version: String,
            category: ToolCategory,
            errorCode: String,
            errorMessage: String,
            attemptCount: Int = 0,
            executedActually: Boolean = false,
            warnings: List<String> = emptyList(),
        ): ToolExecutionResult = ToolExecutionResult(
            callId = request.callId,
            toolId = request.toolId,
            status = status,
            summary = errorMessage,
            errorCode = errorCode,
            errorMessage = errorMessage,
            warnings = warnings,
            provenance = ToolProvenance(
                callId = request.callId,
                toolId = request.toolId,
                toolVersion = version,
                category = category,
                executedActually = executedActually,
                attemptCount = attemptCount,
                durationMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(0L),
                parallelGroup = parallelGroup,
                upstreamCallIds = upstreamCallIds,
                traceId = context.traceId,
            ),
        )

        if (context.cancellationToken.isCancelled()) {
            return failWithoutExecution(
                status = ToolExecutionStatus.CANCELLED,
                version = "0.0.0",
                category = ToolCategory.CUSTOM,
                errorCode = "CANCELLED_BEFORE_START",
                errorMessage = context.cancellationToken.cancellationReason() ?: "Cancelled before tool execution.",
            )
        }

        val tool = registry.lookup(request.toolId)
            ?: return failWithoutExecution(
                status = ToolExecutionStatus.TOOL_UNAVAILABLE,
                version = "0.0.0",
                category = ToolCategory.CUSTOM,
                errorCode = "TOOL_NOT_REGISTERED",
                errorMessage = "Tool '${request.toolId}' is not registered in ToolRegistry.",
            )

        val desc = tool.descriptor
        val reqs = desc.requirements

        // 1. Availability gate (never pretend unavailable/planned/disabled tools ran)
        if (desc.availability != ToolAvailability.AVAILABLE) {
            val detail = desc.unavailableReason.ifBlank {
                "Tool '${desc.id}' is currently ${desc.availability.name}."
            }
            return failWithoutExecution(
                status = ToolExecutionStatus.TOOL_UNAVAILABLE,
                version = desc.version,
                category = desc.category,
                errorCode = "TOOL_${desc.availability.name}",
                errorMessage = detail,
            )
        }

        // 2. Permission check (strict, never auto-escalates)
        val missingPermissions = reqs.requiredPermissions - context.grantedPermissions
        if (missingPermissions.isNotEmpty()) {
            return failWithoutExecution(
                status = ToolExecutionStatus.PERMISSION_DENIED,
                version = desc.version,
                category = desc.category,
                errorCode = "MISSING_PERMISSIONS",
                errorMessage = "Permission denied for '${desc.id}': missing ${missingPermissions.joinToString { it.key }}.",
            )
        }

        // 3. Input size limit & typed schema validation
        val estimatedInputBytes = request.inputs.entries.sumOf { (k, v) ->
            k.toByteArray(Charsets.UTF_8).size + v.estimateBytes()
        }
        if (estimatedInputBytes > reqs.resourceLimits.maxInputBytes) {
            return failWithoutExecution(
                status = ToolExecutionStatus.RESOURCE_LIMIT_EXCEEDED,
                version = desc.version,
                category = desc.category,
                errorCode = "INPUT_SIZE_LIMIT_EXCEEDED",
                errorMessage = "Input size $estimatedInputBytes bytes exceeds limit ${reqs.resourceLimits.maxInputBytes} bytes.",
            )
        }

        val inputValidation = desc.inputSchema.validate(request.inputs)
        if (inputValidation.resourceLimitErrors.isNotEmpty()) {
            return failWithoutExecution(
                status = ToolExecutionStatus.RESOURCE_LIMIT_EXCEEDED,
                version = desc.version,
                category = desc.category,
                errorCode = "INPUT_LIMIT_EXCEEDED",
                errorMessage = inputValidation.resourceLimitErrors.joinToString(" "),
            )
        }
        if (!inputValidation.isValid) {
            return failWithoutExecution(
                status = ToolExecutionStatus.INVALID_INPUT,
                version = desc.version,
                category = desc.category,
                errorCode = "INPUT_SCHEMA_INVALID",
                errorMessage = inputValidation.schemaErrors.joinToString(" "),
            )
        }

        // 4. Bounded execution with timeout, cancellation, and safe retry rules
        val effectiveTimeoutMs = minOf(
            request.timeoutOverrideMs?.takeIf { it > 0L } ?: reqs.timeoutMs,
            reqs.timeoutMs,
        ).coerceAtLeast(1L)

        val maxAllowedAttempts = if (reqs.isRetrySafe) {
            val requestedRetries = (request.maxAttemptsOverride?.minus(1)) ?: reqs.maxRetries
            1 + requestedRetries.coerceIn(0, reqs.maxRetries.coerceAtMost(MAX_SAFE_RETRIES))
        } else {
            1
        }

        var attempt = 0
        var lastResult: ToolExecutionResult? = null

        while (attempt < maxAllowedAttempts) {
            if (context.cancellationToken.isCancelled()) {
                return failWithoutExecution(
                    status = ToolExecutionStatus.CANCELLED,
                    version = desc.version,
                    category = desc.category,
                    errorCode = "CANCELLED_DURING_RETRY",
                    errorMessage = context.cancellationToken.cancellationReason() ?: "Cancelled during execution.",
                    attemptCount = attempt,
                    executedActually = attempt > 0,
                )
            }

            attempt++
            val attemptResult = runSingleAttemptWithTimeout(
                tool = tool,
                request = request,
                context = context,
                timeoutMs = effectiveTimeoutMs,
                attemptNumber = attempt,
                parallelGroup = parallelGroup,
                upstreamCallIds = upstreamCallIds,
            )
            lastResult = attemptResult

            if (attemptResult.status == ToolExecutionStatus.SUCCESS ||
                attemptResult.status == ToolExecutionStatus.PARTIAL_SUCCESS
            ) {
                return attemptResult
            }

            val isRetryableStatus = attemptResult.status in reqs.retryableStatuses &&
                attemptResult.status !in NON_RETRYABLE_STATUSES
            if (!reqs.isRetrySafe || !isRetryableStatus || attempt >= maxAllowedAttempts) {
                return attemptResult
            }
        }

        return lastResult ?: failWithoutExecution(
            status = ToolExecutionStatus.EXECUTION_ERROR,
            version = desc.version,
            category = desc.category,
            errorCode = "UNEXPECTED_EMPTY_RESULT",
            errorMessage = "Tool execution ended without producing a result.",
            attemptCount = attempt,
            executedActually = attempt > 0,
        )
    }

    /**
     * Executes a DAG of tool invocations, scheduling independent calls concurrently in
     * topological levels while propagating upstream dependency failures without fabricating outputs.
     */
    fun executeBatch(
        calls: List<ToolCallNode>,
        context: ToolExecutionContext = ToolExecutionContext(),
    ): ToolBatchResult {
        if (calls.isEmpty()) {
            return ToolBatchResult(emptyMap(), emptyList(), allSucceeded = true)
        }

        val byId = linkedMapOf<String, ToolCallNode>()
        val results = linkedMapOf<String, ToolExecutionResult>()
        calls.forEach { node ->
            if (byId.containsKey(node.callId)) {
                throw IllegalArgumentException("Duplicate callId '${node.callId}' in batch.")
            }
            byId[node.callId] = node
        }

        // Validate dependency references exist (no hidden external IDs)
        calls.forEach { node ->
            val missingDep = node.dependsOn.firstOrNull { !byId.containsKey(it) }
            if (missingDep != null) {
                throw IllegalArgumentException("Call '${node.callId}' depends on unknown call '$missingDep'.")
            }
            if (node.callId in node.dependsOn) {
                throw IllegalArgumentException("Call '${node.callId}' cannot depend on itself.")
            }
        }

        val remaining = byId.keys.toMutableSet()
        val levels = mutableListOf<List<String>>()
        var levelIndex = 0

        while (remaining.isNotEmpty()) {
            val ready = remaining.filter { id ->
                byId.getValue(id).dependsOn.all { dep -> dep !in remaining }
            }
            if (ready.isEmpty()) {
                throw IllegalArgumentException("Dependency cycle detected involving calls: ${remaining.joinToString(", ")}")
            }

            levels.add(ready)
            val currentGroup = levelIndex++

            val levelFutures: List<Pair<String, Future<ToolExecutionResult>>> = ready.map { callId ->
                val node = byId.getValue(callId)
                val failedUpstream = node.dependsOn.firstOrNull { depId ->
                    results[depId]?.isSuccess != true
                }
                val future: Future<ToolExecutionResult> = if (failedUpstream != null) {
                    val upstreamStatus = results[failedUpstream]?.status?.key ?: "unknown"
                    val skippedRes = ToolExecutionResult(
                        callId = node.callId,
                        toolId = node.toolId,
                        status = ToolExecutionStatus.EXECUTION_ERROR,
                        summary = "Skipped because upstream call '$failedUpstream' ended with status '$upstreamStatus'.",
                        errorCode = "DEPENDENCY_FAILED",
                        errorMessage = "Upstream dependency '$failedUpstream' failed ($upstreamStatus).",
                        provenance = ToolProvenance(
                            callId = node.callId,
                            toolId = node.toolId,
                            toolVersion = registry.getDescriptor(node.toolId)?.version ?: "0.0.0",
                            category = registry.getDescriptor(node.toolId)?.category ?: ToolCategory.CUSTOM,
                            executedActually = false,
                            attemptCount = 0,
                            durationMs = 0L,
                            parallelGroup = currentGroup,
                            upstreamCallIds = node.dependsOn,
                            traceId = context.traceId,
                        ),
                    )
                    batchCoordinatorExecutor.submit(Callable { skippedRes })
                } else {
                    batchCoordinatorExecutor.submit(
                        Callable {
                            execute(
                                request = ToolInvocationRequest(
                                    callId = node.callId,
                                    toolId = node.toolId,
                                    inputs = node.inputs,
                                    timeoutOverrideMs = node.timeoutOverrideMs,
                                    maxAttemptsOverride = node.maxAttemptsOverride,
                                ),
                                context = context,
                                parallelGroup = currentGroup,
                                upstreamCallIds = node.dependsOn,
                            )
                        }
                    )
                }
                callId to future
            }

            levelFutures.forEach { (callId, future) ->
                results[callId] = future.get()
                remaining.remove(callId)
            }
        }

        val allOk = results.values.all { it.isSuccess }
        return ToolBatchResult(
            resultsByCallId = results,
            executionLevels = levels,
            allSucceeded = allOk,
        )
    }

    fun shutdown() {
        batchCoordinatorExecutor.shutdownNow()
        executor.shutdownNow()
    }

    private fun runSingleAttemptWithTimeout(
        tool: RegisteredTool,
        request: ToolInvocationRequest,
        context: ToolExecutionContext,
        timeoutMs: Long,
        attemptNumber: Int,
        parallelGroup: Int,
        upstreamCallIds: List<String>,
    ): ToolExecutionResult {
        val desc = tool.descriptor
        val reqs = desc.requirements
        val attemptStartMs = System.currentTimeMillis()

        val future: Future<ToolExecutionResult> = executor.submit(
            Callable {
                tool.execute(request, context)
            }
        )

        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        var fetchedResult: ToolExecutionResult? = null
        val rawResult: ToolExecutionResult = try {
            while (fetchedResult == null) {
                if (context.cancellationToken.isCancelled()) {
                    future.cancel(true)
                    return ToolExecutionResult(
                        callId = request.callId,
                        toolId = desc.id,
                        status = ToolExecutionStatus.CANCELLED,
                        summary = context.cancellationToken.cancellationReason() ?: "Cancelled during execution.",
                        errorCode = "CANCELLED",
                        errorMessage = context.cancellationToken.cancellationReason() ?: "Cancelled during execution.",
                        provenance = ToolProvenance(
                            callId = request.callId,
                            toolId = desc.id,
                            toolVersion = desc.version,
                            category = desc.category,
                            executedActually = true,
                            attemptCount = attemptNumber,
                            durationMs = (System.currentTimeMillis() - attemptStartMs).coerceAtLeast(0L),
                            parallelGroup = parallelGroup,
                            upstreamCallIds = upstreamCallIds,
                            traceId = context.traceId,
                        ),
                    )
                }
                val remainingNs = deadlineNs - System.nanoTime()
                if (remainingNs <= 0L) {
                    throw TimeoutException("Timed out after ${timeoutMs}ms")
                }
                val waitSliceMs = minOf(TimeUnit.NANOSECONDS.toMillis(remainingNs).coerceAtLeast(1L), 25L)
                try {
                    fetchedResult = future.get(waitSliceMs, TimeUnit.MILLISECONDS)
                } catch (_: TimeoutException) {
                    // Poll cancellation token cleanly on next slice
                }
            }
            fetchedResult
        } catch (_: TimeoutException) {
            future.cancel(true)
            return ToolExecutionResult(
                callId = request.callId,
                toolId = desc.id,
                status = ToolExecutionStatus.TIMEOUT,
                summary = "Tool '${desc.id}' timed out after ${timeoutMs} ms.",
                errorCode = "EXECUTION_TIMEOUT",
                errorMessage = "Exceeded timeout of ${timeoutMs} ms.",
                provenance = ToolProvenance(
                    callId = request.callId,
                    toolId = desc.id,
                    toolVersion = desc.version,
                    category = desc.category,
                    executedActually = true,
                    attemptCount = attemptNumber,
                    durationMs = (System.currentTimeMillis() - attemptStartMs).coerceAtLeast(0L),
                    parallelGroup = parallelGroup,
                    upstreamCallIds = upstreamCallIds,
                    traceId = context.traceId,
                ),
            )
        } catch (_: CancellationException) {
            future.cancel(true)
            return ToolExecutionResult(
                callId = request.callId,
                toolId = desc.id,
                status = ToolExecutionStatus.CANCELLED,
                summary = "Execution cancelled.",
                errorCode = "CANCELLED",
                errorMessage = "Execution future cancelled.",
                provenance = ToolProvenance(
                    callId = request.callId,
                    toolId = desc.id,
                    toolVersion = desc.version,
                    category = desc.category,
                    executedActually = true,
                    attemptCount = attemptNumber,
                    durationMs = (System.currentTimeMillis() - attemptStartMs).coerceAtLeast(0L),
                    parallelGroup = parallelGroup,
                    upstreamCallIds = upstreamCallIds,
                    traceId = context.traceId,
                ),
            )
        } catch (ex: ExecutionException) {
            val cause = ex.cause ?: ex
            return ToolExecutionResult(
                callId = request.callId,
                toolId = desc.id,
                status = ToolExecutionStatus.EXECUTION_ERROR,
                summary = "Tool '${desc.id}' threw an exception: ${cause.message ?: cause.javaClass.simpleName}",
                errorCode = "UNHANDLED_TOOL_EXCEPTION",
                errorMessage = cause.message ?: cause.javaClass.simpleName,
                provenance = ToolProvenance(
                    callId = request.callId,
                    toolId = desc.id,
                    toolVersion = desc.version,
                    category = desc.category,
                    executedActually = true,
                    attemptCount = attemptNumber,
                    durationMs = (System.currentTimeMillis() - attemptStartMs).coerceAtLeast(0L),
                    parallelGroup = parallelGroup,
                    upstreamCallIds = upstreamCallIds,
                    traceId = context.traceId,
                ),
            )
        } catch (ex: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            return ToolExecutionResult(
                callId = request.callId,
                toolId = desc.id,
                status = ToolExecutionStatus.CANCELLED,
                summary = "Tool execution thread interrupted.",
                errorCode = "INTERRUPTED",
                errorMessage = ex.message ?: "Thread interrupted",
                provenance = ToolProvenance(
                    callId = request.callId,
                    toolId = desc.id,
                    toolVersion = desc.version,
                    category = desc.category,
                    executedActually = true,
                    attemptCount = attemptNumber,
                    durationMs = (System.currentTimeMillis() - attemptStartMs).coerceAtLeast(0L),
                    parallelGroup = parallelGroup,
                    upstreamCallIds = upstreamCallIds,
                    traceId = context.traceId,
                ),
            )
        }

        // 5. Post-execution cancellation, output size limit, and typed output schema validation
        if (context.cancellationToken.isCancelled()) {
            return rawResult.copy(
                status = ToolExecutionStatus.CANCELLED,
                outputs = emptyMap(),
                errorCode = "CANCELLED_POST_EXECUTION",
                errorMessage = context.cancellationToken.cancellationReason() ?: "Cancelled.",
                provenance = rawResult.provenance.copy(
                    attemptCount = attemptNumber,
                    parallelGroup = parallelGroup,
                    upstreamCallIds = upstreamCallIds,
                ),
            )
        }

        val elapsedMs = (System.currentTimeMillis() - attemptStartMs).coerceAtLeast(0L)
        val stampedProvenance = rawResult.provenance.copy(
            callId = request.callId,
            toolId = desc.id,
            toolVersion = desc.version,
            category = desc.category,
            attemptCount = attemptNumber,
            durationMs = elapsedMs,
            parallelGroup = parallelGroup,
            upstreamCallIds = upstreamCallIds,
            traceId = context.traceId,
        )

        val estimatedOutputBytes = rawResult.outputs.entries.sumOf { (k, v) ->
            k.toByteArray(Charsets.UTF_8).size + v.estimateBytes()
        }
        if (estimatedOutputBytes > reqs.resourceLimits.maxOutputBytes) {
            return ToolExecutionResult(
                callId = request.callId,
                toolId = desc.id,
                status = ToolExecutionStatus.RESOURCE_LIMIT_EXCEEDED,
                summary = "Tool output size ($estimatedOutputBytes bytes) exceeded limit (${reqs.resourceLimits.maxOutputBytes} bytes); rejected without silent truncation.",
                errorCode = "OUTPUT_SIZE_LIMIT_EXCEEDED",
                errorMessage = "Output size $estimatedOutputBytes bytes exceeds limit ${reqs.resourceLimits.maxOutputBytes} bytes.",
                provenance = stampedProvenance,
            )
        }

        if (rawResult.isSuccess) {
            val outValidation = desc.outputContract.validate(rawResult.outputs)
            if (outValidation.resourceLimitErrors.isNotEmpty()) {
                return ToolExecutionResult(
                    callId = request.callId,
                    toolId = desc.id,
                    status = ToolExecutionStatus.RESOURCE_LIMIT_EXCEEDED,
                    summary = "Tool output exceeded contract bounds without truncation.",
                    errorCode = "OUTPUT_LIMIT_EXCEEDED",
                    errorMessage = outValidation.resourceLimitErrors.joinToString(" "),
                    provenance = stampedProvenance,
                )
            }
            if (!outValidation.isValid) {
                return ToolExecutionResult(
                    callId = request.callId,
                    toolId = desc.id,
                    status = ToolExecutionStatus.EXECUTION_ERROR,
                    summary = "Tool produced output violating its declared outputContract.",
                    errorCode = "OUTPUT_SCHEMA_VIOLATION",
                    errorMessage = outValidation.schemaErrors.joinToString(" "),
                    provenance = stampedProvenance,
                )
            }
        }

        return rawResult.copy(provenance = stampedProvenance)
    }

    private companion object {
        private const val MAX_SAFE_RETRIES = 3
        private val NON_RETRYABLE_STATUSES = setOf(
            ToolExecutionStatus.SUCCESS,
            ToolExecutionStatus.PARTIAL_SUCCESS,
            ToolExecutionStatus.INVALID_INPUT,
            ToolExecutionStatus.TOOL_UNAVAILABLE,
            ToolExecutionStatus.PERMISSION_DENIED,
            ToolExecutionStatus.CANCELLED,
            ToolExecutionStatus.RESOURCE_LIMIT_EXCEEDED,
        )
    }
}
