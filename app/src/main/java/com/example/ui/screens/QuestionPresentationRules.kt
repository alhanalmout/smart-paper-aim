package com.example.ui.screens

import com.example.data.SolvedQuestion
import com.example.ui.solution.ParsedSolution
import com.example.ui.solution.SolutionBlock
import java.util.Locale

enum class QuestionDisplayCategory {
    TRUE_FALSE,
    MCQ,
    ESSAY_OR_TABLE,
    STANDARD,
}

/**
 * Shared presentation rules for Classic UI and Intelligent UI derived from the same
 * [SolvedQuestion] and [ParsedSolution] single source of truth:
 * - Essay / theory / table / truth-table questions expand full steps by default.
 * - True/False and MCQ questions display "<questionNumber>: <answer>" side-by-side in FINAL ANSWER
 *   and keep detailed explanation collapsed by default until the user toggles it.
 */
object QuestionPresentationRules {

    private val TRUE_FALSE_TYPE_KEYS = setOf(
        "true_false", "truefalse", "t_f", "tf", "boolean", "bool", "yes_no",
        "صح_وخطأ", "صواب_وخطأ",
    )
    private val MCQ_TYPE_KEYS = setOf(
        "multiple_choice", "mcq", "choice", "single_choice", "اختيار_من_متعدد",
    )
    private val ESSAY_TYPE_KEYS = setOf(
        "theory", "theoretical", "essay", "conceptual", "descriptive",
        "short_answer", "explanation", "proof", "table", "truth_table",
        "نظري", "مقالي", "سؤال_نظري",
    )

    private val TRUE_FALSE_TEXT_REGEX = Regex(
        """\b(?:true\s+or\s+false|true\s*/\s*false|t\s*/\s*f|state\s+whether.*true)\b|صح\s*(?:أم|أو|و)\s*خطأ|صواب\s*(?:أم|أو|و)\s*خطأ""",
        RegexOption.IGNORE_CASE,
    )
    private val TRUE_FALSE_ANSWER_REGEX = Regex(
        """^(?:(?:q?\d+[.):\s-]+)?(?:true|false|t|f|صح|خطأ|صواب|خاطئ))(?:\s*[.,;:—-].*)?$""",
        RegexOption.IGNORE_CASE,
    )
    private val MCQ_TEXT_REGEX = Regex(
        """\b(?:multiple\s+choice|choose\s+the\s+correct|select\s+the\s+correct|which\s+of\s+the\s+following)\b|اختر\s+الإجابة""",
        RegexOption.IGNORE_CASE,
    )
    private val ESSAY_TEXT_REGEX = Regex(
        """\b(?:explain|define|describe|discuss|compare|contrast|differentiate|list\s+the|write\s+the\s+truth\s+table|truth\s+table|state\s+and\s+explain|justify|prove\s+that|what\s+is\s+meant\s+by)\b|اشرح|عر[ّ']?ف|وضح|قارن|اذكر|اكتب\s+جدول\s+الحقيقة|علل|ناقش""",
        RegexOption.IGNORE_CASE,
    )
    private val META_ANSWER_PLACEHOLDER_REGEX = Regex(
        """(?:provided\s+in\s+(?:the\s+)?steps|shown\s+in\s+(?:the\s+)?(?:steps|table|blocks)|see\s+(?:the\s+)?(?:steps|table|blocks)\s+(?:below|above))""",
        RegexOption.IGNORE_CASE,
    )

    fun classify(
        question: SolvedQuestion,
        parsedSolution: ParsedSolution? = null,
    ): QuestionDisplayCategory {
        val typeNorm = question.questionType.trim().lowercase(Locale.ROOT)
            .replace('-', '_')
            .replace(' ', '_')
        val hasMcqBlock = parsedSolution?.blocks?.any { it is SolutionBlock.Mcq } == true
        val hasStructuredTableOrChart = parsedSolution?.blocks?.any {
            it is SolutionBlock.Table || it is SolutionBlock.Gantt || it is SolutionBlock.Chart
        } == true

        return when {
            typeNorm in TRUE_FALSE_TYPE_KEYS -> QuestionDisplayCategory.TRUE_FALSE
            typeNorm in MCQ_TYPE_KEYS || hasMcqBlock -> QuestionDisplayCategory.MCQ
            TRUE_FALSE_TEXT_REGEX.containsMatchIn(question.questionText) -> QuestionDisplayCategory.TRUE_FALSE
            isCompactTrueFalseAnswer(question.finalAnswer) -> QuestionDisplayCategory.TRUE_FALSE
            MCQ_TEXT_REGEX.containsMatchIn(question.questionText) -> QuestionDisplayCategory.MCQ
            typeNorm in ESSAY_TYPE_KEYS -> QuestionDisplayCategory.ESSAY_OR_TABLE
            hasStructuredTableOrChart && question.finalAnswer.length < 100 && isMetaPlaceholderAnswer(question.finalAnswer) ->
                QuestionDisplayCategory.ESSAY_OR_TABLE
            ESSAY_TEXT_REGEX.containsMatchIn(question.questionText) -> QuestionDisplayCategory.ESSAY_OR_TABLE
            else -> QuestionDisplayCategory.STANDARD
        }
    }

    fun defaultExpanded(
        index: Int,
        question: SolvedQuestion,
        parsedSolution: ParsedSolution? = null,
    ): Boolean = when (classify(question, parsedSolution)) {
        QuestionDisplayCategory.TRUE_FALSE,
        QuestionDisplayCategory.MCQ -> false
        QuestionDisplayCategory.ESSAY_OR_TABLE -> true
        QuestionDisplayCategory.STANDARD -> index == 0
    }

    fun formatFinalAnswer(
        question: SolvedQuestion,
        parsedSolution: ParsedSolution? = null,
    ): String {
        val rawAnswer = question.finalAnswer.trim()
        if (rawAnswer.isEmpty()) return rawAnswer
        val category = classify(question, parsedSolution)
        if (category != QuestionDisplayCategory.TRUE_FALSE && category != QuestionDisplayCategory.MCQ) {
            return rawAnswer
        }
        val num = question.number.trim()
        if (num.isEmpty()) return rawAnswer
        val lowerAnswer = rawAnswer.lowercase(Locale.ROOT)
        val lowerNum = num.lowercase(Locale.ROOT)
        val alreadyPrefixed = lowerAnswer.startsWith("$lowerNum:") ||
            lowerAnswer.startsWith("$lowerNum.") ||
            lowerAnswer.startsWith("$lowerNum)") ||
            lowerAnswer.startsWith("$lowerNum ") ||
            lowerAnswer.startsWith("$lowerNum-") ||
            lowerAnswer.startsWith("q$lowerNum:") ||
            lowerAnswer.startsWith("q$lowerNum.") ||
            lowerAnswer.startsWith("q$lowerNum)")
        return if (alreadyPrefixed) rawAnswer else "$num: $rawAnswer"
    }

    fun isMetaPlaceholderAnswer(finalAnswer: String): Boolean =
        META_ANSWER_PLACEHOLDER_REGEX.containsMatchIn(finalAnswer)

    fun toggleLabel(
        expanded: Boolean,
        category: QuestionDisplayCategory,
        stepCount: Int,
        isRtl: Boolean,
    ): String = when (category) {
        QuestionDisplayCategory.TRUE_FALSE,
        QuestionDisplayCategory.MCQ -> when {
            expanded && isRtl -> "إخفاء الحل التفصيلي"
            expanded -> "Hide detailed solution"
            isRtl -> "عرض الحل التفصيلي"
            else -> "Show detailed solution"
        }
        QuestionDisplayCategory.ESSAY_OR_TABLE -> when {
            expanded && isRtl -> "إخفاء الحل الكامل"
            expanded -> "Hide full solution"
            isRtl -> "عرض الحل الكامل"
            else -> "Show full solution"
        }
        QuestionDisplayCategory.STANDARD -> when {
            expanded && isRtl -> "إخفاء الخطوات"
            expanded -> "Hide steps"
            stepCount > 0 && isRtl -> "عرض $stepCount خطوات"
            stepCount > 0 -> "Show $stepCount steps"
            isRtl -> "عرض الحل"
            else -> "Show solution"
        }
    }

    private fun isCompactTrueFalseAnswer(raw: String): Boolean {
        val trimmed = raw.trim()
        return trimmed.isNotEmpty() && trimmed.length <= 24 && TRUE_FALSE_ANSWER_REGEX.matches(trimmed)
    }
}
