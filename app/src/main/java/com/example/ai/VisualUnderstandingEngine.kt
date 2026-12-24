package com.example.ai

import com.example.camera.ImageQualityAssessment
import com.example.data.SolvedQuestion
import com.example.ui.solution.AdaptiveSolutionParser
import com.example.ui.solution.SolutionBlock
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class VisualContentKind(val key: String) {
    QUESTION_TEXT("question_text"),
    MATHEMATICAL_FORMULA("mathematical_formula"),
    TABLE("table"),
    CHART("chart"),
    DIAGRAM("diagram"),
    CODE("code"),
    HANDWRITTEN_ANNOTATION("handwritten_annotation"),
    FIGURE_ILLUSTRATION("figure_illustration"),
    OTHER("other");

    companion object {
        fun fromRaw(raw: String?): VisualContentKind =
            when (raw?.trim()?.lowercase(Locale.ROOT)?.replace('-', '_')?.replace(' ', '_')) {
                "question_text", "text", "printed_text", "prompt" -> QUESTION_TEXT
                "mathematical_formula", "formula", "equation", "math" -> MATHEMATICAL_FORMULA
                "table", "data_table" -> TABLE
                "chart", "plot", "graph" -> CHART
                "diagram", "flowchart", "circuit", "geometric_diagram", "schematic" -> DIAGRAM
                "code", "source_code", "program" -> CODE
                "handwritten_annotation", "handwriting", "annotation" -> HANDWRITTEN_ANNOTATION
                "figure_illustration", "figure", "illustration", "image" -> FIGURE_ILLUSTRATION
                else -> OTHER
            }
    }
}

enum class VisualUncertaintyLevel(val key: String, val severity: Int) {
    CLEAR("clear", 0),
    LOW_CONFIDENCE("low_confidence", 1),
    AMBIGUOUS_CONFLICTING("ambiguous_conflicting", 2),
    CROPPED_INCOMPLETE("cropped_incomplete", 3),
    UNREADABLE("unreadable", 4);

    companion object {
        fun fromRaw(raw: String?): VisualUncertaintyLevel =
            when (raw?.trim()?.lowercase(Locale.ROOT)?.replace('-', '_')?.replace(' ', '_')) {
                "low_confidence", "uncertain", "faint", "blurry_partial" -> LOW_CONFIDENCE
                "ambiguous_conflicting", "ambiguous", "conflicting" -> AMBIGUOUS_CONFLICTING
                "cropped_incomplete", "cropped", "incomplete", "cut_off" -> CROPPED_INCOMPLETE
                "unreadable", "illegible", "impossible" -> UNREADABLE
                else -> CLEAR
            }
    }
}

data class ExtractedTableSpec(
    val title: String = "",
    val headers: List<String> = emptyList(),
    val rows: List<List<String>> = emptyList(),
    val mergedCellNotes: List<String> = emptyList(),
    val unreadableCellsPresent: Boolean = false,
    val hasCroppedBorder: Boolean = false,
    val linkedQuestionNumber: String = "",
) {
    val rowCount: Int get() = rows.size
    val columnCount: Int get() = maxOf(headers.size, rows.maxOfOrNull { it.size } ?: 0)
    val unreadableCoordinates: List<Pair<Int, Int>>
        get() = buildList {
            rows.forEachIndexed { rIdx, row ->
                row.forEachIndexed { cIdx, cell ->
                    if (VisualUnderstandingValidator.isUnreadableToken(cell)) {
                        add(rIdx to cIdx)
                    }
                }
            }
        }
    val emptyCellCount: Int
        get() = rows.sumOf { row -> row.count { it.isBlank() } }
}

data class VisualElementSpec(
    val readingOrder: Int,
    val kind: VisualContentKind,
    val confidence: VisualUncertaintyLevel,
    val label: String = "",
    val linkedQuestionNumber: String = "",
    val referencedElementLabels: List<String> = emptyList(),
    val note: String = "",
)

enum class VisualValidationStatus {
    VERIFIED,
    VERIFIED_WITH_UNCERTAINTY,
    REQUIRES_CORRECTION,
}

data class VisualUnderstandingResult(
    val status: VisualValidationStatus,
    val overallUncertainty: VisualUncertaintyLevel,
    val elements: List<VisualElementSpec> = emptyList(),
    val tables: List<ExtractedTableSpec> = emptyList(),
    val canProceedWithReliableData: Boolean = true,
    val structuralConsistencyVerified: Boolean = true,
    val imageAccuracyIndependentlyVerified: Boolean = false,
    val structuralIssues: List<String> = emptyList(),
    val uncertaintyWarnings: List<String> = emptyList(),
    val summaryMessage: String = "",
)

/**
 * General-purpose Visual Understanding & Uncertainty Validator.
 * Verifies internal structural consistency between Gemini's `visualExtraction` metadata and
 * rendered `SolutionBlock` entries (row/column alignment, preserved empty cells, `[UNREADABLE]` markers,
 * and honest uncertainty reporting). Note: agreement between `visualExtraction` and `SolutionBlock`
 * establishes internal consistency only—it does NOT independently verify pixel-level image accuracy.
 */
object VisualUnderstandingValidator {

    const val UNREADABLE_CELL_TOKEN = "[UNREADABLE]"

    private val UNREADABLE_TOKEN_REGEX = Regex(
        "(\\[\\s*(?:unreadable|unclear|illegible|cropped|missing_cropped|missing)\\s*\\]|\\?{3,}|غير\\s+واضح|غير\\s+مقروء|مقصوص)",
        RegexOption.IGNORE_CASE,
    )

    private val FALSE_COMPLETENESS_REGEX = Regex(
        "(all\\s+cells\\s+were\\s+(?:clearly\\s+)?read|table\\s+was\\s+completely\\s+extracted|" +
            "completely\\s+readable|all\\s+values\\s+were\\s+read|no\\s+missing\\s+or\\s+unreadable|" +
            "تم\\s+استخراج\\s+الجدول\\s+بالكامل|تمت\\s+قراءة\\s+جميع\\s+(?:الخلايا|القيم))",
        RegexOption.IGNORE_CASE,
    )

    fun isUnreadableToken(cell: String): Boolean =
        UNREADABLE_TOKEN_REGEX.containsMatchIn(cell.trim())

    fun parseVisualExtractionJson(
        visualJson: JSONObject?,
        defaultQuestionNumber: String = "",
    ): Pair<List<VisualElementSpec>, List<ExtractedTableSpec>> {
        if (visualJson == null) return emptyList<VisualElementSpec>() to emptyList()

        val elementsArr = visualJson.optJSONArray("visualElements")
        val elements = buildList {
            if (elementsArr != null) {
                for (i in 0 until minOf(elementsArr.length(), 60)) {
                    val obj = elementsArr.optJSONObject(i) ?: continue
                    val order = obj.optInt("readingOrder", i + 1)
                    val kind = VisualContentKind.fromRaw(obj.optString("kind"))
                    val conf = VisualUncertaintyLevel.fromRaw(obj.optString("confidence"))
                    val label = obj.optString("label").trim()
                    val linkedQ = obj.optString("linkedQuestionNumber", defaultQuestionNumber)
                        .trim()
                        .ifBlank { defaultQuestionNumber }
                    val refs = readNonEmptyStrings(obj.optJSONArray("referencedElementLabels"))
                    val note = obj.optString("note").trim()
                    add(
                        VisualElementSpec(
                            readingOrder = order,
                            kind = kind,
                            confidence = conf,
                            label = label,
                            linkedQuestionNumber = linkedQ,
                            referencedElementLabels = refs,
                            note = note,
                        )
                    )
                }
            }
        }.sortedBy { it.readingOrder }

        val tablesArr = visualJson.optJSONArray("tables")
        val tables = buildList {
            if (tablesArr != null) {
                for (i in 0 until minOf(tablesArr.length(), 20)) {
                    val tObj = tablesArr.optJSONObject(i) ?: continue
                    val title = tObj.optString("title").trim()
                    val headers = readPositionalCells(tObj.optJSONArray("headers"))
                    val rowsArr = tObj.optJSONArray("rows")
                    val rows = buildList {
                        if (rowsArr != null) {
                            for (r in 0 until minOf(rowsArr.length(), 80)) {
                                val rItem = rowsArr.opt(r) ?: continue
                                val cells = when (rItem) {
                                    is JSONObject -> readPositionalCells(rItem.optJSONArray("cells"))
                                    is JSONArray -> readPositionalCells(rItem)
                                    else -> emptyList()
                                }
                                if (cells.isNotEmpty()) add(cells)
                            }
                        }
                    }
                    val mergedNotes = readNonEmptyStrings(tObj.optJSONArray("mergedCellNotes"))
                    val unreadableFlag = tObj.optBoolean("unreadableCellsPresent", false) ||
                        rows.flatten().any(::isUnreadableToken) ||
                        headers.any(::isUnreadableToken)
                    val croppedBorder = tObj.optBoolean("hasCroppedBorder", false)
                    val linkedQ = tObj.optString("linkedQuestionNumber", defaultQuestionNumber)
                        .trim()
                        .ifBlank { defaultQuestionNumber }
                    if (headers.isNotEmpty() || rows.isNotEmpty() || unreadableFlag || croppedBorder) {
                        add(
                            ExtractedTableSpec(
                                title = title,
                                headers = headers,
                                rows = rows,
                                mergedCellNotes = mergedNotes,
                                unreadableCellsPresent = unreadableFlag,
                                hasCroppedBorder = croppedBorder,
                                linkedQuestionNumber = linkedQ,
                            )
                        )
                    }
                }
            }
        }

        return elements to tables
    }

    fun validateQuestion(
        question: SolvedQuestion,
        visualExtractionJson: JSONObject? = null,
        imageQuality: ImageQualityAssessment? = null,
    ): VisualUnderstandingResult {
        val parsed = AdaptiveSolutionParser.parse(
            blocksJson = question.blocksJson,
            steps = question.steps,
            finalAnswer = question.finalAnswer,
            questionText = question.questionText,
            questionType = question.questionType,
        )

        val (elements, extractedTables) = parseVisualExtractionJson(
            visualJson = visualExtractionJson,
            defaultQuestionNumber = question.number,
        )
        val parsedBlockTables = parsed.blocks.filterIsInstance<SolutionBlock.Table>()

        val declaredOverall = visualExtractionJson?.optString("overallUncertainty")
            ?.takeIf { it.isNotBlank() }
            ?.let(VisualUncertaintyLevel::fromRaw)
            ?: VisualUncertaintyLevel.CLEAR
        val uncertaintyReason = visualExtractionJson?.optString("uncertaintyReason")?.trim().orEmpty()
        val canProceed = visualExtractionJson?.optBoolean("canProceedWithReliableData", true) ?: true

        val combinedText = buildString {
            append(question.questionText).append('\n')
            append(question.finalAnswer).append('\n')
            append(question.confidenceNote).append('\n')
            question.steps.forEach { append(it).append('\n') }
            append(AdaptiveSolutionParser.toReadableText(parsed.blocks))
        }

        val structuralIssues = mutableListOf<String>()
        val uncertaintyWarnings = mutableListOf<String>()

        // 1. Determine worst uncertainty level across metadata, elements, tables, blocks, and image quality.
        var worstUncertainty = declaredOverall
        elements.forEach { elem ->
            if (elem.confidence.severity > worstUncertainty.severity) {
                worstUncertainty = elem.confidence
            }
        }

        val hasUnreadableTableCell = extractedTables.any { it.unreadableCellsPresent || it.unreadableCoordinates.isNotEmpty() } ||
            parsedBlockTables.any { t ->
                t.headers.any(::isUnreadableToken) || t.rows.flatten().any(::isUnreadableToken)
            }
        val hasCroppedTableBorder = extractedTables.any { it.hasCroppedBorder }
        val hasUnreadableInText = UNREADABLE_TOKEN_REGEX.containsMatchIn(combinedText)

        if (hasUnreadableTableCell && worstUncertainty.severity < VisualUncertaintyLevel.UNREADABLE.severity) {
            worstUncertainty = VisualUncertaintyLevel.UNREADABLE
        } else if (hasCroppedTableBorder && worstUncertainty.severity < VisualUncertaintyLevel.CROPPED_INCOMPLETE.severity) {
            worstUncertainty = VisualUncertaintyLevel.CROPPED_INCOMPLETE
        } else if (hasUnreadableInText && worstUncertainty == VisualUncertaintyLevel.CLEAR) {
            worstUncertainty = VisualUncertaintyLevel.LOW_CONFIDENCE
        }

        if (imageQuality?.isUnreadableLikely == true && worstUncertainty == VisualUncertaintyLevel.CLEAR) {
            worstUncertainty = VisualUncertaintyLevel.LOW_CONFIDENCE
        }

        // 2. Internal Structural Consistency Verification:
        // Compare extracted tables in visualExtraction against rendered SolutionBlock.Table blocks
        // to ensure NO rows, columns, headers, empty cells, values, or [UNREADABLE] cells diverged
        // or were silently altered between the two Gemini-generated representations.
        // Note: This validates internal consistency ONLY and cannot prove ground-truth image accuracy.
        if (extractedTables.isNotEmpty()) {
            if (parsedBlockTables.isEmpty()) {
                structuralIssues.add(
                    "Visual extraction detected ${extractedTables.size} table(s), but structured `table` block(s) were omitted or flattened into plain text."
                )
            } else {
                extractedTables.forEachIndexed { idx, srcTable ->
                    val blockTable = parsedBlockTables.getOrNull(idx)
                    if (blockTable == null) {
                        structuralIssues.add("Extracted table #${idx + 1} is missing from structured `table` blocks.")
                    } else {
                        if (srcTable.rowCount > 0 && blockTable.rows.size < srcTable.rowCount) {
                            structuralIssues.add(
                                "Table #${idx + 1} lost rows (${blockTable.rows.size} preserved vs ${srcTable.rowCount} extracted)."
                            )
                        } else if (srcTable.rowCount > 0 && blockTable.rows.size > srcTable.rowCount) {
                            structuralIssues.add(
                                "Table #${idx + 1} rendered extra rows (${blockTable.rows.size} vs ${srcTable.rowCount} extracted)."
                            )
                        }
                        if (srcTable.columnCount > 0) {
                            val blockCols = maxOf(
                                blockTable.headers.size,
                                blockTable.rows.maxOfOrNull { it.size } ?: 0,
                            )
                            if (blockCols < srcTable.columnCount) {
                                structuralIssues.add(
                                    "Table #${idx + 1} lost columns ($blockCols preserved vs ${srcTable.columnCount} extracted)."
                                )
                            }
                        }
                        // Verify headers match across non-empty columns.
                        srcTable.headers.forEachIndexed { cIdx, srcHeader ->
                            val dstHeader = blockTable.headers.getOrNull(cIdx).orEmpty()
                            if (srcHeader.isNotBlank() && dstHeader.isBlank()) {
                                structuralIssues.add(
                                    "Table #${idx + 1} header '$srcHeader' at col ${cIdx + 1} was dropped."
                                )
                            } else if (srcHeader.isNotBlank() && dstHeader != srcHeader) {
                                structuralIssues.add(
                                    "Table #${idx + 1} header mismatch at col ${cIdx + 1}: '$srcHeader' vs '$dstHeader'."
                                )
                            }
                        }
                        // Verify row/cell alignment & that [UNREADABLE] or extracted cell values were NOT altered or dropped.
                        srcTable.rows.forEachIndexed { rIdx, srcRow ->
                            val dstRow = blockTable.rows.getOrNull(rIdx)
                            if (dstRow != null) {
                                srcRow.forEachIndexed { cIdx, srcCell ->
                                    val dstCell = dstRow.getOrNull(cIdx).orEmpty()
                                    if (isUnreadableToken(srcCell) && dstCell.isNotBlank() && !isUnreadableToken(dstCell)) {
                                        structuralIssues.add(
                                            "Table #${idx + 1} cell (row ${rIdx + 1}, col ${cIdx + 1}) was unreadable but replaced with '$dstCell'."
                                        )
                                    } else if (srcCell.isNotBlank() && dstCell.isBlank()) {
                                        structuralIssues.add(
                                            "Table #${idx + 1} value '$srcCell' at (row ${rIdx + 1}, col ${cIdx + 1}) was dropped."
                                        )
                                    } else if (srcCell.isBlank() && dstCell.isNotBlank()) {
                                        structuralIssues.add(
                                            "Table #${idx + 1} empty cell at (row ${rIdx + 1}, col ${cIdx + 1}) was filled with '$dstCell'."
                                        )
                                    } else if (srcCell.isNotBlank() && dstCell != srcCell) {
                                        structuralIssues.add(
                                            "Table #${idx + 1} cell (row ${rIdx + 1}, col ${cIdx + 1}) differs between extracted '$srcCell' and rendered '$dstCell'."
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Reject false completeness claims when unreadable/cropped regions exist, and preserve
        // uncertainty if completeness is claimed without independent image-level verification.
        if (FALSE_COMPLETENESS_REGEX.containsMatchIn(combinedText)) {
            if (hasUnreadableTableCell || hasCroppedTableBorder ||
                worstUncertainty in setOf(
                    VisualUncertaintyLevel.UNREADABLE,
                    VisualUncertaintyLevel.CROPPED_INCOMPLETE,
                    VisualUncertaintyLevel.AMBIGUOUS_CONFLICTING,
                )
            ) {
                structuralIssues.add(
                    "Response falsely claimed complete table/value extraction even though unreadable or cropped cells exist."
                )
            } else if (extractedTables.isNotEmpty() || parsedBlockTables.isNotEmpty()) {
                uncertaintyWarnings.add(
                    "Response claimed complete table extraction, but raw image accuracy cannot be independently verified beyond structural consistency."
                )
            }
        }

        // Compute limitation acknowledgement up front so non-table visual checks can share it.
        val noteOrAnswerMentionsLimitation = question.confidenceNote.isNotBlank() ||
            UNREADABLE_TOKEN_REGEX.containsMatchIn(question.finalAnswer) ||
            listOf("unclear", "unreadable", "cropped", "incomplete", "ambiguous", "low confidence", "غير واضح", "مقصوص", "ناقص")
                .any { token ->
                    token in question.finalAnswer.lowercase(Locale.ROOT) ||
                        token in question.confidenceNote.lowercase(Locale.ROOT)
                }

        val solutionOnlyText = buildString {
            append(question.finalAnswer).append('\n')
            append(question.confidenceNote).append('\n')
            question.steps.forEach { append(it).append('\n') }
            append(AdaptiveSolutionParser.toReadableText(parsed.blocks))
        }

        // 4. Visual structure checks beyond tables: charts, diagrams, figures, code, formulas,
        // handwritten annotations, table elements lacking specs, and element cross-references.
        val parsedBlockCharts = parsed.blocks.filterIsInstance<SolutionBlock.Chart>()
        val parsedBlockCodes = parsed.blocks.filterIsInstance<SolutionBlock.Code>()
        val hasMathBlock = parsed.blocks.any { it is SolutionBlock.Formula || it is SolutionBlock.Substitution }

        // 4a. TABLE elements with neither extracted table specs nor rendered Table blocks
        val tableElements = elements.filter { it.kind == VisualContentKind.TABLE }
        if (tableElements.isNotEmpty() && extractedTables.isEmpty() && parsedBlockTables.isEmpty()) {
            val readableTables = tableElements.count { it.confidence.severity < VisualUncertaintyLevel.CROPPED_INCOMPLETE.severity }
            if (readableTables > 0) {
                structuralIssues.add(
                    "Visual extraction detected $readableTables readable table element(s), but no table specification or structured `table` block was preserved."
                )
            } else {
                uncertaintyWarnings.add(
                    "Table element(s) were marked unreadable or cropped and could not be rendered as structured `table` blocks."
                )
                if (!noteOrAnswerMentionsLimitation) {
                    structuralIssues.add(
                        "Unreadable or cropped table element(s) were omitted without acknowledging the limitation."
                    )
                }
            }
        }

        // 4b. CHART elements vs SolutionBlock.Chart
        val chartElements = elements.filter { it.kind == VisualContentKind.CHART }
        if (chartElements.isNotEmpty()) {
            val readableChartCount = chartElements.count { it.confidence.severity < VisualUncertaintyLevel.CROPPED_INCOMPLETE.severity }
            if (parsedBlockCharts.isEmpty()) {
                if (readableChartCount > 0) {
                    structuralIssues.add(
                        "Visual extraction detected $readableChartCount readable chart(s), but structured `chart` block(s) were omitted."
                    )
                } else {
                    uncertaintyWarnings.add(
                        "Chart element(s) were marked unreadable or cropped and no structured `chart` block could be rendered."
                    )
                    if (!noteOrAnswerMentionsLimitation) {
                        structuralIssues.add(
                            "Unreadable or cropped chart element(s) were omitted without acknowledging the limitation."
                        )
                    }
                }
            } else if (readableChartCount > parsedBlockCharts.size) {
                structuralIssues.add(
                    "Visual extraction detected $readableChartCount readable chart(s), but only ${parsedBlockCharts.size} structured `chart` block(s) were preserved."
                )
            }
            chartElements.filter { it.confidence != VisualUncertaintyLevel.CLEAR }.forEach { elem ->
                val desc = formatElementDescriptor(elem)
                uncertaintyWarnings.add("Chart $desc has visual uncertainty (${elem.confidence.key}).")
                if (elem.confidence in setOf(VisualUncertaintyLevel.CROPPED_INCOMPLETE, VisualUncertaintyLevel.UNREADABLE) &&
                    !noteOrAnswerMentionsLimitation
                ) {
                    structuralIssues.add("Chart $desc is ${elem.confidence.key}, but the limitation was not reported.")
                }
            }
        }

        // 4c. Collect referenced labels & known labels for cross-reference verification
        val referencedLabelsLower = elements
            .flatMap { it.referencedElementLabels }
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .toSet()

        val knownLabelsLower = buildSet {
            elements.forEach { elem ->
                elem.label.trim().lowercase(Locale.ROOT).takeIf(String::isNotEmpty)?.let(::add)
            }
            extractedTables.forEach { table ->
                table.title.trim().lowercase(Locale.ROOT).takeIf(String::isNotEmpty)?.let(::add)
            }
            parsed.blocks.forEach { block ->
                val blockLabel = when (block) {
                    is SolutionBlock.Table -> block.title
                    is SolutionBlock.Chart -> block.title
                    is SolutionBlock.Gantt -> block.title
                    is SolutionBlock.Formula -> block.label
                    is SolutionBlock.Code -> block.title
                    is SolutionBlock.Substitution -> block.title
                    is SolutionBlock.ListBlock -> block.title
                    is SolutionBlock.Callout -> block.title
                    is SolutionBlock.FallbackText -> block.title
                    else -> ""
                }.trim().lowercase(Locale.ROOT)
                if (blockLabel.isNotEmpty()) add(blockLabel)
            }
        }

        elements.forEach { elem ->
            elem.referencedElementLabels.forEach { rawRef ->
                val refNorm = rawRef.trim().lowercase(Locale.ROOT)
                if (refNorm.isNotEmpty()) {
                    val resolved = knownLabelsLower.any { known ->
                        known == refNorm || known.contains(refNorm) || refNorm.contains(known)
                    }
                    if (!resolved) {
                        val srcDesc = elem.label.ifBlank { elem.kind.key }
                        uncertaintyWarnings.add(
                            "Element '$srcDesc' references '$rawRef', which was not found in extracted elements or structured blocks."
                        )
                    }
                }
            }
        }

        // 4d. DIAGRAM and FIGURE_ILLUSTRATION elements
        val solutionTokens = extractSignificantTokens(solutionOnlyText)
        elements.filter {
            it.kind == VisualContentKind.DIAGRAM || it.kind == VisualContentKind.FIGURE_ILLUSTRATION
        }.forEach { elem ->
            val desc = formatElementDescriptor(elem)
            val kindLabel = if (elem.kind == VisualContentKind.DIAGRAM) "Diagram" else "Figure"
            if (elem.confidence != VisualUncertaintyLevel.CLEAR) {
                uncertaintyWarnings.add("$kindLabel $desc has visual uncertainty (${elem.confidence.key}).")
                if (elem.confidence in setOf(VisualUncertaintyLevel.CROPPED_INCOMPLETE, VisualUncertaintyLevel.UNREADABLE) &&
                    !noteOrAnswerMentionsLimitation
                ) {
                    structuralIssues.add("$kindLabel $desc is ${elem.confidence.key}, but the limitation was not reported.")
                }
            }
            val elemLabelLower = elem.label.trim().lowercase(Locale.ROOT)
            val isReferenced = elemLabelLower.isNotEmpty() && referencedLabelsLower.any { ref ->
                ref == elemLabelLower || ref.contains(elemLabelLower) || elemLabelLower.contains(ref)
            }
            if (isReferenced) {
                val elemTokens = extractSignificantTokens("${elem.label} ${elem.note}")
                if (elemTokens.isNotEmpty() && elemTokens.none { it in solutionTokens }) {
                    uncertaintyWarnings.add(
                        "Referenced $kindLabel $desc was not reflected in the solution text or structured blocks."
                    )
                }
            }
        }

        // 4e. CODE elements
        val readableCodeElements = elements.filter {
            it.kind == VisualContentKind.CODE &&
                it.confidence.severity < VisualUncertaintyLevel.CROPPED_INCOMPLETE.severity
        }
        if (readableCodeElements.isNotEmpty() &&
            parsedBlockCodes.isEmpty() &&
            !CODE_SYNTAX_REGEX.containsMatchIn(solutionOnlyText)
        ) {
            structuralIssues.add(
                "Visual extraction detected readable code element(s), but no structured `code` block or code snippet was preserved in the solution."
            )
        }

        // 4f. MATHEMATICAL_FORMULA elements
        val readableFormulaElements = elements.filter {
            it.kind == VisualContentKind.MATHEMATICAL_FORMULA &&
                it.confidence.severity < VisualUncertaintyLevel.CROPPED_INCOMPLETE.severity
        }
        if (readableFormulaElements.isNotEmpty() &&
            !hasMathBlock &&
            !MATH_SYMBOL_REGEX.containsMatchIn(solutionOnlyText)
        ) {
            uncertaintyWarnings.add(
                "Visual extraction detected mathematical formula element(s), but no structured formula block or mathematical notation was found in the solution."
            )
        }

        // 4g. HANDWRITTEN_ANNOTATION elements
        elements.filter { it.kind == VisualContentKind.HANDWRITTEN_ANNOTATION && it.confidence != VisualUncertaintyLevel.CLEAR }
            .forEach { elem ->
                val desc = formatElementDescriptor(elem)
                uncertaintyWarnings.add("Handwritten annotation $desc has visual uncertainty (${elem.confidence.key}).")
                if (elem.confidence in setOf(VisualUncertaintyLevel.CROPPED_INCOMPLETE, VisualUncertaintyLevel.UNREADABLE) &&
                    !noteOrAnswerMentionsLimitation
                ) {
                    structuralIssues.add(
                        "Handwritten annotation $desc is ${elem.confidence.key}, but the limitation was not reported."
                    )
                }
            }

        // 4h. Check that question text isn't needlessly duplicated inside multiple blocks.
        if (parsed.blocks.size >= 3 && question.questionText.length >= 40) {
            val normalizedPrompt = question.questionText.trim().lowercase(Locale.ROOT)
            val duplicatedBlocks = parsed.blocks.count { block ->
                when (block) {
                    is SolutionBlock.Paragraph -> block.text.trim().lowercase(Locale.ROOT) == normalizedPrompt
                    is SolutionBlock.Callout -> block.text.trim().lowercase(Locale.ROOT) == normalizedPrompt
                    else -> false
                }
            }
            if (duplicatedBlocks >= 2) {
                uncertaintyWarnings.add("Question text was duplicated inside multiple solution blocks.")
            }
        }

        // 5. Build clear, honest uncertainty warnings & detect unacknowledged uncertainty
        if (worstUncertainty != VisualUncertaintyLevel.CLEAR) {
            val coordsDesc = extractedTables.flatMapIndexed { tIdx, table ->
                table.unreadableCoordinates.map { (r, c) ->
                    "table ${tIdx + 1} row ${r + 1}, col ${c + 1}"
                }
            }
            val blockCoordsDesc = parsedBlockTables.flatMapIndexed { tIdx, table ->
                buildList {
                    table.rows.forEachIndexed { r, row ->
                        row.forEachIndexed { c, cell ->
                            if (isUnreadableToken(cell)) {
                                add("table ${tIdx + 1} row ${r + 1}, col ${c + 1}")
                            }
                        }
                    }
                }
            }
            val nonTableUncertainDesc = elements
                .filter { it.kind != VisualContentKind.TABLE && it.confidence != VisualUncertaintyLevel.CLEAR }
                .map { elem ->
                    val labelPart = elem.label.ifBlank { elem.kind.key }
                    "$labelPart (${elem.confidence.key})"
                }
            val allCoords = (coordsDesc + blockCoordsDesc + nonTableUncertainDesc).distinct()

            val msg = buildString {
                when (worstUncertainty) {
                    VisualUncertaintyLevel.UNREADABLE -> append("Unreadable visual content detected")
                    VisualUncertaintyLevel.CROPPED_INCOMPLETE -> append("Cropped or incomplete question/region detected")
                    VisualUncertaintyLevel.AMBIGUOUS_CONFLICTING -> append("Visually ambiguous or conflicting symbols detected")
                    VisualUncertaintyLevel.LOW_CONFIDENCE -> append("Low visual confidence on faint, small, or handwritten content")
                    VisualUncertaintyLevel.CLEAR -> Unit
                }
                if (allCoords.isNotEmpty()) {
                    append(" at ${allCoords.joinToString("; ")}")
                }
                if (uncertaintyReason.isNotBlank()) {
                    append(": $uncertaintyReason")
                } else {
                    append(".")
                }
            }
            uncertaintyWarnings.add(msg)

            if (!canProceed && !noteOrAnswerMentionsLimitation) {
                structuralIssues.add(
                    "Critical visual input is ${worstUncertainty.key}, making reliable solving impossible, but the limitation was not reported."
                )
            } else if (!noteOrAnswerMentionsLimitation) {
                uncertaintyWarnings.add(
                    "Uncertain/unreadable visual input was detected; review extracted values carefully."
                )
            }
        }

        if (imageQuality != null && imageQuality.warnings.isNotEmpty() && worstUncertainty == VisualUncertaintyLevel.CLEAR) {
            uncertaintyWarnings.addAll(imageQuality.warnings)
        }

        val allTablesForSummary = if (extractedTables.isNotEmpty()) {
            extractedTables
        } else {
            parsedBlockTables.map { b ->
                ExtractedTableSpec(
                    title = b.title,
                    headers = b.headers,
                    rows = b.rows,
                    unreadableCellsPresent = b.headers.any(::isUnreadableToken) || b.rows.flatten().any(::isUnreadableToken),
                    linkedQuestionNumber = question.number,
                )
            }
        }

        val structuralConsistent = structuralIssues.isEmpty()

        val status = when {
            !structuralConsistent -> VisualValidationStatus.REQUIRES_CORRECTION
            uncertaintyWarnings.isNotEmpty() || worstUncertainty != VisualUncertaintyLevel.CLEAR ->
                VisualValidationStatus.VERIFIED_WITH_UNCERTAINTY
            else -> VisualValidationStatus.VERIFIED
        }

        val summary = when (status) {
            VisualValidationStatus.REQUIRES_CORRECTION -> structuralIssues.joinToString(" ")
            VisualValidationStatus.VERIFIED_WITH_UNCERTAINTY -> uncertaintyWarnings.joinToString(" ")
            VisualValidationStatus.VERIFIED ->
                "Internal structural consistency verified; raw image visual accuracy is not independently verified."
        }

        return VisualUnderstandingResult(
            status = status,
            overallUncertainty = worstUncertainty,
            elements = elements,
            tables = allTablesForSummary,
            canProceedWithReliableData = canProceed,
            structuralConsistencyVerified = structuralConsistent,
            imageAccuracyIndependentlyVerified = false,
            structuralIssues = structuralIssues,
            uncertaintyWarnings = uncertaintyWarnings,
            summaryMessage = summary,
        )
    }

    private val CODE_SYNTAX_REGEX = Regex(
        "(```|\\b(?:fun|def|class|struct|void|int|public|private|return|for|while|if)\\b\\s*[a-zA-Z_]|[{};].*[{};])",
    )

    private val MATH_SYMBOL_REGEX = Regex("[=\\\\^/∫∑√]")

    private val NON_TABLE_STOP_WORDS = setOf(
        "the", "and", "for", "with", "from", "this", "that", "fig", "figure", "diagram",
        "chart", "graph", "plot", "image", "shown", "below", "above", "see", "into",
    )

    private fun formatElementDescriptor(elem: VisualElementSpec): String = when {
        elem.label.isNotBlank() && elem.note.isNotBlank() -> "'${elem.label}' (${elem.note})"
        elem.label.isNotBlank() -> "'${elem.label}'"
        elem.note.isNotBlank() -> "(${elem.note})"
        else -> "#${elem.readingOrder}"
    }

    private fun extractSignificantTokens(text: String): Set<String> =
        text.lowercase(Locale.ROOT)
            .split(Regex("[^a-z0-9\\u0600-\\u06ff]+"))
            .filter { it.length >= 3 && it !in NON_TABLE_STOP_WORDS }
            .toSet()

    private fun readNonEmptyStrings(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim()
                if (s.isNotEmpty() && s != "null") add(s)
            }
        }
    }

    private fun readPositionalCells(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                if (arr.isNull(i)) {
                    add("")
                } else {
                    val s = arr.optString(i).trim()
                    add(if (s == "null") "" else s)
                }
            }
        }
    }
}
