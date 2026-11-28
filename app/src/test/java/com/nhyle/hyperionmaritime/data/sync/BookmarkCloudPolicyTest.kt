package com.nhyle.hyperionmaritime.data.sync

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class BookmarkCloudPolicyTest {
    @Test fun onlyBookmarkDataAndMarkersLeaveAndroid() {
        val storage = JSONObject()
            .put("hyperion-bookmarks", "{\"state\":{\"items\":[{\"id\":\"Q1\"}]}}")
            .put("hyperion-mastered", "[{\"track_id\":\"DECK_OIC_NW\",\"question_id\":\"D-F1-C1-014\",\"mastered\":false,\"changed_at_ms\":123}]")
            .put("hyperion-vault", "private mistakes")
            .put("hyperion-history", "private history")
            .put("hyperion-progress-deletions", JSONObject()
                .put("bookmarks", JSONObject().put("Q0", JSONObject().put("at", 99).put("deleted", true)))
                .put("vault", JSONObject().put("M1", JSONObject().put("at", 100).put("deleted", true))).toString())
        val result = BookmarkCloudPolicy.project(JSONObject()
            .put("version", 1).put("storage", storage)
            .put("activeSession", JSONObject().put("questions", "private session")))
        val outputStorage = result.getJSONObject("storage")
        assertEquals(3, outputStorage.length())
        assertTrue(outputStorage.getString("hyperion-mastered").contains("D-F1-C1-014"))
        assertTrue(outputStorage.has("hyperion-bookmarks"))
        assertEquals("Q1", JSONObject(outputStorage.getString("hyperion-bookmarks"))
            .getJSONObject("state").getJSONArray("items").getJSONObject(0).getString("id"))
        val ledger = JSONObject(outputStorage.getString("hyperion-progress-deletions"))
        assertTrue(ledger.getJSONObject("bookmarks").has("Q0"))
        assertFalse(ledger.has("vault"))
        assertTrue(result.isNull("activeSession"))
        assertEquals("bookmarks-mastery-v1", BookmarkCloudPolicy.VERSION)
    }

    @Test fun emptyRemoteSnapshotDoesNotIntroduceOtherProgressSections() {
        val result = BookmarkCloudPolicy.project(JSONObject().put("storage", JSONObject()))
        assertEquals(3, result.getJSONObject("storage").length())
        assertTrue(result.getJSONObject("storage").isNull("hyperion-mastered"))
        assertTrue(result.getJSONObject("storage").isNull("hyperion-bookmarks"))
        assertEquals(0, JSONObject(result.getJSONObject("storage")
            .getString("hyperion-progress-deletions")).getJSONObject("bookmarks").length())
    }
}
