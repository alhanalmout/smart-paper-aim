package com.example.verification

import java.util.Locale

/**
 * Deterministic structural checks for answer summaries.
 * These checks establish consistency, not factual correctness of model-generated claims.
 */
object AnswerIntegrityValidator {
    enum class Status { CONSISTENT, INCONSISTENT, INSUFFICIENT_DATA }

    data class TrueFalseAudit(
        val status: Status,
        val expectedTrueItems: List<Int> = emptyList(),
        val expectedFalseItems: List<Int> = emptyList(),
        val claimedTrueItems: List<Int> = emptyList(),
        val claimedFalseItems: List<Int> = emptyList(),
        val unparsedStepIndexes: List<Int> = emptyList(),
        val duplicateStepNumbers: List<Int> = emptyList(),
        val unrecognizedFinalAnswer: Boolean = false,
        val issues: List<String> = emptyList(),
    )

    data class McqOption(val label: String, val text: String, val isCorrect: Boolean)

    data class McqAudit(
        val status: Status,
        val selectedLabel: String? = null,
        val expectedLabels: List<String> = emptyList(),
        val issues: List<String> = emptyList(),
    )

    private val numberedStep = Regex("^\\s*(?:Q\\s*)?\\(?(\\d{1,3})\\)?[.):\\-\\s]+")
    private val arrowVerdict = Regex(
        "(?:->|→|←|:|—|–)\\s*\\*{0,2}\\s*(true|false|صح|صحيح|صواب|خطأ|خاطئ)(?=$|[\\s.,;()\\[\\]*—–:\\-])",
        RegexOption.IGNORE_CASE,
    )
    private val leadingVerdict = Regex(
        "^\\s*(?:(?:Q\\s*)?\\(?\\d{1,3}\\)?[.):\\-\\s]+)?\\*{0,2}\\s*(true|false|صح|صحيح|صواب|خطأ|خاطئ)(?=$|[\\s.,;()\\[\\]*—–:\\-])",
        RegexOption.IGNORE_CASE,
    )
    private val finalClause = Regex(
        "(?:^|[\\s,;|(\\[])\\*{0,2}(true|false|صح|صحيح|صواب|خطأ|خاطئ)\\*{0,2}" +
            "(?:\\s*(?:for|في|لـ|items?|are|statements?)?\\s*[:=\\-]\\s*|\\s+(?:for|في)\\s+)" +
            "([0-9]+(?:\\s*-\\s*[0-9]+)?(?:\\s*(?:,|and|و)\\s*[0-9]+(?:\\s*-\\s*[0-9]+)?)*)" +
            "(?=\\s*(?:$|[.;|)\\]\\n]|(?:,|and|و)?\\s*(?:true|false|صح|صحيح|صواب|خطأ|خاطئ)(?:\\s*[:=\\-]|\\s+(?:for|في)\\b)))",
        RegexOption.IGNORE_CASE,
    )
    private val numberOrRange = Regex("(\\d+)(?:\\s*-\\s*(\\d+))?")
    private val optionLabel = Regex("(?i)(?:^|\\b)(?:option\\s*)?\\(?([A-L])\\)?[).:]\\s*")

    fun auditTrueFalse(steps: List<String>, finalAnswer: String): TrueFalseAudit {
        if (steps.isEmpty() || finalAnswer.isBlank()) {
            return TrueFalseAudit(Status.INSUFFICIENT_DATA, issues = listOf("Steps or final answer are missing."))
        }

        val verdicts = linkedMapOf<Int, Boolean>()
        val duplicates = linkedSetOf<Int>()
        val unparsed = mutableListOf<Int>()
        steps.forEachIndexed { index, raw ->
            val step = normalizeDigits(raw.trim())
            val verdictToken = arrowVerdict.find(step)?.groupValues?.getOrNull(1)
                ?: leadingVerdict.find(step)?.groupValues?.getOrNull(1)
            val verdict = verdictToken?.let(::parseVerdict)
            if (verdict == null) {
                unparsed += index + 1
                return@forEachIndexed
            }
            val explicit = numberedStep.find(step)?.groupValues?.getOrNull(1)?.toIntOrNull()
            val number = explicit?.takeIf { it in 1..200 } ?: index + 1
            if (verdicts.containsKey(number)) duplicates += number
            verdicts[number] = verdict
        }

        if (verdicts.isEmpty()) {
            return TrueFalseAudit(
                status = Status.INSUFFICIENT_DATA,
                unparsedStepIndexes = unparsed,
                duplicateStepNumbers = duplicates.sorted(),
                issues = listOf("No numbered True/False verdicts could be extracted from the steps."),
            )
        }

        val normalizedAnswer = normalizeDigits(finalAnswer)
            .replace('،', ',').replace('؛', ';').replace('–', '-').replace('—', '-')
        val claimedTrue = linkedSetOf<Int>()
        val claimedFalse = linkedSetOf<Int>()
        finalClause.findAll(normalizedAnswer).forEach { match ->
            val isTrue = parseVerdict(match.groupValues[1]) ?: return@forEach
            numberOrRange.findAll(match.groupValues[2]).forEach numberLoop@{ numberMatch ->
                val start = numberMatch.groupValues[1].toIntOrNull() ?: return@numberLoop
                val end = numberMatch.groupValues.getOrNull(2)?.takeIf(String::isNotBlank)?.toIntOrNull()
                val numbers = when {
                    end == null -> listOf(start)
                    end >= start && end - start <= 100 -> (start..end).toList()
                    else -> emptyList()
                }.filter { it in 1..200 }
                if (isTrue) claimedTrue.addAll(numbers) else claimedFalse.addAll(numbers)
            }
        }

        if (claimedTrue.isEmpty() && claimedFalse.isEmpty()) {
            return TrueFalseAudit(
                status = Status.INSUFFICIENT_DATA,
                expectedTrueItems = verdicts.filterValues { it }.keys.sorted(),
                expectedFalseItems = verdicts.filterValues { !it }.keys.sorted(),
                unparsedStepIndexes = unparsed,
                duplicateStepNumbers = duplicates.sorted(),
                unrecognizedFinalAnswer = true,
                issues = listOf("The final answer does not contain a recognizable numbered True/False summary."),
            )
        }

        val expectedTrue = verdicts.filterValues { it }.keys.sorted()
        val expectedFalse = verdicts.filterValues { !it }.keys.sorted()
        val actualTrue = claimedTrue.sorted()
        val actualFalse = claimedFalse.sorted()
        val allClaimed = claimedTrue + claimedFalse
        val overlap = claimedTrue.intersect(claimedFalse).sorted()
        val extra = allClaimed.filter { it !in verdicts.keys }.distinct().sorted()
        val trueMismatch = claimedTrue.isNotEmpty() && actualTrue != expectedTrue
        // The False group is the canonical exception list: it must be complete even when
        // the model only prints "True for ...". Otherwise a false item can silently vanish
        // from the final summary while every explicitly listed True item still matches.
        val falseMismatch = actualFalse != expectedFalse
        val issues = buildList {
            if (duplicates.isNotEmpty()) add("Duplicate step numbers: ${duplicates.sorted().joinToString()}.")
            if (unparsed.isNotEmpty()) add("Could not extract a True/False verdict from step(s): ${unparsed.joinToString()}.")
            if (overlap.isNotEmpty()) add("Item(s) appear in both True and False summaries: ${overlap.joinToString()}.")
            if (extra.isNotEmpty()) add("Final answer contains item number(s) absent from the steps: ${extra.joinToString()}.")
            if (trueMismatch) add("True summary mismatch. Expected: ${expectedTrue.joinToString()}.")
            if (falseMismatch) add("False summary mismatch. Expected: ${expectedFalse.joinToString()}.")
        }
        val status = when {
            duplicates.isNotEmpty() || unparsed.isNotEmpty() || overlap.isNotEmpty() || extra.isNotEmpty() || trueMismatch || falseMismatch -> Status.INCONSISTENT
            else -> Status.CONSISTENT
        }
        return TrueFalseAudit(
            status = status,
            expectedTrueItems = expectedTrue,
            expectedFalseItems = expectedFalse,
            claimedTrueItems = actualTrue,
            claimedFalseItems = actualFalse,
            unparsedStepIndexes = unparsed,
            duplicateStepNumbers = duplicates.sorted(),
            issues = issues,
        )
    }

    /**
     * Extracts the explicitly numbered MCQ answer for one block in a multi-question solution.
     * Returns null when the answer cannot be associated unambiguously with that block.
     */
    fun extractIndexedMcqAnswer(finalAnswer: String, zeroBasedIndex: Int): String? {
        if (finalAnswer.isBlank() || zeroBasedIndex < 0) return null
        val questionNumber = zeroBasedIndex + 1
        val pattern = Regex(
            "(?im)(?:^|[\\n;,|])\\s*(?:q(?:uestion)?\\s*)?${questionNumber}\\s*[).:]\\s*(?:option\\s*)?([A-L])\\b"
        )
        val matches = pattern.findAll(finalAnswer).toList()
        if (matches.size != 1) return null
        return "${matches.single().groupValues[1]})"
    }

    /** Checks that a selected MCQ option agrees with the option marked correct in structured data. */
    fun auditMcq(finalAnswer: String, options: List<McqOption>, allowMultipleCorrect: Boolean = false): McqAudit {
        if (finalAnswer.isBlank() || options.isEmpty()) {
            return McqAudit(Status.INSUFFICIENT_DATA, issues = listOf("Final answer or structured MCQ options are missing."))
        }
        val correct = options.filter { it.isCorrect }
        if (correct.isEmpty() || (!allowMultipleCorrect && correct.size != 1)) {
            return McqAudit(
                Status.INSUFFICIENT_DATA,
                expectedLabels = correct.map { it.label },
                issues = listOf("Structured MCQ data does not identify exactly one correct option."),
            )
        }
        val selected = optionLabel.find(finalAnswer)?.groupValues?.getOrNull(1)?.uppercase(Locale.ROOT)
        val selectedOption = selected?.let { label -> options.firstOrNull { it.label.equals(label, true) } }
            ?: options.firstOrNull { normalizeComparable(finalAnswer) == normalizeComparable(it.text) }
        if (selectedOption == null) {
            return McqAudit(
                Status.INSUFFICIENT_DATA,
                expectedLabels = correct.map { it.label },
                issues = listOf("Could not reliably identify the selected MCQ option in the final answer."),
            )
        }
        val expectedLabels = correct.map { it.label.uppercase(Locale.ROOT) }
        return if (selectedOption.isCorrect) {
            McqAudit(Status.CONSISTENT, selectedOption.label, expectedLabels)
        } else {
            McqAudit(
                Status.INCONSISTENT,
                selectedOption.label,
                expectedLabels,
                listOf("Final answer selects ${selectedOption.label}, but structured options mark ${expectedLabels.joinToString()} as correct."),
            )
        }
    }

    /** Apply only to prose. Do not call on code, LaTeX, or raw JSON. */
    fun normalizeProse(text: String): String {
        if (text.isBlank()) return text
        return text
            .replace("\\\"", "\"")
            .replace(Regex("[\\t\\u00A0]+"), " ")
            .replace(Regex("[ ]+([,;:!?])"), "$1")
            .replace(Regex("(\\.{2,})(?=\\S)"), "$1 ")
            .replace(Regex("(?<=[A-Za-z])\\.(?=[A-Za-z])"), ". ")
            .replace(Regex("\\bram\\b", RegexOption.IGNORE_CASE), "RAM")
            .replace(Regex("\\brom\\b", RegexOption.IGNORE_CASE), "ROM")
            .replace(Regex("\\bms[ -]?dos\\b", RegexOption.IGNORE_CASE), "MS-DOS")
            .replace(Regex(" {2,}"), " ")
            .trim()
    }

    private fun normalizeComparable(value: String): String =
        value.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private fun normalizeDigits(value: String): String = buildString(value.length) {
        value.forEach { ch ->
            append(
                when (ch) {
                    in '\u0660'..'\u0669' -> '0' + (ch - '\u0660')
                    in '\u06F0'..'\u06F9' -> '0' + (ch - '\u06F0')
                    else -> ch
                }
            )
        }
    }

    private fun parseVerdict(token: String): Boolean? = when (token.lowercase(Locale.ROOT)) {
        "true", "صح", "صحيح", "صواب" -> true
        "false", "خطأ", "خاطئ" -> false
        else -> null
    }
}
