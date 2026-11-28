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

internal data class MasteryChange(
    val key: MasteryQuestionKey,
    val version: MasteryVersion,
    val dirty: Boolean = false
) {
    fun toJson() = JSONObject()
        .put("track_id", key.track.name)
        .put("question_id", key.questionId)
        .put("mastered", version.mastered)
        .put("changed_at_ms", version.changedAtMillis)
}

internal object QuestionMasteryStore {
    private val mutableState = MutableStateFlow(QuestionMasteryState())
    val state = mutableState.asStateFlow()
    private var records = mutableMapOf<MasteryQuestionKey, MasteryChange>()

    @Synchronized
    fun open(context: Context, owner: String?) {
        if (mutableState.value.ready && mutableState.value.owner == owner) return
        records = mutableMapOf()
        mutableState.value = QuestionMasteryState(owner = owner)
        try {
            val saved = JSONArray(preferences(context).getString(storageKey(owner), "[]") ?: "[]")
            for (index in 0 until saved.length()) {
                val item = saved.getJSONObject(index)
                parse(item, item.optBoolean("dirty"))?.let { records[it.key] = it }
            }
            publish(owner)
        } catch (_: Exception) {
            mutableState.value = QuestionMasteryState(owner = owner, storageError = true)
        }
    }

    @Synchronized
    fun edit(context: Context, owner: String?, key: MasteryQuestionKey, mastered: Boolean? = null): Boolean {
        if (mutableState.value.owner != owner || !mutableState.value.ready) return false
        val previous = records[key]?.version ?: MasteryVersion(false, 0)
        val next = mastered ?: !previous.mastered
        if (previous.mastered == next) return false
        val change = MasteryChange(key, previous.toggledAt(System.currentTimeMillis()), owner != null && key.isShared)
        val updated = records.toMutableMap().apply { put(key, change) }
        save(context, owner, updated)
        return true
    }

    @Synchronized
    fun pending(owner: String): List<MasteryChange> =
        if (mutableState.value.owner == owner && mutableState.value.ready) records.values.filter { it.dirty }
        else emptyList()

    @Synchronized
    fun reconcile(context: Context, owner: String, remote: List<MasteryChange>, acknowledged: List<MasteryChange>) {
        if (mutableState.value.owner != owner || !mutableState.value.ready) return
        val updated = records.toMutableMap()
        for (sent in acknowledged) {
            if (updated[sent.key] == sent) updated[sent.key] = sent.copy(dirty = false)
        }
        for (change in remote) {
            val local = updated[change.key]
            if (local == null || change.version.isNewerThan(local.version) || change.version == local.version) {
                updated[change.key] = change
            }
        }
        if (updated != records) save(context, owner, updated)
    }

    fun parse(item: JSONObject, dirty: Boolean = false): MasteryChange? {
        val track = Track.entries.firstOrNull { it.name == item.optString("track_id") } ?: return null
        val id = item.optString("question_id").takeIf { it.isNotBlank() && it.length <= 160 } ?: return null
        val changed = item.optLong("changed_at_ms").takeIf { it > 0 } ?: return null
        val mastered = item.opt("mastered") as? Boolean ?: return null
        return MasteryChange(MasteryQuestionKey(track, id), MasteryVersion(mastered, changed), dirty)
    }

    private fun save(context: Context, owner: String?, updated: MutableMap<MasteryQuestionKey, MasteryChange>) {
        val json = JSONArray()
        for (change in updated.values) json.put(change.toJson().put("dirty", change.dirty))
        check(preferences(context).edit().putString(storageKey(owner), json.toString()).commit())
        records = updated
        publish(owner)
    }

    private fun publish(owner: String?) {
        mutableState.value = QuestionMasteryState(
            owner, true, records.values.filter { it.version.mastered }.map { it.key }.toSet()
        )
    }

    private fun storageKey(owner: String?) = owner ?: "device"
    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences("hyperion_question_mastery", Context.MODE_PRIVATE)
}
