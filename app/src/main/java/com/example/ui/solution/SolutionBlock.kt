package com.example.ui.solution

/**
 * High-level academic domain classification used to guide adaptive solution presentation.
 * Presentation is always driven by the actual parsed blocks, never forced by domain alone.
 */
enum class QuestionDomain(
    val key: String,
    val displayLabel: String,
    val arabicLabel: String,
) {
    MATHEMATICS("mathematics", "Mathematics", "رياضيات"),
    PHYSICS("physics", "Physics", "فيزياء"),
    PROGRAMMING("programming", "Programming", "برمجة"),
    CPU_SCHEDULING("cpu_scheduling", "CPU Scheduling", "جدولة المعالج"),
    NETWORKING("networking", "Networking", "شبكات"),
    MULTIPLE_CHOICE("multiple_choice", "Multiple Choice", "اختيار من متعدد"),
    TRUE_FALSE("true_false", "True / False", "صح أم خطأ"),
    THEORY("theory", "Theory", "سؤال نظري"),
    GENERAL("general", "General", "عام");

    companion object {
        fun fromRaw(raw: String?): QuestionDomain {
            val normalized = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_')
                .orEmpty()
            return when {
                normalized.isEmpty() -> GENERAL
                normalized in setOf("math", "mathematics", "algebra", "calculus", "رياضيات") -> MATHEMATICS
                normalized in setOf("physics", "mechanics", "optics", "فيزياء") -> PHYSICS
                normalized in setOf("programming", "code", "coding", "cs", "computer_science", "برمجة") -> PROGRAMMING
                normalized in setOf("cpu_scheduling", "scheduling", "os_scheduling", "operating_systems", "جدولة", "جدولة_المعالج") -> CPU_SCHEDULING
                normalized in setOf("networking", "network", "networks", "شبكات") -> NETWORKING
                normalized in setOf("multiple_choice", "mcq", "choice", "اختيار_من_متعدد") -> MULTIPLE_CHOICE
                normalized in setOf("true_false", "truefalse", "true_or_false", "true/false", "tf", "t/f", "boolean", "bool", "yes_no", "صح_وخطأ", "صواب_وخطأ") -> TRUE_FALSE
                normalized in setOf("theory", "theoretical", "essay", "conceptual", "نظري", "سؤال_نظري") -> THEORY
                else -> entries.firstOrNull { it.key == normalized } ?: GENERAL
            }
        }
    }
}

enum class BlockDirection {
    LTR,
    RTL,
}

enum class CalloutVariant(val key: String) {
    INFO("info"),
    TIP("tip"),
    WARNING("warning"),
    KEY_RESULT("key_result");

    companion object {
        fun fromRaw(raw: String?): CalloutVariant {
            val normalized = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_')
                .orEmpty()
            return when (normalized) {
                "tip", "hint", "تلميح" -> TIP
                "warning", "warn", "caution", "تحذير", "تنبيه" -> WARNING
                "key_result", "keyresult", "result", "important", "answer", "نتيجة", "مهم" -> KEY_RESULT
                else -> INFO
            }
        }
    }
}

enum class ChartType(val key: String) {
    BAR("bar"),
    LINE("line");

    companion object {
        fun fromRaw(raw: String?): ChartType =
            when (raw?.trim()?.lowercase()) {
                "line", "line_chart", "trend" -> LINE
                else -> BAR
            }
    }
}

data class GanttSegment(
    val label: String,
    val start: Double,
    val end: Double,
    val note: String = "",
)

data class McqOption(
    val label: String,
    val text: String,
    val isCorrect: Boolean = false,
)

data class ChartPoint(
    val label: String,
    val value: Double,
)

/**
 * Strongly typed adaptive solution block produced by [AdaptiveSolutionParser].
 * Every block carries its own [direction] so math, code, numeric tables, and charts
 * stay LTR inside Arabic explanations.
 */
sealed interface SolutionBlock {
    val typeKey: String
    val direction: BlockDirection

    data class Heading(
        val level: Int,
        val text: String,
        override val direction: BlockDirection,
    ) : SolutionBlock {
        override val typeKey: String = TYPE_HEADING
    }

    data class Paragraph(
        val text: String,
        override val direction: BlockDirection,
    ) : SolutionBlock {
        override val typeKey: String = TYPE_PARAGRAPH
    }

    data class ListBlock(
        val items: List<String>,
        val ordered: Boolean,
        val title: String = "",
        override val direction: BlockDirection,
    ) : SolutionBlock {
        override val typeKey: String = TYPE_LIST
    }

    data class Formula(
        val latex: String,
        val label: String = "",
        val displayMode: Boolean = true,
        override val direction: BlockDirection = BlockDirection.LTR,
    ) : SolutionBlock {
        override val typeKey: String = TYPE_FORMULA
    }

    data class Substitution(
        val title: String = "",
        val law: String = "",
        val substitution: String = "",
        val result: String = "",
        val unit: String = "",
        val note: String = "",
        override val direction: BlockDirection,
    ) : SolutionBlock {
        override val typeKey: String = TYPE_SUBSTITUTION
    }

    data class Code(
        val code: String,
        val language: String = "text",
        val title: String = "",
        override val direction: BlockDirection = BlockDirection.LTR,
    ) : SolutionBlock {
        override val typeKey: String = TYPE_CODE
    }

    data class Table(
        val title: String = "",
        val headers: List<String>,
        val rows: List<List<String>>,
        override val direction: BlockDirection,
    ) : SolutionBlock {
        override val typeKey: String = TYPE_TABLE
    }

    data class Gantt(
        val title: String = "",
        val segments: List<GanttSegment>,
        val unit: String = "",
        override val direction: BlockDirection = BlockDirection.LTR,
    ) : SolutionBlock {
        override val typeKey: String = TYPE_GANTT
    }

    data class Mcq(
        val question: String = "",
        val options: List<McqOption>,
        val explanation: String = "",
        override val direction: BlockDirection,
    ) : SolutionBlock {
        override val typeKey: String = TYPE_MCQ
    }

    data class Chart(
        val title: String = "",
        val chartType: ChartType = ChartType.BAR,
        val points: List<ChartPoint>,
        val xLabel: String = "",
        val yLabel: String = "",
        val unit: String = "",
        override val direction: BlockDirection = BlockDirection.LTR,
    ) : SolutionBlock {
        override val typeKey: String = TYPE_CHART
    }

    data class Callout(
        val title: String = "",
        val text: String,
        val variant: CalloutVariant = CalloutVariant.INFO,
        override val direction: BlockDirection,
    ) : SolutionBlock {
        override val typeKey: String = TYPE_CALLOUT
    }

    data class FallbackText(
        val text: String,
        val originalType: String = "",
        val title: String = "",
        override val direction: BlockDirection,
    ) : SolutionBlock {
        override val typeKey: String = TYPE_FALLBACK
    }

    companion object {
        const val TYPE_HEADING = "heading"
        const val TYPE_PARAGRAPH = "paragraph"
        const val TYPE_LIST = "list"
        const val TYPE_FORMULA = "formula"
        const val TYPE_SUBSTITUTION = "substitution"
        const val TYPE_CODE = "code"
        const val TYPE_TABLE = "table"
        const val TYPE_GANTT = "gantt"
        const val TYPE_MCQ = "mcq"
        const val TYPE_CHART = "chart"
        const val TYPE_CALLOUT = "callout"
        const val TYPE_FALLBACK = "fallback"
    }
}

data class ParsedSolution(
    val domain: QuestionDomain,
    val blocks: List<SolutionBlock>,
    val usedFallback: Boolean,
    val fallbackReason: String? = null,
    val warnings: List<String> = emptyList(),
)
