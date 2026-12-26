package com.example.ui.solution

import com.hrm.latex.parser.LatexParser
import com.hrm.latex.parser.ParseDiagnostic
import com.hrm.latex.parser.model.LatexNode

sealed interface MathSegment {
    data class PlainText(val text: String) : MathSegment
    data class InlineMath(val latex: String, val rawOriginal: String) : MathSegment
    data class DisplayMath(val latex: String, val rawOriginal: String) : MathSegment
}

data class MathValidationResult(
    val isValidForLatexRenderer: Boolean,
    val normalizedLatex: String,
    val originalExpression: String,
    val rejectionReason: String? = null,
)

/**
 * Conservative, failure-safe parser and validator for mathematical expressions embedded in
 * Classic UI and Intelligent UI text, as well as standalone LaTeX formulas.
 *
 * Guarantees:
 * - Never throws on malformed or adversarial inputs.
 * - Preserves exact original text on any validation/parse failure.
 * - Avoids false positives on currency, URLs, snake_case identifiers, and programming code.
 */
object MathExpressionParser {

    const val MAX_LATEX_LENGTH = 1200
    private const val MAX_BRACE_DEPTH = 32

    private val MATH_ENVIRONMENTS = setOf(
        "equation", "equation*",
        "align", "align*", "aligned",
        "gather", "gather*", "gathered",
        "matrix", "pmatrix", "bmatrix", "Bmatrix", "vmatrix", "Vmatrix",
        "cases", "dcases", "rcases",
        "array", "split",
    )

    private val REJECTED_DIAGNOSTIC_CATEGORIES = setOf(
        ParseDiagnostic.Category.UNKNOWN_COMMAND,
        ParseDiagnostic.Category.MISSING_BRACE,
        ParseDiagnostic.Category.MISSING_BRACKET,
        ParseDiagnostic.Category.MISMATCHED_ENVIRONMENT,
        ParseDiagnostic.Category.INVALID_ARGUMENT,
        ParseDiagnostic.Category.UNEXPECTED_TOKEN,
        ParseDiagnostic.Category.MACRO_ERROR,
    )

    private val SAFE_BARE_LATEX_COMMANDS = setOf(
        "frac", "dfrac", "tfrac", "cfrac",
        "sqrt", "sum", "prod", "coprod",
        "int", "iint", "iiint", "oint",
        "lim", "limsup", "liminf",
        "binom", "tbinom", "dbinom",
        "vec", "hat", "bar", "overline", "underline", "dot", "ddot", "tilde",
        "alpha", "beta", "gamma", "delta", "epsilon", "varepsilon", "zeta", "eta",
        "theta", "vartheta", "iota", "kappa", "lambda", "mu", "nu", "xi", "pi",
        "varpi", "rho", "varrho", "sigma", "varsigma", "tau", "upsilon", "phi",
        "varphi", "chi", "psi", "omega",
        "Gamma", "Delta", "Theta", "Lambda", "Xi", "Pi", "Sigma", "Upsilon",
        "Phi", "Psi", "Omega",
        "times", "cdot", "div", "pm", "mp", "leq", "le", "geq", "ge",
        "neq", "ne", "approx", "equiv", "propto", "sim", "simeq", "cong",
        "infty", "partial", "nabla", "forall", "exists", "nexists",
        "in", "notin", "subset", "subseteq", "supset", "supseteq",
        "cup", "cap", "setminus", "emptyset",
        "rightarrow", "Rightarrow", "leftarrow", "Leftarrow",
        "leftrightarrow", "Leftrightarrow", "mapsto",
        "mathbf", "mathrm", "mathbb", "mathcal", "text",
    )

    private val URL_REGEX = Regex("""https?://[^\s)\]]+|www\.[^\s)\]]+""", RegexOption.IGNORE_CASE)
    private val SCIENTIFIC_POWER_REGEX = Regex(
        """(?<![\w.])(\d+(?:\.\d+)?)\s*([*×])\s*10\^(\{-?\d+\}|-?\d+)(?![\w])"""
    )
    private val POWER_TEN_REGEX = Regex("""(?<![\w.])10\^(\{-?\d+\}|-?\d+)(?![\w])""")
    private val UNIT_OR_VAR_POWER_REGEX = Regex(
        """(?<![\w\\])([A-Za-z](?:/[A-Za-z])?)\^(\{-?[A-Za-z0-9+\-]+\}|-?\d+|[A-Za-z])(?![\w])"""
    )
    private val LEFT_CMD_REGEX = Regex("""\\left(?![a-zA-Z])""")
    private val RIGHT_CMD_REGEX = Regex("""\\right(?![a-zA-Z])""")
    private val BEGIN_ENV_REGEX = Regex("""\\begin\{([A-Za-z0-9*]+)\}""")
    private val END_ENV_REGEX = Regex("""\\end\{([A-Za-z0-9*]+)\}""")
    private val PLAIN_NUMERIC_LITERAL_REGEX = Regex("""^(?:\d+(?:\.\d+)*|\d{1,3}(?:,\d{3})+(?:\.\d+)?)$""")
    private val HEX_RADIX_LITERAL_REGEX = Regex("""^(?=[0-9A-F.]*\d)[0-9A-F]+(?:\.[0-9A-F]+)?$""")
    private val TEXT_COMMAND_REGEX = Regex("""\\(?:text|mathrm|textbf|textit|textrm|operatorname)\{[^{}]*\}""")
    private val PROSE_SPAN_REGEX = Regex("""(?:[A-Za-z]{2,}\s+[A-Za-z]{2,}|\d+\s+[A-Za-z]{2,}|[A-Za-z]{2,}\s+\d+)""")
    private val MATH_OPERATOR_OR_SCRIPT_CHARS = charArrayOf('\\', '^', '_', '=', '<', '>', '+', '-', '*', '×', '÷', '±')

    // Repairs LaTeX commands corrupted when a JSON parser interprets single-backslash escapes:
    // e.g. "\times" -> '\t' + "imes", "\frac" -> '\u000C' + "rac", "\beta" -> '\u0008' + "eta",
    // "\right" -> '\r' + "ight", "\text" -> '\t' + "ext".
    private val CORRUPTED_TAB_CMD_REGEX = Regex(
        """\t(imes|ext|heta|au|ilde|o(?![a-zA-Z])|an(?![a-zA-Z])|frac|riangle|op(?![a-zA-Z])|binom|dashv|o\b)"""
    )
    private val CORRUPTED_FORMFEED_CMD_REGEX = Regex("""\u000C(rac|orall|lat|box)""")
    private val CORRUPTED_BACKSPACE_CMD_REGEX = Regex("""\u0008(eta|inom|ar(?![a-zA-Z])|egin|ot(?![a-zA-Z])|ullet|mod)""")
    private val CORRUPTED_CR_CMD_REGEX = Regex("""\r(ight(?:arrow)?|ho(?![a-zA-Z])|angle|ceil|floor|m(?![a-zA-Z]))""")
    private val CORRUPTED_LF_CMD_REGEX = Regex("""\n(eq(?![a-zA-Z])|e(?![a-zA-Z])|abla|otin(?![a-zA-Z])|ot(?![a-zA-Z])|eg(?![a-zA-Z]))""")
    // Also restores stripped `imes` when immediately wedged between math operands (e.g. "0.225_{10}imes2", "6imes64").
    private val STRIPPED_IMES_BETWEEN_MATH_REGEX = Regex("""([0-9}\])])imes(?=\s*[0-9({\\a-zA-Z-])""")
    private val STRIPPED_IMES_IN_MATH_SPAN_REGEX = Regex("""(?<![a-zA-Z])imes(?=\s*[0-9({\\a-zA-Z-])""")

    /**
     * Repairs LaTeX commands damaged by unescaped single backslashes in JSON strings
     * (both live responses and previously saved Firestore documents).
     * Never modifies normal English words (like "times", "primes", "sometimes") or Windows paths.
     */
    fun repairCorruptedLatexEscapes(input: String, insideMathSpan: Boolean = false): String {
        if (input.isEmpty()) return input
        var repaired = input
        if ('\t' in repaired) {
            repaired = CORRUPTED_TAB_CMD_REGEX.replace(repaired) { "\\t${it.groupValues[1]}" }
        }
        if ('\u000C' in repaired) {
            repaired = CORRUPTED_FORMFEED_CMD_REGEX.replace(repaired) { "\\f${it.groupValues[1]}" }
        }
        if ('\u0008' in repaired) {
            repaired = CORRUPTED_BACKSPACE_CMD_REGEX.replace(repaired) { "\\b${it.groupValues[1]}" }
        }
        if ('\r' in repaired) {
            repaired = CORRUPTED_CR_CMD_REGEX.replace(repaired) { "\\r${it.groupValues[1]}" }
        }
        if ('\n' in repaired) {
            repaired = CORRUPTED_LF_CMD_REGEX.replace(repaired) { "\\n${it.groupValues[1]}" }
        }
        if (repaired.contains("imes")) {
            repaired = if (insideMathSpan) {
                STRIPPED_IMES_BETWEEN_MATH_REGEX.replace(repaired) { "${it.groupValues[1]}\\times " }
                    .let { STRIPPED_IMES_IN_MATH_SPAN_REGEX.replace(it) { "\\times " } }
            } else {
                STRIPPED_IMES_BETWEEN_MATH_REGEX.replace(repaired) { "${it.groupValues[1]}\\times " }
            }
        }
        return repaired
    }

    fun stripMathDelimiters(raw: String): String {
        var current = raw.trim()
        when {
            current.startsWith("$$") && current.endsWith("$$") && current.length > 4 -> {
                current = current.substring(2, current.length - 2).trim()
            }
            current.startsWith("\\[") && current.endsWith("\\]") && current.length > 4 -> {
                current = current.substring(2, current.length - 2).trim()
            }
            current.startsWith("\\(") && current.endsWith("\\)") && current.length > 4 -> {
                current = current.substring(2, current.length - 2).trim()
            }
            current.startsWith("$") && current.endsWith("$") && current.length > 2 &&
                !current.startsWith("$$") -> {
                current = current.substring(1, current.length - 1).trim()
            }
        }
        return current
    }

    fun validateForLatexRenderer(rawExpression: String): MathValidationResult {
        if (rawExpression.isBlank()) {
            return MathValidationResult(
                isValidForLatexRenderer = false,
                normalizedLatex = "",
                originalExpression = rawExpression,
                rejectionReason = "empty",
            )
        }
        val candidate = repairCorruptedLatexEscapes(stripMathDelimiters(rawExpression))
        if (candidate.isBlank()) {
            return MathValidationResult(
                isValidForLatexRenderer = false,
                normalizedLatex = "",
                originalExpression = rawExpression,
                rejectionReason = "empty_after_strip",
            )
        }
        if (candidate.length > MAX_LATEX_LENGTH) {
            return MathValidationResult(
                isValidForLatexRenderer = false,
                normalizedLatex = candidate,
                originalExpression = rawExpression,
                rejectionReason = "exceeds_max_length",
            )
        }
        val structuralIssue = checkStructuralBalance(candidate)
        if (structuralIssue != null) {
            return MathValidationResult(
                isValidForLatexRenderer = false,
                normalizedLatex = candidate,
                originalExpression = rawExpression,
                rejectionReason = structuralIssue,
            )
        }

        return try {
            val parseResult = LatexParser().parseWithDiagnostics(candidate)
            val hasBlockingDiagnostic = parseResult.errors.isNotEmpty() ||
                parseResult.diagnostics.any { diag ->
                    diag.severity == ParseDiagnostic.Severity.ERROR ||
                        diag.category in REJECTED_DIAGNOSTIC_CATEGORIES
                }
            val hasErrorNode = containsErrorNode(parseResult.document)
            val isEmptyAst = parseResult.document.children().isEmpty()

            if (hasBlockingDiagnostic || hasErrorNode || isEmptyAst) {
                val reason = when {
                    hasErrorNode -> "ast_error_node"
                    parseResult.errors.isNotEmpty() -> parseResult.errors.first().category.name.lowercase()
                    hasBlockingDiagnostic -> parseResult.diagnostics.first {
                        it.severity == ParseDiagnostic.Severity.ERROR || it.category in REJECTED_DIAGNOSTIC_CATEGORIES
                    }.category.name.lowercase()
                    else -> "empty_ast"
                }
                MathValidationResult(
                    isValidForLatexRenderer = false,
                    normalizedLatex = candidate,
                    originalExpression = rawExpression,
                    rejectionReason = reason,
                )
            } else {
                MathValidationResult(
                    isValidForLatexRenderer = true,
                    normalizedLatex = candidate,
                    originalExpression = rawExpression,
                    rejectionReason = null,
                )
            }
        } catch (t: Throwable) {
            MathValidationResult(
                isValidForLatexRenderer = false,
                normalizedLatex = candidate,
                originalExpression = rawExpression,
                rejectionReason = t::class.simpleName ?: "parse_exception",
            )
        }
    }

    fun containsPotentialMath(segments: List<MathSegment>): Boolean =
        segments.any { it !is MathSegment.PlainText }

    fun shouldRenderWholeStructuredFormula(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_LATEX_LENGTH) return false
        if (trimmed.contains("$") || trimmed.contains("\\(") || trimmed.contains("\\[")) return false
        val hasLatexCmd = Regex("""\\([A-Za-z]+)""").findAll(trimmed)
            .any { it.groupValues[1] in SAFE_BARE_LATEX_COMMANDS }
        if (!hasLatexCmd) return false
        return validateForLatexRenderer(trimmed).isValidForLatexRenderer
    }

    fun segmentTextWithMath(
        raw: String,
        detectBareMath: Boolean = true,
    ): List<MathSegment> {
        if (raw.isEmpty()) return emptyList()
        val normalizedInput = repairCorruptedLatexEscapes(raw, insideMathSpan = false)

        val result = mutableListOf<MathSegment>()
        val textBuffer = StringBuilder()
        var i = 0

        fun flushPlainText() {
            if (textBuffer.isNotEmpty()) {
                val content = textBuffer.toString()
                val last = result.lastOrNull()
                if (last is MathSegment.PlainText) {
                    result[result.lastIndex] = MathSegment.PlainText(last.text + content)
                } else {
                    result.add(MathSegment.PlainText(content))
                }
                textBuffer.setLength(0)
            }
        }

        while (i < normalizedInput.length) {
            val ch = normalizedInput[i]

            // 1. Preserve inline code spans verbatim (`...`)
            if (ch == '`' && !isEscapedAt(normalizedInput, i)) {
                val close = findClosingBacktick(normalizedInput, i + 1)
                if (close != -1) {
                    textBuffer.append(normalizedInput, i, close + 1)
                    i = close + 1
                    continue
                }
            }

            // 2. Preserve URLs verbatim
            if ((ch == 'h' || ch == 'H' || ch == 'w' || ch == 'W') &&
                (normalizedInput.startsWith("http://", i, ignoreCase = true) ||
                    normalizedInput.startsWith("https://", i, ignoreCase = true) ||
                    normalizedInput.startsWith("www.", i, ignoreCase = true))
            ) {
                val urlMatch = URL_REGEX.matchAt(normalizedInput, i)
                if (urlMatch != null) {
                    textBuffer.append(urlMatch.value)
                    i = urlMatch.range.last + 1
                    continue
                }
            }

            // 3. Display math $$...$$
            if (ch == '$' && i + 1 < normalizedInput.length && normalizedInput[i + 1] == '$' && !isEscapedAt(normalizedInput, i)) {
                val close = findClosingDoubleDollar(normalizedInput, i + 2)
                if (close != -1) {
                    val inner = repairCorruptedLatexEscapes(
                        normalizedInput.substring(i + 2, close).trim(),
                        insideMathSpan = true,
                    )
                    if (inner.isNotEmpty()) {
                        flushPlainText()
                        result.add(
                            MathSegment.DisplayMath(
                                latex = inner,
                                rawOriginal = normalizedInput.substring(i, close + 2),
                            )
                        )
                        i = close + 2
                        continue
                    }
                }
            }

            // 4. Display math \[...\]
            if (ch == '\\' && i + 1 < normalizedInput.length && normalizedInput[i + 1] == '[' && !isEscapedAt(normalizedInput, i)) {
                val close = findClosingBracketMath(normalizedInput, i + 2, ']')
                if (close != -1) {
                    val inner = repairCorruptedLatexEscapes(
                        normalizedInput.substring(i + 2, close).trim(),
                        insideMathSpan = true,
                    )
                    if (inner.isNotEmpty()) {
                        flushPlainText()
                        result.add(
                            MathSegment.DisplayMath(
                                latex = inner,
                                rawOriginal = normalizedInput.substring(i, close + 2),
                            )
                        )
                        i = close + 2
                        continue
                    }
                }
            }

            // 5. Inline math \(...\)
            if (ch == '\\' && i + 1 < normalizedInput.length && normalizedInput[i + 1] == '(' && !isEscapedAt(normalizedInput, i)) {
                val close = findClosingBracketMath(normalizedInput, i + 2, ')')
                if (close != -1 && !normalizedInput.substring(i + 2, close).contains("\n\n")) {
                    val inner = repairCorruptedLatexEscapes(
                        normalizedInput.substring(i + 2, close).trim(),
                        insideMathSpan = true,
                    )
                    if (inner.isNotEmpty()) {
                        flushPlainText()
                        result.add(
                            MathSegment.InlineMath(
                                latex = inner,
                                rawOriginal = normalizedInput.substring(i, close + 2),
                            )
                        )
                        i = close + 2
                        continue
                    }
                }
            }

            // 6. Display math \begin{env}...\end{env}
            if (ch == '\\' && normalizedInput.startsWith("\\begin{", i) && !isEscapedAt(normalizedInput, i)) {
                val beginMatch = BEGIN_ENV_REGEX.matchAt(normalizedInput, i)
                if (beginMatch != null && beginMatch.groupValues[1] in MATH_ENVIRONMENTS) {
                    val endTag = "\\end{${beginMatch.groupValues[1]}}"
                    val endIdx = normalizedInput.indexOf(endTag, beginMatch.range.last + 1)
                    if (endIdx != -1) {
                        val endPos = endIdx + endTag.length
                        val fullEnv = repairCorruptedLatexEscapes(
                            normalizedInput.substring(i, endPos),
                            insideMathSpan = true,
                        )
                        flushPlainText()
                        result.add(MathSegment.DisplayMath(latex = fullEnv, rawOriginal = normalizedInput.substring(i, endPos)))
                        i = endPos
                        continue
                    }
                }
            }

            // 7. Inline math $...$ (currency-safe and cross-pair prose-safe)
            if (ch == '$' && !isEscapedAt(normalizedInput, i) && !(i + 1 < normalizedInput.length && normalizedInput[i + 1] == '$')) {
                val close = findClosingSingleDollarSameLine(normalizedInput, i + 1)
                if (close != -1) {
                    val rawInner = normalizedInput.substring(i + 1, close)
                    val trimmedInner = repairCorruptedLatexEscapes(rawInner.trim(), insideMathSpan = true)
                    val charAfterClose = normalizedInput.getOrNull(close + 1)
                    if (trimmedInner.isNotEmpty() && !isInvalidSingleDollarMath(rawInner, charAfterClose)) {
                        if (isPlainNumericOrRadixLiteral(trimmedInner)) {
                            // Unwrap redundant $...$ around plain numbers / uppercase hex literals
                            // so they render cleanly in upright body font without raw '$' symbols.
                            textBuffer.append(trimmedInner)
                        } else {
                            flushPlainText()
                            result.add(
                                MathSegment.InlineMath(
                                    latex = trimmedInner,
                                    rawOriginal = normalizedInput.substring(i, close + 1),
                                )
                            )
                        }
                        i = close + 1
                        continue
                    }
                }
            }

            // 8. Conservative bare math detection (only safe commands & explicit scientific notation)
            if (detectBareMath) {
                if (ch == '\\' && !isEscapedAt(normalizedInput, i)) {
                    val bareCommandSpan = matchBareLatexCommandSpan(normalizedInput, i)
                    if (bareCommandSpan != null) {
                        val spanText = normalizedInput.substring(i, bareCommandSpan)
                        flushPlainText()
                        result.add(MathSegment.InlineMath(latex = spanText, rawOriginal = spanText))
                        i = bareCommandSpan
                        continue
                    }
                }

                if (ch.isDigit()) {
                    val sciMatch = SCIENTIFIC_POWER_REGEX.matchAt(normalizedInput, i)
                    if (sciMatch != null) {
                        val mantissa = sciMatch.groupValues[1]
                        val exp = braceExponent(sciMatch.groupValues[3])
                        val original = sciMatch.value
                        flushPlainText()
                        result.add(
                            MathSegment.InlineMath(
                                latex = "$mantissa \\times 10^{$exp}",
                                rawOriginal = original,
                            )
                        )
                        i = sciMatch.range.last + 1
                        continue
                    }
                    val tenMatch = POWER_TEN_REGEX.matchAt(normalizedInput, i)
                    if (tenMatch != null) {
                        val exp = braceExponent(tenMatch.groupValues[1])
                        val original = tenMatch.value
                        flushPlainText()
                        result.add(
                            MathSegment.InlineMath(
                                latex = "10^{$exp}",
                                rawOriginal = original,
                            )
                        )
                        i = tenMatch.range.last + 1
                        continue
                    }
                }

                if (ch.isLetter()) {
                    val prevChar = normalizedInput.getOrNull(i - 1)
                    if (prevChar == null || (!prevChar.isLetterOrDigit() && prevChar != '_' && prevChar != '\\')) {
                        val unitOrVarMatch = UNIT_OR_VAR_POWER_REGEX.matchAt(normalizedInput, i)
                        if (unitOrVarMatch != null) {
                            val base = unitOrVarMatch.groupValues[1]
                            val exp = braceExponent(unitOrVarMatch.groupValues[2])
                            val latexBase = if (base.contains('/')) "\\mathrm{$base}" else base
                            val original = unitOrVarMatch.value
                            flushPlainText()
                            result.add(
                                MathSegment.InlineMath(
                                    latex = "$latexBase^{$exp}",
                                    rawOriginal = original,
                                )
                            )
                            i = unitOrVarMatch.range.last + 1
                            continue
                        }
                    }
                }
            }

            textBuffer.append(ch)
            i++
        }

        flushPlainText()
        return result
    }

    private fun checkStructuralBalance(latex: String): String? {
        var depth = 0
        var i = 0
        while (i < latex.length) {
            val ch = latex[i]
            if (ch == '\\') {
                i += 2
                continue
            }
            if (ch == '{') {
                depth++
                if (depth > MAX_BRACE_DEPTH) return "brace_depth_exceeded"
            } else if (ch == '}') {
                depth--
                if (depth < 0) return "unmatched_closing_brace"
            }
            i++
        }
        if (depth != 0) return "unclosed_brace"

        val leftCount = LEFT_CMD_REGEX.findAll(latex).count()
        val rightCount = RIGHT_CMD_REGEX.findAll(latex).count()
        if (leftCount != rightCount) return "unbalanced_left_right"

        val envStack = ArrayDeque<String>()
        val beginTokens = BEGIN_ENV_REGEX.findAll(latex).map { it.range.first to ("begin" to it.groupValues[1]) }
        val endTokens = END_ENV_REGEX.findAll(latex).map { it.range.first to ("end" to it.groupValues[1]) }
        val envEvents = (beginTokens + endTokens).sortedBy { it.first }
        for ((_, event) in envEvents) {
            if (event.first == "begin") {
                envStack.addLast(event.second)
            } else {
                if (envStack.isEmpty() || envStack.removeLast() != event.second) {
                    return "mismatched_environment"
                }
            }
        }
        if (envStack.isNotEmpty()) return "unclosed_environment"

        return null
    }

    private fun containsErrorNode(node: LatexNode): Boolean {
        if (node is LatexNode.Error) return true
        for (child in node.children()) {
            if (containsErrorNode(child)) return true
        }
        return false
    }

    private fun isEscapedAt(text: String, index: Int): Boolean {
        var backslashes = 0
        var pos = index - 1
        while (pos >= 0 && text[pos] == '\\') {
            backslashes++
            pos--
        }
        return backslashes % 2 == 1
    }

    private fun findClosingBacktick(text: String, start: Int): Int {
        var pos = start
        while (pos < text.length) {
            if (text[pos] == '\n') return -1
            if (text[pos] == '`' && !isEscapedAt(text, pos)) return pos
            pos++
        }
        return -1
    }

    private fun findClosingDoubleDollar(text: String, start: Int): Int {
        var pos = start
        while (pos + 1 < text.length) {
            if (text[pos] == '$' && text[pos + 1] == '$' && !isEscapedAt(text, pos)) {
                return pos
            }
            pos++
        }
        return -1
    }

    private fun findClosingBracketMath(text: String, start: Int, closeChar: Char): Int {
        var pos = start
        while (pos + 1 < text.length) {
            if (text[pos] == '\\' && text[pos + 1] == closeChar && !isEscapedAt(text, pos)) {
                return pos
            }
            pos++
        }
        return -1
    }

    private fun findClosingSingleDollarSameLine(text: String, start: Int): Int {
        var pos = start
        while (pos < text.length) {
            val c = text[pos]
            if (c == '\n') return -1
            if (c == '$' && !isEscapedAt(text, pos)) {
                if (pos + 1 < text.length && text[pos + 1] == '$') {
                    return -1
                }
                return pos
            }
            pos++
        }
        return -1
    }

    private fun isInvalidSingleDollarMath(rawInner: String, charAfterClose: Char?): Boolean {
        if (charAfterClose != null && charAfterClose.isDigit()) return true
        val trimmed = rawInner.trim()
        if (trimmed.isEmpty()) return true
        // Reject leading prose punctuation followed by whitespace (cross-pair capture between two $...$ spans)
        if (rawInner.startsWith(", ") || rawInner.startsWith("; ") || rawInner.startsWith(": ")) return true
        // Standard inline-math rule: disallow whitespace immediately after opening '$' or before closing '$'
        // unless the inner text has explicit LaTeX/math structure and is not a prose span.
        val hasOuterWhitespace = rawInner.first().isWhitespace() || rawInner.last().isWhitespace()
        val strippedTextCmds = TEXT_COMMAND_REGEX.replace(trimmed, " ")
        val hasMathSyntax = MATH_OPERATOR_OR_SCRIPT_CHARS.any { it in strippedTextCmds }
        if (hasOuterWhitespace) {
            val strongLatex = '\\' in trimmed || '^' in trimmed || '_' in trimmed || '=' in trimmed
            if (!strongLatex || (!hasMathSyntax && PROSE_SPAN_REGEX.containsMatchIn(strippedTextCmds))) {
                return true
            }
            if (rawInner.last().isWhitespace() && !trimmed.contains('\\')) {
                return true
            }
        }
        // Reject multi-word prose spans (including currency spans like "50 and shipping is")
        // that contain no LaTeX commands or math operators.
        if (!hasMathSyntax && PROSE_SPAN_REGEX.containsMatchIn(strippedTextCmds)) {
            return true
        }
        // Reject trailing comma/semicolon directly on a digit (e.g. "$50,$x$")
        if (trimmed.first().isDigit() && !hasMathSyntax && (trimmed.endsWith(',') || trimmed.endsWith(';'))) {
            return true
        }
        return false
    }

    private fun isPlainNumericOrRadixLiteral(trimmed: String): Boolean =
        PLAIN_NUMERIC_LITERAL_REGEX.matches(trimmed) || HEX_RADIX_LITERAL_REGEX.matches(trimmed)

    private fun matchBareLatexCommandSpan(text: String, start: Int): Int? {
        if (start + 1 >= text.length || !text[start + 1].isLetter()) return null
        var end = start + 1
        while (end < text.length && text[end].isLetter()) {
            end++
        }
        val cmd = text.substring(start + 1, end)
        if (cmd !in SAFE_BARE_LATEX_COMMANDS) return null

        var pos = end
        // Consume optional [n] for \sqrt[n]{...}
        if (cmd == "sqrt" && pos < text.length && text[pos] == '[') {
            val closeBracket = text.indexOf(']', pos + 1)
            if (closeBracket != -1 && closeBracket - pos < 16) {
                pos = closeBracket + 1
            }
        }

        // Consume attached subscripts / superscripts and brace arguments, e.g. \sum_{i=1}^{n} or \frac{a}{b}
        while (pos < text.length) {
            when (text[pos]) {
                '{' -> {
                    val closeBrace = findMatchingBrace(text, pos) ?: break
                    pos = closeBrace + 1
                }
                '^', '_' -> {
                    if (pos + 1 >= text.length) break
                    pos++
                    if (text[pos] == '{') {
                        val closeBrace = findMatchingBrace(text, pos) ?: break
                        pos = closeBrace + 1
                    } else if (text[pos].isLetterOrDigit()) {
                        while (pos < text.length && text[pos].isLetterOrDigit()) {
                            pos++
                        }
                    } else {
                        pos--
                        break
                    }
                }
                else -> break
            }
        }

        return pos
    }

    private fun findMatchingBrace(text: String, openIndex: Int): Int? {
        var depth = 0
        var i = openIndex
        while (i < text.length) {
            val ch = text[i]
            if (ch == '\\') {
                i += 2
                continue
            }
            if (ch == '{') {
                depth++
            } else if (ch == '}') {
                depth--
                if (depth == 0) return i
            } else if (ch == '\n') {
                return null
            }
            i++
        }
        return null
    }

    private fun braceExponent(rawExp: String): String =
        if (rawExp.startsWith("{") && rawExp.endsWith("}") && rawExp.length >= 2) {
            rawExp.substring(1, rawExp.length - 1)
        } else {
            rawExp
        }
}
