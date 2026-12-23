package com.example.presentation

import com.example.data.SolvedQuestion
import com.example.ui.solution.ParsedSolution
import com.example.ui.solution.SolutionBlock

/**
 * Deterministic integrity validator comparing the original [SolvedQuestion] and [ParsedSolution]
 * against a generated [PresentationPlan]. Guarantees zero content loss, zero mutation of equations,
 * code, tables, empty cells, or values, zero invented charts, valid section references, and
 * faithful verification-status preservation.
 */
object PresentationIntegrityValidator {

    fun validate(
        plan: PresentationPlan,
        originalQuestion: SolvedQuestion,
        originalParsed: ParsedSolution,
        expectedVerificationStatus: com.example.orchestrator.ConsolidatedVerificationStatus? = null,
    ): PresentationIntegrityReport {
        val issues = mutableListOf<PresentationIntegrityIssue>()

        // 1. Original source references must remain unchanged
        if (plan.sourceQuestion != originalQuestion) {
            issues.add(
                PresentationIntegrityIssue(
                    code = "SOURCE_QUESTION_MUTATED",
                    message = "Presentation plan altered original SolvedQuestion snapshot.",
                    isCritical = true,
                )
            )
        }
        if (plan.sourceParsedSolution != originalParsed) {
            issues.add(
                PresentationIntegrityIssue(
                    code = "SOURCE_PARSED_SOLUTION_MUTATED",
                    message = "Presentation plan altered original ParsedSolution snapshot.",
                    isCritical = true,
                )
            )
        }

        val allElements = plan.sections.flatMap { it.elements }
        val blockElements = allElements.filter { it.kind == PresentationElementKind.SOLUTION_BLOCK }
        val presentedByBlockId = blockElements.associateBy { it.sourceBlockId.orEmpty() }

        var codeExact = true
        var equationsExact = true
        var tablesExact = true
        var valuesExact = true
        var noUnsupportedAdded = true

        // 2. Every original SolutionBlock must be preserved with exact content and zero mutation
        val originalBlockCount = originalParsed.blocks.size
        var preservedBlockCount = 0

        originalParsed.blocks.forEachIndexed { idx, originalBlock ->
            val expectedId = PresentationSupport.stableBlockId(
                questionIndex = plan.blockIdMap.entries.firstOrNull { it.value == idx }?.key
                    ?.substringBefore("_blk_")?.removePrefix("q")?.toIntOrNull() ?: 0,
                blockIndex = idx,
                block = originalBlock,
            )
            val matched = presentedByBlockId[expectedId]
                ?: blockElements.firstOrNull { it.sourceBlockId?.endsWith("_blk_${idx}_${originalBlock.typeKey}") == true }

            if (matched == null || matched.sourceBlock == null) {
                issues.add(
                    PresentationIntegrityIssue(
                        code = "MISSING_ORIGINAL_BLOCK",
                        message = "Original block #$idx (${originalBlock.typeKey}) is missing from presentation plan.",
                        targetId = expectedId,
                        isCritical = true,
                    )
                )
                when (originalBlock) {
                    is SolutionBlock.Code -> codeExact = false
                    is SolutionBlock.Formula -> equationsExact = false
                    is SolutionBlock.Table -> tablesExact = false
                    else -> valuesExact = false
                }
                return@forEachIndexed
            }

            if (matched.sourceBlock != originalBlock) {
                issues.add(
                    PresentationIntegrityIssue(
                        code = "MODIFIED_ORIGINAL_BLOCK",
                        message = "Block #$idx (${originalBlock.typeKey}) differs from original ParsedSolution block.",
                        targetId = expectedId,
                        isCritical = true,
                    )
                )
                when (originalBlock) {
                    is SolutionBlock.Code -> codeExact = false
                    is SolutionBlock.Formula, is SolutionBlock.Substitution -> equationsExact = false
                    is SolutionBlock.Table -> tablesExact = false
                    else -> valuesExact = false
                }
            } else {
                // Extra explicit deep checks for code, equations, and table empty cells
                when (originalBlock) {
                    is SolutionBlock.Code -> {
                        val presentedCode = (matched.sourceBlock as SolutionBlock.Code).code
                        if (presentedCode != originalBlock.code || (matched.exactText.isNotEmpty() && matched.exactText != originalBlock.code)) {
                            codeExact = false
                            issues.add(
                                PresentationIntegrityIssue(
                                    code = "CODE_MODIFIED",
                                    message = "Code block #$idx text does not match original verbatim code.",
                                    targetId = expectedId,
                                    isCritical = true,
                                )
                            )
                        }
                    }
                    is SolutionBlock.Formula -> {
                        val presentedLatex = (matched.sourceBlock as SolutionBlock.Formula).latex
                        if (presentedLatex != originalBlock.latex) {
                            equationsExact = false
                            issues.add(
                                PresentationIntegrityIssue(
                                    code = "EQUATION_MODIFIED",
                                    message = "Formula block #$idx expression does not match original LaTeX/equation.",
                                    targetId = expectedId,
                                    isCritical = true,
                                )
                            )
                        }
                    }
                    is SolutionBlock.Table -> {
                        val presentedTable = matched.sourceBlock as SolutionBlock.Table
                        if (presentedTable.headers != originalBlock.headers ||
                            presentedTable.rows.size != originalBlock.rows.size ||
                            presentedTable.rows != originalBlock.rows
                        ) {
                            tablesExact = false
                            issues.add(
                                PresentationIntegrityIssue(
                                    code = "TABLE_MODIFIED",
                                    message = "Table block #$idx headers, rows, or empty cells changed.",
                                    targetId = expectedId,
                                    isCritical = true,
                                )
                            )
                        }
                    }
                    else -> Unit
                }
                preservedBlockCount++
            }
        }

        // 3. Reject any unsupported invented SolutionBlock (especially invented charts/tables/code)
        val allowedBlockIds = plan.blockIdMap.keys
        blockElements.forEach { el ->
            val id = el.sourceBlockId
            if (id.isNullOrBlank() || id !in allowedBlockIds) {
                noUnsupportedAdded = false
                issues.add(
                    PresentationIntegrityIssue(
                        code = "UNSUPPORTED_BLOCK_INTRODUCED",
                        message = "Presentation includes a block not traceable to original ParsedSolution: '${el.elementId}'.",
                        targetId = el.elementId,
                        isCritical = true,
                    )
                )
            }
        }

        // 4. When no blocks existed and raw steps exist, every non-blank step must be preserved
        val originalStepCount = originalQuestion.steps.count { it.isNotBlank() }
        val stepElements = allElements.filter { it.kind == PresentationElementKind.STEP_TEXT }
        val preservedStepCount = if (originalParsed.blocks.isEmpty()) {
            val presentStepIndices = stepElements.mapNotNull { it.sourceStepIndex }.toSet()
            var okCount = 0
            originalQuestion.steps.forEachIndexed { idx, raw ->
                if (raw.isBlank()) return@forEachIndexed
                if (idx !in presentStepIndices) {
                    issues.add(
                        PresentationIntegrityIssue(
                            code = "MISSING_ORIGINAL_STEP",
                            message = "Original step #${idx + 1} is missing from presentation.",
                            targetId = "step_$idx",
                            isCritical = true,
                        )
                    )
                } else {
                    val el = stepElements.firstOrNull { it.sourceStepIndex == idx }
                    if (el != null && el.exactText != raw) {
                        valuesExact = false
                        issues.add(
                            PresentationIntegrityIssue(
                                code = "STEP_TEXT_MODIFIED",
                                message = "Step #${idx + 1} text differs from original SolvedQuestion.",
                                targetId = "step_$idx",
                                isCritical = true,
                            )
                        )
                    } else {
                        okCount++
                    }
                }
            }
            okCount
        } else {
            originalStepCount
        }

        // 5. Final answer preservation when non-blank
        if (originalQuestion.finalAnswer.isNotBlank()) {
            val finalEl = allElements.firstOrNull { it.kind == PresentationElementKind.FINAL_ANSWER }
            if (finalEl == null) {
                valuesExact = false
                issues.add(
                    PresentationIntegrityIssue(
                        code = "MISSING_FINAL_ANSWER",
                        message = "Original final answer is missing from presentation plan.",
                        isCritical = true,
                    )
                )
            } else if (finalEl.exactText != originalQuestion.finalAnswer) {
                valuesExact = false
                issues.add(
                    PresentationIntegrityIssue(
                        code = "MODIFIED_FINAL_ANSWER",
                        message = "Final answer in presentation differs from original SolvedQuestion.finalAnswer.",
                        isCritical = true,
                    )
                )
            }
        }

        // 6. Validate section IDs & dependency references
        val sectionIds = plan.sections.map { it.sectionId }.toSet()
        var sectionRefsValid = sectionIds.size == plan.sections.size
        if (!sectionRefsValid) {
            issues.add(
                PresentationIntegrityIssue(
                    code = "DUPLICATE_SECTION_ID",
                    message = "Presentation plan contains duplicate section identifiers.",
                    isCritical = true,
                )
            )
        }
        plan.sections.forEach { sec ->
            sec.dependsOnSectionIds.forEach { dep ->
                if (dep !in sectionIds) {
                    sectionRefsValid = false
                    issues.add(
                        PresentationIntegrityIssue(
                            code = "INVALID_SECTION_DEPENDENCY",
                            message = "Section '${sec.sectionId}' references missing dependency '$dep'.",
                            targetId = sec.sectionId,
                            isCritical = true,
                        )
                    )
                }
            }
        }

        // 7. Verification status preservation check
        val verificationStatusPreserved = if (expectedVerificationStatus != null) {
            val actualStatus = plan.verificationSummary?.overallStatus
            if (actualStatus != expectedVerificationStatus) {
                issues.add(
                    PresentationIntegrityIssue(
                        code = "VERIFICATION_STATUS_ALTERED",
                        message = "Expected verification status ${expectedVerificationStatus.key} but presentation has ${actualStatus?.key ?: "null"}.",
                        isCritical = true,
                    )
                )
                false
            } else {
                true
            }
        } else {
            true
        }

        val hasCritical = issues.any { it.isCritical }
        return PresentationIntegrityReport(
            isValid = !hasCritical,
            shouldFallbackToClassic = hasCritical,
            issues = issues,
            originalBlockCount = originalBlockCount,
            preservedBlockCount = preservedBlockCount,
            originalStepCount = originalStepCount,
            preservedStepCount = preservedStepCount,
            codeBlocksExactMatch = codeExact,
            equationsExactMatch = equationsExact,
            tablesExactMatch = tablesExact,
            valuesExactMatch = valuesExact,
            verificationStatusPreserved = verificationStatusPreserved,
            sectionReferencesValid = sectionRefsValid,
            noUnsupportedContentAdded = noUnsupportedAdded,
        )
    }
}
