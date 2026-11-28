package com.nhyle.hyperionmaritime.data.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nhyle.hyperionmaritime.data.model.Difficulty
import com.nhyle.hyperionmaritime.data.model.Question
import com.nhyle.hyperionmaritime.data.model.Track
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class ActiveSessionSnapshotMasteryTest {
    @Test
    fun legacySessionWithoutFreeSourceFlagsRemainsDetectableAfterLoading() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val snapshot = ActiveSessionSnapshot(
            sessionId = "legacy-free-mastery-test", track = Track.DECK_OIC_NW.name,
            mode = "PRACTICE", competenceOrPart = "C1",
            questions = listOf(Question(
                "D-F1-C1-014", Track.DECK_OIC_NW, "F1", "C1", "Navigation",
                "What heading?", listOf("North", "East"), 0, "Use the bearing.", Difficulty.EASY
            )),
            selectedAnswers = emptyMap(), firstAttemptStatus = emptyMap(), currentIndex = 0, totalQuestions = 1
        )
        val file = ActiveSessionSnapshotManager.getSnapshotFile(context, snapshot.sessionId)
        try {
            ActiveSessionSnapshotManager.saveSnapshot(context, snapshot)
            assertTrue(ActiveSessionSnapshotManager.loadSnapshotById(context, snapshot.sessionId)!!.hasFreeSourceMetadata)

            val oldJson = JSONObject(file.readText()).apply {
                remove("isCrpMode")
                remove("isOperationalReview")
            }
            file.writeText(oldJson.toString())
            val restored = ActiveSessionSnapshotManager.loadSnapshotById(context, snapshot.sessionId)!!
            assertFalse(restored.hasFreeSourceMetadata)
            assertFalse(restored.isCrpMode)
            assertFalse(restored.isOperationalReview)
            assertFalse(restored.masteryLocalOnly)
        } finally {
            file.delete()
            ActiveSessionSnapshotManager.deleteSnapshot(context, snapshot.track)
        }
    }
}
