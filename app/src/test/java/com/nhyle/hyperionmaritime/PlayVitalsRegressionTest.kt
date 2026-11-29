package com.nhyle.hyperionmaritime

import com.nhyle.hyperionmaritime.data.model.Difficulty
import com.nhyle.hyperionmaritime.data.model.classifyQuestionDifficulty
import com.nhyle.hyperionmaritime.viewmodel.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayVitalsRegressionTest {

    @Test
    fun warmedQuestionBankIsRequiredBeforeRenderingBankDependentScreens() {
        assertTrue(requiresLoadedQuestionBank(Screen.PracticeCompetenceSelect()))
        assertTrue(requiresLoadedQuestionBank(Screen.PracticeConfig(competenceId = "C1")))
        assertTrue(requiresLoadedQuestionBank(Screen.Bookmarks))
        assertTrue(requiresLoadedQuestionBank(Screen.Vault))
        assertTrue(requiresLoadedQuestionBank(Screen.MockHub))
        assertTrue(requiresLoadedQuestionBank(Screen.SessionReview("saved")))
        assertFalse(requiresLoadedQuestionBank(Screen.Home))
        assertFalse(requiresLoadedQuestionBank(Screen.TrackSelection))
        assertTrue(requiresLoadedQuestionBank(Screen.Store))
        assertTrue(requiresLoadedQuestionBank(Screen.Activation))
        assertTrue(requiresLoadedQuestionBank(Screen.License))
    }

    @Test
    fun reusedDifficultyPatternPreservesOriginalGradingThresholds() {
        val shortOptions = listOf("A", "B", "C", "D")
        assertEquals(Difficulty.DIFFICULT, classifyQuestionDifficulty("The speed was 12.5 kts", shortOptions))
        assertEquals(Difficulty.DIFFICULT, classifyQuestionDifficulty("What is the immediate action?", shortOptions))
        assertEquals(Difficulty.MODERATE, classifyQuestionDifficulty("What precaution should the operator take?", shortOptions))
        assertEquals(Difficulty.EASY, classifyQuestionDifficulty("What does EPIRB mean?", shortOptions))
        assertEquals(Difficulty.MODERATE, classifyQuestionDifficulty("A".repeat(131), shortOptions))
        assertEquals(Difficulty.DIFFICULT, classifyQuestionDifficulty("A".repeat(221), listOf("B".repeat(181))))
    }
}
