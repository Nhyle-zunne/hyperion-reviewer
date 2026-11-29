package com.nhyle.hyperionmaritime.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nhyle.hyperionmaritime.data.model.Question
import com.nhyle.hyperionmaritime.ui.theme.LocalSpaghettiColors

/** Displays the bank's exact explanation text and any existing protected diagrams. */
@Composable
fun QuestionExplanationContent(question: Question, freeReviewer: Boolean = false) {
    val explanation = question.explanation.trim()
    if (explanation.isEmpty() && question.imageAttachments.none { it.placement == "explanation" }) return

    val colors = LocalSpaghettiColors.current
    Column {
        if (explanation.isNotEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RectangleShape,
                color = colors.surface2,
                border = BorderStroke(1.dp, colors.border)
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = "EXPLANATION",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.muted,
                        fontSize = 10.sp,
                        letterSpacing = 0.5.sp
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = explanation,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.foreground,
                        lineHeight = 21.sp
                    )
                }
            }
        }
        QuestionImageGallery(question = question, placement = "explanation", freeReviewer = freeReviewer)
    }
}
