package com.example

import android.graphics.Bitmap
import com.example.ai.GeminiPaperSolver
import com.example.ai.SolverAttemptMode
import com.example.ai.SolverStreamOutcome
import com.example.data.PreferredLanguage
import com.example.data.SolvedQuestion
import com.example.orchestrator.ConsolidatedVerificationStatus
import com.example.orchestrator.ProblemInput
import com.example.ui.solution.AdaptiveSolutionParser
import com.example.ui.solution.QuestionDomain
import com.example.ui.solution.SolutionBlock
import com.example.verification.CandidateSolution
import com.example.verification.CrossStepConsistencyLayer
import com.example.verification.EvidenceReliability
import com.example.verification.VerificationCoordinator
import com.example.verification.VerificationSeverity
import com.google.firebase.ai.type.FinishReason
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.UnknownHostException
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AnswerIntegrityIntegrationTest {

    private val coordinator = VerificationCoordinator()

    private fun testBitmap(): Bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)

    @Test
    fun schemaAndQuestionDomain_includeTrueFalseAndTopicTitleGuidance() {
        assertEquals(QuestionDomain.TRUE_FALSE, QuestionDomain.fromRaw("true_false"))
        assertEquals(QuestionDomain.TRUE_FALSE, QuestionDomain.fromRaw("T/F"))
        assertEquals(QuestionDomain.TRUE_FALSE, QuestionDomain.fromRaw("صح_وخطأ"))

        val solver = GeminiPaperSolver()
        val questionProps = solver.adaptiveSolutionSchema.properties?.get("questions")?.items?.properties
        val enumValues = questionProps?.get("questionType")?.enum.orEmpty()
        assertTrue("adaptive schema questionType must include 'true_false'", "true_false" in enumValues)

        val titleDesc = solver.adaptiveSolutionSchema.properties?.get("summaryTitle")?.description.orEmpty()
        assertTrue(titleDesc.contains("never concatenate", ignoreCase = true))
    }

    @Test
    fun crossStepLayer_trueFalseOmittedFalseAndContradiction_emitCriticalInvalid() {
        val steps = listOf(
            "1. Embedded computer has a dedicated task → True",
            "2. Cache memory is slower than HDD → False",
            "3. CPU executes instructions → True",
        )
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Mark True or False for statements 1-3.", questionTypeHint = "true_false"),
            solution = CandidateSolution(
                questionText = "Mark True or False for statements 1-3.",
                steps = steps,
                finalAnswer = "True for 1, 3.",
                metadata = mapOf("questionType" to "true_false"),
            ),
        )
        val outcome = CrossStepConsistencyLayer.verify(ctx, emptyList(), emptyList())
        assertEquals(ConsolidatedVerificationStatus.INVALID, outcome.status)
        val ev = outcome.evidence.first { it.evidenceId == "ev_xstep_tf_contradiction" }
        assertEquals(VerificationSeverity.CRITICAL, ev.severity)
        assertEquals(EvidenceReliability.INDEPENDENT_DETERMINISTIC, ev.reliability)
    }

    @Test
    fun crossStepLayer_unauditableMultiItemTrueFalse_emitsInsufficientData_whileSingleStatementStaysClean() {
        val multiCtx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "1. Claim A\n2. Claim B", questionTypeHint = "true_false"),
            solution = CandidateSolution(
                questionText = "1. Claim A\n2. Claim B",
                steps = listOf("First item relates to memory.", "Second item relates to storage."),
                finalAnswer = "See steps above.",
                metadata = mapOf("questionType" to "true_false"),
            ),
        )
        val multiOutcome = CrossStepConsistencyLayer.verify(multiCtx, emptyList(), emptyList())
        assertEquals(ConsolidatedVerificationStatus.INSUFFICIENT_DATA, multiOutcome.status)
        assertTrue(multiOutcome.evidence.any { it.evidenceId == "ev_xstep_tf_insufficient" })

        val singleCtx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "RAM is non-volatile memory.", questionTypeHint = "true_false"),
            solution = CandidateSolution(
                questionText = "RAM is non-volatile memory.",
                steps = listOf("RAM loses its contents when power is turned off."),
                finalAnswer = "False",
                metadata = mapOf("questionType" to "true_false"),
            ),
        )
        val singleOutcome = CrossStepConsistencyLayer.verify(singleCtx, emptyList(), emptyList())
        assertTrue(singleOutcome.evidence.none { it.evidenceId == "ev_xstep_tf_insufficient" })
        assertTrue(singleOutcome.evidence.none { it.evidenceId == "ev_xstep_tf_contradiction" })
    }

    @Test
    fun crossStepLayer_mcqMismatchAndStructuralConsistency_respectFactualLimitation() {
        val mismatchBlocks = """
            [
              {
                "type": "mcq",
                "question": "Which software manages computer hardware and resources?",
                "options": [
                  {"label": "A", "text": "Hardware", "isCorrect": false},
                  {"label": "B", "text": "Compiler", "isCorrect": false},
                  {"label": "D", "text": "Operating System", "isCorrect": true}
                ],
                "explanation": "The Operating System manages hardware."
              }
            ]
        """.trimIndent()
        val mismatchCtx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "MCQ 1", questionTypeHint = "multiple_choice"),
            solution = CandidateSolution(
                questionText = "Which software manages hardware?",
                steps = listOf("Selected D) Operating System."),
                finalAnswer = "a) Hardware",
                metadata = mapOf("questionType" to "multiple_choice", "blocksJson" to mismatchBlocks),
            ),
        )
        val mismatchOutcome = CrossStepConsistencyLayer.verify(mismatchCtx, emptyList(), emptyList())
        assertEquals(ConsolidatedVerificationStatus.INVALID, mismatchOutcome.status)
        val badEv = mismatchOutcome.evidence.first { it.evidenceId == "ev_xstep_mcq_contradiction" }
        assertEquals(VerificationSeverity.CRITICAL, badEv.severity)

        val consistentCtx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "MCQ 1", questionTypeHint = "multiple_choice"),
            solution = CandidateSolution(
                questionText = "Which software manages hardware?",
                steps = listOf("Operating System manages hardware resources."),
                finalAnswer = "D) Operating System",
                metadata = mapOf("questionType" to "multiple_choice", "blocksJson" to mismatchBlocks),
            ),
        )
        val consistentOutcome = CrossStepConsistencyLayer.verify(consistentCtx, emptyList(), emptyList())
        assertEquals(ConsolidatedVerificationStatus.UNVERIFIED, consistentOutcome.status)
        assertFalse(consistentOutcome.independentlyVerified)
        val okEv = consistentOutcome.evidence.first { it.evidenceId == "ev_xstep_mcq_consistent" }
        assertEquals(EvidenceReliability.STRUCTURAL_CONSISTENCY_ONLY, okEv.reliability)
        assertTrue(okEv.limitations.any { it.contains("NOT independently verify", ignoreCase = true) })
    }

    @Test
    fun crossStepLayer_mcqAmbiguousCorrectOptions_emitsInsufficientData() {
        val ambiguousBlocks = """
            [
              {
                "type": "mcq",
                "question": "Pick the OS",
                "options": [
                  {"label": "A", "text": "Hardware", "isCorrect": false},
                  {"label": "B", "text": "Firmware", "isCorrect": false}
                ],
                "explanation": "None marked."
              }
            ]
        """.trimIndent()
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Pick the OS", questionTypeHint = "multiple_choice"),
            solution = CandidateSolution(
                questionText = "Pick the OS",
                steps = listOf("Option A"),
                finalAnswer = "A) Hardware",
                metadata = mapOf("questionType" to "multiple_choice", "blocksJson" to ambiguousBlocks),
            ),
        )
        val outcome = CrossStepConsistencyLayer.verify(ctx, emptyList(), emptyList())
        assertEquals(ConsolidatedVerificationStatus.INSUFFICIENT_DATA, outcome.status)
        assertTrue(outcome.evidence.any { it.evidenceId == "ev_xstep_mcq_insufficient" })
    }

    @Test
    fun solverCorrection_fixesMcqAndTrueFalseMismatch_andClearsWarningWhenReAuditPasses() = runTest {
        val attempts = mutableListOf<SolverAttemptMode>()
        val brokenInitialJson = """
            {
              "summaryTitle": "Operating Systems Basics",
              "subject": "General Academic",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "Evaluate True or False: 1. RAM is volatile. 2. ROM is writable in normal execution.",
                  "finalAnswer": "True for 1.",
                  "steps": [
                    "1. RAM loses data without power → True",
                    "2. Standard ROM is read-only → False"
                  ],
                  "confidenceNote": "",
                  "questionType": "true_false"
                },
                {
                  "questionNumber": "Q2",
                  "questionText": "Which program manages computer hardware?",
                  "finalAnswer": "a) Hardware",
                  "steps": ["The Operating System manages computer hardware."],
                  "confidenceNote": "",
                  "questionType": "multiple_choice",
                  "blocks": [
                    {
                      "type": "mcq",
                      "question": "Which program manages computer hardware?",
                      "options": [
                        {"label": "A", "text": "Hardware", "isCorrect": false},
                        {"label": "D", "text": "Operating System", "isCorrect": true}
                      ],
                      "explanation": "Operating System is system software managing hardware."
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val fixedCorrectionJson = """
            {
              "summaryTitle": "Operating Systems Basics",
              "subject": "General Academic",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "Evaluate True or False: 1. RAM is volatile. 2. ROM is writable in normal execution.",
                  "finalAnswer": "True for 1; False for 2.",
                  "steps": [
                    "1. RAM loses data without power → True",
                    "2. Standard ROM is read-only → False"
                  ],
                  "confidenceNote": "",
                  "questionType": "true_false"
                },
                {
                  "questionNumber": "Q2",
                  "questionText": "Which program manages computer hardware?",
                  "finalAnswer": "D) Operating System",
                  "steps": ["The Operating System manages computer hardware."],
                  "confidenceNote": "",
                  "questionType": "multiple_choice",
                  "blocks": [
                    {
                      "type": "mcq",
                      "question": "Which program manages computer hardware?",
                      "options": [
                        {"label": "A", "text": "Hardware", "isCorrect": false},
                        {"label": "D", "text": "Operating System", "isCorrect": true}
                      ],
                      "explanation": "Operating System is system software managing hardware."
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val solver = GeminiPaperSolver { mode, _, _ ->
            attempts.add(mode)
            when (mode) {
                SolverAttemptMode.PRIMARY_ADAPTIVE -> SolverStreamOutcome(
                    text = brokenInitialJson,
                    finishReason = FinishReason.STOP,
                    modelUsed = mode.modelName,
                )
                SolverAttemptMode.PRIMARY_ANSWER_INTEGRITY_CORRECTION -> SolverStreamOutcome(
                    text = fixedCorrectionJson,
                    finishReason = FinishReason.STOP,
                    modelUsed = mode.modelName,
                )
                else -> error("Unexpected mode: $mode")
            }
        }

        val result = solver.solvePaperImage(testBitmap(), PreferredLanguage.ENGLISH).getOrThrow()
        assertEquals(
            listOf(SolverAttemptMode.PRIMARY_ADAPTIVE, SolverAttemptMode.PRIMARY_ANSWER_INTEGRITY_CORRECTION),
            attempts,
        )
        assertFalse(result.questions[0].finalAnswer.contains("Requires Review"))
        assertFalse(result.questions[1].finalAnswer.contains("Requires Review"))
        assertEquals("True for 1; False for 2.", result.questions[0].finalAnswer)
        assertEquals("D) Operating System", result.questions[1].finalAnswer)
    }

    @Test
    fun solverCorrection_persistentMismatchOrStrippedFields_retainsRequiresReviewAndWarningCallout() = runTest {
        val mismatchedJson = """
            {
              "summaryTitle": "OS Quiz",
              "subject": "General Academic",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "1. Statement A\n2. Statement B",
                  "finalAnswer": "False for 1.",
                  "steps": [
                    "1. Statement A → True",
                    "2. Statement B → False"
                  ],
                  "confidenceNote": "",
                  "questionType": "true_false"
                },
                {
                  "questionNumber": "Q2",
                  "questionText": "Select system software:",
                  "finalAnswer": "A) Hardware",
                  "steps": ["Option D is OS."],
                  "confidenceNote": "",
                  "questionType": "multiple_choice",
                  "blocks": [
                    {
                      "type": "mcq",
                      "question": "Select system software:",
                      "options": [
                        {"label": "A", "text": "Hardware", "isCorrect": false},
                        {"label": "D", "text": "Operating System", "isCorrect": true}
                      ],
                      "explanation": "Operating System."
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        // Suppose the correction attempt tries to evade checks by stripping steps and removing the mcq block
        val evasiveCorrectionJson = """
            {
              "summaryTitle": "OS Quiz",
              "subject": "General Academic",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "1. Statement A\n2. Statement B",
                  "finalAnswer": "True",
                  "steps": ["Summary provided."],
                  "confidenceNote": "",
                  "questionType": ""
                },
                {
                  "questionNumber": "Q2",
                  "questionText": "Select system software:",
                  "finalAnswer": "A) Hardware",
                  "steps": ["Answered."],
                  "confidenceNote": "",
                  "questionType": "multiple_choice",
                  "blocks": [
                    {"type": "paragraph", "text": "Option A"}
                  ]
                }
              ]
            }
        """.trimIndent()

        val solver = GeminiPaperSolver { mode, _, _ ->
            when (mode) {
                SolverAttemptMode.PRIMARY_ADAPTIVE -> SolverStreamOutcome(
                    text = mismatchedJson,
                    finishReason = FinishReason.STOP,
                    modelUsed = mode.modelName,
                )
                SolverAttemptMode.PRIMARY_ANSWER_INTEGRITY_CORRECTION -> SolverStreamOutcome(
                    text = evasiveCorrectionJson,
                    finishReason = FinishReason.STOP,
                    modelUsed = mode.modelName,
                )
                else -> error("Unexpected mode: $mode")
            }
        }

        val result = solver.solvePaperImage(testBitmap(), PreferredLanguage.ENGLISH).getOrThrow()
        val q1 = result.questions[0]
        val q2 = result.questions[1]

        assertTrue(q1.finalAnswer.startsWith("[Requires Review]"))
        assertTrue(q1.confidenceNote.contains("Answer integrity warning", ignoreCase = true))
        // Empty blocksJson stays blank so Classic/Intelligent UI does not hide steps behind a lonely callout
        assertEquals("", q1.blocksJson)

        assertTrue(q2.finalAnswer.startsWith("[Requires Review]"))
        assertTrue(q2.confidenceNote.contains("Answer integrity warning", ignoreCase = true))
        val q2Blocks = AdaptiveSolutionParser.parse(q2.blocksJson).blocks
        assertTrue(q2Blocks.firstOrNull() is SolutionBlock.Callout)
    }

    @Test
    fun solverCorrection_whenCorrectionAttemptFails_stillAnnotatesInitialOutcomeWithRequiresReview() = runTest {
        val mismatchedTfJson = """
            {
              "summaryTitle": "Architecture Check",
              "subject": "General Academic",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "1. Statement one\n2. Statement two",
                  "finalAnswer": "True for 1.",
                  "steps": [
                    "1. Statement one → True",
                    "2. Statement two → False"
                  ],
                  "confidenceNote": "",
                  "questionType": "true_false"
                }
              ]
            }
        """.trimIndent()

        val solver = GeminiPaperSolver { mode, _, _ ->
            when (mode) {
                SolverAttemptMode.PRIMARY_ADAPTIVE -> SolverStreamOutcome(
                    text = mismatchedTfJson,
                    finishReason = FinishReason.STOP,
                    modelUsed = mode.modelName,
                )
                SolverAttemptMode.PRIMARY_ANSWER_INTEGRITY_CORRECTION -> SolverStreamOutcome(
                    text = "",
                    finishReason = FinishReason.MAX_TOKENS,
                    modelUsed = mode.modelName,
                    stoppedByException = true,
                )
                else -> error("Unexpected mode: $mode")
            }
        }

        val result = solver.solvePaperImage(testBitmap(), PreferredLanguage.ENGLISH).getOrThrow()
        val q = result.questions.single()
        assertTrue(q.finalAnswer.startsWith("[Requires Review]"))
        assertTrue(q.confidenceNote.contains("Answer integrity warning", ignoreCase = true))
    }

    @Test
    fun normalizeProseSafely_cleansProseAndMcqText_whilePreservingCodeLatexAndTables() {
        val json = """
            {
              "summaryTitle": "Comparing ram and rom on ms dos",
              "subject": "Programming",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "Explain ram vs.rom in $\\frac{\\text{ram}}{2}$ and Main.java.",
                  "finalAnswer": "Use ram and $\\text{rom}_1$ cleanly.",
                  "steps": [
                    "Access ram via Main.java call obj.getData()........Next compare $$\\text{rom}^2$$ and rom."
                  ],
                  "confidenceNote": "Clear text in ms dos example.",
                  "questionType": "programming",
                  "blocks": [
                    {
                      "type": "paragraph",
                      "text": "Memory uses ram.Fast access on rom."
                    },
                    {
                      "type": "formula",
                      "latex": "\\text{ram} + \\frac{rom}{2}"
                    },
                    {
                      "type": "code",
                      "language": "java",
                      "code": "int ram = 1;\nSystem.out.println(\"ms dos rom\");"
                    },
                    {
                      "type": "mcq",
                      "question": "Pick rom or ram on ms dos:",
                      "options": [
                        {"label": "A", "text": "ram holds active data", "isCorrect": true},
                        {"label": "B", "text": "rom holds runtime heap", "isCorrect": false}
                      ],
                      "explanation": "ram is volatile.rom is non-volatile."
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val parsed = GeminiPaperSolver.parseSolutionJson(json, "gemini-4-hydrogen")
        assertEquals("Comparing RAM and ROM on MS-DOS", parsed.title)

        val q = parsed.questions.single()
        assertTrue(q.questionText.contains("RAM vs. ROM"))
        assertTrue(q.questionText.contains("$\\frac{\\text{ram}}{2}$"))
        assertTrue(q.questionText.contains("Main.java"))
        assertTrue(q.finalAnswer.contains("Use RAM and $\\text{rom}_1$ cleanly."))
        assertTrue(q.steps.single().contains("obj.getData()........ Next compare $$\\text{rom}^2$$ and ROM."))
        assertTrue(q.confidenceNote.contains("MS-DOS"))

        val blocks = AdaptiveSolutionParser.parse(q.blocksJson).blocks
        val para = blocks.filterIsInstance<SolutionBlock.Paragraph>().single()
        assertEquals("Memory uses RAM. Fast access on ROM.", para.text)

        val formula = blocks.filterIsInstance<SolutionBlock.Formula>().single()
        assertEquals("\\text{ram} + \\frac{rom}{2}", formula.latex)

        val code = blocks.filterIsInstance<SolutionBlock.Code>().single()
        assertEquals("int ram = 1;\nSystem.out.println(\"ms dos rom\");", code.code)

        val mcq = blocks.filterIsInstance<SolutionBlock.Mcq>().single()
        assertEquals("Pick ROM or RAM on MS-DOS:", mcq.question)
        assertEquals("RAM holds active data", mcq.options[0].text)
        assertEquals("ROM holds runtime heap", mcq.options[1].text)
        assertEquals("RAM is volatile. ROM is non-volatile.", mcq.explanation)
    }

    @Test
    fun crossStepLayer_multipleMcqBlocks_auditsEveryNumberedBlockAndFindsMismatchInSecond() {
        val blocks = """
            [
              {"type": "mcq", "question": "Question one", "options": [
                {"label": "A", "text": "First correct answer", "isCorrect": true},
                {"label": "B", "text": "First distractor", "isCorrect": false}
              ]},
              {"type": "mcq", "question": "Question two", "options": [
                {"label": "A", "text": "Second distractor", "isCorrect": false},
                {"label": "B", "text": "Second correct answer", "isCorrect": true}
              ]}
            ]
        """.trimIndent()
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Two multiple-choice questions", questionTypeHint = "multiple_choice"),
            solution = CandidateSolution(
                questionText = "Two multiple-choice questions",
                steps = listOf("1. First question", "2. Second question"),
                finalAnswer = "1. A\n2. A",
                metadata = mapOf("questionType" to "multiple_choice", "blocksJson" to blocks),
            ),
        )

        val outcome = CrossStepConsistencyLayer.verify(ctx, emptyList(), emptyList())
        assertEquals(ConsolidatedVerificationStatus.INVALID, outcome.status)
        assertTrue(outcome.evidence.any { it.evidenceId == "ev_xstep_mcq_consistent_1" })
        val secondBlockMismatch = outcome.evidence.first { it.evidenceId == "ev_xstep_mcq_contradiction_2" }
        assertEquals("final_answer:mcq:2", secondBlockMismatch.targetId)
        assertTrue(secondBlockMismatch.supportingDetail.contains("Final answer selects A"))
    }

    @Test
    fun crossStepLayer_multipleMcqBlocks_withoutNumberedAnswersFailsClosedForEveryBlock() {
        val blocks = """
            [
              {"type": "mcq", "question": "Question one", "options": [
                {"label": "A", "text": "Correct one", "isCorrect": true},
                {"label": "B", "text": "Wrong one", "isCorrect": false}
              ]},
              {"type": "mcq", "question": "Question two", "options": [
                {"label": "A", "text": "Wrong two", "isCorrect": false},
                {"label": "B", "text": "Correct two", "isCorrect": true}
              ]}
            ]
        """.trimIndent()
        val ctx = coordinator.buildContext(
            problemInput = ProblemInput(problemText = "Two MCQs", questionTypeHint = "multiple_choice"),
            solution = CandidateSolution(
                questionText = "Two MCQs",
                finalAnswer = "A",
                metadata = mapOf("questionType" to "multiple_choice", "blocksJson" to blocks),
            ),
        )

        val outcome = CrossStepConsistencyLayer.verify(ctx, emptyList(), emptyList())
        assertEquals(ConsolidatedVerificationStatus.INSUFFICIENT_DATA, outcome.status)
        assertTrue(outcome.evidence.any { it.evidenceId == "ev_xstep_mcq_insufficient_1" })
        assertTrue(outcome.evidence.any { it.evidenceId == "ev_xstep_mcq_insufficient_2" })
    }

    @Test
    fun compactRecovery_afterPrimaryFailover_usesFastFallbackModelInsteadOfPrimaryAgain() = runTest {
        val compactJson = """
            {
              "summaryTitle": "Basic Arithmetic",
              "subject": "Mathematics",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "Solve 2x + 5 = 17.",
                  "finalAnswer": "x = 6",
                  "steps": ["2x + 5 = 17", "2x = 12", "x = 6"],
                  "confidenceNote": ""
                }
              ]
            }
        """.trimIndent()
        val visitedModes = mutableListOf<SolverAttemptMode>()
        val solver = GeminiPaperSolver { mode, _, _ ->
            visitedModes += mode
            when (mode) {
                SolverAttemptMode.PRIMARY_ADAPTIVE -> throw UnknownHostException("test network failure")
                SolverAttemptMode.FALLBACK_MODEL_ADAPTIVE -> SolverStreamOutcome(
                    text = "",
                    finishReason = FinishReason.MAX_TOKENS,
                    modelUsed = mode.modelName,
                    stoppedByException = true,
                )
                SolverAttemptMode.FALLBACK_BASIC_SCHEMA -> SolverStreamOutcome(
                    text = compactJson,
                    finishReason = FinishReason.STOP,
                    modelUsed = mode.modelName,
                )
                else -> error("Unexpected retry mode: $mode")
            }
        }

        val result = solver.solvePaperImage(testBitmap(), PreferredLanguage.ENGLISH).getOrThrow()
        assertEquals(listOf(
            SolverAttemptMode.PRIMARY_ADAPTIVE,
            SolverAttemptMode.FALLBACK_MODEL_ADAPTIVE,
            SolverAttemptMode.FALLBACK_BASIC_SCHEMA,
        ), visitedModes)
        assertEquals("x = 6", result.questions.single().finalAnswer)
        assertTrue(result.usedModelFailover)
        assertTrue(result.usedCompactFallbackSchema)
    }

    @Test
    fun solverCorrection_whenCorrectionOmitsOriginalQuestion_retainsAndFlagsOmittedQuestion() = runTest {
        val initialJson = """
            {
              "summaryTitle": "Mixed Questions",
              "subject": "General Academic",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "1. RAM is volatile. 2. ROM is writable in normal execution.",
                  "finalAnswer": "True for 1.",
                  "steps": [
                    "1. RAM loses data without power → True",
                    "2. Standard ROM is read-only → False"
                  ],
                  "confidenceNote": "",
                  "questionType": "true_false"
                },
                {
                  "questionNumber": "Q2",
                  "questionText": "Explain the purpose of an operating system.",
                  "finalAnswer": "It manages hardware and software resources.",
                  "steps": ["It coordinates system resources."],
                  "confidenceNote": "",
                  "questionType": "theory"
                }
              ]
            }
        """.trimIndent()
        val correctionJson = """
            {
              "summaryTitle": "Mixed Questions",
              "subject": "General Academic",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "1. RAM is volatile. 2. ROM is writable in normal execution.",
                  "finalAnswer": "True for 1; False for 2.",
                  "steps": [
                    "1. RAM loses data without power → True",
                    "2. Standard ROM is read-only → False"
                  ],
                  "confidenceNote": "",
                  "questionType": "true_false"
                }
              ]
            }
        """.trimIndent()

        val solver = GeminiPaperSolver { mode, _, _ ->
            when (mode) {
                SolverAttemptMode.PRIMARY_ADAPTIVE -> SolverStreamOutcome(
                    text = initialJson,
                    finishReason = FinishReason.STOP,
                    modelUsed = mode.modelName,
                )
                SolverAttemptMode.PRIMARY_ANSWER_INTEGRITY_CORRECTION -> SolverStreamOutcome(
                    text = correctionJson,
                    finishReason = FinishReason.STOP,
                    modelUsed = mode.modelName,
                )
                else -> error("Unexpected mode: $mode")
            }
        }

        val result = solver.solvePaperImage(testBitmap(), PreferredLanguage.ENGLISH).getOrThrow()
        assertEquals(2, result.questions.size)
        assertEquals(listOf("Q1", "Q2"), result.questions.map { it.number })
        // The incomplete correction must be rejected as a whole: keep Q1's original
        // answer rather than mixing corrected Q1 with stale Q2.
        val retainedQ1 = result.questions[0]
        assertTrue(retainedQ1.finalAnswer.startsWith("[Requires Review]"))
        assertTrue(retainedQ1.finalAnswer.contains("True for 1."))
        val omitted = result.questions[1]
        assertEquals("Explain the purpose of an operating system.", omitted.questionText)
        assertTrue(omitted.finalAnswer.startsWith("[Requires Review]"))
        assertTrue(omitted.confidenceNote.contains("omitted from the correction response", ignoreCase = true))
    }

}
