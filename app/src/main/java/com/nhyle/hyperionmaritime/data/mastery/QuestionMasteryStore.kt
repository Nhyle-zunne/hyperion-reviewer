package com.nhyle.hyperionmaritime.data.mastery

import android.content.Context
import com.nhyle.hyperionmaritime.data.model.Track
import kotlinx.coroutines.CancellationException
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

internal class QuestionMasteryStorageException(cause: Exception) : IllegalStateException(cause)

/** Offline-first marks. False records are durable tombstones for cross-device unmarking. */
internal object QuestionMasteryStore {
    private data class Mark(val key: MasteryQuestionKey, val mastered: Boolean, val changedAt: Long)
    private val mutableState = MutableStateFlow(QuestionMasteryState())
    val state = mutableState.asStateFlow()

    private val canonicalIdPatterns = mapOf(
        Track.DECK_OIC_NW to Regex("D-F[1-3]-C[0-9]+(-P[0-9]+)?-[0-9]{3,}"),
        Track.GMDSS_GOC to Regex("G-C[12]-P[0-9]+-[0-9]{3,}"),
        Track.ENGINE_OIC_EW to Regex("EW-C[0-9]+-[0-9]{3,}"),
        Track.DECK_MGT to Regex("DM-C[0-9]+-[0-9]{3,}"),
        Track.ENGINE_MGT to Regex("EM-C[0-9]+-[0-9]{3,}")
    )

    private fun cloudEligible(mark: Mark): Boolean =
        mark.key.questionId.length <= 160 && canonicalIdPatterns[mark.key.track]?.matches(mark.key.questionId) == true &&
            mark.changedAt in 1L..999_999_999_999_999L

    @Synchronized
    fun open(context: Context, owner: String?) {
        if (mutableState.value.ready && mutableState.value.owner == owner) return
        mutableState.value = QuestionMasteryState(owner = owner)
        try {
            publish(owner, read(context, owner))
        } catch (_: Exception) {
            mutableState.value = QuestionMasteryState(owner = owner, storageError = true)
        }
    }

    @Synchronized
    fun edit(context: Context, owner: String?, key: MasteryQuestionKey, mastered: Boolean? = null): Boolean {
        val current = mutableState.value
        if (current.owner != owner || !current.ready) return false
        val entries = read(context, owner)
        val previous = entries[key]
        val next = mastered ?: !(previous?.mastered ?: false)
        if (previous?.mastered == next || (previous == null && !next)) return false
        entries[key] = Mark(key, next, maxOf(System.currentTimeMillis(), (previous?.changedAt ?: 0L) + 1L))
        save(context, owner, entries)
        publish(owner, entries)
        return true
    }

    /** Snapshot is compact and restricted to canonical licensed question-bank IDs. */
    @Synchronized
    fun cloudSnapshot(context: Context, owner: String): String = serialize(read(context, owner).values.filter(::cloudEligible))

    /** Newer timestamp wins; on an equal timestamp an unmark wins. Never replace the local collection. */
    @Synchronized
    fun mergeCloud(context: Context, owner: String, raw: String?): String {
        val entries = accessLocalStorage { read(context, owner) }
        if (raw == null) return serialize(entries.values.filter(::cloudEligible))
        require(raw.length <= 262_144) { "Mastery cloud payload exceeds limit" }
        val decoded = JSONArray(raw)
        require(decoded.length() <= 3000) { "Too many mastery records" }
        var changed = false
        for (index in 0 until decoded.length()) {
            val incoming = parse(decoded.getJSONObject(index)) ?: throw IllegalArgumentException("Invalid cloud mastery mark")
            require(cloudEligible(incoming)) { "Non-canonical question mark in cloud snapshot" }
            val previous = entries[incoming.key]
            if (previous == null || incoming.changedAt > previous.changedAt ||
                (incoming.changedAt == previous.changedAt && previous.mastered && !incoming.mastered)) {
                entries[incoming.key] = incoming
                changed = true
            }
        }
        if (changed) {
            accessLocalStorage { save(context, owner, entries) }
            if (mutableState.value.owner == owner) publish(owner, entries)
        }
        return serialize(entries.values.filter(::cloudEligible))
    }

    private inline fun <T> accessLocalStorage(action: () -> T): T = try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        throw QuestionMasteryStorageException(error)
    }

    private fun read(context: Context, owner: String?): MutableMap<MasteryQuestionKey, Mark> {
        val saved = JSONArray(preferences(context).getString(storageKey(owner), "[]") ?: "[]")
        val entries = mutableMapOf<MasteryQuestionKey, Mark>()
        for (index in 0 until saved.length()) {
            val mark = parse(saved.getJSONObject(index)) ?: continue
            val previous = entries[mark.key]
            if (previous == null || mark.changedAt > previous.changedAt ||
                (mark.changedAt == previous.changedAt && previous.mastered && !mark.mastered)) entries[mark.key] = mark
        }
        return entries
    }

    private fun parse(item: JSONObject): Mark? {
        val track = Track.entries.firstOrNull { it.name == item.optString("track_id") } ?: return null
        val id = item.optString("question_id").takeIf { it.isNotBlank() && it.length <= 160 } ?: return null
        val mastered = item.opt("mastered") as? Boolean ?: return null
        // Legacy local marks without timestamps remain valid, but lose to later cloud updates.
        val changedAt = item.optLong("changed_at_ms", 1L).takeIf { it > 0L } ?: 1L
        return Mark(MasteryQuestionKey(track, id), mastered, changedAt)
    }

    private fun serialize(marks: Collection<Mark>): String {
        val array = JSONArray()
        for (mark in marks.sortedWith(compareBy({ it.key.track.name }, { it.key.questionId }))) {
            array.put(JSONObject().put("track_id", mark.key.track.name)
                .put("question_id", mark.key.questionId)
                .put("mastered", mark.mastered).put("changed_at_ms", mark.changedAt))
        }
        val serialized = array.toString()
        require(array.length() <= 3000 && serialized.length <= 262_144) {
            "Mastery cloud capacity reached; the offline marks remain on this device."
        }
        return serialized
    }

    private fun save(context: Context, owner: String?, entries: Map<MasteryQuestionKey, Mark>) {
        val saved = JSONArray()
        for (mark in entries.values.sortedWith(compareBy({ it.key.track.name }, { it.key.questionId }))) {
            saved.put(JSONObject().put("track_id", mark.key.track.name)
                .put("question_id", mark.key.questionId)
                .put("mastered", mark.mastered).put("changed_at_ms", mark.changedAt))
        }
        check(preferences(context).edit().putString(storageKey(owner), saved.toString()).commit())
    }

    private fun publish(owner: String?, entries: Map<MasteryQuestionKey, Mark>) {
        mutableState.value = QuestionMasteryState(owner, ready = true,
            mastered = entries.values.filter { it.mastered }.mapTo(mutableSetOf()) { it.key })
    }

    private fun storageKey(owner: String?) = owner ?: "device"
    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences("hyperion_question_mastery", Context.MODE_PRIVATE)
}
