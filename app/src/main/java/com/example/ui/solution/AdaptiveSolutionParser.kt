package com.example.ui.solution

import com.example.ui.theme.containsArabic
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Two-stage adaptive solution parser:
 * 1. Strict parser for structured JSON blocks with per-block invariant validation and
 *    lossless degradation for unknown block types.
 * 2. Content-aware fallback parser for legacy `steps` / Markdown answers.
 *
 * Guarantees: never throws on malformed input, never leaks raw JSON markup to users,
 * never fabricates Gantt or Chart blocks from plain text, and isolates RTL/LTR per block.
 */
object AdaptiveSolutionParser {

    private const val MAX_BLOCKS = 80
    private const val MAX_TABLE_ROWS = 60
    private const val MAX_TABLE_COLUMNS = 16
    private const val MAX_GANTT_SEGMENTS = 60
    private const val MAX_CHART_POINTS = 60
    private const val MAX_LIST_ITEMS = 80
    private const val MAX_MCQ_OPTIONS = 12

    private val HEADING_REGEX = Regex("^(#{1,6})\\s+(.+)$")
    private val BULLET_REGEX = Regex("^[-*•]\\s+(.+)$")
    private val ORDERED_REGEX = Regex("^(\\d+)[.)]\\s+(.+)$")
    private val FENCE_START_REGEX = Regex("^```([a-zA-Z0-9_+#.-]*)\\s*$")
    private val TABLE_SEPARATOR_REGEX = Regex("^\\|?(?:\\s*:?-{2,}:?\\s*\\|)+\\s*:?-{2,}:?\\s*\\|?$")
    private val MCQ_OPTION_REGEX = Regex("^\\(?([A-Fa-fأبجدهو])\\)[.)]?\\s*(.+)$|^([A-Fa-fأبجدهو])[.)]\\s+(.+)$")
    private val CORRECT_MARKER_REGEX = Regex("(✓|✔|\\[correct\\]|\\(correct\\)|\\(صحيح\\)|صحيح\\s*$|\\(الإجابة الصحيحة\\))", RegexOption.IGNORE_CASE)
    private val LAW_PREFIX_REGEX = Regex("^(?:law|formula|equation|القانون|الصيغة|المعادلة)\\s*[:：]\\s*(.+)$", RegexOption.IGNORE_CASE)
    private val SUB_PREFIX_REGEX = Regex("^(?:substitution|substitute|subst|التعويض|بالتعويض)\\s*[:：]\\s*(.+)$", RegexOption.IGNORE_CASE)
    private val RESULT_PREFIX_REGEX = Regex("^(?:result|final\\s*result|value|output|الناتج|النتيجة)\\s*[:：]\\s*(.+)$", RegexOption.IGNORE_CASE)
    private val CALLOUT_PREFIX_REGEX = Regex("^(?:(note|tip|hint|warning|caution|important|ملاحظة|تلميح|تنبيه|تحذير|مهم)\\s*[:：]\\s*)(.+)$", RegexOption.IGNORE_CASE)
    private val JSON_BLOCK_KEY_REGEX = Regex("\"(?:type|blocks|latex|formula|segments|options|headers|rows|points|code|substitution)\"\\s*:")
    private val KNOWN_TEXT_FIELD_REGEX = Regex("\"(?:title|text|content|latex|formula|law|substitution|result|unit|code|explanation|note|finalAnswer|questionText)\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")

    private val RESERVED_FALLBACK_KEYS = setOf("type", "direction", "displayMode", "ordered", "level", "variant", "chartType")

    fun parse(
        blocksJson: String,
        steps: List<String> = emptyList(),
        finalAnswer: String = "",
        questionText: String = "",
        questionType: String = "",
    ): ParsedSolution {
        val warnings = mutableListOf<String>()
        var domain = QuestionDomain.fromRaw(questionType)
        val trimmedJson = blocksJson.trim()

        if (trimmedJson.isNotEmpty()) {
            val structuredResult = parseStructuredJson(trimmedJson, domain, warnings)
            if (structuredResult != null && structuredResult.blocks.isNotEmpty()) {
                return structuredResult
            }
            if (structuredResult != null) {
                domain = structuredResult.domain
                warnings.addAll(structuredResult.warnings)
            }

            if (steps.any { it.isNotBlank() }) {
                val fallbackBlocks = parseLegacySteps(steps, finalAnswer, warnings)
                return ParsedSolution(
                    domain = inferDomainIfGeneral(domain, fallbackBlocks, questionText),
                    blocks = fallbackBlocks,
                    usedFallback = true,
                    fallbackReason = "invalid_blocks_json_fallback_to_steps",
                    warnings = warnings,
                )
            }

            val salvaged = salvagePartialJsonBlocks(trimmedJson, warnings)
            if (salvaged.isNotEmpty()) {
                return ParsedSolution(
                    domain = inferDomainIfGeneral(domain, salvaged, questionText),
                    blocks = salvaged,
                    usedFallback = true,
                    fallbackReason = "recovered_partial_blocks_json",
                    warnings = warnings,
                )
            }

            val extracted = extractReadableFallbackFromMalformedJson(trimmedJson, finalAnswer)
            return ParsedSolution(
                domain = inferDomainIfGeneral(domain, extracted, questionText),
                blocks = extracted,
                usedFallback = true,
                fallbackReason = "malformed_blocks_json_text_recovered",
                warnings = warnings,
            )
        }

        val legacyBlocks = parseLegacySteps(steps, finalAnswer, warnings)
        return ParsedSolution(
            domain = inferDomainIfGeneral(domain, legacyBlocks, questionText),
            blocks = legacyBlocks,
            usedFallback = steps.isNotEmpty() || finalAnswer.isNotBlank(),
            fallbackReason = if (legacyBlocks.isNotEmpty()) "legacy_steps_fallback" else null,
            warnings = warnings,
        )
    }

    fun detectDirection(text: String, forceLtr: Boolean = false): BlockDirection {
        if (forceLtr || text.isBlank()) return BlockDirection.LTR
        if (!containsArabic(text)) return BlockDirection.LTR

        var arabicCount = 0
        var latinCount = 0
        var firstStrongLetterIsArabic: Boolean? = null

        for (ch in text) {
            when {
                ch in '\u0600'..'\u06FF' || ch in '\u0750'..'\u077F' || ch in '\u08A0'..'\u08FF' -> {
                    if (ch.isLetter()) {
                        arabicCount++
                        if (firstStrongLetterIsArabic == null) firstStrongLetterIsArabic = true
                    }
                }
                ch in 'A'..'Z' || ch in 'a'..'z' -> {
                    latinCount++
                    if (firstStrongLetterIsArabic == null) firstStrongLetterIsArabic = false
                }
            }
        }

        if (arabicCount == 0) return BlockDirection.LTR
        return if (firstStrongLetterIsArabic == true || arabicCount >= latinCount * 0.35) {
            BlockDirection.RTL
        } else {
            BlockDirection.LTR
        }
    }

    fun isLikelyRawJson(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        val startsJsonLike = trimmed.startsWith("{") || trimmed.startsWith("[{") || trimmed.startsWith("[\"")
        return startsJsonLike && JSON_BLOCK_KEY_REGEX.containsMatchIn(trimmed)
    }

    fun toReadableText(blocks: List<SolutionBlock>): String =
        toReadableSteps(blocks).joinToString(separator = "\n\n")

    /**
     * Converts structured blocks into clean, lossless human-readable entries suitable for
     * clipboard copy or Firestore fallback folding without any truncation or raw JSON.
     */
    fun toReadableSteps(blocks: List<SolutionBlock>): List<String> = buildList {
        blocks.forEach { block ->
            val formatted = formatBlockAsReadableText(block).trim()
            if (formatted.isNotEmpty()) add(formatted)
        }
    }

    fun formatQuestionAsText(
        number: String,
        questionText: String,
        finalAnswer: String,
        steps: List<String> = emptyList(),
        blocks: List<SolutionBlock> = emptyList(),
        confidenceNote: String = "",
    ): String = buildString {
        if (number.isNotBlank() || questionText.isNotBlank()) {
            appendLine(listOf(number.trim(), questionText.trim()).filter { it.isNotEmpty() }.joinToString(": "))
        }
        if (finalAnswer.isNotBlank()) {
            appendLine("Answer: ${finalAnswer.trim()}")
        }
        val bodyEntries = when {
            blocks.isNotEmpty() -> toReadableSteps(blocks)
            steps.isNotEmpty() -> steps.mapNotNull { sanitizeUserText(it).takeIf(String::isNotBlank) }
            else -> emptyList()
        }
        if (bodyEntries.isNotEmpty()) {
            appendLine("Details:")
            bodyEntries.forEachIndexed { index, entry ->
                if (blocks.isNotEmpty()) {
                    appendLine(entry)
                } else {
                    appendLine("  ${index + 1}. $entry")
                }
            }
        }
        if (confidenceNote.isNotBlank()) {
            appendLine("Note: ${confidenceNote.trim()}")
        }
    }.trimEnd()

    private fun parseStructuredJson(
        rawJson: String,
        initialDomain: QuestionDomain,
        warnings: MutableList<String>,
    ): ParsedSolution? {
        return try {
            val array: JSONArray
            val resolvedDomain: QuestionDomain
            when {
                rawJson.startsWith("[") -> {
                    array = JSONArray(rawJson)
                    resolvedDomain = initialDomain
                }
                rawJson.startsWith("{") -> {
                    val root = JSONObject(rawJson)
                    val rootDomain = QuestionDomain.fromRaw(
                        root.optString("questionType").ifBlank { root.optString("domain") }
                    )
                    resolvedDomain = if (initialDomain != QuestionDomain.GENERAL) initialDomain else rootDomain
                    val blocksArray = root.optJSONArray("blocks")
                    array = blocksArray ?: JSONArray().put(root)
                }
                else -> {
                    warnings.add("blocksJson does not start with a JSON object or array.")
                    return null
                }
            }

            val blocks = buildList {
                val limit = minOf(array.length(), MAX_BLOCKS)
                for (i in 0 until limit) {
                    val obj = array.optJSONObject(i)
                    if (obj == null) {
                        val scalar = array.optString(i).trim()
                        if (scalar.isNotEmpty() && !isLikelyRawJson(scalar)) {
                            add(SolutionBlock.Paragraph(scalar, detectDirection(scalar)))
                        }
                        continue
                    }
                    try {
                        parseSingleJsonBlock(obj, warnings)?.let(::add)
                    } catch (e: Exception) {
                        warnings.add("Block $i failed validation: ${e.message ?: "invalid"}")
                        buildFallbackFromJsonObject(obj, obj.optString("type"))?.let(::add)
                    }
                }
            }

            ParsedSolution(
                domain = inferDomainIfGeneral(resolvedDomain, blocks, ""),
                blocks = blocks,
                usedFallback = false,
                warnings = warnings,
            )
        } catch (e: Exception) {
            warnings.add("Failed to parse blocksJson: ${e.message ?: "malformed JSON"}")
            null
        }
    }

    private fun parseSingleJsonBlock(
        obj: JSONObject,
        warnings: MutableList<String>,
    ): SolutionBlock? {
        val rawType = obj.optString("type").trim().lowercase().replace('-', '_')
        return when (rawType) {
            "heading", "header", "title" -> {
                val text = firstNonBlank(obj, "text", "content", "title") ?: return null
                val level = obj.optInt("level", 2).coerceIn(1, 3)
                SolutionBlock.Heading(level = level, text = text, direction = detectDirection(text))
            }
            "paragraph", "text", "prose" -> {
                val text = firstNonBlank(obj, "text", "content") ?: return null
                if (isLikelyRawJson(text)) return null
                SolutionBlock.Paragraph(text = text, direction = detectDirection(text))
            }
            "list", "list_block", "bullets", "bullet_list", "ordered_list" -> {
                val items = readStringList(obj, "items")
                    .ifEmpty { splitLinesToList(obj.optString("content").ifBlank { obj.optString("text") }) }
                    .take(MAX_LIST_ITEMS)
                if (items.isEmpty()) return null
                val ordered = obj.optBoolean("ordered", rawType == "ordered_list")
                val title = obj.optString("title").trim()
                val sampleText = (listOf(title) + items).joinToString(" ")
                SolutionBlock.ListBlock(
                    items = items,
                    ordered = ordered,
                    title = title,
                    direction = detectDirection(sampleText),
                )
            }
            "formula", "equation", "math", "latex" -> {
                val rawLatex = firstNonBlank(obj, "latex", "formula", "content", "text") ?: return null
                val cleanLatex = stripLatexDelimiters(rawLatex)
                if (cleanLatex.isBlank()) return null
                val label = firstNonBlank(obj, "label", "title").orEmpty()
                val displayMode = obj.optBoolean("displayMode", true)
                SolutionBlock.Formula(
                    latex = cleanLatex,
                    label = label,
                    displayMode = displayMode,
                    direction = BlockDirection.LTR,
                )
            }
            "substitution", "derivation", "calculation" -> {
                val title = obj.optString("title").trim()
                val law = firstNonBlank(obj, "law", "formula").orEmpty()
                val substitution = firstNonBlank(obj, "substitution", "content").orEmpty()
                val result = obj.optString("result").trim()
                val unit = obj.optString("unit").trim()
                val note = firstNonBlank(obj, "note", "explanation", "text").orEmpty()
                if (law.isBlank() && substitution.isBlank() && result.isBlank()) {
                    return if (note.isNotBlank()) {
                        SolutionBlock.Paragraph(text = note, direction = detectDirection(note))
                    } else null
                }
                val directionSample = listOf(title, note).filter { it.isNotBlank() }.joinToString(" ")
                SolutionBlock.Substitution(
                    title = title,
                    law = law,
                    substitution = substitution,
                    result = result,
                    unit = unit,
                    note = note,
                    direction = detectDirection(directionSample),
                )
            }
            "code", "code_block", "snippet" -> {
                val rawCode = firstNonBlank(obj, "code", "content", "text") ?: return null
                val cleaned = stripCodeFence(rawCode)
                if (cleaned.first.isBlank()) return null
                val lang = obj.optString("language").trim().ifBlank { cleaned.second ?: "text" }
                val title = obj.optString("title").trim()
                SolutionBlock.Code(
                    code = cleaned.first,
                    language = lang,
                    title = title,
                    direction = BlockDirection.LTR,
                )
            }
            "table" -> parseTableBlock(obj, warnings)
            "gantt", "gantt_chart", "timeline" -> parseGanttBlock(obj, warnings)
            "mcq", "multiple_choice" -> parseMcqBlock(obj, warnings)
            "chart", "bar_chart", "line_chart" -> parseChartBlock(obj, rawType, warnings)
            "callout", "note", "tip", "warning", "key_result" -> {
                val text = firstNonBlank(obj, "text", "content", "note") ?: return null
                val variantRaw = obj.optString("variant").ifBlank { rawType }
                val title = obj.optString("title").trim()
                SolutionBlock.Callout(
                    title = title,
                    text = text,
                    variant = CalloutVariant.fromRaw(variantRaw),
                    direction = detectDirection(listOf(title, text).joinToString(" ")),
                )
            }
            else -> buildFallbackFromJsonObject(obj, rawType)
        }
    }

    private fun parseTableBlock(obj: JSONObject, warnings: MutableList<String>): SolutionBlock? {
        val title = obj.optString("title").trim()
        val headers = readPreservedCellList(obj, "headers").take(MAX_TABLE_COLUMNS)
        val rawRows = obj.optJSONArray("rows")
        val rows = buildList {
            if (rawRows != null) {
                val rowLimit = minOf(rawRows.length(), MAX_TABLE_ROWS)
                for (i in 0 until rowLimit) {
                    val rowElem = rawRows.opt(i) ?: continue
                    val cells = when (rowElem) {
                        is JSONObject -> readPreservedCellList(rowElem, "cells")
                        is JSONArray -> (0 until rowElem.length()).map { idx ->
                            if (rowElem.isNull(idx)) "" else rowElem.optString(idx).trim()
                        }
                        else -> emptyList()
                    }.take(MAX_TABLE_COLUMNS)
                    if (cells.isNotEmpty() && (cells.any { it.isNotBlank() } || headers.isNotEmpty())) {
                        add(cells)
                    }
                }
            }
        }
        if (headers.isEmpty() && rows.isEmpty()) {
            warnings.add("Skipped empty table block.")
            return null
        }
        val columnCount = maxOf(headers.size, rows.maxOfOrNull { it.size } ?: 0)
            .coerceAtMost(MAX_TABLE_COLUMNS)
        if (columnCount == 0) return null

        val normalizedHeaders = if (headers.isNotEmpty()) {
            headers + List((columnCount - headers.size).coerceAtLeast(0)) { "" }
        } else emptyList()
        val normalizedRows = rows.map { row ->
            row + List((columnCount - row.size).coerceAtLeast(0)) { "" }
        }
        val sampleText = (normalizedHeaders + normalizedRows.take(2).flatten()).joinToString(" ")
        return SolutionBlock.Table(
            title = title,
            headers = normalizedHeaders,
            rows = normalizedRows,
            direction = detectDirection(sampleText),
        )
    }

    private fun parseGanttBlock(obj: JSONObject, warnings: MutableList<String>): SolutionBlock? {
        val title = obj.optString("title").trim()
        val unit = obj.optString("unit").trim()
        val segmentsArray = obj.optJSONArray("segments")
        val validSegments = mutableListOf<GanttSegment>()
        val invalidDescriptions = mutableListOf<String>()

        if (segmentsArray != null) {
            val limit = minOf(segmentsArray.length(), MAX_GANTT_SEGMENTS)
            for (i in 0 until limit) {
                val segObj = segmentsArray.optJSONObject(i) ?: continue
                val label = segObj.optString("label").trim()
                val start = readFiniteDouble(segObj, "start")
                val end = readFiniteDouble(segObj, "end")
                val note = segObj.optString("note").trim()
                if (label.isNotEmpty() && start != null && end != null && end > start) {
                    validSegments.add(GanttSegment(label = label, start = start, end = end, note = note))
                } else {
                    val desc = listOf(label, note).filter { it.isNotBlank() }.joinToString(": ")
                    if (desc.isNotEmpty()) invalidDescriptions.add(desc)
                }
            }
        }

        if (validSegments.isNotEmpty()) {
            return SolutionBlock.Gantt(
                title = title,
                segments = validSegments,
                unit = unit,
                direction = BlockDirection.LTR,
            )
        }

        warnings.add("Invalid Gantt block degraded to fallback text.")
        val fallbackBody = invalidDescriptions.joinToString("\n").ifBlank { obj.optString("content").trim() }
        return if (fallbackBody.isNotBlank()) {
            SolutionBlock.FallbackText(
                text = fallbackBody,
                originalType = SolutionBlock.TYPE_GANTT,
                title = title,
                direction = detectDirection(listOf(title, fallbackBody).joinToString(" ")),
            )
        } else null
    }

    private fun parseMcqBlock(obj: JSONObject, warnings: MutableList<String>): SolutionBlock? {
        val question = firstNonBlank(obj, "question", "title").orEmpty()
        val explanation = firstNonBlank(obj, "explanation", "note", "content").orEmpty()
        val optionsArray = obj.optJSONArray("options")
        val options = buildList {
            if (optionsArray != null) {
                val limit = minOf(optionsArray.length(), MAX_MCQ_OPTIONS)
                for (i in 0 until limit) {
                    when (val item = optionsArray.opt(i)) {
                        is JSONObject -> {
                            val text = firstNonBlank(item, "text", "content", "value").orEmpty()
                            if (text.isNotEmpty()) {
                                val label = item.optString("label").trim()
                                    .ifBlank { ('A' + i).toString() }
                                val isCorrect = item.optBoolean("isCorrect", item.optBoolean("correct", false))
                                add(McqOption(label = label, text = text, isCorrect = isCorrect))
                            }
                        }
                        is String -> {
                            val text = item.trim()
                            if (text.isNotEmpty()) {
                                add(McqOption(label = ('A' + i).toString(), text = text))
                            }
                        }
                    }
                }
            }
        }

        if (options.size >= 2) {
            val sample = (listOf(question, explanation) + options.map { it.text }).joinToString(" ")
            return SolutionBlock.Mcq(
                question = question,
                options = options,
                explanation = explanation,
                direction = detectDirection(sample),
            )
        }

        warnings.add("MCQ block had fewer than 2 valid options; degraded to fallback text.")
        val fallbackLines = buildList {
            if (question.isNotBlank()) add(question)
            options.forEach { opt ->
                val mark = if (opt.isCorrect) " (correct)" else ""
                add("${opt.label}) ${opt.text}$mark")
            }
            if (explanation.isNotBlank()) add(explanation)
        }
        val body = fallbackLines.joinToString("\n")
        return if (body.isNotBlank()) {
            SolutionBlock.FallbackText(
                text = body,
                originalType = SolutionBlock.TYPE_MCQ,
                direction = detectDirection(body),
            )
        } else null
    }

    private fun parseChartBlock(
        obj: JSONObject,
        rawType: String,
        warnings: MutableList<String>,
    ): SolutionBlock? {
        val title = obj.optString("title").trim()
        val chartType = ChartType.fromRaw(obj.optString("chartType").ifBlank { rawType })
        val xLabel = obj.optString("xLabel").trim()
        val yLabel = obj.optString("yLabel").trim()
        val unit = obj.optString("unit").trim()
        val pointsArray = obj.optJSONArray("points")
        val validPoints = mutableListOf<ChartPoint>()
        val invalidLines = mutableListOf<String>()

        if (pointsArray != null) {
            val limit = minOf(pointsArray.length(), MAX_CHART_POINTS)
            for (i in 0 until limit) {
                val pObj = pointsArray.optJSONObject(i) ?: continue
                val label = pObj.optString("label").trim()
                val value = readFiniteDouble(pObj, "value")
                if (label.isNotEmpty() && value != null) {
                    validPoints.add(ChartPoint(label = label, value = value))
                } else if (label.isNotEmpty()) {
                    invalidLines.add(label)
                }
            }
        }

        if (validPoints.isNotEmpty()) {
            return SolutionBlock.Chart(
                title = title,
                chartType = chartType,
                points = validPoints,
                xLabel = xLabel,
                yLabel = yLabel,
                unit = unit,
                direction = BlockDirection.LTR,
            )
        }

        warnings.add("Invalid chart block degraded to fallback text.")
        val fallbackBody = invalidLines.joinToString("\n").ifBlank { obj.optString("content").trim() }
        return if (fallbackBody.isNotBlank()) {
            SolutionBlock.FallbackText(
                text = fallbackBody,
                originalType = SolutionBlock.TYPE_CHART,
                title = title,
                direction = detectDirection(listOf(title, fallbackBody).joinToString(" ")),
            )
        } else null
    }

    private fun buildFallbackFromJsonObject(obj: JSONObject, originalType: String): SolutionBlock.FallbackText? {
        val title = obj.optString("title").trim()
        val pieces = mutableListOf<String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key in RESERVED_FALLBACK_KEYS || key == "title") continue
            val value = obj.opt(key) ?: continue
            val rendered = flattenJsonValue(value).trim()
            if (rendered.isNotEmpty()) {
                pieces.add(rendered)
            }
        }
        val body = pieces.joinToString("\n").trim()
        if (body.isEmpty() && title.isEmpty()) return null
        return SolutionBlock.FallbackText(
            text = body.ifEmpty { title },
            originalType = originalType,
            title = if (body.isEmpty()) "" else title,
            direction = detectDirection(listOf(title, body).joinToString(" ")),
        )
    }

    private fun flattenJsonValue(value: Any?): String = when (value) {
        null, JSONObject.NULL -> ""
        is String -> value.trim()
        is Number, is Boolean -> value.toString()
        is JSONArray -> buildList {
            for (i in 0 until value.length()) {
                val part = flattenJsonValue(value.opt(i))
                if (part.isNotBlank()) add(part)
            }
        }.joinToString(separator = "\n")
        is JSONObject -> buildList {
            val it = value.keys()
            while (it.hasNext()) {
                val k = it.next()
                val v = flattenJsonValue(value.opt(k))
                if (v.isNotBlank()) add(if (k == "cells") v.replace("\n", " | ") else "$k: $v")
            }
        }.joinToString(separator = " • ")
        else -> value.toString().trim()
    }

    private fun salvagePartialJsonBlocks(rawJson: String, warnings: MutableList<String>): List<SolutionBlock> {
        val blocks = mutableListOf<SolutionBlock>()
        var depth = 0
        var startIdx = -1
        var inString = false
        var escaped = false

        for (i in rawJson.indices) {
            val ch = rawJson[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (ch == '\\' && inString) {
                escaped = true
                continue
            }
            if (ch == '"') {
                inString = !inString
                continue
            }
            if (inString) continue

            if (ch == '{') {
                if (depth == 0 && startIdx == -1) {
                    startIdx = i
                }
                depth++
            } else if (ch == '}' && depth > 0) {
                depth--
                if (depth == 0 && startIdx >= 0) {
                    val candidate = rawJson.substring(startIdx, i + 1)
                    startIdx = -1
                    try {
                        val obj = JSONObject(candidate)
                        if (obj.has("type") && !obj.has("blocks")) {
                            parseSingleJsonBlock(obj, warnings)?.let(blocks::add)
                        } else if (obj.has("blocks")) {
                            val nested = obj.optJSONArray("blocks")
                            if (nested != null) {
                                for (j in 0 until minOf(nested.length(), MAX_BLOCKS)) {
                                    nested.optJSONObject(j)?.let { inner ->
                                        parseSingleJsonBlock(inner, warnings)?.let(blocks::add)
                                    }
                                }
                            }
                        }
                    } catch (_: Exception) {
                        // Ignore incomplete or broken candidate fragment.
                    }
                    if (blocks.size >= MAX_BLOCKS) break
                }
            }
        }
        return blocks
    }

    private fun extractReadableFallbackFromMalformedJson(
        rawJson: String,
        finalAnswer: String,
    ): List<SolutionBlock> {
        val extracted = mutableListOf<String>()
        KNOWN_TEXT_FIELD_REGEX.findAll(rawJson).forEach { match ->
            val unescaped = unescapeJsonString(match.groupValues[1]).trim()
            if (unescaped.isNotEmpty() && !isLikelyRawJson(unescaped) && unescaped !in extracted) {
                extracted.add(unescaped)
            }
        }
        if (extracted.isNotEmpty()) {
            return extracted.take(MAX_BLOCKS).map { text ->
                SolutionBlock.FallbackText(
                    text = text,
                    originalType = "recovered",
                    direction = detectDirection(text),
                )
            }
        }
        if (finalAnswer.isNotBlank()) {
            return listOf(
                SolutionBlock.Callout(
                    text = finalAnswer.trim(),
                    variant = CalloutVariant.KEY_RESULT,
                    direction = detectDirection(finalAnswer),
                )
            )
        }
        val looksJson = rawJson.trimStart().startsWith("{") || rawJson.trimStart().startsWith("[")
        return if (!looksJson && rawJson.isNotBlank()) {
            listOf(SolutionBlock.Paragraph(rawJson.trim(), detectDirection(rawJson)))
        } else {
            emptyList()
        }
    }

    private fun parseLegacySteps(
        steps: List<String>,
        finalAnswer: String,
        warnings: MutableList<String>,
    ): List<SolutionBlock> {
        val lines = steps
            .flatMap { step -> step.lines() }
            .map { it.trimEnd() }

        val blocks = mutableListOf<SolutionBlock>()
        var i = 0
        while (i < lines.size && blocks.size < MAX_BLOCKS) {
            val line = lines[i].trim()
            if (line.isEmpty() || isLikelyRawJson(line)) {
                i++
                continue
            }

            // 1. Fenced code block
            val fenceMatch = FENCE_START_REGEX.matchEntire(line)
            if (fenceMatch != null) {
                val lang = fenceMatch.groupValues[1].ifBlank { "text" }
                val codeLines = mutableListOf<String>()
                i++
                while (i < lines.size && lines[i].trim() != "```") {
                    codeLines.add(lines[i])
                    i++
                }
                if (i < lines.size) i++
                val code = codeLines.joinToString("\n").trimEnd()
                if (code.isNotBlank()) {
                    blocks.add(SolutionBlock.Code(code = code, language = lang, direction = BlockDirection.LTR))
                }
                continue
            }

            // 2. Display LaTeX block ($$...$$, \[...\], \begin{...})
            val displayMath = consumeDisplayLatex(lines, i)
            if (displayMath != null) {
                blocks.add(
                    SolutionBlock.Formula(
                        latex = displayMath.first,
                        displayMode = true,
                        direction = BlockDirection.LTR,
                    )
                )
                i = displayMath.second
                continue
            }

            // 3. Markdown Table
            if (line.contains("|") && i + 1 < lines.size && TABLE_SEPARATOR_REGEX.matches(lines[i + 1].trim())) {
                val headers = splitTableRow(line).take(MAX_TABLE_COLUMNS)
                i += 2
                val rows = mutableListOf<List<String>>()
                while (i < lines.size && lines[i].trim().contains("|") && rows.size < MAX_TABLE_ROWS) {
                    val rowCells = splitTableRow(lines[i].trim()).take(MAX_TABLE_COLUMNS)
                    if (rowCells.any { it.isNotBlank() }) {
                        rows.add(rowCells + List((headers.size - rowCells.size).coerceAtLeast(0)) { "" })
                    }
                    i++
                }
                if (headers.isNotEmpty() && rows.isNotEmpty()) {
                    val sample = (headers + rows.take(2).flatten()).joinToString(" ")
                    blocks.add(
                        SolutionBlock.Table(
                            headers = headers,
                            rows = rows,
                            direction = detectDirection(sample),
                        )
                    )
                    continue
                }
            }

            // 4. Headings
            val headingMatch = HEADING_REGEX.matchEntire(line)
            if (headingMatch != null) {
                val level = headingMatch.groupValues[1].length.coerceIn(1, 3)
                val text = headingMatch.groupValues[2].trim()
                blocks.add(SolutionBlock.Heading(level = level, text = text, direction = detectDirection(text)))
                i++
                continue
            }

            // 5. Substitution block (Law -> Substitution -> Result)
            val lawMatch = LAW_PREFIX_REGEX.matchEntire(line)
            if (lawMatch != null) {
                var law = lawMatch.groupValues[1].trim()
                var sub = ""
                var result = ""
                var j = i + 1
                while (j < lines.size) {
                    val next = lines[j].trim()
                    val subMatch = SUB_PREFIX_REGEX.matchEntire(next)
                    val resMatch = RESULT_PREFIX_REGEX.matchEntire(next)
                    when {
                        subMatch != null -> {
                            sub = subMatch.groupValues[1].trim()
                            j++
                        }
                        resMatch != null -> {
                            result = resMatch.groupValues[1].trim()
                            j++
                        }
                        else -> break
                    }
                }
                if (sub.isNotBlank() || result.isNotBlank()) {
                    blocks.add(
                        SolutionBlock.Substitution(
                            law = law,
                            substitution = sub,
                            result = result,
                            direction = detectDirection(line),
                        )
                    )
                    i = j
                    continue
                }
                // Single formula line labeled "Law:"
                if (containsLatexCommand(law)) {
                    blocks.add(
                        SolutionBlock.Formula(
                            latex = stripLatexDelimiters(law),
                            label = "Law",
                            direction = BlockDirection.LTR,
                        )
                    )
                    i++
                    continue
                }
            }

            // 6. MCQ options group (>= 2 consecutive options)
            if (MCQ_OPTION_REGEX.matchEntire(line) != null) {
                val options = mutableListOf<McqOption>()
                var j = i
                while (j < lines.size && options.size < MAX_MCQ_OPTIONS) {
                    val optMatch = MCQ_OPTION_REGEX.matchEntire(lines[j].trim()) ?: break
                    val label = optMatch.groupValues[1].ifBlank { optMatch.groupValues[3] }.trim()
                    val rawText = optMatch.groupValues[2].ifBlank { optMatch.groupValues[4] }.trim()
                    val isCorrect = CORRECT_MARKER_REGEX.containsMatchIn(rawText)
                    val cleanText = rawText.replace(CORRECT_MARKER_REGEX, "").trim()
                    if (cleanText.isNotEmpty()) {
                        options.add(McqOption(label = label, text = cleanText, isCorrect = isCorrect))
                    }
                    j++
                }
                if (options.size >= 2) {
                    val sample = options.joinToString(" ") { it.text }
                    blocks.add(SolutionBlock.Mcq(options = options, direction = detectDirection(sample)))
                    i = j
                    continue
                }
            }

            // 7. Callout (blockquote or Note:/Tip:/Warning: prefix)
            if (line.startsWith(">")) {
                val quoteLines = mutableListOf<String>()
                while (i < lines.size && lines[i].trim().startsWith(">")) {
                    quoteLines.add(lines[i].trim().removePrefix(">").trim())
                    i++
                }
                val text = quoteLines.filter { it.isNotBlank() }.joinToString("\n")
                if (text.isNotBlank()) {
                    blocks.add(
                        SolutionBlock.Callout(
                            text = text,
                            variant = CalloutVariant.INFO,
                            direction = detectDirection(text),
                        )
                    )
                }
                continue
            }
            val calloutMatch = CALLOUT_PREFIX_REGEX.matchEntire(line)
            if (calloutMatch != null) {
                val variant = CalloutVariant.fromRaw(calloutMatch.groupValues[1])
                val text = calloutMatch.groupValues[2].trim()
                blocks.add(
                    SolutionBlock.Callout(
                        title = calloutMatch.groupValues[1],
                        text = text,
                        variant = variant,
                        direction = detectDirection(text),
                    )
                )
                i++
                continue
            }

            // 8. Bullet / Ordered Lists
            if (BULLET_REGEX.matchEntire(line) != null) {
                val items = mutableListOf<String>()
                while (i < lines.size && items.size < MAX_LIST_ITEMS) {
                    val m = BULLET_REGEX.matchEntire(lines[i].trim()) ?: break
                    items.add(m.groupValues[1].trim())
                    i++
                }
                if (items.isNotEmpty()) {
                    blocks.add(
                        SolutionBlock.ListBlock(
                            items = items,
                            ordered = false,
                            direction = detectDirection(items.joinToString(" ")),
                        )
                    )
                    continue
                }
            }
            if (ORDERED_REGEX.matchEntire(line) != null) {
                val items = mutableListOf<String>()
                while (i < lines.size && items.size < MAX_LIST_ITEMS) {
                    val m = ORDERED_REGEX.matchEntire(lines[i].trim()) ?: break
                    items.add(m.groupValues[2].trim())
                    i++
                }
                if (items.isNotEmpty()) {
                    blocks.add(
                        SolutionBlock.ListBlock(
                            items = items,
                            ordered = true,
                            direction = detectDirection(items.joinToString(" ")),
                        )
                    )
                    continue
                }
            }

            // 9. Plain paragraph
            blocks.add(SolutionBlock.Paragraph(text = line, direction = detectDirection(line)))
            i++
        }

        if (blocks.isEmpty() && finalAnswer.isNotBlank() && !isLikelyRawJson(finalAnswer)) {
            blocks.add(
                SolutionBlock.Callout(
                    text = finalAnswer.trim(),
                    variant = CalloutVariant.KEY_RESULT,
                    direction = detectDirection(finalAnswer),
                )
            )
        } else if (blocks.isEmpty() && steps.any { isLikelyRawJson(it) }) {
            warnings.add("Suppressed raw JSON string from legacy steps fallback.")
        }

        return blocks
    }

    private fun consumeDisplayLatex(lines: List<String>, startIndex: Int): Pair<String, Int>? {
        val first = lines[startIndex].trim()
        if (first.startsWith("$$")) {
            if (first.endsWith("$$") && first.length > 4) {
                return first.removePrefix("$$").removeSuffix("$$").trim() to (startIndex + 1)
            }
            val collected = mutableListOf(first.removePrefix("$$").trim())
            var j = startIndex + 1
            while (j < lines.size) {
                val current = lines[j].trim()
                if (current.endsWith("$$")) {
                    collected.add(current.removeSuffix("$$").trim())
                    return collected.filter { it.isNotEmpty() }.joinToString("\n") to (j + 1)
                }
                collected.add(current)
                j++
            }
            return null
        }
        if (first.startsWith("\\[")) {
            if (first.endsWith("\\]") && first.length > 4) {
                return first.removePrefix("\\[").removeSuffix("\\]").trim() to (startIndex + 1)
            }
            val collected = mutableListOf(first.removePrefix("\\[").trim())
            var j = startIndex + 1
            while (j < lines.size) {
                val current = lines[j].trim()
                if (current.endsWith("\\]")) {
                    collected.add(current.removeSuffix("\\]").trim())
                    return collected.filter { it.isNotEmpty() }.joinToString("\n") to (j + 1)
                }
                collected.add(current)
                j++
            }
            return null
        }
        if (first.startsWith("\\begin{")) {
            val envName = first.substringAfter("\\begin{").substringBefore("}")
            val endTag = "\\end{$envName}"
            if (first.contains(endTag)) {
                return first to (startIndex + 1)
            }
            val collected = mutableListOf(first)
            var j = startIndex + 1
            while (j < lines.size) {
                val current = lines[j].trim()
                collected.add(current)
                if (current.contains(endTag)) {
                    return collected.joinToString("\n") to (j + 1)
                }
                j++
            }
        }
        return null
    }

    private fun inferDomainIfGeneral(
        current: QuestionDomain,
        blocks: List<SolutionBlock>,
        questionText: String,
    ): QuestionDomain {
        if (current != QuestionDomain.GENERAL) return current
        val qLower = questionText.lowercase(Locale.ROOT)
        return when {
            blocks.any { it is SolutionBlock.Gantt } ||
                "turnaround" in qLower || "round robin" in qLower || "fcfs" in qLower || "sjf" in qLower -> QuestionDomain.CPU_SCHEDULING
            blocks.any { it is SolutionBlock.Code } -> QuestionDomain.PROGRAMMING
            blocks.any { it is SolutionBlock.Mcq } -> QuestionDomain.MULTIPLE_CHOICE
            blocks.any { it is SolutionBlock.Substitution } -> {
                if ("bandwidth" in qLower || "latency" in qLower || "throughput" in qLower || "subnet" in qLower) {
                    QuestionDomain.NETWORKING
                } else {
                    QuestionDomain.PHYSICS
                }
            }
            blocks.any { it is SolutionBlock.Formula } -> QuestionDomain.MATHEMATICS
            else -> QuestionDomain.GENERAL
        }
    }

    private fun formatBlockAsReadableText(block: SolutionBlock): String = when (block) {
        is SolutionBlock.Heading -> block.text
        is SolutionBlock.Paragraph -> block.text
        is SolutionBlock.ListBlock -> buildString {
            if (block.title.isNotBlank()) appendLine(block.title)
            block.items.forEachIndexed { idx, item ->
                if (block.ordered) appendLine("${idx + 1}. $item") else appendLine("• $item")
            }
        }
        is SolutionBlock.Formula -> {
            if (block.label.isNotBlank()) "${block.label}: ${block.latex}" else block.latex
        }
        is SolutionBlock.Substitution -> buildString {
            if (block.title.isNotBlank()) appendLine(block.title)
            if (block.law.isNotBlank()) appendLine("Law: ${block.law}")
            if (block.substitution.isNotBlank()) appendLine("Substitution: ${block.substitution}")
            if (block.result.isNotBlank()) {
                val unitPart = if (block.unit.isNotBlank()) " ${block.unit}" else ""
                appendLine("Result: ${block.result}$unitPart")
            }
            if (block.note.isNotBlank()) appendLine(block.note)
        }
        is SolutionBlock.Code -> buildString {
            if (block.title.isNotBlank()) appendLine(block.title)
            appendLine("[${block.language}]")
            appendLine(block.code)
        }
        is SolutionBlock.Table -> buildString {
            if (block.title.isNotBlank()) appendLine(block.title)
            if (block.headers.isNotEmpty()) appendLine(block.headers.joinToString(" | "))
            block.rows.forEach { row -> appendLine(row.joinToString(" | ")) }
        }
        is SolutionBlock.Gantt -> buildString {
            if (block.title.isNotBlank()) appendLine(block.title)
            val unitPart = if (block.unit.isNotBlank()) " ${block.unit}" else ""
            block.segments.forEach { seg ->
                val notePart = if (seg.note.isNotBlank()) " (${seg.note})" else ""
                appendLine("${seg.label}: ${formatNumber(seg.start)}–${formatNumber(seg.end)}$unitPart$notePart")
            }
        }
        is SolutionBlock.Mcq -> buildString {
            if (block.question.isNotBlank()) appendLine(block.question)
            block.options.forEach { opt ->
                val mark = if (opt.isCorrect) " ✓" else ""
                appendLine("${opt.label}) ${opt.text}$mark")
            }
            if (block.explanation.isNotBlank()) appendLine("Explanation: ${block.explanation}")
        }
        is SolutionBlock.Chart -> buildString {
            if (block.title.isNotBlank()) appendLine(block.title)
            val unitPart = if (block.unit.isNotBlank()) " ${block.unit}" else ""
            block.points.forEach { p ->
                appendLine("${p.label}: ${formatNumber(p.value)}$unitPart")
            }
        }
        is SolutionBlock.Callout -> {
            if (block.title.isNotBlank()) "${block.title}: ${block.text}" else block.text
        }
        is SolutionBlock.FallbackText -> {
            if (block.title.isNotBlank()) "${block.title}\n${block.text}" else block.text
        }
    }

    private fun firstNonBlank(obj: JSONObject, vararg keys: String): String? {
        for (key in keys) {
            val value = obj.optString(key).trim()
            if (value.isNotEmpty() && value != "null") return value
        }
        return null
    }

    private fun readStringList(obj: JSONObject, key: String): List<String> {
        val arr = obj.optJSONArray(key) ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val item = arr.optString(i).trim()
                if (item.isNotEmpty() && item != "null") add(item)
            }
        }
    }

    private fun readPreservedCellList(obj: JSONObject, key: String): List<String> {
        val arr = obj.optJSONArray(key) ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                if (arr.isNull(i)) {
                    add("")
                } else {
                    val item = arr.optString(i).trim()
                    add(if (item == "null") "" else item)
                }
            }
        }
    }

    private fun splitLinesToList(text: String): List<String> =
        text.lines().map { it.trim().removePrefix("-").removePrefix("*").removePrefix("•").trim() }
            .filter { it.isNotEmpty() }

    private fun splitTableRow(row: String): List<String> =
        row.trim()
            .removePrefix("|")
            .removeSuffix("|")
            .split("|")
            .map { it.trim() }

    private fun readFiniteDouble(obj: JSONObject, key: String): Double? {
        val raw = obj.opt(key) ?: return null
        val parsed = when (raw) {
            is Number -> raw.toDouble()
            is String -> raw.trim().toDoubleOrNull()
            else -> null
        }
        return parsed?.takeIf { it.isFinite() }
    }

    private fun stripLatexDelimiters(raw: String): String =
        raw.trim()
            .removePrefix("$$").removeSuffix("$$")
            .removePrefix("\\[").removeSuffix("\\]")
            .trim()

    private fun stripCodeFence(raw: String): Pair<String, String?> {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("```")) return trimmed to null
        val firstNewline = trimmed.indexOf('\n')
        if (firstNewline == -1) return trimmed.removeSurrounding("```").trim() to null
        val lang = trimmed.substring(3, firstNewline).trim().takeIf { it.isNotBlank() }
        val body = trimmed.substring(firstNewline + 1).removeSuffix("```").trimEnd()
        return body to lang
    }

    private fun containsLatexCommand(text: String): Boolean =
        "\\frac" in text || "\\sqrt" in text || "\\int" in text || "\\sum" in text || "\\begin{" in text

    private fun sanitizeUserText(text: String): String =
        if (isLikelyRawJson(text)) "" else text.trim()

    private fun unescapeJsonString(raw: String): String =
        raw.replace("\\n", "\n")
            .replace("\\t", "\t")
            .replace("\\\"", "\"")
            .replace("\\\\", "\\")

    private fun formatNumber(value: Double): String =
        if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()
}
