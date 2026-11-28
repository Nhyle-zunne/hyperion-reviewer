package com.nhyle.hyperionmaritime.data.mastery

import com.nhyle.hyperionmaritime.data.model.Question
import com.nhyle.hyperionmaritime.data.model.Track

data class MasteryQuestionKey(val track: Track, val questionId: String) {
    internal val isShared: Boolean get() = !questionId.startsWith("local:")
}

internal data class MasteryVersion(val mastered: Boolean, val changedAtMillis: Long) {
    fun isNewerThan(other: MasteryVersion): Boolean =
        changedAtMillis > other.changedAtMillis ||
            (changedAtMillis == other.changedAtMillis && !mastered && other.mastered)

    fun toggledAt(now: Long): MasteryVersion =
        MasteryVersion(!mastered, maxOf(now, changedAtMillis + 1))
}

private val deckBankId = Regex("[DO]-(F[1-3]-C[0-9]+)-([0-9]{3,})")
private val gmdssBankId = Regex("(C[12]-P[0-9]+)-([0-9]+)")
private val numberedBankId = Regex("((?:EW|DM|EM)-C[0-9]+)-([0-9]{4,})")

internal fun canonicalMasteryQuestionId(track: Track, nativeId: String): String? {
    val match = when (track) {
        Track.DECK_OIC_NW -> deckBankId.matchEntire(nativeId)
        Track.GMDSS_GOC -> gmdssBankId.matchEntire(nativeId)
        Track.ENGINE_OIC_EW -> numberedBankId.matchEntire(nativeId)?.takeIf { nativeId.startsWith("EW-") }
        Track.DECK_MGT -> numberedBankId.matchEntire(nativeId)?.takeIf { nativeId.startsWith("DM-") }
        Track.ENGINE_MGT -> numberedBankId.matchEntire(nativeId)?.takeIf { nativeId.startsWith("EM-") }
    } ?: return null
    val (prefix, suffix) = match.destructured
    val number = suffix.toIntOrNull()?.takeIf { it > 0 } ?: return null
    val canonicalPrefix = when (track) {
        Track.DECK_OIC_NW -> "D-$prefix"
        Track.GMDSS_GOC -> "G-$prefix"
        else -> prefix
    }
    return "$canonicalPrefix-${number.toString().padStart(3, '0')}"
}

internal fun Question.masteryKey(): MasteryQuestionKey {
    // These built-in emergency examples share IDs with the published C5 bank.
    val canonical = canonicalMasteryQuestionId(track, id)
        ?.takeUnless { id.startsWith("O-F1-C5-") && topic == "Emergency Ship Handling & SAR" }
    return MasteryQuestionKey(track, canonical ?: "local:$id")
}

internal fun <T> practiceQuestionRange(questions: List<T>, startItem: Int, endItem: Int?): List<T> {
    if (endItem == null || endItem < startItem || questions.isEmpty()) return questions
    val fromIndex = (startItem - 1).coerceIn(0, questions.lastIndex)
    return questions.subList(fromIndex, endItem.coerceIn(fromIndex + 1, questions.size))
}

internal fun Question.matchesFreePracticeQuestion(source: Question): Boolean =
    options.sorted() == source.options.sorted() &&
        options.getOrNull(correctAnswerIndex) == source.options.getOrNull(source.correctAnswerIndex) &&
        copy(options = source.options, correctAnswerIndex = source.correctAnswerIndex) == source
