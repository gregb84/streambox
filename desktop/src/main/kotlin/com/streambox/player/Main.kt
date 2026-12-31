package com.streambox.player

import android.content.Context
import androidx.activity.compose.BackStack
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.platform.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import kotlinx.coroutines.delay
import okio.Path.Companion.toOkioPath
import java.awt.Toolkit
import java.io.File
import java.io.RandomAccessFile
import javax.swing.JOptionPane
import kotlin.system.exitProcess

fun main() {
    dataFolder.mkdirs()
    // Two copies would overwrite each other's favourites. Held until the program ends.
    val lock = RandomAccessFile(File(dataFolder, "running"), "rw").channel.tryLock()
    if (lock == null) { JOptionPane.showMessageDialog(null, "StreamBox is already open.", "StreamBox", JOptionPane.INFORMATION_MESSAGE); exitProcess(0) }

    if (!WINDOWS && !MAC && !linuxHasVlc()) exitProcess(1)

    val app = StreamBoxApp()
    Thread.setDefaultUncaughtExceptionHandler { _, e -> try { app.store.crashFile.writeText(describe(e)) } catch (_: Throwable) { } }
    prepare(app)
    Thread { try { Vlc.factory } catch (_: Throwable) { } }.apply { isDaemon = true }.start() // Takes a moment the first time.

    application(exitProcessOnExit = false) {
        val model = remember { AppModel(app).apply { if (System.getenv("STREAMBOX_OPEN") == "last") openLast() } } // For testing without clicks.
        // Always the whole screen, with no frame or title bar.
        val screen = remember { Toolkit.getDefaultToolkit().screenSize }
        // A Mac has a full screen of its own, which brings back the menu bar and the window's buttons at the top edge.
        val state = rememberWindowState(if (MAC) WindowPlacement.Fullscreen else WindowPlacement.Floating, position = WindowPosition(0.dp, 0.dp), size = DpSize(screen.width.dp, screen.height.dp))
        if (MAC) LaunchedEffect(Unit) { macQuit(::exitApplication) }
        @Suppress("DEPRECATION")
        Window(
            onCloseRequest = ::exitApplication, state, title = "StreamBox", icon = painterResource("icon.png"),
            undecorated = !MAC, resizable = MAC, onPreviewKeyEvent = ::noteKey, onKeyEvent = ::windowKey,
        ) {
            val focused = LocalWindowInfo.current.isWindowFocused
            LaunchedEffect(focused) { if (focused) fillScreen(window) else Desk.letGo() } // Again on return, in case the screen changed size.
            Contents(app, model, onMinimise = { if (MAC) macHide() else state.isMinimized = true }, onClose = ::exitApplication)
        }
    }
    Vlc.exit()
}

/** Pictures come through the app's own connection, and the volume is remembered. */
internal fun prepare(app: StreamBoxApp) {
    SingletonImageLoader.setSafe { context ->
        ImageLoader.Builder(context).components { add(OkHttpNetworkFetcherFactory({ app.http })) }
            .diskCache { DiskCache.Builder().directory(File(app.cacheDir, "pictures").toOkioPath()).maxSizeBytes(200L shl 20).build() }.build()
    }
    val prefs = app.getSharedPreferences("window", Context.MODE_PRIVATE)
    prefs.getString("volume", null)?.toIntOrNull()?.let(Sound::set)
    Sound.save = { prefs.edit().putString("volume", "$it").apply() }
}

private val HIDE = if (MAC) "Hide" else "Minimise"

internal fun noteKey(e: KeyEvent): Boolean { if (e.type != KeyEventType.Unknown) Desk.note(e.key, e.type == KeyEventType.KeyDown); return false }

/** Keys that nothing on the screen wanted. */
internal fun windowKey(e: KeyEvent): Boolean {
    if (e.type != KeyEventType.KeyDown || e.isCtrlPressed || e.isAltPressed || e.isMetaPressed) return false
    val typing = Desk.boxes > 0
    val way = when (e.key) {
        Key.DirectionUp -> FocusDirection.Up
        Key.DirectionDown -> FocusDirection.Down
        Key.DirectionLeft -> FocusDirection.Left
        Key.DirectionRight -> FocusDirection.Right
        else -> null
    }
    if (way != null) { Desk.move(way); return true }
    when {
        e.key == Key.Escape -> if (e.repeats == 0) BackStack.back()
        typing -> return false
        e.key == Key.Backspace -> if (e.repeats == 0) BackStack.back()
        e.key == Key.M -> Sound.mute()
        e.key == Key.Plus || e.key == Key.Equals || e.key == Key.NumPadAdd -> Sound.change(5)
        e.key == Key.Minus || e.key == Key.NumPadSubtract -> Sound.change(-5)
        else -> return false
    }
    return true
}

/** Everything in the window. The larger the window, the larger things are drawn, as a TV would. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun Contents(app: StreamBoxApp, model: AppModel, onMinimise: () -> Unit = {}, onClose: () -> Unit = {}) = BoxWithConstraints(
    Modifier.fillMaxSize().background(Backdrop).onPointerEvent(PointerEventType.Press) { if (it.button == PointerButton.Back) BackStack.back() }
        .onPointerEvent(PointerEventType.Move, PointerEventPass.Initial) { val y = it.changes.first().position.y; if (y < 4) Desk.atTop = true else if (y > 90) Desk.atTop = false },
) {
    var closing by remember { mutableStateOf(false) }
    val own = LocalDensity.current
    val zoom = minOf(maxHeight.value / 680f, maxWidth.value / 1100f).coerceIn(1f, 2.4f)
    CompositionLocalProvider(
        LocalDensity provides Density(own.density * zoom, own.fontScale), LocalContext provides app,
        LocalConfiguration provides Configuration((maxWidth.value / zoom).toInt(), (maxHeight.value / zoom).toInt()),
    ) {
        ArrowKeys()
        Column(Modifier.fillMaxSize().onFocusChanged { Desk.focused = it.hasFocus }) {
            // Android has a Back button of its own.
            if (model.stack.size > 1 && model.stack.last() !is Screen.Play) Box(Modifier.fillMaxWidth().padding(start = 12.dp, top = 8.dp)) {
                TextButton("‹  Back", { model.back() }, Modifier.focusProperties { canFocus = false }, plain = true)
            }
            Box(Modifier.weight(1f)) { StreamBox(model, onExit = { closing = true }) }
        }
        Volume(Modifier.align(Alignment.TopEnd))
        // There is no title bar to close it with. These show while the mouse is at the top of the screen.
        if (Desk.atTop) Row(Modifier.align(Alignment.TopEnd).padding(6.dp), Arrangement.spacedBy(6.dp)) {
            MouseButton(HIDE) { Desk.atTop = false; onMinimise() }
            MouseButton("Close", onClose)
        }
        if (closing) PcDialog(
            { closing = false }, { TextButton("Close", onClose, Modifier.startFocus()) }, title = { Text("Close StreamBox?", color = Ink) },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton("Cancel", { closing = false })
                    TextButton(HIDE, { closing = false; onMinimise() })
                }
            },
        )
    }
}

@Composable
private fun Volume(modifier: Modifier) {
    var on by remember { mutableStateOf(false) }
    LaunchedEffect(Sound.shown) { if (Sound.shown > 0) { on = true; delay(1500); on = false } }
    if (on) Text(
        if (Sound.muted) "Muted" else "Volume ${Sound.volume}%", modifier.padding(24.dp).background(Color(0xE606254F), RoundedCornerShape(8.dp)).padding(horizontal = 18.dp, vertical = 8.dp),
        color = Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold,
    )
}
