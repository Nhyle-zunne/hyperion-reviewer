package com.nhyle.hyperionmaritime.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nhyle.hyperionmaritime.ui.components.MaritimeTopBar
import com.nhyle.hyperionmaritime.ui.components.MianRuleCard
import com.nhyle.hyperionmaritime.ui.theme.LocalSpaghettiColors
import com.nhyle.hyperionmaritime.viewmodel.ReviewerViewModel

private val bankQuestion = Regex(".*-(C[0-9]+)(?:-P([0-9]+))?-([0-9]+)")

@Composable
fun MasteredQuestionsScreen(viewModel: ReviewerViewModel, onOpenDrawer: () -> Unit) {
    val mastery by viewModel.questionMastery.collectAsState()
    val colors = LocalSpaghettiColors.current
    val items = remember(mastery.mastered) {
        mastery.mastered.sortedWith(compareBy({ it.track.ordinal }, { it.questionId }))
    }
    BackHandler { viewModel.navigateBack() }
    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        MaritimeTopBar(title = "Mastered Questions", subtitle = "${items.size} marked", onMenuClick = onOpenDrawer)
        if (!mastery.ready || items.isEmpty()) {
            Text(
                when {
                    mastery.storageError -> "Could not read mastered questions on this device."
                    mastery.ready -> "Mark a question as mastered during practice to see it here."
                    else -> "Loading mastered questions…"
                },
                modifier = Modifier.padding(16.dp)
            )
        } else {
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(items, key = { "${it.track.name}:${it.questionId}" }) { entry ->
                    val id = entry.questionId.removePrefix("local:")
                    val label = bankQuestion.matchEntire(id)?.destructured?.let { (competence, part, number) ->
                        val partLabel = if (part.isNotEmpty()) " · Part $part" else ""
                        "$competence$partLabel · Question ${number.trimStart('0')}"
                    } ?: id
                    MianRuleCard(ruleColor = colors.border, containerColor = colors.surface) {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            Text(entry.track.shortName, style = MaterialTheme.typography.labelLarge)
                            Text(label, style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = { viewModel.removeQuestionMastery(mastery.owner, entry) }) {
                                Text("Remove mastery")
                            }
                        }
                    }
                }
            }
        }
    }
}
