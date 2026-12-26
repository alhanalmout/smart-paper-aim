package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.CaptureSource
import com.example.data.LOCAL_STUDIO_SESSION_ID
import com.example.data.LOCAL_STUDIO_USER_ID
import com.example.data.LocalSmartPaperRepository
import com.example.data.PaperStatus
import com.example.data.PreferencesRepository
import com.example.data.PreferredLanguage
import com.example.data.SolvedQuestion
import com.example.pipeline.SmartPaperPipelineCoordinator
import com.example.viewmodel.SmartPaperViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocalSmartPaperRepositoryTest {

    @Test
    fun localRepository_seedsSession_supportsCaptureSolveDelete_andGuardsCloudActions() = runTest {
        val repo = LocalSmartPaperRepository()

        val sessions = repo.observeMemberSessions(LOCAL_STUDIO_USER_ID).first()
        assertEquals(1, sessions.size)
        assertEquals(LOCAL_STUDIO_SESSION_ID, sessions.first().id)

        val paperId = repo.createPaperCapture(
            sessionId = LOCAL_STUDIO_SESSION_ID,
            memberUids = listOf(LOCAL_STUDIO_USER_ID),
            deviceLabel = "Studio Preview",
            imageHashHex = "abcd1234",
            source = CaptureSource.PHOTO_PICKER,
            language = PreferredLanguage.AUTO,
            title = "Solving…",
            sharpnessScore = 95.0,
            localImagePath = null,
        ).getOrThrow()

        repo.updatePaperSolved(
            sessionId = LOCAL_STUDIO_SESSION_ID,
            paperId = paperId,
            title = "Binary Math",
            subject = "Computer Science",
            language = PreferredLanguage.ENGLISH,
            questions = listOf(
                SolvedQuestion(
                    number = "1",
                    questionText = "2 + 2 = ?",
                    finalAnswer = "4",
                    steps = listOf("2 + 2 = 4"),
                )
            ),
        ).getOrThrow()

        val papersAfterSolve = repo.observeSessionPapers(LOCAL_STUDIO_SESSION_ID, LOCAL_STUDIO_USER_ID).first()
        assertEquals(1, papersAfterSolve.size)
        assertEquals(PaperStatus.SOLVED.name, papersAfterSolve.first().status)
        assertEquals("Binary Math", papersAfterSolve.first().title)
        assertEquals(1L, repo.observeMemberSessions(LOCAL_STUDIO_USER_ID).first().first().paperCount)

        // Cloud-only actions must fail honestly without faking connectivity.
        assertTrue(repo.pingSessionServer(LOCAL_STUDIO_SESSION_ID).isFailure)
        assertTrue(repo.joinSessionWithPin("SP-TEST-1234", "1234").isFailure)

        repo.deletePaper(LOCAL_STUDIO_SESSION_ID, paperId).getOrThrow()
        assertTrue(repo.observeSessionPapers(LOCAL_STUDIO_SESSION_ID, LOCAL_STUDIO_USER_ID).first().isEmpty())
        assertEquals(0L, repo.observeMemberSessions(LOCAL_STUDIO_USER_ID).first().first().paperCount)
    }

    @Test
    fun viewModel_inLocalMode_solvesPaperWithoutCloudAuth() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = LocalSmartPaperRepository()
        val solver = FakePaperSolverGateway { _, _, _ ->
            Result.success(
                Phase9Fixtures.paperOf(
                    subject = "Mathematics",
                    questionType = "mathematics",
                    questionText = "Evaluate 7 + 8.",
                    finalAnswer = "15",
                    steps = listOf("7 + 8 = 15"),
                )
            )
        }
        val vm = SmartPaperViewModel(
            repository = repo,
            preferences = PreferencesRepository(context),
            solver = solver,
            appContext = context,
            currentUserId = LOCAL_STUDIO_USER_ID,
            pipelineCoordinator = SmartPaperPipelineCoordinator(solver = solver),
            isLocalMode = true,
        )
        assertTrue(vm.isLocalMode)

        val paperId = repo.createPaperCapture(
            sessionId = LOCAL_STUDIO_SESSION_ID,
            memberUids = listOf(LOCAL_STUDIO_USER_ID),
            deviceLabel = "Studio Preview",
            imageHashHex = "12345678ABCDEF00",
            source = CaptureSource.PHOTO_PICKER,
            language = PreferredLanguage.ENGLISH,
            title = "Pending",
            sharpnessScore = 100.0,
            localImagePath = null,
        ).getOrThrow()

        vm.solveAndPersistPaper(
            sessionId = LOCAL_STUDIO_SESSION_ID,
            paperId = paperId,
            bitmap = Phase9Fixtures.tinyBitmap(),
            hashHex = "12345678ABCDEF00",
            preferredLang = PreferredLanguage.ENGLISH,
        )

        val saved = repo.observeSessionPapers(LOCAL_STUDIO_SESSION_ID, LOCAL_STUDIO_USER_ID).first().single()
        assertEquals(PaperStatus.SOLVED.name, saved.status)
        assertEquals("15", saved.questions.single().finalAnswer)
        assertEquals(1, solver.callCount.get())
    }
}
