package com.example

import com.example.diagnostics.DiagnosticsHelper
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsHelperTest {

    @Test
    fun classifyAiError_detectsAppCheck403() {
        val hint = DiagnosticsHelper.classifyAiError("HTTP 403: App Check token invalid")
        assertTrue(hint.contains("App Check", ignoreCase = true))
        assertTrue(hint.contains("Manage debug tokens", ignoreCase = true))
    }

    @Test
    fun classifyAiError_detectsQuota429() {
        val hint = DiagnosticsHelper.classifyAiError("RESOURCE_EXHAUSTED: 429 quota exceeded")
        assertTrue(hint.contains("quota", ignoreCase = true) || hint.contains("429"))
    }

    @Test
    fun classifyAiError_detectsTimeout() {
        val hint = DiagnosticsHelper.classifyAiError("Request timed out after 35000ms")
        assertTrue(hint.contains("timed out", ignoreCase = true))
    }

    @Test
    fun classifyAiError_detectsNetworkOffline() {
        val hint = DiagnosticsHelper.classifyAiError("Unable to resolve host firebasevertexai.googleapis.com")
        assertTrue(hint.contains("internet", ignoreCase = true))
    }

    @Test
    fun classifyAppCheckError_detectsAttestationFailure() {
        val hint = DiagnosticsHelper.classifyAppCheckError("403 attestation failed")
        assertTrue(hint.contains("Manage debug tokens", ignoreCase = true))
    }

    @Test
    fun classifyAppCheckError_detectsOffline() {
        val hint = DiagnosticsHelper.classifyAppCheckError("UnknownHostException: offline")
        assertTrue(hint.contains("internet", ignoreCase = true))
    }
}
