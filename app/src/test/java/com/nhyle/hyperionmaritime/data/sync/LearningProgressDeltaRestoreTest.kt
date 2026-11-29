package com.nhyle.hyperionmaritime.data.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nhyle.hyperionmaritime.data.local.BookmarkEntity
import com.nhyle.hyperionmaritime.data.local.ExamRecordEntity
import com.nhyle.hyperionmaritime.data.local.HyperionDatabase
import com.nhyle.hyperionmaritime.data.local.MistakeEntity
import com.nhyle.hyperionmaritime.data.local.MistakesVaultManager
import com.nhyle.hyperionmaritime.data.local.QuestionEntity
import com.nhyle.hyperionmaritime.data.mastery.MasteryQuestionKey
import com.nhyle.hyperionmaritime.data.mastery.QuestionMasteryStore
import com.nhyle.hyperionmaritime.data.model.Track
import com.nhyle.hyperionmaritime.data.repository.MaritimeQuestionBank
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class LearningProgressDeltaRestoreTest {
    @Test fun unchangedCloudBookmarkDoesNotReplaceExistingRoomRecords() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        MaritimeQuestionBank.init(context)
        val database = HyperionDatabase.getInstance(context)
        val id = "SYNC_DELTA_QUESTION_" + System.nanoTime()

        val question = JSONObject()
            .put("id", id)
            .put("track", "DECK_OIC_NW")
            .put("functionId", "F1")
            .put("competenceId", "C1")
            .put("topic", "Synchronization")
            .put("questionText", "Which choice represents a safe repeat sync?")
            .put("options", JSONArray(listOf("No rewrite", "Duplicate row", "Delete history", "Bypass license")))
            .put("correctAnswerIndex", 0)
            .put("difficulty", "EASY")
            .put("explanation", "An unchanged cloud snapshot must not rewrite local data.")
            .put("savedAt", 1_750_000_000_000L)

        fun snapshot() = JSONObject().put("storage", JSONObject().put(
            "hyperion-bookmarks",
            JSONObject().put("version", 0).put("state", JSONObject()
                .put("items", JSONArray().put(JSONObject(question.toString())))).toString()
        ))

        try {
            LearningProgressSyncAdapter.applyCloudSnapshot(context, snapshot())
            val firstBookmark = database.bookmarkDao().getAllBookmarksOnce().first { it.questionId == id }
            val firstRowId = rowId(database, "bookmarks", "questionId", id)
            val firstQuestionRow = rowId(database, "questions", "id", id)

            LearningProgressSyncAdapter.applyCloudSnapshot(context, snapshot())
            val secondBookmark = database.bookmarkDao().getAllBookmarksOnce().first { it.questionId == id }
            assertEquals(firstBookmark, secondBookmark)
            assertEquals("Same bookmark must not be reinserted", firstRowId, rowId(database, "bookmarks", "questionId", id))
            assertEquals("Same saved question must not be reinserted", firstQuestionRow, rowId(database, "questions", "id", id))

            question.put("savedAt", 1_750_000_001_000L)
            LearningProgressSyncAdapter.applyCloudSnapshot(context, snapshot())
            assertEquals(1_750_000_001_000L,
                database.bookmarkDao().getAllBookmarksOnce().first { it.questionId == id }.addedTimestamp)
        } finally {
            database.bookmarkDao().removeBookmark(id)
        }
    }

    @Test fun emptyCloudMistakesDoNotRewriteTheOfflineVaultFile() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        MaritimeQuestionBank.init(context)
        val vault = MistakesVaultManager.getVaultFile(context)
        val before = vault.takeIf { it.exists() }?.readBytes()
        try {
            if (vault.exists()) vault.delete()
            LearningProgressSyncAdapter.applyCloudSnapshot(context, JSONObject().put("storage", JSONObject()))
            assertFalse("An empty unchanged vault must not be needlessly recreated", vault.exists())
        } finally {
            if (before != null) vault.writeBytes(before) else vault.delete()
        }
    }

    @Test fun upgradeKeepsRoomHistoryAndIncludesPendingEditsInTheNextUpload() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        MaritimeQuestionBank.init(context)
        val database = HyperionDatabase.getInstance(context)
        val prefs = context.getSharedPreferences("progress-upgrade-restore-test", Context.MODE_PRIVATE)
        val owner = "progress-upgrade-owner"
        val track = Track.DECK_OIC_NW
        val id = "SYNC_UPGRADE_QUESTION_" + System.nanoTime()
        val roomHistory = ExamRecordEntity(
            id = id, timestamp = 1_750_000_000_000L, track = track.name, mode = "PRACTICE",
            rawScore = 1, maxScore = 1, percentage = 100.0, isPassed = true, totalQuestions = 1,
            correctCount = 1, detailsSummary = "Saved before upgrade"
        )
        val question = QuestionEntity(
            id = id, track = track.name, competence = "C1", functionId = "F1",
            questionText = "Which edit should remain pending?", optionsJson = "[\"Bookmark\",\"None\"]"
        )
        val pendingBookmark = BookmarkEntity(id, 1_800_000_000_000L)
        val roomMistake = MistakeEntity(id, consecutiveCorrect = 1, timesFailed = 3)
        val mastery = MasteryQuestionKey(track, "D-F1-C1-014")
        val oldBuild = LearningProgressUpgradePause(prefs, 80)
        try {
            database.examRecordDao().insertRecord(roomHistory)
            database.mistakeDao().insertOrUpdate(roomMistake)
            database.questionDao().insertAll(listOf(question))
            val acknowledged = LearningProgressSyncAdapter.localStorageFingerprint(context, owner)
            assertTrue(oldBuild.recordRejection(426))
            assertTrue(oldBuild.isActive())

            database.bookmarkDao().insertBookmark(pendingBookmark)
            QuestionMasteryStore.open(context, owner)
            assertTrue(QuestionMasteryStore.edit(context, owner, mastery, mastered = true))
            assertTrue(QuestionMasteryStore.edit(context, owner, mastery, mastered = false))

            val upgraded = LearningProgressUpgradePause(prefs, 81)
            assertFalse(upgraded.isActive())
            assertTrue(upgraded.isRetryPending())
            assertNotEquals(acknowledged, LearningProgressSyncAdapter.localStorageFingerprint(context, owner))
            val native = LearningProgressSyncAdapter.mergeNativeIntoSnapshot(context, null, owner)
            val storage = BookmarkCloudPolicy.project(native).getJSONObject("storage")
            val bookmarks = JSONObject(storage.getString("hyperion-bookmarks"))
                .getJSONObject("state").getJSONArray("items")
            assertTrue((0 until bookmarks.length()).any { bookmarks.getJSONObject(it).getString("id") == id })
            val mark = JSONArray(storage.getString("hyperion-mastered")).getJSONObject(0)
            assertEquals(mastery.questionId, mark.getString("question_id"))
            assertFalse(mark.getBoolean("mastered"))

            // Applying an older bookmark-only response and then a mastery-capable
            // response must leave the device's pending edits and study rows intact.
            val olderBookmarks = JSONObject(storage.getString("hyperion-bookmarks"))
            val olderItems = olderBookmarks.getJSONObject("state").getJSONArray("items")
            val olderBookmark = (0 until olderItems.length()).asSequence()
                .map(olderItems::getJSONObject)
                .first { it.getString("id") == id }
            olderBookmark.put("savedAt", pendingBookmark.addedTimestamp - 1)
            val cloudStorage = JSONObject().put("hyperion-bookmarks", olderBookmarks.toString())
            val cloudResponse = JSONObject().put("storage", cloudStorage)
            LearningProgressSyncAdapter.applyCloudSnapshot(context, BookmarkCloudPolicy.project(cloudResponse), owner)
            val olderMark = JSONObject(mark.toString()).put("mastered", true)
                .put("changed_at_ms", (mark.getLong("changed_at_ms") - 1).coerceAtLeast(1))
            cloudStorage.put("hyperion-mastered", JSONArray().put(olderMark).toString())
            LearningProgressSyncAdapter.applyCloudSnapshot(context, BookmarkCloudPolicy.project(cloudResponse), owner)

            assertEquals(pendingBookmark, database.bookmarkDao().getAllBookmarksOnce().first { it.questionId == id })
            assertEquals(roomHistory, database.examRecordDao().getExamRecordById(id))
            assertEquals(roomMistake, database.mistakeDao().getMistake(id))
            val outgoing = BookmarkCloudPolicy.project(LearningProgressSyncAdapter.mergeNativeIntoSnapshot(context, null, owner))
            val synced = JSONArray(outgoing.getJSONObject("storage").getString("hyperion-mastered")).getJSONObject(0)
            assertFalse(synced.getBoolean("mastered"))
        } finally {
            database.bookmarkDao().removeBookmark(id)
            database.mistakeDao().removeMistake(id)
            database.examRecordDao().deleteSessionById(id)
        }
    }

    private fun rowId(database: HyperionDatabase, table: String, key: String, id: String): Long {
        return database.openHelper.readableDatabase
            .query("SELECT rowid FROM $table WHERE $key=?", arrayOf(id)).use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getLong(0)
            }
    }
}
