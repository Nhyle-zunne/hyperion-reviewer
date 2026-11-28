package com.nhyle.hyperionmaritime.data.sync

import org.json.JSONArray
import org.json.JSONObject

/** Cloud persistence includes bookmarks only. All other study data stays in Room. */
internal object BookmarkCloudPolicy {
    const val VERSION = "bookmarks-only-v1"

    fun project(snapshot: JSONObject?): JSONObject {
        val storage = snapshot?.optJSONObject("storage") ?: JSONObject()
        val rawLedger = runCatching {
            JSONObject(storage.optString("hyperion-progress-deletions", "{}"))
        }.getOrDefault(JSONObject())
        val bookmarkLedger = JSONObject()
            .put("version", 1)
            .put("bookmarks", JSONObject(rawLedger.optJSONObject("bookmarks")?.toString() ?: "{}"))
        val bookmarks = storage.opt("hyperion-bookmarks") ?: JSONObject.NULL
        return JSONObject()
            .put("version", 1)
            .put("savedAt", snapshot?.optLong("savedAt", 0L) ?: 0L)
            .put("activeSessionChangedAt", 0)
            .put("activeSession", JSONObject.NULL)
            .put("changedSections", JSONArray())
            .put("storage", JSONObject()
                .put("hyperion-bookmarks", bookmarks)
                .put("hyperion-progress-deletions", bookmarkLedger.toString()))
    }
}
