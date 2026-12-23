package com.example

import com.example.data.DocumentMetadataSnapshot
import com.example.data.FirestoreDocumentBudget
import com.example.data.SolvedQuestion
import com.google.firebase.firestore.FirebaseFirestoreException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FirestoreDocumentBudgetTest {

    @Test
    fun solvedQuestion_legacyDefaultsRemainEmptyAndCompatible() {
        val legacy = SolvedQuestion(
            number = "Q1",
            questionText = "Solve 2x = 6",
            finalAnswer = "x = 3",
            steps = listOf("Divide both sides by 2"),
        )
        assertEquals("", legacy.questionType)
        assertEquals("", legacy.blocksJson)
    }

    @Test
    fun estimateDocumentBytes_countsFullMetadataAndUtf8ArabicBytes() {
        val baseMeta = DocumentMetadataSnapshot(
            sessionId = "SESSION1",
            authorUid = "uid_123",
            deviceLabel = "Tab A7",
            memberUids = listOf("uid_123"),
            imageHash = "ABCDEF1234567890",
            source = "CAMERA_AUTO",
            status = "SOLVED",
            subject = "Math",
            language = "ARABIC",
            title = "اختبار الرياضيات",
        )
        val asciiQ = listOf(SolvedQuestion(number = "Q1", questionText = "a".repeat(100)))
        val arabicQ = listOf(SolvedQuestion(number = "Q1", questionText = "أ".repeat(100)))

        val asciiBytes = FirestoreDocumentBudget.estimateDocumentBytes(baseMeta, asciiQ)
        val arabicBytes = FirestoreDocumentBudget.estimateDocumentBytes(baseMeta, arabicQ)
        val biggerMetaBytes = FirestoreDocumentBudget.estimateDocumentBytes(
            baseMeta.copy(memberUids = List(10) { "uid_member_$it" }, localImagePath = "/data/user/0/app/files/captures/paper.jpg"),
            asciiQ
        )

        assertTrue("Arabic UTF-8 should exceed ASCII byte count", arabicBytes > asciiBytes)
        assertEquals(100, arabicBytes - asciiBytes)
        assertTrue("Full document metadata must contribute to estimate", biggerMetaBytes > asciiBytes)
    }

    @Test
    fun prepareSolvedPayload_keepsValidJsonWhenWithinSafeBudget() {
        val meta = DocumentMetadataSnapshot.conservativeForUpdate(
            sessionId = "SESS01",
            title = "Physics Worksheet",
            subject = "Physics",
            language = "ENGLISH",
        )
        val prettyJson = """
            [
              {
                "type": "substitution",
                "law": "F = m * a",
                "substitution": "F = 2 * 5",
                "result": "10",
                "unit": "N"
              }
            ]
        """.trimIndent()
        val questions = listOf(
            SolvedQuestion(
                number = "Q1",
                questionText = "Find force",
                finalAnswer = "10 N",
                steps = listOf("Use Newton's second law."),
                questionType = "physics",
                blocksJson = prettyJson,
            )
        )

        val prepared = FirestoreDocumentBudget.prepareSolvedPayload(meta, questions)
        assertEquals(0, prepared.droppedBlocksCount)
        assertFalse(prepared.exceedsHardLimit)
        assertEquals("physics", prepared.questions.single().questionType)
        assertTrue(prepared.questions.single().blocksJson.isNotBlank())
        assertTrue(
            "Valid JSON whitespace should be minified without losing content",
            prepared.questions.single().blocksJson.length < prettyJson.length
        )
        assertTrue(prepared.questions.single().blocksJson.contains("F = m * a"))
    }

    @Test
    fun prepareSolvedPayload_dropsLargestBlocksJsonFirstAndFoldsContentLosslessly() {
        val meta = DocumentMetadataSnapshot(sessionId = "SESS02", title = "Mixed")
        val smallJson = """[{"type":"paragraph","text":"Short explanation."}]"""
        val largeJson = """
            [
              {"type":"formula","latex":"\\int_0^1 x^2 dx = \\frac{1}{3}"},
              {"type":"table","headers":["P","WT"],"rows":[{"cells":["P1","0"]},{"cells":["P2","4"]}]},
              {"type":"paragraph","text":"${"Detailed derivation ".repeat(40)}"}
            ]
        """.trimIndent()

        val questions = listOf(
            SolvedQuestion(
                number = "Q1",
                questionText = "Small Q",
                finalAnswer = "ok",
                steps = listOf("Original small step"),
                questionType = "theory",
                blocksJson = smallJson,
            ),
            SolvedQuestion(
                number = "Q2",
                questionText = "Large Q",
                finalAnswer = "1/3",
                steps = listOf("Initial step"),
                questionType = "mathematics",
                blocksJson = largeJson,
            ),
        )

        val smallOnlyEstimate = FirestoreDocumentBudget.estimateDocumentBytes(
            meta,
            listOf(
                questions[0],
                questions[1].copy(
                    blocksJson = "",
                    steps = questions[1].steps + listOf("\\int_0^1 x^2 dx = \\frac{1}{3}", "P | WT\nP1 | 0\nP2 | 4", "Detailed derivation ".repeat(40).trim())
                )
            )
        )
        val tightSafeLimit = smallOnlyEstimate + 50

        val prepared = FirestoreDocumentBudget.prepareSolvedPayload(
            metadata = meta,
            questions = questions,
            safeLimitBytes = tightSafeLimit,
            hardLimitBytes = FirestoreDocumentBudget.HARD_LIMIT_BYTES,
        )

        assertEquals(1, prepared.droppedBlocksCount)
        assertFalse(prepared.exceedsHardLimit)
        // Small question kept its structured JSON intact.
        assertTrue(prepared.questions[0].blocksJson.isNotBlank())
        // Large question cleared blocksJson WITHOUT losing any content.
        assertEquals("", prepared.questions[1].blocksJson)
        assertEquals("mathematics", prepared.questions[1].questionType)
        val mergedText = prepared.questions[1].steps.joinToString("\n")
        assertTrue(mergedText.contains("Initial step"))
        assertTrue(mergedText.contains("\\int_0^1 x^2 dx = \\frac{1}{3}"))
        assertTrue(mergedText.contains("P1 | 0"))
        assertTrue(mergedText.contains("Detailed derivation ".repeat(40).trim()))
    }

    @Test
    fun prepareSolvedPayload_flagsHardLimitWithoutTruncatingPlainText() {
        val meta = DocumentMetadataSnapshot(sessionId = "SESS03", title = "Huge")
        val hugeStep = "A".repeat(1200)
        val questions = listOf(
            SolvedQuestion(
                number = "Q1",
                questionText = "Huge Q",
                finalAnswer = "Done",
                steps = listOf(hugeStep),
            )
        )

        val prepared = FirestoreDocumentBudget.prepareSolvedPayload(
            metadata = meta,
            questions = questions,
            safeLimitBytes = 500,
            hardLimitBytes = 800,
        )

        assertTrue(prepared.exceedsHardLimit)
        assertEquals(hugeStep, prepared.questions.single().steps.single())
    }

    @Test
    fun dropAllBlocksJsonLosslessly_preservesOriginalAndBlockContent() {
        val meta = DocumentMetadataSnapshot(sessionId = "SESS04", title = "Fallback")
        val questions = listOf(
            SolvedQuestion(
                number = "Q1",
                questionText = "Code Question",
                finalAnswer = "O(n)",
                steps = listOf("Loop once."),
                blocksJson = """[{"type":"code","language":"kotlin","code":"for (i in 0 until n) sum += i"}]""",
            )
        )

        val result = FirestoreDocumentBudget.dropAllBlocksJsonLosslessly(meta, questions)
        assertEquals(1, result.droppedBlocksCount)
        assertEquals("", result.questions.single().blocksJson)
        val combined = result.questions.single().steps.joinToString("\n")
        assertTrue(combined.contains("Loop once."))
        assertTrue(combined.contains("for (i in 0 until n) sum += i"))
    }

    @Test
    fun isDocumentSizeExceededError_matchesOnlySizeInvalidArgument() {
        val sizeErr = FirebaseFirestoreException(
            "INVALID_ARGUMENT: A document cannot be written because it exceeds the maximum size allowed (1048576 bytes).",
            FirebaseFirestoreException.Code.INVALID_ARGUMENT
        )
        val wrappedSizeErr = IllegalStateException("Write failed", sizeErr)
        val unrelatedInvalidArg = FirebaseFirestoreException(
            "INVALID_ARGUMENT: Invalid field name in update mask.",
            FirebaseFirestoreException.Code.INVALID_ARGUMENT
        )
        val networkErr = FirebaseFirestoreException(
            "Service unavailable",
            FirebaseFirestoreException.Code.UNAVAILABLE
        )
        val permissionErr = FirebaseFirestoreException(
            "Missing or insufficient permissions",
            FirebaseFirestoreException.Code.PERMISSION_DENIED
        )
        val authErr = FirebaseFirestoreException(
            "Unauthenticated",
            FirebaseFirestoreException.Code.UNAUTHENTICATED
        )

        assertTrue(FirestoreDocumentBudget.isDocumentSizeExceededError(sizeErr))
        assertTrue(FirestoreDocumentBudget.isDocumentSizeExceededError(wrappedSizeErr))
        assertFalse(FirestoreDocumentBudget.isDocumentSizeExceededError(unrelatedInvalidArg))
        assertFalse(FirestoreDocumentBudget.isDocumentSizeExceededError(networkErr))
        assertFalse(FirestoreDocumentBudget.isDocumentSizeExceededError(permissionErr))
        assertFalse(FirestoreDocumentBudget.isDocumentSizeExceededError(authErr))
        assertFalse(FirestoreDocumentBudget.isDocumentSizeExceededError(RuntimeException("exceeds the maximum size")))
    }
}
