package com.nhyle.hyperionmaritime.data.local

import android.content.Context
import android.util.AtomicFile
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStreamWriter
import java.math.BigDecimal

data class DeletedSession(
    val sessionId: String,
    val trackName: String,
    val label: String,
    val date: String,
    val progress: String,
    val examRecordJson: String,
    val drillSessionJson: String,
    val snapshotJson: String?,
    val deletedTimestamp: Long = System.currentTimeMillis()
)

val DeletedSession.remainingDays: Int
    get() {
        val now = System.currentTimeMillis()
        val elapsedMs = (now - deletedTimestamp).coerceAtLeast(0)
        val thirtyDaysMs = 30L * 24 * 60 * 60 * 1000
        val remainingMs = (thirtyDaysMs - elapsedMs).coerceAtLeast(0)
        return (remainingMs / (24 * 60 * 60 * 1000)).toInt()
    }

val DeletedSession.expirationLabel: String
    get() {
        val days = remainingDays
        return when {
            days <= 0 -> "EXPIRES TODAY"
            days == 1 -> "EXPIRES IN 1 DAY"
            else -> "EXPIRES IN $days DAYS"
        }
    }

object DeletedSessionManager {
    private fun getStorageFile(context: Context?): File? {
        if (context == null) return null
        return try {
            File(context.filesDir, "deleted_sessions.json")
        } catch (_: Exception) {
            null
        }
    }

    /** The trash screen needs only labels, not potentially megabytes of saved answer snapshots. */
    @Synchronized
    fun loadDeletedSessions(context: Context?): List<DeletedSession> {
        val file = getStorageFile(context) ?: return emptyList()
        return try {
            val result = mutableListOf<DeletedSession>()
            val expiredIds = mutableSetOf<String>()
            AtomicFile(file).openRead().use { input ->
                JsonReader(input.reader(Charsets.UTF_8)).use { reader ->
                    reader.beginArray()
                    while (reader.hasNext()) {
                        val entry = readEntry(reader, withPayload = false)
                        if (System.currentTimeMillis() - entry.deletedTimestamp <= RETENTION_MS) {
                            result.add(entry)
                        } else {
                            expiredIds.add(entry.sessionId)
                        }
                    }
                    reader.endArray()
                }
            }
            // Preserve the existing 30-day trash expiry, using an atomic streaming rewrite.
            // A malformed legacy archive can contain duplicate IDs; never prune a live entry.
            expiredIds.removeAll(result.map { it.sessionId }.toSet())
            if (expiredIds.isNotEmpty()) rewrite(context, alsoRemove = expiredIds)
            result
        } catch (_: FileNotFoundException) {
            emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Hydrate exactly one entry at restore time; the metadata list deliberately omits its payloads. */
    @Synchronized
    fun loadDeletedSession(context: Context?, sessionId: String): DeletedSession? {
        val file = getStorageFile(context) ?: return null
        return try {
            val atomic = AtomicFile(file)
            val ids = readRawIds(atomic)
            atomic.openRead().use { input ->
                JsonReader(input.reader(Charsets.UTF_8)).use { reader ->
                    reader.beginArray()
                    for (id in ids) {
                        if (id == sessionId) {
                            val entry = readEntry(reader, withPayload = true)
                            if (System.currentTimeMillis() - entry.deletedTimestamp <= RETENTION_MS) return entry
                            // An older malformed file may also contain a newer entry with this ID.
                            continue
                        }
                        reader.skipValue()
                    }
                    reader.endArray()
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private const val RETENTION_MS = 30L * 24 * 60 * 60 * 1000

    private fun JsonReader.readStringOrEmpty(): String = when (peek()) {
        JsonToken.NULL -> { nextNull(); "" }
        else -> nextString()
    }

    private fun readEntry(reader: JsonReader, withPayload: Boolean): DeletedSession {
        var id = ""
        var track = ""
        var label = ""
        var date = ""
        var progress = ""
        var exam = ""
        var drill = ""
        var snapshot: String? = null
        var timestamp = System.currentTimeMillis()
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "sessionId" -> id = reader.readStringOrEmpty()
                "trackName" -> track = reader.readStringOrEmpty()
                "label" -> label = reader.readStringOrEmpty()
                "date" -> date = reader.readStringOrEmpty()
                "progress" -> progress = reader.readStringOrEmpty()
                "examRecordJson" -> if (withPayload) exam = reader.readStringOrEmpty() else reader.skipValue()
                "drillSessionJson" -> if (withPayload) drill = reader.readStringOrEmpty() else reader.skipValue()
                "snapshotJson" -> if (!withPayload || reader.peek() == JsonToken.NULL) {
                    reader.skipValue()
                } else {
                    snapshot = reader.nextString()
                }
                "deletedTimestamp" -> timestamp = reader.nextLong()
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        return DeletedSession(id, track, label, date, progress, exam, drill, snapshot, timestamp)
    }

    private fun writeEntry(writer: JsonWriter, ds: DeletedSession) {
        writer.beginObject()
        writer.name("sessionId").value(ds.sessionId)
        writer.name("trackName").value(ds.trackName)
        writer.name("label").value(ds.label)
        writer.name("date").value(ds.date)
        writer.name("progress").value(ds.progress)
        writer.name("examRecordJson").value(ds.examRecordJson)
        writer.name("drillSessionJson").value(ds.drillSessionJson)
        writer.name("snapshotJson").value(ds.snapshotJson)
        writer.name("deletedTimestamp").value(ds.deletedTimestamp)
        writer.endObject()
    }

    /** Accepts fully hydrated entries only; never pass metadata from [loadDeletedSessions]. */
    @Synchronized
    internal fun saveDeletedSessions(context: Context?, sessions: List<DeletedSession>) {
        if (sessions.any { it.examRecordJson.isBlank() && it.drillSessionJson.isBlank() && it.snapshotJson.isNullOrBlank() }) return
        try {
            val file = getStorageFile(context) ?: return
            val atomic = AtomicFile(file)
            val output = atomic.startWrite()
            try {
                val writer = JsonWriter(OutputStreamWriter(output, Charsets.UTF_8))
                writer.beginArray()
                sessions.forEach { writeEntry(writer, it) }
                writer.endArray()
                writer.flush()
                atomic.finishWrite(output)
            } catch (e: Exception) {
                atomic.failWrite(output)
                throw e
            }
        } catch (_: Exception) { }
    }

    /** Copy JSON values without allocating the old trash array or any saved snapshot. */
    private fun copyValue(reader: JsonReader, writer: JsonWriter) {
        when (reader.peek()) {
            JsonToken.BEGIN_ARRAY -> {
                reader.beginArray()
                writer.beginArray()
                while (reader.hasNext()) copyValue(reader, writer)
                reader.endArray()
                writer.endArray()
            }
            JsonToken.BEGIN_OBJECT -> {
                reader.beginObject()
                writer.beginObject()
                while (reader.hasNext()) {
                    writer.name(reader.nextName())
                    copyValue(reader, writer)
                }
                reader.endObject()
                writer.endObject()
            }
            JsonToken.STRING -> writer.value(reader.nextString())
            JsonToken.NUMBER -> writer.value(BigDecimal(reader.nextString()))
            JsonToken.BOOLEAN -> writer.value(reader.nextBoolean())
            JsonToken.NULL -> { reader.nextNull(); writer.nullValue() }
            else -> error("Unexpected JSON token")
        }
    }

    /** Read only IDs in the first pass so the second pass can copy every entry untouched. */
    private fun readRawIds(atomic: AtomicFile): List<String> {
        val ids = mutableListOf<String>()
        val input = try { atomic.openRead() } catch (_: FileNotFoundException) { return ids }
        input.use {
            JsonReader(it.reader(Charsets.UTF_8)).use { reader ->
                reader.beginArray()
                while (reader.hasNext()) ids.add(readEntry(reader, withPayload = false).sessionId)
                reader.endArray()
            }
        }
        return ids
    }

    private fun rewrite(
        context: Context?,
        sessionToRemove: String? = null,
        prepend: DeletedSession? = null,
        alsoRemove: Set<String> = emptySet()
    ): Boolean {
        val file = getStorageFile(context) ?: return false
        val atomic = AtomicFile(file)
        // A malformed existing file must not be replaced by an empty list.
        val ids = try { readRawIds(atomic) } catch (_: Exception) { return false }
        val original: InputStream? = try {
            atomic.openRead()
        } catch (_: FileNotFoundException) {
            null
        } catch (_: Exception) {
            return false
        }
        var output: java.io.FileOutputStream? = null
        try {
            output = atomic.startWrite()
            val writer = JsonWriter(OutputStreamWriter(output, Charsets.UTF_8))
            writer.beginArray()
            if (prepend != null) writeEntry(writer, prepend)
            if (original != null) {
                JsonReader(original.reader(Charsets.UTF_8)).use { reader ->
                    reader.beginArray()
                    for (id in ids) {
                        if (id == sessionToRemove || id in alsoRemove) reader.skipValue() else copyValue(reader, writer)
                    }
                    reader.endArray()
                }
            }
            writer.endArray()
            writer.flush()
            atomic.finishWrite(output)
            return true
        } catch (_: Exception) {
            if (output != null) atomic.failWrite(output)
            return false
        } finally {
            try { original?.close() } catch (_: Exception) { }
        }
    }

    @Synchronized
    fun addDeletedSession(context: Context?, session: DeletedSession): Boolean {
        // A stale second delete must never replace the only complete backup with empty metadata.
        if (session.examRecordJson.isBlank() && session.drillSessionJson.isBlank() && session.snapshotJson.isNullOrBlank()) {
            return false
        }
        // Another delete can race between the individual Room and snapshot deletions.
        // Preserve the FIRST complete archive and refuse any later same-ID replacement.
        val file = getStorageFile(context) ?: return false
        val ids = try { readRawIds(AtomicFile(file)) } catch (_: Exception) { return false }
        if (session.sessionId in ids) return false
        return rewrite(context, session.sessionId, prepend = session)
    }

    @Synchronized
    fun removeDeletedSession(context: Context?, sessionId: String): Boolean =
        rewrite(context, sessionId)

    fun permanentlyDeleteSession(context: Context?, sessionId: String) {
        if (!removeDeletedSession(context, sessionId)) return
        if (context != null) {
            try {
                ActiveSessionSnapshotManager.deleteSnapshot(context, sessionId)
            } catch (_: Exception) {}
        }
    }

    fun serializeExamRecord(record: ExamRecordEntity): String {
        return JSONObject().apply {
            put("id", record.id)
            put("timestamp", record.timestamp)
            put("track", record.track)
            put("mode", record.mode)
            put("rawScore", record.rawScore)
            put("maxScore", record.maxScore)
            put("percentage", record.percentage)
            put("isPassed", record.isPassed)
            put("totalQuestions", record.totalQuestions)
            put("correctCount", record.correctCount)
            put("detailsSummary", record.detailsSummary)
            put("questionIds", record.questionIds)
            put("answersJson", record.answersJson)
            put("competenceBreakdownJson", record.competenceBreakdownJson)
            put("drillTitle", record.drillTitle ?: JSONObject.NULL)
            put("competence", record.competence ?: JSONObject.NULL)
            put("part", record.part ?: JSONObject.NULL)
        }.toString()
    }

    fun deserializeExamRecord(jsonStr: String): ExamRecordEntity? {
        if (jsonStr.isBlank()) return null
        try {
            val obj = JSONObject(jsonStr)
            return ExamRecordEntity(
                id = obj.getString("id"),
                timestamp = obj.getLong("timestamp"),
                track = obj.getString("track"),
                mode = obj.getString("mode"),
                rawScore = obj.getInt("rawScore"),
                maxScore = obj.getInt("maxScore"),
                percentage = obj.getDouble("percentage"),
                isPassed = obj.getBoolean("isPassed"),
                totalQuestions = obj.getInt("totalQuestions"),
                correctCount = obj.getInt("correctCount"),
                detailsSummary = obj.getString("detailsSummary"),
                questionIds = obj.optString("questionIds", ""),
                answersJson = obj.optString("answersJson", ""),
                competenceBreakdownJson = obj.optString("competenceBreakdownJson", ""),
                drillTitle = if (obj.has("drillTitle") && !obj.isNull("drillTitle")) obj.getString("drillTitle") else null,
                competence = if (obj.has("competence") && !obj.isNull("competence")) obj.getString("competence") else null,
                part = if (obj.has("part") && !obj.isNull("part")) obj.getString("part") else null
            )
        } catch (_: Exception) {
            return null
        }
    }

    fun serializeDrillSession(session: DrillSessionEntity): String {
        return JSONObject().apply {
            put("id", session.id)
            put("track", session.track)
            put("competence", session.competence ?: JSONObject.NULL)
            put("part", session.part ?: JSONObject.NULL)
            put("isCompleted", session.isCompleted)
            put("lastUpdated", session.lastUpdated)
            put("correctCount", session.correctCount)
            put("answeredCount", session.answeredCount)
            put("totalItems", session.totalItems)
            put("currentQuestionIndex", session.currentQuestionIndex)
            put("questionIds", session.questionIds)
            put("answersJson", session.answersJson)
            put("isShuffled", session.isShuffled)
            put("deliveryMode", session.deliveryMode)
            put("mode", session.mode)
        }.toString()
    }

    fun deserializeDrillSession(jsonStr: String): DrillSessionEntity? {
        if (jsonStr.isBlank()) return null
        try {
            val obj = JSONObject(jsonStr)
            return DrillSessionEntity(
                id = obj.getString("id"),
                track = obj.getString("track"),
                competence = if (obj.has("competence") && !obj.isNull("competence")) obj.getString("competence") else null,
                part = if (obj.has("part") && !obj.isNull("part")) obj.getString("part") else null,
                isCompleted = obj.optBoolean("isCompleted", false),
                lastUpdated = obj.optLong("lastUpdated", System.currentTimeMillis()),
                correctCount = obj.optInt("correctCount", 0),
                answeredCount = obj.optInt("answeredCount", 0),
                totalItems = obj.optInt("totalItems", 0),
                currentQuestionIndex = obj.optInt("currentQuestionIndex", 0),
                questionIds = obj.optString("questionIds", ""),
                answersJson = obj.optString("answersJson", ""),
                isShuffled = obj.optBoolean("isShuffled", false),
                deliveryMode = obj.optString("deliveryMode", "STANDARD"),
                mode = obj.optString("mode", "PRACTICE")
            )
        } catch (_: Exception) {
            return null
        }
    }
}
