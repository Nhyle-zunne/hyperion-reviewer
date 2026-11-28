package com.nhyle.hyperionmaritime.data.mastery

import android.content.Context
import com.nhyle.hyperionmaritime.data.model.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class QuestionMasteryState(
    val owner: String? = null,
    val ready: Boolean = false,
    val mastered: Set<MasteryQuestionKey> = emptySet(),
    val storageError: Boolean = false
)

internal object QuestionMasteryStore {
    private val mutableState = MutableStateFlow(QuestionMasteryState())
    val state = mutableState.asStateFlow()

    @Synchronized
    fun open(context: Context, owner: String?) {
        if (mutableState.value.ready && mutableState.value.owner == owner) return
        mutableState.value = QuestionMasteryState(owner = owner)
        try {
            val saved = JSONArray(preferences(context).getString(storageKey(owner), "[]") ?: "[]")
            val mastered = buildSet {
                for (index in 0 until saved.length()) {
                    val item = saved.getJSONObject(index)
                    val key = parseKey(item) ?: continue
                    when (item.opt("mastered")) {
                        true -> add(key)
                        false -> remove(key)
                    }
                }
            }
            mutableState.value = QuestionMasteryState(owner, ready = true, mastered = mastered)
        } catch (_: Exception) {
            mutableState.value = QuestionMasteryState(owner = owner, storageError = true)
        }
    }

    @Synchronized
    fun edit(context: Context, owner: String?, key: MasteryQuestionKey, mastered: Boolean? = null): Boolean {
        val current = mutableState.value
        if (current.owner != owner || !current.ready) return false
        val wasMastered = key in current.mastered
        val next = mastered ?: !wasMastered
        if (next == wasMastered) return false

        val updated = if (next) current.mastered + key else current.mastered - key
        val saved = JSONArray()
        for (entry in updated) {
            saved.put(JSONObject()
                .put("track_id", entry.track.name)
                .put("question_id", entry.questionId)
                .put("mastered", true))
        }
        check(preferences(context).edit().putString(storageKey(owner), saved.toString()).commit())
        mutableState.value = current.copy(mastered = updated)
        return true
    }

    private fun parseKey(item: JSONObject): MasteryQuestionKey? {
        val track = Track.entries.firstOrNull { it.name == item.optString("track_id") } ?: return null
        val id = item.optString("question_id").takeIf { it.isNotBlank() && it.length <= 160 } ?: return null
        return MasteryQuestionKey(track, id)
    }

    private fun storageKey(owner: String?) = owner ?: "device"
    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences("hyperion_question_mastery", Context.MODE_PRIVATE)
}
