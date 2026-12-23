package com.example.tools

/**
 * Factory assembling the default Phase 5 [ToolRegistry] with verified feasible tools and
 * honest contracts for deferred/unavailable backends.
 */
object DefaultToolRegistryFactory {

    fun createDefault(
        externalRetrievalProvider: ExternalRetrievalProvider? = null,
    ): ToolRegistry = ToolRegistry().apply {
        register(NumericalComputationTool())
        register(SymbolicMathematicsTool())
        register(ExternalRetrievalTool(externalRetrievalProvider))
        register(CodeExecutionTool())
    }

    fun createWithExtensions(
        vararg customTools: RegisteredTool,
        externalRetrievalProvider: ExternalRetrievalProvider? = null,
    ): ToolRegistry = createDefault(externalRetrievalProvider).apply {
        customTools.forEach(::register)
    }
}
