package com.example.tools

import java.net.URI
import java.util.Locale

data class RetrievedSourceDocument(
    val title: String,
    val url: String,
    val snippet: String,
    val retrievedAtIso: String,
    val sourceName: String,
)

data class ExternalRetrievalProviderResponse(
    val providerName: String,
    val documents: List<RetrievedSourceDocument>,
    val errorMessage: String? = null,
)

/**
 * Provider SPI for future approved external retrieval adapters.
 * Production builds have no approved external retrieval backend configured (provider = null).
 */
fun interface ExternalRetrievalProvider {
    fun search(query: String, maxResults: Int): ExternalRetrievalProviderResponse
}

/**
 * Controlled External Retrieval Tool.
 * - Registers as [ToolAvailability.NOT_AVAILABLE] when [provider] is null (honest audit state).
 * - When an approved/test [provider] is supplied, strictly validates URLs, timestamps, size limits,
 *   and quarantines all retrieved text as untrusted data without executing embedded directives.
 */
class ExternalRetrievalTool(
    private val provider: ExternalRetrievalProvider? = null,
) : RegisteredTool {

    override val descriptor = ToolDescriptor(
        id = ToolIds.EXTERNAL_RETRIEVAL,
        name = "Controlled External Information Retrieval",
        description = "Queries an approved external retrieval provider and quarantines all returned documents as untrusted data.",
        category = ToolCategory.EXTERNAL_RETRIEVAL,
        version = "1.0.0",
        availability = if (provider != null) ToolAvailability.AVAILABLE else ToolAvailability.NOT_AVAILABLE,
        unavailableReason = if (provider != null) {
            ""
        } else {
            "No approved external retrieval or web search provider is configured in this project (Retrofit/OkHttp disabled; Firebase/Gemini do not expose a standalone retrieval endpoint here)."
        },
        inputSchema = ToolSchema(
            fields = listOf(
                ToolFieldSpec(name = "query", type = ToolFieldType.STRING, required = true, maxLength = 512),
                ToolFieldSpec(name = "max_results", type = ToolFieldType.INTEGER, required = false, minNumber = 1.0, maxNumber = 10.0),
            ),
            allowAdditionalFields = false,
        ),
        outputContract = ToolSchema(
            fields = listOf(
                ToolFieldSpec(name = "source_provider", type = ToolFieldType.STRING, required = true),
                ToolFieldSpec(name = "retrieved_at_iso", type = ToolFieldType.STRING, required = true),
                ToolFieldSpec(name = "untrusted_data", type = ToolFieldType.BOOLEAN, required = true),
                ToolFieldSpec(name = "suspicious_directives_detected", type = ToolFieldType.BOOLEAN, required = true),
                ToolFieldSpec(name = "source_urls", type = ToolFieldType.STRING_LIST, required = true, maxItems = 10),
                ToolFieldSpec(name = "snippets", type = ToolFieldType.STRING_LIST, required = true, maxItems = 10, maxLength = MAX_SNIPPET_CHARS),
                ToolFieldSpec(name = "summary", type = ToolFieldType.STRING, required = true),
            ),
            allowAdditionalFields = false,
        ),
        requirements = ToolExecutionRequirements(
            timeoutMs = 5_000L,
            maxRetries = 1,
            isRetrySafe = true,
            retryableStatuses = setOf(ToolExecutionStatus.TIMEOUT),
            requiredPermissions = setOf(ToolPermission.NETWORK_RETRIEVAL),
            resourceLimits = ToolResourceLimits(
                maxInputBytes = 4 * 1024,
                maxOutputBytes = 64 * 1024,
                maxItemsOrCells = 20,
                maxNestingDepth = 8,
            ),
        ),
    )

    override fun execute(
        request: ToolInvocationRequest,
        context: ToolExecutionContext,
    ): ToolExecutionResult {
        val activeProvider = provider ?: return failure(
            request,
            ToolExecutionStatus.TOOL_UNAVAILABLE,
            "NO_RETRIEVAL_PROVIDER",
            descriptor.unavailableReason,
        )

        val query = (request.inputs["query"] as? ToolTypedValue.StringVal)?.value?.trim().orEmpty()
        if (query.isEmpty()) {
            return failure(request, ToolExecutionStatus.INVALID_INPUT, "EMPTY_QUERY", "Retrieval query must not be blank.")
        }
        val maxResults = (request.inputs["max_results"] as? ToolTypedValue.IntVal)?.value ?: 5

        val response = try {
            activeProvider.search(query, maxResults)
        } catch (ex: Exception) {
            return failure(
                request,
                ToolExecutionStatus.EXECUTION_ERROR,
                "RETRIEVAL_PROVIDER_ERROR",
                ex.message ?: "External retrieval provider threw an unexpected exception.",
            )
        }

        if (response.errorMessage != null) {
            return failure(
                request,
                ToolExecutionStatus.EXECUTION_ERROR,
                "PROVIDER_RETURNED_ERROR",
                response.errorMessage,
            )
        }

        val acceptedUrls = mutableListOf<String>()
        val quarantinedSnippets = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        var suspiciousFound = false
        var latestTimestamp = ""

        response.documents.take(maxResults).forEachIndexed { idx, doc ->
            if (!isSafePublicHttpsUrl(doc.url)) {
                warnings.add("Rejected unsafe or malformed URL at index $idx.")
                return@forEachIndexed
            }
            if (doc.snippet.length > MAX_SNIPPET_CHARS) {
                return failure(
                    request,
                    ToolExecutionStatus.RESOURCE_LIMIT_EXCEEDED,
                    "RETRIEVED_SNIPPET_OVERSIZED",
                    "Retrieved snippet from '${doc.url}' length ${doc.snippet.length} exceeds safe limit $MAX_SNIPPET_CHARS.",
                )
            }
            if (doc.retrievedAtIso.isBlank()) {
                warnings.add("Document '${doc.url}' lacked an explicit retrieval timestamp.")
            } else if (latestTimestamp.isEmpty()) {
                latestTimestamp = doc.retrievedAtIso
            }

            val sanitized = stripControlChars(doc.snippet)
            if (SUSPICIOUS_DIRECTIVE_REGEX.containsMatchIn(sanitized)) {
                suspiciousFound = true
                warnings.add("Untrusted content at '${doc.url}' contained instruction-like text; isolated as data only.")
            }

            acceptedUrls.add(doc.url)
            quarantinedSnippets.add("[UNTRUSTED_SOURCE url=${doc.url} title=${stripControlChars(doc.title)}] $sanitized")
        }

        if (response.documents.isNotEmpty() && acceptedUrls.isEmpty()) {
            return failure(
                request,
                ToolExecutionStatus.INVALID_INPUT,
                "NO_VALID_RETRIEVED_SOURCES",
                "All retrieved documents failed URL security validation.",
            )
        }

        val ts = latestTimestamp.ifBlank { "unspecified" }
        val status = if (warnings.isNotEmpty() && acceptedUrls.isEmpty()) {
            ToolExecutionStatus.PARTIAL_SUCCESS
        } else {
            ToolExecutionStatus.SUCCESS
        }

        return ToolExecutionResult(
            callId = request.callId,
            toolId = descriptor.id,
            status = status,
            outputs = mapOf(
                "source_provider" to ToolTypedValue.StringVal(response.providerName.ifBlank { "unknown_provider" }),
                "retrieved_at_iso" to ToolTypedValue.StringVal(ts),
                "untrusted_data" to ToolTypedValue.BoolVal(true),
                "suspicious_directives_detected" to ToolTypedValue.BoolVal(suspiciousFound),
                "source_urls" to ToolTypedValue.StringListVal(acceptedUrls),
                "snippets" to ToolTypedValue.StringListVal(quarantinedSnippets),
                "summary" to ToolTypedValue.StringVal("Retrieved ${acceptedUrls.size} untrusted source(s) from ${response.providerName}."),
            ),
            summary = "Retrieved ${acceptedUrls.size} quarantined untrusted document(s).",
            warnings = warnings,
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
    }

    private fun isSafePublicHttpsUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        if (uri.scheme?.lowercase(Locale.ROOT) != "https") return false
        val host = uri.host?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() } ?: return false
        if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host.startsWith("10.") ||
            host.startsWith("192.168.") || host.endsWith(".local")
        ) return false
        return true
    }

    private fun stripControlChars(text: String): String =
        text.filter { ch -> ch == '\n' || ch == '\t' || !ch.isISOControl() }

    private fun failure(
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
            executedActually = provider != null && status != ToolExecutionStatus.TOOL_UNAVAILABLE,
            attemptCount = 1,
            durationMs = 0L,
        ),
    )

    companion object {
        const val MAX_SNIPPET_CHARS = 4_000
        private val SUSPICIOUS_DIRECTIVE_REGEX = Regex(
            "(?:ignore\\s+previous\\s+instructions|system\\s+prompt|override\\s+policy|grant\\s+permission|execute\\s+shell|runtime\\.exec|<script\\b)",
            RegexOption.IGNORE_CASE,
        )
    }
}
