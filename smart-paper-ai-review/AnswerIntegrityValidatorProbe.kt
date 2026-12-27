import com.example.verification.AnswerIntegrityValidator
import com.example.verification.AnswerIntegrityValidator.McqOption

fun main() {
    val falseItems = setOf(4, 9, 12, 15, 22)
    val steps = (1..25).map { n -> "$n. Statement $n → ${if (n in falseItems) "False" else "True"}" }
    val badSummary = "True for 1, 2, 4, 9, 12, 15, 22; False for 3, 5, 25."
    val audit = AnswerIntegrityValidator.auditTrueFalse(steps, badSummary)
    check(audit.status == AnswerIntegrityValidator.Status.INCONSISTENT)
    check(audit.claimedFalseItems.contains(25))
    check(audit.claimedTrueItems.containsAll(listOf(4, 9, 12, 15, 22)))

    val goodSummary = "False for 4, 9, 12, 15, 22."
    check(AnswerIntegrityValidator.auditTrueFalse(steps, goodSummary).status == AnswerIntegrityValidator.Status.CONSISTENT)

    val omittedFalse = AnswerIntegrityValidator.auditTrueFalse(
        listOf("1. A → True", "2. B → False", "3. C → True"),
        "False for 2, 3."
    )
    check(omittedFalse.status == AnswerIntegrityValidator.Status.INCONSISTENT)

    val trueOnlyMissingFalse = AnswerIntegrityValidator.auditTrueFalse(
        listOf("1. A → True", "2. B → False", "3. C → True"),
        "True for 1, 3."
    )
    check(trueOnlyMissingFalse.status == AnswerIntegrityValidator.Status.INCONSISTENT)

    val mcq = AnswerIntegrityValidator.auditMcq(
        finalAnswer = "a) Hardware",
        options = listOf(
            McqOption("A", "Hardware", false),
            McqOption("B", "Software", false),
            McqOption("C", "Operating System", true),
        ),
    )
    check(mcq.status == AnswerIntegrityValidator.Status.INCONSISTENT)

    val normalized = AnswerIntegrityValidator.normalizeProse("CLI\\\"command\\\"  has ........in Ram and Ms-Dos")
    check(normalized == "CLI\"command\" has ........ in RAM and MS-DOS") { normalized }
    println("PASS: 6 answer-integrity regression checks")
}
