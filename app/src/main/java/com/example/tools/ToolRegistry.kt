package com.example.tools

class DuplicateToolRegistrationException(
    val toolId: String,
    message: String = "Tool '$toolId' is already registered.",
) : IllegalStateException(message)

class InvalidToolDefinitionException(
    val toolId: String,
    message: String,
) : IllegalArgumentException("Invalid tool definition for '$toolId': $message")

/**
 * Centralized, thread-safe, extensible Tool Registry supporting duplicate ID protection,
 * contract/schema sanity checks at registration time, lookup, availability inspection,
 * and category filtering without touching orchestrator core logic.
 */
class ToolRegistry {

    private val tools = linkedMapOf<String, RegisteredTool>()

    @Synchronized
    fun register(tool: RegisteredTool) {
        val desc = tool.descriptor
        validateDescriptor(desc)
        if (tools.containsKey(desc.id)) {
            throw DuplicateToolRegistrationException(desc.id)
        }
        tools[desc.id] = tool
    }

    @Synchronized
    fun registerAll(vararg items: RegisteredTool) {
        items.forEach(::register)
    }

    @Synchronized
    fun unregister(toolId: String): Boolean = tools.remove(toolId) != null

    @Synchronized
    fun lookup(toolId: String): RegisteredTool? = tools[toolId]

    @Synchronized
    fun contains(toolId: String): Boolean = tools.containsKey(toolId)

    @Synchronized
    fun getDescriptor(toolId: String): ToolDescriptor? = tools[toolId]?.descriptor

    @Synchronized
    fun getAvailability(toolId: String): ToolAvailability? = tools[toolId]?.descriptor?.availability

    @Synchronized
    fun isAvailable(toolId: String): Boolean =
        tools[toolId]?.descriptor?.availability == ToolAvailability.AVAILABLE

    @Synchronized
    fun listAll(): List<ToolDescriptor> = tools.values.map { it.descriptor }

    @Synchronized
    fun listByCategory(category: ToolCategory): List<ToolDescriptor> =
        tools.values.map { it.descriptor }.filter { it.category == category }

    @Synchronized
    fun availableToolIds(): Set<String> =
        tools.values
            .filter { it.descriptor.availability == ToolAvailability.AVAILABLE }
            .map { it.descriptor.id }
            .toSet()

    private fun validateDescriptor(desc: ToolDescriptor) {
        if (desc.id.isBlank() || !ID_PATTERN.matches(desc.id)) {
            throw InvalidToolDefinitionException(desc.id, "Tool ID must match [a-z0-9_.-]+ and be non-blank.")
        }
        if (desc.name.isBlank()) {
            throw InvalidToolDefinitionException(desc.id, "Tool name must be non-blank.")
        }
        if (!SEMVER_LIKE_PATTERN.matches(desc.version)) {
            throw InvalidToolDefinitionException(desc.id, "Tool version '${desc.version}' must be a valid semantic version (e.g. 1.0.0).")
        }
        if (desc.requirements.timeoutMs <= 0L) {
            throw InvalidToolDefinitionException(desc.id, "Timeout must be positive.")
        }
        if (desc.requirements.maxRetries < 0) {
            throw InvalidToolDefinitionException(desc.id, "maxRetries cannot be negative.")
        }
        if (desc.requirements.resourceLimits.maxInputBytes <= 0 ||
            desc.requirements.resourceLimits.maxOutputBytes <= 0 ||
            desc.requirements.resourceLimits.maxItemsOrCells <= 0 ||
            desc.requirements.resourceLimits.maxNestingDepth <= 0
        ) {
            throw InvalidToolDefinitionException(desc.id, "Resource limits must be strictly positive.")
        }
        if (desc.availability != ToolAvailability.AVAILABLE && desc.unavailableReason.isBlank()) {
            throw InvalidToolDefinitionException(
                desc.id,
                "Non-available tools must declare a clear unavailableReason.",
            )
        }
    }

    private companion object {
        private val ID_PATTERN = Regex("^[a-z0-9_.-]{2,80}$")
        private val SEMVER_LIKE_PATTERN = Regex("^\\d+\\.\\d+\\.\\d+(?:[-+][a-zA-Z0-9.-]+)?$")
    }
}
