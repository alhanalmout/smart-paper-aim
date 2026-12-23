package com.example.tools

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

sealed class ExpressionEvalOutcome {
    data class Success(
        val numericValue: Double,
        val exactDecimal: BigDecimal?,
        val formatted: String,
    ) : ExpressionEvalOutcome()

    data class ResourceLimitError(
        val code: String,
        val message: String,
    ) : ExpressionEvalOutcome()

    data class MathOrSyntaxError(
        val code: String,
        val message: String,
    ) : ExpressionEvalOutcome()
}

/**
 * Deterministic, purely mathematical recursive-descent expression parser and evaluator.
 * Uses BigDecimal (DECIMAL128) for exact basic arithmetic and Double for transcendental
 * functions, while strictly bounding length, token count, nesting depth, and operation count.
 */
object SafeExpressionEvaluator {

    const val DEFAULT_MAX_LENGTH = 512
    const val DEFAULT_MAX_DEPTH = 24
    const val DEFAULT_MAX_TOKENS = 256
    const val DEFAULT_MAX_STEPS = 1_000
    private val MC = MathContext(16, RoundingMode.HALF_UP)
    private val SUPPORTED_FUNCS = setOf(
        "sqrt", "abs", "sin", "cos", "tan", "asin", "acos", "atan",
        "ln", "log10", "exp", "floor", "ceil", "round",
    )

    fun evaluate(
        expression: String,
        precision: Int = 10,
        maxLength: Int = DEFAULT_MAX_LENGTH,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
    ): ExpressionEvalOutcome {
        val trimmed = expression.trim()
        if (trimmed.isEmpty()) {
            return ExpressionEvalOutcome.MathOrSyntaxError("EMPTY_EXPRESSION", "Expression must not be empty.")
        }
        if (trimmed.length > maxLength) {
            return ExpressionEvalOutcome.ResourceLimitError(
                "EXPRESSION_TOO_LONG",
                "Expression length ${trimmed.length} exceeds maximum allowed length $maxLength.",
            )
        }
        if (trimmed.contains(';') || trimmed.contains('{') || trimmed.contains('}') || trimmed.contains('=')) {
            return ExpressionEvalOutcome.MathOrSyntaxError(
                "UNSUPPORTED_SYNTAX",
                "Assignment/statement operators (';', '=', '{', '}') are not valid arithmetic expressions.",
            )
        }

        val tokens = try {
            tokenize(trimmed)
        } catch (ex: ParseLimitException) {
            return ExpressionEvalOutcome.ResourceLimitError(ex.code, ex.message ?: "Resource limit exceeded.")
        } catch (ex: ParseSyntaxException) {
            return ExpressionEvalOutcome.MathOrSyntaxError(ex.code, ex.message ?: "Syntax error.")
        }

        if (tokens.size > DEFAULT_MAX_TOKENS) {
            return ExpressionEvalOutcome.ResourceLimitError(
                "TOKEN_LIMIT_EXCEEDED",
                "Expression token count ${tokens.size} exceeds maximum $DEFAULT_MAX_TOKENS.",
            )
        }

        val parser = AstParser(tokens, maxDepth, DEFAULT_MAX_STEPS)
        return try {
            val value = parser.parseExpression()
            if (!parser.isAtEnd()) {
                return ExpressionEvalOutcome.MathOrSyntaxError(
                    "TRAILING_TOKENS",
                    "Unexpected trailing token '${parser.peekText()}' in expression.",
                )
            }
            val dbl = value.asDouble()
            if (!dbl.isFinite()) {
                return ExpressionEvalOutcome.MathOrSyntaxError("NUMERIC_OVERFLOW", "Expression evaluated to non-finite value.")
            }
            val clampedPrecision = precision.coerceIn(0, 12)
            val bd = value.asBigDecimalOrNull()
            val formatted = formatValue(bd, dbl, clampedPrecision)
            ExpressionEvalOutcome.Success(dbl, bd, formatted)
        } catch (ex: ParseLimitException) {
            ExpressionEvalOutcome.ResourceLimitError(ex.code, ex.message ?: "Complexity or nesting limit exceeded.")
        } catch (ex: ParseSyntaxException) {
            ExpressionEvalOutcome.MathOrSyntaxError(ex.code, ex.message ?: "Math or syntax error.")
        }
    }

    private fun formatValue(bd: BigDecimal?, dbl: Double, precision: Int): String {
        val candidate = bd ?: runCatching { BigDecimal.valueOf(dbl) }.getOrNull()
        if (candidate != null) {
            val rounded = candidate.setScale(precision, RoundingMode.HALF_UP).stripTrailingZeros()
            val plain = if (rounded.compareTo(BigDecimal.ZERO) == 0) "0" else rounded.toPlainString()
            return plain
        }
        return dbl.toString()
    }

    private enum class TokKind { NUMBER, IDENT, OP, LPAREN, RPAREN }
    private data class Tok(val kind: TokKind, val text: String)

    private fun tokenize(input: String): List<Tok> {
        val out = mutableListOf<Tok>()
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            when {
                ch.isWhitespace() -> i++
                ch == '(' -> { out.add(Tok(TokKind.LPAREN, "(")); i++ }
                ch == ')' -> { out.add(Tok(TokKind.RPAREN, ")")); i++ }
                ch in charArrayOf('+', '-', '*', '/', '%', '^') -> {
                    out.add(Tok(TokKind.OP, ch.toString()))
                    i++
                }
                ch.isDigit() || ch == '.' -> {
                    val start = i
                    var dotCount = 0
                    while (i < input.length && (input[i].isDigit() || input[i] == '.')) {
                        if (input[i] == '.') dotCount++
                        i++
                    }
                    if (dotCount > 1) {
                        throw ParseSyntaxException("INVALID_NUMBER", "Malformed number with multiple decimal points.")
                    }
                    // Optional scientific exponent e.g. 1.5e-3
                    if (i < input.length && (input[i] == 'e' || input[i] == 'E')) {
                        val expStart = i
                        if (i + 1 < input.length && (input[i + 1].isDigit() ||
                                ((input[i + 1] == '+' || input[i + 1] == '-') &&
                                    i + 2 < input.length && input[i + 2].isDigit()))
                        ) {
                            i++
                            if (input[i] == '+' || input[i] == '-') i++
                            while (i < input.length && input[i].isDigit()) i++
                        } else {
                            throw ParseSyntaxException("INVALID_EXPONENT", "Malformed scientific notation at index $expStart.")
                        }
                    }
                    val rawNum = input.substring(start, i)
                    if (rawNum == ".") {
                        throw ParseSyntaxException("INVALID_NUMBER", "Standalone '.' is not a valid number.")
                    }
                    out.add(Tok(TokKind.NUMBER, rawNum))
                }
                ch.isLetter() || ch == '_' -> {
                    val start = i
                    while (i < input.length && (input[i].isLetterOrDigit() || input[i] == '_')) i++
                    out.add(Tok(TokKind.IDENT, input.substring(start, i).lowercase()))
                }
                else -> throw ParseSyntaxException("UNSUPPORTED_CHARACTER", "Unsupported character '$ch' at index $i.")
            }
        }
        return out
    }

    private sealed class NumVal {
        abstract fun asDouble(): Double
        abstract fun asBigDecimalOrNull(): BigDecimal?

        data class Exact(val bd: BigDecimal) : NumVal() {
            override fun asDouble(): Double = bd.toDouble()
            override fun asBigDecimalOrNull(): BigDecimal = bd
        }

        data class Approx(val d: Double) : NumVal() {
            override fun asDouble(): Double = d
            override fun asBigDecimalOrNull(): BigDecimal? = null
        }
    }

    private class AstParser(
        private val tokens: List<Tok>,
        private val maxDepth: Int,
        private val maxSteps: Int,
    ) {
        private var pos = 0
        private var depth = 0
        private var steps = 0

        fun isAtEnd(): Boolean = pos >= tokens.size
        fun peekText(): String = tokens.getOrNull(pos)?.text ?: "<EOF>"

        private fun peek(): Tok? = tokens.getOrNull(pos)

        private fun step() {
            steps++
            if (steps > maxSteps) {
                throw ParseLimitException("COMPLEXITY_LIMIT_EXCEEDED", "Expression exceeded $maxSteps evaluation steps.")
            }
        }

        private inline fun <T> withDepth(block: () -> T): T {
            depth++
            if (depth > maxDepth) {
                throw ParseLimitException("NESTING_DEPTH_EXCEEDED", "Nesting depth exceeded maximum $maxDepth levels.")
            }
            return try {
                block()
            } finally {
                depth--
            }
        }

        fun parseExpression(): NumVal {
            var left = parseTerm()
            while (peek()?.kind == TokKind.OP && (peek()?.text == "+" || peek()?.text == "-")) {
                step()
                val op = tokens[pos++].text
                val right = parseTerm()
                left = if (left is NumVal.Exact && right is NumVal.Exact) {
                    if (op == "+") NumVal.Exact(left.bd.add(right.bd, MC)) else NumVal.Exact(left.bd.subtract(right.bd, MC))
                } else {
                    val v = if (op == "+") left.asDouble() + right.asDouble() else left.asDouble() - right.asDouble()
                    NumVal.Approx(v)
                }
            }
            return left
        }

        private fun parseTerm(): NumVal {
            var left = parsePower()
            while (peek()?.kind == TokKind.OP && peek()?.text in setOf("*", "/", "%")) {
                step()
                val op = tokens[pos++].text
                val right = parsePower()
                if ((op == "/" || op == "%") && abs(right.asDouble()) == 0.0) {
                    throw ParseSyntaxException("DIVISION_BY_ZERO", "Division or modulo by zero is undefined.")
                }
                left = if (left is NumVal.Exact && right is NumVal.Exact) {
                    when (op) {
                        "*" -> NumVal.Exact(left.bd.multiply(right.bd, MC))
                        "/" -> NumVal.Exact(left.bd.divide(right.bd, MC))
                        else -> NumVal.Exact(left.bd.remainder(right.bd, MC))
                    }
                } else {
                    val ld = left.asDouble()
                    val rd = right.asDouble()
                    NumVal.Approx(
                        when (op) {
                            "*" -> ld * rd
                            "/" -> ld / rd
                            else -> ld % rd
                        }
                    )
                }
            }
            return left
        }

        private fun parsePower(): NumVal {
            val base = parseUnary()
            return if (peek()?.kind == TokKind.OP && peek()?.text == "^") {
                step()
                pos++
                val exponent = parsePower()
                val expD = exponent.asDouble()
                if (!expD.isFinite() || abs(expD) > 1_000.0) {
                    throw ParseLimitException("EXPONENT_LIMIT_EXCEEDED", "Exponent magnitude exceeds bounded limit (1000).")
                }
                val baseD = base.asDouble()
                val isIntegerExp = expD % 1.0 == 0.0
                if (baseD < 0.0 && !isIntegerExp) {
                    throw ParseSyntaxException("DOMAIN_ERROR", "Non-integer power of negative base is not a real number.")
                }
                if (base is NumVal.Exact && exponent is NumVal.Exact && isIntegerExp && expD >= 0 && expD <= 32) {
                    NumVal.Exact(base.bd.pow(expD.toInt(), MC))
                } else {
                    val res = baseD.pow(expD)
                    if (!res.isFinite()) throw ParseSyntaxException("NUMERIC_OVERFLOW", "Exponentiation overflow.")
                    NumVal.Approx(res)
                }
            } else {
                base
            }
        }

        private fun parseUnary(): NumVal {
            val t = peek()
            return if (t?.kind == TokKind.OP && (t.text == "+" || t.text == "-")) {
                step()
                pos++
                withDepth {
                    val inner = parseUnary()
                    if (t.text == "+") inner
                    else if (inner is NumVal.Exact) NumVal.Exact(inner.bd.negate())
                    else NumVal.Approx(-inner.asDouble())
                }
            } else {
                parsePrimary()
            }
        }

        private fun parsePrimary(): NumVal {
            val t = peek() ?: throw ParseSyntaxException("UNEXPECTED_EOF", "Unexpected end of expression.")
            step()
            return when (t.kind) {
                TokKind.NUMBER -> {
                    pos++
                    val bd = runCatching { BigDecimal(t.text) }.getOrElse {
                        throw ParseSyntaxException("INVALID_NUMBER", "Invalid numeric literal '${t.text}'.")
                    }
                    NumVal.Exact(bd)
                }
                TokKind.LPAREN -> {
                    pos++
                    withDepth {
                        val inner = parseExpression()
                        if (peek()?.kind != TokKind.RPAREN) {
                            throw ParseSyntaxException("UNCLOSED_PAREN", "Expected closing ')' in expression.")
                        }
                        pos++
                        inner
                    }
                }
                TokKind.IDENT -> {
                    pos++
                    when (t.text) {
                        "pi" -> NumVal.Approx(Math.PI)
                        "e" -> NumVal.Approx(Math.E)
                        in SUPPORTED_FUNCS -> {
                            if (peek()?.kind != TokKind.LPAREN) {
                                throw ParseSyntaxException("EXPECTED_FUNCTION_ARGS", "Function '${t.text}' requires parentheses.")
                            }
                            pos++
                            withDepth {
                                val arg = parseExpression()
                                if (peek()?.kind != TokKind.RPAREN) {
                                    throw ParseSyntaxException("UNCLOSED_FUNC_PAREN", "Missing ')' after arguments to '${t.text}'.")
                                }
                                pos++
                                evalFunction(t.text, arg.asDouble())
                            }
                        }
                        else -> throw ParseSyntaxException("UNSUPPORTED_SYMBOL", "Unsupported symbol or operation '${t.text}'.")
                    }
                }
                TokKind.OP, TokKind.RPAREN ->
                    throw ParseSyntaxException("UNEXPECTED_TOKEN", "Unexpected token '${t.text}'.")
            }
        }

        private fun evalFunction(fn: String, x: Double): NumVal {
            val out = when (fn) {
                "sqrt" -> {
                    if (x < 0.0) throw ParseSyntaxException("DOMAIN_ERROR", "Square root of negative value $x is undefined in reals.")
                    sqrt(x)
                }
                "abs" -> abs(x)
                "sin" -> sin(x)
                "cos" -> cos(x)
                "tan" -> {
                    if (abs(cos(x)) < 1e-12) throw ParseSyntaxException("DOMAIN_ERROR", "tan($x) is undefined near asymptote.")
                    tan(x)
                }
                "asin" -> {
                    if (x < -1.0 || x > 1.0) throw ParseSyntaxException("DOMAIN_ERROR", "asin argument must be in [-1, 1].")
                    asin(x)
                }
                "acos" -> {
                    if (x < -1.0 || x > 1.0) throw ParseSyntaxException("DOMAIN_ERROR", "acos argument must be in [-1, 1].")
                    acos(x)
                }
                "atan" -> atan(x)
                "ln" -> {
                    if (x <= 0.0) throw ParseSyntaxException("DOMAIN_ERROR", "Natural log ln($x) requires positive input.")
                    ln(x)
                }
                "log10" -> {
                    if (x <= 0.0) throw ParseSyntaxException("DOMAIN_ERROR", "log10($x) requires positive input.")
                    log10(x)
                }
                "exp" -> {
                    if (x > 700.0) throw ParseLimitException("OVERFLOW_EXPONENT", "exp($x) exceeds bounded floating-point range.")
                    exp(x)
                }
                "floor" -> floor(x)
                "ceil" -> ceil(x)
                "round" -> round(x)
                else -> throw ParseSyntaxException("UNSUPPORTED_OPERATION", "Unsupported function '$fn'.")
            }
            if (!out.isFinite()) throw ParseSyntaxException("NUMERIC_OVERFLOW", "Function $fn($x) overflowed.")
            return NumVal.Approx(out)
        }
    }

    private class ParseLimitException(val code: String, message: String) : RuntimeException(message)
    private class ParseSyntaxException(val code: String, message: String) : RuntimeException(message)
}
