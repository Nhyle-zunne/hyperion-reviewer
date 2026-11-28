package com.nhyle.hyperionmaritime.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.nhyle.hyperionmaritime.data.mastery.masteryKey
import com.nhyle.hyperionmaritime.data.model.Question
import com.nhyle.hyperionmaritime.data.model.QuizMode
import com.nhyle.hyperionmaritime.viewmodel.ReviewerViewModel

@Composable
internal fun PracticeQuestionActions(
    viewModel: ReviewerViewModel,
    question: Question,
    isBookmarked: Boolean
) {
    val mode by viewModel.activeQuizMode.collectAsState()
    val imported by viewModel.isMTestMDrillActive.collectAsState()
    if (mode != QuizMode.PRACTICE || imported) {
        QuestionBookmarkButton(isBookmarked, { viewModel.toggleBookmark(question.id) })
        return
    }
    val state by viewModel.questionMastery.collectAsState()
    val mastered = question.masteryKey(free = viewModel.isFreeMasteryPractice) in state.mastered
    Row(verticalAlignment = Alignment.CenterVertically) {
        StudyAction(
            label = "BOOKMARK",
            icon = if (isBookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
            description = if (isBookmarked) "Saved" else "Not saved",
            selected = isBookmarked,
            testTag = "question_bookmark_button",
            onClick = { viewModel.toggleBookmark(question.id) }
        )
        StudyAction(
            label = "MASTERED",
            icon = if (mastered) Icons.Default.CheckCircle else Icons.Default.Check,
            description = if (mastered) "Marked as mastered" else "Not marked as mastered",
            selected = mastered,
            enabled = state.ready,
            testTag = "question_mastery_button",
            onClick = { viewModel.toggleQuestionMastery(question, state.owner) }
        )
    }
}

@Composable
private fun StudyAction(
    label: String,
    icon: ImageVector,
    description: String,
    selected: Boolean,
    testTag: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.widthIn(min = 64.dp).heightIn(min = 48.dp).testTag(testTag)
            .semantics { stateDescription = description }
    ) {
        val tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(icon, contentDescription = null, tint = tint)
            Text(label, style = MaterialTheme.typography.labelSmall, color = tint, maxLines = 1)
        }
    }
}
