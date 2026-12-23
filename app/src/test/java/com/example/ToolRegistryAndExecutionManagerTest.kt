package com.example

import com.example.tools.CancellationToken
import com.example.tools.CodeExecutionTool
import com.example.tools.DefaultToolRegistryFactory
import com.example.tools.DuplicateToolRegistrationException
import com.example.tools.InvalidToolDefinitionException
import com.example.tools.NumericalComputationTool
import com.example.tools.RegisteredTool
import com.example.tools.ToolAvailability
import com.example.tools.ToolCallNode
import com.example.tools.ToolCategory
import com.example.tools.ToolDescriptor
import com.example.tools.ToolExecutionContext
import com.example.tools.ToolExecutionManager
import com.example.tools.ToolExecutionRequirements
import com.example.tools.ToolExecutionResult
import com.example.tools.ToolExecutionStatus
import com.example.tools.ToolFieldSpec
import com.example.tools.ToolFieldType
import com.example.tools.ToolIds
import com.example.tools.ToolInvocationRequest
import com.example.tools.ToolPermission
import com.example.tools.ToolProvenance
import com.example.tools.ToolRegistry
import com.example.tools.ToolResourceLimits
import com.example.tools.ToolSchema
import com.example.tools.ToolTypedValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ToolRegistryAndExecutionManagerTest {

    // --- Registry Tests ---

    @Test
    fun registry_registersValidToolAndLooksUpMetadata() {
        val registry = ToolRegistry()
        val numTool = NumericalComputationTool()
        registry.register(numTool)

        assertTrue(registry.contains(ToolIds.NUMERICAL_COMPUTATION))
        assertTrue(registry.isAvailable(ToolIds.NUMERICAL_COMPUTATION))
        assertEquals(ToolAvailability.AVAILABLE, registry.getAvailability(ToolIds.NUMERICAL_COMPUTATION))
        assertNotNull(registry.lookup(ToolIds.NUMERICAL_COMPUTATION))
        assertNull(registry.lookup("missing_tool_xyz"))
        assertEquals(1, registry.listByCategory(ToolCategory.NUMERICAL).size)
        assertEquals("1.0.0", registry.getDescriptor(ToolIds.NUMERICAL_COMPUTATION)?.version)
    }

    @Test(expected = DuplicateToolRegistrationException::class)
    fun registry_rejectsDuplicateToolIdentifiers() {
        val registry = ToolRegistry()
        registry.register(NumericalComputationTool())
        registry.register(NumericalComputationTool())
    }

    @Test(expected = InvalidToolDefinitionException::class)
    fun registry_rejectsInvalidVersionOrUnavailableWithoutReason() {
        val registry = ToolRegistry()
        val invalidTool = object : RegisteredTool {
            override val descriptor = ToolDescriptor(
                id = "custom_bad_tool",
                name = "Bad",
                description = "Invalid def",
                category = ToolCategory.CUSTOM,
                version = "bad-version",
                availability = ToolAvailability.AVAILABLE,
                inputSchema = ToolSchema(emptyList()),
                outputContract = ToolSchema(emptyList()),
            )

            override fun execute(request: ToolInvocationRequest, context: ToolExecutionContext): ToolExecutionResult =
                error("not reached")
        }
        registry.register(invalidTool)
    }

    @Test
    fun registry_defaultsDistinguishAvailableVsPlannedVsNotAvailable() {
        val registry = DefaultToolRegistryFactory.createDefault()
        assertTrue(registry.isAvailable(ToolIds.NUMERICAL_COMPUTATION))
        assertEquals(ToolAvailability.PLANNED, registry.getAvailability(ToolIds.SYMBOLIC_MATHEMATICS))
        assertEquals(ToolAvailability.NOT_AVAILABLE, registry.getAvailability(ToolIds.EXTERNAL_RETRIEVAL))
        assertEquals(ToolAvailability.NOT_AVAILABLE, registry.getAvailability(ToolIds.CODE_EXECUTION))
        assertEquals(setOf(ToolIds.NUMERICAL_COMPUTATION), registry.availableToolIds())
    }

    // --- Execution Manager Tests ---

    @Test
    fun executionManager_successfulExecutionStampsProvenanceAndSerializesJson() {
        val registry = DefaultToolRegistryFactory.createDefault()
        val manager = ToolExecutionManager(registry)
        try {
            val result = manager.execute(
                request = ToolInvocationRequest(
                    callId = "call_ok_1",
                    toolId = ToolIds.NUMERICAL_COMPUTATION,
                    inputs = mapOf(
                        "operation" to ToolTypedValue.StringVal(NumericalComputationTool.OP_EVALUATE_EXPRESSION),
                        "expression" to ToolTypedValue.StringVal("12 * 3 + 4"),
                    ),
                ),
                context = ToolExecutionContext(traceId = "trace_123"),
            )

            assertEquals(ToolExecutionStatus.SUCCESS, result.status)
            assertTrue(result.isSuccess)
            assertTrue(result.provenance.executedActually)
            assertEquals("1.0.0", result.provenance.toolVersion)
            assertEquals("trace_123", result.provenance.traceId)
            assertEquals("40", (result.outputs["formatted_result"] as ToolTypedValue.StringVal).value)

            val json = result.toJson()
            assertEquals("success", json.getString("status"))
            assertEquals("40", json.getJSONObject("outputs").getString("formatted_result"))
            assertTrue(json.getJSONObject("provenance").getBoolean("executedActually"))
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun executionManager_rejectsInvalidInputBeforeExecution() {
        val registry = DefaultToolRegistryFactory.createDefault()
        val manager = ToolExecutionManager(registry)
        try {
            val missingField = manager.execute(
                ToolInvocationRequest(
                    callId = "call_bad_1",
                    toolId = ToolIds.NUMERICAL_COMPUTATION,
                    inputs = mapOf("expression" to ToolTypedValue.StringVal("2 + 2")), // missing required operation
                )
            )
            assertEquals(ToolExecutionStatus.INVALID_INPUT, missingField.status)
            assertFalse(missingField.provenance.executedActually)

            val wrongType = manager.execute(
                ToolInvocationRequest(
                    callId = "call_bad_2",
                    toolId = ToolIds.NUMERICAL_COMPUTATION,
                    inputs = mapOf(
                        "operation" to ToolTypedValue.IntVal(99),
                        "unexpected_key" to ToolTypedValue.StringVal("x"),
                    ),
                )
            )
            assertEquals(ToolExecutionStatus.INVALID_INPUT, wrongType.status)
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun executionManager_reportsUnavailableAndMissingToolsHonesty() {
        val registry = DefaultToolRegistryFactory.createDefault()
        val manager = ToolExecutionManager(registry)
        try {
            val missing = manager.execute(ToolInvocationRequest("c1", "nonexistent_tool", emptyMap()))
            assertEquals(ToolExecutionStatus.TOOL_UNAVAILABLE, missing.status)
            assertFalse(missing.provenance.executedActually)

            val codeExec = manager.execute(
                ToolInvocationRequest(
                    callId = "c2",
                    toolId = ToolIds.CODE_EXECUTION,
                    inputs = mapOf(
                        "language" to ToolTypedValue.StringVal("python"),
                        "source_code" to ToolTypedValue.StringVal("print(1)"),
                    ),
                ),
                context = ToolExecutionContext(grantedPermissions = ToolPermission.entries.toSet()),
            )
            assertEquals(ToolExecutionStatus.TOOL_UNAVAILABLE, codeExec.status)
            assertFalse(codeExec.provenance.executedActually)
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun executionManager_enforcesPermissionsAndNeverEscalates() {
        val restrictedTool = echoTool(
            id = "restricted_custom_tool",
            permissions = setOf(ToolPermission.CUSTOM_RESTRICTED),
        )
        val registry = ToolRegistry().apply { register(restrictedTool) }
        val manager = ToolExecutionManager(registry)
        try {
            val denied = manager.execute(
                request = ToolInvocationRequest("c_perm", "restricted_custom_tool", mapOf("text" to ToolTypedValue.StringVal("hi"))),
                context = ToolExecutionContext(grantedPermissions = setOf(ToolPermission.PURE_COMPUTATION)),
            )
            assertEquals(ToolExecutionStatus.PERMISSION_DENIED, denied.status)
            assertFalse(denied.provenance.executedActually)
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun executionManager_enforcesTimeoutAndSupportsCancellation() {
        val slowTool = object : RegisteredTool {
            override val descriptor = ToolDescriptor(
                id = "slow_custom_tool",
                name = "Slow Tool",
                description = "Sleeps longer than timeout",
                category = ToolCategory.CUSTOM,
                version = "1.0.0",
                availability = ToolAvailability.AVAILABLE,
                inputSchema = ToolSchema(listOf(ToolFieldSpec("sleep_ms", ToolFieldType.INTEGER, required = true))),
                outputContract = ToolSchema(listOf(ToolFieldSpec("done", ToolFieldType.BOOLEAN, required = true))),
                requirements = ToolExecutionRequirements(timeoutMs = 150L, isRetrySafe = false),
            )

            override fun execute(request: ToolInvocationRequest, context: ToolExecutionContext): ToolExecutionResult {
                val ms = (request.inputs["sleep_ms"] as ToolTypedValue.IntVal).value.toLong()
                Thread.sleep(ms)
                return ToolExecutionResult(
                    callId = request.callId,
                    toolId = descriptor.id,
                    status = ToolExecutionStatus.SUCCESS,
                    outputs = mapOf("done" to ToolTypedValue.BoolVal(true)),
                    provenance = ToolProvenance(request.callId, descriptor.id, descriptor.version, descriptor.category, true, 1, ms),
                )
            }
        }
        val registry = ToolRegistry().apply { register(slowTool) }
        val manager = ToolExecutionManager(registry)
        try {
            val timedOut = manager.execute(
                ToolInvocationRequest("c_to", "slow_custom_tool", mapOf("sleep_ms" to ToolTypedValue.IntVal(600))),
            )
            assertEquals(ToolExecutionStatus.TIMEOUT, timedOut.status)

            val preCancelledToken = CancellationToken().apply { cancel("User cancelled") }
            val cancelled = manager.execute(
                ToolInvocationRequest("c_can", "slow_custom_tool", mapOf("sleep_ms" to ToolTypedValue.IntVal(10))),
                context = ToolExecutionContext(cancellationToken = preCancelledToken),
            )
            assertEquals(ToolExecutionStatus.CANCELLED, cancelled.status)
            assertFalse(cancelled.provenance.executedActually)
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun executionManager_handlesExceptionsAndOutputSchemaOrSizeViolations() {
        val buggyTool = object : RegisteredTool {
            override val descriptor = ToolDescriptor(
                id = "buggy_tool",
                name = "Buggy",
                description = "Tests exception, oversized output, and bad schema",
                category = ToolCategory.CUSTOM,
                version = "1.0.0",
                availability = ToolAvailability.AVAILABLE,
                inputSchema = ToolSchema(listOf(ToolFieldSpec("mode", ToolFieldType.STRING, required = true))),
                outputContract = ToolSchema(listOf(ToolFieldSpec("required_num", ToolFieldType.NUMBER, required = true))),
                requirements = ToolExecutionRequirements(
                    timeoutMs = 1_000L,
                    resourceLimits = ToolResourceLimits(maxInputBytes = 1024, maxOutputBytes = 128),
                ),
            )

            override fun execute(request: ToolInvocationRequest, context: ToolExecutionContext): ToolExecutionResult {
                return when ((request.inputs["mode"] as ToolTypedValue.StringVal).value) {
                    "throw" -> throw IllegalStateException("Boom inside tool")
                    "oversized_out" -> ToolExecutionResult(
                        callId = request.callId,
                        toolId = descriptor.id,
                        status = ToolExecutionStatus.SUCCESS,
                        outputs = mapOf(
                            "required_num" to ToolTypedValue.NumberVal(1.0),
                            "extra_blob" to ToolTypedValue.StringVal("x".repeat(500)),
                        ),
                        provenance = ToolProvenance(request.callId, descriptor.id, descriptor.version, descriptor.category, true, 1, 0),
                    )
                    else -> ToolExecutionResult(
                        callId = request.callId,
                        toolId = descriptor.id,
                        status = ToolExecutionStatus.SUCCESS,
                        outputs = mapOf("required_num" to ToolTypedValue.StringVal("not_a_number")),
                        provenance = ToolProvenance(request.callId, descriptor.id, descriptor.version, descriptor.category, true, 1, 0),
                    )
                }
            }
        }
        val registry = ToolRegistry().apply { register(buggyTool) }
        val manager = ToolExecutionManager(registry)
        try {
            val thrown = manager.execute(ToolInvocationRequest("c_ex", "buggy_tool", mapOf("mode" to ToolTypedValue.StringVal("throw"))))
            assertEquals(ToolExecutionStatus.EXECUTION_ERROR, thrown.status)
            assertTrue(thrown.errorMessage!!.contains("Boom inside tool"))

            val oversizedIn = manager.execute(
                ToolInvocationRequest("c_big_in", "buggy_tool", mapOf("mode" to ToolTypedValue.StringVal("a".repeat(2000))))
            )
            assertEquals(ToolExecutionStatus.RESOURCE_LIMIT_EXCEEDED, oversizedIn.status)

            val oversizedOut = manager.execute(ToolInvocationRequest("c_big_out", "buggy_tool", mapOf("mode" to ToolTypedValue.StringVal("oversized_out"))))
            assertEquals(ToolExecutionStatus.RESOURCE_LIMIT_EXCEEDED, oversizedOut.status)

            val badOutSchema = manager.execute(ToolInvocationRequest("c_bad_out", "buggy_tool", mapOf("mode" to ToolTypedValue.StringVal("bad_schema"))))
            assertEquals(ToolExecutionStatus.EXECUTION_ERROR, badOutSchema.status)
            assertEquals("OUTPUT_SCHEMA_VIOLATION", badOutSchema.errorCode)
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun executionManager_appliesBoundedSafeRetriesOnlyOnRetryableFailures() {
        val attempts = AtomicInteger(0)
        val flakyRetrySafeTool = object : RegisteredTool {
            override val descriptor = ToolDescriptor(
                id = "flaky_retry_safe",
                name = "Flaky Safe Tool",
                description = "Fails first attempt with EXECUTION_ERROR then succeeds",
                category = ToolCategory.CUSTOM,
                version = "1.0.0",
                availability = ToolAvailability.AVAILABLE,
                inputSchema = ToolSchema(listOf(ToolFieldSpec("ok_after", ToolFieldType.INTEGER, required = true))),
                outputContract = ToolSchema(listOf(ToolFieldSpec("attempt", ToolFieldType.INTEGER, required = true))),
                requirements = ToolExecutionRequirements(
                    timeoutMs = 1_000L,
                    maxRetries = 2,
                    isRetrySafe = true,
                    retryableStatuses = setOf(ToolExecutionStatus.EXECUTION_ERROR, ToolExecutionStatus.TIMEOUT),
                ),
            )

            override fun execute(request: ToolInvocationRequest, context: ToolExecutionContext): ToolExecutionResult {
                val n = attempts.incrementAndGet()
                val okAfter = (request.inputs["ok_after"] as ToolTypedValue.IntVal).value
                return if (n < okAfter) {
                    ToolExecutionResult(
                        callId = request.callId,
                        toolId = descriptor.id,
                        status = ToolExecutionStatus.EXECUTION_ERROR,
                        errorCode = "TRANSIENT_FAILURE",
                        errorMessage = "Transient error on attempt $n",
                        provenance = ToolProvenance(request.callId, descriptor.id, descriptor.version, descriptor.category, true, n, 0),
                    )
                } else {
                    ToolExecutionResult(
                        callId = request.callId,
                        toolId = descriptor.id,
                        status = ToolExecutionStatus.SUCCESS,
                        outputs = mapOf("attempt" to ToolTypedValue.IntVal(n)),
                        provenance = ToolProvenance(request.callId, descriptor.id, descriptor.version, descriptor.category, true, n, 0),
                    )
                }
            }
        }
        val registry = ToolRegistry().apply { register(flakyRetrySafeTool) }
        val manager = ToolExecutionManager(registry)
        try {
            val succeededOnSecond = manager.execute(
                ToolInvocationRequest("c_retry_ok", "flaky_retry_safe", mapOf("ok_after" to ToolTypedValue.IntVal(2)))
            )
            assertEquals(ToolExecutionStatus.SUCCESS, succeededOnSecond.status)
            assertEquals(2, succeededOnSecond.provenance.attemptCount)

            attempts.set(0)
            // Exhausted retries (3 attempts max = 1 + 2 retries; ok_after = 5 stops cleanly)
            val exhausted = manager.execute(
                ToolInvocationRequest("c_retry_exhaust", "flaky_retry_safe", mapOf("ok_after" to ToolTypedValue.IntVal(5)))
            )
            assertEquals(ToolExecutionStatus.EXECUTION_ERROR, exhausted.status)
            assertEquals(3, exhausted.provenance.attemptCount)

            // Invalid input must NEVER retry
            attempts.set(0)
            val invalid = manager.execute(ToolInvocationRequest("c_no_retry_invalid", "flaky_retry_safe", emptyMap()))
            assertEquals(ToolExecutionStatus.INVALID_INPUT, invalid.status)
            assertEquals(0, attempts.get())
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun executionManager_respectsDependenciesAndRunsIndependentNodesInParallel() {
        val parallelLatch = CountDownLatch(2)
        val barrierTool = object : RegisteredTool {
            override val descriptor = ToolDescriptor(
                id = "parallel_barrier_tool",
                name = "Parallel Barrier Tool",
                description = "Awaits sibling completion in parallel batch",
                category = ToolCategory.CUSTOM,
                version = "1.0.0",
                availability = ToolAvailability.AVAILABLE,
                inputSchema = ToolSchema(
                    fields = listOf(
                        ToolFieldSpec("wait_barrier", ToolFieldType.BOOLEAN, required = true),
                        ToolFieldSpec("fail_now", ToolFieldType.BOOLEAN, required = false),
                    ),
                ),
                outputContract = ToolSchema(listOf(ToolFieldSpec("ok", ToolFieldType.BOOLEAN, required = true))),
                requirements = ToolExecutionRequirements(timeoutMs = 2_000L),
            )

            override fun execute(request: ToolInvocationRequest, context: ToolExecutionContext): ToolExecutionResult {
                val shouldFail = (request.inputs["fail_now"] as? ToolTypedValue.BoolVal)?.value == true
                if (shouldFail) {
                    return ToolExecutionResult(
                        callId = request.callId,
                        toolId = descriptor.id,
                        status = ToolExecutionStatus.EXECUTION_ERROR,
                        errorMessage = "Upstream failure",
                        provenance = ToolProvenance(request.callId, descriptor.id, descriptor.version, descriptor.category, true, 1, 0),
                    )
                }
                if ((request.inputs["wait_barrier"] as ToolTypedValue.BoolVal).value) {
                    parallelLatch.countDown()
                    val bothReached = parallelLatch.await(1500, TimeUnit.MILLISECONDS)
                    if (!bothReached) error("Independent calls did not execute concurrently")
                }
                return ToolExecutionResult(
                    callId = request.callId,
                    toolId = descriptor.id,
                    status = ToolExecutionStatus.SUCCESS,
                    outputs = mapOf("ok" to ToolTypedValue.BoolVal(true)),
                    provenance = ToolProvenance(request.callId, descriptor.id, descriptor.version, descriptor.category, true, 1, 0),
                )
            }
        }
        val registry = ToolRegistry().apply {
            register(barrierTool)
            register(NumericalComputationTool())
        }
        val manager = ToolExecutionManager(registry, workerThreads = 4)
        try {
            val batch = manager.executeBatch(
                listOf(
                    ToolCallNode("p1", "parallel_barrier_tool", mapOf("wait_barrier" to ToolTypedValue.BoolVal(true))),
                    ToolCallNode("p2", "parallel_barrier_tool", mapOf("wait_barrier" to ToolTypedValue.BoolVal(true))),
                    ToolCallNode(
                        callId = "after_both",
                        toolId = ToolIds.NUMERICAL_COMPUTATION,
                        inputs = mapOf(
                            "operation" to ToolTypedValue.StringVal(NumericalComputationTool.OP_EVALUATE_EXPRESSION),
                            "expression" to ToolTypedValue.StringVal("7 * 6"),
                        ),
                        dependsOn = listOf("p1", "p2"),
                    ),
                    ToolCallNode("bad_root", "parallel_barrier_tool", mapOf("wait_barrier" to ToolTypedValue.BoolVal(false), "fail_now" to ToolTypedValue.BoolVal(true))),
                    ToolCallNode("blocked_child", "parallel_barrier_tool", mapOf("wait_barrier" to ToolTypedValue.BoolVal(false)), dependsOn = listOf("bad_root")),
                )
            )

            assertFalse(batch.allSucceeded)
            assertEquals(ToolExecutionStatus.SUCCESS, batch.resultsByCallId["p1"]?.status)
            assertEquals(ToolExecutionStatus.SUCCESS, batch.resultsByCallId["p2"]?.status)
            assertEquals(0, batch.resultsByCallId["p1"]?.provenance?.parallelGroup)
            assertEquals(0, batch.resultsByCallId["p2"]?.provenance?.parallelGroup)
            assertEquals(ToolExecutionStatus.SUCCESS, batch.resultsByCallId["after_both"]?.status)
            assertEquals(1, batch.resultsByCallId["after_both"]?.provenance?.parallelGroup)
            assertEquals(ToolExecutionStatus.EXECUTION_ERROR, batch.resultsByCallId["blocked_child"]?.status)
            assertEquals("DEPENDENCY_FAILED", batch.resultsByCallId["blocked_child"]?.errorCode)
            assertFalse(batch.resultsByCallId["blocked_child"]?.provenance?.executedActually ?: true)
        } finally {
            manager.shutdown()
        }
    }

    private fun echoTool(id: String, permissions: Set<ToolPermission>): RegisteredTool = object : RegisteredTool {
        override val descriptor = ToolDescriptor(
            id = id,
            name = "Echo",
            description = "Test tool",
            category = ToolCategory.CUSTOM,
            version = "1.0.0",
            availability = ToolAvailability.AVAILABLE,
            inputSchema = ToolSchema(listOf(ToolFieldSpec("text", ToolFieldType.STRING, required = true))),
            outputContract = ToolSchema(listOf(ToolFieldSpec("text", ToolFieldType.STRING, required = true))),
            requirements = ToolExecutionRequirements(requiredPermissions = permissions),
        )

        override fun execute(request: ToolInvocationRequest, context: ToolExecutionContext): ToolExecutionResult =
            ToolExecutionResult(
                callId = request.callId,
                toolId = descriptor.id,
                status = ToolExecutionStatus.SUCCESS,
                outputs = request.inputs,
                provenance = ToolProvenance(request.callId, descriptor.id, descriptor.version, descriptor.category, true, 1, 0),
            )
    }
}
