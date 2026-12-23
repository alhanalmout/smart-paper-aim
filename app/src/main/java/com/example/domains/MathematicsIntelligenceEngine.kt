package com.example.domains

import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.CapabilityIds
import com.example.orchestrator.ProblemUnderstanding
import com.example.orchestrator.TaskIntent
import com.example.tools.NumericalComputationTool
import com.example.tools.ToolAvailability
import com.example.tools.ToolIds
import java.util.Locale

class MathematicsIntelligenceEngine : DomainIntelligenceEngine {

    override val engineId = DomainEngineIds.MATHEMATICS
    override val displayName = "Mathematics Intelligence Engine"
    override val supportedDomains = setOf(AcademicDomain.MATHEMATICS)

    override fun evaluateRelevance(understanding: ProblemUnderstanding): DomainEngineEvaluation? {
        if (!understanding.isInformationSufficient) return null
        val lower = nonCodeLower(understanding)
        val hasDirectDomain = understanding.primaryDomain == AcademicDomain.MATHEMATICS ||
            AcademicDomain.MATHEMATICS in understanding.secondaryDomains
        val topicHits = detectSubdisciplines(lower).size
        val hasMathExpr = MATH_EXPR_REGEX.containsMatchIn(lower)
        val isPureLp = understanding.primaryDomain in setOf(
            AcademicDomain.LINEAR_PROGRAMMING,
            AcademicDomain.INTEGER_PROGRAMMING,
            AcademicDomain.OPERATIONS_RESEARCH,
        ) && topicHits == 0 && "matrix" !in lower && "determinant" !in lower

        if (!hasDirectDomain && topicHits == 0 && !hasMathExpr) return null
        if (isPureLp) return null

        val score = (if (understanding.primaryDomain == AcademicDomain.MATHEMATICS) 0.72 else 0.35) +
            (topicHits * 0.12).coerceAtMost(0.35) +
            (if (hasMathExpr) 0.12 else 0.0)
        val clamped = score.coerceIn(0.0, 1.0)
        if (clamped < 0.35) return null

        val level = when {
            clamped >= 0.75 -> DomainConfidenceLevel.HIGH
            clamped >= 0.50 -> DomainConfidenceLevel.MEDIUM
            else -> DomainConfidenceLevel.LOW
        }
        return DomainEngineEvaluation(
            engineId = engineId,
            domain = AcademicDomain.MATHEMATICS,
            relevanceScore = clamped,
            confidence = level,
            reason = "Detected mathematical structure (${detectSubdisciplines(lower).ifEmpty { listOf("general_math") }.joinToString(", ")}).",
            isPrimaryCandidate = understanding.primaryDomain == AcademicDomain.MATHEMATICS,
        )
    }

    override fun analyze(understanding: ProblemUnderstanding): DomainAnalysisResult {
        val text = understanding.originalStatement
        val lower = nonCodeLower(understanding)
        val subdisciplines = detectSubdisciplines(lower).ifEmpty { listOf("general_mathematics") }

        val needsSymbolic = SYMBOLIC_REGEX.containsMatchIn(lower)
        val needsMatrix = "matrix" in subdisciplines || "linear_algebra" in subdisciplines
        val needsLinearSystem = "system_of_equations" in subdisciplines
        val needsArithmetic = ARITHMETIC_ONLY_REGEX.containsMatchIn(lower) || "arithmetic" in subdisciplines
        val isProof = "proof_and_theory" in subdisciplines || understanding.taskIntent == TaskIntent.PROOF_OR_DERIVATION

        val known = understanding.knownData.map {
            DomainQuantity(it.name, it.value, it.unit, isUnknown = false, source = it.source)
        }
        val unknowns = understanding.unknowns.map { DomainQuantity(it, isUnknown = true) }

        val missing = buildList {
            if (needsLinearSystem && understanding.artifacts.formulaSnippets.size < 2 &&
                !Regex("and|,").containsMatchIn(lower)
            ) {
                add("System of equations may be missing one or more equations relative to the unknown count.")
            }
            if (("definite integral" in lower || "bounds" in lower) &&
                !Regex("from\\s+-?\\d|limits?\\s+").containsMatchIn(lower)
            ) {
                add("Definite integration requested without explicit lower/upper bounds.")
            }
            if ("matrix" in lower && "inverse" in lower && understanding.knownData.isEmpty() && !Regex("\\[\\s*\\[|\\|").containsMatchIn(text)) {
                add("Matrix entries are not clearly parsed; confirm exact matrix rows and dimensions.")
            }
        }

        val concepts = buildList {
            if ("calculus" in subdisciplines || "differentiation" in subdisciplines) add("Limits, continuity, and derivative rules")
            if ("integration" in subdisciplines) add("Antiderivatives and Fundamental Theorem of Calculus")
            if ("linear_algebra" in subdisciplines || "eigenvalues" in subdisciplines) add("Matrix operations, determinant, rank, and characteristic polynomial")
            if ("system_of_equations" in subdisciplines) add("Gaussian elimination and linear system consistency")
            if ("trigonometry" in subdisciplines) add("Trigonometric identities and angle domain restrictions")
            if ("coordinate_geometry" in subdisciplines) add("Distance, slope, line/conic equations")
            if ("sequences_and_series" in subdisciplines) add("Arithmetic/geometric progressions and convergence tests")
            if ("vectors" in subdisciplines) add("Dot/cross products, magnitude, and orthogonality")
            if ("algebra" in subdisciplines) add("Algebraic equivalence, factoring, and root-finding")
            if ("proof_and_theory" in subdisciplines) add("Axiomatic deduction, direct/indirect proof structure")
            if (isEmpty()) add("Exact arithmetic and algebraic substitution")
        }

        val laws = buildList {
            if ("system_of_equations" in subdisciplines) add("Ax = b via Gaussian elimination with partial pivoting")
            if ("linear_algebra" in subdisciplines) add("det(AB) = det(A)det(B); A * A^-1 = I (when det(A) != 0)")
            if ("eigenvalues" in subdisciplines) add("det(A - lambda*I) = 0; A*v = lambda*v")
            if ("calculus" in subdisciplines || "differentiation" in subdisciplines) add("Power, product, quotient, and chain differentiation rules")
            if ("coordinate_geometry" in subdisciplines) add("d = sqrt((x2-x1)^2 + (y2-y1)^2); y = mx + b")
            if ("vectors" in subdisciplines) add("u·v = |u||v|cos(theta)")
            if (isEmpty()) add("Order of operations (PEMDAS/BODMAS) and exact decimal evaluation")
        }

        val methodologies = buildList {
            if (needsLinearSystem) {
                add(
                    CandidateMethodology(
                        methodId = "math_gaussian_elimination",
                        name = "Gaussian Elimination with Partial Pivoting",
                        description = "Row-reduces augmented matrix [A|b] and checks rank/consistency and residual norm.",
                        applicableConditions = listOf("Linear system of equations", "Numeric coefficients available"),
                        requiredInputs = listOf("Coefficient matrix A", "Right-hand side vector b"),
                        expectedOutputs = listOf("Unique solution vector x or inconsistency/singularity status", "Residual norm"),
                        preconditions = listOf("All equations are linear in the unknowns"),
                        limitations = listOf("Numerical solver supports bounded matrices (<= 12x12)"),
                        requiredCapabilitiesOrTools = listOf(ToolIds.NUMERICAL_COMPUTATION),
                        verificationStrategy = "Compute infinity-norm residual ||Ax - b||_inf.",
                        suitabilityScore = 0.92,
                        selected = true,
                        decisionReason = "Standard exact numerical method for linear systems.",
                    )
                )
            }
            if (needsMatrix) {
                add(
                    CandidateMethodology(
                        methodId = "math_matrix_algebra",
                        name = "Bounded Numerical Matrix Evaluation",
                        description = "Executes add/subtract/multiply/transpose/determinant/inverse/trace numerically.",
                        applicableConditions = listOf("Explicit numeric matrix dimensions <= 12x12"),
                        requiredInputs = listOf("Matrix A (and Matrix B for binary ops)"),
                        expectedOutputs = listOf("Result matrix or scalar determinant/trace"),
                        preconditions = listOf("Uniform non-empty row lengths; square for determinant/inverse/trace"),
                        limitations = listOf("Does not handle symbolic matrix entries"),
                        requiredCapabilitiesOrTools = listOf(ToolIds.NUMERICAL_COMPUTATION),
                        verificationStrategy = "Validate dimensions and invertibility (det != 0).",
                        suitabilityScore = 0.88,
                        selected = !needsLinearSystem,
                        decisionReason = "Directly maps to available Phase 5 matrix operations.",
                    )
                )
            }
            if (needsArithmetic) {
                add(
                    CandidateMethodology(
                        methodId = "math_safe_expression_eval",
                        name = "Deterministic BigDecimal/Bounded Expression Evaluation",
                        description = "Evaluates scalar arithmetic and transcendental expressions without eval/code execution.",
                        applicableConditions = listOf("Closed-form numeric expression"),
                        requiredInputs = listOf("Well-formed arithmetic expression"),
                        expectedOutputs = listOf("Exact decimal or bounded floating-point value"),
                        preconditions = listOf("No unbound symbols; finite domain arguments"),
                        limitations = listOf("Cannot perform symbolic manipulation"),
                        requiredCapabilitiesOrTools = listOf(ToolIds.NUMERICAL_COMPUTATION),
                        verificationStrategy = "Re-check operator precedence, sign rules, and domain constraints.",
                        suitabilityScore = 0.90,
                        selected = !needsLinearSystem && !needsMatrix,
                        decisionReason = "Directly supported by Phase 5 NumericalComputationTool.",
                    )
                )
            }
            if (needsSymbolic) {
                add(
                    CandidateMethodology(
                        methodId = "math_symbolic_cas_deferred",
                        name = "Symbolic Computer Algebra Manipulation (Planned)",
                        description = "Symbolic differentiation, integration, simplification, or eigenvalue solving.",
                        applicableConditions = listOf("Symbolic derivatives, integrals, eigenvalues, or closed-form simplification"),
                        requiredInputs = listOf("Symbolic expression", "Target variable"),
                        expectedOutputs = listOf("Exact symbolic expression"),
                        preconditions = listOf("Requires an approved symbolic CAS library/tool"),
                        limitations = listOf("Symbolic CAS tool is currently PLANNED (unavailable in Phase 5). Do not claim symbolic verification."),
                        requiredCapabilitiesOrTools = listOf(ToolIds.SYMBOLIC_MATHEMATICS),
                        verificationStrategy = "Mark symbolic step UNVERIFIED by local tool; optionally spot-check numerically.",
                        suitabilityScore = 0.85,
                        selected = !needsArithmetic && !needsMatrix && !needsLinearSystem,
                        decisionReason = "Symbolic task detected; honestly flagged as PLANNED until CAS backend is approved.",
                    )
                )
            }
            if (isProof) {
                add(
                    CandidateMethodology(
                        methodId = "math_deductive_proof",
                        name = "Structured Deductive Proof",
                        description = "States hypotheses, derives step-by-step justified implications, and concludes explicitly.",
                        applicableConditions = listOf("Prove/show/derive prompt"),
                        requiredInputs = listOf("Definitions and assumptions"),
                        expectedOutputs = listOf("Rigorous step-by-step proof"),
                        preconditions = listOf("Sufficient hypotheses provided"),
                        limitations = listOf("No formal automated theorem prover integrated"),
                        requiredCapabilitiesOrTools = listOf(CapabilityIds.LOGICAL_REASONING),
                        verificationStrategy = "Check each step for valid logical justification and missing edge cases.",
                        suitabilityScore = 0.86,
                        selected = true,
                        decisionReason = "Proof task requires deductive structure rather than scalar arithmetic.",
                    )
                )
            }
            if (isEmpty()) {
                add(
                    CandidateMethodology(
                        methodId = "math_general_algebraic",
                        name = "Stepwise Algebraic Formulation & Check",
                        description = "Isolates unknowns using standard equivalence transformations and checks substitution.",
                        applicableConditions = listOf("General algebraic or geometric exercise"),
                        requiredInputs = listOf("Equations or relations"),
                        expectedOutputs = listOf("Solved values or expressions"),
                        preconditions = listOf("Domain constraints respected"),
                        limitations = listOf("Unverified symbolically if no CAS tool is available"),
                        requiredCapabilitiesOrTools = listOf(ToolIds.NUMERICAL_COMPUTATION),
                        verificationStrategy = "Back-substitute candidate answer into original equation.",
                        suitabilityScore = 0.72,
                        selected = true,
                        decisionReason = "General analytical fallback for non-specialized math problems.",
                    )
                )
            }
        }

        val tools = buildList {
            if (needsArithmetic || needsMatrix || needsLinearSystem) {
                val opHint = when {
                    needsLinearSystem -> NumericalComputationTool.OP_SOLVE_LINEAR_SYSTEM
                    needsMatrix -> NumericalComputationTool.OP_MATRIX_OPERATION
                    else -> NumericalComputationTool.OP_EVALUATE_EXPRESSION
                }
                add(
                    RecommendedToolRef(
                        toolId = ToolIds.NUMERICAL_COMPUTATION,
                        operationHint = opHint,
                        required = true,
                        expectedAvailability = ToolAvailability.AVAILABLE,
                        rationale = "Deterministic numerical evaluation ($opHint) via Phase 5 engine.",
                    )
                )
            }
            if (needsSymbolic) {
                add(
                    RecommendedToolRef(
                        toolId = ToolIds.SYMBOLIC_MATHEMATICS,
                        operationHint = if ("integration" in subdisciplines) "integrate" else "differentiate",
                        required = false,
                        expectedAvailability = ToolAvailability.PLANNED,
                        rationale = "Symbolic CAS tool is PLANNED; numerical evaluation must not be presented as symbolic execution.",
                    )
                )
            }
        }

        val unsupported = buildList {
            if (needsSymbolic) {
                add("Symbolic differentiation/integration/simplification cannot be executed locally (SymbolicMathematicsTool is PLANNED).")
            }
            if (isProof) {
                add("Automated formal proof verification is not integrated; logical coherence check only.")
            }
        }

        val verifications = buildList {
            if (needsArithmetic || needsMatrix || needsLinearSystem) {
                add(
                    DomainVerificationRequirement(
                        checkId = "math_chk_numerical",
                        title = "Deterministic Numerical & Residual Verification",
                        requiredCapabilityOrValidator = ToolIds.NUMERICAL_COMPUTATION,
                        mandatory = true,
                        rationale = "Confirm exact arithmetic, matrix dimensions, and linear system residual.",
                        avoidsFalseClaim = "Prevents sign/precedence or rounding errors.",
                    )
                )
            }
            if (needsSymbolic) {
                add(
                    DomainVerificationRequirement(
                        checkId = "math_chk_symbolic_boundary",
                        title = "Symbolic Tool Availability Honesty Check",
                        requiredCapabilityOrValidator = ToolIds.SYMBOLIC_MATHEMATICS,
                        mandatory = false,
                        rationale = "Ensure symbolic results are not mislabeled as CAS-verified.",
                        avoidsFalseClaim = "Never pretends numerical checks executed symbolic calculus.",
                    )
                )
            }
            add(
                DomainVerificationRequirement(
                    checkId = "math_chk_domain_restrictions",
                    title = "Mathematical Domain & Denominator Check",
                    requiredCapabilityOrValidator = CapabilityIds.LOGICAL_REASONING,
                    mandatory = true,
                    rationale = "Guard against division by zero, negative even roots, log of non-positive values, and extraneous roots.",
                    avoidsFalseClaim = "Rejects undefined or extraneous mathematical solutions.",
                )
            )
        }

        return DomainAnalysisResult(
            engineId = engineId,
            domain = AcademicDomain.MATHEMATICS,
            subdisciplines = subdisciplines,
            confidence = if (subdisciplines.first() != "general_mathematics") DomainConfidenceLevel.HIGH else DomainConfidenceLevel.MEDIUM,
            confidenceScore = if (subdisciplines.first() != "general_mathematics") 0.85 else 0.62,
            taskIntent = understanding.taskIntent,
            relevantConcepts = concepts,
            requiredFacts = listOf("Well-defined mathematical expression/equation", "Domain restrictions on variables"),
            knownQuantities = known,
            unknownQuantities = unknowns,
            unitChecks = emptyList(),
            constraints = understanding.constraints,
            assumptions = listOf(
                DomainAssumption(
                    id = "math_real_domain",
                    statement = "Assume real-number domain unless complex numbers are explicitly stated.",
                    sourceEngineId = engineId,
                    category = "number_domain",
                    isConflictSensitive = true,
                )
            ),
            applicableLawsOrFormulas = laws,
            candidateMethodologies = methodologies,
            stepBlueprints = listOf(
                DomainStepBlueprint(1, "Identify Mathematical Structure", "Classify task (${subdisciplines.joinToString(", ")}) and domain restrictions.", expectedOutput = "problem_formulation"),
                DomainStepBlueprint(2, "Select & Apply Method", "Execute chosen numerical/deductive method respecting preconditions.", dependsOnOrders = listOf(1), expectedOutput = "intermediate_derivation"),
                DomainStepBlueprint(3, "Verify Solution & Edge Cases", "Check back-substitution, residuals, or domain exclusions.", dependsOnOrders = listOf(2), expectedOutput = "verified_math_result"),
            ),
            missingInformation = missing,
            ambiguities = if (needsSymbolic && needsArithmetic) listOf("Prompt mixes symbolic and numerical cues; clarify exact vs decimal output.") else emptyList(),
            edgeCases = listOf("Division by zero", "Singular matrix (det = 0)", "Negative sqrt / non-positive log"),
            recommendedTools = tools,
            verificationRequirements = verifications,
            unsupportedOrUncertainConditions = unsupported,
            domainSpecificMetadata = mapOf(
                "requiresSymbolic" to needsSymbolic.toString(),
                "requiresNumerical" to (needsArithmetic || needsMatrix || needsLinearSystem).toString(),
            ),
        )
    }

    private fun detectSubdisciplines(lower: String): List<String> = buildList {
        if (Regex("\\b(?:system\\s+of\\s+equations|simultaneous\\s+equations)\\b").containsMatchIn(lower)) add("system_of_equations")
        if (Regex("\\b(?:eigenvalue|eigenvector|characteristic\\s+polynomial)\\b").containsMatchIn(lower)) add("eigenvalues")
        if (Regex("\\b(?:matrix|matrices|determinant|inverse|transpose|rank|linear\\s+algebra)\\b").containsMatchIn(lower)) add("linear_algebra")
        if (Regex("\\b(?:vector|dot\\s+product|cross\\s+product|orthogonal|unit\\s+vector)\\b").containsMatchIn(lower)) add("vectors")
        if (Regex("\\b(?:differentiate|derivative|dy/dx|gradient|partial\\s+derivative)\\b").containsMatchIn(lower)) add("differentiation")
        if (Regex("(?:\\b(?:integrate|integral|antiderivative)\\b|∫)").containsMatchIn(lower)) add("integration")
        if (Regex("\\b(?:limit|lim\\s*\\(|continuity|calculus)\\b").containsMatchIn(lower)) add("calculus")
        if (Regex("\\b(?:sequence|series|converge|diverge|geometric\\s+progression|arithmetic\\s+progression)\\b").containsMatchIn(lower)) add("sequences_and_series")
        if (Regex("\\b(?:slope|intercept|parabola|ellipse|circle\\s+equation|coordinate\\s+geometry|distance\\s+between)\\b").containsMatchIn(lower)) add("coordinate_geometry")
        if (Regex("\\b(?:sin|cos|tan|trigonometr\\w*|radian|identity)\\b").containsMatchIn(lower)) add("trigonometry")
        if (Regex("\\b(?:quadratic|polynomial|factor|logarithm|exponent|algebra|equation)\\b").containsMatchIn(lower)) add("algebra")
        if (Regex("\\b(?:prove|proof|theorem|lemma|show\\s+that)\\b").containsMatchIn(lower)) add("proof_and_theory")
        if (ARITHMETIC_ONLY_REGEX.containsMatchIn(lower)) add("arithmetic")
    }

    private fun nonCodeLower(u: ProblemUnderstanding): String {
        var cleaned = u.originalStatement
        u.artifacts.codeSnippets.forEach { cleaned = cleaned.replace(it, " ") }
        return cleaned.lowercase(Locale.ROOT)
    }

    private companion object {
        private val ARITHMETIC_ONLY_REGEX = Regex("(?<![a-zA-Z0-9_])\\d+(?:\\.\\d+)?\\s*[+\\-*/^]\\s*\\d+(?:\\.\\d+)?(?![a-zA-Z0-9_])")
        private val MATH_EXPR_REGEX = Regex("(?:(?<![a-zA-Z0-9_])\\d+(?:\\.\\d+)?\\s*[+\\-*/^]\\s*\\d+(?:\\.\\d+)?(?![a-zA-Z0-9_])|\\b(?:matrix|determinant|eigenvalue|derivative|integral|quadratic|sin|cos|tan|limit|equation)\\b)")
        private val SYMBOLIC_REGEX = Regex("\\b(?:integrate|integral|differentiate|derivative|symbolic|eigenvalue|eigenvector|differential\\s+equation|simplify\\s+symbolically|antiderivative)\\b")
    }
}
