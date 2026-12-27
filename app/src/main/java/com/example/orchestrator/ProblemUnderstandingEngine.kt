package com.example.orchestrator

import com.example.ai.VisualUncertaintyLevel
import com.example.ai.VisualUnderstandingValidator
import com.example.ui.solution.AdaptiveSolutionParser
import com.example.ui.solution.SolutionBlock
import java.util.Locale

data class DomainScore(
    val domain: AcademicDomain,
    val score: Int,
    val subdomainHint: String = "",
    val customDomainId: String? = null,
    val matchedSignals: List<String> = emptyList(),
)

/**
 * Extensible domain classifier hook so future academic domains can be registered at runtime
 * without modifying [ProblemUnderstandingEngine].
 */
fun interface DomainClassifierExtension {
    fun score(input: ProblemInput, normalizedText: String): DomainScore?
}

class ProblemUnderstandingEngine(
    private val customDomainClassifiers: MutableList<DomainClassifierExtension> = mutableListOf(),
) {
    fun registerDomainClassifier(extension: DomainClassifierExtension) {
        customDomainClassifiers.add(extension)
    }

    fun understand(input: ProblemInput): ProblemUnderstanding {
        val rawText = input.problemText.trim()
        val sq = input.sourceQuestion
        val combinedText = buildString {
            append(rawText)
            if (sq != null && sq.questionText.isNotBlank() && sq.questionText.trim() != rawText) {
                if (isNotEmpty()) append('\n')
                append(sq.questionText.trim())
            }
            input.codeSnippets.forEach {
                if (isNotEmpty()) append('\n')
                append(it)
            }
        }
        val lower = combinedText.lowercase(Locale.ROOT)

        // Gather visual artifacts & uncertainty without rewriting or dropping anything.
        val parsedBlocks = sq?.blocksJson?.takeIf { it.isNotBlank() }?.let {
            AdaptiveSolutionParser.parse(
                blocksJson = it,
                steps = sq.steps,
                finalAnswer = sq.finalAnswer,
                questionText = sq.questionText,
                questionType = sq.questionType,
            ).blocks
        }.orEmpty()

        val tables = buildList {
            input.visualResult?.tables?.let(::addAll)
            addAll(input.extraTables)
        }.distinct()

        val codeSnippets = buildList {
            addAll(input.codeSnippets.filter { it.isNotBlank() })
            parsedBlocks.filterIsInstance<SolutionBlock.Code>().forEach { add(it.code) }
            CODE_FENCE_REGEX.findAll(combinedText).forEach { add(it.groupValues[1].trim()) }
        }.distinct()

        val nonCodeText = buildString {
            append(CODE_FENCE_REGEX.replace(combinedText, "\n"))
        }.let { txt ->
            var cleaned = txt
            input.codeSnippets.filter { it.isNotBlank() }.forEach { snippet ->
                cleaned = cleaned.replace(snippet, "\n")
            }
            cleaned
        }

        val formulaSnippets = buildList {
            parsedBlocks.filterIsInstance<SolutionBlock.Formula>().forEach { add(it.latex) }
            EQUATION_LINE_REGEX.findAll(nonCodeText)
                .map { it.value.trim() }
                .filter { line ->
                    '{' !in line && '}' !in line && ';' !in line &&
                        "std::" !in line && "System.out" !in line &&
                        !Regex("^\\s*(?:int|double|float|boolean|char|String|var|let|const)\\b").containsMatchIn(line)
                }
                .forEach { add(it) }
        }.distinct()

        val diagramNotes = buildList {
            input.visualResult?.elements
                ?.filter { it.kind.key in setOf("diagram", "figure_illustration") }
                ?.forEach { elem ->
                    val desc = listOf(elem.label, elem.note).filter { it.isNotBlank() }.joinToString(": ")
                    if (desc.isNotBlank()) add(desc)
                }
        }

        val chartCount = parsedBlocks.count { it is SolutionBlock.Chart } +
            (input.visualResult?.elements?.count { it.kind.key == "chart" } ?: 0)

        val artifacts = AttachedVisualArtifacts(
            tables = tables,
            formulaSnippets = formulaSnippets,
            codeSnippets = codeSnippets,
            diagramNotes = diagramNotes,
            chartCount = chartCount,
        )

        val missingInfo = detectMissingOrAmbiguousInfo(
            rawText = rawText,
            combinedText = combinedText,
            input = input,
            artifacts = artifacts,
        )

        val worstUncertainty = computeWorstUncertainty(input, rawText, artifacts)
        val isInsufficient = isCriticallyInsufficient(rawText, input, worstUncertainty, missingInfo)

        val scoredDomains = scoreDomains(input, combinedText, nonCodeText, lower, artifacts)
        val (primaryDomain, secondaryDomains, customId, subdomain) = resolveDomains(
            scoredDomains = scoredDomains,
            isInsufficient = isInsufficient,
            lower = lower,
            artifacts = artifacts,
        )

        val knownData = extractKnownData(combinedText, artifacts)
        val constraints = extractConstraints(combinedText)
        val units = extractUnits(combinedText)
        val unknowns = extractUnknowns(combinedText, lower)
        val intent = classifyTaskIntent(
            input = input,
            combinedText = combinedText,
            nonCodeText = nonCodeText,
            lower = lower,
            primaryDomain = primaryDomain,
            secondaryDomains = secondaryDomains,
            artifacts = artifacts,
            isInsufficient = isInsufficient,
        )

        val expectedFormat = determineExpectedAnswerFormat(
            intent = intent,
            primaryDomain = primaryDomain,
            units = units,
            isInsufficient = isInsufficient,
        )

        val verificationLevel = determineVerificationLevel(
            primaryDomain = primaryDomain,
            secondaryDomains = secondaryDomains,
            intent = intent,
            artifacts = artifacts,
            uncertainty = worstUncertainty,
            isInsufficient = isInsufficient,
            knownData = knownData,
            constraints = constraints,
        )

        return ProblemUnderstanding(
            originalStatement = input.problemText,
            questionNumber = input.questionNumber.ifBlank { sq?.number ?: "Q1" },
            primaryDomain = primaryDomain,
            secondaryDomains = secondaryDomains,
            customDomainId = customId,
            subdomain = subdomain,
            taskIntent = intent,
            knownData = knownData,
            unknowns = unknowns,
            constraints = constraints,
            unitsAndDimensions = units,
            expectedAnswerFormat = expectedFormat,
            artifacts = artifacts,
            missingOrAmbiguousInfo = missingInfo,
            visualUncertainty = worstUncertainty,
            isInformationSufficient = !isInsufficient,
            requiredVerificationLevel = verificationLevel,
            sourceQuestion = sq,
            mathVerificationRawJson = input.mathVerificationRawJson,
            programmingVerificationRawJson = input.programmingVerificationRawJson,
            visualResult = input.visualResult,
            imageQuality = input.imageQuality,
        )
    }

    private fun scoreDomains(
        input: ProblemInput,
        text: String,
        nonCodeText: String,
        lower: String,
        artifacts: AttachedVisualArtifacts,
    ): List<DomainScore> {
        val scores = mutableListOf<DomainScore>()

        fun addIfPositive(
            domain: AcademicDomain,
            score: Int,
            subdomain: String = "",
            signals: List<String> = emptyList(),
        ) {
            if (score > 0) {
                scores.add(DomainScore(domain, score, subdomain, null, signals))
            }
        }

        // Custom runtime-registered domain classifiers get first priority check
        customDomainClassifiers.forEach { ext ->
            ext.score(input, lower)?.takeIf { it.score > 0 }?.let(scores::add)
        }

        // Integer Programming vs Linear Programming vs Operations Research
        val lpHits = countMatches(
            lower,
            listOf(
                "linear programming", "simplex", "feasible region", "graphical method",
                "objective function", "maximize z", "minimize z", "subject to",
                "slack variable", "dual problem", "pivot", "برمجة خطية", "سمبلكس", "دالة الهدف",
            ),
        )
        val ilpHits = countMatches(
            lower,
            listOf("integer programming", "mixed integer", "milp", "ilp", "branch and bound", "cutting plane", "must be integer", "integer values only"),
        )
        val orHits = countMatches(
            lower,
            listOf("operations research", "queuing", "m/m/1", "little's law", "pert", "critical path", "hungarian method", "transportation problem", "assignment problem", "eoq", "network flow", "max flow"),
        )
        if (ilpHits > 0) {
            addIfPositive(AcademicDomain.INTEGER_PROGRAMMING, 6 + ilpHits * 3, "Integer Optimization")
        }
        if (lpHits > 0 || input.mathVerificationRawJson.isNotBlank()) {
            val baseLp = lpHits * 6 + (if (CONSTRAINT_PATTERN.containsMatchIn(text)) 4 else 0) +
                (if (input.mathVerificationRawJson.isNotBlank()) 6 else 0)
            addIfPositive(AcademicDomain.LINEAR_PROGRAMMING, baseLp, if ("simplex" in lower) "Simplex Method" else "Optimization")
        }
        if (orHits > 0) {
            addIfPositive(AcademicDomain.OPERATIONS_RESEARCH, orHits * 4, "Operations Modeling")
        }

        // Electronics vs Physics
        val electronicsHits = countMatches(
            lower,
            listOf(
                "ohm's law", "ohms law", "kirchhoff", "kvl", "kcl", "resistor", "capacitor", "inductor",
                "voltage", "current", "impedance", "reactance", "diode", "transistor", "bjt", "mosfet",
                "op-amp", "op amp", "thevenin", "norton", "rlc", "series circuit", "parallel circuit",
                "مقاومة", "تيار", "جهد", "دائرة كهربائية",
            ),
        ) + (if (Regex("\\b\\d+(?:\\.\\d+)?\\s*(?:ω|ohm|ohms|v|mv|kv|a|ma|µf|uf|mh|khz|mhz)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)) 2 else 0)
        addIfPositive(AcademicDomain.ELECTRONICS, electronicsHits * 3, "Circuits & Electronic Systems")

        val physicsHits = countMatches(
            lower,
            listOf(
                "velocity", "speed", "average speed", "distance", "acceleration", "displacement", "momentum", "kinetic energy", "potential energy",
                "force", "newton", "mass", "friction", "gravity", "projectile", "torque", "thermodynamics",
                "wavelength", "frequency", "optics", "refraction", "magnetic", "work done", "power",
                "سرعة", "مسافة", "تسارع", "قوة", "كتلة", "طاقة", "فيزياء",
            ),
        ) + (if (Regex("\\b\\d+(?:\\.\\d+)?\\s*(?:m/s|m/s\\^2|m/s²|kg|n|j|w|pa)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)) 2 else 0)
        addIfPositive(AcademicDomain.PHYSICS, physicsHits * 3, "Mechanics / Electromagnetism / General Physics")

        // Probability & Statistics
        val probHits = countMatches(
            lower,
            listOf(
                "probability", "bayes", "conditional probability", "independent events", "random variable",
                "expected value", "binomial", "poisson", "normal distribution", "pdf", "cdf", "p(a|b)", "p(",
                "احتمال", "متغير عشوائي",
            ),
        )
        addIfPositive(AcademicDomain.PROBABILITY, probHits * 3, "Probability Theory")

        val statsHits = countMatches(
            lower,
            listOf(
                "mean", "median", "mode", "variance", "standard deviation", "sample size", "confidence interval",
                "hypothesis test", "p-value", "z-score", "t-test", "anova", "chi-square", "regression",
                "correlation", "quartile", "interquartile", "المتوسط", "الانحراف المعياري", "التباين",
            ),
        )
        addIfPositive(AcademicDomain.STATISTICS, statsHits * 3, "Descriptive & Inferential Statistics")

        // Programming languages & CS domains
        val cppHits = countMatches(lower, listOf("c++", "cpp", "std::", "iostream", "cout", "cin", "pointer", "nullptr", "destructor", "template<"))
        addIfPositive(AcademicDomain.CPP, cppHits * 4, "C++ Programming")

        val javaHits = countMatches(lower, listOf("java", "system.out", "public static void main", "extends ", "implements ", "arraylist", "hashmap", "getter", "setter"))
        addIfPositive(AcademicDomain.JAVA, javaHits * 4, "Java / OOP")

        val pyHits = countMatches(lower, listOf("python", "def ", "elif ", "lambda ", "__init__", "__name__", "list comprehension", "numpy", "pandas", "print("))
        addIfPositive(AcademicDomain.PYTHON, pyHits * 4, "Python Programming")

        val dsaHits = countMatches(
            lower,
            listOf(
                "time complexity", "space complexity", "big-o", "o(n", "o(log n", "binary tree", "binary search tree",
                "bst", "avl", "heap", "priority queue", "dijkstra", "bfs", "dfs", "dynamic programming",
                "quicksort", "mergesort", "linked list", "hash table", "stack", "queue", "sorting algorithm",
            ),
        )
        addIfPositive(AcademicDomain.DATA_STRUCTURES_ALGORITHMS, dsaHits * 3, "Algorithms & Complexity")

        val digitalLogicHits = countMatches(
            lower,
            listOf(
                "boolean algebra", "truth table", "karnaugh", "k-map", "logic gate", "nand", "nor", "xor",
                "flip-flop", "flip flop", "d-flip", "jk-flip", "multiplexer", "mux", "decoder", "minterm", "maxterm",
                "sequential circuit", "combinational circuit", "sop", "pos",
            ),
        )
        addIfPositive(AcademicDomain.DIGITAL_LOGIC, digitalLogicHits * 3, "Combinational & Sequential Logic")

        val discreteHits = countMatches(
            lower,
            listOf(
                "discrete math", "graph theory", "eulerian", "hamiltonian", "bipartite", "isomorphic",
                "recurrence relation", "mathematical induction", "set theory", "power set", "equivalence relation",
                "bijection", "injection", "surjection", "modular arithmetic", "congruence", "pigeonhole",
                "propositional logic", "predicate logic", "quantifier",
            ),
        )
        addIfPositive(AcademicDomain.DISCRETE_MATHEMATICS, discreteHits * 3, "Discrete Structures & Proofs")

        val networkingHits = countMatches(
            lower,
            listOf(
                "computer network", "osi model", "tcp/ip", "subnet", "cidr", "ipv4", "ipv6", "mac address",
                "routing", "ospf", "bgp", "propagation delay", "transmission delay", "queuing delay",
                "bandwidth", "throughput", "rtt", "packet", "dns", "http", "arp", "mbps", "gbps",
            ),
        )
        addIfPositive(AcademicDomain.COMPUTER_NETWORKS, networkingHits * 3, "Protocols & Network Performance")

        // General Mathematics
        val nonCodeLower = nonCodeText.lowercase(Locale.ROOT)
        val hasPureProgTask = (DEBUG_INTENT_REGEX.containsMatchIn(nonCodeLower) ||
            IMPL_INTENT_REGEX.containsMatchIn(nonCodeLower) ||
            TRACE_INTENT_REGEX.containsMatchIn(nonCodeLower)) &&
            !CALC_INTENT_REGEX.containsMatchIn(nonCodeLower)
        val mathHits = countMatches(
            lower,
            listOf(
                "solve for", "derivative", "differentiate", "integral", "integrate", "matrix", "determinant",
                "eigenvalue", "eigenvector", "differential equation", "polynomial", "quadratic", "factor",
                "limit", "trigonometry", "logarithm", "simplify", "equation", "roots of", "احسب", "أوجد قيمة", "تفاضل", "تكامل",
            ),
        ) + (if (!hasPureProgTask && ARITHMETIC_OR_EQUATION_REGEX.containsMatchIn(nonCodeText)) 3 else 0) +
            (if (!hasPureProgTask && artifacts.formulaSnippets.isNotEmpty()) 3 else 0)
        addIfPositive(AcademicDomain.MATHEMATICS, mathHits * 2, "Algebra / Calculus / Linear Algebra")

        val chemHits = countMatches(lower, listOf("molarity", "molar mass", "molecular weight", "g/mol", "mole", "stoichiometry", "ph ", "titration", "enthalpy", "gibbs", "equilibrium constant", "oxidation", "reduction"))
        addIfPositive(AcademicDomain.CHEMISTRY, chemHits * 3, "General Chemistry")

        val bioHits = countMatches(lower, listOf("mitosis", "meiosis", "dna", "rna", "transcription", "translation", "enzyme", "punnett", "cellular respiration", "photosynthesis"))
        addIfPositive(AcademicDomain.BIOLOGY, bioHits * 3, "Cell & Molecular Biology")

        // General programming cue when no specific language scored higher
        val genericProgHits = countMatches(
            lower,
            listOf("write a program", "write code", "implement a function", "implement a class", "debug", "compile error", "syntax error", "pseudocode", "trace the"),
        )
        if (genericProgHits > 0 && cppHits == 0 && javaHits == 0 && pyHits == 0) {
            val langHint = input.questionTypeHint.lowercase(Locale.ROOT)
            val fallbackLangDomain = when {
                "cpp" in langHint || "c++" in langHint -> AcademicDomain.CPP
                "java" in langHint -> AcademicDomain.JAVA
                "python" in langHint -> AcademicDomain.PYTHON
                else -> AcademicDomain.DATA_STRUCTURES_ALGORITHMS
            }
            addIfPositive(fallbackLangDomain, genericProgHits * 3, "General Programming / Trace")
        }

        // Subject/questionType hint nudge (never forces a domain on zero evidence if text contradicts)
        val hintNorm = (input.subjectHint + " " + input.questionTypeHint).lowercase(Locale.ROOT)
        if ("theory" in hintNorm || "conceptual" in hintNorm) {
            addIfPositive(AcademicDomain.THEORETICAL, 3, "Conceptual / Theoretical")
        } else if (THEORETICAL_CUE_REGEX.containsMatchIn(lower) && scores.none { it.score >= 5 }) {
            addIfPositive(AcademicDomain.THEORETICAL, 4, "Conceptual Comparison / Definition")
        }

        return scores.sortedByDescending { it.score }
    }

    private fun resolveDomains(
        scoredDomains: List<DomainScore>,
        isInsufficient: Boolean,
        lower: String,
        artifacts: AttachedVisualArtifacts,
    ): Quad<AcademicDomain, List<AcademicDomain>, String?, String> {
        if (isInsufficient) {
            val inferredSecondary = scoredDomains.take(2).map { it.domain }
            return Quad(AcademicDomain.INSUFFICIENT_INFORMATION, inferredSecondary, null, "Missing Critical Input")
        }

        if (scoredDomains.isEmpty()) {
            // Do not force a domain when no meaningful domain evidence exists.
            return Quad(AcademicDomain.UNKNOWN_DOMAIN, emptyList(), null, "Unclassified")
        }

        val top = scoredDomains.first()
        if (top.score < 3 && artifacts.tables.isEmpty() && artifacts.codeSnippets.isEmpty() && artifacts.formulaSnippets.isEmpty()) {
            return Quad(AcademicDomain.UNKNOWN_DOMAIN, emptyList(), null, "Unclassified")
        }

        // Detect genuinely distinct interdisciplinary / mixed domains (ignore natural math+physics or LP+math overlap)
        val strongDistinct = scoredDomains.filter { candidate ->
            candidate.score >= 4 && (candidate.domain == top.domain || !isNaturalSubsetPair(top.domain, candidate.domain))
        }
        val explicitMulti = " and then write " in lower || " as well as implementing " in lower ||
            (strongDistinct.size >= 2 && strongDistinct[1].score >= (top.score * 0.55f).toInt().coerceAtLeast(4))

        if (explicitMulti && strongDistinct.size >= 2) {
            val secondaries = strongDistinct.map { it.domain }.distinct()
            val sub = secondaries.joinToString(" + ") { it.displayName }
            return Quad(AcademicDomain.MIXED_DOMAIN, secondaries, top.customDomainId, sub)
        }

        val remainingSecondary = scoredDomains.drop(1)
            .filter { it.score >= 4 && it.domain != top.domain }
            .map { it.domain }
            .distinct()
        return Quad(top.domain, remainingSecondary, top.customDomainId, top.subdomainHint)
    }

    private fun isNaturalSubsetPair(a: AcademicDomain, b: AcademicDomain): Boolean {
        if (a == b) return true
        val mathParent = setOf(
            AcademicDomain.LINEAR_PROGRAMMING,
            AcademicDomain.INTEGER_PROGRAMMING,
            AcademicDomain.OPERATIONS_RESEARCH,
            AcademicDomain.PHYSICS,
            AcademicDomain.ELECTRONICS,
            AcademicDomain.STATISTICS,
            AcademicDomain.PROBABILITY,
            AcademicDomain.DISCRETE_MATHEMATICS,
        )
        if (a in mathParent && b == AcademicDomain.MATHEMATICS) return true
        if (b in mathParent && a == AcademicDomain.MATHEMATICS) return true
        val progCluster = setOf(AcademicDomain.CPP, AcademicDomain.JAVA, AcademicDomain.PYTHON, AcademicDomain.DATA_STRUCTURES_ALGORITHMS)
        if (a in progCluster && b in progCluster) return true
        if ((a == AcademicDomain.STATISTICS && b == AcademicDomain.PROBABILITY) ||
            (a == AcademicDomain.PROBABILITY && b == AcademicDomain.STATISTICS)
        ) return true
        return false
    }

    private fun classifyTaskIntent(
        input: ProblemInput,
        combinedText: String,
        nonCodeText: String,
        lower: String,
        primaryDomain: AcademicDomain,
        secondaryDomains: List<AcademicDomain>,
        artifacts: AttachedVisualArtifacts,
        isInsufficient: Boolean,
    ): TaskIntent {
        if (isInsufficient) return TaskIntent.INSUFFICIENT_DATA

        val effectiveType = input.questionTypeHint.ifBlank { input.sourceQuestion?.questionType.orEmpty() }
        val nonCodeLower = nonCodeText.ifBlank { combinedText }.lowercase(Locale.ROOT)
        val isNonCodingAssessment = com.example.ai.ProgrammingSolutionValidator.isExplicitNonProgrammingType(
            effectiveType
        ) || com.example.ai.ProgrammingSolutionValidator.isTrueFalseQuestion(
            questionText = nonCodeText.ifBlank { combinedText },
            finalAnswer = input.sourceQuestion?.finalAnswer.orEmpty(),
            questionType = effectiveType,
        ) || com.example.ai.ProgrammingSolutionValidator.isMcqQuestion(
            questionText = nonCodeText.ifBlank { combinedText },
            finalAnswer = input.sourceQuestion?.finalAnswer.orEmpty(),
            questionType = effectiveType,
        )

        val hasTraceContext = artifacts.codeSnippets.isNotEmpty() ||
            primaryDomain in setOf(
                AcademicDomain.CPP,
                AcademicDomain.JAVA,
                AcademicDomain.PYTHON,
                AcademicDomain.DATA_STRUCTURES_ALGORITHMS,
            ) ||
            TRACE_EXPLICIT_CODE_REGEX.containsMatchIn(nonCodeLower)

        val isDebug = !isNonCodingAssessment && DEBUG_INTENT_REGEX.containsMatchIn(nonCodeLower)
        val isTrace = !isNonCodingAssessment && TRACE_INTENT_REGEX.containsMatchIn(nonCodeLower) && hasTraceContext
        val isImpl = !isNonCodingAssessment && IMPL_INTENT_REGEX.containsMatchIn(nonCodeLower)
        val isProof = PROOF_INTENT_REGEX.containsMatchIn(nonCodeLower)
        val isCalc = CALC_INTENT_REGEX.containsMatchIn(nonCodeLower) ||
            (!(isDebug || isTrace || isImpl) && ARITHMETIC_OR_EQUATION_REGEX.containsMatchIn(nonCodeText))
        val isDataAnalysis = DATA_INTENT_REGEX.containsMatchIn(nonCodeLower) ||
            (artifacts.hasTables && primaryDomain in setOf(AcademicDomain.STATISTICS, AcademicDomain.PROBABILITY, AcademicDomain.COMPUTER_NETWORKS))

        val distinctTasksCount = listOf(isDebug, isTrace, isImpl, isProof, isCalc, isDataAnalysis).count { it }
        if (primaryDomain == AcademicDomain.MIXED_DOMAIN || (distinctTasksCount >= 2 && secondaryDomains.isNotEmpty())) {
            return TaskIntent.MULTI_STEP_INTERDISCIPLINARY
        }

        return when {
            isDebug -> TaskIntent.PROGRAMMING_DEBUGGING
            isTrace -> TaskIntent.OUTPUT_TRACING
            isImpl -> TaskIntent.PROGRAMMING_IMPLEMENTATION
            isProof -> TaskIntent.PROOF_OR_DERIVATION
            isDataAnalysis -> TaskIntent.DATA_ANALYSIS
            isCalc -> TaskIntent.CALCULATION
            isNonCodingAssessment || primaryDomain == AcademicDomain.THEORETICAL || THEORETICAL_CUE_REGEX.containsMatchIn(nonCodeLower) ->
                TaskIntent.CONCEPTUAL_EXPLANATION
            else -> TaskIntent.CONCEPTUAL_EXPLANATION
        }
    }

    private fun detectMissingOrAmbiguousInfo(
        rawText: String,
        combinedText: String,
        input: ProblemInput,
        artifacts: AttachedVisualArtifacts,
    ): List<String> = buildList {
        if (rawText.isBlank() && artifacts.tables.isEmpty() && artifacts.codeSnippets.isEmpty()) {
            add("Problem statement is empty.")
        } else if (rawText.length < 12 && !ARITHMETIC_OR_EQUATION_REGEX.containsMatchIn(rawText)) {
            add("Problem statement is too brief or incomplete to verify intent reliably.")
        }

        if (VisualUnderstandingValidator.isUnreadableToken(combinedText) ||
            artifacts.hasUnreadableTableData
        ) {
            add("One or more table cells or symbols are marked [UNREADABLE] or cut off.")
        }
        input.visualResult?.uncertaintyWarnings?.forEach { add(it) }
        input.imageQuality?.warnings?.forEach { add(it) }
        if (VAGUE_MISSING_INFO_REGEX.containsMatchIn(combinedText)) {
            add("Prompt indicates missing parameters or truncated diagram/table labels.")
        }
    }.distinct()

    private fun computeWorstUncertainty(
        input: ProblemInput,
        rawText: String,
        artifacts: AttachedVisualArtifacts,
    ): VisualUncertaintyLevel {
        var level = input.visualResult?.overallUncertainty ?: VisualUncertaintyLevel.CLEAR
        if (rawText.isBlank() || VisualUnderstandingValidator.isUnreadableToken(rawText)) {
            if (level.severity < VisualUncertaintyLevel.UNREADABLE.severity) {
                level = VisualUncertaintyLevel.UNREADABLE
            }
        }
        if (artifacts.hasUnreadableTableData && level.severity < VisualUncertaintyLevel.LOW_CONFIDENCE.severity) {
            level = VisualUncertaintyLevel.LOW_CONFIDENCE
        }
        if (input.imageQuality?.isUnreadableLikely == true && level == VisualUncertaintyLevel.CLEAR) {
            level = VisualUncertaintyLevel.LOW_CONFIDENCE
        }
        return level
    }

    private fun isCriticallyInsufficient(
        rawText: String,
        input: ProblemInput,
        uncertainty: VisualUncertaintyLevel,
        missingInfo: List<String>,
    ): Boolean {
        if (input.visualResult != null && !input.visualResult.canProceedWithReliableData) return true
        if (rawText.isBlank() && input.extraTables.isEmpty() && input.codeSnippets.isEmpty()) return true
        if (uncertainty == VisualUncertaintyLevel.UNREADABLE && !PARTIAL_SOLVE_POSSIBLE_REGEX.containsMatchIn(rawText)) {
            return true
        }
        val lower = rawText.lowercase(Locale.ROOT)
        val hasAnyNumericOrCodeAnchor = Regex("\\d").containsMatchIn(rawText) || input.codeSnippets.isNotEmpty()
        if (!hasAnyNumericOrCodeAnchor && VAGUE_NO_VALUES_REGEX.containsMatchIn(lower) && missingInfo.isNotEmpty()) {
            return true
        }
        return false
    }

    private fun extractKnownData(
        text: String,
        artifacts: AttachedVisualArtifacts,
    ): List<ExtractedFact> = buildList {
        ASSIGNMENT_FACT_REGEX.findAll(text).take(20).forEach { m ->
            val variable = m.groupValues[1].trim()
            val value = m.groupValues[2].trim()
            val unit = m.groupValues[3].trim()
            if (variable.isNotEmpty() && value.isNotEmpty()) {
                add(ExtractedFact(name = variable, value = value, unit = unit, source = "equation_or_assignment"))
            }
        }
        artifacts.tables.forEachIndexed { idx, table ->
            add(
                ExtractedFact(
                    name = table.title.ifBlank { "Table_${idx + 1}" },
                    value = "${table.rowCount} rows x ${table.columnCount} cols",
                    source = "extracted_table",
                )
            )
        }
    }.distinct()

    private fun extractConstraints(text: String): List<String> = buildList {
        CONSTRAINT_PATTERN.findAll(text).take(20).forEach { add(it.value.trim()) }
        if (Regex("\\b(?:x\\w*|variables?)\\s*>=\\s*0|non-?negative", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
            add("Non-negativity constraint (>= 0)")
        }
        if (Regex("\\b(?:integer|must be integers?)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
            add("Integrality constraint")
        }
    }.distinct()

    private fun extractUnits(text: String): List<String> =
        UNIT_REGEX.findAll(text)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(15)
            .toList()

    private fun extractUnknowns(text: String, lower: String): List<String> = buildList {
        UNKNOWN_TARGET_REGEX.findAll(text).take(8).forEach { m ->
            val candidate = m.groupValues[1].trim().take(80)
            if (candidate.isNotEmpty()) add(candidate)
        }
        if (isEmpty() && ("maximize z" in lower || "minimize z" in lower || "max z" in lower || "min z" in lower)) {
            add("Optimal decision variables and objective value Z")
        }
        if (isEmpty() && ("output" in lower || "print" in lower)) {
            add("Program console output")
        }
    }.distinct()

    private fun determineExpectedAnswerFormat(
        intent: TaskIntent,
        primaryDomain: AcademicDomain,
        units: List<String>,
        isInsufficient: Boolean,
    ): ExpectedAnswerFormat {
        if (isInsufficient) return ExpectedAnswerFormat.PARTIAL_OR_UNABLE_TO_SOLVE
        if (primaryDomain == AcademicDomain.LINEAR_PROGRAMMING || primaryDomain == AcademicDomain.INTEGER_PROGRAMMING) {
            return ExpectedAnswerFormat.OPTIMAL_SOLUTION
        }
        return when (intent) {
            TaskIntent.PROGRAMMING_IMPLEMENTATION -> ExpectedAnswerFormat.SOURCE_CODE
            TaskIntent.PROGRAMMING_DEBUGGING -> ExpectedAnswerFormat.DEBUG_PATCH
            TaskIntent.OUTPUT_TRACING -> ExpectedAnswerFormat.PROGRAM_OUTPUT
            TaskIntent.PROOF_OR_DERIVATION -> ExpectedAnswerFormat.PROOF_DERIVATION
            TaskIntent.DATA_ANALYSIS -> ExpectedAnswerFormat.TABLE_ANALYSIS_SUMMARY
            TaskIntent.MULTI_STEP_INTERDISCIPLINARY -> ExpectedAnswerFormat.MULTI_PART
            TaskIntent.CALCULATION -> if (units.isNotEmpty()) ExpectedAnswerFormat.NUMERIC_WITH_UNITS else ExpectedAnswerFormat.EXACT_EXPRESSION
            TaskIntent.CONCEPTUAL_EXPLANATION -> ExpectedAnswerFormat.CONCEPTUAL_TEXT
            TaskIntent.INSUFFICIENT_DATA -> ExpectedAnswerFormat.PARTIAL_OR_UNABLE_TO_SOLVE
        }
    }

    private fun determineVerificationLevel(
        primaryDomain: AcademicDomain,
        secondaryDomains: List<AcademicDomain>,
        intent: TaskIntent,
        artifacts: AttachedVisualArtifacts,
        uncertainty: VisualUncertaintyLevel,
        isInsufficient: Boolean,
        knownData: List<ExtractedFact>,
        constraints: List<String>,
    ): VerificationLevel {
        if (isInsufficient) return VerificationLevel.BLOCKED_UNVERIFIABLE
        if (uncertainty != VisualUncertaintyLevel.CLEAR || artifacts.hasUnreadableTableData) {
            return VerificationLevel.VISUAL_UNCERTAINTY_AUDIT
        }
        if (primaryDomain == AcademicDomain.MIXED_DOMAIN || intent == TaskIntent.MULTI_STEP_INTERDISCIPLINARY) {
            return VerificationLevel.MULTI_SUBPROBLEM_CONSISTENCY
        }
        if (primaryDomain == AcademicDomain.LINEAR_PROGRAMMING ||
            (primaryDomain == AcademicDomain.OPERATIONS_RESEARCH && constraints.isNotEmpty())
        ) {
            return VerificationLevel.MATHEMATICAL_CONSTRAINT_CHECK
        }
        if (intent in setOf(TaskIntent.PROGRAMMING_IMPLEMENTATION, TaskIntent.PROGRAMMING_DEBUGGING, TaskIntent.OUTPUT_TRACING)) {
            return VerificationLevel.PROGRAMMING_STRUCTURAL_AND_TRACE_CHECK
        }
        if (intent == TaskIntent.CALCULATION || intent == TaskIntent.DATA_ANALYSIS || knownData.isNotEmpty()) {
            return VerificationLevel.NUMERICAL_CROSS_CHECK
        }
        if (secondaryDomains.contains(AcademicDomain.LINEAR_PROGRAMMING)) {
            return VerificationLevel.MATHEMATICAL_CONSTRAINT_CHECK
        }
        return VerificationLevel.LIGHT_CONSISTENCY
    }

    private fun countMatches(lowerText: String, terms: List<String>): Int =
        terms.count { term -> term in lowerText }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    private companion object {
        private val CODE_FENCE_REGEX = Regex("```(?:[a-zA-Z0-9_+#.-]+)?\\s*([\\s\\S]*?)```")
        private val EQUATION_LINE_REGEX = Regex("[^\\n]*=[^\\n]+")
        private val ARITHMETIC_OR_EQUATION_REGEX = Regex("(?:\\d+(?:\\.\\d+)?\\s*[+\\-*/^]\\s*\\d+(?:\\.\\d+)?|\\b[a-zA-Z]\\w*\\s*=\\s*-?\\d)")
        private val CONSTRAINT_PATTERN = Regex("[+-]?\\s*(?:\\d+(?:\\.\\d+)?\\s*)?[a-zA-Z]\\w*(?:\\s*[+-]\\s*(?:\\d+(?:\\.\\d+)?\\s*)?[a-zA-Z]\\w*)*\\s*(?:<=|>=|≤|≥|=)\\s*-?\\d+(?:\\.\\d+)?")
        private val ASSIGNMENT_FACT_REGEX = Regex("\\b([a-zA-Z][a-zA-Z0-9_]{0,12})\\s*=\\s*(-?\\d+(?:\\.\\d+)?(?:/\\d+(?:\\.\\d+)?)?)\\s*(m/s\\^2|m/s²|m/s|kg|n|j|w|pa|v|mv|kv|a|ma|ohm|ohms|ω|µf|uf|mh|hz|khz|mhz|mbps|gbps|ms|s|%)?", RegexOption.IGNORE_CASE)
        private val UNIT_REGEX = Regex("\\b\\d+(?:\\.\\d+)?\\s*(m/s\\^2|m/s²|m/s|kg|N|J|W|Pa|V|mV|kV|A|mA|ohm|ohms|Ω|µF|uF|mH|Hz|kHz|MHz|Mbps|Gbps|ms|hours|min|s)\\b")
        private val UNKNOWN_TARGET_REGEX = Regex("(?:find|calculate|compute|determine|solve\\s+for|evaluate|أوجد|احسب)\\s+(?:the\\s+)?([a-zA-Z0-9_\\u0600-\\u06FF\\s,^/()-]{1,60}?)(?:[?.\\n]|$|\\s+given|\\s+if|\\s+when)", RegexOption.IGNORE_CASE)

        private val DEBUG_INTENT_REGEX = Regex("(?:\\b(?:debug|fix\\s+(?:the\\s+|this\\s+)?(?:broken\\s+)?(?:[a-z0-9+#_.-]+\\s+){0,2}(?:bug|error|errors|code|program)|correct\\s+(?:the\\s+|this\\s+)?(?:broken\\s+)?(?:[a-z0-9+#_.-]+\\s+){0,2}(?:code|program|bug|error)|find\\s+(?:and\\s+(?:fix|correct)\\s+)?(?:the\\s+)?(?:bug|error|issue|mistake)|compile\\s+error|runtime\\s+error|syntax\\s+error|why\\s+does\\s+(?:this|it)\\s+(?:fail|crash)|what\\s+is\\s+wrong\\s+with\\s+(?:this|the)\\s+(?:code|program|snippet|loop|function))\\b|اكتشف\\s+(?:الخطأ|الأخطاء)|(?:صحح|أصلح|اصلح)\\s+(?:هذا\\s+)?(?:الكود|البرنامج|الخطأ)|تصحيح\\s+(?:الكود|البرنامج|الخطأ))", RegexOption.IGNORE_CASE)
        private val TRACE_INTENT_REGEX = Regex("(?:\\b(?:output\\s+of|printed\\s+output|what\\s+(?:is|will\\s+be)\\s+the\\s+(?:printed\\s+)?output|find\\s+the\\s+output|determine\\s+the\\s+output|show\\s+the\\s+output|trace\\s+(?:the\\s+)?(?:[a-z0-9+#.-]+\\s+)?(?:code|program|script|function|loop|execution)|predict\\s+(?:the\\s+)?(?:execution\\s+)?output|dry\\s+run|what\\s+does\\s+(?:this|the)\\s+(?:code|program|snippet|loop|function)\\s+(?:print|output|return))\\b|ما\\s+(?:هو|هي)\\s+(?:ناتج|مخرجات)\\s+(?:تنفيذ\\s+)?(?:هذا\\s+)?(?:الكود|البرنامج)?|تتبع\\s+(?:تنفيذ\\s+)?(?:الكود|البرنامج)|حدد\\s+(?:المخرجات|الناتج))", RegexOption.IGNORE_CASE)
        private val TRACE_EXPLICIT_CODE_REGEX = Regex("(?:\\b(?:code|program|script|function|loop)\\b|الكود|البرنامج)", RegexOption.IGNORE_CASE)
        private val IMPL_INTENT_REGEX = Regex("(?:\\b(?:write\\s+(?:a\\s+|an\\s+|the\\s+)?(?:complete\\s+)?(?:[a-z0-9+#_.-]+\\s+){0,2}(?:program|class|function|method|code|script|interface|struct)|implement\\s+(?:a|an|the)?|(?:create|design|build)\\s+(?:a\\s+|an\\s+)?(?:[a-z0-9+#_.-]+\\s+){0,2}(?:program|code|class|function|method|script|interface|struct)|(?:complete|finish|fill\\s+in)\\s+(?:the\\s+)?(?:missing\\s+|broken\\s+|this\\s+)?(?:[a-z0-9+#_.-]+\\s+){0,2}(?:code|program|class|function|method)|code\\s+in\\s+(?:java|c\\+\\+|python|kotlin))\\b|اكتب\\s+(?:برنامج|كود|كلاس|دالة|صنف)|أنشئ\\s+(?:كلاس|صنف|برنامج|دالة)|صمم\\s+(?:كلاس|صنف|برنامج)|(?:أكمل|اكمل)\\s+(?:ال)?(?:كود|برنامج|دالة|كلاس))", RegexOption.IGNORE_CASE)
        private val PROOF_INTENT_REGEX = Regex("\\b(?:prove\\s+that|show\\s+that|derive\\s+(?:the\\s+)?(?:formula|equation)|by\\s+mathematical\\s+induction|أثبت\\s+أن|برهن)\\b", RegexOption.IGNORE_CASE)
        private val CALC_INTENT_REGEX = Regex("\\b(?:calculate|compute|evaluate|solve|maximize|minimize|find\\s+(?:the\\s+)?(?:value|current|voltage|velocity|acceleration|mean|variance|probability|shortest|area|sum|total)|احسب|أوجد)\\b", RegexOption.IGNORE_CASE)
        private val DATA_INTENT_REGEX = Regex("\\b(?:from\\s+the\\s+table|analyze\\s+the\\s+data|sample\\s+data|dataset|mean\\s+and\\s+standard\\s+deviation|histogram|regression)\\b", RegexOption.IGNORE_CASE)
        private val THEORETICAL_CUE_REGEX = Regex("(?:\\b(?:explain|define|what\\s+is|what\\s+are|compare\\s+and\\s+contrast|difference\\s+between|advantages|disadvantages|state\\s+the\\s+principle|illustrate)\\b|اشرح|عرف|عرّف|وضح|ناقش|ما\\s+هو|ما\\s+هي|قارن|مثال\\s+توضيحي)", RegexOption.IGNORE_CASE)
        private val VAGUE_MISSING_INFO_REGEX = Regex("\\b(?:diagram\\s+not\\s+shown|missing\\s+value|see\\s+missing|cropped|cut\\s+off|\\[unreadable\\]|unknown\\s+parameters?)\\b", RegexOption.IGNORE_CASE)
        private val VAGUE_NO_VALUES_REGEX = Regex("\\b(?:find\\s+the\\s+value|compute\\s+the\\s+result|solve\\s+using\\s+the\\s+given|as\\s+shown\\s+in\\s+the\\s+missing)\\b", RegexOption.IGNORE_CASE)
        private val PARTIAL_SOLVE_POSSIBLE_REGEX = Regex("\\b(?:partial|remaining\\s+rows?|other\\s+parts?|for\\s+row\\s+1)\\b", RegexOption.IGNORE_CASE)
    }
}
