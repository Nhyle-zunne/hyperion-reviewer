package com.nhyle.hyperionmaritime.data.mastery

import com.nhyle.hyperionmaritime.data.local.ActiveSessionSnapshot
import com.nhyle.hyperionmaritime.data.model.Difficulty
import com.nhyle.hyperionmaritime.data.model.Question
import com.nhyle.hyperionmaritime.data.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuestionMasteryTest {
    @Test
    fun canonicalIdentityMatchesSharedBank() {
        assertEquals("D-F1-C1-014", canonicalMasteryQuestionId(Track.DECK_OIC_NW, "D-F1-C1-014"))
        assertEquals("D-F3-C17-025", canonicalMasteryQuestionId(Track.DECK_OIC_NW, "O-F3-C17-025"))
        assertEquals("D-F3-C17-025", canonicalMasteryQuestionId(Track.DECK_OIC_NW, "O-F3-C17-٠٢٥"))
        assertEquals("G-C1-P10-004", canonicalMasteryQuestionId(Track.GMDSS_GOC, "C1-P10-4"))
        assertEquals("EW-C1-005", canonicalMasteryQuestionId(Track.ENGINE_OIC_EW, "EW-C1-0005"))
        assertEquals("DM-C7-014", canonicalMasteryQuestionId(Track.DECK_MGT, "DM-C7-0014"))
        assertEquals("EM-C8-1505", canonicalMasteryQuestionId(Track.ENGINE_MGT, "EM-C8-1505"))
        assertNull(canonicalMasteryQuestionId(Track.DECK_MGT, "EW-C1-0005"))
        assertNull(canonicalMasteryQuestionId(Track.DECK_OIC_NW, "FALLBACK-F1-C9-003"))
    }

    @Test
    fun builtInDeckExamplesDoNotInheritPublishedMastery() {
        val example = Question(
            "O-F1-C7-001", Track.DECK_OIC_NW, "F1", "C7", "Radiotelephony",
            "Which message marker?", listOf("Information", "Warning"), 1,
            "IMO SMCP and INTERCO Visual Signalling standard specification.", Difficulty.EASY
        )
        assertEquals("local:O-F1-C7-001", example.masteryKey().questionId)
        assertEquals("D-F1-C7-001", example.copy(explanation = "Published explanation").masteryKey().questionId)
        assertEquals("local:free:O-F1-C7-001", example.copy(explanation = "Published explanation").masteryKey(free = true).questionId)
        val c9 = example.copy(
            id = "O-F1-C9-001", competenceId = "C9",
            explanation = "Under steady headway, hydrodynamic effects dictate ship manoeuvrability and pivot point location."
        )
        assertEquals("local:O-F1-C9-001", c9.masteryKey().questionId)
    }

    @Test
    fun rangePreservesOriginalPositionsAndOrder() {
        val pool = listOf("first", "second", "third", "fourth")
        assertEquals(listOf("second", "third"), practiceQuestionRange(pool, 2, 3))
        assertEquals(listOf("fourth"), practiceQuestionRange(pool, 4, 100))
        assertEquals(pool, practiceQuestionRange(pool, 1, null))
        assertEquals(emptyList<String>(), practiceQuestionRange(emptyList<String>(), 1, 3))
    }

    @Test
    fun freeSnapshotRetainsShuffleButCannotReplaceAuthorizedContent() {
        val source = Question(
            "D-F1-C1-014", Track.DECK_OIC_NW, "F1", "C1", "Navigation",
            "What heading?", listOf("North", "East"), 0, "Use the bearing.", Difficulty.EASY
        )
        val shuffled = source.copy(options = listOf("East", "North"), correctAnswerIndex = 1)
        assertTrue(shuffled.matchesFreePracticeQuestion(source))
        assertFalse(shuffled.copy(correctAnswerIndex = 0).matchesFreePracticeQuestion(source))
        assertFalse(shuffled.copy(explanation = "Different content").matchesFreePracticeQuestion(source))
        assertFalse(shuffled.copy(track = Track.GMDSS_GOC).matchesFreePracticeQuestion(source))
    }

    @Test
    fun legacyFreeSessionUsesVerifiedPoolWithoutMakingPaidSessionsFree() {
        val question = Question(
            "D-F1-C1-014", Track.DECK_OIC_NW, "F1", "C1", "Navigation",
            "What heading?", listOf("North", "East"), 0, "Use the bearing.", Difficulty.EASY
        )
        val oldSnapshot = ActiveSessionSnapshot(
            sessionId = "old-free", track = Track.DECK_OIC_NW.name,
            mode = "PRACTICE", competenceOrPart = "C1", questions = listOf(question),
            selectedAnswers = emptyMap(), firstAttemptStatus = emptyMap(),
            currentIndex = 0, totalQuestions = 1, hasFreeSourceMetadata = false
        )
        val matchesKnownFreeQuestion: (Boolean, Boolean) -> Boolean = { crp, _ -> crp }
        assertEquals(FreePracticeOrigin.CRP,
            resumedFreePracticeOrigin(oldSnapshot, Track.DECK_OIC_NW, matchesKnownFreeQuestion))
        assertEquals("local:free:D-F1-C1-014", question.masteryKey(free = true).questionId)
        assertEquals(FreePracticeOrigin.NONE,
            resumedFreePracticeOrigin(oldSnapshot.copy(hasFreeSourceMetadata = true), Track.DECK_OIC_NW, matchesKnownFreeQuestion))
        assertEquals(FreePracticeOrigin.LEGACY_UNVERIFIED,
            resumedFreePracticeOrigin(oldSnapshot, Track.DECK_OIC_NW) { _, _ -> false })
        assertEquals(FreePracticeOrigin.LEGACY_UNVERIFIED,
            resumedFreePracticeOrigin(oldSnapshot.copy(hasFreeSourceMetadata = true, masteryLocalOnly = true),
                Track.DECK_OIC_NW) { _, _ -> false })
        assertEquals(FreePracticeOrigin.LEGACY_UNVERIFIED,
            resumedFreePracticeOrigin(oldSnapshot.copy(hasFreeSourceMetadata = true, isCrpMode = true),
                Track.DECK_OIC_NW) { _, _ -> false })
        // Licensed GMDSS CRP can contain more than the restricted free pool.
        // Such sessions must keep local mastery even when free access is denied.
        assertEquals(FreePracticeOrigin.LEGACY_UNVERIFIED,
            resumedFreePracticeOrigin(oldSnapshot.copy(
                track = Track.GMDSS_GOC.name, hasFreeSourceMetadata = true,
                isCrpMode = true, isOperationalReview = false
            ), Track.GMDSS_GOC) { _, _ -> false })
        assertEquals(FreePracticeOrigin.NONE,
            resumedFreePracticeOrigin(oldSnapshot.copy(mode = "MOCK"), Track.DECK_OIC_NW, matchesKnownFreeQuestion))
    }
}
