package com.streambox.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** A programme to be told about just before it starts. Times are in seconds. */
data class Reminder(val channel: Item, val title: String, val start: Long, val stop: Long)

/** How long before the start, in seconds. */
internal const val REMIND_BEFORE = 60L

/** Asks whether to switch over when a programme is about to start, whatever else is on. */
@Composable
internal fun ReminderPopup(model: AppModel, session: Session) {
    val now by produceState(System.currentTimeMillis() / 1000) { while (true) { delay(5000); value = System.currentTimeMillis() / 1000 } }
    val due = session.reminders.firstOrNull { now >= it.start - REMIND_BEFORE && now < it.stop && session.api(it.channel) != null } ?: return
    key(due) {
        LaunchedEffect(Unit) { delay(180_000); session.forget(due) } // Nobody is there.
        AlertDialog(
            onDismissRequest = { session.forget(due) }, containerColor = Panel, shape = RoundedCornerShape(12.dp),
            title = { Text(due.title, color = Ink) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${if (now < due.start) "Starts" else "Started"} at ${clock(due.start)} on ${due.channel.name}", color = Ink)
                }
            },
            confirmButton = { TextButton("Watch", { session.forget(due); model.watch(due.channel) }, androidx.compose.ui.Modifier.freshPress().startFocus()) },
            dismissButton = { TextButton("Dismiss", { session.forget(due) }) },
        )
    }
}
