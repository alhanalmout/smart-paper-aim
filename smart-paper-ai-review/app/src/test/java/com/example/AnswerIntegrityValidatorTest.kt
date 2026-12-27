package com.example

import com.example.verification.AnswerIntegrityValidator
import com.example.verification.AnswerIntegrityValidator.McqOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerIntegrityValidatorTest {
    @Test
    fun trueFalseAudit_rejectsContradictoryAndMisgroupedItems() {
        val falseItems = setOf(4, 9, 12, 15, 22)
        val steps = (1..25).map { n -> "$n. Statement $n → ${if (n in falseItems) "False" else "True"}" }
        val audit = AnswerIntegrityValidator.auditTrueFalse(
            steps,
            "True for 1, 2, 4, 9, 12, 15, 22; False for 3, 5, 25.",
        )
        assertEquals(AnswerIntegrityValidator.Status.INCONSISTENT, audit.status)
        assertEquals(listOf(4, 9, 12, 15, 22), audit.expectedFalseItems)
        assertTrue(audit.claimedFalseItems.contains(25))
    }

    @Test
    fun trueFalseAudit_acceptsCompleteFalseOnlySummary() {
        val steps = listOf("1. A → True", "2. B → False", "3. C → True")
        val audit = AnswerIntegrityValidator.auditTrueFalse(steps, "False for 2.")
        assertEquals(AnswerIntegrityValidator.Status.CONSISTENT, audit.status)
    }

    @Test
    fun trueFalseAudit_rejectsFalseItemsOmittedWhenOnlyTrueGroupIsPrinted() {
        val steps = listOf("1. A → True", "2. B → False", "3. C → True")
        val audit = AnswerIntegrityValidator.auditTrueFalse(steps, "True for 1, 3.")
        assertEquals(AnswerIntegrityValidator.Status.INCONSISTENT, audit.status)
        assertTrue(audit.issues.any { it.contains("False summary mismatch") })
    }

    @Test
    fun trueFalseAudit_detectsArabicNumeralsAndRangeMismatch() {
        val steps = listOf(
            "١. A ← صح",
            "٢. B ← خطأ",
            "٣. C ← خطأ",
            "٤. D ← صح",
        )
        val audit = AnswerIntegrityValidator.auditTrueFalse(steps, "خطأ: ٢-٤")
        assertEquals(AnswerIntegrityValidator.Status.INCONSISTENT, audit.status)
        assertEquals(listOf(2, 3), audit.expectedFalseItems)
    }

    @Test
    fun trueFalseAudit_rejectsDuplicateAndUnparsedSteps() {
        val audit = AnswerIntegrityValidator.auditTrueFalse(
            listOf("1. A → True", "1. B → False", "3. C has no verdict"),
            "False for 1.",
        )
        assertEquals(AnswerIntegrityValidator.Status.INCONSISTENT, audit.status)
        assertEquals(listOf(1), audit.duplicateStepNumbers)
        assertFalse(audit.unparsedStepIndexes.isEmpty())
    }

    @Test
    fun mcqAudit_rejectsSelectedOptionWhenDifferentFromStructuredCorrectOption() {
        val audit = AnswerIntegrityValidator.auditMcq(
            "a) Hardware",
            listOf(
                McqOption("A", "Hardware", false),
                McqOption("B", "Software", false),
                McqOption("D", "Operating System", true),
            ),
        )
        assertEquals(AnswerIntegrityValidator.Status.INCONSISTENT, audit.status)
        assertEquals("A", audit.selectedLabel)
    }

    @Test
    fun mcqAudit_acceptsAnswerMatchingStructuredCorrectOption() {
        val audit = AnswerIntegrityValidator.auditMcq(
            "d) Operating System",
            listOf(McqOption("A", "Hardware", false), McqOption("D", "Operating System", true)),
        )
        assertEquals(AnswerIntegrityValidator.Status.CONSISTENT, audit.status)
    }

    @Test
    fun proseNormalizerCleansEscapedQuotesSpacingAndCommonAcronyms() {
        assertEquals(
            "CLI\"command\" has ........ in RAM, ROM, and MS-DOS",
            AnswerIntegrityValidator.normalizeProse("CLI\\\"command\\\" has ........in Ram, Rom, and Ms-Dos"),
        )
    }
}
