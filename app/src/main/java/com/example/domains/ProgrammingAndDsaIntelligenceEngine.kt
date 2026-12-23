package com.example.domains

import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.CapabilityIds
import com.example.orchestrator.ProblemUnderstanding
import com.example.orchestrator.TaskIntent
import com.example.tools.ToolAvailability
import com.example.tools.ToolIds
import java.util.Locale

class ProgrammingAndDsaIntelligenceEngine : DomainIntelligenceEngine {

    override val engineId = DomainEngineIds.PROGRAMMING_DSA
    override val displayName = "Programming & Data Structures Intelligence Engine"
    override val supportedDomains = setOf(
        AcademicDomain.CPP,
        AcademicDomain.JAVA,
        AcademicDomain.PYTHON,
        AcademicDomain.DATA_STRUCTURES_ALGORITHMS,
    )

    override fun evaluateRelevance(understanding: ProblemUnderstanding): DomainEngineEvaluation? {
        if (!understanding.isInformationSufficient) return null
        val lower = understanding.originalStatement.lowercase(Locale.ROOT)
        val detectedLang = detectLanguage(lower)
        val dsaTopics = detectTopics(lower)
        val matchesDomain = understanding.primaryDomain in supportedDomains ||
            understanding.secondaryDomains.any { it in supportedDomains } ||
            understanding.taskIntent in setOf(
                TaskIntent.PROGRAMMING_IMPLEMENTATION,
                TaskIntent.PROGRAMMING_DEBUGGING,
                TaskIntent.OUTPUT_TRACING,
            )
        if (!matchesDomain && detectedLang == "unknown" && dsaTopics.isEmpty()) return null

        val mappedDomain = when (detectedLang) {
            "cpp" -> AcademicDomain.CPP
            "java" -> AcademicDomain.JAVA
            "python" -> AcademicDomain.PYTHON
            else -> if (understanding.primaryDomain in supportedDomains) {
                understanding.primaryDomain
            } else {
                AcademicDomain.DATA_STRUCTURES_ALGORITHMS
            }
        }
        val score = (if (understanding.primaryDomain in supportedDomains) 0.78 else 0.45) +
            (if (detectedLang != "unknown") 0.12 else 0.0) +
            (dsaTopics.size * 0.05).coerceAtMost(0.15)
        return DomainEngineEvaluation(
            engineId = engineId,
            domain = mappedDomain,
            relevanceScore = score.coerceIn(0.0, 1.0),
            confidence = if (detectedLang != "unknown" || understanding.primaryDomain in supportedDomains) {
                DomainConfidenceLevel.HIGH
            } else {
                DomainConfidenceLevel.MEDIUM
            },
            reason = "Detected programming/DSA task (language=$detectedLang, topics=${dsaTopics.ifEmpty { listOf("general_programming") }.joinToString(", ")}).",
            isPrimaryCandidate = understanding.primaryDomain in supportedDomains,
        )
    }

    override fun analyze(understanding: ProblemUnderstanding): DomainAnalysisResult {
        val lower = understanding.originalStatement.lowercase(Locale.ROOT)
        val language = detectLanguage(lower)
        val topics = detectTopics(lower).ifEmpty { listOf("programming_fundamentals") }
        val domain = when (language) {
            "cpp" -> AcademicDomain.CPP
            "java" -> AcademicDomain.JAVA
            "python" -> AcademicDomain.PYTHON
            else -> if (understanding.primaryDomain in supportedDomains) understanding.primaryDomain else AcademicDomain.DATA_STRUCTURES_ALGORITHMS
        }

        val isDebugging = understanding.taskIntent == TaskIntent.PROGRAMMING_DEBUGGING
        val isTracing = understanding.taskIntent == TaskIntent.OUTPUT_TRACING
        val isTheory = understanding.taskIntent == TaskIntent.CONCEPTUAL_EXPLANATION
        val explicitlyRequestsExecution = Regex("\\b(?:compile\\s+and\\s+run|execute|runtime\\s+output|run\\s+tests?)\\b").containsMatchIn(lower)
        val needsExecTool = isDebugging || explicitlyRequestsExecution

        val missing = buildList {
            if (!isTheory && language == "unknown" && understanding.artifacts.codeSnippets.isEmpty()) {
                add("Target programming language is not specified.")
            }
            if ((isDebugging || isTracing) && understanding.artifacts.codeSnippets.isEmpty()) {
                add("Source code snippet required for debugging/output tracing is missing or unreadable.")
            }
        }

        val edgeCases = buildList {
            if ("arrays_strings" in topics || "sorting_searching" in topics) {
                add("Empty input, single element, duplicate values, and boundary indices")
            }
            if ("linked_list" in topics || "trees_graphs" in topics) {
                add("Null/empty root or head, cycles, disconnected components")
            }
            if ("recursion" in topics) add("Base-case termination and stack-overflow depth limits")
            if ("oop" in topics) add("Encapsulation, constructors, null checks, and method signatures")
            if (isEmpty()) add("Invalid/boundary inputs, off-by-one loops, and null/zero guards")
        }

        val methodologies = buildList {
            when {
                isTracing -> add(
                    CandidateMethodology(
                        methodId = "prog_static_state_trace",
                        name = "Deterministic Variable & Control-Flow State Trace",
                        description = "Traces variable values line-by-line across branches and loops without invoking a compiler.",
                        applicableConditions = listOf("Output-trace question with visible code"),
                        requiredInputs = listOf("Complete source snippet"),
                        expectedOutputs = listOf("Stepwise state table", "Predicted stdout"),
                        preconditions = listOf("All referenced inputs/constants visible"),
                        limitations = listOf("Static trace only; runtime sandbox execution is NOT_AVAILABLE"),
                        requiredCapabilitiesOrTools = listOf(CapabilityIds.PROGRAMMING_ANALYSIS, CapabilityIds.LOGICAL_REASONING),
                        verificationStrategy = "Cross-check loop bounds and final print statements via ProgrammingSolutionValidator.",
                        suitabilityScore = 0.94,
                        selected = true,
                        decisionReason = "Output tracing does not require code execution sandbox.",
                    )
                )
                isDebugging -> add(
                    CandidateMethodology(
                        methodId = "prog_defect_diagnosis_patch",
                        name = "Static Defect Diagnosis & Targeted Patch",
                        description = "Pinpoints syntax/type/memory/logic errors and emits corrected complete code.",
                        applicableConditions = listOf("Buggy code snippet provided"),
                        requiredInputs = listOf("Source snippet and symptom/expected behavior"),
                        expectedOutputs = listOf("Root-cause explanation", "Corrected code"),
                        preconditions = listOf("Code snippet readable"),
                        limitations = listOf("Code cannot be compiled/executed locally (CodeExecutionTool is NOT_AVAILABLE)."),
                        requiredCapabilitiesOrTools = listOf(CapabilityIds.PROGRAMMING_ANALYSIS, ToolIds.CODE_EXECUTION),
                        verificationStrategy = "Run static structural check via ProgrammingSolutionValidator; explicitly note no runtime compile/execution occurred.",
                        suitabilityScore = 0.92,
                        selected = true,
                        decisionReason = "Fixes defect structurally while remaining honest about missing sandbox.",
                    )
                )
                isTheory -> add(
                    CandidateMethodology(
                        methodId = "prog_conceptual_explanation",
                        name = "Structured CS/Programming Explanation",
                        description = "Explains language/DSA principle, complexity trade-offs, and concise pseudocode only if helpful.",
                        applicableConditions = listOf("Conceptual definition/comparison question"),
                        requiredInputs = listOf("Concept prompt"),
                        expectedOutputs = listOf("Clear explanation"),
                        preconditions = listOf("None"),
                        limitations = listOf("No code execution required"),
                        requiredCapabilitiesOrTools = listOf(CapabilityIds.DIRECT_REASONING),
                        verificationStrategy = "Ensure explanation matches requested concepts accurately.",
                        suitabilityScore = 0.90,
                        selected = true,
                        decisionReason = "Avoids unnecessary code validation on pure theory prompts.",
                    )
                )
                else -> add(
                    CandidateMethodology(
                        methodId = "prog_complete_implementation",
                        name = "Requirement-Mapped Complete Code Synthesis",
                        description = "Extracts every requested class, attribute, method, constructor, table row, and driver main() into compilable target-language code.",
                        applicableConditions = listOf("Implementation prompt requesting code/class/function"),
                        requiredInputs = listOf("Language", "Class/method specs", "Data table rows if any"),
                        expectedOutputs = listOf("Complete target-language implementation", "Complexity notes if applicable"),
                        preconditions = listOf("Requirements unambiguous"),
                        limitations = listOf("Static structural verification only; no local compiler sandbox."),
                        requiredCapabilitiesOrTools = listOf(CapabilityIds.PROGRAMMING_ANALYSIS),
                        verificationStrategy = "Verify language compliance, required signatures, and driver presence via Phase 2 ProgrammingSolutionValidator.",
                        suitabilityScore = 0.93,
                        selected = true,
                        decisionReason = "Directly prevents prose-only answers for coding tasks.",
                    )
                )
            }
        }

        val tools = buildList {
            if (needsExecTool) {
                add(
                    RecommendedToolRef(
                        toolId = ToolIds.CODE_EXECUTION,
                        operationHint = "compile_and_run",
                        required = false,
                        expectedAvailability = ToolAvailability.NOT_AVAILABLE,
                        rationale = "Code execution sandbox is NOT_AVAILABLE; static analysis must never be labeled as execution.",
                    )
                )
            }
        }

        val verifications = buildList {
            if (!isTheory) {
                add(
                    DomainVerificationRequirement(
                        checkId = "prog_chk_phase2_validator",
                        title = "Phase 2 ProgrammingSolutionValidator Structural Check",
                        requiredCapabilityOrValidator = CapabilityIds.PROGRAMMING_ANALYSIS,
                        mandatory = true,
                        rationale = "Verify requested language, classes, methods, constructors, main(), and table row preservation.",
                        avoidsFalseClaim = "Distinguishes structural inspection from actual compiled/runtime verification.",
                    )
                )
            }
            if (needsExecTool) {
                add(
                    DomainVerificationRequirement(
                        checkId = "prog_chk_exec_honesty",
                        title = "Sandbox Execution Availability Gate",
                        requiredCapabilityOrValidator = ToolIds.CODE_EXECUTION,
                        mandatory = false,
                        rationale = "Report CodeExecutionTool as NOT_AVAILABLE instead of claiming code ran.",
                        avoidsFalseClaim = "Blocks false 'compiled & passed' claims on Android.",
                    )
                )
            }
        }

        return DomainAnalysisResult(
            engineId = engineId,
            domain = domain,
            subdisciplines = topics,
            confidence = if (missing.isEmpty()) DomainConfidenceLevel.HIGH else DomainConfidenceLevel.MEDIUM,
            confidenceScore = if (missing.isEmpty()) 0.89 else 0.65,
            taskIntent = understanding.taskIntent,
            relevantConcepts = topics.map { it.replace('_', ' ') },
            requiredFacts = listOf("Target language", "Explicit functional requirements", "Expected input/output contract"),
            knownQuantities = understanding.knownData.map { DomainQuantity(it.name, it.value, it.unit, false, it.source) },
            unknownQuantities = understanding.unknowns.map { DomainQuantity(it, isUnknown = true) },
            unitChecks = emptyList(),
            constraints = understanding.constraints,
            assumptions = listOf(
                DomainAssumption(
                    id = "prog_target_lang",
                    statement = "Target language: ${if (language == "unknown") "unspecified" else language}.",
                    sourceEngineId = engineId,
                    category = "programming_language",
                    isConflictSensitive = true,
                )
            ),
            applicableLawsOrFormulas = listOf(
                if ("complexity_analysis" in topics) "Asymptotic bounds: O(1), O(log n), O(n), O(n log n), O(n^2)"
                else "Language type/syntax rules and invariant-preserving control flow"
            ),
            candidateMethodologies = methodologies,
            stepBlueprints = listOf(
                DomainStepBlueprint(1, "Extract Language & Contract", "Identify language ($language), classes/functions, and edge cases.", expectedOutput = "spec_checklist"),
                DomainStepBlueprint(2, "Synthesize / Trace / Debug", "Produce complete code, patch, or deterministic trace table.", dependsOnOrders = listOf(1), expectedOutput = "code_or_trace_artifact"),
                DomainStepBlueprint(3, "Run Static Structural Verification", "Audit completeness via ProgrammingSolutionValidator; flag missing sandbox honestly.", dependsOnOrders = listOf(2), expectedOutput = "structural_validation_report"),
            ),
            missingInformation = missing,
            ambiguities = emptyList(),
            edgeCases = edgeCases,
            recommendedTools = tools,
            verificationRequirements = verifications,
            unsupportedOrUncertainConditions = if (needsExecTool) {
                listOf("Arbitrary code compilation/execution is NOT_AVAILABLE inside Android (no isolated backend sandbox).")
            } else {
                emptyList()
            },
            domainSpecificMetadata = mapOf(
                "detectedLanguage" to language,
                "executionRequested" to needsExecTool.toString(),
            ),
        )
    }

    private fun detectLanguage(lower: String): String = when {
        Regex("(?:(?<!\\w)c\\+\\+(?!\\w)|\\b(?:cpp|iostream|nullptr)\\b|std::)").containsMatchIn(lower) -> "cpp"
        Regex("\\b(?:java|system\\.out|public\\s+static\\s+void\\s+main|arraylist)\\b").containsMatchIn(lower) -> "java"
        Regex("\\b(?:python|def\\s+\\w+|__init__|elif)\\b|print\\(").containsMatchIn(lower) -> "python"
        Regex("\\b(?:kotlin|fun\\s+\\w+|val\\s+\\w+|data\\s+class)\\b").containsMatchIn(lower) -> "kotlin"
        Regex("(?:(?<!\\w)c#(?!\\w)|\\b(?:csharp|console\\.writeline)\\b)").containsMatchIn(lower) -> "csharp"
        else -> "unknown"
    }

    private fun detectTopics(lower: String): List<String> = buildList {
        if (Regex("\\b(?:class|object|oop|inheritance|polymorphism|encapsulation|constructor|getter|setter|interface)\\b").containsMatchIn(lower)) add("oop")
        if (Regex("\\b(?:array|string|substring|two[-\\s]?pointer|sliding\\s+window)\\b").containsMatchIn(lower)) add("arrays_strings")
        if (Regex("\\b(?:linked\\s+list|node\\s+next|doubly\\s+linked)\\b").containsMatchIn(lower)) add("linked_list")
        if (Regex("\\b(?:stack|queue|lifo|fifo|priority\\s+queue|heap)\\b").containsMatchIn(lower)) add("stacks_queues")
        if (Regex("\\b(?:tree|bst|avl|binary\\s+tree|graph|bfs|dfs|dijkstra|adjacency)\\b").containsMatchIn(lower)) add("trees_graphs")
        if (Regex("\\b(?:sort|quicksort|mergesort|bubblesort|binary\\s+search|searching)\\b").containsMatchIn(lower)) add("sorting_searching")
        if (Regex("\\b(?:recursion|recursive|base\\s+case|backtrack)\\b").containsMatchIn(lower)) add("recursion")
        if (Regex("\\b(?:big-?o|time\\s+complexity|space\\s+complexity|asymptotic|o\\(n)\\b").containsMatchIn(lower)) add("complexity_analysis")
        if (Regex("\\b(?:debug|bug|crash|error|fix)\\b").containsMatchIn(lower)) add("debugging")
        if (Regex("\\b(?:trace|output|print|dry\\s+run)\\b").containsMatchIn(lower)) add("output_tracing")
    }
}
