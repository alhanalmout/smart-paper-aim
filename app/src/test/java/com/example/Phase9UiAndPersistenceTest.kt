package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.data.CaptureSource
import com.example.data.PaperCapture
import com.example.data.PaperStatus
import com.example.data.PreferencesRepository
import com.example.data.PreferredLanguage
import com.example.data.SolvedQuestion
import com.example.orchestrator.ConsolidatedVerificationStatus
import com.example.pipeline.PipelineMetadataSerializer
import com.example.pipeline.PipelineStage
import com.example.pipeline.PipelineStageStatus
import com.example.pipeline.SmartPaperPipelineCoordinator
import com.example.ui.screens.PaperSolutionDetailContent
import com.example.ui.solution.AdaptiveSolutionParser
import com.example.ui.solution.ParsedSolution
import com.example.ui.theme.SmartPaperTheme
import com.example.viewmodel.SmartPaperViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Deterministic Phase 9 UI, ViewModel, Persistence, Recovery, Cancellation, and Duplicate-Guard
 * Integration Tests covering scenarios 30 through 37 without live Gemini or Firestore access.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class Phase9UiAndPersistenceTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun createVm(
        repo: FakeSmartPaperRepository,
        solver: FakePaperSolverGateway,
    ): SmartPaperViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferencesRepository(context)
        return SmartPaperViewModel(
            repository = repo,
            preferences = prefs,
            solver = solver,
            appContext = context,
            currentUserId = "test_uid_1",
            pipelineCoordinator = SmartPaperPipelineCoordinator(solver = solver),
        )
    }

    @Test
    fun scenario30_31_32_classicDefault_intelligentOptional_andZeroExtraCallsOnViewSwitch() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = FakeSmartPaperRepository()
        val solver = FakePaperSolverGateway { _, _, _ ->
            Result.success(
                Phase9Fixtures.paperOf(
                    subject = "Mathematics",
                    questionType = "mathematics",
                    questionText = "Evaluate 6 * 7.",
                    finalAnswer = "42",
                    steps = listOf("6 * 7 = 42"),
                    blocksJson = """[{"type":"formula","latex":"6 \\times 7 = 42"}]""",
                )
            )
        }
        val vm = SmartPaperViewModel(
            repository = repo,
            preferences = PreferencesRepository(context),
            solver = solver,
            appContext = context,
            currentUserId = "test_uid_1",
        )
        val paper = PaperCapture(
            id = "p_ui_1",
            sessionId = "TEST-1001",
            status = PaperStatus.SOLVED.name,
            subject = "Mathematics",
            title = "UI Mode Check",
            questions = listOf(
                SolvedQuestion(
                    number = "Q1",
                    questionText = "Evaluate 6 * 7.",
                    finalAnswer = "42",
                    steps = listOf("6 * 7 = 42"),
                    questionType = "mathematics",
                    blocksJson = """[{"type":"formula","latex":"6 \\times 7 = 42"}]""",
                    academicDomain = "mathematics",
                    verificationStatus = ConsolidatedVerificationStatus.VERIFIED.key,
                    verificationSummaryJson = """{"status":"verified","independent":true,"visualVerified":false}""",
                )
            ),
        )

        val parseCalls = AtomicInteger(0)
        var capturedParsed: Map<Int, ParsedSolution>? = null
        val testDispatcher = UnconfinedTestDispatcher()

        composeTestRule.setContent {
            SmartPaperTheme {
                PaperSolutionDetailContent(
                    paper = paper,
                    onRetry = {},
                    onCopied = {},
                    parseDispatcher = testDispatcher,
                    questionParser = { q ->
                        parseCalls.incrementAndGet()
                        AdaptiveSolutionParser.parse(q.blocksJson, q.steps, q.finalAnswer, q.questionText, q.questionType)
                    },
                    onParsedSolutionsReady = { capturedParsed = it },
                    presentationContextProvider = { idx, q, parsed ->
                        vm.getPresentationContext(paper.id, idx, q, parsed)
                    },
                )
            }
        }
        composeTestRule.waitForIdle()

        // 30: Classic UI is default
        composeTestRule.onNodeWithTag("classic_question_card_0").assertIsDisplayed()
        composeTestRule.onNodeWithTag("intelligent_question_card_0").assertDoesNotExist()
        val firstParsedRef = capturedParsed?.get(0)
        assertNotNull(firstParsedRef)

        // 31: Intelligent UI is opt-in
        composeTestRule.onNodeWithTag("view_mode_toggle_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("intelligent_question_card_0").assertIsDisplayed()

        // 32: Zero extra Gemini calls and same ParsedSolution reference reused
        assertEquals(0, solver.callCount.get())
        assertEquals(1, parseCalls.get())
        assertSame(firstParsedRef, capturedParsed?.get(0))

        // Switch back to Classic — still zero extra calls or parses
        composeTestRule.onNodeWithTag("view_mode_toggle_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("classic_question_card_0").assertIsDisplayed()
        assertEquals(0, solver.callCount.get())
        assertEquals(1, parseCalls.get())
    }

    @Test
    fun scenario33_34_saveAndReloadStructuredMetadata_andLegacyBackwardCompatibility() = runTest {
        val repo = FakeSmartPaperRepository()
        val solver = FakePaperSolverGateway { _, _, _ ->
            Result.success(
                Phase9Fixtures.paperOf(
                    subject = "Mathematics",
                    questionType = "mathematics",
                    questionText = "Evaluate 8 * 5.",
                    finalAnswer = "40",
                    steps = listOf("8 * 5 = 40"),
                    blocksJson = """[{"type":"paragraph","text":"8 * 5 = 40"}]""",
                )
            )
        }
        val vm = createVm(repo, solver)
        val paperId = repo.createPaperCapture(
            sessionId = "TEST-1001",
            memberUids = listOf("test_uid_1"),
            deviceLabel = "Pixel Test",
            imageHashHex = "AABBCCDD11223344",
            source = CaptureSource.CAMERA_MANUAL,
            language = PreferredLanguage.ENGLISH,
            title = "Pending",
            sharpnessScore = 100.0,
            localImagePath = null,
        ).getOrThrow()

        // 33: Save through full ViewModel pipeline
        vm.solveAndPersistPaper("TEST-1001", paperId, Phase9Fixtures.tinyBitmap(), "AABBCCDD11223344", PreferredLanguage.ENGLISH)
        assertEquals(1, repo.updateSolvedCount.get())
        val saved = repo.papersFlow.value.single { it.id == paperId }
        assertEquals(PaperStatus.SOLVED.name, saved.status)
        assertTrue(saved.pipelineTraceSummary.isNotBlank())
        val savedQ = saved.questions.single()
        assertEquals("mathematics", savedQ.academicDomain)
        assertEquals(ConsolidatedVerificationStatus.VERIFIED.key, savedQ.verificationStatus)
        assertTrue(savedQ.presentationProfileId.isNotBlank())

        // Simulate app restart (new VM with empty in-memory cache) reading saved record
        val reloadedVm = createVm(repo, solver)
        val parsed = AdaptiveSolutionParser.parse(savedQ.blocksJson, savedQ.steps, savedQ.finalAnswer, savedQ.questionText, savedQ.questionType)
        val restoredCtx = reloadedVm.getPresentationContext(saved.id, 0, savedQ, parsed)
        assertEquals("mathematics", restoredCtx.academicDomainHint?.key)
        val restoredSummary = PipelineMetadataSerializer.decodePersistedVerificationSummary(savedQ)
        assertNotNull(restoredSummary)
        assertEquals(ConsolidatedVerificationStatus.VERIFIED, restoredSummary?.overallStatus)
        assertEquals(1, solver.callCount.get())

        // 34: Legacy saved question without Phase 4/7/8 fields renders safely without fake VERIFIED
        val legacyQ = SolvedQuestion(
            number = "Q1",
            questionText = "Legacy question",
            finalAnswer = "x = 2",
            steps = listOf("Divide by 2"),
        )
        assertEquals(null, PipelineMetadataSerializer.decodePersistedVerificationSummary(legacyQ))
        val legacyCtx = reloadedVm.getPresentationContext(
            "legacy_id",
            0,
            legacyQ,
            AdaptiveSolutionParser.parse(blocksJson = "", steps = legacyQ.steps),
        )
        assertEquals(null, legacyCtx.academicDomainHint)
    }

    @Test
    fun scenario35_persistenceFailurePreservesLocalSolutionAndRecoversOnRetry() = runTest {
        val repo = FakeSmartPaperRepository()
        val solver = FakePaperSolverGateway { _, _, _ ->
            Result.success(
                Phase9Fixtures.paperOf(
                    subject = "Mathematics",
                    questionType = "mathematics",
                    questionText = "Evaluate 9 + 6.",
                    finalAnswer = "15",
                    steps = listOf("9 + 6 = 15"),
                )
            )
        }
        val vm = createVm(repo, solver)
        val paperId = repo.createPaperCapture(
            sessionId = "TEST-1001",
            memberUids = listOf("test_uid_1"),
            deviceLabel = "Pixel Test",
            imageHashHex = "1122334455667788",
            source = CaptureSource.CAMERA_MANUAL,
            language = PreferredLanguage.ENGLISH,
            title = "Pending",
            sharpnessScore = 100.0,
            localImagePath = null,
        ).getOrThrow()

        // First persist fails with network error
        repo.failNextUpdateSolved = IOException("Simulated Firestore offline error")
        vm.solveAndPersistPaper("TEST-1001", paperId, Phase9Fixtures.tinyBitmap(), "1122334455667788", PreferredLanguage.ENGLISH)

        assertTrue("Solved result must be preserved locally on persistence failure", vm.localSolvedFallbacks.value.containsKey(paperId))
        val failTrace = vm.lastPipelineTrace.value
        assertNotNull(failTrace)
        assertEquals(PipelineStage.HISTORY_PERSISTENCE, failTrace?.failedStage)
        assertEquals(
            PipelineStageStatus.FAILED,
            failTrace?.stages?.last { it.stage == PipelineStage.HISTORY_PERSISTENCE }?.status,
        )

        // Recovery retry succeeds and clears local fallback
        vm.solveAndPersistPaper("TEST-1001", paperId, Phase9Fixtures.tinyBitmap(), "1122334455667788", PreferredLanguage.ENGLISH)
        assertFalse(vm.localSolvedFallbacks.value.containsKey(paperId))
        assertEquals(1, repo.updateSolvedCount.get())
        assertEquals(
            PipelineStageStatus.EXECUTED,
            vm.lastPipelineTrace.value?.stages?.last { it.stage == PipelineStage.HISTORY_PERSISTENCE }?.status,
        )
    }

    @Test
    fun scenario36_37_cancellationPropagatesCleanly_andDuplicateSolveIsBlocked() = runTest {
        val repo = FakeSmartPaperRepository()
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val solver = FakePaperSolverGateway { _, _, _ ->
            started.complete(Unit)
            gate.await()
            Result.success(
                Phase9Fixtures.paperOf(
                    subject = "Mathematics",
                    questionText = "Evaluate 2 + 2.",
                    finalAnswer = "4",
                    steps = listOf("2 + 2 = 4"),
                )
            )
        }
        val vm = createVm(repo, solver)
        val paperId = repo.createPaperCapture(
            sessionId = "TEST-1001",
            memberUids = listOf("test_uid_1"),
            deviceLabel = "Pixel Test",
            imageHashHex = "DEADBEEF00001111",
            source = CaptureSource.CAMERA_MANUAL,
            language = PreferredLanguage.ENGLISH,
            title = "Pending",
            sharpnessScore = 100.0,
            localImagePath = null,
        ).getOrThrow()

        // 37: Launch first solve and attempt duplicate solve while in-flight
        val firstJob = launch {
            vm.solveAndPersistPaper("TEST-1001", paperId, Phase9Fixtures.tinyBitmap(), "DEADBEEF00001111", PreferredLanguage.ENGLISH)
        }
        started.await()
        val duplicateJob = async {
            vm.solveAndPersistPaper("TEST-1001", paperId, Phase9Fixtures.tinyBitmap(), "DEADBEEF00001111", PreferredLanguage.ENGLISH)
        }
        duplicateJob.await()
        assertEquals("Duplicate concurrent solve for same paperId must be skipped", 1, solver.callCount.get())

        // 36: Cancel mid-flight -> must propagate CancellationException and NOT write partial SOLVED document
        var cancelledCleanly = false
        firstJob.invokeOnCompletion { cause ->
            if (cause is CancellationException) cancelledCleanly = true
        }
        vm.cancelActiveSolve(paperId)
        firstJob.join()
        assertTrue(cancelledCleanly)
        assertEquals(0, repo.updateSolvedCount.get())
        assertEquals(0, vm.activeSolvingCount.value)

        // After cancellation clears locks, a fresh retry proceeds normally
        gate.complete(Unit)
        delay(10)
        vm.solveAndPersistPaper("TEST-1001", paperId, Phase9Fixtures.tinyBitmap(), "DEADBEEF00001111", PreferredLanguage.ENGLISH)
        assertEquals(2, solver.callCount.get())
        assertEquals(1, repo.updateSolvedCount.get())
    }

    @Test
    fun autoCloudUpload_syncsPendingLocalFallbacksAndResetsPendingCount() = runTest {
        val repo = FakeSmartPaperRepository()
        val solver = FakePaperSolverGateway { _, _, _ ->
            Result.success(
                Phase9Fixtures.paperOf(
                    subject = "Mathematics",
                    questionType = "mathematics",
                    questionText = "Evaluate 11 + 4.",
                    finalAnswer = "15",
                    steps = listOf("11 + 4 = 15"),
                )
            )
        }
        val vm = createVm(repo, solver)
        val paperId = repo.createPaperCapture(
            sessionId = "TEST-AUTO-SYNC",
            memberUids = listOf("test_uid_1"),
            deviceLabel = "Pixel Test",
            imageHashHex = "AABB001122334455",
            source = CaptureSource.CAMERA_MANUAL,
            language = PreferredLanguage.ENGLISH,
            title = "Pending Auto Upload",
            sharpnessScore = 100.0,
            localImagePath = null,
        ).getOrThrow()

        // First persistence attempt fails -> queued in localSolvedFallbacks
        repo.failNextUpdateSolved = IOException("Temporary offline failure")
        vm.solveAndPersistPaper("TEST-AUTO-SYNC", paperId, Phase9Fixtures.tinyBitmap(), "AABB001122334455", PreferredLanguage.ENGLISH)
        assertEquals(1, vm.pendingCloudUploadCount.value)
        assertEquals(0, repo.updateSolvedCount.get())

        // Network returns -> automatic sync uploads queued paper without re-calling Gemini
        val syncJob = vm.syncPendingLocalUploads()
        syncJob.join()

        assertEquals(0, vm.pendingCloudUploadCount.value)
        assertFalse(vm.localSolvedFallbacks.value.containsKey(paperId))
        assertEquals(1, repo.updateSolvedCount.get())
        assertEquals(1, solver.callCount.get())
        val saved = repo.papersFlow.value.single { it.id == paperId }
        assertEquals(PaperStatus.SOLVED.name, saved.status)
    }
}

