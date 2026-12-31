package androidx.activity.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState

/** Esc goes to whichever handler was switched on last, as Android's Back button does. */
object BackStack {
    private val handlers = ArrayList<() -> Unit>()
    fun back() { handlers.lastOrNull()?.invoke() }
    internal fun add(handler: () -> Unit) { handlers += handler }
    internal fun remove(handler: () -> Unit) { handlers -= handler }
}

@Composable
fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) {
    val now by rememberUpdatedState(onBack)
    DisposableEffect(enabled) {
        val handler = { now() }
        if (enabled) BackStack.add(handler)
        onDispose { BackStack.remove(handler) }
    }
}
