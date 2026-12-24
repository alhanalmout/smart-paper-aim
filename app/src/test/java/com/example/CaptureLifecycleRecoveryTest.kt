package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.ai.PaperSolutionResult
import com.example.camera.OfflineCaptureCoordinator
import com.example.camera.PaperAnalyzer
import com.example.camera.PaperImageProcessor
import com.example.data.CaptureSource
import com.example.data.PaperCapture
import com.example.data.PaperStatus
import com.example.data.PreferencesRepository
import com.example.data.PreferredLanguage
import com.example.pipeline.PaperSolverGateway
import com.example.pipeline.SmartPaperPipelineCoordinator
import com.example.viewmodel.SmartPaperViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CaptureLifecycleRecoveryTest {

    private fun createDistinctBitmap(seedColor: Int): Bitmap {
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        val paint = android.graphics.Paint().apply { color = seedColor }
        canvas.drawRect(8f, 8f, 36f, 36f, paint)
        return bmp
    }

    private fun sampleSolution(title: String = "Solved Paper"): PaperSolutionResult =
        Phase9Fixtures.paperOf(
            subject = "History",
            questionType = "theory",
            questionText = "State the key principle.",
            finalAnswer = "Observed principle.",
            steps = listOf("Step 1: State principle."),
        ).copy(title = title)

    private suspend fun TestScope.createReadyVm(
        repo: com.example.data.SmartPaperRepository = FakeSmartPaperRepository(),
        solver: PaperSolverGateway,
        dispatcher: kotlinx.coroutines.test.TestDispatcher,
        captureTimeoutMs: Long = 1_000L,
    ): SmartPaperViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val vm = SmartPaperViewModel(
            repository = repo,
            preferences = PreferencesRepository(context),
            solver = solver,
            appContext = context,
            currentUserId = "test_uid_1",
            pipelineCoordinator = SmartPaperPipelineCoordinator(solver = solver),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            captureTimeoutMs = captureTimeoutMs,
        )
        advanceUntilIdle()
        assertEquals("TEST-1001", vm.activeSessionId.value)
        return vm
    }

    @Test
    fun captureTimeout_resetsMatchingPendingCaptureStateInAnalyzerAndViewModel() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            // 1. PaperAnalyzer timeout with injected clock
            var nowMs = 5_000L
            val timedOutAnalyzerTokens = mutableListOf<Long>()
            val analyzer = PaperAnalyzer(
                settingsProvider = { com.example.data.DetectionSettings() },
                knownHashesProvider = { emptySet() },
                isMonitoringProvider = { true },
                isBusyCapturingProvider = { false },
                onStatusUpdate = {},
                onPendingCaptureTimedOut = { timedOutAnalyzerTokens.add(it) },
                pendingTimeoutMs = 1_000L,
                clockMs = { nowMs },
            )
            val analyzerToken = analyzer.tryBeginCapture()!!
            assertTrue(analyzer.isCapturePending())
            assertEquals(analyzerToken, analyzer.currentPendingCaptureToken())

            nowMs += 1_001L
            val expired = analyzer.expirePendingCaptureIfTimedOut()
            assertEquals(analyzerToken, expired)
            assertFalse(analyzer.isCapturePending())
            assertNull(analyzer.currentPendingCaptureToken())
            assertEquals(listOf(analyzerToken), timedOutAnalyzerTokens)

            // 2. SmartPaperViewModel watchdog timeout resets matching token & notifies cleanup
            val vm = createReadyVm(
                solver = FakePaperSolverGateway { _, _, _ -> Result.success(sampleSolution()) },
                dispatcher = dispatcher,
                captureTimeoutMs = 1_000L,
            )
            val analyzerCleanupToken = analyzer.tryBeginCapture()!!
            var timeoutCleanupCalled = 0
            val vmToken = vm.beginCaptureAttempt(
                source = CaptureSource.CAMERA_AUTO,
                analyzerToken = analyzerCleanupToken,
                onTimeout = {
                    timeoutCleanupCalled++
                    analyzer.completeCapture(analyzerCleanupToken)
                },
            )
            assertNotNull(vmToken)
            assertTrue(vm.isCapturingPhoto.value)
            assertTrue(vm.isCaptureBusy())
            assertEquals(vmToken, vm.currentCaptureToken())

            advanceTimeBy(1_001L)
            advanceUntilIdle()

            assertFalse(vm.isCapturingPhoto.value)
            assertFalse(vm.isCaptureBusy())
            assertNull(vm.currentCaptureToken())
            assertEquals(1, timeoutCleanupCalled)
            assertFalse(analyzer.isCapturePending())
        } finally {
            kotlinx.coroutines.Dispatchers.resetMain()
        }
    }

    @Test
    fun staleTimeoutAndStaleCallbacks_cannotClearNewerCapture() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            var nowMs = 1_000L
            val analyzer = PaperAnalyzer(
                settingsProvider = { com.example.data.DetectionSettings() },
                knownHashesProvider = { emptySet() },
                isMonitoringProvider = { true },
                isBusyCapturingProvider = { false },
                onStatusUpdate = {},
                pendingTimeoutMs = 1_000L,
                clockMs = { nowMs },
            )
            val vm = createReadyVm(
                solver = FakePaperSolverGateway { _, _, _ -> Result.success(sampleSolution()) },
                dispatcher = dispatcher,
                captureTimeoutMs = 1_000L,
            )

            // Capture 1 starts, then completes cleanly
            val aTok1 = analyzer.tryBeginCapture()!!
            val vTok1 = vm.beginCaptureAttempt(
                source = CaptureSource.CAMERA_MANUAL,
                analyzerToken = aTok1,
                onTimeout = { analyzer.completeCapture(aTok1) },
            )!!
            assertTrue(analyzer.completeCapture(aTok1))
            assertTrue(vm.failCaptureAttempt(vTok1, "Cancelled step 1"))

            // Capture 2 starts immediately with strictly higher monotonic tokens
            val aTok2 = analyzer.tryBeginCapture()!!
            val vTok2 = vm.beginCaptureAttempt(
                source = CaptureSource.CAMERA_MANUAL,
                analyzerToken = aTok2,
                onTimeout = { analyzer.completeCapture(aTok2) },
            )!!
            assertTrue(aTok2 > aTok1)
            assertTrue(vTok2 > vTok1)
            assertTrue(vm.isCapturingPhoto.value)
            assertTrue(analyzer.isCapturePending())

            // Stale timeout / error / completion carrying Capture 1 tokens MUST be ignored
            assertFalse(analyzer.completeCapture(aTok1))
            assertFalse(vm.onCaptureTimeout(vTok1))
            assertFalse(vm.failCaptureAttempt(vTok1, "Stale error from #1"))
            assertFalse(vm.onAnalyzerCaptureTimeout(aTok1))

            // Stale processCapturedBitmap carrying old vTok1 MUST NOT clear Capture 2
            val staleBmp = createDistinctBitmap(Color.BLUE)
            vm.processCapturedBitmap(staleBmp, CaptureSource.CAMERA_MANUAL, captureToken = vTok1).join()
            staleBmp.recycle()

            assertTrue("Newer capture #2 must remain active", vm.isCapturingPhoto.value)
            assertEquals(vTok2, vm.currentCaptureToken())
            assertTrue("Newer analyzer token #2 must remain pending", analyzer.isCapturePending())
            assertEquals(aTok2, analyzer.currentPendingCaptureToken())

            // When Capture 2 finishes, state releases cleanly
            assertTrue(analyzer.completeCapture(aTok2))
            assertTrue(vm.failCaptureAttempt(vTok2, "Done #2"))
            assertFalse(vm.isCapturingPhoto.value)
            assertFalse(analyzer.isCapturePending())
        } finally {
            kotlinx.coroutines.Dispatchers.resetMain()
        }
    }

    @Test
    fun newCaptureProceedsCleanlyAfterPreviousCaptureFailsOrTimesOut() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val repo = FakeSmartPaperRepository()
            val solver = FakePaperSolverGateway { _, _, _ -> Result.success(sampleSolution("Recovered")) }
            val vm = createReadyVm(repo, solver, dispatcher, captureTimeoutMs = 500L)

            // Attempt 1 times out
            val t1 = vm.beginCaptureAttempt(CaptureSource.CAMERA_AUTO)!!
            advanceTimeBy(501L)
            advanceUntilIdle()
            assertFalse(vm.isCapturingPhoto.value)

            // Attempt 2 fails via camera callback error
            val t2 = vm.beginCaptureAttempt(CaptureSource.CAMERA_MANUAL)!!
            assertTrue(t2 > t1)
            assertTrue(vm.failCaptureAttempt(t2, "CameraX hardware error"))
            assertFalse(vm.isCapturingPhoto.value)

            // Attempt 3 succeeds cleanly end-to-end
            val t3 = vm.beginCaptureAttempt(CaptureSource.CAMERA_MANUAL)!!
            assertTrue(t3 > t2)
            val bmp = createDistinctBitmap(Color.DKGRAY)
            vm.processCapturedBitmap(
                bitmap = bmp,
                source = CaptureSource.CAMERA_MANUAL,
                snapshotHashHex = "AABB112233445566",
                snapshotSharpness = 120.0,
                captureToken = t3,
            ).join()
            advanceUntilIdle()
            bmp.recycle()

            assertFalse(vm.isCapturingPhoto.value)
            assertEquals(1, solver.callCount.get())
            assertEquals(1, repo.updateSolvedCount.get())
            assertEquals(PaperStatus.SOLVED.name, repo.papersFlow.value.single().status)
        } finally {
            kotlinx.coroutines.Dispatchers.resetMain()
        }
    }

    @Test
    fun captureBusyReleasedBeforeLongGeminiSolveCompletes_andActiveSolvingCountTracked() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val repo = FakeSmartPaperRepository()
            val solverStarted1 = CompletableDeferred<Unit>()
            val solverGate1 = CompletableDeferred<Unit>()
            val solverStarted2 = CompletableDeferred<Unit>()
            val solverGate2 = CompletableDeferred<Unit>()
            val callIdx = AtomicInteger(0)

            val solver = FakePaperSolverGateway { _, _, _ ->
                when (callIdx.incrementAndGet()) {
                    1 -> {
                        solverStarted1.complete(Unit)
                        solverGate1.await()
                        Result.success(sampleSolution("Paper One"))
                    }
                    else -> {
                        solverStarted2.complete(Unit)
                        solverGate2.await()
                        Result.success(sampleSolution("Paper Two"))
                    }
                }
            }
            val vm = createReadyVm(repo, solver, dispatcher)

            var completeCount1 = 0
            val bmp1 = createDistinctBitmap(Color.RED)
            val token1 = vm.beginCaptureAttempt(CaptureSource.CAMERA_MANUAL)!!
            assertTrue(vm.isCapturingPhoto.value)

            vm.processCapturedBitmap(
                bitmap = bmp1,
                source = CaptureSource.CAMERA_MANUAL,
                snapshotHashHex = "1111111111111111",
                snapshotSharpness = 95.0,
                captureToken = token1,
                onComplete = { completeCount1++ },
            )

            // Let acquisition finish and Gemini solve begin, then wait on solverGate1
            solverStarted1.await()
            advanceUntilIdle()

            // Capture-busy MUST already be released BEFORE Gemini completes!
            assertFalse("isCapturingPhoto must be false during Gemini solve", vm.isCapturingPhoto.value)
            assertFalse("isCaptureBusy must be false during Gemini solve", vm.isCaptureBusy())
            assertEquals(1, completeCount1)
            assertEquals(1, vm.activeSolvingCount.value)
            assertNotNull(vm.solvingProgress.value)

            // While Paper 1 is still solving in Gemini, Capture 2 (different paper) can acquire & launch immediately!
            val bmp2 = createDistinctBitmap(Color.GREEN)
            val token2 = vm.beginCaptureAttempt(CaptureSource.PHOTO_PICKER)!!
            assertTrue(token2 > token1)
            vm.processCapturedBitmap(
                bitmap = bmp2,
                source = CaptureSource.PHOTO_PICKER,
                snapshotHashHex = "2222222222222222",
                snapshotSharpness = 110.0,
                captureToken = token2,
            )
            solverStarted2.await()
            advanceUntilIdle()

            assertFalse(vm.isCapturingPhoto.value)
            assertEquals(2, vm.activeSolvingCount.value)

            // Release Solve 1, then Solve 2
            solverGate1.complete(Unit)
            advanceUntilIdle()
            assertEquals(1, vm.activeSolvingCount.value)
            assertFalse(vm.isCapturingPhoto.value)

            solverGate2.complete(Unit)
            advanceUntilIdle()
            assertEquals(0, vm.activeSolvingCount.value)
            assertNull(vm.solvingProgress.value)
            assertEquals(2, repo.updateSolvedCount.get())

            bmp1.recycle()
            bmp2.recycle()
        } finally {
            kotlinx.coroutines.Dispatchers.resetMain()
        }
    }

    @Test
    fun photoPickerUriDecodeExceptionsAndNull_releaseCaptureStatecleanly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val repo = FakeSmartPaperRepository()
            val solver = FakePaperSolverGateway { _, _, _ -> Result.success(sampleSolution("Picker OK")) }
            val vm = createReadyVm(repo, solver, dispatcher)
            val uri = Uri.parse("content://media/external/images/media/42")

            // 1. Decoder throws SecurityException
            vm.importPhotoFromUri(uri) { _, _ ->
                throw SecurityException("Permission revoked for URI")
            }.join()
            advanceUntilIdle()
            assertFalse(vm.isCapturingPhoto.value)
            assertFalse(vm.isCaptureBusy())
            assertEquals(0, vm.activeSolvingCount.value)

            // 2. Decoder returns null
            vm.importPhotoFromUri(uri) { _, _ -> null }.join()
            advanceUntilIdle()
            assertFalse(vm.isCapturingPhoto.value)
            assertFalse(vm.isCaptureBusy())

            // 3. Subsequent import succeeds
            val bmp = createDistinctBitmap(Color.MAGENTA)
            vm.importPhotoFromUri(uri) { _, _ -> bmp }.join()
            advanceUntilIdle()
            bmp.recycle()

            assertFalse(vm.isCapturingPhoto.value)
            assertEquals(1, solver.callCount.get())
            assertEquals(1, repo.updateSolvedCount.get())
        } finally {
            kotlinx.coroutines.Dispatchers.resetMain()
        }
    }

    @Test
    fun coroutineCancellationAndAcquisitionExceptions_executeBalancedCleanup() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val decodeEntered = CompletableDeferred<Unit>()
            val decodeGate = CompletableDeferred<Bitmap?>()
            val repo = FakeSmartPaperRepository()
            val solver = FakePaperSolverGateway { _, _, _ -> Result.success(sampleSolution()) }
            val vm = createReadyVm(repo, solver, dispatcher)
            val uri = Uri.parse("content://media/external/images/media/99")

            // 1. Cancel mid-URI decode
            val pickerJob = vm.importPhotoFromUri(uri) { _, _ ->
                decodeEntered.complete(Unit)
                decodeGate.await()
            }
            decodeEntered.await()
            assertTrue(vm.isCapturingPhoto.value)
            pickerJob.cancel(CancellationException("User cancelled picker"))
            pickerJob.join()
            advanceUntilIdle()

            assertFalse(vm.isCapturingPhoto.value)
            assertFalse(vm.isCaptureBusy())
            assertNull(vm.currentCaptureToken())
            assertEquals(0, vm.activeSolvingCount.value)

            // 2. Recycled bitmap / analyze failure inside processCapturedBitmap still releases capture & calls onComplete
            val recycledBmp = createDistinctBitmap(Color.CYAN).also { it.recycle() }
            var onCompleteCalls = 0
            vm.processCapturedBitmap(
                bitmap = recycledBmp,
                source = CaptureSource.CAMERA_MANUAL,
                onComplete = { onCompleteCalls++ },
            ).join()
            advanceUntilIdle()

            assertEquals(1, onCompleteCalls)
            assertFalse(vm.isCapturingPhoto.value)
            assertFalse(vm.isCaptureBusy())

            // 3. Repository createPaperCapture failure rolls back reserved in-flight hash and capture state
            val failingRepo = object : com.example.data.SmartPaperRepository by repo {
                override suspend fun createPaperCapture(
                    sessionId: String,
                    memberUids: List<String>,
                    deviceLabel: String,
                    imageHashHex: String,
                    source: CaptureSource,
                    language: PreferredLanguage,
                    title: String,
                    sharpnessScore: Double,
                    localImagePath: String?,
                ): Result<String> = Result.failure(IOException("Create doc failed"))
            }
            val vm2 = createReadyVm(failingRepo, solver, dispatcher)
            val goodBmp = createDistinctBitmap(Color.YELLOW)
            var completeOnRepoFail = 0
            vm2.processCapturedBitmap(
                bitmap = goodBmp,
                source = CaptureSource.CAMERA_MANUAL,
                snapshotHashHex = "F0F0F0F0F0F0F0F0",
                snapshotSharpness = 99.0,
                onComplete = { completeOnRepoFail++ },
            ).join()
            advanceUntilIdle()
            goodBmp.recycle()

            assertEquals(1, completeOnRepoFail)
            assertFalse(vm2.isCapturingPhoto.value)
            assertFalse("F0F0F0F0F0F0F0F0" in vm2.currentKnownHashes())
        } finally {
            kotlinx.coroutines.Dispatchers.resetMain()
        }
    }

    @Test
    fun concurrentCameraAndPhotoPickerAttempts_neverCorruptCaptureState() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val repo = FakeSmartPaperRepository()
            val solver = FakePaperSolverGateway { _, _, _ -> Result.success(sampleSolution()) }
            val vm = createReadyVm(repo, solver, dispatcher)
            val decodeEntered = CompletableDeferred<Unit>()
            val decodeGate = CompletableDeferred<Bitmap?>()
            val uri = Uri.parse("content://media/external/images/media/7")

            // Direction A: Photo Picker actively decoding -> Camera capture rejected cleanly
            val pickerJob = vm.importPhotoFromUri(uri) { _, _ ->
                decodeEntered.complete(Unit)
                decodeGate.await()
            }
            decodeEntered.await()
            val pickerToken = vm.currentCaptureToken()
            assertNotNull(pickerToken)
            assertNull("Camera cannot acquire token while Picker is acquiring", vm.beginCaptureAttempt(CaptureSource.CAMERA_AUTO))
            assertEquals(pickerToken, vm.currentCaptureToken())
            assertTrue(vm.isCapturingPhoto.value)

            val pickerBmp = createDistinctBitmap(Color.BLACK)
            decodeGate.complete(pickerBmp)
            pickerJob.join()
            advanceUntilIdle()
            pickerBmp.recycle()

            assertFalse(vm.isCapturingPhoto.value)
            assertEquals(1, solver.callCount.get())

            // Direction B: Camera holds active shutter token -> Photo Picker rejected cleanly without corrupting camera token
            val camToken = vm.beginCaptureAttempt(CaptureSource.CAMERA_MANUAL)!!
            vm.importPhotoFromUri(uri) { _, _ -> createDistinctBitmap(Color.GRAY) }.join()
            assertEquals(camToken, vm.currentCaptureToken())
            assertTrue(vm.isCapturingPhoto.value)

            // Releasing camera token allows Photo Picker to proceed afterward
            assertTrue(vm.failCaptureAttempt(camToken, "Cancelled camera"))
            assertFalse(vm.isCapturingPhoto.value)

            // Parallel acquisition race: strictly one winner
            val raceTokens = (1..8).map {
                async { vm.beginCaptureAttempt(CaptureSource.CAMERA_AUTO) }
            }.awaitAll().filterNotNull()
            assertEquals(1, raceTokens.size)
            assertTrue(vm.failCaptureAttempt(raceTokens.single(), "Done"))
        } finally {
            kotlinx.coroutines.Dispatchers.resetMain()
        }
    }

    @Test
    fun offlineBitmapAnalysisFailure_releasesCoordinatorAndAnalyzerState() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            var shouldThrowAnalysis = true
            val coordinator = OfflineCaptureCoordinator(
                appContext = context,
                scope = this,
                ioDispatcher = dispatcher,
                defaultDispatcher = dispatcher,
                captureTimeoutMs = 1_000L,
                analyzeBitmapFn = { bmp ->
                    if (shouldThrowAnalysis) throw IllegalStateException("Simulated analyzeBitmap failure")
                    PaperImageProcessor.analyzeBitmap(bmp)
                },
                saveCaptureFn = { _, _, key -> "/tmp/$key.jpg" },
            )
            val analyzer = PaperAnalyzer(
                settingsProvider = { com.example.data.DetectionSettings() },
                knownHashesProvider = { coordinator.currentKnownHashes() },
                isMonitoringProvider = { true },
                isBusyCapturingProvider = { coordinator.isCaptureBusy() },
                onStatusUpdate = {},
                onPendingCaptureTimedOut = { coordinator.onAnalyzerTimeout(it) },
            )

            // 1. Trigger manual offline capture where analyzeBitmap throws
            val aTok1 = analyzer.tryBeginCapture()!!
            val oTok1 = coordinator.beginCapture(analyzerToken = aTok1) { analyzer.completeCapture(aTok1) }!!
            assertTrue(coordinator.isCapturing.value)
            assertTrue(analyzer.isCapturePending())

            val bmp = createDistinctBitmap(Color.GREEN)
            coordinator.completeWithBitmap(
                token = oTok1,
                bitmap = bmp,
                snapshotHashHex = null,
                sourceLabel = "Manual capture",
                onAnalyzerComplete = { analyzer.completeCapture(aTok1) },
            )?.join()
            advanceUntilIdle()

            assertFalse("Offline isCapturing must be released on analyzeBitmap failure", coordinator.isCapturing.value)
            assertFalse("Offline isCaptureBusy must be released", coordinator.isCaptureBusy())
            assertFalse("PaperAnalyzer pending state must be released", analyzer.isCapturePending())
            assertEquals(0, coordinator.localCaptureCount.value)
            assertTrue(coordinator.lastLocalStatus.value.contains("Simulated analyzeBitmap failure"))

            // 2. Subsequent offline capture succeeds cleanly
            shouldThrowAnalysis = false
            val aTok2 = analyzer.tryBeginCapture()!!
            val oTok2 = coordinator.beginCapture(analyzerToken = aTok2) { analyzer.completeCapture(aTok2) }!!
            coordinator.completeWithBitmap(
                token = oTok2,
                bitmap = bmp,
                snapshotHashHex = null,
                sourceLabel = "Manual capture",
                onAnalyzerComplete = { analyzer.completeCapture(aTok2) },
            )?.join()
            advanceUntilIdle()
            bmp.recycle()

            assertFalse(coordinator.isCapturing.value)
            assertFalse(analyzer.isCapturePending())
            assertEquals(1, coordinator.localCaptureCount.value)
        } finally {
            kotlinx.coroutines.Dispatchers.resetMain()
        }
    }

    @Test
    fun duplicatePaperProtection_blocksInFlightAndPersistedDuplicatesWhileReleasingCapture() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val repo = FakeSmartPaperRepository()
            val solverStarted = CompletableDeferred<Unit>()
            val solverGate = CompletableDeferred<Unit>()
            val solver = FakePaperSolverGateway { _, _, _ ->
                solverStarted.complete(Unit)
                solverGate.await()
                Result.success(sampleSolution("First"))
            }
            val vm = createReadyVm(repo, solver, dispatcher)

            val sharedHash = "ABCDABCD12345678"
            val bmp1 = createDistinctBitmap(Color.BLUE)
            val bmp2 = createDistinctBitmap(Color.BLUE)

            // Capture #1 acquires & hands off to long-running solve
            vm.processCapturedBitmap(
                bitmap = bmp1,
                source = CaptureSource.CAMERA_MANUAL,
                snapshotHashHex = sharedHash,
                snapshotSharpness = 120.0,
            )
            solverStarted.await()
            advanceUntilIdle()

            assertFalse(vm.isCapturingPhoto.value)
            assertEquals(1, vm.activeSolvingCount.value)
            assertTrue(sharedHash in vm.currentKnownHashes())

            // Capture #2 with SAME hash while Capture #1 is still solving MUST be blocked by duplicate protection
            var onComplete2 = 0
            vm.processCapturedBitmap(
                bitmap = bmp2,
                source = CaptureSource.CAMERA_MANUAL,
                snapshotHashHex = sharedHash,
                snapshotSharpness = 120.0,
                onComplete = { onComplete2++ },
            ).join()
            advanceUntilIdle()

            assertEquals(1, onComplete2)
            assertFalse(vm.isCapturingPhoto.value)
            assertEquals(1, solver.callCount.get())
            assertEquals(1, repo.papersFlow.value.size)

            // Finish Capture #1 so paper is now persisted
            solverGate.complete(Unit)
            advanceUntilIdle()
            assertEquals(0, vm.activeSolvingCount.value)
            assertEquals(1, repo.updateSolvedCount.get())

            // Verify persisted hash is also surfaced in knownHashes / currentKnownHashes for CAMERA_AUTO duplicate guard
            val observedKnown = vm.knownHashes.first { sharedHash in it }
            assertTrue(sharedHash in observedKnown)
            assertTrue(sharedHash in vm.currentKnownHashes())

            // Capture #3 via CAMERA_AUTO with exact persisted hash must be skipped as duplicate
            var onComplete3 = 0
            vm.processCapturedBitmap(
                bitmap = bmp2,
                source = CaptureSource.CAMERA_AUTO,
                snapshotHashHex = sharedHash,
                snapshotSharpness = 120.0,
                onComplete = { onComplete3++ },
            ).join()
            advanceUntilIdle()

            assertEquals(1, onComplete3)
            assertEquals(1, solver.callCount.get())
            assertEquals(1, repo.papersFlow.value.size)

            bmp1.recycle()
            bmp2.recycle()
        } finally {
            kotlinx.coroutines.Dispatchers.resetMain()
        }
    }
}
