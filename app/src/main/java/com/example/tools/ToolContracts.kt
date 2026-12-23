package com.example.tools

import org.json.JSONArray
import org.json.JSONObject

object ToolIds {
    const val NUMERICAL_COMPUTATION = "tool_numerical_computation"
    const val SYMBOLIC_MATHEMATICS = "tool_symbolic_mathematics"
    const val EXTERNAL_RETRIEVAL = "tool_external_retrieval"
    const val CODE_EXECUTION = "tool_code_execution"
}

enum class ToolCategory(val key: String) {
    NUMERICAL("numerical"),
    SYMBOLIC_MATH("symbolic_math"),
    EXTERNAL_RETRIEVAL("external_retrieval"),
    CODE_EXECUTION("code_execution"),
    VALIDATION("validation"),
    CUSTOM("custom"),
}

enum class ToolAvailability(val key: String) {
    AVAILABLE("available"),
    NOT_AVAILABLE("not_available"),
    PLANNED("planned"),
    DISABLED("disabled"),
}

enum class ToolPermission(val key: String) {
    PURE_COMPUTATION("pure_computation"),
    READ_STRUCTURED_INPUT("read_structured_input"),
    NETWORK_RETRIEVAL("network_retrieval"),
    ISOLATED_CODE_EXECUTION("isolated_code_execution"),
    CUSTOM_RESTRICTED("custom_restricted"),
}

enum class ToolExecutionStatus(val key: String) {
    SUCCESS("success"),
    INVALID_INPUT("invalid_input"),
    TOOL_UNAVAILABLE("tool_unavailable"),
    PERMISSION_DENIED("permission_denied"),
    TIMEOUT("timeout"),
    CANCELLED("cancelled"),
    EXECUTION_ERROR("execution_error"),
    RESOURCE_LIMIT_EXCEEDED("resource_limit_exceeded"),
    PARTIAL_SUCCESS("partial_success"),
}

enum class ToolFieldType(val key: String) {
    STRING("string"),
    NUMBER("number"),
    INTEGER("integer"),
    BOOLEAN("boolean"),
    STRING_LIST("string_list"),
    NUMBER_LIST("number_list"),
    MATRIX("matrix"),
    OBJECT("object"),
}

/**
 * Strongly-typed tool value hierarchy preventing unsafe `Any` casts and unsafe deserialization.
 */
sealed class ToolTypedValue {
    abstract val type: ToolFieldType
    abstract fun estimateBytes(): Int
    abstract fun toJsonValue(): Any

    data class StringVal(val value: String) : ToolTypedValue() {
        override val type = ToolFieldType.STRING
        override fun estimateBytes(): Int = value.toByteArray(Charsets.UTF_8).size
        override fun toJsonValue(): Any = value
    }

    data class NumberVal(val value: Double) : ToolTypedValue() {
        override val type = ToolFieldType.NUMBER
        override fun estimateBytes(): Int = 8
        override fun toJsonValue(): Any = if (value.isFinite()) value else value.toString()
    }

    data class IntVal(val value: Int) : ToolTypedValue() {
        override val type = ToolFieldType.INTEGER
        override fun estimateBytes(): Int = 4
        override fun toJsonValue(): Any = value
    }

    data class BoolVal(val value: Boolean) : ToolTypedValue() {
        override val type = ToolFieldType.BOOLEAN
        override fun estimateBytes(): Int = 1
        override fun toJsonValue(): Any = value
    }

    data class StringListVal(val values: List<String>) : ToolTypedValue() {
        override val type = ToolFieldType.STRING_LIST
        override fun estimateBytes(): Int = values.sumOf { it.toByteArray(Charsets.UTF_8).size + 4 }
        override fun toJsonValue(): Any = JSONArray(values)
    }

    data class NumberListVal(val values: List<Double>) : ToolTypedValue() {
        override val type = ToolFieldType.NUMBER_LIST
        override fun estimateBytes(): Int = values.size * 8 + 4
        override fun toJsonValue(): Any = JSONArray().apply {
            values.forEach { put(if (it.isFinite()) it else it.toString()) }
        }
    }

    data class MatrixVal(val rows: List<List<Double>>) : ToolTypedValue() {
        override val type = ToolFieldType.MATRIX
        override fun estimateBytes(): Int = rows.sumOf { it.size * 8 + 4 } + 4
        override fun toJsonValue(): Any = JSONArray().apply {
            rows.forEach { row ->
                put(JSONArray().apply { row.forEach { put(if (it.isFinite()) it else it.toString()) } })
            }
        }
    }

    data class ObjectVal(val fields: Map<String, ToolTypedValue>) : ToolTypedValue() {
        override val type = ToolFieldType.OBJECT
        override fun estimateBytes(): Int = fields.entries.sumOf { (k, v) ->
            k.toByteArray(Charsets.UTF_8).size + v.estimateBytes()
        }
        override fun toJsonValue(): Any = JSONObject().apply {
            fields.forEach { (k, v) -> put(k, v.toJsonValue()) }
        }
    }
}

data class ToolFieldSpec(
    val name: String,
    val type: ToolFieldType,
    val required: Boolean = true,
    val description: String = "",
    val allowedEnumValues: Set<String> = emptySet(),
    val maxLength: Int = 8_192,
    val maxItems: Int = 5_000,
    val minNumber: Double? = null,
    val maxNumber: Double? = null,
)

data class ToolSchema(
    val fields: List<ToolFieldSpec>,
    val allowAdditionalFields: Boolean = false,
) {
    fun validate(payload: Map<String, ToolTypedValue>): SchemaValidationReport {
        val errors = mutableListOf<String>()
        val limitErrors = mutableListOf<String>()
        val byName = fields.associateBy { it.name }

        fields.filter { it.required }.forEach { req ->
            if (!payload.containsKey(req.name)) {
                errors.add("Missing required field '${req.name}'.")
            }
        }

        if (!allowAdditionalFields) {
            payload.keys.filter { it !in byName }.forEach { unknown ->
                errors.add("Unexpected field '$unknown' is not permitted by schema.")
            }
        }

        payload.forEach { (name, value) ->
            val spec = byName[name] ?: return@forEach
            if (value.type != spec.type) {
                errors.add("Field '$name' expected ${spec.type.key} but received ${value.type.key}.")
                return@forEach
            }
            when (value) {
                is ToolTypedValue.StringVal -> {
                    if (value.value.length > spec.maxLength) {
                        limitErrors.add("Field '$name' length ${value.value.length} exceeds limit ${spec.maxLength}.")
                    }
                    if (spec.allowedEnumValues.isNotEmpty() && value.value !in spec.allowedEnumValues) {
                        errors.add("Field '$name' value '${value.value}' is not in allowed set ${spec.allowedEnumValues}.")
                    }
                }
                is ToolTypedValue.NumberVal -> {
                    if (!value.value.isFinite()) {
                        errors.add("Field '$name' must be a finite number.")
                    }
                    spec.minNumber?.let { if (value.value < it) errors.add("Field '$name' below minimum $it.") }
                    spec.maxNumber?.let { if (value.value > it) errors.add("Field '$name' above maximum $it.") }
                }
                is ToolTypedValue.IntVal -> {
                    spec.minNumber?.let { if (value.value.toDouble() < it) errors.add("Field '$name' below minimum $it.") }
                    spec.maxNumber?.let { if (value.value.toDouble() > it) errors.add("Field '$name' above maximum $it.") }
                }
                is ToolTypedValue.StringListVal -> {
                    if (value.values.size > spec.maxItems) {
                        limitErrors.add("Field '$name' item count ${value.values.size} exceeds limit ${spec.maxItems}.")
                    }
                    value.values.forEachIndexed { idx, s ->
                        if (s.length > spec.maxLength) {
                            limitErrors.add("Field '$name[$idx]' length exceeds limit ${spec.maxLength}.")
                        }
                    }
                }
                is ToolTypedValue.NumberListVal -> {
                    if (value.values.size > spec.maxItems) {
                        limitErrors.add("Field '$name' item count ${value.values.size} exceeds limit ${spec.maxItems}.")
                    }
                    if (value.values.any { !it.isFinite() }) {
                        errors.add("Field '$name' contains non-finite numeric entry.")
                    }
                }
                is ToolTypedValue.MatrixVal -> {
                    val cellCount = value.rows.sumOf { it.size }
                    if (cellCount > spec.maxItems) {
                        limitErrors.add("Matrix '$name' cell count $cellCount exceeds limit ${spec.maxItems}.")
                    }
                    if (value.rows.isEmpty()) {
                        errors.add("Matrix '$name' must not be empty.")
                    } else {
                        val width = value.rows.first().size
                        if (width == 0 || value.rows.any { it.size != width }) {
                            errors.add("Matrix '$name' rows must all be non-empty and uniform length.")
                        }
                    }
                    if (value.rows.any { r -> r.any { !it.isFinite() } }) {
                        errors.add("Matrix '$name' contains non-finite numeric entry.")
                    }
                }
                is ToolTypedValue.BoolVal,
                is ToolTypedValue.ObjectVal -> Unit
            }
        }

        return SchemaValidationReport(
            isValid = errors.isEmpty() && limitErrors.isEmpty(),
            schemaErrors = errors,
            resourceLimitErrors = limitErrors,
        )
    }
}

data class SchemaValidationReport(
    val isValid: Boolean,
    val schemaErrors: List<String> = emptyList(),
    val resourceLimitErrors: List<String> = emptyList(),
)

data class ToolResourceLimits(
    val maxInputBytes: Int = 64 * 1024,
    val maxOutputBytes: Int = 128 * 1024,
    val maxItemsOrCells: Int = 5_000,
    val maxNestingDepth: Int = 32,
)

data class ToolExecutionRequirements(
    val timeoutMs: Long = 3_000L,
    val maxRetries: Int = 0,
    val isRetrySafe: Boolean = false,
    val retryableStatuses: Set<ToolExecutionStatus> = emptySet(),
    val requiredPermissions: Set<ToolPermission> = setOf(ToolPermission.PURE_COMPUTATION),
    val resourceLimits: ToolResourceLimits = ToolResourceLimits(),
    val supportsCancellation: Boolean = true,
)

data class ToolDescriptor(
    val id: String,
    val name: String,
    val description: String,
    val category: ToolCategory,
    val version: String,
    val availability: ToolAvailability,
    val unavailableReason: String = "",
    val inputSchema: ToolSchema,
    val outputContract: ToolSchema,
    val requirements: ToolExecutionRequirements = ToolExecutionRequirements(),
)

class CancellationToken {
    @Volatile
    private var cancelled: Boolean = false
    @Volatile
    private var reason: String? = null

    fun cancel(reason: String = "Cancelled by caller") {
        this.reason = reason
        this.cancelled = true
    }

    fun isCancelled(): Boolean = cancelled
    fun cancellationReason(): String? = reason
}

data class ToolExecutionContext(
    val callerId: String = "orchestrator",
    val grantedPermissions: Set<ToolPermission> = setOf(
        ToolPermission.PURE_COMPUTATION,
        ToolPermission.READ_STRUCTURED_INPUT,
    ),
    val cancellationToken: CancellationToken = CancellationToken(),
    val traceId: String = "",
    val treatOutputsAsUntrusted: Boolean = true,
)

data class ToolInvocationRequest(
    val callId: String,
    val toolId: String,
    val inputs: Map<String, ToolTypedValue>,
    val timeoutOverrideMs: Long? = null,
    val maxAttemptsOverride: Int? = null,
)

data class ToolProvenance(
    val callId: String,
    val toolId: String,
    val toolVersion: String,
    val category: ToolCategory,
    val executedActually: Boolean,
    val attemptCount: Int,
    val durationMs: Long,
    val parallelGroup: Int = 0,
    val upstreamCallIds: List<String> = emptyList(),
    val traceId: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("callId", callId)
        put("toolId", toolId)
        put("toolVersion", toolVersion)
        put("category", category.key)
        put("executedActually", executedActually)
        put("attemptCount", attemptCount)
        put("durationMs", durationMs)
        put("parallelGroup", parallelGroup)
        put("upstreamCallIds", JSONArray(upstreamCallIds))
        put("traceId", traceId)
    }
}

data class ToolExecutionResult(
    val callId: String,
    val toolId: String,
    val status: ToolExecutionStatus,
    val outputs: Map<String, ToolTypedValue> = emptyMap(),
    val summary: String = "",
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val warnings: List<String> = emptyList(),
    val provenance: ToolProvenance,
) {
    val isSuccess: Boolean get() = status == ToolExecutionStatus.SUCCESS || status == ToolExecutionStatus.PARTIAL_SUCCESS

    fun toJson(): JSONObject = JSONObject().apply {
        put("callId", callId)
        put("toolId", toolId)
        put("status", status.key)
        put("summary", summary)
        if (errorCode != null) put("errorCode", errorCode)
        if (errorMessage != null) put("errorMessage", errorMessage)
        put("warnings", JSONArray(warnings))
        put(
            "outputs",
            JSONObject().apply {
                outputs.forEach { (k, v) -> put(k, v.toJsonValue()) }
            }
        )
        put("provenance", provenance.toJson())
    }
}

interface RegisteredTool {
    val descriptor: ToolDescriptor

    fun execute(
        request: ToolInvocationRequest,
        context: ToolExecutionContext,
    ): ToolExecutionResult
}
