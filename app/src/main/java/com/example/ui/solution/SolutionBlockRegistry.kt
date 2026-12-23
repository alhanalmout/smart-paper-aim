package com.example.ui.solution

import androidx.compose.runtime.Composable

/**
 * Contract for rendering a single typed [SolutionBlock].
 * Concrete Compose renderers are registered in the UI phase without modifying this engine.
 */
fun interface SolutionBlockRenderer<in T : SolutionBlock> {
    @Composable
    fun Render(block: T)
}

/**
 * Extensible registry mapping each [SolutionBlock.typeKey] to its Compose renderer.
 * Unregistered or future block types degrade cleanly through the configured fallback renderer.
 */
class SolutionBlockRegistry private constructor(
    private val renderers: Map<String, @Composable (SolutionBlock) -> Unit>,
    private val fallbackRenderer: (@Composable (SolutionBlock) -> Unit)?,
) {
    fun registeredTypes(): Set<String> = renderers.keys

    fun hasRenderer(typeKey: String): Boolean = typeKey in renderers

    @Composable
    fun RenderBlock(
        block: SolutionBlock,
        defaultFallback: @Composable (SolutionBlock) -> Unit = {},
    ) {
        val exact = renderers[block.typeKey]
        when {
            exact != null -> exact(block)
            fallbackRenderer != null -> fallbackRenderer.invoke(block)
            else -> defaultFallback(block)
        }
    }

    class Builder {
        private val renderers = linkedMapOf<String, @Composable (SolutionBlock) -> Unit>()
        private var fallbackRenderer: (@Composable (SolutionBlock) -> Unit)? = null

        @Suppress("UNCHECKED_CAST")
        fun <T : SolutionBlock> register(
            typeKey: String,
            renderer: SolutionBlockRenderer<T>,
        ): Builder = apply {
            renderers[typeKey] = { block ->
                val typed = block as? T
                if (typed != null) {
                    renderer.Render(typed)
                } else {
                    fallbackRenderer?.invoke(block)
                }
            }
        }

        fun setFallback(renderer: @Composable (SolutionBlock) -> Unit): Builder = apply {
            fallbackRenderer = renderer
        }

        fun build(): SolutionBlockRegistry = SolutionBlockRegistry(
            renderers = renderers.toMap(),
            fallbackRenderer = fallbackRenderer,
        )
    }

    companion object {
        fun builder(): Builder = Builder()

        fun empty(): SolutionBlockRegistry = Builder().build()
    }
}
