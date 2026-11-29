package com.nhyle.hyperionmaritime

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.nhyle.hyperionmaritime.data.local.ActiveSessionSnapshot
import com.nhyle.hyperionmaritime.data.local.ActiveSessionSnapshotManager
import com.nhyle.hyperionmaritime.data.local.DeletedSession
import com.nhyle.hyperionmaritime.data.local.DeletedSessionManager
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class DeletedSessionStreamingTest {
    private lateinit var context: Context
    private lateinit var storage: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        storage = File(context.filesDir, "deleted_sessions.json")
        storage.delete()
    }

    @Test
    fun listLoadsOnlyMetadataAndRestoreLoadsOriginalFullPayload() {
        val largeSnapshot = "Q".repeat(700_000)
        val original = DeletedSession(
            sessionId = "session-1",
            trackName = "DECK_MGT",
            label = "Mock C1",
            date = "2026-11-27",
            progress = "180/200",
            examRecordJson = "{\"answersJson\":\"${"A".repeat(300_000)}\"}",
            drillSessionJson = "{\"answersJson\":\"${"B".repeat(300_000)}\"}",
            snapshotJson = largeSnapshot
        )
        assertTrue(DeletedSessionManager.addDeletedSession(context, original))

        val summaries = DeletedSessionManager.loadDeletedSessions(context)
        assertEquals(1, summaries.size)
        assertEquals(original.sessionId, summaries.single().sessionId)
        assertEquals(original.label, summaries.single().label)
        assertEquals("", summaries.single().examRecordJson)
        assertEquals("", summaries.single().drillSessionJson)
        assertNull(summaries.single().snapshotJson)

        val restored = DeletedSessionManager.loadDeletedSession(context, original.sessionId)
        assertEquals(original, restored)
    }

    @Test
    fun addingAndRemovingEntriesPreservesOlderPayloadsAndUnknownFields() {
        val original = JSONObject()
            .put("sessionId", "legacy")
            .put("trackName", "ENGINE_MGT")
            .put("label", "Older exam")
            .put("date", "2026-11-20")
            .put("progress", "100/200")
            .put("examRecordJson", "X".repeat(800_000))
            .put("drillSessionJson", "Y".repeat(100_000))
            .put("snapshotJson", "Z".repeat(800_000))
            .put("deletedTimestamp", System.currentTimeMillis())
            .put("unrecognizedFutureField", JSONObject().put("rank", 2).put("tags", JSONArray().put(true)))
        storage.writeText(JSONArray().put(original).toString())

        val newest = DeletedSession("new", "DECK_MGT", "Newest", "today", "3/4", "exam", "drill", null)
        assertTrue(DeletedSessionManager.addDeletedSession(context, newest))
        assertEquals(listOf("new", "legacy"), DeletedSessionManager.loadDeletedSessions(context).map { it.sessionId })
        assertTrue(DeletedSessionManager.removeDeletedSession(context, "new"))

        val preserved = JSONArray(storage.readText()).getJSONObject(0)
        assertEquals(original.getString("examRecordJson"), preserved.getString("examRecordJson"))
        assertEquals(original.getString("snapshotJson"), preserved.getString("snapshotJson"))
        assertEquals(2, preserved.getJSONObject("unrecognizedFutureField").getInt("rank"))
        assertEquals("legacy", DeletedSessionManager.loadDeletedSession(context, "legacy")?.sessionId)
    }

    @Test
    fun malformedExistingTrashIsNeverOverwrittenWhenAdding() {
        val original = "[ { \"sessionId\": \"partial\" "
        storage.writeText(original)
        val added = DeletedSession("new", "DECK_MGT", "Newest", "today", "3/4", "exam", "drill", null)

        assertFalse(DeletedSessionManager.addDeletedSession(context, added))
        assertEquals(original, storage.readText())
    }

    @Test
    fun staleSecondDeleteCannotReplaceTheOnlySavedAnswersWithEmptyMetadata() {
        val first = DeletedSession("same-id", "DECK_MGT", "Exam", "today", "4/4", "full exam answers", "", "original choice order")
        assertTrue(DeletedSessionManager.addDeletedSession(context, first))

        val stale = first.copy(examRecordJson = "", snapshotJson = null)
        assertFalse(DeletedSessionManager.addDeletedSession(context, stale))
        assertEquals(first, DeletedSessionManager.loadDeletedSession(context, first.sessionId))

        // A concurrent delete may still see a snapshot after Room rows are gone.
        val snapshotOnly = first.copy(examRecordJson = "", snapshotJson = "partial snapshot")
        assertFalse(DeletedSessionManager.addDeletedSession(context, snapshotOnly))
        assertEquals(first, DeletedSessionManager.loadDeletedSession(context, first.sessionId))
    }

    @Test
    fun failedArchiveWriteLeavesTheExistingLocalFileUntouched() {
        val blockedDirectory = File(context.filesDir, "blocked-archive-root-${System.nanoTime()}")
        blockedDirectory.writeText("This is a file, not a directory")
        val unwritableContext = object : ContextWrapper(context) {
            override fun getFilesDir(): File = blockedDirectory
        }
        val attempt = DeletedSession("new", "DECK_MGT", "Exam", "today", "3/4", "original answers", "", null)

        assertFalse(DeletedSessionManager.addDeletedSession(unwritableContext, attempt))
        assertEquals("This is a file, not a directory", blockedDirectory.readText())
    }

    @Test
    fun snapshotSaverReportsWriteFailureSoRestoreCanKeepTheBackup() {
        val snapshot = ActiveSessionSnapshot(
            sessionId = "nonexistent-folder-${System.nanoTime()}/missing",
            track = "DECK_MGT",
            mode = "PRACTICE",
            competenceOrPart = "C1",
            questions = emptyList(),
            selectedAnswers = emptyMap(),
            firstAttemptStatus = emptyMap(),
            currentIndex = 0,
            totalQuestions = 0
        )

        assertFalse(ActiveSessionSnapshotManager.saveSnapshot(context, snapshot))
    }

    @Test
    fun expiredEntriesAreRemovedAfterThirtyDaysWithoutAffectingNewerSessions() {
        val expired = DeletedSession("expired", "DECK_MGT", "Old", "old", "4/4", "exam", "", null,
            deletedTimestamp = System.currentTimeMillis() - 31L * 24 * 60 * 60 * 1000)
        val recent = DeletedSession("recent", "DECK_MGT", "Recent", "today", "4/4", "exam", "", null)
        DeletedSessionManager.saveDeletedSessions(context, listOf(expired, recent))

        assertEquals(listOf("recent"), DeletedSessionManager.loadDeletedSessions(context).map { it.sessionId })
        assertNull(DeletedSessionManager.loadDeletedSession(context, "expired"))
        assertEquals(1, JSONArray(storage.readText()).length())
        assertEquals(recent, DeletedSessionManager.loadDeletedSession(context, "recent"))
    }

    @Test
    fun oldDuplicateIdDoesNotHideRecoverableNewerEntry() {
        val old = DeletedSession("shared", "DECK_MGT", "Old", "old", "1/2", "old answers", "", null,
            deletedTimestamp = System.currentTimeMillis() - 31L * 24 * 60 * 60 * 1000)
        val recent = old.copy(label = "Current", examRecordJson = "correct answers", deletedTimestamp = System.currentTimeMillis())
        DeletedSessionManager.saveDeletedSessions(context, listOf(old, recent))

        assertEquals(listOf("shared"), DeletedSessionManager.loadDeletedSessions(context).map { it.sessionId })
        assertEquals(recent, DeletedSessionManager.loadDeletedSession(context, "shared"))
    }
}
