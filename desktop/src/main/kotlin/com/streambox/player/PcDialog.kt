package com.streambox.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

/** AlertDialog for every screen on a PC, closed by Esc through the same path as everything else. The build swaps it in. */
@Composable
fun PcDialog(
    onDismissRequest: () -> Unit, confirmButton: @Composable () -> Unit, modifier: Modifier = Modifier, dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null, text: (@Composable () -> Unit)? = null, shape: Shape = RoundedCornerShape(12.dp), containerColor: Color = Panel,
) {
    BackHandler(onBack = onDismissRequest)
    AlertDialog(onDismissRequest, { ArrowKeys(); confirmButton() }, modifier, dismissButton, title = title, text = text, shape = shape, containerColor = containerColor, properties = DialogProperties(dismissOnBackPress = false))
}
