package com.example

import com.example.domains.AggregatedDomainIntelligence
import com.example.domains.ChemistryBiologyIntelligenceEngine
import com.example.domains.ComputerNetworksIntelligenceEngine
import com.example.domains.DefaultDomainEngineRegistryFactory
import com.example.domains.DigitalLogicDiscreteMathIntelligenceEngine
import com.example.domains.DomainAnalysisResult
import com.example.domains.DomainConfidenceLevel
import com.example.domains.DomainEngineIds
import com.example.domains.DomainEngineRegistry
import com.example.domains.DomainIntelligenceCoordinator
import com.example.domains.DomainIntelligenceEngine
import com.example.domains.DomainEngineEvaluation
import com.example.domains.MathematicsIntelligenceEngine
import com.example.domains.OperationsResearchIntelligenceEngine
import com.example.domains.PhysicsElectronicsIntelligenceEngine
import com.example.domains.ProgrammingAndDsaIntelligenceEngine
import com.example.domains.StatisticsProbabilityIntelligenceEngine
import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.AutonomousDecisionEngine
import com.example.orchestrator.CapabilityIds
import com.example.orchestrator.ProblemAnalysisEngine
import com.example.orchestrator.ProblemInput
import com.example.orchestrator.ProblemUnderstanding
import com.example.orchestrator.ProblemUnderstandingEngine
import com.example.orchestrator.TaskIntent
import com.example.orchestrator.VerificationPlanner
import com.example.tools.NumericalComputationTool
import com.example.tools.ToolAvailability
import com.example.tools.ToolIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DomainIntelligenceEnginesTest {

    private val understandingEngine = ProblemUnderstandingEngine()
    private val coordinator = DefaultDomainEngineRegistryFactory.createCoordinator()
    private val orchestrator = AutonomousDecisionEngine()

    private fun understand(text: String, subjectHint: String = ""): ProblemUnderstanding =
        understandingEngine.understand(
            ProblemInput(
                questionNumber = "T1",
                problemText = text,
                subjectHint = subjectHint,
            )
        )

    // -------------------------------------------------------------------------
    // 1. Mathematics Engine
    // -------------------------------------------------------------------------

    @Test
    fun mathematicsEngine_flagsSymbolicCalculusHonestlyAsPlanned() {
        val u = understand("Differentiate f(x) = 3x^3 + sin(x) symbolically and compute the indefinite integral.")
        val result = MathematicsIntelligenceEngine().analyze(u)

        assertEquals(AcademicDomain.MATHEMATICS, result.domain)
        assertTrue(result.subdisciplines.contains("differentiation"))
        assertTrue(result.subdisciplines.contains("integration"))
        assertEquals("true", result.domainSpecificMetadata["requiresSymbolic"])

        val symbolicTool = result.recommendedTools.firstOrNull { it.toolId == ToolIds.SYMBOLIC_MATHEMATICS }
        assertNotNull(symbolicTool)
        assertEquals(ToolAvailability.PLANNED, symbolicTool!!.expectedAvailability)
        assertTrue(result.unsupportedOrUncertainConditions.any { it.contains("PLANNED", ignoreCase = true) })
        assertTrue(result.verificationRequirements.any { it.checkId == "math_chk_symbolic_boundary" })
    }

    @Test
    fun mathematicsEngine_selectsGaussianEliminationForLinearSystem() {
        val u = understand("Solve the system of equations: 2x + 3y = 13 and x - y = -1.")
        val result = MathematicsIntelligenceEngine().analyze(u)

        val selected = result.candidateMethodologies.firstOrNull { it.selected }
        assertNotNull(selected)
        assertEquals("math_gaussian_elimination", selected!!.methodId)
        val numTool = result.recommendedTools.firstOrNull { it.toolId == ToolIds.NUMERICAL_COMPUTATION }
        assertNotNull(numTool)
        assertEquals(NumericalComputationTool.OP_SOLVE_LINEAR_SYSTEM, numTool!!.operationHint)
        assertEquals(ToolAvailability.AVAILABLE, numTool.expectedAvailability)
    }

    @Test
    fun mathematicsEngine_handlesMatrixAlgebraDeterminantAndInverseGap() {
        val u = understand("Find the inverse of a square matrix using linear algebra.")
        val result = MathematicsIntelligenceEngine().analyze(u)

        assertTrue(result.subdisciplines.contains("linear_algebra"))
        assertTrue(result.candidateMethodologies.any { it.methodId == "math_matrix_algebra" && it.selected })
        assertTrue(result.missingInformation.any { it.contains("Matrix entries", ignoreCase = true) })
    }

    // -------------------------------------------------------------------------
    // 2. Physics & Electronics Engine
    // -------------------------------------------------------------------------

    @Test
    fun physicsEngine_detectsMixedSiUnitPrefixesInMechanics() {
        val u = understand("A 500 g mass moves at 36 km/h and accelerates over 20 cm for 500 ms. Find force and kinetic energy in Joules using 10 m/s.")
        val result = PhysicsElectronicsIntelligenceEngine().analyze(u)

        assertEquals(AcademicDomain.PHYSICS, result.domain)
        assertTrue(result.unitChecks.any { it.category == "velocity" && it.hasInconsistency })
        assertEquals("true", result.domainSpecificMetadata["unitInconsistencyDetected"])
        assertTrue(result.ambiguities.any { it.contains("unit", ignoreCase = true) })
    }

    @Test
    fun electronicsEngine_detectsMissingCircuitTopologyAndMixedUnits() {
        val u = understand("A resistor of 2 kOhm and 500 ohm carry current 150 mA and 0.2 A with 10 V supply. Find power dissipation.")
        val result = PhysicsElectronicsIntelligenceEngine().analyze(u)

        assertEquals(AcademicDomain.ELECTRONICS, result.domain)
        assertTrue(result.unitChecks.any { it.category == "resistance" && it.hasInconsistency })
        assertTrue(result.unitChecks.any { it.category == "current" && it.hasInconsistency })
        assertTrue(result.missingInformation.any { it.contains("topology", ignoreCase = true) })
        assertTrue(result.candidateMethodologies.any { it.methodId == "elec_nodal_kvl_kcl" && it.selected })
    }

    @Test
    fun electronicsEngine_handlesRcTransientMissingInitialCondition() {
        val u = understand("An RC circuit with a 1 kOhm resistor and capacitor is connected to a 5 V step voltage. Find the transient response.")
        val result = PhysicsElectronicsIntelligenceEngine().analyze(u)

        assertTrue(result.subdisciplines.contains("rc_rl_transient"))
        assertTrue(result.candidateMethodologies.any { it.methodId == "elec_first_order_transient" })
        assertTrue(result.missingInformation.any { it.contains("Initial condition", ignoreCase = true) })
    }

    // -------------------------------------------------------------------------
    // 3. Statistics & Probability Engine
    // -------------------------------------------------------------------------

    @Test
    fun statisticsEngine_flagsSampleVsPopulationVarianceAmbiguity() {
        val u = understand("Calculate the mean, variance, and standard deviation of the dataset 4, 8, 12, 16, 20.")
        val result = StatisticsProbabilityIntelligenceEngine().analyze(u)

        assertEquals(AcademicDomain.STATISTICS, result.domain)
        assertEquals("true", result.domainSpecificMetadata["varianceAmbiguous"])
        assertTrue(result.ambiguities.any { it.contains("n-1", ignoreCase = true) })
        val numTool = result.recommendedTools.firstOrNull { it.toolId == ToolIds.NUMERICAL_COMPUTATION }
        assertNotNull(numTool)
        assertEquals(NumericalComputationTool.OP_DESCRIPTIVE_STATS, numTool!!.operationHint)
    }

    @Test
    fun probabilityEngine_handlesConditionalBayesAndMissingHypothesisInputs() {
        val bayes = understand("Using Bayes theorem compute P(A|B) given prior probability and likelihood.")
        val bayesRes = StatisticsProbabilityIntelligenceEngine().analyze(bayes)
        assertEquals(AcademicDomain.PROBABILITY, bayesRes.domain)
        assertTrue(bayesRes.subdisciplines.contains("conditional_probability"))
        assertTrue(bayesRes.candidateMethodologies.any { it.methodId == "prob_bayes_axiom_setup" && it.selected })

        val hyp = understand("Perform a hypothesis test using a normal distribution to evaluate the claim.")
        val hypRes = StatisticsProbabilityIntelligenceEngine().analyze(hyp)
        assertTrue(hypRes.missingInformation.any { it.contains("alpha", ignoreCase = true) })
        assertTrue(hypRes.missingInformation.any { it.contains("Sample size", ignoreCase = true) })
        assertTrue(hypRes.candidateMethodologies.any { it.methodId == "stats_inferential_test" && !it.selected })
    }

    // -------------------------------------------------------------------------
    // 4. Operations Research Engine
    // -------------------------------------------------------------------------

    @Test
    fun operationsResearchEngine_distinguishesLpIlpMilpAndNonlinear() {
        val lp = understand("Maximize Z = 2x1 + 3x2 subject to x1 + x2 <= 10, x1 >= 0, x2 >= 0 using the Simplex method.")
        val lpRes = OperationsResearchIntelligenceEngine().analyze(lp)
        assertEquals("LP", lpRes.domainSpecificMetadata["modelClass"])
        assertTrue(lpRes.candidateMethodologies.any { it.methodId == "or_simplex_method" && it.selected })
        assertTrue(lpRes.verificationRequirements.any { it.requiredCapabilityOrValidator == CapabilityIds.LP_VALIDATION })

        val ilp = understand("Maximize Z = 5x1 + 4x2 subject to 2x1 + x2 <= 8 where x1, x2 must be integer and >= 0.")
        val ilpRes = OperationsResearchIntelligenceEngine().analyze(ilp)
        assertEquals("ILP", ilpRes.domainSpecificMetadata["modelClass"])
        assertTrue(ilpRes.candidateMethodologies.any { it.methodId == "or_branch_and_bound" && it.selected })
        assertTrue(ilpRes.verificationRequirements.any { it.checkId == "or_chk_integrality" })

        val milp = understand("Solve this mixed integer (MILP) optimization: minimize Z = 3x1 + 2x2 subject to x1 + x2 >= 4, x1 binary, x2 >= 0.")
        val milpRes = OperationsResearchIntelligenceEngine().analyze(milp)
        assertEquals("MILP", milpRes.domainSpecificMetadata["modelClass"])

        val nl = understand("Minimize Z = x1^2 + x2^2 subject to x1 + x2 >= 4 (nonlinear optimization).")
        val nlRes = OperationsResearchIntelligenceEngine().analyze(nl)
        assertEquals("NONLINEAR", nlRes.domainSpecificMetadata["modelClass"])
        assertTrue(nlRes.candidateMethodologies.any { it.methodId == "or_nonlinear_kkt" && it.selected })
        assertTrue(nlRes.unsupportedOrUncertainConditions.any { it.contains("LP validator", ignoreCase = true) })
        assertTrue(nlRes.verificationRequirements.none { it.requiredCapabilityOrValidator == CapabilityIds.LP_VALIDATION })
    }

    @Test
    fun operationsResearchEngine_detectsPotentialUnboundednessCue() {
        val u = understand("Maximize Z = 3x1 + 5x2 subject to x1 + x2 >= 4, x1 >= 0, x2 >= 0.")
        val res = OperationsResearchIntelligenceEngine().analyze(u)
        assertEquals("true", res.domainSpecificMetadata["unboundedIndicator"])
        assertTrue(res.unsupportedOrUncertainConditions.any { it.contains("unbounded", ignoreCase = true) })
    }

    // -------------------------------------------------------------------------
    // 5. Programming & DSA Engine
    // -------------------------------------------------------------------------

    @Test
    fun programmingEngine_detectsLanguagesAcrossCppJavaPythonKotlinCsharp() {
        val engine = ProgrammingAndDsaIntelligenceEngine()
        assertEquals("cpp", engine.analyze(understand("Write a C++ class for a linked list node.")).domainSpecificMetadata["detectedLanguage"])
        assertEquals("java", engine.analyze(understand("Implement a Java ArrayList stack with OOP inheritance.")).domainSpecificMetadata["detectedLanguage"])
        assertEquals("python", engine.analyze(understand("Write a Python function def bfs(graph) to traverse a tree.")).domainSpecificMetadata["detectedLanguage"])
        assertEquals("kotlin", engine.analyze(understand("Create a Kotlin data class and fun main() for binary search.")).domainSpecificMetadata["detectedLanguage"])
        assertEquals("csharp", engine.analyze(understand("Write a C# program using Console.WriteLine to sort an array.")).domainSpecificMetadata["detectedLanguage"])
    }

    @Test
    fun programmingEngine_handlesDebugHonestyAndStaticTrace() {
        val engine = ProgrammingAndDsaIntelligenceEngine()

        val debug = understand("Debug and fix this C++ program, then compile and run tests to verify output:\nint main() { return 0; }")
        val debugRes = engine.analyze(debug)
        val execTool = debugRes.recommendedTools.firstOrNull { it.toolId == ToolIds.CODE_EXECUTION }
        assertNotNull(execTool)
        assertEquals(ToolAvailability.NOT_AVAILABLE, execTool!!.expectedAvailability)
        assertTrue(debugRes.unsupportedOrUncertainConditions.any { it.contains("NOT_AVAILABLE") })

        val trace = understand("Trace the Python code output without running it:\n```python\nx = 2\nprint(x * 3)\n```")
        val traceRes = engine.analyze(trace)
        assertTrue(traceRes.candidateMethodologies.any { it.methodId == "prog_static_state_trace" && it.selected })
        assertTrue(traceRes.recommendedTools.none { it.toolId == ToolIds.CODE_EXECUTION })
    }

    // -------------------------------------------------------------------------
    // 6. Digital Logic & Discrete Math Engine
    // -------------------------------------------------------------------------

    @Test
    fun digitalLogicEngine_supportsKmapTruthTableAndBooleanEquivalence() {
        val engine = DigitalLogicDiscreteMathIntelligenceEngine()
        val u = understand("Simplify Boolean algebra function F(A,B,C) using a K-map and truth table.")
        val res = engine.analyze(u)
        assertEquals(AcademicDomain.DIGITAL_LOGIC, res.domain)
        assertTrue(res.candidateMethodologies.any { it.methodId == "logic_kmap_minimization" && it.selected })
        assertTrue(res.candidateMethodologies.any { it.methodId == "logic_truth_table_verification" && it.selected })

        // De Morgan's Law verified deterministically
        assertEquals(true, engine.verifyBooleanEquivalence("NOT (A AND B)", "(NOT A) OR (NOT B)", listOf("A", "B")))
        assertEquals(false, engine.verifyBooleanEquivalence("A AND B", "A OR B", listOf("A", "B")))
        // Bounds check (> 4 variables refused safely)
        assertNull(engine.verifyBooleanEquivalence("A AND B", "A AND B", listOf("A", "B", "C", "D", "E")))
    }

    @Test
    fun discreteMathEngine_handlesInductionAndGraphTheory() {
        val engine = DigitalLogicDiscreteMathIntelligenceEngine()
        val u = understand("Prove that every finite bipartite graph has no odd cycles using mathematical induction and combinatorics.")
        val res = engine.analyze(u)
        assertEquals(AcademicDomain.DISCRETE_MATHEMATICS, res.domain)
        assertTrue(res.subdisciplines.contains("proof_techniques"))
        assertTrue(res.subdisciplines.contains("graph_theory"))
        assertTrue(res.subdisciplines.contains("combinatorics"))
        assertTrue(res.candidateMethodologies.any { it.methodId == "discrete_formal_proof" && it.selected })
    }

    @Test
    fun digitalLogicEngine_doesNotFlagRadixConversionAsMissingSignedBitWidth_butFlagsBinaryArithmetic() {
        val engine = DigitalLogicDiscreteMathIntelligenceEngine()
        val radix = understand(
            "Convert the following numbers from the given base to the bases indicated: " +
                "(a) decimal 225.225 to binary, octal, and hexadecimal. " +
                "(b) binary 11010111.110 to decimal, octal, and hexadecimal."
        )
        val radixRes = engine.analyze(radix)
        assertTrue(
            "Base conversion should not demand signed/unsigned or bit-width: ${radixRes.missingInformation}",
            radixRes.missingInformation.isEmpty(),
        )

        val arith = understand("Add the binary numbers 1011 and 1101 and check for overflow.")
        val arithRes = engine.analyze(arith)
        assertTrue(
            "Binary arithmetic without signed/unsigned/bit-width should still report missing info",
            arithRes.missingInformation.any { it.contains("Signed vs unsigned", ignoreCase = true) },
        )
    }

    // -------------------------------------------------------------------------
    // 7. Computer Networks Engine
    // -------------------------------------------------------------------------

    @Test
    fun computerNetworksEngine_detectsBytesVsBitsAndDelayUnitMismatch() {
        val u = understand("A 10 MB packet is sent over a 100 Mbps link with propagation delay 20 ms and processing delay 0.01 s. Compute transmission delay and total delay.")
        val res = ComputerNetworksIntelligenceEngine().analyze(u)

        assertEquals(AcademicDomain.COMPUTER_NETWORKS, res.domain)
        assertEquals("true", res.domainSpecificMetadata["hasBytesAndBitsMix"])
        assertTrue(res.unitChecks.any { it.category == "data_size_and_rate" && it.hasInconsistency })
        assertTrue(res.unitChecks.any { it.category == "delay_time" && it.hasInconsistency })
        assertTrue(res.candidateMethodologies.any { it.methodId == "net_delay_budget_decomposition" && it.selected })
    }

    @Test
    fun computerNetworksEngine_handlesIpv4CidrSubnetting() {
        val u = understand("Given IPv4 CIDR block 192.168.10.0/26, find the subnet mask, network address, broadcast address, and usable hosts.")
        val res = ComputerNetworksIntelligenceEngine().analyze(u)
        assertTrue(res.subdisciplines.contains("ip_subnetting"))
        assertTrue(res.candidateMethodologies.any { it.methodId == "net_cidr_binary_subnetting" && it.selected })
    }

    // -------------------------------------------------------------------------
    // 8. Chemistry & Biology Engine
    // -------------------------------------------------------------------------

    @Test
    fun chemistryBiologyEngine_handlesStoichiometryMolarityUnitsAndGenetics() {
        val engine = ChemistryBiologyIntelligenceEngine()
        val chemU = understand("Using stoichiometry and molarity, 500 mg and 2 g solute are dissolved in 250 mL and 1 L water to find pH.")
        val chemRes = engine.analyze(chemU)
        assertEquals(AcademicDomain.CHEMISTRY, chemRes.domain)
        assertTrue(chemRes.subdisciplines.contains("stoichiometry"))
        assertTrue(chemRes.subdisciplines.contains("molarity"))
        assertTrue(chemRes.subdisciplines.contains("acids_bases"))
        assertTrue(chemRes.unitChecks.any { it.category == "volume" && it.hasInconsistency })
        assertTrue(chemRes.unitChecks.any { it.category == "mass" && it.hasInconsistency })

        val bioU = understand("Use a Punnett square for a Mendelian genetics cross of two heterozygous Aa individuals to find genotype ratios.")
        val bioRes = engine.analyze(bioU)
        assertEquals(AcademicDomain.BIOLOGY, bioRes.domain)
        assertTrue(bioRes.candidateMethodologies.any { it.methodId == "bio_punnett_probability" && it.selected })
        assertTrue(bioRes.assumptions.any { it.statement.contains("Never fabricate", ignoreCase = true) })
    }

    // -------------------------------------------------------------------------
    // 9. Domain Identification Edge Cases
    // -------------------------------------------------------------------------

    @Test
    fun coordinator_handlesUnknownDomainAndEquivalentPhrasings() {
        val unknown = coordinator.analyze(understand("Discuss the symbolism of rain in medieval lyrical poetry."))
        assertTrue(unknown.isUnknownDomain)
        assertEquals(AcademicDomain.UNKNOWN_DOMAIN, unknown.primaryDomain)
        assertTrue(unknown.engineResults.isEmpty())

        val phrased1 = coordinator.analyze(understand("Calculate the mean and standard deviation of sample values 10, 20, 30."))
        val phrased2 = coordinator.analyze(understand("Find the average and sample standard deviation for observations 10, 20, 30."))
        assertEquals(phrased1.primaryDomain, phrased2.primaryDomain)
        assertEquals(phrased1.engineResults.first().engineId, phrased2.engineResults.first().engineId)
    }

    @Test
    fun coordinator_selectsOnlyRelevantEnginesForFocusedQuestion() {
        val result = coordinator.analyze(understand("Explain the difference between TCP and UDP in the transport layer."))
        assertFalse(result.isUnknownDomain)
        assertTrue(result.engineResults.size < 4)
        assertTrue(result.engineResults.any { it.engineId == DomainEngineIds.COMPUTER_NETWORKS })
        assertTrue(result.engineResults.none { it.engineId == DomainEngineIds.CHEMISTRY_BIOLOGY })
        assertTrue(result.engineResults.none { it.engineId == DomainEngineIds.OPERATIONS_RESEARCH })
    }

    // -------------------------------------------------------------------------
    // 10. All 5 Required Mixed-Domain Combinations
    // -------------------------------------------------------------------------

    @Test
    fun coordinator_synthesizesAllFiveMixedDomainPairs() {
        // Pair 1: Mathematics + Physics
        val mathPhys = coordinator.analyze(
            understand("Find the velocity and acceleration using the derivative of displacement s(t) = 3t^2 + 2t and solve the resulting equation.")
        )
        val mpIds = mathPhys.engineResults.map { it.engineId }.toSet()
        assertTrue("Expected Physics engine in $mpIds", DomainEngineIds.PHYSICS_ELECTRONICS in mpIds)
        assertTrue("Expected Math engine in $mpIds", DomainEngineIds.MATHEMATICS in mpIds)
        assertTrue(mathPhys.isMixedDomain)
        assertTrue(mathPhys.dependencies.any { it.fromEngineId == DomainEngineIds.PHYSICS_ELECTRONICS && it.toEngineId == DomainEngineIds.MATHEMATICS })

        // Pair 2: Electronics + Mathematics
        val elecMath = coordinator.analyze(
            understand("Apply KVL and Ohm's law on a series resistor circuit and solve the resulting linear system of equations using a matrix.")
        )
        val emIds = elecMath.engineResults.map { it.engineId }.toSet()
        assertTrue("Expected Electronics engine in $emIds", DomainEngineIds.PHYSICS_ELECTRONICS in emIds)
        assertTrue("Expected Math engine in $emIds", DomainEngineIds.MATHEMATICS in emIds)
        assertTrue(elecMath.isMixedDomain)

        // Pair 3: Statistics + Programming
        val statsProg = coordinator.analyze(
            understand("Write a Python function to compute the sample mean, variance, and standard deviation of a dataset and handle empty input.")
        )
        val spIds = statsProg.engineResults.map { it.engineId }.toSet()
        assertTrue("Expected Statistics engine in $spIds", DomainEngineIds.STATISTICS_PROBABILITY in spIds)
        assertTrue("Expected Programming engine in $spIds", DomainEngineIds.PROGRAMMING_DSA in spIds)
        assertTrue(statsProg.isMixedDomain)
        assertTrue(statsProg.dependencies.any { it.fromEngineId == DomainEngineIds.STATISTICS_PROBABILITY && it.toEngineId == DomainEngineIds.PROGRAMMING_DSA })

        // Pair 4: Networks + Numerical Computation
        val netNum = coordinator.analyze(
            understand("Compute the transmission delay (1500 bytes / 10 Mbps) and propagation delay (200 km / 2e8 m/s) for a network link.")
        )
        val nnIds = netNum.engineResults.map { it.engineId }.toSet()
        assertTrue("Expected Networks engine in $nnIds", DomainEngineIds.COMPUTER_NETWORKS in nnIds)
        assertTrue(netNum.allRecommendedTools.any { it.toolId == ToolIds.NUMERICAL_COMPUTATION && it.expectedAvailability == ToolAvailability.AVAILABLE })

        // Pair 5: Operations Research + Statistics
        val orStats = coordinator.analyze(
            understand("Using expected value and probability distribution estimates, maximize Z = 4x1 + 3x2 subject to x1 + x2 <= 10, x1, x2 >= 0 with a decision tree.")
        )
        val osIds = orStats.engineResults.map { it.engineId }.toSet()
        assertTrue("Expected OR engine in $osIds", DomainEngineIds.OPERATIONS_RESEARCH in osIds)
        assertTrue("Expected Statistics engine in $osIds", DomainEngineIds.STATISTICS_PROBABILITY in osIds)
        assertTrue(orStats.isMixedDomain)
        assertTrue(orStats.dependencies.any { it.fromEngineId == DomainEngineIds.STATISTICS_PROBABILITY && it.toEngineId == DomainEngineIds.OPERATIONS_RESEARCH })
    }

    // -------------------------------------------------------------------------
    // 11. Conflict Detection & Orchestrator / Registry Integration
    // -------------------------------------------------------------------------

    @Test
    fun coordinator_detectsIlpWithContinuousSymbolicCalculusConflict() {
        val u = understand("Solve this ILP integer programming model: maximize Z = 5x1 + 3x2 subject to x1 + x2 <= 8, x1, x2 must be integer, and differentiate the objective symbolically.")
        val intel = coordinator.analyze(u)
        assertTrue(intel.conflicts.any { it.conflictId == "conflict_continuous_vs_integer" })
    }

    @Test
    fun orchestrator_propagatesDomainMethodologyVerificationAndCustomEngine() {
        val lpText = "Maximize Z = 20x1 + 30x2\nSubject to:\n2x1 + x2 <= 10\n3x1 + 3x2 <= 20\n2x1 + 4x2 <= 20\nx1, x2 >= 0\nSolve using Simplex."
        val result = orchestrator.orchestrate(
            ProblemInput(
                questionNumber = "Q_OR",
                problemText = lpText,
                sourceQuestion = com.example.data.SolvedQuestion(
                    number = "Q_OR",
                    questionText = lpText,
                    finalAnswer = "Optimal solution at x1 = 10/3, x2 = 10/3, Z = 500/3",
                    steps = listOf(
                        "Initial BFS: (0,0), Z = 0",
                        "Pivot to adjacent vertex: (0,5), Z = 150",
                        "Optimal vertex: (10/3,10/3), Z = 500/3",
                    ),
                ),
            )
        )
        assertNotNull(result.domainIntelligence)
        assertNotNull(result.analysis.domainIntelligence)
        assertTrue(result.analysis.applicableMethods.any { it.methodologyId == "or_simplex_method" })
        assertTrue(result.orchestrationPlan.verificationRequirements.checks.any { it.checkId == "or_chk_lp_validator" })
        assertFalse(result.canPresentAsVerified)
        assertTrue(result.verificationOutcome.unverifiedClaims.any { it.contains("Simplex", ignoreCase = true) })

        // Verify custom engine registration works cleanly without touching orchestrator core
        val customRegistry = DomainEngineRegistry().apply {
            register(object : DomainIntelligenceEngine {
                override val engineId = "domain_engine_astronomy_custom"
                override val displayName = "Custom Astronomy Engine"
                override val supportedDomains = setOf(AcademicDomain.EXTENSIBLE_CUSTOM)
                override fun evaluateRelevance(understanding: ProblemUnderstanding): DomainEngineEvaluation? =
                    if ("exoplanet" in understanding.originalStatement.lowercase()) {
                        DomainEngineEvaluation(engineId, AcademicDomain.EXTENSIBLE_CUSTOM, 0.91, DomainConfidenceLevel.HIGH, "Exoplanet match", true)
                    } else null
                override fun analyze(understanding: ProblemUnderstanding): DomainAnalysisResult =
                    DomainAnalysisResult(
                        engineId = engineId,
                        domain = AcademicDomain.EXTENSIBLE_CUSTOM,
                        subdisciplines = listOf("exoplanets"),
                        confidence = DomainConfidenceLevel.HIGH,
                        confidenceScore = 0.91,
                        taskIntent = understanding.taskIntent,
                        relevantConcepts = listOf("Transit photometry"),
                        requiredFacts = emptyList(),
                        knownQuantities = emptyList(),
                        unknownQuantities = emptyList(),
                        unitChecks = emptyList(),
                        constraints = emptyList(),
                        assumptions = emptyList(),
                        applicableLawsOrFormulas = listOf("Kepler's Third Law"),
                        candidateMethodologies = emptyList(),
                        stepBlueprints = emptyList(),
                        missingInformation = emptyList(),
                        ambiguities = emptyList(),
                        recommendedTools = emptyList(),
                        verificationRequirements = emptyList(),
                        unsupportedOrUncertainConditions = emptyList(),
                    )
            })
        }
        val customAnalysis = ProblemAnalysisEngine(DomainIntelligenceCoordinator(customRegistry))
            .analyze(understand("Estimate the orbital period of an exoplanet from its transit curve."))
        assertEquals(AcademicDomain.EXTENSIBLE_CUSTOM, customAnalysis.domainIntelligence?.primaryDomain)
        assertTrue(customAnalysis.applicableRelationships.contains("Kepler's Third Law"))
    }

    @Test
    fun orchestrator_blocksCanPresentAsVerifiedWhenDomainConflictsExist() {
        val result = orchestrator.orchestrate(
            ProblemInput(
                questionNumber = "Q_CONFLICT",
                problemText = "Solve this ILP integer programming model: maximize Z = 5x1 + 3x2 subject to x1 + x2 <= 8, x1, x2 must be integer, and differentiate symbolically.",
            )
        )
        assertTrue(result.domainIntelligence?.conflicts?.isNotEmpty() == true)
        assertFalse(result.canPresentAsVerified)
        assertTrue(result.unresolvedLimitations.any { it.contains("conflict", ignoreCase = true) })
    }

    @Test
    fun verificationPlanner_remainsBackwardCompatibleWithTwoArgCall() {
        val planner = VerificationPlanner()
        val u = understand("What is polymorphism in object-oriented programming?")
        val plan = planner.planVerification(u, emptyList())
        assertTrue(plan.checks.isNotEmpty())
    }
}
