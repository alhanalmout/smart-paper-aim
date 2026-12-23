package com.example.ai

import com.example.data.SolvedQuestion
import com.example.ui.solution.AdaptiveSolutionParser
import com.example.ui.solution.QuestionDomain
import com.example.ui.solution.SolutionBlock
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class ProgrammingTaskKind(val key: String) {
    CODE_IMPLEMENTATION("code_implementation"),
    DEBUG_FIX("debug_fix"),
    OUTPUT_TRACE("output_trace"),
    THEORY_EXPLANATION("theory_explanation"),
    OTHER("other");

    companion object {
        fun fromRaw(raw: String?): ProgrammingTaskKind =
            when (raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_')) {
                "code_implementation", "implementation", "write_code", "coding", "code" -> CODE_IMPLEMENTATION
                "debug_fix", "debug", "bug_fix", "fix_error", "error_detection" -> DEBUG_FIX
                "output_trace", "trace", "predict_output", "output" -> OUTPUT_TRACE
                "theory_explanation", "theory", "conceptual", "definition", "explanation" -> THEORY_EXPLANATION
                else -> OTHER
            }
    }
}

enum class ProgrammingLanguage(
    val key: String,
    val displayName: String,
    val aliases: Set<String>,
) {
    JAVA("java", "Java", setOf("java")),
    CPP("cpp", "C++", setOf("cpp", "c++", "cplusplus", "cxx")),
    PYTHON("python", "Python", setOf("python", "py", "python3")),
    KOTLIN("kotlin", "Kotlin", setOf("kotlin", "kt")),
    CSHARP("csharp", "C#", setOf("csharp", "c#", "cs")),
    C("c", "C", setOf("c")),
    JAVASCRIPT("javascript", "JavaScript", setOf("javascript", "js")),
    TYPESCRIPT("typescript", "TypeScript", setOf("typescript", "ts")),
    SQL("sql", "SQL", setOf("sql")),
    UNKNOWN("unknown", "Unknown", emptySet());

    companion object {
        fun fromRaw(raw: String?): ProgrammingLanguage {
            val norm = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (norm.isEmpty()) return UNKNOWN
            return entries.firstOrNull { lang ->
                lang.key == norm || norm in lang.aliases
            } ?: UNKNOWN
        }
    }
}

enum class ExecutionCheckStatus {
    NOT_RUN_NO_SANDBOX,
    PASSED,
    COMPILE_ERROR,
    RUNTIME_ERROR,
}

data class CodeExecutionResult(
    val status: ExecutionCheckStatus,
    val message: String = "",
    val stdout: String = "",
    val exitCode: Int? = null,
)

/**
 * Isolated compiler/interpreter hook. Production Android runs [NoOpCodeExecutionSandbox]
 * so untrusted generated code is never executed on the user's device and the validator
 * never claims the code was compiled or executed unless an actual sandbox ran it.
 */
interface CodeExecutionSandbox {
    fun execute(language: ProgrammingLanguage, code: String): CodeExecutionResult
}

object NoOpCodeExecutionSandbox : CodeExecutionSandbox {
    override fun execute(language: ProgrammingLanguage, code: String): CodeExecutionResult =
        CodeExecutionResult(
            status = ExecutionCheckStatus.NOT_RUN_NO_SANDBOX,
            message = "Static structural check only; code was not compiled or executed (no isolated sandbox on device).",
        )
}

data class SourceDataTableSpec(
    val headers: List<String> = emptyList(),
    val rows: List<List<String>> = emptyList(),
    val unreadableCellsPresent: Boolean = false,
    val unreadableDetails: String = "",
)

data class ExtractedProgrammingRequirements(
    val targetLanguage: ProgrammingLanguage = ProgrammingLanguage.UNKNOWN,
    val requiredClasses: List<String> = emptyList(),
    val requiredMethods: List<String> = emptyList(),
    val requiredConstructorCount: Int? = null,
    val requiresGettersSetters: Boolean = false,
    val requiresMainMethod: Boolean = false,
    val sourceDataTable: SourceDataTableSpec? = null,
    val expectedOutput: String = "",
    val missingInputs: List<String> = emptyList(),
    val expectsExplanation: Boolean = false,
)

enum class ProgrammingValidationStatus {
    NOT_APPLICABLE,
    VERIFIED_STRUCTURE,
    NEEDS_REVIEW,
    INVALID,
}

data class ProgrammingValidationResult(
    val status: ProgrammingValidationStatus,
    val taskKind: ProgrammingTaskKind,
    val detectedLanguage: ProgrammingLanguage = ProgrammingLanguage.UNKNOWN,
    val requirements: ExtractedProgrammingRequirements = ExtractedProgrammingRequirements(),
    val codeBlocksFound: Int = 0,
    val tableBlocksFound: Int = 0,
    val executionResult: CodeExecutionResult = NoOpCodeExecutionSandbox.execute(ProgrammingLanguage.UNKNOWN, ""),
    val issues: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
    val summaryMessage: String = "",
)

data class CodeStructuralInspection(
    val declaredClasses: Set<String> = emptySet(),
    val constructorsByClass: Map<String, Int> = emptyMap(),
    val declaredMethods: Set<String> = emptySet(),
    val hasMainEntryPoint: Boolean = false,
    val hasGettersAndSetters: Boolean = false,
    val syntaxBalanceIssues: List<String> = emptyList(),
    val hasIncompleteStubs: Boolean = false,
    val languageMismatchSignals: List<String> = emptyList(),
)

/**
 * Extensible per-language analyzer interface so future languages can be plugged in without
 * coupling the validation engine to C++ or any single language.
 */
interface ProgrammingLanguageAnalyzer {
    val language: ProgrammingLanguage
    fun inspect(code: String): CodeStructuralInspection
}

object ProgrammingAnalyzerRegistry {
    private val analyzers: MutableMap<ProgrammingLanguage, ProgrammingLanguageAnalyzer> = linkedMapOf(
        ProgrammingLanguage.JAVA to JavaLanguageAnalyzer,
        ProgrammingLanguage.CPP to CppLanguageAnalyzer,
        ProgrammingLanguage.PYTHON to PythonLanguageAnalyzer,
        ProgrammingLanguage.KOTLIN to KotlinLanguageAnalyzer,
        ProgrammingLanguage.CSHARP to CSharpLanguageAnalyzer,
        ProgrammingLanguage.C to GenericBraceLanguageAnalyzer(ProgrammingLanguage.C),
        ProgrammingLanguage.JAVASCRIPT to GenericBraceLanguageAnalyzer(ProgrammingLanguage.JAVASCRIPT),
        ProgrammingLanguage.TYPESCRIPT to GenericBraceLanguageAnalyzer(ProgrammingLanguage.TYPESCRIPT),
    )

    fun register(analyzer: ProgrammingLanguageAnalyzer) {
        analyzers[analyzer.language] = analyzer
    }

    fun analyzerFor(language: ProgrammingLanguage): ProgrammingLanguageAnalyzer =
        analyzers[language] ?: GenericBraceLanguageAnalyzer(language)
}

/**
 * Multi-language Programming Reasoning & Verification Engine.
 * Distinguishes implementation, debugging, output-tracing, and theoretical questions;
 * verifies structural completeness, data-table preservation, and safe sandbox compilation/run;
 * and prevents theoretical hand-waving when concrete code is requested.
 */
object ProgrammingSolutionValidator {

    private val PROGRAMMING_KEYWORDS_REGEX = Regex(
        "(\\b(?:java|c\\+\\+|cpp|python|kotlin|c#|csharp|oop|object[- ]oriented|class|constructor|" +
            "constructors|getter|getters|setter|setters|getarea|getdiameter|encapsulation|" +
            "inheritance|polymorphism|abstraction|override|overload|public static void main|" +
            "int main|std::cout|system\\.out\\.print|def\\s+__init__|syntax error|compiler|output)\\b|" +
            "برمجة|كود|برنامج|كلاس|صنف|دالة\\s+بناء|باني|خطأ\\s+برمجي|مخرجات\\s+البرنامج)",
        RegexOption.IGNORE_CASE,
    )

    private val NON_PROGRAMMING_SUBJECT_REGEX = Regex(
        "(linear\\s+programming|simplex|feasible\\s+region|kinetic\\s+energy|ohm'?s\\s+law|" +
            "derivative|integral|round\\s+robin|turnaround\\s+time|gantt|subnet|throughput|" +
            "برمجة\\s+خطية|سمبلكس|الطاقة\\s+الحركية|جدولة\\s+المعالج)",
        RegexOption.IGNORE_CASE,
    )

    private val DEBUG_FIX_REGEX = Regex(
        "(find\\s+(?:and\\s+fix\\s+)?the\\s+(?:bug|error|errors|mistake)|debug|fix\\s+the\\s+(?:code|program|bug|error)|" +
            "correct\\s+the\\s+(?:code|program)|what\\s+is\\s+wrong\\s+with|spot\\s+the\\s+error|" +
            "اكتشف\\s+الخطأ|صحح\\s+الكود|تصحيح\\s+(?:الكود|الخطأ)|خطأ\\s+برمجي)",
        RegexOption.IGNORE_CASE,
    )

    private val OUTPUT_TRACE_REGEX = Regex(
        "(what\\s+(?:is|will\\s+be)\\s+the\\s+output|find\\s+the\\s+output|determine\\s+the\\s+output|" +
            "predict\\s+the\\s+output|trace\\s+the\\s+(?:code|program|execution)|show\\s+the\\s+output|" +
            "ما\\s+(?:هو|هي)\\s+(?:ناتج|المخرجات|مخرجات)|تتبع\\s+(?:الكود|البرنامج)|حدد\\s+المخرجات)",
        RegexOption.IGNORE_CASE,
    )

    private val CODE_IMPL_REGEX = Regex(
        "(write\\s+(?:a\\s+)?(?:complete\\s+)?(?:program|code|class|function|method|script)|" +
            "implement\\s+(?:a\\s+|the\\s+)?(?:class|program|method|function)|" +
            "create\\s+(?:a\\s+)?class|design\\s+(?:a\\s+)?class|define\\s+(?:a\\s+)?class|" +
            "build\\s+(?:a\\s+)?(?:class|program)|with\\s+(?:\\w+\\s+)?constructors?|" +
            "getters?\\s+and\\s+setters?|in\\s+main\\b|include\\s+a\\s+main|" +
            "اكتب\\s+(?:برنامج|كود|كلاس|دالة)|أنشئ\\s+(?:كلاس|صنف|برنامج)|صمم\\s+(?:كلاس|صنف)|" +
            "تنفيذ\\s+الكود|دالة\\s+main)",
        RegexOption.IGNORE_CASE,
    )

    private val THEORY_REGEX = Regex(
        "(^(?:what\\s+is|define|explain|compare|differentiate|contrast|list\\s+the\\s+differences|why\\s+do\\s+we\\s+use)\\b|" +
            "difference\\s+between|advantages\\s+and\\s+disadvantages|compare\\s+between|" +
            "ما\\s+(?:هو|هي)|عرّف|اشرح|قارن\\s+بين|الفرق\\s+بين|مميزات\\s+و?عيوب)",
        RegexOption.IGNORE_CASE,
    )

    private val EXPLANATION_REQUEST_REGEX = Regex(
        "(explain|explanation|describe|walk\\s+through|comment|step[- ]by[- ]step|" +
            "اشرح|شرح|وضح|توضيح|خطوة\\s+بخطوة)",
        RegexOption.IGNORE_CASE,
    )

    private val CLASS_BEFORE_KW_REGEX = Regex("\\b([A-Z][A-Za-z0-9_]*)\\s+class\\b")
    private val CLASS_AFTER_KW_REGEX = Regex("\\bclass\\s+(?:named\\s+|called\\s+)?([A-Z][A-Za-z0-9_]*)\\b")
    private val CLASS_ARABIC_REGEX = Regex("(?:كلاس|صنف|فئة)\\s+([A-Z][A-Za-z0-9_]*)")
    private val METHOD_IDENT_REGEX = Regex("\\b((?:get|set|is|calculate|compute|print|display|find|add|remove|update|check)[A-Z][A-Za-z0-9_]*)\\b|\\b(get_[a-z0-9_]+|set_[a-z0-9_]+)\\b")
    private val CONSTRUCTOR_COUNT_REGEX = Regex(
        "(?:(one|two|three|four|five|1|2|3|4|5|واحد|اثنين|اثنان|ثلاثة|ثلاث|أربعة|خمسة)\\s+constructors?|" +
            "constructors?\\s*\\(\\s*(\\d)\\s*\\)|" +
            "(ثلاثة|ثلاث)\\s+دوال\\s+بناء)",
        RegexOption.IGNORE_CASE,
    )
    private val GETTER_SETTER_REGEX = Regex("(getters?\\s*(?:and|/|&|,)\\s*setters?|getter/setter|accessor\\s+and\\s+mutator|دوال\\s+get\\s+و\\s*set)", RegexOption.IGNORE_CASE)
    private val MAIN_REQ_REGEX = Regex("(\\bmain\\s*(?:method|function|\\(\\))|\\bin\\s+main\\b|driver\\s+program|test\\s+program|دالة\\s+main)", RegexOption.IGNORE_CASE)
    private val UNREADABLE_MARKER_REGEX = Regex("(\\[\\s*(?:unreadable|unclear|illegible|missing)\\s*\\]|\\?{3,}|غير\\s+واضح|غير\\s+مقروء)", RegexOption.IGNORE_CASE)
    private val FENCED_CODE_REGEX = Regex("```([a-zA-Z0-9_+#.-]*)\\s*\\n([\\s\\S]*?)```")
    private val INLINE_STUB_HALLUCINATION_REGEX = Regex("(?://|#)\\s*(?:rest\\s+of|remaining\\s+methods|implement\\s+here|your\\s+code\\s+here)|\\.\\.\\.\\s*(?:more|etc)", RegexOption.IGNORE_CASE)

    private val PLACEHOLDER_EXACT_WORDS = setOf(
        "class", "constructor", "method", "function", "program", "code", "output", "error", "table",
        "object", "objects", "attribute", "attributes", "getter", "getters", "setter", "setters",
    )

    fun isProgrammingQuestion(
        question: SolvedQuestion,
        programmingVerificationJson: JSONObject? = null,
    ): Boolean {
        val domain = QuestionDomain.fromRaw(question.questionType)
        if (domain == QuestionDomain.PROGRAMMING) return true

        val declaredKind = programmingVerificationJson?.optString("taskKind")
            ?.takeIf { it.isNotBlank() }
            ?.let(ProgrammingTaskKind::fromRaw)
        if (declaredKind != null && declaredKind != ProgrammingTaskKind.OTHER) return true

        // Do not interfere with Linear Programming, CPU scheduling, physics, or non-programming math.
        if (LinearProgrammingValidator.isLpProblem(question, null)) return false
        if (domain in setOf(QuestionDomain.MATHEMATICS, QuestionDomain.PHYSICS, QuestionDomain.CPU_SCHEDULING, QuestionDomain.NETWORKING)) {
            return false
        }

        val combined = "${question.questionText}\n${question.finalAnswer}\n${question.steps.joinToString("\n")}"
        if (NON_PROGRAMMING_SUBJECT_REGEX.containsMatchIn(combined)) return false

        val parsed = AdaptiveSolutionParser.parse(
            blocksJson = question.blocksJson,
            steps = question.steps,
            finalAnswer = question.finalAnswer,
            questionText = question.questionText,
            questionType = question.questionType,
        )
        if (parsed.blocks.any { it is SolutionBlock.Code }) return true

        return PROGRAMMING_KEYWORDS_REGEX.containsMatchIn(question.questionText)
    }

    fun classifyTask(
        question: SolvedQuestion,
        programmingVerificationJson: JSONObject? = null,
    ): ProgrammingTaskKind {
        val qText = question.questionText
        val declared = programmingVerificationJson?.optString("taskKind")
            ?.takeIf { it.isNotBlank() }
            ?.let(ProgrammingTaskKind::fromRaw)
            ?.takeIf { it != ProgrammingTaskKind.OTHER }

        // Guard against misclassifying an explicit implementation prompt as theory
        if (CODE_IMPL_REGEX.containsMatchIn(qText)) {
            return ProgrammingTaskKind.CODE_IMPLEMENTATION
        }
        if (DEBUG_FIX_REGEX.containsMatchIn(qText)) {
            return ProgrammingTaskKind.DEBUG_FIX
        }
        if (OUTPUT_TRACE_REGEX.containsMatchIn(qText)) {
            return ProgrammingTaskKind.OUTPUT_TRACE
        }
        if (declared != null) {
            return declared
        }
        if (THEORY_REGEX.containsMatchIn(qText)) {
            return ProgrammingTaskKind.THEORY_EXPLANATION
        }
        return ProgrammingTaskKind.OTHER
    }

    fun extractRequirements(
        question: SolvedQuestion,
        programmingVerificationJson: JSONObject? = null,
    ): ExtractedProgrammingRequirements {
        val qText = question.questionText
        val jsonLang = ProgrammingLanguage.fromRaw(programmingVerificationJson?.optString("targetLanguage"))
        val textLang = detectLanguageFromQuestionText(qText)
        val targetLang = if (textLang != ProgrammingLanguage.UNKNOWN) textLang else jsonLang

        val jsonClasses = readStringArray(programmingVerificationJson?.optJSONArray("requiredClasses"))
        val textClasses = buildList {
            CLASS_BEFORE_KW_REGEX.findAll(qText).forEach { m ->
                val name = m.groupValues[1]
                if (name.lowercase(Locale.ROOT) !in PLACEHOLDER_EXACT_WORDS) add(name)
            }
            CLASS_AFTER_KW_REGEX.findAll(qText).forEach { m ->
                val name = m.groupValues[1]
                if (name.lowercase(Locale.ROOT) !in PLACEHOLDER_EXACT_WORDS) add(name)
            }
            CLASS_ARABIC_REGEX.findAll(qText).forEach { m ->
                val name = m.groupValues[1]
                if (name.lowercase(Locale.ROOT) !in PLACEHOLDER_EXACT_WORDS) add(name)
            }
        }
        val requiredClasses = (textClasses + jsonClasses).distinct()

        val jsonMethods = readStringArray(programmingVerificationJson?.optJSONArray("requiredMethods"))
        val textMethods = buildList {
            METHOD_IDENT_REGEX.findAll(qText).forEach { m ->
                val token = m.groupValues[1].ifBlank { m.groupValues[2] }
                if (token.isNotBlank()) add(token)
            }
        }
        val requiredMethods = (textMethods + jsonMethods).distinct()

        val jsonCtorCount = programmingVerificationJson?.optInt("requiredConstructorCount", -1)
            ?.takeIf { it > 0 }
        val textCtorCount = extractConstructorCount(qText)
        val ctorCount = textCtorCount ?: jsonCtorCount

        val reqGettersSetters = GETTER_SETTER_REGEX.containsMatchIn(qText)
        val reqMain = MAIN_REQ_REGEX.containsMatchIn(qText) ||
            programmingVerificationJson?.optBoolean("requiresMainMethod", false) == true

        val jsonTable = parseSourceTableJson(programmingVerificationJson?.optJSONObject("sourceDataTable"))
        val textTable = extractMarkdownTable(qText)
        val sourceTable = jsonTable ?: textTable

        val expectedOut = programmingVerificationJson?.optString("expectedOutput")?.trim().orEmpty()
        val missingInputs = readStringArray(programmingVerificationJson?.optJSONArray("missingInputs"))
        val expectsExplanation = EXPLANATION_REQUEST_REGEX.containsMatchIn(qText)

        return ExtractedProgrammingRequirements(
            targetLanguage = targetLang,
            requiredClasses = requiredClasses,
            requiredMethods = requiredMethods,
            requiredConstructorCount = ctorCount,
            requiresGettersSetters = reqGettersSetters,
            requiresMainMethod = reqMain,
            sourceDataTable = sourceTable,
            expectedOutput = expectedOut,
            missingInputs = missingInputs,
            expectsExplanation = expectsExplanation,
        )
    }

    fun validateQuestion(
        question: SolvedQuestion,
        programmingVerificationJson: JSONObject? = null,
        codeExecutionSandbox: CodeExecutionSandbox = NoOpCodeExecutionSandbox,
    ): ProgrammingValidationResult {
        if (!isProgrammingQuestion(question, programmingVerificationJson)) {
            return ProgrammingValidationResult(
                status = ProgrammingValidationStatus.NOT_APPLICABLE,
                taskKind = ProgrammingTaskKind.OTHER,
            )
        }

        val taskKind = classifyTask(question, programmingVerificationJson)
        val reqs = extractRequirements(question, programmingVerificationJson)
        val parsed = AdaptiveSolutionParser.parse(
            blocksJson = question.blocksJson,
            steps = question.steps,
            finalAnswer = question.finalAnswer,
            questionText = question.questionText,
            questionType = question.questionType,
        )

        val codeBlocks = collectCodeBlocks(parsed.blocks, question)
        val tableBlocks = parsed.blocks.filterIsInstance<SolutionBlock.Table>()
        val allReadableText = buildString {
            append(question.finalAnswer).append('\n')
            append(question.confidenceNote).append('\n')
            question.steps.forEach { append(it).append('\n') }
            append(AdaptiveSolutionParser.toReadableText(parsed.blocks))
        }

        val issues = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        // Check unreadable / unclear data discipline across all programming task kinds
        val questionHasUnreadable = UNREADABLE_MARKER_REGEX.containsMatchIn(question.questionText) ||
            reqs.sourceDataTable?.unreadableCellsPresent == true
        if (questionHasUnreadable) {
            val acknowledgesUnclear = UNREADABLE_MARKER_REGEX.containsMatchIn(allReadableText) ||
                "unclear" in allReadableText.lowercase(Locale.ROOT) ||
                "unreadable" in allReadableText.lowercase(Locale.ROOT) ||
                "placeholder" in allReadableText.lowercase(Locale.ROOT) ||
                "غير واضح" in allReadableText ||
                "غير مقروء" in allReadableText ||
                question.confidenceNote.isNotBlank()
            if (!acknowledgesUnclear) {
                issues.add(
                    "Question contains unclear or unreadable values, but the solution did not report them clearly and may have guessed missing data."
                )
            } else if ("all values were read" in allReadableText.lowercase(Locale.ROOT) ||
                "قراءة جميع القيم" in allReadableText
            ) {
                issues.add("Solution contradicts itself by claiming all values were read despite unreadable input cells.")
            }
        }

        if (taskKind == ProgrammingTaskKind.THEORY_EXPLANATION) {
            if (question.finalAnswer.isBlank() && parsed.blocks.isEmpty() && question.steps.isEmpty()) {
                issues.add("Theoretical programming answer is empty.")
            }
            return ProgrammingValidationResult(
                status = if (issues.isEmpty()) ProgrammingValidationStatus.VERIFIED_STRUCTURE else ProgrammingValidationStatus.INVALID,
                taskKind = taskKind,
                detectedLanguage = reqs.targetLanguage,
                requirements = reqs,
                codeBlocksFound = codeBlocks.size,
                tableBlocksFound = tableBlocks.size,
                executionResult = NoOpCodeExecutionSandbox.execute(reqs.targetLanguage, ""),
                issues = issues,
                warnings = warnings,
                summaryMessage = issues.joinToString(" ").ifBlank {
                    "Verified theoretical programming explanation cleanly."
                },
            )
        }

        if (taskKind == ProgrammingTaskKind.OUTPUT_TRACE) {
            val hasOutputClaim = question.finalAnswer.isNotBlank() ||
                reqs.expectedOutput.isNotBlank() ||
                parsed.blocks.any { block ->
                    block is SolutionBlock.Callout ||
                        block is SolutionBlock.Paragraph ||
                        block is SolutionBlock.Code && block.title.contains("output", ignoreCase = true)
                } ||
                question.steps.any { it.isNotBlank() }

            if (!hasOutputClaim) {
                issues.add("Output tracing question did not provide the predicted output.")
            }
            return ProgrammingValidationResult(
                status = if (issues.isEmpty()) ProgrammingValidationStatus.VERIFIED_STRUCTURE else ProgrammingValidationStatus.INVALID,
                taskKind = taskKind,
                detectedLanguage = reqs.targetLanguage,
                requirements = reqs,
                codeBlocksFound = codeBlocks.size,
                tableBlocksFound = tableBlocks.size,
                executionResult = NoOpCodeExecutionSandbox.execute(reqs.targetLanguage, ""),
                issues = issues,
                warnings = warnings,
                summaryMessage = issues.joinToString(" ").ifBlank {
                    "Output trace answer verified structurally."
                },
            )
        }

        // CODE_IMPLEMENTATION or DEBUG_FIX must contain concrete executable code, NEVER just a general description.
        if (codeBlocks.isEmpty()) {
            issues.add(
                "Question asks for ${if (taskKind == ProgrammingTaskKind.DEBUG_FIX) "a corrected code fix" else "complete runnable code"}, " +
                    "but the response gave prose description without a source code block."
            )
            return ProgrammingValidationResult(
                status = ProgrammingValidationStatus.INVALID,
                taskKind = taskKind,
                detectedLanguage = reqs.targetLanguage,
                requirements = reqs,
                codeBlocksFound = 0,
                tableBlocksFound = tableBlocks.size,
                executionResult = NoOpCodeExecutionSandbox.execute(reqs.targetLanguage, ""),
                issues = issues,
                warnings = warnings,
                summaryMessage = issues.joinToString(" "),
            )
        }

        val combinedCode = codeBlocks.joinToString("\n\n") { it.code }
        val effectiveLanguage = resolveEffectiveLanguage(reqs.targetLanguage, codeBlocks, combinedCode)
        val analyzer = ProgrammingAnalyzerRegistry.analyzerFor(effectiveLanguage)
        val inspection = analyzer.inspect(combinedCode)

        // Language check when a specific target language was requested in the question
        if (reqs.targetLanguage != ProgrammingLanguage.UNKNOWN) {
            val blockLangs = codeBlocks.map { ProgrammingLanguage.fromRaw(it.language) }
                .filter { it != ProgrammingLanguage.UNKNOWN }
            if (blockLangs.isNotEmpty() && reqs.targetLanguage !in blockLangs &&
                !(reqs.targetLanguage == ProgrammingLanguage.C && ProgrammingLanguage.CPP in blockLangs)
            ) {
                issues.add(
                    "Requested language ${reqs.targetLanguage.displayName}, but code was provided in ${blockLangs.first().displayName}."
                )
            }
            if (inspection.languageMismatchSignals.isNotEmpty()) {
                issues.addAll(inspection.languageMismatchSignals)
            }
        }

        if (inspection.syntaxBalanceIssues.isNotEmpty()) {
            issues.addAll(inspection.syntaxBalanceIssues)
        }

        if (inspection.hasIncompleteStubs && reqs.missingInputs.isEmpty() && !questionHasUnreadable) {
            issues.add("Generated code contains ellipsis/stub placeholders ('... / rest of code') instead of a complete implementation.")
        }

        // Check required classes
        val declaredClassesLower = inspection.declaredClasses.map { it.lowercase(Locale.ROOT) }.toSet()
        for (reqClass in reqs.requiredClasses) {
            if (reqClass.lowercase(Locale.ROOT) !in declaredClassesLower) {
                issues.add("Required class '$reqClass' was not implemented in the generated code.")
            }
        }

        // Check required constructor count (primarily on the primary requested class, or total across classes)
        val reqCtors = reqs.requiredConstructorCount
        if (reqCtors != null && reqCtors > 0) {
            val maxFoundForTarget = if (reqs.requiredClasses.isNotEmpty()) {
                reqs.requiredClasses.maxOfOrNull { reqC ->
                    inspection.constructorsByClass.entries.firstOrNull {
                        it.key.equals(reqC, ignoreCase = true)
                    }?.value ?: 0
                } ?: 0
            } else {
                inspection.constructorsByClass.values.maxOrNull() ?: 0
            }
            if (maxFoundForTarget < reqCtors) {
                issues.add(
                    "Expected at least $reqCtors constructor(s) in ${reqs.requiredClasses.firstOrNull() ?: "the class"}, " +
                        "but found $maxFoundForTarget."
                )
            }
        }

        // Check getters & setters if requested
        if (reqs.requiresGettersSetters && !inspection.hasGettersAndSetters) {
            issues.add("Question requested getters and setters, but none were implemented in the code.")
        }

        // Check explicitly named methods (e.g. getArea, getDiameter)
        val declaredMethodsLower = inspection.declaredMethods.map { it.lowercase(Locale.ROOT) }.toSet()
        for (reqMethod in reqs.requiredMethods) {
            val targetLower = reqMethod.lowercase(Locale.ROOT)
            val snakeLower = camelToSnake(reqMethod).lowercase(Locale.ROOT)
            if (targetLower !in declaredMethodsLower && snakeLower !in declaredMethodsLower) {
                issues.add("Required method '$reqMethod' is missing from the code.")
            }
        }

        // Check main entry point / test driver if requested
        if (reqs.requiresMainMethod && !inspection.hasMainEntryPoint) {
            issues.add("Question requested a main entry point / driver to instantiate and test objects, but none was included.")
        }

        // Check Table & Data Preservation
        val sourceTable = reqs.sourceDataTable
        if (sourceTable != null && sourceTable.rows.isNotEmpty()) {
            if (tableBlocks.isEmpty()) {
                warnings.add("Source question contains a data table; adding a `table` block preserves all rows cleanly in Intelligent UI.")
            }
            // Verify readable cell data from each source row appears in the code so rows are mapped to objects/variables
            val codeLower = combinedCode.lowercase(Locale.ROOT)
            sourceTable.rows.forEachIndexed { rowIdx, row ->
                val readableCells = row.map { it.trim() }.filter { cell ->
                    cell.isNotEmpty() && !UNREADABLE_MARKER_REGEX.containsMatchIn(cell)
                }
                if (readableCells.isNotEmpty()) {
                    val matchedCells = readableCells.count { cell ->
                        cell.lowercase(Locale.ROOT) in codeLower ||
                            cell.replace(",", "").lowercase(Locale.ROOT) in codeLower
                    }
                    if (matchedCells == 0) {
                        issues.add(
                            "Table row ${rowIdx + 1} data (${readableCells.joinToString(", ")}) was omitted from the generated code."
                        )
                    }
                }
            }
        }

        // Check explanation separation if explanation was explicitly asked
        if (reqs.expectsExplanation) {
            val hasProseExplanation = parsed.blocks.any { block ->
                block is SolutionBlock.Paragraph || block is SolutionBlock.ListBlock || block is SolutionBlock.Heading
            } || question.steps.any { step ->
                step.isNotBlank() && "```" !in step
            }
            if (!hasProseExplanation) {
                warnings.add("Question requested an explanation alongside code, but structured explanation steps were minimal.")
            }
        }

        // Optional isolated compiler / interpreter verification (never runs on untrusted on-device runtime)
        val execResult = codeExecutionSandbox.execute(effectiveLanguage, combinedCode)
        when (execResult.status) {
            ExecutionCheckStatus.COMPILE_ERROR -> {
                issues.add("Compilation failed (${effectiveLanguage.displayName}): ${execResult.message.ifBlank { "syntax/type error" }}")
            }
            ExecutionCheckStatus.RUNTIME_ERROR -> {
                issues.add("Runtime error during sandboxed execution (${effectiveLanguage.displayName}): ${execResult.message.ifBlank { "runtime failure" }}")
            }
            ExecutionCheckStatus.PASSED -> Unit
            ExecutionCheckStatus.NOT_RUN_NO_SANDBOX -> {
                // Never claim code ran if no safe sandbox ran it!
                if ("compiled and executed successfully" in allReadableText.lowercase(Locale.ROOT) ||
                    "تم تجميع الكود وتشغيله بنجاح" in allReadableText
                ) {
                    warnings.add("Code was structurally verified only; not compiled/executed on device.")
                }
            }
        }

        if (issues.isNotEmpty()) {
            return ProgrammingValidationResult(
                status = ProgrammingValidationStatus.INVALID,
                taskKind = taskKind,
                detectedLanguage = effectiveLanguage,
                requirements = reqs,
                codeBlocksFound = codeBlocks.size,
                tableBlocksFound = tableBlocks.size,
                executionResult = execResult,
                issues = issues,
                warnings = warnings,
                summaryMessage = issues.joinToString(" "),
            )
        }

        val status = if (effectiveLanguage == ProgrammingLanguage.UNKNOWN && codeBlocks.isEmpty()) {
            ProgrammingValidationStatus.NEEDS_REVIEW
        } else {
            ProgrammingValidationStatus.VERIFIED_STRUCTURE
        }

        val execNote = when (execResult.status) {
            ExecutionCheckStatus.PASSED -> "Compiled and executed in sandbox."
            ExecutionCheckStatus.NOT_RUN_NO_SANDBOX -> "Structure verified (not executed: no on-device compiler/runtime)."
            else -> ""
        }

        return ProgrammingValidationResult(
            status = status,
            taskKind = taskKind,
            detectedLanguage = effectiveLanguage,
            requirements = reqs,
            codeBlocksFound = codeBlocks.size,
            tableBlocksFound = tableBlocks.size,
            executionResult = execResult,
            issues = emptyList(),
            warnings = warnings,
            summaryMessage = listOf(
                "Programming solution (${effectiveLanguage.displayName}) passed structural verification.",
                execNote,
            ).filter { it.isNotBlank() }.joinToString(" "),
        )
    }

    private fun collectCodeBlocks(
        blocks: List<SolutionBlock>,
        question: SolvedQuestion,
    ): List<SolutionBlock.Code> {
        val structured = blocks.filterIsInstance<SolutionBlock.Code>().filter { it.code.isNotBlank() }
        if (structured.isNotEmpty()) return structured

        val fenced = mutableListOf<SolutionBlock.Code>()
        val combinedLegacy = (question.steps + question.finalAnswer).joinToString("\n")
        FENCED_CODE_REGEX.findAll(combinedLegacy).forEach { match ->
            val lang = match.groupValues[1].trim().ifBlank { "text" }
            val body = match.groupValues[2].trimEnd()
            if (body.isNotBlank()) {
                fenced.add(SolutionBlock.Code(code = body, language = lang))
            }
        }
        return fenced
    }

    private fun resolveEffectiveLanguage(
        targetLanguage: ProgrammingLanguage,
        codeBlocks: List<SolutionBlock.Code>,
        combinedCode: String,
    ): ProgrammingLanguage {
        if (targetLanguage != ProgrammingLanguage.UNKNOWN) return targetLanguage
        val declaredFromBlock = codeBlocks.asSequence()
            .map { ProgrammingLanguage.fromRaw(it.language) }
            .firstOrNull { it != ProgrammingLanguage.UNKNOWN }
        if (declaredFromBlock != null) return declaredFromBlock

        return when {
            "public static void main" in combinedCode || "System.out.print" in combinedCode -> ProgrammingLanguage.JAVA
            "#include" in combinedCode || "std::cout" in combinedCode -> ProgrammingLanguage.CPP
            "def __init__(" in combinedCode || ("def " in combinedCode && "print(" in combinedCode && "{" !in combinedCode) -> ProgrammingLanguage.PYTHON
            "fun main(" in combinedCode || "data class " in combinedCode -> ProgrammingLanguage.KOTLIN
            "Console.Write" in combinedCode -> ProgrammingLanguage.CSHARP
            else -> ProgrammingLanguage.UNKNOWN
        }
    }

    private fun detectLanguageFromQuestionText(text: String): ProgrammingLanguage {
        val lower = text.lowercase(Locale.ROOT)
        return when {
            Regex("\\bjava\\b|جافا").containsMatchIn(lower) -> ProgrammingLanguage.JAVA
            Regex("c\\+\\+|\\bcpp\\b|سي\\s*بلس\\s*بلس").containsMatchIn(lower) -> ProgrammingLanguage.CPP
            Regex("\\bpython\\b|بايثون").containsMatchIn(lower) -> ProgrammingLanguage.PYTHON
            Regex("\\bkotlin\\b|كوتلن").containsMatchIn(lower) -> ProgrammingLanguage.KOTLIN
            Regex("c#|\\bcsharp\\b|سي\\s*شارب").containsMatchIn(lower) -> ProgrammingLanguage.CSHARP
            Regex("\\bsql\\b").containsMatchIn(lower) -> ProgrammingLanguage.SQL
            Regex("\\bjavascript\\b|\\bnode\\.js\\b").containsMatchIn(lower) -> ProgrammingLanguage.JAVASCRIPT
            Regex("\\btypescript\\b").containsMatchIn(lower) -> ProgrammingLanguage.TYPESCRIPT
            else -> ProgrammingLanguage.UNKNOWN
        }
    }

    private fun extractConstructorCount(text: String): Int? {
        val m = CONSTRUCTOR_COUNT_REGEX.find(text) ?: return null
        val token = m.groupValues[1].ifBlank { m.groupValues[2] }.ifBlank { m.groupValues[3] }
            .trim().lowercase(Locale.ROOT)
        return when (token) {
            "1", "one", "واحد" -> 1
            "2", "two", "اثنين", "اثنان" -> 2
            "3", "three", "ثلاثة", "ثلاث" -> 3
            "4", "four", "أربعة" -> 4
            "5", "five", "خمسة" -> 5
            else -> token.toIntOrNull()
        }
    }

    private fun parseSourceTableJson(obj: JSONObject?): SourceDataTableSpec? {
        if (obj == null) return null
        val headers = readStringArray(obj.optJSONArray("headers"))
        val rowsArr = obj.optJSONArray("rows")
        val rows = buildList {
            if (rowsArr != null) {
                for (i in 0 until rowsArr.length()) {
                    val elem = rowsArr.opt(i) ?: continue
                    val cells = when (elem) {
                        is JSONObject -> readStringArray(elem.optJSONArray("cells"))
                        is JSONArray -> readStringArray(elem)
                        else -> emptyList()
                    }
                    if (cells.isNotEmpty()) add(cells)
                }
            }
        }
        val unreadable = obj.optBoolean("unreadableCellsPresent", false) ||
            rows.flatten().any { UNREADABLE_MARKER_REGEX.containsMatchIn(it) }
        val details = obj.optString("unreadableDetails", "").trim()
        if (headers.isEmpty() && rows.isEmpty() && !unreadable) return null
        return SourceDataTableSpec(
            headers = headers,
            rows = rows,
            unreadableCellsPresent = unreadable,
            unreadableDetails = details,
        )
    }

    private fun extractMarkdownTable(text: String): SourceDataTableSpec? {
        val lines = text.lines().map { it.trim() }
        val sepRegex = Regex("^\\|?(?:\\s*:?-{2,}:?\\s*\\|)+\\s*:?-{2,}:?\\s*\\|?$")
        for (i in 0 until lines.size - 1) {
            if ('|' in lines[i] && sepRegex.matches(lines[i + 1])) {
                val headers = lines[i].trim('|').split('|').map { it.trim() }
                val rows = mutableListOf<List<String>>()
                var j = i + 2
                while (j < lines.size && '|' in lines[j]) {
                    val row = lines[j].trim('|').split('|').map { it.trim() }
                    if (row.any { it.isNotEmpty() }) rows.add(row)
                    j++
                }
                if (rows.isNotEmpty()) {
                    val unreadable = rows.flatten().any { UNREADABLE_MARKER_REGEX.containsMatchIn(it) }
                    return SourceDataTableSpec(
                        headers = headers,
                        rows = rows,
                        unreadableCellsPresent = unreadable,
                    )
                }
            }
        }
        return null
    }

    private fun readStringArray(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val v = arr.optString(i).trim()
                if (v.isNotEmpty() && v != "null") add(v)
            }
        }
    }

    private fun camelToSnake(input: String): String =
        input.replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").lowercase(Locale.ROOT)

    internal fun checkDelimiterBalance(code: String): List<String> {
        val sanitized = stripStringsAndComments(code)
        val stack = ArrayDeque<Char>()
        for (ch in sanitized) {
            when (ch) {
                '{', '(', '[' -> stack.addLast(ch)
                '}', ')', ']' -> {
                    val expected = when (ch) {
                        '}' -> '{'
                        ')' -> '('
                        else -> '['
                    }
                    if (stack.isEmpty() || stack.removeLast() != expected) {
                        return listOf("Unbalanced delimiter '$ch' in generated code.")
                    }
                }
            }
        }
        return if (stack.isNotEmpty()) {
            listOf("Unclosed delimiter '${stack.last()}' in generated code.")
        } else {
            emptyList()
        }
    }

    internal fun stripStringsAndComments(code: String): String {
        val out = StringBuilder(code.length)
        var i = 0
        while (i < code.length) {
            val ch = code[i]
            val next = code.getOrNull(i + 1)
            when {
                ch == '/' && next == '/' -> {
                    while (i < code.length && code[i] != '\n') i++
                }
                ch == '/' && next == '*' -> {
                    i += 2
                    while (i + 1 < code.length && !(code[i] == '*' && code[i + 1] == '/')) i++
                    i += 2
                }
                ch == '#' -> {
                    // C/C++ preprocessor or Python comment
                    while (i < code.length && code[i] != '\n') i++
                }
                ch == '"' -> {
                    i++
                    while (i < code.length) {
                        if (code[i] == '\\') {
                            i += 2
                        } else if (code[i] == '"') {
                            i++
                            break
                        } else {
                            i++
                        }
                    }
                    out.append("\"\"")
                }
                ch == '\'' -> {
                    i++
                    while (i < code.length) {
                        if (code[i] == '\\') {
                            i += 2
                        } else if (code[i] == '\'') {
                            i++
                            break
                        } else {
                            i++
                        }
                    }
                    out.append("''")
                }
                else -> {
                    out.append(ch)
                    i++
                }
            }
        }
        return out.toString()
    }

    internal fun hasStubMarkers(code: String): Boolean =
        INLINE_STUB_HALLUCINATION_REGEX.containsMatchIn(code)
}

private object JavaLanguageAnalyzer : ProgrammingLanguageAnalyzer {
    override val language: ProgrammingLanguage = ProgrammingLanguage.JAVA

    private val CLASS_DECL_REGEX = Regex("\\b(?:class|record|interface|enum)\\s+([A-Za-z_][A-Za-z0-9_]*)\\b")
    private val METHOD_DECL_REGEX = Regex(
        "(?:public|protected|private|static|final|abstract|synchronized|\\s)+[A-Za-z0-9_<>,\\[\\]?]+\\s+([a-zA-Z_][A-Za-z0-9_]*)\\s*\\([^;{}]*\\)\\s*(?:throws\\s+[A-Za-z0-9_,\\s]+)?\\{"
    )
    private val MAIN_REGEX = Regex("public\\s+static\\s+void\\s+main\\s*\\(\\s*String(?:\\[\\]|\\s*\\.\\.\\.)\\s+[a-zA-Z_][a-zA-Z0-9_]*\\s*\\)|static\\s+void\\s+main\\s*\\(")
    private val RESERVED_NOT_METHOD = setOf("if", "for", "while", "switch", "catch", "new", "return", "else", "synchronized")

    override fun inspect(code: String): CodeStructuralInspection {
        val stripped = ProgrammingSolutionValidator.stripStringsAndComments(code)
        val classes = CLASS_DECL_REGEX.findAll(stripped).map { it.groupValues[1] }.toSet()

        val ctorCounts = linkedMapOf<String, Int>()
        classes.forEach { cls ->
            val ctorRegex = Regex("\\b(?:public|protected|private)?\\s*${Regex.escape(cls)}\\s*\\([^;{}]*\\)\\s*(?:throws\\s+[A-Za-z0-9_,\\s]+)?\\{")
            val matches = ctorRegex.findAll(stripped).count { m ->
                val prefix = stripped.substring(maxOf(0, m.range.first - 6), m.range.first)
                !prefix.endsWith("new ")
            }
            ctorCounts[cls] = matches
        }

        val methods = METHOD_DECL_REGEX.findAll(stripped)
            .map { it.groupValues[1] }
            .filter { it !in RESERVED_NOT_METHOD && it !in classes }
            .toSet()

        val hasGetter = methods.any { it.startsWith("get") || it.startsWith("is") }
        val hasSetter = methods.any { it.startsWith("set") }
        val mismatchSignals = buildList {
            if ("def __init__(" in stripped || Regex("\\bdef\\s+\\w+\\s*\\(.*\\)\\s*:").containsMatchIn(stripped)) {
                add("Code uses Python syntax ('def ...:') even though Java was requested.")
            }
            if ("std::cout" in code || "#include <iostream>" in code) {
                add("Code uses C++ iostream/syntax even though Java was requested.")
            }
        }

        return CodeStructuralInspection(
            declaredClasses = classes,
            constructorsByClass = ctorCounts,
            declaredMethods = methods,
            hasMainEntryPoint = MAIN_REGEX.containsMatchIn(stripped),
            hasGettersAndSetters = hasGetter && hasSetter,
            syntaxBalanceIssues = ProgrammingSolutionValidator.checkDelimiterBalance(code),
            hasIncompleteStubs = ProgrammingSolutionValidator.hasStubMarkers(code),
            languageMismatchSignals = mismatchSignals,
        )
    }
}

private object CppLanguageAnalyzer : ProgrammingLanguageAnalyzer {
    override val language: ProgrammingLanguage = ProgrammingLanguage.CPP

    private val CLASS_DECL_REGEX = Regex("\\b(?:class|struct)\\s+([A-Za-z_][A-Za-z0-9_]*)\\b")
    private val METHOD_DECL_REGEX = Regex("\\b[A-Za-z_][A-Za-z0-9_:<>*&\\s]+\\s+([a-zA-Z_][A-Za-z0-9_]*)\\s*\\([^;{}]*\\)\\s*(?:const)?\\s*(?:override)?\\s*\\{")
    private val MAIN_REGEX = Regex("\\b(?:int|void)\\s+main\\s*\\(")

    override fun inspect(code: String): CodeStructuralInspection {
        val stripped = ProgrammingSolutionValidator.stripStringsAndComments(code)
        val classes = CLASS_DECL_REGEX.findAll(stripped).map { it.groupValues[1] }.toSet()

        val ctorCounts = linkedMapOf<String, Int>()
        classes.forEach { cls ->
            val ctorRegex = Regex("(?:^|[\\s;{}:])(?:explicit\\s+)?${Regex.escape(cls)}\\s*\\([^)]*\\)\\s*(?::[^{;]+)?\\{")
            ctorCounts[cls] = ctorRegex.findAll(stripped).count()
        }

        val methods = METHOD_DECL_REGEX.findAll(stripped)
            .map { it.groupValues[1] }
            .filter { it !in classes && it !in setOf("if", "for", "while", "switch", "catch") }
            .toSet()

        val hasGetter = methods.any { it.startsWith("get", ignoreCase = true) || it.startsWith("is", ignoreCase = true) }
        val hasSetter = methods.any { it.startsWith("set", ignoreCase = true) }
        val mismatchSignals = buildList {
            if ("public static void main" in stripped || "System.out.println" in code) {
                add("Code uses Java syntax ('System.out' / Java main) instead of C++.")
            }
            if ("def __init__(" in stripped) {
                add("Code uses Python syntax instead of C++.")
            }
        }

        return CodeStructuralInspection(
            declaredClasses = classes,
            constructorsByClass = ctorCounts,
            declaredMethods = methods,
            hasMainEntryPoint = MAIN_REGEX.containsMatchIn(stripped),
            hasGettersAndSetters = hasGetter && hasSetter,
            syntaxBalanceIssues = ProgrammingSolutionValidator.checkDelimiterBalance(code),
            hasIncompleteStubs = ProgrammingSolutionValidator.hasStubMarkers(code),
            languageMismatchSignals = mismatchSignals,
        )
    }
}

private object PythonLanguageAnalyzer : ProgrammingLanguageAnalyzer {
    override val language: ProgrammingLanguage = ProgrammingLanguage.PYTHON

    private val CLASS_DECL_REGEX = Regex("^\\s*class\\s+([A-Za-z_][A-Za-z0-9_]*)", RegexOption.MULTILINE)
    private val DEF_DECL_REGEX = Regex("^\\s*(?:async\\s+)?def\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*\\(", RegexOption.MULTILINE)
    private val MAIN_REGEX = Regex("if\\s+__name__\\s*==\\s*[\"']__main__[\"']\\s*:|\\bdef\\s+main\\s*\\(")

    override fun inspect(code: String): CodeStructuralInspection {
        val stripped = ProgrammingSolutionValidator.stripStringsAndComments(code)
        val classes = CLASS_DECL_REGEX.findAll(stripped).map { it.groupValues[1] }.toSet()
        val defs = DEF_DECL_REGEX.findAll(stripped).map { it.groupValues[1] }.toList()
        val methods = defs.toSet()

        // Python expresses multiple constructors via @classmethod / default arguments on __init__
        val initCount = defs.count { it == "__init__" }
        val classmethodFactories = Regex("@classmethod\\s+def\\s+([A-Za-z_][A-Za-z0-9_]*)").findAll(stripped).count()
        val initHasOptionalArgs = Regex("def\\s+__init__\\s*\\([^)]*=").containsMatchIn(stripped)
        val effectiveCtors = maxOf(initCount + classmethodFactories, if (initHasOptionalArgs) 2 else initCount)
        val ctorCounts = classes.associateWith { effectiveCtors }

        val hasGetter = defs.any { it.startsWith("get_") || it.startsWith("get") } || "@property" in stripped
        val hasSetter = defs.any { it.startsWith("set_") || it.startsWith("set") } || ".setter" in stripped
        val hasDriver = MAIN_REGEX.containsMatchIn(stripped) ||
            (classes.any { cls -> Regex("\\b${Regex.escape(cls)}\\s*\\(").containsMatchIn(stripped) } && "print(" in stripped)

        val mismatchSignals = buildList {
            if ("public static void main" in stripped || "System.out.println" in code) {
                add("Code uses Java syntax instead of Python.")
            }
            if ("std::cout" in code || "#include <iostream>" in code) {
                add("Code uses C++ syntax instead of Python.")
            }
        }

        return CodeStructuralInspection(
            declaredClasses = classes,
            constructorsByClass = ctorCounts,
            declaredMethods = methods,
            hasMainEntryPoint = hasDriver,
            hasGettersAndSetters = hasGetter && hasSetter,
            syntaxBalanceIssues = ProgrammingSolutionValidator.checkDelimiterBalance(code),
            hasIncompleteStubs = ProgrammingSolutionValidator.hasStubMarkers(code),
            languageMismatchSignals = mismatchSignals,
        )
    }
}

private object KotlinLanguageAnalyzer : ProgrammingLanguageAnalyzer {
    override val language: ProgrammingLanguage = ProgrammingLanguage.KOTLIN

    private val CLASS_DECL_REGEX = Regex("\\b(?:data\\s+|open\\s+|abstract\\s+)?class\\s+([A-Za-z_][A-Za-z0-9_]*)")
    private val FUN_DECL_REGEX = Regex("\\bfun\\s+([a-zA-Z_][A-Za-z0-9_]*)\\s*\\(")
    private val MAIN_REGEX = Regex("\\bfun\\s+main\\s*\\(")

    override fun inspect(code: String): CodeStructuralInspection {
        val stripped = ProgrammingSolutionValidator.stripStringsAndComments(code)
        val classes = CLASS_DECL_REGEX.findAll(stripped).map { it.groupValues[1] }.toSet()
        val ctorCounts = linkedMapOf<String, Int>()
        classes.forEach { cls ->
            val hasPrimary = Regex("\\bclass\\s+${Regex.escape(cls)}\\s*(?:constructor\\s*)?\\(").containsMatchIn(stripped)
            val secondaryCount = Regex("\\bconstructor\\s*\\(").findAll(stripped).count()
            ctorCounts[cls] = (if (hasPrimary) 1 else 0) + secondaryCount
        }
        val methods = FUN_DECL_REGEX.findAll(stripped).map { it.groupValues[1] }.toSet()
        val hasGetterSetter = (methods.any { it.startsWith("get") } && methods.any { it.startsWith("set") }) ||
            Regex("\\bvar\\s+[a-zA-Z_][A-Za-z0-9_]*").containsMatchIn(stripped)

        return CodeStructuralInspection(
            declaredClasses = classes,
            constructorsByClass = ctorCounts,
            declaredMethods = methods,
            hasMainEntryPoint = MAIN_REGEX.containsMatchIn(stripped),
            hasGettersAndSetters = hasGetterSetter,
            syntaxBalanceIssues = ProgrammingSolutionValidator.checkDelimiterBalance(code),
            hasIncompleteStubs = ProgrammingSolutionValidator.hasStubMarkers(code),
        )
    }
}

private object CSharpLanguageAnalyzer : ProgrammingLanguageAnalyzer {
    override val language: ProgrammingLanguage = ProgrammingLanguage.CSHARP

    private val CLASS_DECL_REGEX = Regex("\\b(?:class|record|struct)\\s+([A-Za-z_][A-Za-z0-9_]*)\\b")
    private val METHOD_DECL_REGEX = Regex("(?:public|protected|private|internal|static|virtual|override|async|\\s)+[A-Za-z0-9_<>,\\[\\]?]+\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*\\(")
    private val MAIN_REGEX = Regex("\\bstatic\\s+(?:async\\s+)?(?:void|int|Task)\\s+Main\\s*\\(")

    override fun inspect(code: String): CodeStructuralInspection {
        val stripped = ProgrammingSolutionValidator.stripStringsAndComments(code)
        val classes = CLASS_DECL_REGEX.findAll(stripped).map { it.groupValues[1] }.toSet()
        val ctorCounts = classes.associateWith { cls ->
            Regex("\\b(?:public|protected|private)?\\s*${Regex.escape(cls)}\\s*\\([^;{}]*\\)\\s*(?::\\s*(?:this|base)\\([^)]*\\))?\\s*\\{")
                .findAll(stripped).count()
        }
        val methods = METHOD_DECL_REGEX.findAll(stripped).map { it.groupValues[1] }.filter { it !in classes }.toSet()
        val hasProps = ("get;" in stripped && "set;" in stripped) ||
            (methods.any { it.startsWith("Get", ignoreCase = true) } && methods.any { it.startsWith("Set", ignoreCase = true) })

        return CodeStructuralInspection(
            declaredClasses = classes,
            constructorsByClass = ctorCounts,
            declaredMethods = methods,
            hasMainEntryPoint = MAIN_REGEX.containsMatchIn(stripped),
            hasGettersAndSetters = hasProps,
            syntaxBalanceIssues = ProgrammingSolutionValidator.checkDelimiterBalance(code),
            hasIncompleteStubs = ProgrammingSolutionValidator.hasStubMarkers(code),
        )
    }
}

private class GenericBraceLanguageAnalyzer(
    override val language: ProgrammingLanguage,
) : ProgrammingLanguageAnalyzer {
    private val CLASS_REGEX = Regex("\\b(?:class|struct)\\s+([A-Za-z_][A-Za-z0-9_]*)\\b")
    private val FN_REGEX = Regex("\\b(?:function|fn|fun|def|void|int|double|float|String|boolean|bool)\\s+([a-zA-Z_][A-Za-z0-9_]*)\\s*\\(")

    override fun inspect(code: String): CodeStructuralInspection {
        val stripped = ProgrammingSolutionValidator.stripStringsAndComments(code)
        val classes = CLASS_REGEX.findAll(stripped).map { it.groupValues[1] }.toSet()
        val methods = FN_REGEX.findAll(stripped).map { it.groupValues[1] }.toSet()
        return CodeStructuralInspection(
            declaredClasses = classes,
            constructorsByClass = emptyMap(),
            declaredMethods = methods,
            hasMainEntryPoint = Regex("\\bmain\\s*\\(").containsMatchIn(stripped),
            hasGettersAndSetters = methods.any { it.startsWith("get", ignoreCase = true) } &&
                methods.any { it.startsWith("set", ignoreCase = true) },
            syntaxBalanceIssues = ProgrammingSolutionValidator.checkDelimiterBalance(code),
            hasIncompleteStubs = ProgrammingSolutionValidator.hasStubMarkers(code),
        )
    }
}
