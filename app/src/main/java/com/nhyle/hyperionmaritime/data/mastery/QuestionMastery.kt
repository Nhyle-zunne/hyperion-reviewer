package com.nhyle.hyperionmaritime.data.mastery

import com.nhyle.hyperionmaritime.data.local.ActiveSessionSnapshot
import com.nhyle.hyperionmaritime.data.model.Question
import com.nhyle.hyperionmaritime.data.model.Track

data class MasteryQuestionKey(val track: Track, val questionId: String)

internal enum class FreePracticeOrigin { NONE, CRP, OPERATIONAL_REVIEW, LEGACY_UNVERIFIED }

/** Legacy snapshots have no Free Reviewer flags. Infer only from verified packaged questions. */
internal fun resumedFreePracticeOrigin(
    snapshot: ActiveSessionSnapshot,
    track: Track,
    matchesSource: (isCrpMode: Boolean, isOperationalReview: Boolean) -> Boolean
): FreePracticeOrigin {
    if (snapshot.mode != "PRACTICE" || snapshot.questions.isEmpty()) return FreePracticeOrigin.NONE
    val legacy = !snapshot.hasFreeSourceMetadata
    if ((snapshot.isCrpMode || legacy) && matchesSource(true, false)) return FreePracticeOrigin.CRP
    if (track == Track.GMDSS_GOC && (snapshot.isOperationalReview || legacy) && matchesSource(false, true)) {
        return FreePracticeOrigin.OPERATIONAL_REVIEW
    }
    // A previously flagged Free Reviewer session may contain licensed CRP
    // questions, or an older sample pool. If full verification fails, do not
    // grant Free Reviewer access, but keep its mastery marks device-only.
    return if (legacy || snapshot.masteryLocalOnly || snapshot.isCrpMode || snapshot.isOperationalReview) {
        FreePracticeOrigin.LEGACY_UNVERIFIED
    } else FreePracticeOrigin.NONE
}

private val deckBankId = Regex("[DO]-(F[1-3]-C[0-9]+)-([\\p{Nd}]{3,})")
private val gmdssBankId = Regex("(C[12]-P[0-9]+)-([\\p{Nd}]+)")
private val numberedBankId = Regex("((?:EW|DM|EM)-C[0-9]+)-([\\p{Nd}]{4,})")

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

internal fun Question.masteryKey(free: Boolean = false): MasteryQuestionKey {
    if (free) return MasteryQuestionKey(track, "local:free:$id")
    // Older Deck repositories reuse the published ID format for these built-in examples.
    val fallbackDeckExample = track == Track.DECK_OIC_NW && when (competenceId) {
        "C5" -> id.startsWith("O-F1-C5-") && topic == "Emergency Ship Handling & SAR"
        "C7" -> id.startsWith("O-F1-C7-") && explanation == "IMO SMCP and INTERCO Visual Signalling standard specification."
        "C9" -> id.startsWith("O-F1-C9-") && explanation == "Under steady headway, hydrodynamic effects dictate ship manoeuvrability and pivot point location."
        else -> false
    }
    val canonical = if (fallbackDeckExample) null else canonicalMasteryQuestionId(track, id)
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
