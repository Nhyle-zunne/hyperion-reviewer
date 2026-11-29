package com.nhyle.hyperionmaritime.data.mastery

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.nhyle.hyperionmaritime.data.model.Track
import com.nhyle.hyperionmaritime.data.sync.LearningProgressSyncAdapter
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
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
    private val cloudTombstone = """[{"track_id":"DECK_OIC_NW","question_id":"D-F1-C1-014","mastered":false,"changed_at_ms":123}]"""

    @Test
    fun retainsTimestampsAndUnmarksForCrossDeviceMerging() {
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
        assertEquals(2, stored.length())
        val firstMark = (0 until stored.length()).map { stored.getJSONObject(it) }.first { it.getString("question_id") == first.questionId }
        assertFalse(firstMark.getBoolean("mastered"))
        assertTrue(firstMark.getLong("changed_at_ms") > 1L)
        assertFalse(firstMark.has("dirty"))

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

    @Test
    fun mergesOtherDeviceMarksAndPreservesNewerOfflineUnmarks() {
        val owner = "sync-owner"
        QuestionMasteryStore.open(context, owner)
        assertTrue(QuestionMasteryStore.edit(context, owner, first))
        val local = JSONArray(QuestionMasteryStore.cloudSnapshot(context, owner))
        val changedAt = local.getJSONObject(0).getLong("changed_at_ms")
        val fromOtherDevice = JSONArray().put(org.json.JSONObject()
            .put("track_id", first.track.name).put("question_id", first.questionId)
            .put("mastered", false).put("changed_at_ms", changedAt + 10L))
        QuestionMasteryStore.mergeCloud(context, owner, fromOtherDevice.toString())
        assertFalse(first in QuestionMasteryStore.state.value.mastered)
        QuestionMasteryStore.mergeCloud(context, owner, local.toString())
        assertFalse(first in QuestionMasteryStore.state.value.mastered)
        assertFalse(JSONArray(QuestionMasteryStore.cloudSnapshot(context, owner)).getJSONObject(0).getBoolean("mastered"))
    }

    @Test
    fun neverExportsLocalFreeMarks() {
        val owner = "free-owner"
        QuestionMasteryStore.open(context, owner)
        assertTrue(QuestionMasteryStore.edit(context, owner, MasteryQuestionKey(Track.DECK_OIC_NW, "local:free:1")))
        assertEquals(0, JSONArray(QuestionMasteryStore.cloudSnapshot(context, owner)).length())
    }

    @Test
    fun oversizedMasteryDoesNotBlockOtherProgressAndRemainsOnDevice() {
        val owner = "large-mastery-owner"
        val localMarks = JSONArray()
        repeat(3001) { index ->
            localMarks.put(JSONObject().put("track_id", Track.DECK_OIC_NW.name)
                .put("question_id", "D-F1-C1-${(index + 1).toString().padStart(3, '0')}")
                .put("mastered", true).put("changed_at_ms", index + 1L))
        }
        assertTrue(prefs.edit().putString(owner, localMarks.toString()).commit())
        assertNull(LearningProgressSyncAdapter.mergeMasteryForBookmarkSync(context, owner, null))
        assertEquals(3001, JSONArray(prefs.getString(owner, "[]")).length())
    }

    @Test
    fun corruptLocalMasteryPreservesCloudMasteryForBookmarkSync() {
        val owner = "corrupt-mastery-owner"
        val corrupt = "invalid JSON"
        assertTrue(prefs.edit().putString(owner, corrupt).commit())

        assertEquals(cloudTombstone, LearningProgressSyncAdapter.mergeMasteryForBookmarkSync(context, owner, cloudTombstone))
        assertNull(LearningProgressSyncAdapter.mergeMasteryForBookmarkSync(context, owner, null))
        assertEquals(corrupt, prefs.getString(owner, null))
    }

    @Test
    fun failedLocalMasteryWritePreservesCloudMasteryForBookmarkSync() {
        val owner = "failed-mastery-write-owner"
        val local = """[{"track_id":"GMDSS_GOC","question_id":"G-C1-P10-004","mastered":true,"changed_at_ms":100}]"""
        assertTrue(prefs.edit().putString(owner, local).commit())
        val failingPrefs = object : SharedPreferences by prefs {
            override fun edit() = object : SharedPreferences.Editor by prefs.edit() {
                override fun putString(key: String?, value: String?) = this
                override fun commit() = false
            }
        }
        val failingContext = object : ContextWrapper(context) {
            override fun getApplicationContext() = this
            override fun getSharedPreferences(name: String?, mode: Int) = failingPrefs
        }

        assertEquals(cloudTombstone, LearningProgressSyncAdapter.mergeMasteryForBookmarkSync(failingContext, owner, cloudTombstone))
        assertEquals(local, prefs.getString(owner, null))
    }

    @Test
    fun bookmarkSyncOmitsEmptyMasteryAndKeepsTombstones() {
        val owner = "empty-mastery-owner"
        assertNull(LearningProgressSyncAdapter.mergeMasteryForBookmarkSync(context, owner, null))
        LearningProgressSyncAdapter.mergeMasteryForBookmarkSync(context, owner, cloudTombstone)
        val uploaded = JSONArray(LearningProgressSyncAdapter.mergeMasteryForBookmarkSync(context, owner, null))
        assertEquals(1, uploaded.length())
        assertFalse(uploaded.getJSONObject(0).getBoolean("mastered"))
    }

    @Test
    fun bookmarkSyncPropagatesMasteryCancellation() {
        val cancelled = CancellationException("test cancellation")
        val cancelledContext = object : ContextWrapper(context) {
            override fun getApplicationContext() = this
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = throw cancelled
        }

        assertSame(cancelled, assertThrows(CancellationException::class.java) {
            LearningProgressSyncAdapter.mergeMasteryForBookmarkSync(cancelledContext, "cancelled-owner", cloudTombstone)
        })
    }
}
