package com.example.presentation

import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.ConsolidatedVerificationStatus
import com.example.ui.solution.BlockDirection
import com.example.ui.solution.SolutionBlock

/**
 * Domain-agnostic Adaptive Presentation Engine.
 * Transforms existing [com.example.ui.solution.ParsedSolution] + optional Phase 3/4/6/7 metadata
 * into a structured, traceable, integrity-validated [PresentationPlan] without regenerating,
 * mutating, truncating, or inventing any solution content.
 */
class AdaptivePresentationEngine(
    private val registry: DomainPresentationRegistry = DefaultDomainPresentationRegistryFactory.createDefault(),
) {

    fun present(context: PresentationContext): PresentationPlan {
        val primaryDomain = context.resolvePrimaryDomain()
        val supportingDomains = context.domainIntelligence?.supportingDomains
            ?.filter { it != primaryDomain }
            ?.distinct()
            .orEmpty()
        val isMixedDomain = context.domainIntelligence?.isMixedDomain == true || supportingDomains.isNotEmpty()

        val adapter = registry.findApplicable(context) ?: GeneralFallbackPresentationAdapter()
        val profile = adapter.profile
        val effectiveStyle = context.preferredStyle ?: if (isMixedDomain) {
            PresentationStyle.MIXED_DOMAIN_COMPOSITE
        } else {
            profile.style
        }

        val warnings = mutableListOf<String>()
        if (adapter.adapterId == "presentation_adapter_general_fallback" &&
            primaryDomain !in setOf(AcademicDomain.UNKNOWN_DOMAIN, AcademicDomain.THEORETICAL)
        ) {
            warnings.add("No dedicated presentation adapter registered for ${primaryDomain.displayName}; using general fallback profile.")
        }

        // Map every original SolutionBlock once with a stable deterministic ID (no deep copying)
        val blockIdMap = linkedMapOf<String, Int>()
        val buckets = linkedMapOf<PresentationSectionRole, MutableList<PresentationElement>>()

        val verificationSummary = PresentationSupport.buildVerificationSummary(
            report = context.verificationReport,
            correctionHistory = context.correctionHistory,
            visualResult = context.visualResult,
        )

        context.parsedSolution.blocks.forEachIndexed { idx, block ->
            val blockId = PresentationSupport.stableBlockId(context.questionIndex, idx, block)
            blockIdMap[blockId] = idx
            val role = adapter.classifyBlock(block, idx, context)
            val stepStatus = context.verificationReport?.stepResults?.getOrNull(idx)?.status
            val langHint = (block as? SolutionBlock.Code)?.language.orEmpty()

            val element = PresentationElement(
                elementId = blockId,
                kind = PresentationElementKind.SOLUTION_BLOCK,
                sourceBlockId = blockId,
                sourceBlock = block,
                sourceStepIndex = idx,
                label = block.typeKey,
                exactText = PresentationSupport.exactBlockText(block),
                direction = block.direction,
                languageHint = langHint,
                stepNumber = idx + 1,
                isVerified = stepStatus?.let { it == ConsolidatedVerificationStatus.VERIFIED },
                verificationStatus = stepStatus,
                metadata = buildMap {
                    put("typeKey", block.typeKey)
                    if (block is SolutionBlock.Table) {
                        put("rowCount", block.rows.size.toString())
                        put("headerCount", block.headers.size.toString())
                    }
                    if (block is SolutionBlock.Chart) {
                        put("pointCount", block.points.size.toString())
                    }
                },
            )
            buckets.getOrPut(role) { mutableListOf() }.add(element)
        }

        // If ParsedSolution has no structured blocks, preserve every non-blank raw step verbatim
        if (context.parsedSolution.blocks.isEmpty()) {
            val stepItems = buckets.getOrPut(PresentationSectionRole.STEP_BY_STEP_DERIVATION) { mutableListOf() }
            context.question.steps.forEachIndexed { idx, raw ->
                if (raw.isNotBlank()) {
                    val stepStatus = context.verificationReport?.stepResults?.getOrNull(idx)?.status
                    stepItems.add(
                        PresentationElement(
                            elementId = "q${context.questionIndex}_step_$idx",
                            kind = PresentationElementKind.STEP_TEXT,
                            sourceStepIndex = idx,
                            label = "Step ${idx + 1}",
                            exactText = raw,
                            direction = BlockDirection.LTR,
                            stepNumber = idx + 1,
                            isVerified = stepStatus?.let { it == ConsolidatedVerificationStatus.VERIFIED },
                            verificationStatus = stepStatus,
                        )
                    )
                }
            }
        }

        // Always preserve original final answer verbatim in its dedicated section when non-blank
        if (context.question.finalAnswer.isNotBlank()) {
            val finalBucket = buckets.getOrPut(PresentationSectionRole.FINAL_RESULT) { mutableListOf() }
            finalBucket.add(
                0,
                PresentationElement(
                    elementId = "q${context.questionIndex}_final_answer",
                    kind = PresentationElementKind.FINAL_ANSWER,
                    label = "Final Answer",
                    exactText = context.question.finalAnswer,
                    isVerified = verificationSummary?.overallStatus == ConsolidatedVerificationStatus.VERIFIED &&
                        verificationSummary.canClaimIndependentlyVerified,
                    verificationStatus = verificationSummary?.overallStatus,
                )
            )
        }

        // Attach approved user-facing Phase 4 reasoning metadata separately (never scratchpad/CoT)
        context.reasoningArtifact?.let { artifact ->
            val reasonEls = PresentationSupport.buildReasoningElements(artifact)
            if (reasonEls.isNotEmpty()) {
                val targetBucket = buckets.getOrPut(PresentationSectionRole.METHODOLOGY_OR_APPROACH) { mutableListOf() }
                targetBucket.addAll(reasonEls)
            }
        }

        // Assemble ordered sections following the selected profile first, never silently dropping unmatched roles
        val profileSpecByRole = profile.sectionSpecs.associateBy { it.role }
        val builtSections = mutableListOf<PresentationSection>()
        val usedRoles = mutableSetOf<PresentationSectionRole>()

        profile.sectionSpecs.sortedBy { it.order }.forEach { spec ->
            val els = buckets[spec.role].orEmpty()
            if (els.isNotEmpty()) {
                usedRoles.add(spec.role)
                builtSections.add(
                    PresentationSection(
                        sectionId = "sec_${spec.role.key}",
                        role = spec.role,
                        title = spec.title,
                        arabicTitle = spec.arabicTitle,
                        order = spec.order,
                        domainTag = primaryDomain,
                        elements = els,
                        collapsibleByDefault = spec.collapsibleByDefault,
                    )
                )
            }
        }

        // Place any remaining roles without silently discarding content
        var extraOrder = 100
        buckets.forEach { (role, els) ->
            if (role !in usedRoles && els.isNotEmpty()) {
                val spec = profileSpecByRole[role]
                builtSections.add(
                    PresentationSection(
                        sectionId = "sec_${role.key}",
                        role = role,
                        title = spec?.title ?: formatRoleTitle(role),
                        arabicTitle = spec?.arabicTitle.orEmpty(),
                        order = spec?.order ?: extraOrder++,
                        domainTag = primaryDomain,
                        elements = els,
                    )
                )
            }
        }

        // Preserve mixed-domain boundaries and explicit upstream dependencies
        if (isMixedDomain && supportingDomains.isNotEmpty()) {
            val depElements = context.mixedDomainDependencies.mapIndexed { idx, dep ->
                PresentationElement(
                    elementId = "meta_mixed_dep_$idx",
                    kind = PresentationElementKind.DEPENDENCY_LINK,
                    label = "${dep.fromEngineId} -> ${dep.toEngineId}",
                    exactText = "${dep.artifactTransferred}: ${dep.reason}",
                    metadata = mapOf(
                        "fromEngineId" to dep.fromEngineId,
                        "toEngineId" to dep.toEngineId,
                    ),
                )
            }
            if (depElements.isNotEmpty()) {
                val anchorId = builtSections.firstOrNull { !it.isMetadataSection }?.sectionId
                builtSections.add(
                    PresentationSection(
                        sectionId = "sec_${PresentationSectionRole.SUBPROBLEM_GROUP.key}",
                        role = PresentationSectionRole.SUBPROBLEM_GROUP,
                        title = "Mixed-Domain Dependencies (${supportingDomains.joinToString(", ") { it.displayName }})",
                        arabicTitle = "تبعيات المجالات المتعددة",
                        order = 5,
                        domainTag = AcademicDomain.MIXED_DOMAIN,
                        dependsOnSectionIds = emptyList(),
                        elements = depElements,
                        isMetadataSection = true,
                        notes = supportingDomains.map { "Supporting domain: ${it.displayName}" },
                    ).also {
                        // Make sure downstream domain note links cleanly if primary exists
                        if (anchorId != null && builtSections.none { s -> s.sectionId == it.sectionId }) {
                            // no-op, just documents relationship safely
                        }
                    }
                )
            }
        }

        // Attach explicit dependency edges between key logical stages (given -> equations/steps -> final -> verification)
        val withDeps = attachStageDependencies(builtSections)

        // Append separated Phase 7 verification metadata section (never mixed into original content)
        if (verificationSummary != null) {
            val verEls = PresentationSupport.buildVerificationElements(verificationSummary)
            val finalSectionId = withDeps.firstOrNull { it.role == PresentationSectionRole.FINAL_RESULT }?.sectionId
            withDeps.add(
                PresentationSection(
                    sectionId = "sec_${PresentationSectionRole.VERIFICATION_NOTES.key}",
                    role = PresentationSectionRole.VERIFICATION_NOTES,
                    title = "Verification & Reliability",
                    arabicTitle = "التحقق والموثوقية",
                    order = 200,
                    domainTag = primaryDomain,
                    dependsOnSectionIds = listOfNotNull(finalSectionId),
                    elements = verEls,
                    isMetadataSection = true,
                )
            )
        }

        // Append separated CorrectionHistory section when available and non-empty
        context.correctionHistory?.let { history ->
            if (history.attempts.isNotEmpty() || history.wasCorrected || history.budgetExhausted) {
                val verSecId = withDeps.firstOrNull { it.role == PresentationSectionRole.VERIFICATION_NOTES }?.sectionId
                withDeps.add(
                    PresentationSection(
                        sectionId = "sec_${PresentationSectionRole.CORRECTION_HISTORY.key}",
                        role = PresentationSectionRole.CORRECTION_HISTORY,
                        title = "Correction History",
                        arabicTitle = "سجل التصحيح",
                        order = 210,
                        domainTag = primaryDomain,
                        dependsOnSectionIds = listOfNotNull(verSecId),
                        elements = PresentationSupport.buildCorrectionHistoryElements(history),
                        isMetadataSection = true,
                    )
                )
            }
        }

        val orderedSections = PresentationSupport.orderSectionsWithDependencies(withDeps)
        val depGraph = orderedSections.associate { it.sectionId to it.dependsOnSectionIds }

        val candidatePlan = PresentationPlan(
            planId = "pres_q${context.questionIndex}_${profile.profileId}",
            profileId = profile.profileId,
            primaryDomain = primaryDomain,
            supportingDomains = supportingDomains,
            isMixedDomain = isMixedDomain,
            style = effectiveStyle,
            sections = orderedSections,
            blockIdMap = blockIdMap,
            sectionDependencyGraph = depGraph,
            verificationSummary = verificationSummary,
            correctionHistory = context.correctionHistory,
            integrityReport = PresentationIntegrityReport(isValid = true, shouldFallbackToClassic = false),
            usedFallbackToClassic = false,
            warnings = warnings,
            sourceQuestion = context.question,
            sourceParsedSolution = context.parsedSolution,
        )

        val expectedVerStatus = context.verificationReport?.overallStatus
            ?: context.correctionHistory?.finalReport?.overallStatus
        val integrity = PresentationIntegrityValidator.validate(
            plan = candidatePlan,
            originalQuestion = context.question,
            originalParsed = context.parsedSolution,
            expectedVerificationStatus = expectedVerStatus,
        )

        return if (integrity.shouldFallbackToClassic) {
            buildClassicFallbackPlan(
                context = context,
                primaryDomain = primaryDomain,
                integrity = integrity,
                verificationSummary = verificationSummary,
            )
        } else {
            candidatePlan.copy(integrityReport = integrity)
        }
    }

    /**
     * Builds a safe Classic fallback plan preserving original steps, final answer, and verification metadata.
     */
    fun buildClassicFallbackPlan(
        context: PresentationContext,
        primaryDomain: AcademicDomain = context.resolvePrimaryDomain(),
        integrity: PresentationIntegrityReport,
        verificationSummary: PresentationVerificationSummary? = PresentationSupport.buildVerificationSummary(
            report = context.verificationReport,
            correctionHistory = context.correctionHistory,
            visualResult = context.visualResult,
        ),
    ): PresentationPlan {
        val elements = mutableListOf<PresentationElement>()
        val blockMap = linkedMapOf<String, Int>()

        if (context.parsedSolution.blocks.isNotEmpty()) {
            context.parsedSolution.blocks.forEachIndexed { idx, block ->
                val id = PresentationSupport.stableBlockId(context.questionIndex, idx, block)
                blockMap[id] = idx
                elements.add(
                    PresentationElement(
                        elementId = id,
                        kind = PresentationElementKind.SOLUTION_BLOCK,
                        sourceBlockId = id,
                        sourceBlock = block,
                        sourceStepIndex = idx,
                        exactText = PresentationSupport.exactBlockText(block),
                        direction = block.direction,
                        stepNumber = idx + 1,
                    )
                )
            }
        } else {
            context.question.steps.forEachIndexed { idx, raw ->
                if (raw.isNotBlank()) {
                    elements.add(
                        PresentationElement(
                            elementId = "q${context.questionIndex}_step_$idx",
                            kind = PresentationElementKind.STEP_TEXT,
                            sourceStepIndex = idx,
                            label = "Step ${idx + 1}",
                            exactText = raw,
                            stepNumber = idx + 1,
                        )
                    )
                }
            }
        }
        if (context.question.finalAnswer.isNotBlank()) {
            elements.add(
                PresentationElement(
                    elementId = "q${context.questionIndex}_final_answer",
                    kind = PresentationElementKind.FINAL_ANSWER,
                    label = "Final Answer",
                    exactText = context.question.finalAnswer,
                    verificationStatus = verificationSummary?.overallStatus,
                )
            )
        }

        val reason = integrity.issues.joinToString("; ") { "${it.code}: ${it.message}" }
            .ifBlank { "Presentation integrity validation failed; reverted safely to Classic view." }

        return PresentationPlan(
            planId = "pres_q${context.questionIndex}_classic_fallback",
            profileId = "profile_classic_fallback",
            primaryDomain = primaryDomain,
            style = PresentationStyle.CLASSIC_FALLBACK,
            sections = listOf(
                PresentationSection(
                    sectionId = "sec_classic_fallback",
                    role = PresentationSectionRole.ADDITIONAL_CONTENT,
                    title = "Classic Solution View",
                    arabicTitle = "العرض الكلاسيكي للحل",
                    order = 0,
                    domainTag = primaryDomain,
                    elements = elements,
                    notes = listOf(reason),
                )
            ),
            blockIdMap = blockMap,
            verificationSummary = verificationSummary,
            correctionHistory = context.correctionHistory,
            integrityReport = integrity,
            usedFallbackToClassic = true,
            fallbackReason = reason,
            warnings = listOf(reason),
            sourceQuestion = context.question,
            sourceParsedSolution = context.parsedSolution,
        )
    }

    private fun attachStageDependencies(sections: MutableList<PresentationSection>): MutableList<PresentationSection> {
        val idSet = sections.associateBy { it.role }
        val givenId = idSet[PresentationSectionRole.GIVEN_DATA]?.sectionId
            ?: idSet[PresentationSectionRole.DECISION_VARIABLES]?.sectionId
        val formulaId = idSet[PresentationSectionRole.FORMULAS_AND_EQUATIONS]?.sectionId
            ?: idSet[PresentationSectionRole.CONSTRAINTS]?.sectionId
        val stepId = idSet[PresentationSectionRole.STEP_BY_STEP_DERIVATION]?.sectionId
            ?: idSet[PresentationSectionRole.INTERMEDIATE_CALCULATIONS]?.sectionId
            ?: idSet[PresentationSectionRole.COMPLETE_CODE]?.sectionId

        return sections.map { sec ->
            val deps = buildList {
                addAll(sec.dependsOnSectionIds)
                when (sec.role) {
                    PresentationSectionRole.UNIT_NORMALIZATION,
                    PresentationSectionRole.FORMULAS_AND_EQUATIONS,
                    PresentationSectionRole.CONSTRAINTS,
                    -> if (givenId != null && givenId != sec.sectionId) add(givenId)

                    PresentationSectionRole.STEP_BY_STEP_DERIVATION,
                    PresentationSectionRole.INTERMEDIATE_CALCULATIONS,
                    -> {
                        if (formulaId != null && formulaId != sec.sectionId) add(formulaId)
                        else if (givenId != null && givenId != sec.sectionId) add(givenId)
                    }

                    PresentationSectionRole.FINAL_RESULT -> {
                        if (stepId != null && stepId != sec.sectionId) add(stepId)
                        else if (formulaId != null && formulaId != sec.sectionId) add(formulaId)
                    }

                    else -> Unit
                }
            }.distinct()
            if (deps == sec.dependsOnSectionIds) sec else sec.copy(dependsOnSectionIds = deps)
        }.toMutableList()
    }

    private fun formatRoleTitle(role: PresentationSectionRole): String =
        role.key.split("_").joinToString(" ") { part ->
            part.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        }
}
