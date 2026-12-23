package com.example.domains

import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.CapabilityIds
import com.example.orchestrator.ProblemUnderstanding
import com.example.tools.NumericalComputationTool
import com.example.tools.ToolAvailability
import com.example.tools.ToolIds
import java.util.Locale

class StatisticsProbabilityIntelligenceEngine : DomainIntelligenceEngine {

    override val engineId = DomainEngineIds.STATISTICS_PROBABILITY
    override val displayName = "Statistics & Probability Intelligence Engine"
    override val supportedDomains = setOf(AcademicDomain.STATISTICS, AcademicDomain.PROBABILITY)

    override fun evaluateRelevance(understanding: ProblemUnderstanding): DomainEngineEvaluation? {
        if (!understanding.isInformationSufficient) return null
        val lower = understanding.originalStatement.lowercase(Locale.ROOT)
        val topics = detectSubdisciplines(lower)
        val matchesDomain = understanding.primaryDomain in supportedDomains ||
            understanding.secondaryDomains.any { it in supportedDomains }
        if (!matchesDomain && topics.isEmpty()) return null

        val targetDomain = when {
            understanding.primaryDomain == AcademicDomain.PROBABILITY -> AcademicDomain.PROBABILITY
            understanding.primaryDomain == AcademicDomain.STATISTICS -> AcademicDomain.STATISTICS
            "probability" in topics && "descriptive_stats" !in topics -> AcademicDomain.PROBABILITY
            else -> AcademicDomain.STATISTICS
        }
        val score = (if (understanding.primaryDomain in supportedDomains) 0.72 else 0.42) +
            (topics.size * 0.10).coerceAtMost(0.28)
        return DomainEngineEvaluation(
            engineId = engineId,
            domain = targetDomain,
            relevanceScore = score.coerceIn(0.0, 1.0),
            confidence = if (score >= 0.75) DomainConfidenceLevel.HIGH else DomainConfidenceLevel.MEDIUM,
            reason = "Detected statistical/probabilistic concepts (${topics.ifEmpty { listOf("general_stats") }.joinToString(", ")}).",
            isPrimaryCandidate = understanding.primaryDomain in supportedDomains,
        )
    }

    override fun analyze(understanding: ProblemUnderstanding): DomainAnalysisResult {
        val text = understanding.originalStatement
        val lower = text.lowercase(Locale.ROOT)
        val topics = detectSubdisciplines(lower).ifEmpty { listOf("descriptive_stats") }
        val isProbability = understanding.primaryDomain == AcademicDomain.PROBABILITY ||
            ("probability" in topics && "descriptive_stats" !in topics && "hypothesis_testing" !in topics)
        val primaryDomain = if (isProbability) AcademicDomain.PROBABILITY else AcademicDomain.STATISTICS

        val mentionsSample = Regex("\\bsample\\b").containsMatchIn(lower)
        val mentionsPopulation = Regex("\\bpopulation\\b").containsMatchIn(lower)
        val varianceAmbiguous = ("variance" in lower || "standard deviation" in lower) && !mentionsSample && !mentionsPopulation

        val missing = buildList {
            if ("hypothesis_testing" in topics && !Regex("\\b(?:alpha|α|significance\\s+level|0\\.05|0\\.01|0\\.10)\\b").containsMatchIn(lower)) {
                add("Significance level (alpha) not explicitly provided for hypothesis testing.")
            }
            if ("hypothesis_testing" in topics && !Regex("\\b(?:n\\s*=|sample\\s+size)\\b").containsMatchIn(lower)) {
                add("Sample size (n) missing; cannot select z-test vs t-test reliably.")
            }
            if ("confidence_interval" in topics && !Regex("\\b(?:90%|95%|99%|confidence\\s+level)\\b").containsMatchIn(lower)) {
                add("Confidence level missing for confidence interval computation.")
            }
            if ("probability_distribution" in topics && !Regex("\\b(?:binomial|poisson|normal|gaussian|exponential|uniform|geometric)\\b").containsMatchIn(lower)) {
                add("Specific probability distribution family not stated; do not assume a distribution without evidence.")
            }
        }

        val ambiguities = buildList {
            if (varianceAmbiguous) {
                add("Variance/standard deviation does not specify sample (n-1) vs population (n) denominator.")
            }
        }

        val laws = buildList {
            if ("descriptive_stats" in topics) add("mean = sum(x_i)/n; s^2 = sum((x_i - mean)^2)/(n-1); sigma^2 = sum((x_i - mu)^2)/N")
            if ("conditional_probability" in topics) add("P(A|B) = P(A ∩ B) / P(B); Bayes' Theorem: P(A|B) = P(B|A)P(A)/P(B)")
            if ("expected_value" in topics) add("E[X] = sum(x * P(X=x)); Var(X) = E[X^2] - (E[X])^2")
            if ("correlation_regression" in topics) add("r = Cov(X,Y)/(s_X * s_Y); y_hat = b0 + b1*x")
            if ("model_metrics" in topics) add("Accuracy, Precision = TP/(TP+FP), Recall = TP/(TP+FN), F1 = 2PR/(P+R)")
            if (isEmpty()) add("Kolmogorov probability axioms: 0 <= P(E) <= 1 and sum P = 1")
        }

        val methodologies = buildList {
            if ("descriptive_stats" in topics) {
                add(
                    CandidateMethodology(
                        methodId = "stats_descriptive_numerical",
                        name = "Deterministic Sample/Population Summary Computation",
                        description = "Computes count, sum, mean, median, min, max, sample/population variance and std dev.",
                        applicableConditions = listOf("Numeric dataset or table column provided"),
                        requiredInputs = listOf("Numeric values list", "Sample vs population flag"),
                        expectedOutputs = listOf("Summary statistics with explicit denominator choice"),
                        preconditions = listOf("n >= 1 (n >= 2 for sample variance)"),
                        limitations = listOf("Does not infer missing/unreadable table cells"),
                        requiredCapabilitiesOrTools = listOf(CapabilityIds.STATISTICS_ANALYSIS, ToolIds.NUMERICAL_COMPUTATION),
                        verificationStrategy = "Verify min <= median, mean <= max and non-negative variance.",
                        suitabilityScore = 0.93,
                        selected = true,
                        decisionReason = "Supported natively by Phase 5 NumericalComputationTool descriptive_stats operation.",
                    )
                )
            }
            if ("conditional_probability" in topics || "probability" in topics) {
                add(
                    CandidateMethodology(
                        methodId = "prob_bayes_axiom_setup",
                        name = "Axiomatic & Conditional Probability Evaluation",
                        description = "Tracks sample space, independence assumptions, joint/marginal probabilities, and Bayes updates.",
                        applicableConditions = listOf("Event probabilities or contingency counts provided"),
                        requiredInputs = listOf("Prior/joint/conditional probabilities"),
                        expectedOutputs = listOf("Posterior or target event probability in [0, 1]"),
                        preconditions = listOf("Conditioning event has non-zero probability"),
                        limitations = listOf("Must not assume independence unless explicitly stated"),
                        requiredCapabilitiesOrTools = listOf(CapabilityIds.STATISTICS_ANALYSIS, ToolIds.NUMERICAL_COMPUTATION),
                        verificationStrategy = "Assert 0 <= P <= 1 and mutually exclusive partition sums to 1.",
                        suitabilityScore = 0.90,
                        selected = true,
                        decisionReason = "Prevents base-rate fallacy and invalid independence assumptions.",
                    )
                )
            }
            if ("hypothesis_testing" in topics || "confidence_interval" in topics) {
                add(
                    CandidateMethodology(
                        methodId = "stats_inferential_test",
                        name = "Hypothesis Test / Interval Estimation Setup",
                        description = "Defines H0/H1, checks test preconditions (n, normality, known sigma), and computes test statistic.",
                        applicableConditions = listOf("Inferential question with sample parameters and alpha/confidence level"),
                        requiredInputs = listOf("Sample mean/proportion", "n", "sigma or s", "alpha or confidence level"),
                        expectedOutputs = listOf("Test statistic, critical value/p-value reasoning, decision"),
                        preconditions = listOf("Random sampling and distribution assumptions stated"),
                        limitations = listOf("Cannot pick z vs t or distribution without explicit inputs"),
                        requiredCapabilitiesOrTools = listOf(CapabilityIds.STATISTICS_ANALYSIS, ToolIds.NUMERICAL_COMPUTATION),
                        verificationStrategy = "Verify tail direction (one-sided vs two-sided) and interval containment.",
                        suitabilityScore = if (missing.isEmpty()) 0.88 else 0.55,
                        selected = missing.isEmpty(),
                        decisionReason = if (missing.isEmpty()) "All inferential inputs identified." else "Deferred pending missing sample/alpha/distribution parameters.",
                    )
                )
            }
        }

        val verifications = listOf(
            DomainVerificationRequirement(
                checkId = "stats_chk_bounds",
                title = "Probability & Variance Validity Check",
                requiredCapabilityOrValidator = CapabilityIds.STATISTICS_ANALYSIS,
                mandatory = true,
                rationale = "Ensure probabilities stay in [0, 1], correlations in [-1, 1], variances >= 0, and denominators match sample vs population.",
                avoidsFalseClaim = "Catches invalid negative variances or probabilities > 1.",
            ),
            DomainVerificationRequirement(
                checkId = "stats_chk_numerical",
                title = "Numerical Estimator Verification",
                requiredCapabilityOrValidator = ToolIds.NUMERICAL_COMPUTATION,
                mandatory = true,
                rationale = "Verify arithmetic computation of estimators directly via Phase 5 engine.",
                avoidsFalseClaim = "Eliminates manual mean/SD calculation drift.",
            ),
        )

        return DomainAnalysisResult(
            engineId = engineId,
            domain = primaryDomain,
            subdisciplines = topics,
            confidence = if (missing.isEmpty() && ambiguities.isEmpty()) DomainConfidenceLevel.HIGH else DomainConfidenceLevel.MEDIUM,
            confidenceScore = if (missing.isEmpty() && ambiguities.isEmpty()) 0.88 else 0.66,
            taskIntent = understanding.taskIntent,
            relevantConcepts = topics.map { it.replace('_', ' ') },
            requiredFacts = listOf("Observed values or event probabilities", "Sample vs population designation"),
            knownQuantities = understanding.knownData.map { DomainQuantity(it.name, it.value, it.unit, false, it.source) },
            unknownQuantities = understanding.unknowns.map { DomainQuantity(it, isUnknown = true) },
            unitChecks = emptyList(),
            constraints = understanding.constraints,
            assumptions = listOf(
                DomainAssumption(
                    id = "stats_sample_vs_pop",
                    statement = if (mentionsPopulation && !mentionsSample) "Treat data as population (denominator N)." else "Treat data as sample (denominator n-1) unless stated as population.",
                    sourceEngineId = engineId,
                    category = "variance_denominator",
                    isConflictSensitive = true,
                )
            ),
            applicableLawsOrFormulas = laws,
            candidateMethodologies = methodologies,
            stepBlueprints = listOf(
                DomainStepBlueprint(1, "Validate Data & Assumptions", "Verify sample size, missing values, and sample vs population definition.", expectedOutput = "validated_dataset"),
                DomainStepBlueprint(2, "Compute Estimators / Probabilities", "Evaluate required metrics via Phase 5 numerical computation.", dependsOnOrders = listOf(1), expectedOutput = "statistical_values"),
                DomainStepBlueprint(3, "Check Validity Bounds", "Confirm probability/correlation/variance bounds and interpret clearly.", dependsOnOrders = listOf(2), expectedOutput = "verified_statistical_summary"),
            ),
            missingInformation = missing,
            ambiguities = ambiguities,
            edgeCases = listOf("Division by zero when n = 1 for sample variance", "Conditioning on zero-probability event", "Outliers skewing mean vs median"),
            recommendedTools = listOf(
                RecommendedToolRef(
                    toolId = ToolIds.NUMERICAL_COMPUTATION,
                    operationHint = if ("descriptive_stats" in topics) NumericalComputationTool.OP_DESCRIPTIVE_STATS else NumericalComputationTool.OP_EVALUATE_EXPRESSION,
                    required = true,
                    expectedAvailability = ToolAvailability.AVAILABLE,
                    rationale = "Execute exact descriptive statistics or probability arithmetic.",
                )
            ),
            verificationRequirements = verifications,
            unsupportedOrUncertainConditions = if (missing.isNotEmpty()) {
                listOf("Inferential distribution or test choice cannot be finalized without missing parameters.")
            } else {
                emptyList()
            },
            domainSpecificMetadata = mapOf(
                "mentionsSample" to mentionsSample.toString(),
                "mentionsPopulation" to mentionsPopulation.toString(),
                "varianceAmbiguous" to varianceAmbiguous.toString(),
            ),
        )
    }

    private fun detectSubdisciplines(lower: String): List<String> = buildList {
        if (Regex("\\b(?:mean|median|mode|variance|standard\\s+deviation|quartile|interquartile|histogram|sample\\s+data)\\b").containsMatchIn(lower)) add("descriptive_stats")
        if (Regex("(?:\\b(?:bayes|conditional\\s+probability)\\b|p\\s*\\([^)]*\\|[^)]*\\)|\\bgiven\\s+that.*probability\\b)").containsMatchIn(lower)) add("conditional_probability")
        if (Regex("\\b(?:probability|independent\\s+events|mutually\\s+exclusive|event)\\b").containsMatchIn(lower)) add("probability")
        if (Regex("(?:\\b(?:expected\\s+value|random\\s+variable)\\b|\\be\\s*\\[x\\]|\\bvar\\s*\\(x\\))").containsMatchIn(lower)) add("expected_value")
        if (Regex("\\b(?:distribution|binomial|poisson|normal\\s+distribution|gaussian|pdf|cdf|z-score)\\b").containsMatchIn(lower)) add("probability_distribution")
        if (Regex("\\b(?:hypothesis\\s+test|p-value|null\\s+hypothesis|t-test|z-test|anova|chi-square|significance\\s+level)\\b").containsMatchIn(lower)) add("hypothesis_testing")
        if (Regex("\\b(?:confidence\\s+interval|margin\\s+of\\s+error|estimator)\\b").containsMatchIn(lower)) add("confidence_interval")
        if (Regex("\\b(?:correlation|regression|r-squared|least\\s+squares|slope\\s+estimator)\\b").containsMatchIn(lower)) add("correlation_regression")
        if (Regex("\\b(?:precision|recall|f1[-\\s]?score|confusion\\s+matrix|roc|auc|accuracy)\\b").containsMatchIn(lower)) add("model_metrics")
    }
}
