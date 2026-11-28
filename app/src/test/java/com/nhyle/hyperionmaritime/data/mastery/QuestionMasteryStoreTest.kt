package com.nhyle.hyperionmaritime.data.mastery

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nhyle.hyperionmaritime.data.model.Track
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class QuestionMasteryStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences("hyperion_question_mastery", Context.MODE_PRIVATE)
    private val first = MasteryQuestionKey(Track.DECK_OIC_NW, "D-F1-C1-014")
    private val second = MasteryQuestionKey(Track.GMDSS_GOC, "G-C1-P10-004")

    @Test
    fun retainsPreviouslyMasteredQuestionsAndWritesOnlyLocalSelections() {
        val owner = "legacy-owner"
        prefs.edit().putString(owner, """
            [
              {"track_id":"DECK_OIC_NW","question_id":"D-F1-C1-014","mastered":true,"changed_at_ms":1,"dirty":true},
              {"track_id":"GMDSS_GOC","question_id":"G-C1-P10-004","mastered":false,"changed_at_ms":2,"dirty":true}
            ]
        """.trimIndent()).commit()

        QuestionMasteryStore.open(context, owner)
        assertEquals(setOf(first), QuestionMasteryStore.state.value.mastered)
        assertTrue(QuestionMasteryStore.edit(context, owner, second))
        assertTrue(QuestionMasteryStore.edit(context, owner, first, mastered = false))
        val stored = JSONArray(prefs.getString(owner, "[]"))
        assertEquals(1, stored.length())
        assertEquals(second.questionId, stored.getJSONObject(0).getString("question_id"))
        assertFalse(stored.getJSONObject(0).has("dirty"))

        QuestionMasteryStore.open(context, null)
        QuestionMasteryStore.open(context, owner)
        assertEquals(setOf(second), QuestionMasteryStore.state.value.mastered)
    }

    @Test
    fun isolatesAccountsAndSignedOutMasteryOnTheSameDevice() {
        QuestionMasteryStore.open(context, "first-owner")
        assertTrue(QuestionMasteryStore.edit(context, "first-owner", first))

        QuestionMasteryStore.open(context, "second-owner")
        assertTrue(QuestionMasteryStore.state.value.mastered.isEmpty())
        assertFalse(QuestionMasteryStore.edit(context, "first-owner", second))
        assertTrue(QuestionMasteryStore.edit(context, "second-owner", second))

        QuestionMasteryStore.open(context, null)
        assertTrue(QuestionMasteryStore.state.value.mastered.isEmpty())
        QuestionMasteryStore.open(context, "first-owner")
        assertEquals(setOf(first), QuestionMasteryStore.state.value.mastered)
        QuestionMasteryStore.open(context, "second-owner")
        assertEquals(setOf(second), QuestionMasteryStore.state.value.mastered)
    }
}
