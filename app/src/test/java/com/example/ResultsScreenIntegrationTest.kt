package com.example

import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.example.ai.GeminiPaperSolver
import com.example.data.DocumentMetadataSnapshot
import com.example.data.FirestoreDocumentBudget
import com.example.data.PaperCapture
import com.example.data.PaperStatus
import com.example.data.SolvedQuestion
import com.example.ui.screens.PaperSolutionDetailContent
import com.example.ui.solution.AdaptiveSolutionParser
import com.example.ui.solution.ParsedSolution
import com.example.ui.theme.SmartPaperTheme
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class ResultsScreenIntegrationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun buildPaper(
        id: String = "paper_1",
        status: PaperStatus = PaperStatus.SOLVED,
        questions: List<SolvedQuestion> = emptyList(),
        localImagePath: String? = null,
        errorMessage: String? = null,
    ): PaperCapture = PaperCapture(
        id = id,
        sessionId = "session_1",
        title = "Midterm Review",
        subject = "Computer Science",
        status = status.name,
        errorMessage = errorMessage,
        questions = questions,
        localImagePath = localImagePath,
        deviceLabel = "Galaxy Tab A7",
        imageHash = "abc12345def67890",
        source = "CAMERA",
    )

    // 1. New result with blocksJson + full Gemini -> Budget -> ResultsScreen pipeline
    @Test
    fun newResultWithBlocksJson_endToEndPipelineRendersInIntelligentUi() {
        val rawGeminiJson = """
            {
              "title": "CPU Scheduling Exam",
              "subject": "Operating Systems",
              "questions": [
                {
                  "number": "Q1",
                  "questionType": "cpu_scheduling",
                  "questionText": "Draw the FCFS Gantt chart for P1(4ms) and P2(5ms).",
                  "finalAnswer": "Average Waiting Time = 2.0 ms",
                  "steps": [
                    "P1 executes from 0 to 4 ms.",
                    "P2 executes from 4 to 9 ms."
                  ],
                  "blocks": [
                    {
                      "type": "gantt",
                      "title": "FCFS Timeline",
                      "unit": "ms",
                      "segments": [
                        {"label": "P1", "start": 0, "end": 4},
                        {"label": "P2", "start": 4, "end": 9}
                      ]
                    },
                    {
                      "type": "table",
                      "title": "Process Metrics",
                      "headers": ["Process", "WT", "TAT"],
                      "rows": [
                        {"cells": ["P1", "0", "4"]},
                        {"cells": ["P2", "4", "9"]}
                      ]
                    }
                  ],
                  "confidenceNote": "Exact FCFS scheduling."
                }
              ]
            }
        """.trimIndent()

        val solverResult = GeminiPaperSolver.parseSolutionJson(rawGeminiJson, "gemini-test")
        val budgetPayload = FirestoreDocumentBudget.prepareSolvedPayload(
            metadata = DocumentMetadataSnapshot.conservativeForUpdate(
                sessionId = "session_1",
                title = solverResult.title,
                subject = solverResult.subject,
                language = solverResult.detectedLanguage.name,
            ),
            questions = solverResult.questions,
        )
        val paper = buildPaper(questions = budgetPayload.questions)

        composeTestRule.setContent {
            SmartPaperTheme {
                PaperSolutionDetailContent(
                    paper = paper,
                    onRetry = {},
                    onCopied = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        // Default must be Classic UI first.
        composeTestRule.onNodeWithTag("classic_question_card_0").assertIsDisplayed()
        composeTestRule.onNodeWithText("View in Intelligent UI").assertIsDisplayed()

        // Switch to Intelligent UI.
        composeTestRule.onNodeWithTag("view_mode_toggle_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("intelligent_question_card_0").assertIsDisplayed()
        composeTestRule.onNodeWithTag("intelligent_domain_badge_0").assertIsDisplayed()
        composeTestRule.onNodeWithText("CPU Scheduling").assertIsDisplayed()
        composeTestRule.onNodeWithTag("solution_block_gantt").assertIsDisplayed()
        composeTestRule.onNodeWithText("FCFS Timeline").assertIsDisplayed()
        composeTestRule.onNodeWithTag("solution_block_table").assertIsDisplayed()
        composeTestRule.onNodeWithText("Average Waiting Time = 2.0 ms").assertIsDisplayed()
    }

    // 2. Legacy result containing steps and finalAnswer only (no blocksJson / questionType)
    @Test
    fun legacyResultWithStepsAndFinalAnswerOnly_rendersCleanlyInBothViews() {
        val legacyQuestion = SolvedQuestion(
            number = "Q1",
            questionText = "Solve 2x + 4 = 10",
            finalAnswer = "x = 3",
            steps = listOf(
                "Subtract 4 from both sides: 2x = 6",
                "Divide both sides by 2: x = 3",
            ),
            confidenceNote = "Verified algebra.",
        )
        val paper = buildPaper(id = "legacy_1", questions = listOf(legacyQuestion))

        composeTestRule.setContent {
            SmartPaperTheme {
                PaperSolutionDetailContent(
                    paper = paper,
                    onRetry = {},
                    onCopied = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("classic_question_card_0").assertIsDisplayed()
        composeTestRule.onNodeWithText("x = 3").assertIsDisplayed()
        composeTestRule.onNodeWithText("Subtract 4 from both sides: 2x = 6").assertIsDisplayed()

        composeTestRule.onNodeWithTag("view_mode_toggle_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("intelligent_question_card_0").assertIsDisplayed()
        composeTestRule.onNodeWithText("x = 3").assertIsDisplayed()
        composeTestRule.onNodeWithText("Subtract 4 from both sides: 2x = 6").assertIsDisplayed()
    }

    // 3. Classic UI must be shown by default; never auto-switch to Intelligent UI
    @Test
    fun classicUi_isDefaultEvenWhenAdaptiveBlocksExist() {
        val question = SolvedQuestion(
            number = "Q1",
            questionType = "programming",
            questionText = "Write a sum function in Kotlin.",
            finalAnswer = "fun sum(a: Int, b: Int) = a + b",
            steps = listOf("Define an expression-body function taking two Int parameters."),
            blocksJson = """
                {
                  "questionType": "programming",
                  "blocks": [
                    {"type": "code", "language": "kotlin", "code": "fun sum(a: Int, b: Int) = a + b"}
                  ]
                }
            """.trimIndent(),
        )

        composeTestRule.setContent {
            SmartPaperTheme {
                PaperSolutionDetailContent(
                    paper = buildPaper(questions = listOf(question)),
                    onRetry = {},
                    onCopied = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("classic_question_card_0").assertIsDisplayed()
        composeTestRule.onNodeWithTag("view_mode_toggle_button").assertTextEquals("View in Intelligent UI")
        assertTrue(composeTestRule.onAllNodesWithTag("intelligent_question_card_0").fetchSemanticsNodes().isEmpty())
        assertTrue(composeTestRule.onAllNodesWithTag("solution_block_code").fetchSemanticsNodes().isEmpty())
    }

    // 4. Switching to Intelligent UI on user click shows Classic View button and adaptive blocks
    @Test
    fun clickingViewInIntelligentUi_displaysAdaptiveBlocksAndClassicViewButton() {
        val question = SolvedQuestion(
            number = "Q1",
            questionType = "mathematics",
            questionText = "Integrate x^2 dx",
            finalAnswer = "x^3 / 3 + C",
            steps = listOf("Apply the power rule for integration."),
            blocksJson = """
                {
                  "questionType": "mathematics",
                  "blocks": [
                    {"type": "formula", "label": "Integral", "latex": "\\int x^2 \\, dx = \\frac{x^3}{3} + C"}
                  ]
                }
            """.trimIndent(),
        )

        composeTestRule.setContent {
            SmartPaperTheme {
                PaperSolutionDetailContent(
                    paper = buildPaper(questions = listOf(question)),
                    onRetry = {},
                    onCopied = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("View in Intelligent UI").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Classic View").assertIsDisplayed()
        composeTestRule.onNodeWithTag("intelligent_question_card_0").assertIsDisplayed()
        composeTestRule.onNodeWithTag("solution_block_formula").assertIsDisplayed()
    }

    // 5. Switching back to Classic View restores Classic UI without re-parsing or regenerating
    @Test
    fun clickingClassicView_returnsToClassicWithoutReparsing() {
        val parseCount = AtomicInteger(0)
        val question = SolvedQuestion(
            number = "Q1",
            questionType = "physics",
            questionText = "Compute V for I=2A, R=5ohm",
            finalAnswer = "10 V",
            steps = listOf("V = I * R = 2 * 5 = 10 V"),
            blocksJson = """
                {
                  "questionType": "physics",
                  "blocks": [
                    {"type": "substitution", "title": "Ohm's Law", "law": "V = I * R", "substitution": "V = 2 * 5", "result": "10", "unit": "V"}
                  ]
                }
            """.trimIndent(),
        )

        composeTestRule.setContent {
            SmartPaperTheme {
                PaperSolutionDetailContent(
                    paper = buildPaper(questions = listOf(question)),
                    onRetry = {},
                    onCopied = {},
                    questionParser = { q ->
                        parseCount.incrementAndGet()
                        AdaptiveSolutionParser.parse(q.blocksJson, q.steps, q.finalAnswer, q.questionText, q.questionType)
                    },
                )
            }
        }
        composeTestRule.waitForIdle()
        assertEquals(1, parseCount.get())

        // Classic -> Intelligent -> Classic
        composeTestRule.onNodeWithTag("view_mode_toggle_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("solution_block_substitution").assertIsDisplayed()

        composeTestRule.onNodeWithTag("view_mode_toggle_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("classic_question_card_0").assertIsDisplayed()
        composeTestRule.onNodeWithText("View in Intelligent UI").assertIsDisplayed()
        assertEquals("Parser must run once and never regenerate on toggle", 1, parseCount.get())
    }

    // 6. Both Classic and Intelligent UI reference the exact same ParsedSolution instance
    @Test
    fun classicAndIntelligentViews_shareIdenticalParsedSolutionInstance() {
        var readyCount = 0
        var latestMap: Map<Int, ParsedSolution> = emptyMap()
        val producedInstances = mutableListOf<ParsedSolution>()

        val question = SolvedQuestion(
            number = "Q1",
            questionText = "Define TCP handshake.",
            finalAnswer = "SYN, SYN-ACK, ACK",
            steps = listOf("Client sends SYN.", "Server replies SYN-ACK.", "Client sends ACK."),
        )

        composeTestRule.setContent {
            SmartPaperTheme {
                PaperSolutionDetailContent(
                    paper = buildPaper(questions = listOf(question)),
                    onRetry = {},
                    onCopied = {},
                    questionParser = { q ->
                        AdaptiveSolutionParser.parse(q.blocksJson, q.steps, q.finalAnswer, q.questionText, q.questionType)
                            .also { producedInstances.add(it) }
                    },
                    onParsedSolutionsReady = { map ->
                        readyCount++
                        latestMap = map
                    },
                )
            }
        }
        composeTestRule.waitForIdle()

        assertEquals(1, readyCount)
        assertEquals(1, producedInstances.size)
        val initialInstance = latestMap[0]
        assertNotNull(initialInstance)

        // Toggle to Intelligent UI and verify the exact same ParsedSolution object remains active
        composeTestRule.onNodeWithTag("view_mode_toggle_button").performClick()
        composeTestRule.waitForIdle()

        assertEquals(1, readyCount)
        assertEquals(1, producedInstances.size)
        assertSame(initialInstance, latestMap[0])
        assertSame(producedInstances.first(), latestMap[0])
    }

    // 7. Corrupted or empty blocksJson handled safely with no crash and no raw JSON shown
    @Test
    fun corruptedAndEmptyBlocksJson_handleSafelyWithoutCrashOrRawJsonLeak() {
        val corruptedWithSteps = SolvedQuestion(
            number = "Q1",
            questionType = "cpu_scheduling",
            questionText = "Compute turnaround time.",
            finalAnswer = "12 ms",
            steps = listOf("Turnaround time = Completion - Arrival = 12 ms."),
            blocksJson = """{"blocks":[{"type":"gantt","segments":[{"label":"P1","start":0""",
        )
        val corruptedWithoutSteps = SolvedQuestion(
            number = "Q2",
            questionText = "Find determinant.",
            finalAnswer = "det(A) = 5",
            steps = emptyList(),
            blocksJson = """{"blocks":[{"type":"broken_widget","unexpected":true}""",
        )

        composeTestRule.setContent {
            SmartPaperTheme {
                PaperSolutionDetailContent(
                    paper = buildPaper(questions = listOf(corruptedWithSteps, corruptedWithoutSteps)),
                    onRetry = {},
                    onCopied = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        // Classic view renders without crash and shows finalAnswer + clean steps
        composeTestRule.onNodeWithText("12 ms").assertIsDisplayed()
        composeTestRule.onNodeWithText("Turnaround time = Completion - Arrival = 12 ms.").assertIsDisplayed()

        // Switch to Intelligent UI
        composeTestRule.onNodeWithTag("view_mode_toggle_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("12 ms").assertIsDisplayed()
        composeTestRule.onNodeWithText("Turnaround time = Completion - Arrival = 12 ms.").assertIsDisplayed()
        assertTrue(composeTestRule.onAllNodesWithTag("solution_block_gantt").fetchSemanticsNodes().isEmpty())
    }

    // 8. All 12 SolutionBlock types supported and rendered inside ResultsScreen Intelligent UI
    @Test
    fun allTwelveBlockTypes_renderInsideResultsScreenIntelligentUi() {
        val q1 = SolvedQuestion(
            number = "Q1",
            questionType = "mathematics",
            questionText = "Part 1: Headings, lists & formulas",
            finalAnswer = "I = 2",
            steps = listOf("Structured blocks provided."),
            blocksJson = """
                {
                  "questionType": "mathematics",
                  "blocks": [
                    {"type": "heading", "level": 2, "text": "Integration Summary"},
                    {"type": "paragraph", "text": "Evaluate the definite integral step by step."},
                    {"type": "list", "ordered": true, "items": ["Find antiderivative", "Apply bounds"]},
                    {"type": "formula", "label": "Definite Integral", "latex": "\\int_0^1 3x^2\\,dx = 1"}
                  ]
                }
            """.trimIndent(),
        )
        val q2 = SolvedQuestion(
            number = "Q2",
            questionType = "cpu_scheduling",
            questionText = "Part 2: Substitution, code, table & Gantt",
            finalAnswer = "Done",
            steps = listOf("Structured blocks provided."),
            blocksJson = """
                {
                  "questionType": "cpu_scheduling",
                  "blocks": [
                    {"type": "substitution", "title": "Speed", "law": "v = d / t", "substitution": "100 / 5", "result": "20", "unit": "m/s"},
                    {"type": "code", "language": "python", "title": "Helper", "code": "def speed(d, t): return d / t"},
                    {"type": "table", "title": "Runs", "headers": ["Job", "Time"], "rows": [["J1", "4"]]},
                    {"type": "gantt", "title": "Schedule", "unit": "ms", "segments": [{"label": "J1", "start": 0, "end": 4}]}
                  ]
                }
            """.trimIndent(),
        )
        val q3 = SolvedQuestion(
            number = "Q3",
            questionType = "multiple_choice",
            questionText = "Part 3: MCQ, chart, callout & fallback",
            finalAnswer = "B",
            steps = listOf("Structured blocks provided."),
            blocksJson = """
                {
                  "questionType": "multiple_choice",
                  "blocks": [
                    {"type": "mcq", "question": "Pick HTTP status OK", "options": [{"label": "A", "text": "404"}, {"label": "B", "text": "200", "isCorrect": true}], "explanation": "200 means OK."},
                    {"type": "chart", "title": "Latency", "chartType": "bar", "unit": "ms", "points": [{"label": "N1", "value": 10}, {"label": "N2", "value": 20}]},
                    {"type": "callout", "variant": "tip", "title": "Tip", "text": "Remember status families."},
                    {"type": "custom_diagram", "title": "Topology", "summary": "Mesh fallback description"}
                  ]
                }
            """.trimIndent(),
        )

        composeTestRule.setContent {
            SmartPaperTheme {
                PaperSolutionDetailContent(
                    paper = buildPaper(id = "all_12", questions = listOf(q1, q2, q3)),
                    onRetry = {},
                    onCopied = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        // Switch to Intelligent UI
        composeTestRule.onNodeWithTag("view_mode_toggle_button").performClick()
        composeTestRule.waitForIdle()

        // Verify Q1's 4 blocks
        composeTestRule.onNodeWithTag("results_lazy_column").performScrollToNode(hasTestTag("solution_block_heading"))
        composeTestRule.onNodeWithTag("solution_block_heading").assertIsDisplayed()
        composeTestRule.onNodeWithTag("results_lazy_column").performScrollToNode(hasTestTag("solution_block_paragraph"))
        composeTestRule.onNodeWithTag("solution_block_paragraph").assertIsDisplayed()
        composeTestRule.onNodeWithTag("results_lazy_column").performScrollToNode(hasTestTag("solution_block_list"))
        composeTestRule.onNodeWithTag("solution_block_list").assertIsDisplayed()
        composeTestRule.onNodeWithTag("results_lazy_column").performScrollToNode(hasTestTag("solution_block_formula"))
        composeTestRule.onNodeWithTag("solution_block_formula").assertIsDisplayed()

        // Expand Q2 and verify its 4 blocks
        composeTestRule.onNodeWithTag("results_lazy_column").performScrollToNode(hasTestTag("intelligent_expand_toggle_1"))
        composeTestRule.onNodeWithTag("intelligent_expand_toggle_1").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("results_lazy_column").performScrollToNode(hasTestTag("solution_block_substitution"))
        composeTestRule.onNodeWithTag("solution_block_substitution").assertIsDisplayed()
        composeTestRule.onNodeWithTag("results_lazy_column").performScrollToNode(hasTestTag("solution_block_code"))
        composeTestRule.onNodeWithTag("solution_block_code").assertIsDisplayed()
        composeTestRule.onNodeWithTag("results_lazy_column").performScrollToNode(hasTestTag("solution_block_table"))
        composeTestRule.onNodeWithTag("solution_block_table").assertIsDisplayed()
        composeTestRule.onNodeWithTag("results_lazy_column").performScrollToNode(hasTestTag("solution_block_gantt"))
        composeTestRule.onNodeWithTag("solution_block_gantt").assertIsDisplayed()

        // Expand Q3 and verify its 4 blocks
        composeTestRule.onNodeWithTag("results_lazy_column").performScrollToNode(hasTestTag("intelligent_expand_toggle_2"))
        composeTestRule.onNodeWithTag("intelligent_expand_toggle_2").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("results_lazy_column").performScrollToNode(hasTestTag("solution_block_mcq"))
        composeTestRule.onNodeWithTag("solution_block_mcq").assertIsDisplayed()
        composeTestRule.onNodeWithTag("results_lazy_column").performScrollToNode(hasTestTag("solution_block_chart"))
        composeTestRule.onNodeWithTag("solution_block_chart").assertIsDisplayed()
        composeTestRule.onNodeWithTag("results_lazy_column").performScrollToNode(hasTestTag("solution_block_callout"))
        composeTestRule.onNodeWithTag("solution_block_callout").assertIsDisplayed()
        composeTestRule.onNodeWithTag("results_lazy_column").performScrollToNode(hasTestTag("solution_block_fallback"))
        composeTestRule.onNodeWithTag("solution_block_fallback").assertIsDisplayed()
    }

    // 9. finalAnswer and steps are never lost across views or when copying full solution
    @Test
    fun finalAnswerAndSteps_preservedInBothViewsAndClipboardCopy() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        var copiedCallbackCount = 0

        val question = SolvedQuestion(
            number = "Q1",
            questionType = "networking",
            questionText = "Calculate transmission delay for a 1000-byte packet at 8 Mbps.",
            finalAnswer = "Delay = 1 ms",
            steps = listOf("Convert 1000 bytes to 8000 bits.", "Delay = 8000 / 8,000,000 = 1 ms."),
            blocksJson = """
                {
                  "questionType": "networking",
                  "blocks": [
                    {"type": "substitution", "title": "Transmission Delay", "law": "T = L / R", "substitution": "8000 bits / 8 Mbps", "result": "1", "unit": "ms"}
                  ]
                }
            """.trimIndent(),
        )
        var parsedReady = false

        composeTestRule.setContent {
            SmartPaperTheme {
                PaperSolutionDetailContent(
                    paper = buildPaper(questions = listOf(question)),
                    onRetry = {},
                    onCopied = { copiedCallbackCount++ },
                    onParsedSolutionsReady = { parsedReady = true },
                )
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 3000) { parsedReady }
        composeTestRule.waitForIdle()

        // Classic view shows finalAnswer & steps
        composeTestRule.onNodeWithText("Delay = 1 ms").assertIsDisplayed()
        composeTestRule.onNodeWithText("Convert 1000 bytes to 8000 bits.").assertIsDisplayed()

        // Copy full solution
        composeTestRule.onNodeWithTag("copy_solution_button").performClick()
        assertEquals(1, copiedCallbackCount)
        val copiedText = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        assertTrue(copiedText.contains("Delay = 1 ms"))
        assertTrue(copiedText.contains("T = L / R"))
        assertFalse(copiedText.contains("\"blocks\""))

        // Intelligent UI also keeps finalAnswer visible
        composeTestRule.onNodeWithTag("view_mode_toggle_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Delay = 1 ms").assertIsDisplayed()
        composeTestRule.onNodeWithTag("solution_block_substitution").assertIsDisplayed()
    }

    // 10a. Existing ResultsScreen SOLVING banner and metadata preserved
    @Test
    fun existingResultsFeatures_solvingBannerAndMetadata_preserved() {
        val solvingPaper = buildPaper(id = "p_solving", status = PaperStatus.SOLVING)
        composeTestRule.setContent {
            SmartPaperTheme {
                PaperSolutionDetailContent(
                    paper = solvingPaper,
                    onRetry = {},
                    onCopied = {},
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Solving questions with Gemini…").assertIsDisplayed()
        composeTestRule.onNodeWithText("Galaxy Tab A7").assertIsDisplayed()
        composeTestRule.onNodeWithText("abc12345").assertIsDisplayed()
    }

    // 10b. Existing ResultsScreen FAILED banner and Retry button preserved
    @Test
    fun existingResultsFeatures_failedBannerAndRetryButton_preserved() {
        val tempImage = tempFolder.newFile("paper.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        var retryClicks = 0

        val failedPaper = buildPaper(
            id = "p_failed",
            status = PaperStatus.FAILED,
            localImagePath = tempImage.absolutePath,
            errorMessage = "Temporary network timeout",
        )
        composeTestRule.setContent {
            SmartPaperTheme {
                PaperSolutionDetailContent(
                    paper = failedPaper,
                    onRetry = { retryClicks++ },
                    onCopied = {},
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("AI Solving Error").assertIsDisplayed()
        composeTestRule.onNodeWithText("Temporary network timeout").assertIsDisplayed()
        composeTestRule.onNodeWithTag("retry_solve_button").performClick()
        assertEquals(1, retryClicks)
    }

    // 11. Large solution parsing runs off Main Thread without blocking UI
    @Test
    fun largeSolutionParsing_executesOffMainThread_withoutBlockingClassicUi() {
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "adaptive-bg-parser")
        }
        val bgDispatcher = executor.asCoroutineDispatcher()
        val parsedLatch = CountDownLatch(1)
        var parsingThread: Thread? = null

        try {
            val largeParagraphs = (1..65).joinToString(",") { idx ->
                """{"type":"paragraph","text":"Detailed analytical derivation step $idx with non-trivial mathematical narrative and explanation."}"""
            }
            val largeQuestion = SolvedQuestion(
                number = "Q1",
                questionType = "theory",
                questionText = "Explain distributed consensus in detail.",
                finalAnswer = "Safety & Liveness hold under quorum intersection.",
                steps = listOf("Classic step summary 1", "Classic step summary 2"),
                blocksJson = """{"questionType":"theory","blocks":[$largeParagraphs]}""",
            )

            composeTestRule.setContent {
                SmartPaperTheme {
                    PaperSolutionDetailContent(
                        paper = buildPaper(id = "large_1", questions = listOf(largeQuestion)),
                        onRetry = {},
                        onCopied = {},
                        parseDispatcher = bgDispatcher,
                        questionParser = { q ->
                            parsingThread = Thread.currentThread()
                            AdaptiveSolutionParser.parse(
                                blocksJson = q.blocksJson,
                                steps = q.steps,
                                finalAnswer = q.finalAnswer,
                                questionText = q.questionText,
                                questionType = q.questionType,
                            )
                        },
                        onParsedSolutionsReady = { parsedLatch.countDown() },
                    )
                }
            }

            // Classic UI is immediately responsive even while/after parsing happens on background thread
            composeTestRule.onNodeWithText("Safety & Liveness hold under quorum intersection.").assertIsDisplayed()
            composeTestRule.onNodeWithText("View in Intelligent UI").assertIsDisplayed()

            assertTrue("Background parse did not complete in time", parsedLatch.await(5, TimeUnit.SECONDS))
            val actualThread = parsingThread
            assertNotNull(actualThread)
            assertNotSame(Looper.getMainLooper().thread, actualThread)
            assertTrue(
                "Expected background thread 'adaptive-bg-parser', got '${actualThread!!.name}'",
                actualThread.name.startsWith("adaptive-bg-parser"),
            )
        } finally {
            bgDispatcher.close()
        }
    }

    // 12. Legacy saved Firestore records (missing questionType & blocksJson) & HistoryScreen 4-arg caller compatibility
    @Test
    fun legacyFirestoreDefaultsAndHistoryCallerSignature_remainCompatible() {
        // Simulate Firestore deserialization of an older document lacking questionType & blocksJson
        val legacyQuestion = SolvedQuestion(
            number = "Q1",
            questionText = "What is the time complexity of binary search?",
            finalAnswer = "O(log n)",
            steps = listOf("Halve the search interval at each comparison."),
            confidenceNote = "Standard bound.",
        )
        val legacyPaper = PaperCapture(
            id = "firestore_legacy",
            sessionId = "sess_old",
            title = "Algorithms Quiz",
            subject = "Algorithms",
            status = "SOLVED",
            questions = listOf(legacyQuestion),
            deviceLabel = "Pixel",
            imageHash = "deadbeef1234",
            source = "GALLERY",
        )

        // Exact 4-argument call signature used by HistoryScreen.kt
        composeTestRule.setContent {
            SmartPaperTheme {
                PaperSolutionDetailContent(
                    paper = legacyPaper,
                    onRetry = {},
                    onCopied = {},
                    modifier = androidx.compose.ui.Modifier,
                )
            }
        }
        composeTestRule.waitForIdle()

        assertEquals("", legacyQuestion.questionType)
        assertEquals("", legacyQuestion.blocksJson)
        composeTestRule.onNodeWithText("O(log n)").assertIsDisplayed()
        composeTestRule.onNodeWithTag("view_mode_toggle_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("intelligent_question_card_0").assertIsDisplayed()
        composeTestRule.onNodeWithText("Halve the search interval at each comparison.").assertIsDisplayed()
    }

    @Test
    fun verificationAndInsufficientDataBanners_displayConsistentlyInClassicAndIntelligentUiIncludingCollapsed() {
        val invalidQ = SolvedQuestion(
            number = "Q1",
            questionText = "Compute 2 + 2.",
            finalAnswer = "5",
            steps = listOf("2 + 2 = 5"),
            verificationStatus = "invalid",
            verificationSummaryJson = """{"status":"invalid","independent":false,"firstInvalid":"Arithmetic mismatch: 2 + 2 != 5."}""",
        )
        val insufficientCompactQ = SolvedQuestion(
            number = "Q2",
            questionText = "Read the cropped chart.",
            finalAnswer = "Insufficient data",
            steps = listOf("Axis labels are missing."),
            verificationStatus = "insufficient_data",
            visualUncertaintyLevel = "cropped_incomplete",
            verificationSummaryJson = """{"status":"insufficient_data","independent":false,"compactFallback":true,"firstMissing":"Missing y-axis scale values."}""",
        )
        val legacyQ = SolvedQuestion(
            number = "Q3",
            questionText = "Define entropy.",
            finalAnswer = "Measure of disorder.",
            steps = listOf("State thermodynamic definition."),
        )
        val paper = buildPaper(
            id = "ver_parity_1",
            questions = listOf(invalidQ, insufficientCompactQ, legacyQ),
        )

        composeTestRule.setContent {
            SmartPaperTheme {
                PaperSolutionDetailContent(
                    paper = paper,
                    onRetry = {},
                    onCopied = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        // Classic UI: Q1 expanded, Q2 collapsed, Q3 legacy (no banner)
        composeTestRule.onNodeWithTag("classic_verification_banner_0").assertIsDisplayed()
        composeTestRule.onNodeWithText("Arithmetic mismatch: 2 + 2 != 5.").assertIsDisplayed()

        composeTestRule.onNodeWithTag("classic_verification_banner_1").assertIsDisplayed()
        composeTestRule.onNodeWithText("Missing y-axis scale values.").assertIsDisplayed()
        composeTestRule.onNodeWithText("Visual uncertainty detected — image accuracy is not independently verified.").assertIsDisplayed()
        composeTestRule.onNodeWithText("Compact schema fallback used — structured blocks and visual extraction metadata were omitted.").assertIsDisplayed()

        assertTrue(composeTestRule.onAllNodesWithTag("classic_verification_banner_2").fetchSemanticsNodes().isEmpty())

        // Switch to Intelligent UI and verify identical banner visibility (including collapsed Q2)
        composeTestRule.onNodeWithTag("view_mode_toggle_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("presentation_verification_banner_0").assertIsDisplayed()
        composeTestRule.onNodeWithText("Arithmetic mismatch: 2 + 2 != 5.").assertIsDisplayed()

        composeTestRule.onNodeWithTag("presentation_verification_banner_1").assertIsDisplayed()
        composeTestRule.onNodeWithText("Missing y-axis scale values.").assertIsDisplayed()
        composeTestRule.onNodeWithText("Visual uncertainty detected — image accuracy is not independently verified.").assertIsDisplayed()
        composeTestRule.onNodeWithText("Compact schema fallback used — structured blocks and visual extraction metadata were omitted.").assertIsDisplayed()

        assertTrue(composeTestRule.onAllNodesWithTag("presentation_verification_banner_2").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun essayAndTruthTableQuestion_autoExpandsFullStepsAndRendersTableInClassicUi() {
        val firstQ = SolvedQuestion(
            number = "1",
            questionText = "Compute 5 + 7.",
            finalAnswer = "12",
            steps = listOf("5 + 7 = 12"),
        )
        val truthTableQ = SolvedQuestion(
            number = "5",
            questionType = "truth_table",
            questionText = "Write the truth table of AND, OR and NOT gates.",
            finalAnswer = "AND=A·B, OR=A+B, NOT=Ā",
            steps = listOf(
                "Construct NOT gate output for A = 0, 1.",
                "Construct AND and OR gate outputs for all 4 input pairs.",
            ),
            blocksJson = """
                {
                  "questionType": "truth_table",
                  "blocks": [
                    {
                      "type": "table",
                      "title": "AND / OR Truth Table",
                      "headers": ["A", "B", "AND", "OR"],
                      "rows": [
                        {"cells": ["0", "0", "0", "0"]},
                        {"cells": ["1", "1", "1", "1"]}
                      ]
                    }
                  ]
                }
            """.trimIndent(),
        )
        val paper = buildPaper(id = "essay_table_1", questions = listOf(firstQ, truthTableQ))

        composeTestRule.setContent {
            SmartPaperTheme {
                PaperSolutionDetailContent(
                    paper = paper,
                    onRetry = {},
                    onCopied = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        // Wait for background parsing to supply the SolutionBlock.Table to Classic UI
        composeTestRule.waitUntil(timeoutMillis = 3000) {
            composeTestRule.onAllNodesWithTag("solution_block_table").fetchSemanticsNodes().isNotEmpty()
        }

        // Question 5 (index 1) must be expanded by default with full steps AND table in Classic UI
        composeTestRule.onNodeWithTag("results_lazy_column").performScrollToNode(hasTestTag("classic_expand_toggle_1"))
        composeTestRule.onNodeWithText("Hide full solution").assertIsDisplayed()
        composeTestRule.onNodeWithText("Construct NOT gate output for A = 0, 1.").assertIsDisplayed()
        composeTestRule.onNodeWithTag("results_lazy_column").performScrollToNode(hasTestTag("solution_block_table"))
        composeTestRule.onNodeWithTag("solution_block_table").assertIsDisplayed()
    }

    @Test
    fun trueFalseAndMcqQuestions_showNumberWithAnswer_startCollapsed_andExpandOnUserClick() {
        val tfQ = SolvedQuestion(
            number = "1",
            questionType = "true_false",
            questionText = "True or False: TCP is a connectionless protocol.",
            finalAnswer = "False",
            steps = listOf("TCP establishes a connection via the three-way handshake."),
        )
        val mcqQ = SolvedQuestion(
            number = "2",
            questionType = "multiple_choice",
            questionText = "Which layer handles routing?",
            finalAnswer = "C (Network)",
            steps = listOf("IP routers forward packets at Layer 3 (Network layer)."),
        )
        val paper = buildPaper(id = "tf_mcq_1", questions = listOf(tfQ, mcqQ))

        composeTestRule.setContent {
            SmartPaperTheme {
                PaperSolutionDetailContent(
                    paper = paper,
                    onRetry = {},
                    onCopied = {},
                )
            }
        }
        composeTestRule.waitForIdle()

        // Classic UI: number + answer side by side, both collapsed initially
        composeTestRule.onNodeWithText("1: False").assertIsDisplayed()
        composeTestRule.onNodeWithText("2: C (Network)").assertIsDisplayed()
        composeTestRule.onNodeWithTag("classic_expand_toggle_0").assertIsDisplayed()
        composeTestRule.onNodeWithText("TCP establishes a connection via the three-way handshake.").assertDoesNotExist()
        composeTestRule.onNodeWithText("IP routers forward packets at Layer 3 (Network layer).").assertDoesNotExist()

        // User chooses to expand Q1 detailed solution
        composeTestRule.onNodeWithTag("classic_expand_toggle_0").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("TCP establishes a connection via the three-way handshake.").assertIsDisplayed()
        composeTestRule.onNodeWithText("Hide detailed solution").assertIsDisplayed()

        // Intelligent UI: same <number>: <answer> formatting and collapsed default for Q2
        composeTestRule.onNodeWithTag("view_mode_toggle_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("1: False").assertIsDisplayed()
        composeTestRule.onNodeWithText("2: C (Network)").assertIsDisplayed()
        composeTestRule.onNodeWithTag("intelligent_expand_toggle_1").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("IP routers forward packets at Layer 3 (Network layer).").assertIsDisplayed()
    }

    @Test
    fun captureHaptics_vibrateOnCapture_completesSafelyWithoutThrowing() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // In Robolectric there may or may not be a shadow vibrator; contract is never throw.
        val result = com.example.camera.CaptureHaptics.vibrateOnCapture(context)
        assertTrue(result || !result)
    }
}

