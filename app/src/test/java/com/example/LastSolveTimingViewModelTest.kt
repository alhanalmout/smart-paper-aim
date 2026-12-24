package com.example

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.example.data.CaptureSource
import com.example.data.PreferencesRepository
import com.example.data.PreferredLanguage
import com.example.orchestrator.AcademicDomain
import com.example.orchestrator.AutonomousDecisionEngine
import com.example.orchestrator.CapabilityAvailability
import com.example.orchestrator.CapabilityCategory
import com.example.orchestrator.CapabilityDescriptor
import com.example.orchestrator.CapabilityEvaluation
import com.example.orchestrator.CapabilityExecutionResult
import com.example.orchestrator.CapabilityRegistry
import com.example.orchestrator.CapabilityRequest
import com.example.orchestrator.OrchestrationCapability
import com.example.orchestrator.ProblemAnalysis
import com.example.orchestrator.ProblemUnderstanding
import com.example.pipeline.GenerationGuidanceBundle
import com.example.pipeline.PaperSolverGateway
import com.example.pipeline.PipelineStage
import com.example.pipeline.PipelineStageStatus
import com.example.pipeline.PipelineTrace
import com.example.pipeline.SmartPaperPipelineCoordinator
import com.example.presentation.AdaptivePresentationEngine
import com.example.presentation.DomainPresentationAdapter
import com.example.presentation.DomainPresentationRegistry
import com.example.presentation.PresentationContext
import com.example.presentation.PresentationProfile
import com.example.presentation.PresentationSectionRole
import com.example.presentation.PresentationStyle
import com.example.ui.solution.SolutionBlock
import com.example.verification.DomainVerifier
import com.example.verification.DomainVerifierRegistry
import com.example.verification.DomainVerifierResult
import com.example.verification.UniversalVerificationEngine
import com.example.verification.VerificationContext
import com.example.verification.VerificationCoordinator
import com.example.viewmodel.SmartPaperViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LastSolveTimingViewModelTest {

    private fun testBitmap(): Bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)

    private fun mathPaper() = Phase9Fixtures.paperOf(
        subject = "Mathematics",
        questionType = "mathematics",
        questionText = "Solve 2x + 4 = 10.",
        finalAnswer = "x = 3",
        steps = listOf("2x = 6", "x = 3"),
        blocksJson = """[{"type":"formula","latex":"2x + 4 = 10"}]""",
    )

    private fun throwingOrchestrator(): AutonomousDecisionEngine {
        val reg = CapabilityRegistry()
        reg.register(object : OrchestrationCapability {
            override val descriptor = CapabilityDescriptor(
                id = "boom_cap",
                displayName = "Boom Capability",
                category = CapabilityCategory.REASONING,
                availability = CapabilityAvailability.AVAILABLE,
            )

            override fun evaluateApplicability(
                understanding: ProblemUnderstanding,
                analysis: ProblemAnalysis,
            ): CapabilityEvaluation {
                throw IllegalStateException("orch fail")
            }

            override fun execute(request: CapabilityRequest): CapabilityExecutionResult {
                throw IllegalStateException("orch fail")
            }
        })
        return AutonomousDecisionEngine(capabilityRegistry = reg)
    }

    private fun throwingVerificationCoordinator(): VerificationCoordinator {
        val reg = DomainVerifierRegistry()
        reg.register(object : DomainVerifier {
            override val verifierId = "boom_verifier"
            override val displayName = "Boom Verifier"
            override val supportedDomains = setOf(AcademicDomain.MATHEMATICS)
            override fun isApplicable(context: VerificationContext): Boolean =
                throw IllegalStateException("ver fail")
            override fun verify(context: VerificationContext): DomainVerifierResult =
                throw IllegalStateException("ver fail")
        })
        return VerificationCoordinator(engine = UniversalVerificationEngine(verifierRegistry = reg))
    }

    private fun throwingPresentationEngine(): AdaptivePresentationEngine {
        val reg = DomainPresentationRegistry()
        reg.register(object : DomainPresentationAdapter {
            override val adapterId = "boom_adapter"
            override val supportedDomains = setOf(AcademicDomain.MATHEMATICS)
            override val profile = PresentationProfile(
                profileId = "boom_profile",
                displayName = "Boom Profile",
                domain = AcademicDomain.MATHEMATICS,
                style = PresentationStyle.CLASSIC_FALLBACK,
                sectionSpecs = emptyList(),
            )
            override fun isApplicable(context: PresentationContext): Boolean =
                throw IllegalStateException("pres fail")
            override fun classifyBlock(
                block: SolutionBlock,
                blockIndex: Int,
                context: PresentationContext,
            ): PresentationSectionRole = throw IllegalStateException("pres fail")
        })
        return AdaptivePresentationEngine(registry = reg)
    }

    private fun createVm(
        repo: FakeSmartPaperRepository,
        solver: PaperSolverGateway,
        coordinator: SmartPaperPipelineCoordinator = SmartPaperPipelineCoordinator(solver = solver),
    ): SmartPaperViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return SmartPaperViewModel(
            repository = repo,
            preferences = PreferencesRepository(context),
            solver = solver,
            appContext = context,
            currentUserId = "test_uid_1",
            pipelineCoordinator = coordinator,
        )
    }

    @Test
    fun extractionFailure_reportsInitialExtractionStage() = runTest {
        val bmp = testBitmap()
        val solver = FakePaperSolverGateway { _, _, _ -> Result.failure(IOException("boom")) }
        val coordinator = SmartPaperPipelineCoordinator(solver = solver)
        var captured: PipelineTrace? = null
        val res = coordinator.execute(
            bitmap = bmp,
            preferredLanguage = PreferredLanguage.ENGLISH,
            traceId = "sp_11111111",
            onTerminalTrace = { captured = it },
        )
        assertTrue(res.isFailure)
        assertNotNull(captured)
        assertEquals(PipelineStage.INITIAL_EXTRACTION, captured?.failedStage)
        assertEquals("IOException", captured?.failureReasonSafe)
        assertEquals(
            1,
            captured?.stages?.count {
                it.stage == PipelineStage.INITIAL_EXTRACTION && it.status == PipelineStageStatus.FAILED
            }
        )
        bmp.recycle()
    }

    @Test
    fun extractionCancellation_reportsCancelledAndRethrows() = runTest {
        val bmp = testBitmap()
        val solver = FakePaperSolverGateway { _, _, _ -> throw CancellationException("stop") }
        val coordinator = SmartPaperPipelineCoordinator(solver = solver)
        var captured: PipelineTrace? = null
        var threw = false
        try {
            coordinator.execute(
                bitmap = bmp,
                preferredLanguage = PreferredLanguage.ENGLISH,
                traceId = "sp_22222222",
                onTerminalTrace = { captured = it },
            )
        } catch (_: CancellationException) {
            threw = true
        }
        assertTrue(threw)
        assertEquals(PipelineStage.INITIAL_EXTRACTION, captured?.failedStage)
        assertEquals("cancelled", captured?.failureReasonSafe)
        bmp.recycle()
    }

    @Test
    fun orchestrationVerificationPresentationExceptions_reportExactStageNotInitialExtraction() = runTest {
        val bmp = testBitmap()
        val baseSolver = FakePaperSolverGateway { _, _, _ -> Result.success(mathPaper()) }

        // 1. Orchestration exception
        var orchTrace: PipelineTrace? = null
        val r1 = SmartPaperPipelineCoordinator(
            solver = baseSolver,
            orchestrator = throwingOrchestrator(),
        ).execute(
            bitmap = bmp,
            preferredLanguage = PreferredLanguage.ENGLISH,
            onTerminalTrace = { orchTrace = it },
        )
        assertTrue(r1.isFailure)
        assertEquals(PipelineStage.AUTONOMOUS_ORCHESTRATION, orchTrace?.failedStage)
        assertNotEquals(PipelineStage.INITIAL_EXTRACTION, orchTrace?.failedStage)

        // 2. Verification exception
        var verTrace: PipelineTrace? = null
        val r2 = SmartPaperPipelineCoordinator(
            solver = baseSolver,
            verificationCoordinator = throwingVerificationCoordinator(),
        ).execute(
            bitmap = bmp,
            preferredLanguage = PreferredLanguage.ENGLISH,
            onTerminalTrace = { verTrace = it },
        )
        assertTrue(r2.isFailure)
        assertEquals(PipelineStage.UNIVERSAL_VERIFICATION, verTrace?.failedStage)
        assertNotEquals(PipelineStage.INITIAL_EXTRACTION, verTrace?.failedStage)

        // 3. Presentation exception
        var presTrace: PipelineTrace? = null
        val r3 = SmartPaperPipelineCoordinator(
            solver = baseSolver,
            presentationEngine = throwingPresentationEngine(),
        ).execute(
            bitmap = bmp,
            preferredLanguage = PreferredLanguage.ENGLISH,
            onTerminalTrace = { presTrace = it },
        )
        assertTrue(r3.isFailure)
        assertEquals(PipelineStage.ADAPTIVE_PRESENTATION, presTrace?.failedStage)
        assertNotEquals(PipelineStage.INITIAL_EXTRACTION, presTrace?.failedStage)
        bmp.recycle()
    }

    @Test
    fun guidedGeneration_throwReportsGuidedStage_softFailureContinuesWithoutTerminalCallback() = runTest {
        val bmp = testBitmap()
        val paper = Phase9Fixtures.paperOf(
            subject = "Mathematics",
            questionType = "mathematics",
            questionText = "Evaluate 12 * 8 + 4.",
            finalAnswer = "100",
            steps = listOf("12 * 8 = 96", "96 + 4 = 100"),
            blocksJson = """[{"type":"formula","latex":"12 \\times 8 + 4 = 100"}]""",
        )

        val throwingGuidedSolver = object : PaperSolverGateway {
            override suspend fun solvePaperImage(
                bitmap: Bitmap,
                preferredLanguage: PreferredLanguage,
                onProgress: (String) -> Unit,
            ) = Result.success(paper)

            override suspend fun generateGuidedSolution(
                bitmap: Bitmap,
                preferredLanguage: PreferredLanguage,
                guidance: GenerationGuidanceBundle,
                onProgress: (String) -> Unit,
            ): Result<com.example.ai.PaperSolutionResult> {
                throw IllegalStateException("guided crash")
            }
        }
        var throwTrace: PipelineTrace? = null
        val rThrow = SmartPaperPipelineCoordinator(solver = throwingGuidedSolver).execute(
            bitmap = bmp,
            preferredLanguage = PreferredLanguage.ENGLISH,
            onTerminalTrace = { throwTrace = it },
        )
        assertTrue(rThrow.isFailure)
        assertEquals(PipelineStage.GUIDED_SOLUTION_GENERATION, throwTrace?.failedStage)

        val softFailGuidedSolver = object : PaperSolverGateway {
            override suspend fun solvePaperImage(
                bitmap: Bitmap,
                preferredLanguage: PreferredLanguage,
                onProgress: (String) -> Unit,
            ) = Result.success(paper)

            override suspend fun generateGuidedSolution(
                bitmap: Bitmap,
                preferredLanguage: PreferredLanguage,
                guidance: GenerationGuidanceBundle,
                onProgress: (String) -> Unit,
            ): Result<com.example.ai.PaperSolutionResult> = Result.failure(IOException("soft fallback"))
        }
        var softCallbackCount = 0
        val rSoft = SmartPaperPipelineCoordinator(solver = softFailGuidedSolver).execute(
            bitmap = bmp,
            preferredLanguage = PreferredLanguage.ENGLISH,
            onTerminalTrace = { softCallbackCount++ },
        )
        assertTrue(rSoft.isSuccess)
        assertEquals(0, softCallbackCount)
        bmp.recycle()
    }

    @Test
    fun terminalTraceCallbackThrowing_neverMasksOriginalErrorOrCancellation() = runTest {
        val bmp = testBitmap()
        val failSolver = FakePaperSolverGateway { _, _, _ -> Result.failure(IOException("root_cause")) }
        val res = SmartPaperPipelineCoordinator(solver = failSolver).execute(
            bitmap = bmp,
            preferredLanguage = PreferredLanguage.ENGLISH,
            onTerminalTrace = { throw RuntimeException("callback_boom") },
        )
        assertTrue(res.isFailure)
        assertEquals("root_cause", res.exceptionOrNull()?.message)

        val cancelSolver = FakePaperSolverGateway { _, _, _ -> throw CancellationException("root_cancel") }
        var caughtMessage: String? = null
        try {
            SmartPaperPipelineCoordinator(solver = cancelSolver).execute(
                bitmap = bmp,
                preferredLanguage = PreferredLanguage.ENGLISH,
                onTerminalTrace = { throw RuntimeException("callback_boom") },
            )
        } catch (e: CancellationException) {
            caughtMessage = e.message
        }
        assertEquals("root_cancel", caughtMessage)
        bmp.recycle()
    }

    @Test
    fun concurrentInvocations_keepStageAndTraceIdIsolated() = runTest {
        val bmp = testBitmap()
        val gateA = CompletableDeferred<Unit>()
        val gateB = CompletableDeferred<Unit>()
        val solver = object : PaperSolverGateway {
            override suspend fun solvePaperImage(
                bitmap: Bitmap,
                preferredLanguage: PreferredLanguage,
                onProgress: (String) -> Unit,
            ): Result<com.example.ai.PaperSolutionResult> {
                return if (preferredLanguage == PreferredLanguage.ENGLISH) {
                    gateA.await()
                    Result.failure(IOException("a_fail"))
                } else {
                    gateB.await()
                    Result.success(mathPaper())
                }
            }
        }
        val coordinator = SmartPaperPipelineCoordinator(
            solver = solver,
            orchestrator = throwingOrchestrator(),
        )
        var traceA: PipelineTrace? = null
        var traceB: PipelineTrace? = null
        val jobA = async {
            coordinator.execute(bmp, PreferredLanguage.ENGLISH, traceId = "sp_aaaa1111", onTerminalTrace = { traceA = it })
        }
        val jobB = async {
            coordinator.execute(bmp, PreferredLanguage.ARABIC, traceId = "sp_bbbb2222", onTerminalTrace = { traceB = it })
        }
        gateB.complete(Unit)
        gateA.complete(Unit)
        jobA.await()
        jobB.await()

        assertEquals("sp_aaaa1111", traceA?.traceId)
        assertEquals(PipelineStage.INITIAL_EXTRACTION, traceA?.failedStage)
        assertEquals("sp_bbbb2222", traceB?.traceId)
        assertEquals(PipelineStage.AUTONOMOUS_ORCHESTRATION, traceB?.failedStage)
        bmp.recycle()
    }

    @Test
    fun viewModel_replacesStaleSuccessTrace_andReportsPersistenceFailureAndCancellation() = runTest {
        val bmp = testBitmap()
        val repo = FakeSmartPaperRepository()
        var mode = "success"
        val solver = FakePaperSolverGateway { _, _, _ ->
            when (mode) {
                "success" -> Result.success(mathPaper())
                "fail" -> Result.failure(IOException("net_down"))
                "cancel" -> throw CancellationException("user_cancelled")
                else -> Result.success(mathPaper())
            }
        }
        val vm = createVm(repo, solver)
        val p1 = repo.createPaperCapture("TEST-1001", listOf("test_uid_1"), "Tab", "AAAA", CaptureSource.CAMERA_AUTO, PreferredLanguage.ENGLISH, "P1", 100.0, null).getOrThrow()
        vm.solveAndPersistPaper("TEST-1001", p1, bmp, "AAAA", PreferredLanguage.ENGLISH)
        assertNull(vm.lastPipelineTrace.value?.failedStage)
        assertTrue(
            vm.lastPipelineTrace.value?.stages?.any {
                it.stage == PipelineStage.HISTORY_PERSISTENCE && it.status == PipelineStageStatus.EXECUTED
            } == true
        )

        // Next call fails during extraction -> stale success trace replaced
        mode = "fail"
        val p2 = repo.createPaperCapture("TEST-1001", listOf("test_uid_1"), "Tab", "BBBB", CaptureSource.CAMERA_AUTO, PreferredLanguage.ENGLISH, "P2", 100.0, null).getOrThrow()
        vm.solveAndPersistPaper("TEST-1001", p2, bmp, "BBBB", PreferredLanguage.ENGLISH)
        assertEquals(PipelineStage.INITIAL_EXTRACTION, vm.lastPipelineTrace.value?.failedStage)
        assertEquals("IOException", vm.lastPipelineTrace.value?.failureReasonSafe)

        // Persistence failure -> HISTORY_PERSISTENCE FAILED
        mode = "success"
        repo.failNextUpdateSolved = IllegalStateException("firestore_denied")
        val p3 = repo.createPaperCapture("TEST-1001", listOf("test_uid_1"), "Tab", "CCCC", CaptureSource.CAMERA_AUTO, PreferredLanguage.ENGLISH, "P3", 100.0, null).getOrThrow()
        vm.solveAndPersistPaper("TEST-1001", p3, bmp, "CCCC", PreferredLanguage.ENGLISH)
        assertEquals(PipelineStage.HISTORY_PERSISTENCE, vm.lastPipelineTrace.value?.failedStage)
        assertTrue(
            vm.lastPipelineTrace.value?.stages?.any {
                it.stage == PipelineStage.HISTORY_PERSISTENCE && it.status == PipelineStageStatus.FAILED
            } == true
        )

        // Extraction cancellation -> stale trace replaced with CANCELLED
        mode = "cancel"
        val p4 = repo.createPaperCapture("TEST-1001", listOf("test_uid_1"), "Tab", "DDDD", CaptureSource.CAMERA_AUTO, PreferredLanguage.ENGLISH, "P4", 100.0, null).getOrThrow()
        var cancelled = false
        try {
            vm.solveAndPersistPaper("TEST-1001", p4, bmp, "DDDD", PreferredLanguage.ENGLISH)
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertEquals(PipelineStage.INITIAL_EXTRACTION, vm.lastPipelineTrace.value?.failedStage)
        assertEquals("cancelled", vm.lastPipelineTrace.value?.failureReasonSafe)

        // Persistence cancellation -> HISTORY_PERSISTENCE CANCELLED
        mode = "success"
        repo.failNextUpdateSolved = null
        val cancellingRepo = object : com.example.data.SmartPaperRepository by repo {
            override suspend fun updatePaperSolved(
                sessionId: String,
                paperId: String,
                title: String,
                subject: String,
                language: PreferredLanguage,
                questions: List<com.example.data.SolvedQuestion>,
                pipelineTraceSummary: String,
            ): Result<Unit> {
                throw CancellationException("persist_cancelled")
            }
        }
        val vmCancelPersist = createVm(
            repo = FakeSmartPaperRepository().also { /* unused */ },
            solver = solver,
        )
        // Directly construct with cancellingRepo:
        val context = ApplicationProvider.getApplicationContext<Context>()
        val vm2 = SmartPaperViewModel(
            repository = cancellingRepo,
            preferences = PreferencesRepository(context),
            solver = solver,
            appContext = context,
            currentUserId = "test_uid_1",
        )
        val p5 = repo.createPaperCapture("TEST-1001", listOf("test_uid_1"), "Tab", "EEEE", CaptureSource.CAMERA_AUTO, PreferredLanguage.ENGLISH, "P5", 100.0, null).getOrThrow()
        var persistCancelled = false
        try {
            vm2.solveAndPersistPaper("TEST-1001", p5, bmp, "EEEE", PreferredLanguage.ENGLISH)
        } catch (_: CancellationException) {
            persistCancelled = true
        }
        assertTrue(persistCancelled)
        assertEquals(PipelineStage.HISTORY_PERSISTENCE, vm2.lastPipelineTrace.value?.failedStage)
        assertTrue(
            vm2.lastPipelineTrace.value?.stages?.any {
                it.stage == PipelineStage.HISTORY_PERSISTENCE && it.status == PipelineStageStatus.CANCELLED
            } == true
        )
        assertNotNull(vmCancelPersist)
        bmp.recycle()
    }
}
