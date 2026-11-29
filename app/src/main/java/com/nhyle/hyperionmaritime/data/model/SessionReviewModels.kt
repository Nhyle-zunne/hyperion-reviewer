package com.nhyle.hyperionmaritime.data.model

data class SessionReviewItem(
    val question: Question,
    val selectedIndex: Int?,
    val isCorrect: Boolean,
    val isAnswered: Boolean = selectedIndex != null
) {
    val isMissed: Boolean get() = isAnswered && !isCorrect
}

fun buildSessionReviewItem(
    question: Question,
    state: UserQuestionState?,
    sessionId: String,
    preserveQuestionOrder: Boolean,
    trustLegacySavedGrade: Boolean
): SessionReviewItem {
    val savedOrder = state?.reviewOptionOrder
    val isValidSavedOrder = savedOrder != null && savedOrder.size == question.options.size &&
        savedOrder.sorted() == question.options.indices.toList()
    val savedQuestion = if (isValidSavedOrder && !preserveQuestionOrder) {
        val order = savedOrder!!
        question.copy(
            options = order.map { question.options[it] },
            correctAnswerIndex = order.indexOf(question.correctAnswerIndex),
            reviewOptionOrder = order
        )
    } else null
    val candidates = when {
        savedQuestion != null -> listOf(savedQuestion)
        preserveQuestionOrder || trustLegacySavedGrade || state?.reviewIsCorrect != null -> listOf(question)
        else -> listOf(shuffleOptionsStable(question, sessionId), question)
    }
    val aligned = if (savedQuestion != null) candidates.first() else candidates.firstOrNull { candidate ->
        state != null && state.isSubmitted && state.selectedIndex != null &&
            ((state.selectedIndex == candidate.correctAnswerIndex) == state.isCorrect)
    } ?: candidates.first()
    val selectedIndex = state?.selectedIndex?.takeIf { it in aligned.options.indices }
    val isCorrect = state?.reviewIsCorrect ?: if (trustLegacySavedGrade && state?.isSubmitted == true && selectedIndex != null) {
        state.isCorrect
    } else {
        selectedIndex != null && selectedIndex == aligned.correctAnswerIndex
    }
    // Older practice drills saved positions in a random order that cannot be rebuilt.
    val displayedIndex = if ((trustLegacySavedGrade || state?.reviewIsCorrect != null) &&
        savedQuestion == null && !preserveQuestionOrder) {
        null
    } else {
        selectedIndex
    }
    return SessionReviewItem(aligned, displayedIndex, isCorrect, selectedIndex != null)
}

data class SessionReviewData(
    val title: String,
    val scoreText: String,
    val items: List<SessionReviewItem>
)

/** Captures the exact presented choices and final verdict so future app versions can review offline. */
fun completedReviewStates(
    questions: List<Question>,
    answers: Map<String, UserQuestionState>
): Map<String, UserQuestionState> = questions.associate { question ->
    val previous = answers[question.id] ?: UserQuestionState(questionId = question.id)
    val correct = previous.selectedIndex != null && previous.selectedIndex == question.correctAnswerIndex
    question.id to previous.copy(
        isSubmitted = true,
        isCorrect = correct,
        reviewOptionOrder = (question.reviewOptionOrder ?: question.options.indices.toList()).takeIf { it.isNotEmpty() },
        reviewIsCorrect = correct
    )
}
