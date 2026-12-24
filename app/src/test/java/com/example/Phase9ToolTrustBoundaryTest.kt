package com.example

import com.example.data.SolvedQuestion
import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.AutonomousDecisionEngine
import com.example.orchestrator.CapabilityExecutionResult
import com.example.orchestrator.CapabilityStatus
import com.example.orchestrator.OrchestrationResult
import com.example.orchestrator.ProblemInput
import com.example.pipeline.GenerationContextBuilder
import com.example.tools.ToolCategory
import com.example.tools.ToolExecutionStatus
import com.example.tools.ToolIds
import com.example.tools.ToolProvenance
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Deterministic trust-boundary audit tests verifying that only actually-executed, successful,
 * schema-validated, VERIFIED tool outputs reach Gemini under `verifiedToolOutputs`, while
 * INVALID, TIMEOUT, PERMISSION_DENIED, EXECUTION_ERROR, PARTIAL_SUCCESS, malformed, unmatched,
 * and TOOL_UNAVAILABLE records are quarantined honestly without silently disappearing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase9ToolTrustBoundaryTest {

    private fun baseOrchestration(problemText: String, questionType: String = "mathematics"): OrchestrationResult =
        AutonomousDecisionEngine().orchestrate(
            ProblemInput(
                questionNumber = "Q1",
                problemText = problemText,
                questionTypeHint = questionType,
            )
        )

    private fun provenanceFor(
        toolId: String = ToolIds.NUMERICAL_COMPUTATION,
        callId: String = "call_1",
        executedActually: Boolean = true,
        attemptCount: Int = 1,
        durationMs: Long = 12L,
    ): ToolProvenance = ToolProvenance(
        callId = callId,
        toolId = toolId,
        toolVersion = "1.0.0",
        category = ToolCategory.NUMERICAL,
        executedActually = executedActually,
        attemptCount = attemptCount,
        durationMs = durationMs,
    )

    private fun withCapabilityResult(
        base: OrchestrationResult,
        capResult: CapabilityExecutionResult,
        extraProvenance: List<ToolProvenance> = capResult.toolProvenance,
    ): OrchestrationResult = base.copy(
        capabilityResults = mapOf(capResult.capabilityId to capResult),
        toolProvenance = extraProvenance,
    )

    @Test
    fun trust01_successfulValidatedToolOutput_reachesGeminiWithFullProvenance() {
        val orch = baseOrchestration("Evaluate 12 * 8 + 4.")
        val q = SolvedQuestion(number = "Q1", questionText = "Evaluate 12 * 8 + 4.", finalAnswer = "100")
        val guidance = GenerationContextBuilder.buildQuestionGuidance(0, q, orch, visualResult = null)

        assertTrue(guidance.executedTools.isNotEmpty())
        val tool = guidance.executedTools.first { it.toolId == ToolIds.NUMERICAL_COMPUTATION }
        assertTrue(tool.executedActually)
        assertTrue(tool.executionCompletedSuccessfully)
        assertTrue(tool.outputSchemaValidated)
        assertEquals("VERIFIED", tool.validationStatus)
        assertTrue(tool.trustedForGenerationContext)
        assertEquals("success", tool.status)
        assertTrue(tool.callId.isNotBlank())
        assertTrue(tool.toolVersion.isNotBlank())
        assertEquals("100", tool.keyNumericValues["result"])

        val json = guidance.toJsonObject()
        val verifiedArr = json.getJSONArray("verifiedToolOutputs")
        assertEquals(1, verifiedArr.length())
        val item = verifiedArr.getJSONObject(0)
        assertEquals(true, item.getBoolean("trustedAsEvidence"))
        assertEquals(true, item.getBoolean("executedActually"))
        assertEquals(true, item.getBoolean("executionSucceeded"))
        assertEquals(true, item.getBoolean("schemaValidated"))
        assertEquals("VERIFIED", item.getString("validationStatus"))
        assertEquals("100", item.getJSONObject("keyValues").getString("result"))
        assertFalse(json.has("failedOrUntrustedTools"))
    }

    @Test
    fun trust02_invalidValidationOrMalformedOutput_neverPassedAsTrustedValue() {
        val base = baseOrchestration("Evaluate 12 * 8 + 4.")
        val invalidCap = CapabilityExecutionResult(
            requestId = "r_inv",
            capabilityId = "cap_num",
            status = CapabilityStatus.SUCCEEDED,
            outputs = mapOf("validationStatus" to "INVALID"),
            keyNumericValues = mapOf("result" to "999"),
            summary = "Contradictory result 999",
            toolProvenance = listOf(provenanceFor(callId = "c_inv")),
            toolStatuses = mapOf(ToolIds.NUMERICAL_COMPUTATION to ToolExecutionStatus.SUCCESS),
        )
        val q = SolvedQuestion(number = "Q1", questionText = "Evaluate 12 * 8 + 4.", finalAnswer = "100")
        val guidanceInvalid = GenerationContextBuilder.buildQuestionGuidance(
            0, q, withCapabilityResult(base, invalidCap), visualResult = null
        )
        assertTrue(guidanceInvalid.executedTools.isEmpty())
        assertEquals(1, guidanceInvalid.failedOrUntrustedTools.size)
        val jsonInvalid = guidanceInvalid.toJsonObject()
        assertFalse(jsonInvalid.has("verifiedToolOutputs"))
        assertFalse(jsonInvalid.toString().contains("\"999\""))
        assertTrue(guidanceInvalid.unresolvedLimitations.any { it.contains("INVALID") })

        // Malformed NaN / Infinity numeric values rejected even if status says SUCCESS + VERIFIED
        val nanCap = CapabilityExecutionResult(
            requestId = "r_nan",
            capabilityId = "cap_num",
            status = CapabilityStatus.SUCCEEDED,
            outputs = mapOf("validationStatus" to "VERIFIED"),
            keyNumericValues = mapOf("result" to "NaN"),
            summary = "NaN value",
            toolProvenance = listOf(provenanceFor(callId = "c_nan")),
            toolStatuses = mapOf(ToolIds.NUMERICAL_COMPUTATION to ToolExecutionStatus.SUCCESS),
        )
        val guidanceNan = GenerationContextBuilder.buildQuestionGuidance(
            0, q, withCapabilityResult(base, nanCap), visualResult = null
        )
        assertTrue(guidanceNan.executedTools.isEmpty())
        assertEquals(1, guidanceNan.failedOrUntrustedTools.size)
        assertFalse(guidanceNan.failedOrUntrustedTools.single().outputSchemaValidated)
        assertFalse(guidanceNan.failedOrUntrustedTools.single().trustedForGenerationContext)
    }

    @Test
    fun trust03_timeoutPermissionDeniedAndExecutionError_quarantinedAndPreservedAsLimitations() {
        val base = baseOrchestration("Evaluate 12 * 8 + 4.")
        val q = SolvedQuestion(number = "Q1", questionText = "Evaluate 12 * 8 + 4.", finalAnswer = "100")

        val failureCases = listOf(
            ToolExecutionStatus.TIMEOUT to CapabilityStatus.TIMEOUT,
            ToolExecutionStatus.PERMISSION_DENIED to CapabilityStatus.FAILED,
            ToolExecutionStatus.EXECUTION_ERROR to CapabilityStatus.FAILED,
            ToolExecutionStatus.INVALID_INPUT to CapabilityStatus.FAILED,
            ToolExecutionStatus.RESOURCE_LIMIT_EXCEEDED to CapabilityStatus.FAILED,
            ToolExecutionStatus.PARTIAL_SUCCESS to CapabilityStatus.SUCCEEDED,
        )

        failureCases.forEach { (toolStatus, capStatus) ->
            val capRes = CapabilityExecutionResult(
                requestId = "r_${toolStatus.key}",
                capabilityId = "cap_num",
                status = capStatus,
                outputs = mapOf("validationStatus" to "VERIFIED"), // Even if misleadingly stamped VERIFIED
                keyNumericValues = mapOf("result" to "777"),
                summary = "Failure case ${toolStatus.key}",
                errorReason = "Simulated ${toolStatus.key}",
                toolProvenance = listOf(
                    provenanceFor(
                        callId = "c_${toolStatus.key}",
                        executedActually = toolStatus != ToolExecutionStatus.PERMISSION_DENIED &&
                            toolStatus != ToolExecutionStatus.INVALID_INPUT,
                    )
                ),
                toolStatuses = mapOf(ToolIds.NUMERICAL_COMPUTATION to toolStatus),
            )
            val guidance = GenerationContextBuilder.buildQuestionGuidance(
                0, q, withCapabilityResult(base, capRes), visualResult = null
            )
            assertTrue("Must NOT trust ${toolStatus.key}", guidance.executedTools.isEmpty())
            assertEquals("Must preserve ${toolStatus.key}", 1, guidance.failedOrUntrustedTools.size)
            val quarantined = guidance.failedOrUntrustedTools.single()
            assertFalse(quarantined.trustedForGenerationContext)
            assertTrue(quarantined.keyNumericValues.isEmpty())
            assertEquals(toolStatus.key, quarantined.status)

            val json = guidance.toJsonObject()
            assertFalse("No verifiedToolOutputs for ${toolStatus.key}", json.has("verifiedToolOutputs"))
            assertTrue("failedOrUntrustedTools must be present for ${toolStatus.key}", json.has("failedOrUntrustedTools"))
            val badItem = json.getJSONArray("failedOrUntrustedTools").getJSONObject(0)
            assertEquals(false, badItem.getBoolean("trustedAsEvidence"))
            assertFalse(badItem.has("keyValues"))
            assertFalse("Untrusted value 777 must not leak", json.toString().contains("\"777\""))
            assertTrue(
                "Limitation must remain visible for ${toolStatus.key}",
                guidance.unresolvedLimitations.any { it.contains(toolStatus.key) }
            )
        }
    }

    @Test
    fun trust04_unavailableTool_notClaimedExecuted_andPreservedInLimitations() {
        val base = baseOrchestration("Evaluate the derivative symbolically of x^3 + 2x.")
        val unavailCap = CapabilityExecutionResult(
            requestId = "r_sym",
            capabilityId = "cap_symbolic",
            status = CapabilityStatus.NOT_AVAILABLE,
            summary = "Symbolic CAS unavailable.",
            toolProvenance = listOf(provenanceFor(toolId = ToolIds.SYMBOLIC_MATHEMATICS, executedActually = false)),
            toolStatuses = mapOf(ToolIds.SYMBOLIC_MATHEMATICS to ToolExecutionStatus.TOOL_UNAVAILABLE),
        )
        val q = SolvedQuestion(number = "Q1", questionText = "Differentiate x^3 + 2x.", finalAnswer = "3x^2 + 2")
        val guidance = GenerationContextBuilder.buildQuestionGuidance(
            0, q, withCapabilityResult(base, unavailCap), visualResult = null
        )

        assertTrue(guidance.executedTools.isEmpty())
        assertTrue(guidance.unavailableTools.contains(ToolIds.SYMBOLIC_MATHEMATICS))
        assertTrue(guidance.unresolvedLimitations.any {
            it.contains(ToolIds.SYMBOLIC_MATHEMATICS) && it.contains("did NOT execute")
        })
        val json = guidance.toJsonObject()
        assertFalse(json.has("verifiedToolOutputs"))
        assertTrue(json.getJSONArray("unavailableTools").toString().contains(ToolIds.SYMBOLIC_MATHEMATICS))
    }

    @Test
    fun trust05_unmatchedProvenanceWithoutStatus_neverPromotedToSuccess() {
        val base = baseOrchestration("Evaluate 12 * 8 + 4.")
        val q = SolvedQuestion(number = "Q1", questionText = "Evaluate 12 * 8 + 4.", finalAnswer = "100")
        val orphanProv = base.copy(
            capabilityResults = emptyMap(),
            toolProvenance = listOf(provenanceFor(callId = "c_orphan", executedActually = true)),
        )
        val guidance = GenerationContextBuilder.buildQuestionGuidance(0, q, orphanProv, visualResult = null)
        assertTrue(guidance.executedTools.isEmpty())
        assertEquals(1, guidance.failedOrUntrustedTools.size)
        assertEquals("unknown", guidance.failedOrUntrustedTools.single().status)
        assertEquals("UNKNOWN", guidance.failedOrUntrustedTools.single().validationStatus)
        assertFalse(guidance.failedOrUntrustedTools.single().trustedForGenerationContext)
    }

    @Test
    fun trust06_directConceptualQuestion_stillSkipsGuidedGeminiCall() {
        val orch = baseOrchestration(
            "Explain what encapsulation means in object-oriented design.",
            questionType = "theoretical",
        )
        val q = SolvedQuestion(
            number = "Q1",
            questionType = "theoretical",
            questionText = "Explain what encapsulation means in object-oriented design.",
            finalAnswer = "Hiding internal state behind a controlled interface.",
        )
        val guidance = GenerationContextBuilder.buildQuestionGuidance(0, q, orch, visualResult = null)
        val bundle = GenerationContextBuilder.buildBundle(listOf(guidance))
        assertFalse(bundle.shouldInvokeGuidedPass)
        assertEquals("direct_single_pass_sufficient", bundle.triggerSummary)
        assertTrue(guidance.executedTools.isEmpty())
        assertTrue(guidance.failedOrUntrustedTools.isEmpty())
        assertTrue(guidance.unavailableTools.isEmpty())

        // Prompt instruction explicitly enforces trust rules
        val prompt = bundle.toPromptInstruction("Respond in English.")
        assertTrue(prompt.contains("verifiedToolOutputs"))
        assertTrue(prompt.contains("failedOrUntrustedTools"))
        assertTrue(prompt.contains("trustedAsEvidence: false"))
    }
}
