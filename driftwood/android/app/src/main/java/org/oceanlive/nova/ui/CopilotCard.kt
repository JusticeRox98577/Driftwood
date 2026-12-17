package org.oceanlive.nova.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.oceanlive.nova.copilot.CopilotSession

/**
 * The copilot's last question and answer as a card (Home, or under the voice panel): "Thinking…" with what it is
 * checking, then the answer, or why it couldn't answer. Draws nothing while idle; an answer hides itself after
 * [SHOW_MS]; a tap closes it, or cancels a question still being worked on. [compact] (in the voice panel, whose
 * title already says what is happening): progress only, no question line. Reads [CopilotSession.ui] only.
 */
@Composable
fun CopilotCard(modifier: Modifier = Modifier, compact: Boolean = false, onTap: () -> Unit = { CopilotSession.dismiss() }) {
    val ui by CopilotSession.ui.collectAsState()
    val motion = LocalMotion.current
    LaunchedEffect(ui.at, ui.phase) {
        if (ui.phase == CopilotSession.Phase.ANSWER || ui.phase == CopilotSession.Phase.ERROR) {
            delay(SHOW_MS); CopilotSession.dismiss()
        }
    }
    val shown = ui.phase != CopilotSession.Phase.IDLE && (!compact || ui.phase == CopilotSession.Phase.THINKING)
    AnimatedVisibility(shown, modifier, enter = fadeIn(), exit = fadeOut()) {
        if (compact) {
            // The panel's title says what the copilot is doing: only the progress here.
            Row(Modifier.fillMaxWidth().press(onClick = onTap), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (motion) LinearProgressIndicator(color = NovaColors.Cyan, trackColor = NovaColors.Panel, strokeCap = StrokeCap.Round,
                    modifier = Modifier.weight(1f))
                else { PingDot(); Label("Copilot") }
            }
            return@AnimatedVisibility
        }
        GlassCard(Modifier.fillMaxWidth().press(onClick = onTap), padding = 16.dp) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (ui.phase == CopilotSession.Phase.THINKING) PingDot() else Dot(
                        if (ui.phase == CopilotSession.Phase.ERROR) NovaColors.Warn else NovaColors.Cyan)
                    Label("Copilot")
                }
                if (ui.question.isNotEmpty()) Text("“" + ui.question.replaceFirstChar { it.uppercase() } + "”",
                    color = NovaColors.Muted, fontSize = NovaType.Secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                when (ui.phase) {
                    CopilotSession.Phase.THINKING -> {
                        Text(ui.activity ?: "Thinking…", color = NovaColors.Ink, fontSize = NovaType.Lead)
                        // Motion off (LocalMotion): the PingDot in the header is the only sign of activity.
                        if (motion) LinearProgressIndicator(color = NovaColors.Cyan, trackColor = NovaColors.Panel, strokeCap = StrokeCap.Round,
                            modifier = Modifier.fillMaxWidth().padding(top = 2.dp))
                    }
                    CopilotSession.Phase.ANSWER -> Text(ui.answer.orEmpty(), color = NovaColors.Ink, fontSize = 18.sp, lineHeight = 24.sp,
                        maxLines = 8, overflow = TextOverflow.Ellipsis)
                    CopilotSession.Phase.ERROR -> Text(ui.error.orEmpty(), color = NovaColors.Warn, fontSize = NovaType.Body)
                    CopilotSession.Phase.IDLE -> {}
                }
            }
        }
    }
}

private const val SHOW_MS = 45_000L
