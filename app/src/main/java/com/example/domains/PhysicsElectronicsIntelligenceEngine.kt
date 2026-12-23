package com.example.domains

import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.CapabilityIds
import com.example.orchestrator.ProblemUnderstanding
import com.example.tools.NumericalComputationTool
import com.example.tools.ToolAvailability
import com.example.tools.ToolIds
import java.util.Locale

class PhysicsElectronicsIntelligenceEngine : DomainIntelligenceEngine {

    override val engineId = DomainEngineIds.PHYSICS_ELECTRONICS
    override val displayName = "Physics & Electronics Intelligence Engine"
    override val supportedDomains = setOf(AcademicDomain.PHYSICS, AcademicDomain.ELECTRONICS)

    override fun evaluateRelevance(understanding: ProblemUnderstanding): DomainEngineEvaluation? {
        if (!understanding.isInformationSufficient) return null
        val lower = understanding.originalStatement.lowercase(Locale.ROOT)
        val physicsTopics = detectPhysicsSubdisciplines(lower)
        val elecTopics = detectElectronicsSubdisciplines(lower)
        val matchedDomain = when {
            understanding.primaryDomain == AcademicDomain.ELECTRONICS || elecTopics.size > physicsTopics.size ->
                AcademicDomain.ELECTRONICS
            understanding.primaryDomain == AcademicDomain.PHYSICS || physicsTopics.isNotEmpty() ->
                AcademicDomain.PHYSICS
            AcademicDomain.ELECTRONICS in understanding.secondaryDomains -> AcademicDomain.ELECTRONICS
            AcademicDomain.PHYSICS in understanding.secondaryDomains -> AcademicDomain.PHYSICS
            else -> null
        } ?: return null

        val score = (if (understanding.primaryDomain in supportedDomains) 0.72 else 0.46) +
            ((physicsTopics.size + elecTopics.size) * 0.10).coerceAtMost(0.28)
        val clamped = score.coerceIn(0.0, 1.0)
        return DomainEngineEvaluation(
            engineId = engineId,
            domain = matchedDomain,
            relevanceScore = clamped,
            confidence = if (clamped >= 0.75) DomainConfidenceLevel.HIGH else DomainConfidenceLevel.MEDIUM,
            reason = "Detected ${(physicsTopics + elecTopics).ifEmpty { listOf("general_physics_electronics") }.joinToString(", ")}.",
            isPrimaryCandidate = understanding.primaryDomain in supportedDomains,
        )
    }

    override fun analyze(understanding: ProblemUnderstanding): DomainAnalysisResult {
        val text = understanding.originalStatement
        val lower = text.lowercase(Locale.ROOT)
        val physTopics = detectPhysicsSubdisciplines(lower)
        val elecTopics = detectElectronicsSubdisciplines(lower)
        val subdisciplines = (physTopics + elecTopics).distinct().ifEmpty { listOf("general_physics") }
        val isElectronics = elecTopics.isNotEmpty() &&
            (understanding.primaryDomain == AcademicDomain.ELECTRONICS || elecTopics.size >= physTopics.size)
        val primaryDomain = if (isElectronics) AcademicDomain.ELECTRONICS else AcademicDomain.PHYSICS

        val unitChecks = detectUnitChecks(text)
        val missing = buildList {
            if ("circuit_analysis" in elecTopics &&
                !Regex("\\b(?:series|parallel|loop|node|bridge|connected|mesh)\\b").containsMatchIn(lower)
            ) {
                add("Circuit topology (series/parallel/node connections) is not explicitly specified; do not assume connections.")
            }
            if ("rc_rl_transient" in elecTopics && !Regex("\\b(?:initial|t\\s*=\\s*0|steady\\s+state)\\b").containsMatchIn(lower)) {
                add("Initial condition (e.g., V_C(0) or I_L(0)) missing for RC/RL transient analysis.")
            }
            if ("kinematics" in physTopics && understanding.knownData.size < 2) {
                add("Kinematics problems typically require at least 3 known parameters among {s, u, v, a, t}.")
            }
            if ("semiconductor_devices" in elecTopics && !Regex("\\b(?:ideal|silicon|germanium|0\\.7|0\\.3|breakdown|v_z)\\b").containsMatchIn(lower)) {
                add("Diode/Zener/transistor model assumption (e.g., ideal vs 0.7V Si drop or V_Z breakdown) not stated.")
            }
        }

        val laws = buildList {
            if ("kinematics" in physTopics) add("v = u + at; s = ut + 0.5at^2; v^2 = u^2 + 2as")
            if ("mechanics_forces" in physTopics) add("Newton's Second Law: F_net = m * a")
            if ("work_energy_power" in physTopics) add("KE = 0.5mv^2; PE = mgh; W = F·d; P = W/t")
            if ("momentum" in physTopics) add("p = m*v; Conservation of Momentum: sum(p_initial) = sum(p_final)")
            if ("circuit_analysis" in elecTopics) add("Ohm's Law (V = IR); KVL (sum V = 0); KCL (sum I_in = sum I_out); P = VI")
            if ("rc_rl_transient" in elecTopics) add("tau_RC = R*C; tau_RL = L/R; x(t) = x_inf + (x_0 - x_inf)*e^(-t/tau)")
            if ("semiconductor_devices" in elecTopics) add("Diode piecewise model (forward/reverse bias); Zener voltage regulation; BJT/MOSFET operating region checks")
            if ("digital_electronic_circuit" in elecTopics) add("Logic voltage thresholds and switching conservation")
            if (isEmpty()) add("Fundamental physical conservation and dimensional homogeneity laws")
        }

        val concepts = buildList {
            if (physTopics.isNotEmpty()) add("SI dimensional consistency and sign/coordinate reference frame")
            if (elecTopics.isNotEmpty()) add("Passive sign convention, reference ground node, and branch current directions")
            if ("semiconductor_devices" in elecTopics) add("Verify active/cutoff/saturation or breakdown region assumptions before accepting numeric answers")
        }

        val methodologies = buildList {
            if (isElectronics) {
                add(
                    CandidateMethodology(
                        methodId = "elec_nodal_kvl_kcl",
                        name = "Circuit Law Formulation (Ohm / KVL / KCL / Equivalent R)",
                        description = "Assigns reference node/polarity, reduces series-parallel elements or sets up linear node/mesh equations.",
                        applicableConditions = listOf("Linear resistive/AC/transient circuit with known connections"),
                        requiredInputs = listOf("Circuit topology", "Component values and units", "Source values"),
                        expectedOutputs = listOf("Branch currents, node voltages, power dissipation"),
                        preconditions = listOf("All component connections explicitly given"),
                        limitations = listOf("Assumes lumped-element circuit model"),
                        requiredCapabilitiesOrTools = listOf(CapabilityIds.ELECTRONICS_ANALYSIS, ToolIds.NUMERICAL_COMPUTATION),
                        verificationStrategy = "Verify power balance (P_supplied = P_absorbed) and KCL/KVL sums equal 0.",
                        suitabilityScore = 0.90,
                        selected = true,
                        decisionReason = "Standard physics-grounded circuit solving method.",
                    )
                )
            }
            if (physTopics.isNotEmpty()) {
                add(
                    CandidateMethodology(
                        methodId = "phys_freebody_governing_eq",
                        name = "SI Normalization + Governing Physical Equation Solving",
                        description = "Converts all units to coherent SI, establishes sign convention, writes governing laws, and solves algebraically.",
                        applicableConditions = listOf("Mechanics, kinematics, energy, momentum, or general physics"),
                        requiredInputs = listOf("Physical quantities with units", "Target unknown"),
                        expectedOutputs = listOf("Numeric answer with verified SI units"),
                        preconditions = listOf("Coherent reference frame and units"),
                        limitations = listOf("Requires stating idealizations (e.g., negligible air drag)"),
                        requiredCapabilitiesOrTools = listOf(CapabilityIds.PHYSICS_ANALYSIS, ToolIds.NUMERICAL_COMPUTATION),
                        verificationStrategy = "Dimensional analysis of both sides and physical reasonableness check.",
                        suitabilityScore = 0.92,
                        selected = !isElectronics || physTopics.isNotEmpty(),
                        decisionReason = "Prevents unit-scaling errors and tracks sign conventions explicitly.",
                    )
                )
            }
            if ("rc_rl_transient" in elecTopics) {
                add(
                    CandidateMethodology(
                        methodId = "elec_first_order_transient",
                        name = "First-Order RC/RL Time-Constant Method",
                        description = "Determines initial state x(0+), steady-state x(inf), and time constant tau to form response.",
                        applicableConditions = listOf("First-order RC or RL switching circuit"),
                        requiredInputs = listOf("R, C or L values", "Initial state", "Final source state"),
                        expectedOutputs = listOf("Time-domain expression v(t) or i(t)"),
                        preconditions = listOf("Linear time-invariant components"),
                        limitations = listOf("Symbolic differential solving tool is PLANNED; use standard analytical form"),
                        requiredCapabilitiesOrTools = listOf(CapabilityIds.ELECTRONICS_ANALYSIS, ToolIds.NUMERICAL_COMPUTATION),
                        verificationStrategy = "Check boundary limits at t = 0+ and t -> infinity.",
                        suitabilityScore = 0.87,
                        selected = true,
                        decisionReason = "Avoids ad-hoc transient guesses.",
                    )
                )
            }
        }

        val verifications = buildList {
            add(
                DomainVerificationRequirement(
                    checkId = "phys_chk_units",
                    title = "SI Unit & Dimensional Consistency Check",
                    requiredCapabilityOrValidator = if (isElectronics) CapabilityIds.ELECTRONICS_ANALYSIS else CapabilityIds.PHYSICS_ANALYSIS,
                    mandatory = true,
                    rationale = "Ensure mixed prefixes (mA/A, kOhm/Ohm, km/h vs m/s, cm/m, ms/s) are normalized before arithmetic.",
                    avoidsFalseClaim = "Prevents order-of-magnitude physical calculation errors.",
                )
            )
            add(
                DomainVerificationRequirement(
                    checkId = "phys_chk_numeric",
                    title = "Conservation / Balance Numerical Verification",
                    requiredCapabilityOrValidator = ToolIds.NUMERICAL_COMPUTATION,
                    mandatory = true,
                    rationale = "Check energy/momentum conservation or KCL/KVL/power balance.",
                    avoidsFalseClaim = "Flags physically impossible or sign-inverted results.",
                )
            )
        }

        val assumptions = buildList {
            if (isElectronics) {
                add(DomainAssumption("elec_passive_sign", "Use passive sign convention (I enters positive terminal of passive elements).", engineId, "sign_convention", true))
            } else {
                add(DomainAssumption("phys_si_units", "Normalize all derived calculations into SI base units before final substitution.", engineId, "unit_system", true))
            }
        }

        return DomainAnalysisResult(
            engineId = engineId,
            domain = primaryDomain,
            subdisciplines = subdisciplines,
            confidence = if (missing.isEmpty()) DomainConfidenceLevel.HIGH else DomainConfidenceLevel.MEDIUM,
            confidenceScore = if (missing.isEmpty()) 0.86 else 0.68,
            taskIntent = understanding.taskIntent,
            relevantConcepts = concepts,
            requiredFacts = listOf("Measured/given quantities with units", "Reference direction / sign convention"),
            knownQuantities = understanding.knownData.map { DomainQuantity(it.name, it.value, it.unit, false, it.source) },
            unknownQuantities = understanding.unknowns.map { DomainQuantity(it, isUnknown = true) },
            unitChecks = unitChecks,
            constraints = understanding.constraints,
            assumptions = assumptions,
            applicableLawsOrFormulas = laws,
            candidateMethodologies = methodologies,
            stepBlueprints = listOf(
                DomainStepBlueprint(1, "Normalize Units & Conventions", "Convert prefixes to coherent SI and fix sign/reference directions.", expectedOutput = "normalized_parameters"),
                DomainStepBlueprint(2, "Select Governing Laws", "Apply ${laws.firstOrNull() ?: "conservation laws"} to known/unknown variables.", dependsOnOrders = listOf(1), expectedOutput = "equation_system"),
                DomainStepBlueprint(3, "Solve & Check Physical Consistency", "Compute unknowns and verify dimensional/conservation balance.", dependsOnOrders = listOf(2), expectedOutput = "verified_physical_answer"),
            ),
            missingInformation = missing,
            ambiguities = if (unitChecks.any { it.hasInconsistency }) listOf("Mixed unit prefixes detected; explicit conversion required.") else emptyList(),
            edgeCases = listOf("Division by zero resistance (short circuit)", "Reverse-biased diode blocking current", "Negative mass or impossible efficiency > 100%"),
            recommendedTools = listOf(
                RecommendedToolRef(
                    toolId = ToolIds.NUMERICAL_COMPUTATION,
                    operationHint = if ("circuit_analysis" in elecTopics && "kvl" in lower) {
                        NumericalComputationTool.OP_SOLVE_LINEAR_SYSTEM
                    } else {
                        NumericalComputationTool.OP_EVALUATE_EXPRESSION
                    },
                    required = true,
                    expectedAvailability = ToolAvailability.AVAILABLE,
                    rationale = "Perform verified numeric substitution or mesh/nodal linear system solving.",
                )
            ),
            verificationRequirements = verifications,
            unsupportedOrUncertainConditions = if (unitChecks.any { it.hasInconsistency }) {
                listOf("Mixed unit prefixes must be converted explicitly prior to final evaluation.")
            } else {
                emptyList()
            },
            domainSpecificMetadata = mapOf(
                "unitInconsistencyDetected" to unitChecks.any { it.hasInconsistency }.toString(),
                "isElectronicsPrimary" to isElectronics.toString(),
            ),
        )
    }

    private fun detectPhysicsSubdisciplines(lower: String): List<String> = buildList {
        if (Regex("\\b(?:velocity|acceleration|displacement|projectile|free\\s+fall|kinematics|initial\\s+speed)\\b").containsMatchIn(lower)) add("kinematics")
        if (Regex("\\b(?:force|newton|mass|friction|tension|normal\\s+force|torque|gravity)\\b").containsMatchIn(lower)) add("mechanics_forces")
        if (Regex("\\b(?:kinetic\\s+energy|potential\\s+energy|work\\s+done|conservation\\s+of\\s+energy|power|joule|watt)\\b").containsMatchIn(lower)) add("work_energy_power")
        if (Regex("\\b(?:momentum|impulse|collision|elastic|inelastic)\\b").containsMatchIn(lower)) add("momentum")
    }

    private fun detectElectronicsSubdisciplines(lower: String): List<String> = buildList {
        if (Regex("\\b(?:ohm|kirchhoff|kvl|kcl|resistor|voltage|current|series|parallel|thevenin|norton|circuit|mesh|nodal)\\b").containsMatchIn(lower)) add("circuit_analysis")
        if (Regex("\\b(?:rc\\s+circuit|rl\\s+circuit|rlc|capacitor|inductor|time\\s+constant|transient|impedance|reactance)\\b").containsMatchIn(lower)) add("rc_rl_transient")
        if (Regex("\\b(?:diode|zener|bjt|mosfet|transistor|semiconductor|rectifier|op-amp|op\\s+amp)\\b").containsMatchIn(lower)) add("semiconductor_devices")
        if (Regex("\\b(?:cmos|ttl|switching\\s+threshold|inverter\\s+gate)\\b").containsMatchIn(lower)) add("digital_electronic_circuit")
    }

    private fun detectUnitChecks(text: String): List<DomainUnitCheck> {
        val lower = text.lowercase(Locale.ROOT)
        val checks = mutableListOf<DomainUnitCheck>()

        fun checkFamily(category: String, regex: Regex, canonical: String) {
            val found = regex.findAll(lower).map { it.groupValues[1] }.distinct().toList()
            if (found.isNotEmpty()) {
                val inconsistent = found.size > 1
                checks.add(
                    DomainUnitCheck(
                        category = category,
                        detectedUnits = found,
                        hasInconsistency = inconsistent,
                        note = if (inconsistent) {
                            "Mixed $category units (${found.joinToString(", ")}) detected; convert to $canonical before computing."
                        } else {
                            "Detected $category unit '${found.first()}' (target SI: $canonical)."
                        },
                    )
                )
            }
        }

        checkFamily("current", Regex("\\b\\d+(?:\\.\\d+)?\\s*(ma|µa|ua|a)\\b"), "A")
        checkFamily("voltage", Regex("\\b\\d+(?:\\.\\d+)?\\s*(mv|kv|v)\\b"), "V")
        checkFamily("resistance", Regex("\\b\\d+(?:\\.\\d+)?\\s*(kohm|mohm|ohms|ohm|kω|ω)\\b"), "ohm")
        checkFamily("time", Regex("\\b\\d+(?:\\.\\d+)?\\s*(ms|µs|us|min|hours|s)\\b"), "s")
        checkFamily("length", Regex("\\b\\d+(?:\\.\\d+)?\\s*(cm|mm|km|m)\\b"), "m")
        checkFamily("velocity", Regex("\\b\\d+(?:\\.\\d+)?\\s*(km/h|m/s)\\b"), "m/s")
        checkFamily("mass", Regex("\\b\\d+(?:\\.\\d+)?\\s*(kg|g|mg)\\b"), "kg")
        return checks
    }
}
