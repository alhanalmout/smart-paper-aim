package com.example.domains

import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.CapabilityIds
import com.example.orchestrator.ProblemUnderstanding
import com.example.tools.ToolAvailability
import com.example.tools.ToolIds
import java.util.Locale

class ChemistryBiologyIntelligenceEngine : DomainIntelligenceEngine {

    override val engineId = DomainEngineIds.CHEMISTRY_BIOLOGY
    override val displayName = "Chemistry & Biology Intelligence Engine"
    override val supportedDomains = setOf(AcademicDomain.CHEMISTRY, AcademicDomain.BIOLOGY)

    override fun evaluateRelevance(understanding: ProblemUnderstanding): DomainEngineEvaluation? {
        if (!understanding.isInformationSufficient) return null
        val lower = understanding.originalStatement.lowercase(Locale.ROOT)
        val chemTopics = detectChemistryTopics(lower)
        val bioTopics = detectBiologyTopics(lower)
        val matches = understanding.primaryDomain in supportedDomains ||
            understanding.secondaryDomains.any { it in supportedDomains } ||
            chemTopics.isNotEmpty() || bioTopics.isNotEmpty()
        if (!matches) return null

        val domain = when {
            chemTopics.size > bioTopics.size -> AcademicDomain.CHEMISTRY
            bioTopics.isNotEmpty() -> AcademicDomain.BIOLOGY
            understanding.primaryDomain in supportedDomains -> understanding.primaryDomain
            else -> AcademicDomain.CHEMISTRY
        }
        val score = (if (understanding.primaryDomain in supportedDomains) 0.78 else 0.42) +
            ((chemTopics.size + bioTopics.size) * 0.10).coerceAtMost(0.22)
        return DomainEngineEvaluation(
            engineId = engineId,
            domain = domain,
            relevanceScore = score.coerceIn(0.0, 1.0),
            confidence = if (score >= 0.75) DomainConfidenceLevel.HIGH else DomainConfidenceLevel.MEDIUM,
            reason = "Detected ${(chemTopics + bioTopics).ifEmpty { listOf("chem_bio") }.joinToString(", ")}.",
            isPrimaryCandidate = understanding.primaryDomain in supportedDomains,
        )
    }

    override fun analyze(understanding: ProblemUnderstanding): DomainAnalysisResult {
        val lower = understanding.originalStatement.lowercase(Locale.ROOT)
        val chemTopics = detectChemistryTopics(lower)
        val bioTopics = detectBiologyTopics(lower)
        val allTopics = (chemTopics + bioTopics).distinct().ifEmpty { listOf("general_science") }
        val isChem = chemTopics.isNotEmpty() && chemTopics.size >= bioTopics.size
        val primaryDomain = if (isChem) AcademicDomain.CHEMISTRY else AcademicDomain.BIOLOGY

        val missing = buildList {
            if ("stoichiometry" in chemTopics && !Regex("\\b(?:balanced|->|→|yield|moles?|g\\b)\\b").containsMatchIn(lower)) {
                add("Balanced chemical equation or explicit mass/mole quantities missing for stoichiometry.")
            }
            if ("molarity" in chemTopics && !Regex("\\b(?:l\\b|ml\\b|liter|volume|moles?)\\b").containsMatchIn(lower)) {
                add("Solution volume (L or mL) or solute moles not provided for molarity calculation.")
            }
            if ("genetics" in bioTopics && !Regex("\\b(?:cross|heterozygous|homozygous|dominant|recessive|allele|genotype)\\b").containsMatchIn(lower)) {
                add("Parental genotypes or dominance pattern not specified for genetics problem.")
            }
            if ("equilibrium" in chemTopics && !Regex("\\b(?:temperature|k\\b|kc|kp|°c)\\b").containsMatchIn(lower)) {
                add("Reaction temperature or equilibrium constant (Kc/Kp) missing.")
            }
        }

        val unitChecks = buildList {
            val volUnits = Regex("\\b\\d+(?:\\.\\d+)?\\s*(ml|l|cm\\^3|dm\\^3)\\b", RegexOption.IGNORE_CASE)
                .findAll(understanding.originalStatement).map { it.groupValues[1].lowercase(Locale.ROOT) }.distinct().toList()
            if (volUnits.size > 1) {
                add(DomainUnitCheck("volume", volUnits, true, "Mixed volume units (${volUnits.joinToString(", ")}); convert to liters (L) for molarity."))
            }
            val massUnits = Regex("\\b\\d+(?:\\.\\d+)?\\s*(mg|g|kg)\\b", RegexOption.IGNORE_CASE)
                .findAll(understanding.originalStatement).map { it.groupValues[1].lowercase(Locale.ROOT) }.distinct().toList()
            if (massUnits.size > 1) {
                add(DomainUnitCheck("mass", massUnits, true, "Mixed mass units (${massUnits.joinToString(", ")}); normalize to grams (g) for molar mass."))
            }
        }

        val laws = buildList {
            if ("stoichiometry" in chemTopics) add("Law of Conservation of Mass; n = mass / molar_mass; mole-ratio conversion")
            if ("molarity" in chemTopics) add("M = n / V(L); Dilution: M1*V1 = M2*V2")
            if ("acids_bases" in chemTopics) add("pH = -log10([H+]); pOH = -log10([OH-]); pH + pOH = 14 (at 25 °C)")
            if ("equilibrium" in chemTopics) add("K_eq = [Products]^coeff / [Reactants]^coeff; Le Chatelier's Principle")
            if ("thermochemistry" in chemTopics) add("q = m * c * delta_T; delta_G = delta_H - T * delta_S")
            if ("genetics" in bioTopics) add("Mendelian segregation & Punnett-square genotype/phenotype ratios")
            if ("molecular_biology" in bioTopics) add("Central dogma: DNA -> RNA (transcription) -> Protein (translation); complementary base pairing")
            if (isEmpty()) add("Evidence-based scientific principles without inventing experimental conditions")
        }

        val isQuantitative = isChem && chemTopics.any {
            it in setOf("stoichiometry", "molarity", "acids_bases", "equilibrium", "thermochemistry")
        }

        val methodologies = buildList {
            if (isQuantitative) {
                add(
                    CandidateMethodology(
                        methodId = "chem_quantitative_conservation",
                        name = "Balanced Equation + Unit-Normalized Quantitative Chemistry",
                        description = "Balances atoms/charge first, converts mass/volume into moles and liters, applies stoichiometry or pH/thermochemical laws.",
                        applicableConditions = listOf("Quantitative chemistry problem with explicit amounts/units"),
                        requiredInputs = listOf("Reaction/species", "Quantities with units", "Temperature/state conditions when relevant"),
                        expectedOutputs = listOf("Computed moles, concentration, pH, or enthalpy with units"),
                        preconditions = listOf("Never invent missing experimental measurements"),
                        limitations = listOf("Requires standard molar masses or given constants"),
                        requiredCapabilitiesOrTools = listOf(ToolIds.NUMERICAL_COMPUTATION),
                        verificationStrategy = "Verify atom balance, charge conservation, and plausible numeric bounds (e.g., pH ~ 0–14 for dilute aqueous solutions).",
                        suitabilityScore = 0.89,
                        selected = true,
                        decisionReason = "Ensures mass/mole/volume dimensional rigor.",
                    )
                )
            }
            if ("genetics" in bioTopics) {
                add(
                    CandidateMethodology(
                        methodId = "bio_punnett_probability",
                        name = "Mendelian Segregation & Genotype Ratio Grid",
                        description = "Constructs gametes and evaluates Punnett-square ratios for offspring genotype and phenotype probabilities.",
                        applicableConditions = listOf("Parental genotypes and inheritance model provided"),
                        requiredInputs = listOf("Parental alleles", "Dominance/linkage rule"),
                        expectedOutputs = listOf("Genotype and phenotype ratios summing to 1"),
                        preconditions = listOf("Independent assortment assumed only when stated"),
                        limitations = listOf("Does not fabricate missing allele patterns"),
                        requiredCapabilitiesOrTools = listOf(CapabilityIds.DIRECT_REASONING),
                        verificationStrategy = "Confirm genotype probabilities sum strictly to 1.",
                        suitabilityScore = 0.90,
                        selected = true,
                        decisionReason = "Structured Mendelian reasoning avoids guessed ratios.",
                    )
                )
            }
            if (!isQuantitative && "genetics" !in bioTopics) {
                add(
                    CandidateMethodology(
                        methodId = "sci_structured_conceptual",
                        name = "Structured Scientific Conceptual Analysis",
                        description = "Organizes definitions, biological/chemical mechanisms, and causal chains strictly grounded in established science.",
                        applicableConditions = listOf("Conceptual chemistry or biology question"),
                        requiredInputs = listOf("Target concept/process"),
                        expectedOutputs = listOf("Accurate structured explanation"),
                        preconditions = listOf("Do not invent experimental data"),
                        limitations = listOf("No external lab database connected"),
                        requiredCapabilitiesOrTools = listOf(CapabilityIds.DIRECT_REASONING),
                        verificationStrategy = "Check factual consistency and avoid unstated experimental assumptions.",
                        suitabilityScore = 0.86,
                        selected = true,
                        decisionReason = "Appropriate for conceptual science questions.",
                    )
                )
            }
        }

        return DomainAnalysisResult(
            engineId = engineId,
            domain = primaryDomain,
            subdisciplines = allTopics,
            confidence = if (missing.isEmpty()) DomainConfidenceLevel.HIGH else DomainConfidenceLevel.MEDIUM,
            confidenceScore = if (missing.isEmpty()) 0.85 else 0.65,
            taskIntent = understanding.taskIntent,
            relevantConcepts = allTopics.map { it.replace('_', ' ') },
            requiredFacts = listOf("Explicit units/conditions", "Reaction or biological system context"),
            knownQuantities = understanding.knownData.map { DomainQuantity(it.name, it.value, it.unit, false, it.source) },
            unknownQuantities = understanding.unknowns.map { DomainQuantity(it, isUnknown = true) },
            unitChecks = unitChecks,
            constraints = understanding.constraints,
            assumptions = listOf(
                DomainAssumption(
                    id = "chem_bio_no_invented_data",
                    statement = "Never fabricate experimental measurements, lab yields, or unstated reaction conditions.",
                    sourceEngineId = engineId,
                    category = "scientific_integrity",
                )
            ),
            applicableLawsOrFormulas = laws,
            candidateMethodologies = methodologies,
            stepBlueprints = listOf(
                DomainStepBlueprint(1, "Identify Chemical/Biological System", "Extract species, quantities, units, and stated conditions.", expectedOutput = "system_spec"),
                DomainStepBlueprint(2, "Apply Conservation / Scientific Principle", "Evaluate stoichiometry, equilibrium, genetics, or biological pathway.", dependsOnOrders = listOf(1), expectedOutput = "derived_scientific_result"),
                DomainStepBlueprint(3, "Check Consistency & Bounds", "Verify balance/units/probabilities without inventing missing experimental data.", dependsOnOrders = listOf(2), expectedOutput = "verified_science_answer"),
            ),
            missingInformation = missing,
            ambiguities = if (unitChecks.any { it.hasInconsistency }) listOf("Mixed mass/volume units require normalization.") else emptyList(),
            edgeCases = listOf("Limiting reagent vs excess reagent", "mL vs L conversion", "Dominant vs codominant inheritance"),
            recommendedTools = if (isQuantitative) {
                listOf(
                    RecommendedToolRef(
                        toolId = ToolIds.NUMERICAL_COMPUTATION,
                        operationHint = "evaluate_expression",
                        required = true,
                        expectedAvailability = ToolAvailability.AVAILABLE,
                        rationale = "Execute exact stoichiometric, molarity, pH, or thermochemical arithmetic.",
                    )
                )
            } else {
                emptyList()
            },
            verificationRequirements = listOf(
                DomainVerificationRequirement(
                    checkId = "sci_chk_integrity",
                    title = if (isChem) "Conservation / Unit & Stoichiometry Check" else "Biological Consistency & No-Fabrication Check",
                    requiredCapabilityOrValidator = if (isQuantitative) ToolIds.NUMERICAL_COMPUTATION else CapabilityIds.DIRECT_REASONING,
                    mandatory = true,
                    rationale = "Prevent missing-condition fabrication and mL/L or mass/mole scaling errors.",
                    avoidsFalseClaim = "Refuses to invent unstated experimental values or reaction conditions.",
                )
            ),
            unsupportedOrUncertainConditions = if (missing.isNotEmpty()) {
                listOf("Missing experimental conditions or parameters limit exact quantitative conclusions.")
            } else {
                emptyList()
            },
        )
    }

    private fun detectChemistryTopics(lower: String): List<String> = buildList {
        if (Regex("\\b(?:stoichiometr\\w*|molar\\s+mass|molecular\\s+weight|formula\\s+mass|g/mol|limiting\\s+reagent|balanced\\s+equation|chemical\\s+equation|mole\\s+ratio|yield)\\b").containsMatchIn(lower)) add("stoichiometry")
        if (Regex("\\b(?:molarity|molality|concentration|dilution|m1v1|moles?)\\b").containsMatchIn(lower)) add("molarity")
        if (Regex("\\b(?:atomic|molecule|molecular|electron\\s+configuration|periodic|bonding|isotope)\\b").containsMatchIn(lower)) add("atomic_molecular")
        if (Regex("\\b(?:acid|base|ph|poh|titration|buffer|ka|kb)\\b").containsMatchIn(lower)) add("acids_bases")
        if (Regex("\\b(?:equilibrium|kc|kp|le\\s+chatelier)\\b").containsMatchIn(lower)) add("equilibrium")
        if (Regex("\\b(?:enthalpy|entropy|gibbs|thermochem\\w*|calorimetr\\w*|specific\\s+heat|endothermic|exothermic)\\b").containsMatchIn(lower)) add("thermochemistry")
    }

    private fun detectBiologyTopics(lower: String): List<String> = buildList {
        if (Regex("\\b(?:cell\\s+biology|mitosis|meiosis|organelle|mitochondria|photosynthesis|cellular\\s+respiration)\\b").containsMatchIn(lower)) add("cell_biology")
        if (Regex("\\b(?:genetics|punnett|allele|genotype|phenotype|dominant|recessive|mendel|heredity)\\b").containsMatchIn(lower)) add("genetics")
        if (Regex("\\b(?:dna|rna|transcription|translation|codon|enzyme|mrna|protein\\s+synthesis)\\b").containsMatchIn(lower)) add("molecular_biology")
        if (Regex("\\b(?:physiology|homeostasis|neuron|circulatory|respiratory|endocrine|immune)\\b").containsMatchIn(lower)) add("physiology")
        if (Regex("\\b(?:taxonomy|classification|ecosystem|kingdom|species|biological\\s+system)\\b").containsMatchIn(lower)) add("classification_systems")
    }
}
