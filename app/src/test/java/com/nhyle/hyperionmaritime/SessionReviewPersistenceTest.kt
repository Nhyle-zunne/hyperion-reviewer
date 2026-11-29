package com.nhyle.hyperionmaritime

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.nhyle.hyperionmaritime.data.local.DrillSessionEntity
import com.nhyle.hyperionmaritime.data.local.ExamRecordEntity
import com.nhyle.hyperionmaritime.data.local.HyperionDatabase
import com.nhyle.hyperionmaritime.data.local.SessionJsonHelper
import com.nhyle.hyperionmaritime.data.model.Question
import com.nhyle.hyperionmaritime.data.model.QuizMode
import com.nhyle.hyperionmaritime.data.model.Track
import com.nhyle.hyperionmaritime.data.model.UserQuestionState
import com.nhyle.hyperionmaritime.data.model.Difficulty
import com.nhyle.hyperionmaritime.data.model.completedReviewStates
import com.nhyle.hyperionmaritime.data.model.buildSessionReviewItem
import com.nhyle.hyperionmaritime.data.model.shuffleQuestionOptions
import com.nhyle.hyperionmaritime.data.repository.ReviewerRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class SessionReviewPersistenceTest {
    private fun question() = Question(
        id = "C1-Q1",
        track = Track.ENGINE_MGT,
        functionId = "F1",
        competenceId = "C1",
        topic = "Topic",
        questionText = "Question",
        options = listOf("Correct", "Wrong A", "Wrong B", "Wrong C"),
        correctAnswerIndex = 0,
        explanation = "Because",
        difficulty = Difficulty.EASY
    )

    @Test
    fun completedReviewMetadataRoundTripsExactChoiceOrderAndGrade() {
        val canonical = question()
        val presented = shuffleQuestionOptions(canonical)
        val completed = completedReviewStates(
            listOf(presented),
            mapOf(presented.id to UserQuestionState(presented.id, selectedIndex = presented.correctAnswerIndex))
        ).getValue(presented.id)

        val restored = SessionJsonHelper.deserializeAnswers(
            SessionJsonHelper.serializeAnswers(mapOf(completed.questionId to completed))
        ).getValue(completed.questionId)
        val reviewItem = buildSessionReviewItem(canonical, restored, "session-1", false, false)

        assertEquals(presented.options, reviewItem.question.options)
        assertEquals(presented.correctAnswerIndex, reviewItem.question.correctAnswerIndex)
        assertEquals(true, restored.reviewIsCorrect)
        assertTrue(reviewItem.isCorrect)
        assertTrue(restored.isCorrect)
    }

    @Test
    fun legacyAnswerJsonRemainsReadableWithoutInventingReviewMetadata() {
        val restored = SessionJsonHelper.deserializeAnswers(
            "[{\"qid\":\"C1-Q1\",\"sel\":2,\"sub\":true,\"cor\":false}]"
        ).getValue("C1-Q1")

        assertEquals(2, restored.selectedIndex)
        assertFalse(restored.isCorrect)
        assertNull(restored.reviewOptionOrder)
        assertNull(restored.reviewIsCorrect)
    }

    @Test
    fun completionCapturesShuffledChoicesAndDoesNotCountUnansweredAsWrong() {
        val question = question().copy(
            options = listOf("Wrong A", "Right", "Wrong B", "Wrong C"),
            correctAnswerIndex = 1,
            reviewOptionOrder = listOf(1, 0, 2, 3)
        )
        val saved = completedReviewStates(
            listOf(question),
            mapOf(question.id to UserQuestionState(questionId = question.id, selectedIndex = 1))
        ).getValue(question.id)

        assertEquals(question.reviewOptionOrder, saved.reviewOptionOrder)
        assertEquals(true, saved.reviewIsCorrect)
        assertTrue(saved.isCorrect)

        val unanswered = completedReviewStates(listOf(question), emptyMap()).getValue(question.id)
        assertNull(unanswered.selectedIndex)
        assertEquals(false, unanswered.reviewIsCorrect)
    }

    @Test
    fun reviewUsesPersistedChoiceOrderAndGradeInsteadOfRegeneratedShuffle() {
        val question = question()
        val savedState = UserQuestionState(
            questionId = question.id,
            selectedIndex = 1,
            isSubmitted = true,
            reviewOptionOrder = listOf(1, 0, 2, 3),
            reviewIsCorrect = true
        )

        val item = buildSessionReviewItem(question, savedState, "session-1", false, false)

        assertEquals(listOf("Wrong A", "Correct", "Wrong B", "Wrong C"), item.question.options)
        assertEquals(1, item.selectedIndex)
        assertTrue(item.isCorrect)
        assertFalse(item.isMissed)
    }

    @Test
    fun missedFilterExcludesUnansweredAndUsesSavedLegacyPracticeGrade() {
        val question = question()
        val legacyCorrect = buildSessionReviewItem(
            question,
            UserQuestionState(question.id, selectedIndex = 2, isSubmitted = true, isCorrect = true),
            "session-legacy",
            false,
            true
        )
        val unanswered = buildSessionReviewItem(question, null, "session-legacy", false, true)
        val wrong = buildSessionReviewItem(
            question,
            UserQuestionState(question.id, selectedIndex = 1, isSubmitted = true, isCorrect = false),
            "session-legacy",
            false,
            true
        )

        assertFalse(legacyCorrect.isMissed)
        assertFalse(unanswered.isMissed)
        assertTrue(wrong.isMissed)
        assertNull(wrong.selectedIndex)
        assertNull(legacyCorrect.selectedIndex)
    }

    @Test
    fun completionAfterLegacySnapshotPreservesGradeWithoutInventingChoiceOrder() {
        val canonical = question()
        val legacy = canonical.copy(
            options = canonical.options.reversed(),
            correctAnswerIndex = canonical.options.lastIndex,
            reviewOptionOrder = emptyList()
        )
        val completed = completedReviewStates(
            listOf(legacy),
            mapOf(legacy.id to UserQuestionState(legacy.id, selectedIndex = legacy.correctAnswerIndex))
        )
        val restored = SessionJsonHelper.deserializeAnswers(SessionJsonHelper.serializeAnswers(completed))
        val review = buildSessionReviewItem(canonical, restored[legacy.id], "resumed", false, true)

        assertTrue(review.isCorrect)
        assertTrue(review.isAnswered)
        assertNull(review.selectedIndex)
        assertNull(restored[legacy.id]?.reviewOptionOrder)
    }

    @Test
    fun completedLegacyRecordWinsOverStaleDrillAnswersAndQuestionIds() {
        val id = "legacy-final"
        val completed = ExamRecordEntity(
            id, 2L, Track.ENGINE_MGT.name, "PRACTICE", 1, 2, 50.0, false,
            2, 1, "COMPLETED", "C1-Q1,C1-Q2",
            """[{"qid":"C1-Q1","sel":0,"sub":true,"cor":true},{"qid":"C1-Q2","sel":1,"sub":true,"cor":false}]"""
        )
        val staleDrill = DrillSessionEntity(
            id = id, track = Track.ENGINE_MGT.name, questionIds = "C1-Q3,C1-Q4",
            answersJson = """[{"qid":"C1-Q3","sel":0,"sub":true,"cor":false}]"""
        )

        val source = SessionJsonHelper.selectReviewSource(completed, staleDrill)
        val restored = SessionJsonHelper.deserializeAnswers(source.answersJson)

        assertEquals("C1-Q1,C1-Q2", source.questionIds)
        assertEquals(setOf("C1-Q1", "C1-Q2"), restored.keys)
        assertEquals(true, restored["C1-Q1"]?.isCorrect)
        assertEquals(false, restored["C1-Q2"]?.isCorrect)
        assertNull(restored["C1-Q1"]?.reviewIsCorrect)
        val reviewed = listOf("C1-Q1", "C1-Q2").map { questionId ->
            buildSessionReviewItem(question().copy(id = questionId), restored[questionId], id, false, true)
        }
        assertEquals(1, reviewed.count { it.isMissed })
        assertNull(reviewed[1].selectedIndex)
    }

    @Test
    fun lateActiveAutosaveCannotResurrectCompletedSession() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val repository = ReviewerRepository(HyperionDatabase.getInstance(context))
        val id = "active-race-${System.nanoTime()}"
        val track = Track.ENGINE_MGT

        repository.saveActiveSession(
            track = track, mode = QuizMode.PRACTICE, functionId = "F1", competenceId = "C1",
            currentQuestionIndex = 0, timeRemainingSeconds = 0,
            questionIds = listOf("C1-Q1"), answers = emptyMap(), sessionId = id
        )
        assertEquals("C1-Q1", repository.getActiveSessionForTrackOnce(track.name)?.questionIds)

        repository.saveExamRecord(
            com.nhyle.hyperionmaritime.data.model.ExamResult(
                examId = id, timestamp = 2L, track = track, mode = QuizMode.PRACTICE,
                totalQuestions = 1, correctCount = 1, rawPointsEarned = 1, maxPointsPossible = 1,
                overallPercentage = 100.0, isOverallPassed = true,
                functionScores = emptyList(), competenceScores = emptyList(),
                questionStates = completedReviewStates(
                    listOf(question()),
                    mapOf("C1-Q1" to UserQuestionState("C1-Q1", selectedIndex = 0))
                )
            ),
            listOf("C1-Q1")
        )
        repository.clearActiveSession(track)

        repository.saveActiveSession(
            track = track, mode = QuizMode.PRACTICE, functionId = "F1", competenceId = "C1",
            currentQuestionIndex = 0, timeRemainingSeconds = 0,
            questionIds = listOf("C1-Q1"), answers = emptyMap(), sessionId = id
        )

        assertNull(repository.getActiveSessionForTrackOnce(track.name))
    }

    @Test
    fun lateAutosaveCannotReplaceCompletedReviewData() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val repository = ReviewerRepository(HyperionDatabase.getInstance(context))
        val id = "review-race-${System.nanoTime()}"
        val question = question()
        val finalAnswers = completedReviewStates(
            listOf(question),
            mapOf(question.id to UserQuestionState(question.id, selectedIndex = 0))
        )
        val inProgressDrill = DrillSessionEntity(
            id = id,
            track = question.track.name,
            questionIds = question.id,
            answeredCount = 1,
            totalItems = 1,
            answersJson = "stale"
        )
        repository.saveDrillSession(inProgressDrill)
        repository.insertOrUpdateExamRecord(
            ExamRecordEntity(id, 1L, question.track.name, "PRACTICE", 0, 1, 0.0, false, 1, 0, "IN_PROGRESS", question.id, "stale")
        )

        repository.saveExamRecord(
            com.nhyle.hyperionmaritime.data.model.ExamResult(
                examId = id,
                timestamp = 2L,
                track = question.track,
                mode = com.nhyle.hyperionmaritime.data.model.QuizMode.PRACTICE,
                totalQuestions = 1,
                correctCount = 1,
                rawPointsEarned = 1,
                maxPointsPossible = 1,
                overallPercentage = 100.0,
                isOverallPassed = true,
                functionScores = emptyList(),
                competenceScores = emptyList(),
                questionStates = finalAnswers
            ),
            listOf(question.id)
        )

        repository.saveDrillSession(inProgressDrill.copy(answersJson = "late-stale"))
        repository.insertOrUpdateExamRecord(
            ExamRecordEntity(id, 3L, question.track.name, "PRACTICE", 0, 1, 0.0, false, 1, 0, "IN_PROGRESS", question.id, "late-stale")
        )

        val drill = repository.getDrillSessionById(id)
        val record = repository.getExamRecordById(id)
        assertTrue(drill?.isCompleted == true)
        assertEquals(1, drill?.correctCount)
        assertEquals(true, SessionJsonHelper.deserializeAnswers(drill!!.answersJson)[question.id]?.reviewIsCorrect)
        assertTrue(record?.detailsSummary?.startsWith("COMPLETED") == true)
        assertEquals(true, SessionJsonHelper.deserializeAnswers(record!!.answersJson)[question.id]?.reviewIsCorrect)
    }
}
