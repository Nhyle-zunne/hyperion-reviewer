package com.nhyle.hyperionmaritime.data.mastery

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
        assertEquals("G-C1-P10-004", canonicalMasteryQuestionId(Track.GMDSS_GOC, "C1-P10-4"))
        assertEquals("EW-C1-005", canonicalMasteryQuestionId(Track.ENGINE_OIC_EW, "EW-C1-0005"))
        assertEquals("DM-C7-014", canonicalMasteryQuestionId(Track.DECK_MGT, "DM-C7-0014"))
        assertEquals("EM-C8-1505", canonicalMasteryQuestionId(Track.ENGINE_MGT, "EM-C8-1505"))
        assertNull(canonicalMasteryQuestionId(Track.DECK_MGT, "EW-C1-0005"))
        assertNull(canonicalMasteryQuestionId(Track.DECK_OIC_NW, "FALLBACK-F1-C9-003"))
    }

    @Test
    fun undoWinsAndLocalClockNeverMovesBackwards() {
        val mastered = MasteryVersion(true, 20)
        val undone = MasteryVersion(false, 20)
        assertTrue(undone.isNewerThan(mastered))
        assertFalse(mastered.isNewerThan(undone))
        assertEquals(MasteryVersion(false, 21), mastered.toggledAt(10))
        assertEquals(MasteryVersion(true, 30), undone.toggledAt(30))
    }

    @Test
    fun rangePreservesOriginalPositionsAndOrder() {
        val pool = listOf("first", "second", "third", "fourth")
        assertEquals(listOf("second", "third"), practiceQuestionRange(pool, 2, 3))
        assertEquals(listOf("fourth"), practiceQuestionRange(pool, 4, 100))
        assertEquals(pool, practiceQuestionRange(pool, 1, null))
        assertEquals(emptyList<String>(), practiceQuestionRange(emptyList(), 1, 3))
    }
}
