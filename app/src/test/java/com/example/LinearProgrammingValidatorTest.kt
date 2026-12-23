package com.example

import android.graphics.Bitmap
import com.example.ai.CandidatePointInput
import com.example.ai.CandidatePointRole
import com.example.ai.ConstraintRelation
import com.example.ai.GeminiPaperSolver
import com.example.ai.LinearConstraint
import com.example.ai.LinearObjective
import com.example.ai.LinearProgrammingProblemSpec
import com.example.ai.LinearProgrammingValidator
import com.example.ai.LpProblemKind
import com.example.ai.MathValidationStatus
import com.example.ai.ObjectiveSense
import com.example.ai.PointClassification
import com.example.ai.SolverAttemptMode
import com.example.ai.SolverStreamOutcome
import com.example.data.PreferredLanguage
import com.example.data.SolvedQuestion
import com.example.ui.solution.AdaptiveSolutionParser
import com.example.ui.solution.SolutionBlock
import com.google.firebase.ai.type.FinishReason
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LinearProgrammingValidatorTest {

    private fun testBitmap(): Bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)

    /**
     * Standard multi-constraint LP:
     * Maximize Z = 3x + 5y
     * s.t. x <= 4, 2y <= 12, 3x + 2y <= 18, x >= 0, y >= 0
     * Optimal vertex: (2, 6), Z = 36.
     */
    private fun wyndorConstraints() = listOf(
        LinearConstraint("C1", mapOf("x" to 1.0), ConstraintRelation.LE, 4.0),
        LinearConstraint("C2", mapOf("y" to 2.0), ConstraintRelation.LE, 12.0),
        LinearConstraint("C3", mapOf("x" to 3.0, "y" to 2.0), ConstraintRelation.LE, 18.0),
    )

    private fun wyndorObjective() = LinearObjective(
        sense = ObjectiveSense.MAXIMIZE,
        coefficients = mapOf("x" to 3.0, "y" to 5.0),
    )

    // 1. Known optimal Linear Programming problem + multi-constraint & Minimization LP
    @Test
    fun knownOptimalLp_maxAndMinWithMultipleConstraints_verifiedOptimal() {
        val maxSpec = LinearProgrammingProblemSpec(
            kind = LpProblemKind.GRAPHICAL_METHOD,
            objective = wyndorObjective(),
            constraints = wyndorConstraints(),
            nonNegativeVariables = setOf("x", "y"),
            candidatePoints = listOf(
                CandidatePointInput("A", mapOf("x" to 0.0, "y" to 0.0), CandidatePointRole.CORNER, reportedObjective = 0.0),
                CandidatePointInput("B", mapOf("x" to 4.0, "y" to 0.0), CandidatePointRole.CORNER, reportedObjective = 12.0),
                CandidatePointInput("C", mapOf("x" to 4.0, "y" to 3.0), CandidatePointRole.CORNER, reportedObjective = 27.0),
                CandidatePointInput("D", mapOf("x" to 2.0, "y" to 6.0), CandidatePointRole.OPTIMAL, reportedObjective = 36.0),
                CandidatePointInput("E", mapOf("x" to 0.0, "y" to 6.0), CandidatePointRole.CORNER, reportedObjective = 30.0),
            ),
            reportedFinalPoint = CandidatePointInput("Optimal", mapOf("x" to 2.0, "y" to 6.0), CandidatePointRole.OPTIMAL, reportedObjective = 36.0),
        )

        val maxResult = LinearProgrammingValidator.validateSpec(maxSpec)
        assertEquals(MathValidationStatus.VERIFIED_OPTIMAL, maxResult.status)
        assertEquals(36.0, maxResult.optimalComputedObjective!!, 1e-6)
        assertEquals(PointClassification.OPTIMAL, maxResult.finalPointEvaluation!!.classification)

        // Minimization LP with >= and <= constraints:
        // Minimize Z = 20x + 10y s.t. x + 2y <= 40, 3x + y >= 30, 4x + 3y >= 60, x>=0, y>=0 -> Optimal (6, 12), Z = 240
        val minSpec = LinearProgrammingProblemSpec(
            kind = LpProblemKind.LINEAR_PROGRAMMING,
            objective = LinearObjective(ObjectiveSense.MINIMIZE, mapOf("x" to 20.0, "y" to 10.0)),
            constraints = listOf(
                LinearConstraint("C1", mapOf("x" to 1.0, "y" to 2.0), ConstraintRelation.LE, 40.0),
                LinearConstraint("C2", mapOf("x" to 3.0, "y" to 1.0), ConstraintRelation.GE, 30.0),
                LinearConstraint("C3", mapOf("x" to 4.0, "y" to 3.0), ConstraintRelation.GE, 60.0),
            ),
            nonNegativeVariables = setOf("x", "y"),
            candidatePoints = listOf(
                CandidatePointInput("V1", mapOf("x" to 6.0, "y" to 12.0), CandidatePointRole.OPTIMAL, reportedObjective = 240.0),
                CandidatePointInput("V2", mapOf("x" to 4.0, "y" to 18.0), CandidatePointRole.CORNER, reportedObjective = 260.0),
                CandidatePointInput("V3", mapOf("x" to 15.0, "y" to 0.0), CandidatePointRole.CORNER, reportedObjective = 300.0),
            ),
            reportedFinalPoint = CandidatePointInput("Optimal", mapOf("x" to 6.0, "y" to 12.0), CandidatePointRole.OPTIMAL, reportedObjective = 240.0),
        )
        val minResult = LinearProgrammingValidator.validateSpec(minSpec)
        assertEquals(MathValidationStatus.VERIFIED_OPTIMAL, minResult.status)
        assertEquals(240.0, minResult.optimalComputedObjective!!, 1e-6)
    }

    // 2. Feasible point classification
    @Test
    fun feasibleInteriorPoint_classifiedAsFeasibleWithNoViolations() {
        val eval = LinearProgrammingValidator.evaluatePoint(
            point = CandidatePointInput("Interior", mapOf("x" to 2.0, "y" to 3.0), reportedObjective = 21.0),
            constraints = wyndorConstraints(),
            nonNegVars = setOf("x", "y"),
            objective = wyndorObjective(),
        )
        assertTrue(eval.isFeasible)
        assertEquals(PointClassification.FEASIBLE, eval.classification)
        assertEquals(21.0, eval.computedObjective!!, 1e-6)
        assertEquals(true, eval.objectiveMatches)
        assertTrue(eval.violatedConstraints.isEmpty())
        assertTrue(eval.violatedNonNegativity.isEmpty())
    }

    // 3. Point violating at least one constraint
    @Test
    fun pointViolatingOneConstraint_markedInfeasibleAndRejectsSolution() {
        val spec = LinearProgrammingProblemSpec(
            kind = LpProblemKind.LINEAR_PROGRAMMING,
            objective = wyndorObjective(),
            constraints = wyndorConstraints(),
            nonNegativeVariables = setOf("x", "y"),
            candidatePoints = listOf(
                CandidatePointInput("Bad", mapOf("x" to 4.0, "y" to 4.0), CandidatePointRole.FEASIBLE, reportedObjective = 32.0, claimedFeasible = true),
            ),
            reportedFinalPoint = CandidatePointInput("BadFinal", mapOf("x" to 4.0, "y" to 4.0), CandidatePointRole.OPTIMAL, reportedObjective = 32.0),
        )

        val result = LinearProgrammingValidator.validateSpec(spec)
        assertEquals(MathValidationStatus.INVALID, result.status)
        val badEval = result.finalPointEvaluation!!
        assertFalse(badEval.isFeasible)
        assertEquals(PointClassification.INFEASIBLE, badEval.classification)
        assertEquals(1, badEval.violatedConstraints.size)
        assertEquals("C3", badEval.violatedConstraints.single().constraintLabel)
        assertEquals(20.0, badEval.violatedConstraints.single().lhsValue, 1e-6)
    }

    // 4. Point violating non-negativity
    @Test
    fun pointViolatingNonNegativity_markedInfeasibleAndRejected() {
        val spec = LinearProgrammingProblemSpec(
            kind = LpProblemKind.LINEAR_PROGRAMMING,
            objective = wyndorObjective(),
            constraints = wyndorConstraints(),
            nonNegativeVariables = setOf("x", "y"),
            candidatePoints = listOf(
                CandidatePointInput("NegX", mapOf("x" to -1.0, "y" to 5.0), CandidatePointRole.FEASIBLE, reportedObjective = 22.0, claimedFeasible = true),
            ),
            reportedFinalPoint = CandidatePointInput("NegFinal", mapOf("x" to -1.0, "y" to 5.0), CandidatePointRole.OPTIMAL, reportedObjective = 22.0),
        )

        val result = LinearProgrammingValidator.validateSpec(spec)
        assertEquals(MathValidationStatus.INVALID, result.status)
        val finalEval = result.finalPointEvaluation!!
        assertFalse(finalEval.isFeasible)
        assertEquals(PointClassification.INFEASIBLE, finalEval.classification)
        assertTrue(finalEval.violatedNonNegativity.any { "x = -1 < 0" in it })
    }

    // 5. Objective Function calculation & mismatch detection
    @Test
    fun objectiveCalculationMismatch_detectedAndRejectedAsInvalid() {
        val spec = LinearProgrammingProblemSpec(
            kind = LpProblemKind.LINEAR_PROGRAMMING,
            objective = wyndorObjective(),
            constraints = wyndorConstraints(),
            nonNegativeVariables = setOf("x", "y"),
            candidatePoints = listOf(
                CandidatePointInput("D", mapOf("x" to 2.0, "y" to 6.0), CandidatePointRole.OPTIMAL, reportedObjective = 42.0),
            ),
            reportedFinalPoint = CandidatePointInput("Optimal", mapOf("x" to 2.0, "y" to 6.0), CandidatePointRole.OPTIMAL, reportedObjective = 42.0),
        )

        val result = LinearProgrammingValidator.validateSpec(spec)
        assertEquals(MathValidationStatus.INVALID, result.status)
        val finalEval = result.finalPointEvaluation!!
        assertEquals(36.0, finalEval.computedObjective!!, 1e-6)
        assertEquals(false, finalEval.objectiveMatches)
        assertTrue(result.issues.any { "mismatch" in it.lowercase() })
    }

    // 6. Simplex edge-adjacent path vs non-adjacent feasible jump
    @Test
    fun simplexPath_distinguishesEdgeAdjacentStepsFromArbitraryFeasibleJump() {
        // Valid edge-adjacent Simplex path: (0,0) [Z=0] -> (0,6) [Z=30] -> (2,6) [Z=36]
        val validSimplex = LinearProgrammingProblemSpec(
            kind = LpProblemKind.SIMPLEX_METHOD,
            objective = wyndorObjective(),
            constraints = wyndorConstraints(),
            nonNegativeVariables = setOf("x", "y"),
            candidatePoints = listOf(
                CandidatePointInput("S0", mapOf("x" to 0.0, "y" to 0.0), CandidatePointRole.SIMPLEX_STEP, stepOrder = 1, reportedObjective = 0.0),
                CandidatePointInput("S1", mapOf("x" to 0.0, "y" to 6.0), CandidatePointRole.SIMPLEX_STEP, stepOrder = 2, reportedObjective = 30.0),
                CandidatePointInput("S2", mapOf("x" to 2.0, "y" to 6.0), CandidatePointRole.SIMPLEX_STEP, stepOrder = 3, reportedObjective = 36.0),
            ),
            reportedFinalPoint = CandidatePointInput("Opt", mapOf("x" to 2.0, "y" to 6.0), CandidatePointRole.OPTIMAL, reportedObjective = 36.0),
        )
        val validRes = LinearProgrammingValidator.validateSpec(validSimplex)
        assertEquals(MathValidationStatus.VERIFIED_OPTIMAL, validRes.status)
        assertTrue(validRes.simplexSummary!!.transitionPathProven)
        assertEquals(PointClassification.EDGE_ADJACENT, validRes.evaluatedPoints[1].classification)
        assertEquals(PointClassification.OPTIMAL, validRes.evaluatedPoints[2].classification)

        // Feasible jump across non-adjacent points (0,0) -> (1,2) -> (2,6) must NOT claim Simplex path is proven
        val nonAdjacentSimplex = validSimplex.copy(
            candidatePoints = listOf(
                CandidatePointInput("S0", mapOf("x" to 0.0, "y" to 0.0), CandidatePointRole.SIMPLEX_STEP, stepOrder = 1, reportedObjective = 0.0),
                CandidatePointInput("InteriorJump", mapOf("x" to 1.0, "y" to 2.0), CandidatePointRole.SIMPLEX_STEP, stepOrder = 2, reportedObjective = 13.0),
                CandidatePointInput("S2", mapOf("x" to 2.0, "y" to 6.0), CandidatePointRole.SIMPLEX_STEP, stepOrder = 3, reportedObjective = 36.0),
            )
        )
        val jumpRes = LinearProgrammingValidator.validateSpec(nonAdjacentSimplex)
        assertFalse("Feasible non-adjacent interior point must NOT prove valid Simplex transition", jumpRes.simplexSummary!!.transitionPathProven)
        assertEquals(MathValidationStatus.UNVERIFIED_INSUFFICIENT_DATA, jumpRes.status)
    }

    // 7. Simplex problem containing an infeasible point + GeminiPaperSolver bounded correction retry
    @Test
    fun simplexWithInfeasibleStep_rejectedAndTriggersBoundedCorrectionInGeminiSolver() = runTest {
        val invalidSimplexJson = """
            {
              "summaryTitle": "Simplex Maximization",
              "subject": "Mathematics",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "Use Simplex to maximize Z = 3x + 5y subject to x <= 4, 2y <= 12, 3x + 2y <= 18, x>=0, y>=0.",
                  "finalAnswer": "(2, 6), Z = 36",
                  "steps": ["Start at (0,0)", "Move to (4,4)", "Reach (2,6)"],
                  "confidenceNote": "",
                  "questionType": "mathematics",
                  "blocks": [
                    { "type": "paragraph", "text": "Simplex steps through (4,4)." }
                  ],
                  "mathVerification": {
                    "problemKind": "simplex_method",
                    "objective": {
                      "sense": "max",
                      "coefficients": [
                        { "variable": "x", "coefficient": 3 },
                        { "variable": "y", "coefficient": 5 }
                      ]
                    },
                    "nonNegativeVariables": ["x", "y"],
                    "constraints": [
                      { "label": "C1", "terms": [{"variable": "x", "coefficient": 1}], "relation": "<=", "rhs": 4 },
                      { "label": "C2", "terms": [{"variable": "y", "coefficient": 2}], "relation": "<=", "rhs": 12 },
                      { "label": "C3", "terms": [{"variable": "x", "coefficient": 3}, {"variable": "y", "coefficient": 2}], "relation": "<=", "rhs": 18 }
                    ],
                    "candidatePoints": [
                      { "label": "S0", "role": "simplex_step", "stepOrder": 1, "coordinates": [{"variable":"x","value":0},{"variable":"y","value":0}], "reportedObjective": 0 },
                      { "label": "S1", "role": "simplex_step", "stepOrder": 2, "coordinates": [{"variable":"x","value":4},{"variable":"y","value":4}], "reportedObjective": 32, "claimedFeasible": true },
                      { "label": "S2", "role": "simplex_step", "stepOrder": 3, "coordinates": [{"variable":"x","value":2},{"variable":"y","value":6}], "reportedObjective": 36 }
                    ],
                    "reportedFinalPoint": {
                      "label": "Optimal",
                      "coordinates": [{"variable":"x","value":2},{"variable":"y","value":6}],
                      "reportedObjective": 36
                    }
                  }
                }
              ]
            }
        """.trimIndent()

        // First verify standalone validator rejects S1 (4,4)
        val parsedInitial = GeminiPaperSolver.parseAndValidateSolutionJson(invalidSimplexJson, "gemini-4-hydrogen")
        assertEquals(MathValidationStatus.INVALID, parsedInitial.validations.single().status)
        assertTrue(parsedInitial.validations.single().simplexSummary!!.hasInfeasibleStep)

        // Now verify GeminiPaperSolver triggers AT MOST 1 correction attempt even if retry stays invalid,
        // and never presents the invalid result as verified.
        val attemptModes = mutableListOf<SolverAttemptMode>()
        val capturedPrompts = mutableListOf<String>()
        val stubbornSolver = GeminiPaperSolver { mode, prompt, _ ->
            attemptModes.add(mode)
            val textContent = prompt.parts.joinToString("\n") { it.toString() }
            capturedPrompts.add(textContent)
            SolverStreamOutcome(
                text = invalidSimplexJson,
                finishReason = FinishReason.STOP,
                modelUsed = mode.modelName,
            )
        }

        val outcome = stubbornSolver.solvePaperImage(testBitmap(), PreferredLanguage.ENGLISH)
        assertTrue(outcome.isSuccess)
        assertEquals(
            listOf(SolverAttemptMode.PRIMARY_ADAPTIVE, SolverAttemptMode.PRIMARY_MATH_CORRECTION),
            attemptModes,
        )
        val finalQ = outcome.getOrThrow().questions.single()
        assertTrue(finalQ.finalAnswer.contains("Math Verification Failed"))
        assertTrue(finalQ.confidenceNote.contains("C3"))
        val blocks = AdaptiveSolutionParser.parse(finalQ.blocksJson).blocks
        assertTrue(blocks.firstOrNull() is SolutionBlock.Callout)
    }

    // 7b. GeminiPaperSolver accepts corrected solution after 1 correction retry
    @Test
    fun geminiSolver_acceptsValidCorrectedSolutionOnRetry() = runTest {
        val badFirstJson = """
            {
              "summaryTitle": "Wyndor LP",
              "subject": "Mathematics",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "Maximize Z = 3x + 5y s.t. x<=4, 2y<=12, 3x+2y<=18, x,y>=0",
                  "finalAnswer": "(4, 4), Z = 32",
                  "steps": ["Evaluate (4,4)"],
                  "confidenceNote": "",
                  "questionType": "mathematics",
                  "mathVerification": {
                    "problemKind": "linear_programming",
                    "objective": {"sense":"max","coefficients":[{"variable":"x","coefficient":3},{"variable":"y","coefficient":5}]},
                    "constraints": [
                      {"label":"C1","terms":[{"variable":"x","coefficient":1}],"relation":"<=","rhs":4},
                      {"label":"C2","terms":[{"variable":"y","coefficient":2}],"relation":"<=","rhs":12},
                      {"label":"C3","terms":[{"variable":"x","coefficient":3},{"variable":"y","coefficient":2}],"relation":"<=","rhs":18}
                    ],
                    "reportedFinalPoint": {"coordinates":[{"variable":"x","value":4},{"variable":"y","value":4}],"reportedObjective":32}
                  }
                }
              ]
            }
        """.trimIndent()

        val correctedJson = """
            {
              "summaryTitle": "Wyndor LP",
              "subject": "Mathematics",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "Maximize Z = 3x + 5y s.t. x<=4, 2y<=12, 3x+2y<=18, x,y>=0",
                  "finalAnswer": "(2, 6), Z = 36",
                  "steps": ["Corner points give maximum at (2, 6) with Z = 36."],
                  "confidenceNote": "",
                  "questionType": "mathematics",
                  "mathVerification": {
                    "problemKind": "linear_programming",
                    "objective": {"sense":"max","coefficients":[{"variable":"x","coefficient":3},{"variable":"y","coefficient":5}]},
                    "constraints": [
                      {"label":"C1","terms":[{"variable":"x","coefficient":1}],"relation":"<=","rhs":4},
                      {"label":"C2","terms":[{"variable":"y","coefficient":2}],"relation":"<=","rhs":12},
                      {"label":"C3","terms":[{"variable":"x","coefficient":3},{"variable":"y","coefficient":2}],"relation":"<=","rhs":18}
                    ],
                    "candidatePoints": [
                      {"label":"D","role":"optimal","coordinates":[{"variable":"x","value":2},{"variable":"y","value":6}],"reportedObjective":36}
                    ],
                    "reportedFinalPoint": {"coordinates":[{"variable":"x","value":2},{"variable":"y","value":6}],"reportedObjective":36}
                  }
                }
              ]
            }
        """.trimIndent()

        val attempts = mutableListOf<SolverAttemptMode>()
        val solver = GeminiPaperSolver { mode, _, _ ->
            attempts.add(mode)
            val json = if (mode == SolverAttemptMode.PRIMARY_ADAPTIVE) badFirstJson else correctedJson
            SolverStreamOutcome(text = json, finishReason = FinishReason.STOP, modelUsed = mode.modelName)
        }

        val res = solver.solvePaperImage(testBitmap(), PreferredLanguage.ENGLISH)
        assertTrue(res.isSuccess)
        assertEquals(listOf(SolverAttemptMode.PRIMARY_ADAPTIVE, SolverAttemptMode.PRIMARY_MATH_CORRECTION), attempts)
        val q = res.getOrThrow().questions.single()
        assertEquals("(2, 6), Z = 36", q.finalAnswer)
        assertFalse(q.finalAnswer.contains("Unverified"))
    }

    // 8. Insufficient data case: explicitly marked unverified, never fabricates replacement solution
    @Test
    fun insufficientDataForVerification_marksUnverifiedWithoutFabricatingSolution() = runTest {
        val incompleteLpJson = """
            {
              "summaryTitle": "Simplex Question",
              "subject": "Mathematics",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "Solve the linear programming problem by Simplex method.",
                  "finalAnswer": "Z = 50",
                  "steps": ["Applied simplex pivots."],
                  "confidenceNote": "",
                  "questionType": "mathematics"
                }
              ]
            }
        """.trimIndent()

        val attempts = mutableListOf<SolverAttemptMode>()
        val solver = GeminiPaperSolver { mode, _, _ ->
            attempts.add(mode)
            SolverStreamOutcome(text = incompleteLpJson, finishReason = FinishReason.STOP, modelUsed = mode.modelName)
        }

        val outcome = solver.solvePaperImage(testBitmap(), PreferredLanguage.ENGLISH)
        assertTrue(outcome.isSuccess)
        // Insufficient data must NOT enter endless retries; marks clearly as Unverified.
        assertEquals(listOf(SolverAttemptMode.PRIMARY_ADAPTIVE), attempts)
        val q = outcome.getOrThrow().questions.single()
        assertTrue(q.finalAnswer.startsWith("[Unverified]"))
        assertTrue(q.finalAnswer.contains("Z = 50"))
        assertTrue(q.confidenceNote.contains("Unverified", ignoreCase = true))
    }

    // 9. Legacy compatibility & schema optionality
    @Test
    fun legacyNonLpAndLegacyTextLpAndSchemaOptionality_remainCompatible() {
        val solver = GeminiPaperSolver()
        val questionOptional = solver.adaptiveSolutionSchema.properties?.get("questions")?.items?.required.orEmpty().toSet()
        assertFalse(questionOptional.contains("mathVerification"))
        assertNotNull(solver.adaptiveSolutionSchema.properties?.get("questions")?.items?.properties?.get("mathVerification"))

        // Non-LP algebra question must be NOT_APPLICABLE (zero interference)
        val algebraQ = SolvedQuestion(
            number = "Q1",
            questionText = "Solve 2x + 5 = 15",
            finalAnswer = "x = 5",
            steps = listOf("2x = 10", "x = 5"),
        )
        assertEquals(MathValidationStatus.NOT_APPLICABLE, LinearProgrammingValidator.validateQuestion(algebraQ).status)

        // Legacy 2-variable LP in plain text without mathVerification JSON
        val legacyLpQ = SolvedQuestion(
            number = "Q2",
            questionText = "Linear programming: Maximize Z = 3x + 5y\nx <= 4\n2y <= 12\n3x + 2y <= 18\nx >= 0\ny >= 0",
            finalAnswer = "(2, 6), Z = 36",
            steps = listOf("Test corners: (0,0), (4,0), (4,3), (2,6), (0,6)."),
        )
        val legacyResult = LinearProgrammingValidator.validateQuestion(legacyLpQ)
        assertEquals(MathValidationStatus.VERIFIED_OPTIMAL, legacyResult.status)
        assertEquals(36.0, legacyResult.optimalComputedObjective!!, 1e-6)
    }

    // 10. Literal User Example 1 — Graphical LP:
    // Maximize Z = 20x1 + 30x2
    // s.t. 2x1 + x2 <= 10, 3x1 + 3x2 <= 20, 2x1 + 4x2 <= 20, x1, x2 >= 0
    // Expected optimal: x1 = 10/3, x2 = 10/3, Z = 500/3 (~166.67); reject (0,5) as Optimal even though Feasible.
    @Test
    fun userExample1_graphicalLp_verifiesTenThirdsAndRejectsZeroFiveAsOptimal() {
        val objective = LinearObjective(
            sense = ObjectiveSense.MAXIMIZE,
            coefficients = mapOf("x1" to 20.0, "x2" to 30.0),
        )
        val constraints = listOf(
            LinearConstraint("C1", mapOf("x1" to 2.0, "x2" to 1.0), ConstraintRelation.LE, 10.0),
            LinearConstraint("C2", mapOf("x1" to 3.0, "x2" to 3.0), ConstraintRelation.LE, 20.0),
            LinearConstraint("C3", mapOf("x1" to 2.0, "x2" to 4.0), ConstraintRelation.LE, 20.0),
        )

        val validSpec = LinearProgrammingProblemSpec(
            kind = LpProblemKind.GRAPHICAL_METHOD,
            objective = objective,
            constraints = constraints,
            nonNegativeVariables = setOf("x1", "x2"),
            candidatePoints = listOf(
                CandidatePointInput("A", mapOf("x1" to 0.0, "x2" to 0.0), CandidatePointRole.CORNER, reportedObjective = 0.0),
                CandidatePointInput("B", mapOf("x1" to 5.0, "x2" to 0.0), CandidatePointRole.CORNER, reportedObjective = 100.0),
                CandidatePointInput("C", mapOf("x1" to 0.0, "x2" to 5.0), CandidatePointRole.CORNER, reportedObjective = 150.0),
                CandidatePointInput(
                    label = "D",
                    coordinates = mapOf("x1" to 10.0 / 3.0, "x2" to 10.0 / 3.0),
                    role = CandidatePointRole.OPTIMAL,
                    reportedObjective = 500.0 / 3.0,
                ),
            ),
            reportedFinalPoint = CandidatePointInput(
                label = "Optimal",
                coordinates = mapOf("x1" to 10.0 / 3.0, "x2" to 10.0 / 3.0),
                role = CandidatePointRole.OPTIMAL,
                reportedObjective = 166.67,
            ),
        )

        val verified = LinearProgrammingValidator.validateSpec(validSpec)
        assertEquals(MathValidationStatus.VERIFIED_OPTIMAL, verified.status)
        assertEquals(500.0 / 3.0, verified.optimalComputedObjective!!, 1e-4)
        val point05 = verified.evaluatedPoints[2]
        assertTrue(point05.isFeasible)
        assertFalse(point05.isOptimal)
        assertEquals(PointClassification.FEASIBLE, point05.classification)
        assertEquals(150.0, point05.computedObjective!!, 1e-6)
        assertEquals(PointClassification.OPTIMAL, verified.finalPointEvaluation!!.classification)

        // Claiming (0, 5) as Optimal MUST be rejected even though (0, 5) is Feasible
        val wrongOptimalSpec = validSpec.copy(
            reportedFinalPoint = CandidatePointInput(
                label = "Claimed Optimal (0,5)",
                coordinates = mapOf("x1" to 0.0, "x2" to 5.0),
                role = CandidatePointRole.OPTIMAL,
                reportedObjective = 150.0,
            )
        )
        val rejected05 = LinearProgrammingValidator.validateSpec(wrongOptimalSpec)
        assertEquals(MathValidationStatus.INVALID, rejected05.status)
        assertTrue(rejected05.finalPointEvaluation!!.isFeasible)
        assertFalse(rejected05.finalPointEvaluation!!.isOptimal)
        assertTrue(rejected05.issues.any { "not optimal" in it.lowercase() })

        // Legacy text extraction with exact fractions x1 = 10/3, x2 = 10/3, Z = 500/3
        val legacyQuestion = SolvedQuestion(
            number = "Ex1",
            questionText = """
                Graphical Method:
                Maximize Z = 20x1 + 30x2
                Subject to:
                2x1 + x2 <= 10
                3x1 + 3x2 <= 20
                2x1 + 4x2 <= 20
                x1 >= 0
                x2 >= 0
            """.trimIndent(),
            finalAnswer = "x1 = 10/3, x2 = 10/3, Z = 500/3",
            steps = listOf("Corner (0,5) gives Z=150; corner (10/3, 10/3) gives Z=500/3."),
        )
        val legacyRes = LinearProgrammingValidator.validateQuestion(legacyQuestion)
        assertEquals(MathValidationStatus.VERIFIED_OPTIMAL, legacyRes.status)
        assertEquals(500.0 / 3.0, legacyRes.optimalComputedObjective!!, 1e-4)
    }

    // 11. Literal User Example 2 — Simplex:
    // Maximize Z = 2x1 + 3x2
    // s.t. -3x1 + x2 <= 1, 4x1 + 2x2 <= 20, 4x1 - x2 <= 10, -x1 + 2x2 <= 5, x1, x2 >= 0
    // Expected optimal: (3, 4), Z = 18; reject (4, 2) as INFEASIBLE and reject any Simplex path containing it.
    @Test
    fun userExample2_simplex_verifiesThreeFourAndRejectsFourTwoAsInfeasible() {
        val objective = LinearObjective(
            sense = ObjectiveSense.MAXIMIZE,
            coefficients = mapOf("x1" to 2.0, "x2" to 3.0),
        )
        val constraints = listOf(
            LinearConstraint("C1", mapOf("x1" to -3.0, "x2" to 1.0), ConstraintRelation.LE, 1.0),
            LinearConstraint("C2", mapOf("x1" to 4.0, "x2" to 2.0), ConstraintRelation.LE, 20.0),
            LinearConstraint("C3", mapOf("x1" to 4.0, "x2" to -1.0), ConstraintRelation.LE, 10.0),
            LinearConstraint("C4", mapOf("x1" to -1.0, "x2" to 2.0), ConstraintRelation.LE, 5.0),
        )

        // (4, 2) must be INFEASIBLE because 4(4) - 2 = 14 violates C3 <= 10
        val eval42 = LinearProgrammingValidator.evaluatePoint(
            point = CandidatePointInput("Bad42", mapOf("x1" to 4.0, "x2" to 2.0), reportedObjective = 14.0),
            constraints = constraints,
            nonNegVars = setOf("x1", "x2"),
            objective = objective,
        )
        assertFalse(eval42.isFeasible)
        assertEquals(PointClassification.INFEASIBLE, eval42.classification)
        assertEquals(listOf("C3"), eval42.violatedConstraints.map { it.constraintLabel })

        // Reject Simplex path containing (4, 2) even if it reaches (3, 4)
        val badSimplexSpec = LinearProgrammingProblemSpec(
            kind = LpProblemKind.SIMPLEX_METHOD,
            objective = objective,
            constraints = constraints,
            nonNegativeVariables = setOf("x1", "x2"),
            candidatePoints = listOf(
                CandidatePointInput("S0", mapOf("x1" to 0.0, "x2" to 0.0), CandidatePointRole.SIMPLEX_STEP, stepOrder = 1, reportedObjective = 0.0),
                CandidatePointInput("S1", mapOf("x1" to 4.0, "x2" to 2.0), CandidatePointRole.SIMPLEX_STEP, stepOrder = 2, reportedObjective = 14.0),
                CandidatePointInput("S2", mapOf("x1" to 3.0, "x2" to 4.0), CandidatePointRole.SIMPLEX_STEP, stepOrder = 3, reportedObjective = 18.0),
            ),
            reportedFinalPoint = CandidatePointInput("Opt", mapOf("x1" to 3.0, "x2" to 4.0), CandidatePointRole.OPTIMAL, reportedObjective = 18.0),
        )
        val badRes = LinearProgrammingValidator.validateSpec(badSimplexSpec)
        assertEquals(MathValidationStatus.INVALID, badRes.status)
        assertTrue(badRes.simplexSummary!!.hasInfeasibleStep)
        assertFalse(badRes.simplexSummary!!.transitionPathProven)
        assertEquals(PointClassification.INFEASIBLE, badRes.evaluatedPoints[1].classification)

        // Valid Simplex path 1: (0,0) [Z=0] -> (0,1) [Z=3] -> (0.6, 2.8) [Z=9.6] -> (3,4) [Z=18]
        val validSimplexPath1 = badSimplexSpec.copy(
            candidatePoints = listOf(
                CandidatePointInput("S0", mapOf("x1" to 0.0, "x2" to 0.0), CandidatePointRole.SIMPLEX_STEP, stepOrder = 1, reportedObjective = 0.0),
                CandidatePointInput("S1", mapOf("x1" to 0.0, "x2" to 1.0), CandidatePointRole.SIMPLEX_STEP, stepOrder = 2, reportedObjective = 3.0),
                CandidatePointInput("S2", mapOf("x1" to 0.6, "x2" to 2.8), CandidatePointRole.SIMPLEX_STEP, stepOrder = 3, reportedObjective = 9.6),
                CandidatePointInput("S3", mapOf("x1" to 3.0, "x2" to 4.0), CandidatePointRole.SIMPLEX_STEP, stepOrder = 4, reportedObjective = 18.0),
            )
        )
        val validRes1 = LinearProgrammingValidator.validateSpec(validSimplexPath1)
        assertEquals(MathValidationStatus.VERIFIED_OPTIMAL, validRes1.status)
        assertEquals(18.0, validRes1.optimalComputedObjective!!, 1e-6)
        assertTrue(validRes1.simplexSummary!!.edgeAdjacencyVerified)
        assertTrue(validRes1.simplexSummary!!.transitionPathProven)
        assertEquals(PointClassification.OPTIMAL, validRes1.finalPointEvaluation!!.classification)

        // Valid Simplex path 2 (entering x1 first): (0,0) [Z=0] -> (2.5,0) [Z=5] -> (10/3, 10/3) [Z=50/3] -> (3,4) [Z=18]
        val validSimplexPath2 = badSimplexSpec.copy(
            candidatePoints = listOf(
                CandidatePointInput("S0", mapOf("x1" to 0.0, "x2" to 0.0), CandidatePointRole.SIMPLEX_STEP, stepOrder = 1, reportedObjective = 0.0),
                CandidatePointInput("S1", mapOf("x1" to 2.5, "x2" to 0.0), CandidatePointRole.SIMPLEX_STEP, stepOrder = 2, reportedObjective = 5.0),
                CandidatePointInput("S2", mapOf("x1" to 10.0 / 3.0, "x2" to 10.0 / 3.0), CandidatePointRole.SIMPLEX_STEP, stepOrder = 3, reportedObjective = 50.0 / 3.0),
                CandidatePointInput("S3", mapOf("x1" to 3.0, "x2" to 4.0), CandidatePointRole.SIMPLEX_STEP, stepOrder = 4, reportedObjective = 18.0),
            )
        )
        val validRes2 = LinearProgrammingValidator.validateSpec(validSimplexPath2)
        assertEquals(MathValidationStatus.VERIFIED_OPTIMAL, validRes2.status)
        assertTrue(validRes2.simplexSummary!!.transitionPathProven)
    }

    // 12. Strict Simplex Adjacency vs Pivot Proof:
    // Geometric adjacency alone MUST NOT prove a valid Simplex pivot when endpoints are non-vertices,
    // when Delta Z == 0 without basis proof, or when departing a degenerate vertex without basis proof.
    @Test
    fun simplexAdjacency_geometricAdjacencyAloneNeverProvesInvalidOrAmbiguousPivot() {
        // Case A: Non-vertex boundary points along x1 = 0 in Example 2: (0, 0.2) -> (0, 0.8) -> (0, 1)
        val ex2Constraints = listOf(
            LinearConstraint("C1", mapOf("x1" to -3.0, "x2" to 1.0), ConstraintRelation.LE, 1.0),
            LinearConstraint("C2", mapOf("x1" to 4.0, "x2" to 2.0), ConstraintRelation.LE, 20.0),
            LinearConstraint("C3", mapOf("x1" to 4.0, "x2" to -1.0), ConstraintRelation.LE, 10.0),
            LinearConstraint("C4", mapOf("x1" to -1.0, "x2" to 2.0), ConstraintRelation.LE, 5.0),
        )
        val ex2Objective = LinearObjective(ObjectiveSense.MAXIMIZE, mapOf("x1" to 2.0, "x2" to 3.0))

        val nonVertexBoundarySteps = LinearProgrammingProblemSpec(
            kind = LpProblemKind.SIMPLEX_METHOD,
            objective = ex2Objective,
            constraints = ex2Constraints,
            nonNegativeVariables = setOf("x1", "x2"),
            candidatePoints = listOf(
                CandidatePointInput("B1", mapOf("x1" to 0.0, "x2" to 0.2), CandidatePointRole.SIMPLEX_STEP, stepOrder = 1, reportedObjective = 0.6),
                CandidatePointInput("B2", mapOf("x1" to 0.0, "x2" to 0.8), CandidatePointRole.SIMPLEX_STEP, stepOrder = 2, reportedObjective = 2.4),
            ),
            reportedFinalPoint = CandidatePointInput("Opt", mapOf("x1" to 3.0, "x2" to 4.0), CandidatePointRole.OPTIMAL, reportedObjective = 18.0),
        )
        val nonVertexRes = LinearProgrammingValidator.validateSpec(nonVertexBoundarySteps)
        assertFalse(nonVertexRes.simplexSummary!!.edgeAdjacencyVerified)
        assertFalse(nonVertexRes.simplexSummary!!.transitionPathProven)
        assertEquals(MathValidationStatus.UNVERIFIED_INSUFFICIENT_DATA, nonVertexRes.status)

        // Case B: Geometrically edge-adjacent vertices (5,0) -> (0,5) with zero objective gain (Delta Z = 0)
        // for Maximize Z = 2x1 + 2x2 s.t. x1 + x2 <= 5. Must NOT prove Simplex pivot from geometry alone.
        val flatObjectiveSpec = LinearProgrammingProblemSpec(
            kind = LpProblemKind.SIMPLEX_METHOD,
            objective = LinearObjective(ObjectiveSense.MAXIMIZE, mapOf("x1" to 2.0, "x2" to 2.0)),
            constraints = listOf(
                LinearConstraint("C1", mapOf("x1" to 1.0, "x2" to 1.0), ConstraintRelation.LE, 5.0),
            ),
            nonNegativeVariables = setOf("x1", "x2"),
            candidatePoints = listOf(
                CandidatePointInput("V1", mapOf("x1" to 5.0, "x2" to 0.0), CandidatePointRole.SIMPLEX_STEP, stepOrder = 1, reportedObjective = 10.0),
                CandidatePointInput("V2", mapOf("x1" to 0.0, "x2" to 5.0), CandidatePointRole.SIMPLEX_STEP, stepOrder = 2, reportedObjective = 10.0),
            ),
            reportedFinalPoint = CandidatePointInput("Opt", mapOf("x1" to 0.0, "x2" to 5.0), CandidatePointRole.OPTIMAL, reportedObjective = 10.0),
        )
        val flatRes = LinearProgrammingValidator.validateSpec(flatObjectiveSpec)
        assertTrue(flatRes.simplexSummary!!.edgeAdjacencyVerified)
        assertFalse("Flat Delta-Z=0 edge move must NOT prove pivot without basis proof", flatRes.simplexSummary!!.transitionPathProven)
        assertEquals(MathValidationStatus.UNVERIFIED_INSUFFICIENT_DATA, flatRes.status)

        // Case C: Departing degenerate corner (10/3, 10/3) with 3 tight constraints in 2D without basisVariables -> UNVERIFIED
        val ex1Constraints = listOf(
            LinearConstraint("C1", mapOf("x1" to 2.0, "x2" to 1.0), ConstraintRelation.LE, 10.0),
            LinearConstraint("C2", mapOf("x1" to 3.0, "x2" to 3.0), ConstraintRelation.LE, 20.0),
            LinearConstraint("C3", mapOf("x1" to 2.0, "x2" to 4.0), ConstraintRelation.LE, 20.0),
        )
        val departDegenerateNoBasis = LinearProgrammingProblemSpec(
            kind = LpProblemKind.SIMPLEX_METHOD,
            objective = LinearObjective(ObjectiveSense.MAXIMIZE, mapOf("x1" to 20.0, "x2" to 30.0)),
            constraints = ex1Constraints,
            nonNegativeVariables = setOf("x1", "x2"),
            candidatePoints = listOf(
                CandidatePointInput("D", mapOf("x1" to 10.0 / 3.0, "x2" to 10.0 / 3.0), CandidatePointRole.SIMPLEX_STEP, stepOrder = 1, reportedObjective = 500.0 / 3.0),
                CandidatePointInput("WrongWay", mapOf("x1" to 0.0, "x2" to 5.0), CandidatePointRole.SIMPLEX_STEP, stepOrder = 2, reportedObjective = 150.0),
            ),
            reportedFinalPoint = CandidatePointInput("Opt", mapOf("x1" to 10.0 / 3.0, "x2" to 10.0 / 3.0), CandidatePointRole.OPTIMAL, reportedObjective = 500.0 / 3.0),
        )
        val degenWrongRes = LinearProgrammingValidator.validateSpec(departDegenerateNoBasis)
        assertEquals(MathValidationStatus.INVALID, degenWrongRes.status)
        assertTrue(degenWrongRes.simplexSummary!!.hasObjectiveRegression)

        // Departing a degenerate vertex (2,2) where 3 constraints meet in 2D toward adjacent (0,4)
        // with strict Z improvement (8 -> 12) yet NO basisVariables -> edgeAdjacencyVerified=true, pivot=false -> UNVERIFIED
        val degenerateStepWithoutBasis = LinearProgrammingProblemSpec(
            kind = LpProblemKind.SIMPLEX_METHOD,
            objective = LinearObjective(ObjectiveSense.MAXIMIZE, mapOf("x1" to 1.0, "x2" to 3.0)),
            constraints = listOf(
                LinearConstraint("C1", mapOf("x1" to 1.0, "x2" to 1.0), ConstraintRelation.LE, 4.0),
                LinearConstraint("C2", mapOf("x1" to 2.0, "x2" to 1.0), ConstraintRelation.LE, 6.0),
                LinearConstraint("C3", mapOf("x1" to 1.0), ConstraintRelation.LE, 2.0),
            ),
            nonNegativeVariables = setOf("x1", "x2"),
            candidatePoints = listOf(
                CandidatePointInput("DegenStart", mapOf("x1" to 2.0, "x2" to 2.0), CandidatePointRole.SIMPLEX_STEP, stepOrder = 1, reportedObjective = 8.0),
                CandidatePointInput("AdjOpt", mapOf("x1" to 0.0, "x2" to 4.0), CandidatePointRole.SIMPLEX_STEP, stepOrder = 2, reportedObjective = 12.0),
            ),
            reportedFinalPoint = CandidatePointInput("Opt", mapOf("x1" to 0.0, "x2" to 4.0), CandidatePointRole.OPTIMAL, reportedObjective = 12.0),
        )
        val degenNoBasisRes = LinearProgrammingValidator.validateSpec(degenerateStepWithoutBasis)
        assertTrue(degenNoBasisRes.simplexSummary!!.edgeAdjacencyVerified)
        assertFalse(degenNoBasisRes.simplexSummary!!.transitionPathProven)
        assertEquals(MathValidationStatus.UNVERIFIED_INSUFFICIENT_DATA, degenNoBasisRes.status)
    }

    // 13. Unboundedness, Parallel/Duplicate Constraints, Boundary Cases, and Unprovable Cases -> UNVERIFIED
    @Test
    fun unboundedParallelDuplicateAndUnprovableCases_handledSafely() {
        // Unbounded in MAXIMIZE direction: Max Z = 3x1 + 2x2 s.t. x1 - x2 <= 4, x1,x2 >= 0 -> INVALID
        val unboundedSpec = LinearProgrammingProblemSpec(
            kind = LpProblemKind.LINEAR_PROGRAMMING,
            objective = LinearObjective(ObjectiveSense.MAXIMIZE, mapOf("x1" to 3.0, "x2" to 2.0)),
            constraints = listOf(
                LinearConstraint("C1", mapOf("x1" to 1.0, "x2" to -1.0), ConstraintRelation.LE, 4.0),
            ),
            nonNegativeVariables = setOf("x1", "x2"),
            candidatePoints = emptyList(),
            reportedFinalPoint = CandidatePointInput("Claimed", mapOf("x1" to 4.0, "x2" to 0.0), CandidatePointRole.OPTIMAL, reportedObjective = 12.0),
        )
        val unboundedRes = LinearProgrammingValidator.validateSpec(unboundedSpec)
        assertEquals(MathValidationStatus.INVALID, unboundedRes.status)
        assertTrue(unboundedRes.issues.any { "unbounded" in it.lowercase() })

        // Unbounded feasible region (x2 free above) YET bounded objective Max Z = x1 s.t. x1 <= 5, x1,x2 >= 0 -> VERIFIED_OPTIMAL
        val boundedObjUnboundedRegion = LinearProgrammingProblemSpec(
            kind = LpProblemKind.LINEAR_PROGRAMMING,
            objective = LinearObjective(ObjectiveSense.MAXIMIZE, mapOf("x1" to 1.0, "x2" to 0.0)),
            constraints = listOf(
                LinearConstraint("C1", mapOf("x1" to 1.0), ConstraintRelation.LE, 5.0),
            ),
            nonNegativeVariables = setOf("x1", "x2"),
            candidatePoints = emptyList(),
            reportedFinalPoint = CandidatePointInput("Opt", mapOf("x1" to 5.0, "x2" to 0.0), CandidatePointRole.OPTIMAL, reportedObjective = 5.0),
        )
        val boundedRes = LinearProgrammingValidator.validateSpec(boundedObjUnboundedRegion)
        assertEquals(MathValidationStatus.VERIFIED_OPTIMAL, boundedRes.status)
        assertEquals(5.0, boundedRes.optimalComputedObjective!!, 1e-6)

        // Duplicate / scaled parallel constraints + explicit x1,x2 >= 0 duplicated in constraints must still verify cleanly
        val duplicateConstraintsSpec = LinearProgrammingProblemSpec(
            kind = LpProblemKind.LINEAR_PROGRAMMING,
            objective = LinearObjective(ObjectiveSense.MAXIMIZE, mapOf("x1" to 20.0, "x2" to 30.0)),
            constraints = listOf(
                LinearConstraint("C1", mapOf("x1" to 2.0, "x2" to 1.0), ConstraintRelation.LE, 10.0),
                LinearConstraint("C1_scaled", mapOf("x1" to 4.0, "x2" to 2.0), ConstraintRelation.LE, 20.0),
                LinearConstraint("C2", mapOf("x1" to 3.0, "x2" to 3.0), ConstraintRelation.LE, 20.0),
                LinearConstraint("C3", mapOf("x1" to 2.0, "x2" to 4.0), ConstraintRelation.LE, 20.0),
                LinearConstraint("NN1", mapOf("x1" to 1.0), ConstraintRelation.GE, 0.0),
                LinearConstraint("NN2", mapOf("x2" to 1.0), ConstraintRelation.GE, 0.0),
            ),
            nonNegativeVariables = setOf("x1", "x2"),
            candidatePoints = emptyList(),
            reportedFinalPoint = CandidatePointInput("Opt", mapOf("x1" to 10.0 / 3.0, "x2" to 10.0 / 3.0), CandidatePointRole.OPTIMAL, reportedObjective = 500.0 / 3.0),
        )
        val dupRes = LinearProgrammingValidator.validateSpec(duplicateConstraintsSpec)
        assertEquals(MathValidationStatus.VERIFIED_OPTIMAL, dupRes.status)

        // Parallel strip without non-negativity (rank < n): x1 + x2 >= 2, x1 + x2 <= 6 -> must NOT claim empty or optimal -> UNVERIFIED
        val parallelStripSpec = LinearProgrammingProblemSpec(
            kind = LpProblemKind.LINEAR_PROGRAMMING,
            objective = LinearObjective(ObjectiveSense.MAXIMIZE, mapOf("x1" to 1.0, "x2" to 1.0)),
            constraints = listOf(
                LinearConstraint("C1", mapOf("x1" to 1.0, "x2" to 1.0), ConstraintRelation.GE, 2.0),
                LinearConstraint("C2", mapOf("x1" to 1.0, "x2" to 1.0), ConstraintRelation.LE, 6.0),
            ),
            nonNegativeVariables = emptySet(),
            assumeNonNegative = false,
            candidatePoints = emptyList(),
            reportedFinalPoint = CandidatePointInput("Candidate", mapOf("x1" to 3.0, "x2" to 3.0), CandidatePointRole.OPTIMAL, reportedObjective = 6.0),
        )
        val stripRes = LinearProgrammingValidator.validateSpec(parallelStripSpec)
        assertEquals(MathValidationStatus.UNVERIFIED_INSUFFICIENT_DATA, stripRes.status)

        // Integer Linear Programming -> continuous vertex enumeration cannot prove optimality -> UNVERIFIED (never VERIFIED_OPTIMAL)
        val ilpQuestion = SolvedQuestion(
            number = "ILP1",
            questionText = "Integer Linear Programming: Maximize Z = 20x1 + 30x2 subject to 2x1 + x2 <= 10, 3x1 + 3x2 <= 20, 2x1 + 4x2 <= 20, x1, x2 >= 0 and x1, x2 are integers.",
            finalAnswer = "(3, 3), Z = 150",
            steps = listOf("Integer solution tested at (3,3)."),
        )
        val ilpRes = LinearProgrammingValidator.validateQuestion(ilpQuestion)
        assertEquals(MathValidationStatus.UNVERIFIED_INSUFFICIENT_DATA, ilpRes.status)

        // High-dimensional (5 variables > MAX_VERTEX_ENUM_VARS) -> must return UNVERIFIED instead of fake Optimal
        val highDimSpec = LinearProgrammingProblemSpec(
            kind = LpProblemKind.LINEAR_PROGRAMMING,
            objective = LinearObjective(ObjectiveSense.MAXIMIZE, mapOf("x1" to 1.0, "x2" to 1.0, "x3" to 1.0, "x4" to 1.0, "x5" to 1.0)),
            constraints = listOf(
                LinearConstraint("C1", mapOf("x1" to 1.0, "x2" to 1.0, "x3" to 1.0, "x4" to 1.0, "x5" to 1.0), ConstraintRelation.LE, 10.0),
            ),
            nonNegativeVariables = setOf("x1", "x2", "x3", "x4", "x5"),
            candidatePoints = emptyList(),
            reportedFinalPoint = CandidatePointInput("Sol", mapOf("x1" to 2.0, "x2" to 2.0, "x3" to 2.0, "x4" to 2.0, "x5" to 2.0), CandidatePointRole.OPTIMAL, reportedObjective = 10.0),
        )
        val highDimRes = LinearProgrammingValidator.validateSpec(highDimSpec)
        assertEquals(MathValidationStatus.UNVERIFIED_INSUFFICIENT_DATA, highDimRes.status)
    }
}
