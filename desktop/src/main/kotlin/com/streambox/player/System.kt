package com.streambox.player

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalFocusManager
import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.platform.win32.Win32Exception
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import java.awt.Point
import java.awt.Toolkit
import java.awt.image.BufferedImage
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

// The PC counterpart of the Android file with the same name.

const val IS_PC = true
const val UPDATE_NOTE = ""
internal const val HOLD_OK = "Right-click"

/** The keyboard's menu key, beside the right-hand Ctrl. */
internal val MenuKey = Key(java.awt.event.KeyEvent.VK_CONTEXT_MENU)

/** The window, as far as the screens need to know about it. */
object Desk {
    var atTop by mutableStateOf(false) // The mouse is at the top of the screen.
    var boxes by mutableIntStateOf(0) // Text boxes being typed in, where M and the like are just letters.
    private val held = HashMap<Key, Int>()

    /** Windows sends a held key again and again without saying so. Called for every key before anything else sees it. */
    fun note(key: Key, down: Boolean) { if (down) held[key] = (held[key] ?: -1) + 1 else held.remove(key) }
    fun repeats(key: Key) = held[key] ?: 0
    fun letGo() = held.clear()

    /** The window's focus, then that of any menu open over it. */
    internal val layers = ArrayList<FocusManager>()

    /** Android moves between buttons with the arrow keys by itself; Compose on a PC only does so with Tab. */
    fun move(way: FocusDirection) {
        val now = layers.lastOrNull() ?: return
        if (!now.moveFocus(way) && !focused) now.moveFocus(FocusDirection.Next) // Nothing to move from yet.
    }
    internal var focused = false
}

/** Put inside the window and each menu, so arrow keys go to the one on top. */
@Composable
internal fun ArrowKeys() {
    val focus = LocalFocusManager.current
    DisposableEffect(focus) { Desk.layers += focus; onDispose { Desk.layers -= focus } }
}

internal val KeyEvent.repeats get() = Desk.repeats(key)

@Composable internal fun hasPointer() = true

@OptIn(ExperimentalComposeUiApi::class)
internal fun Modifier.rightClick(action: () -> Unit) = onPointerEvent(PointerEventType.Press) { if (it.button == PointerButton.Secondary) action() }

internal fun Modifier.typing() = composed {
    var on by remember { mutableStateOf(false) }
    DisposableEffect(on) {
        val counted = on
        if (counted) Desk.boxes++
        onDispose { if (counted) Desk.boxes-- }
    }
    onFocusChanged { on = it.hasFocus }
}

private val noPointer by lazy { PointerIcon(Toolkit.getDefaultToolkit().createCustomCursor(BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB), Point(0, 0), "none")) }

/** Over a full-size picture: the wheel changes the volume, and a still pointer hides. */
@OptIn(ExperimentalComposeUiApi::class)
internal fun Modifier.screenMouse(onMove: () -> Unit) = composed {
    var moves by remember { mutableIntStateOf(0) }
    var still by remember { mutableStateOf(false) }
    val at = remember { arrayOf(Offset.Unspecified) }
    LaunchedEffect(moves) { still = false; delay(3000); still = true }
    onPointerEvent(PointerEventType.Move) {
        val now = it.changes.first().position // The same place again only means that something was redrawn.
        if (now != at[0]) { if (at[0] != Offset.Unspecified) { moves++; onMove() }; at[0] = now }
    }.onPointerEvent(PointerEventType.Scroll) { Sound.change(if (it.changes.first().scrollDelta.y < 0) 5 else -5) }
        .then(if (still) Modifier.pointerHoverIcon(noPointer, true) else Modifier)
}

/** Buttons shown over a picture for things a remote has keys for. */
@Composable
internal fun WindowButtons(onBack: () -> Unit) = MouseButton("Back", onBack)

/** Leaves the keyboard with the picture when clicked. */
@Composable
internal fun MouseButton(label: String, onClick: () -> Unit) = Box { TextButton(label, onClick, Modifier.focusProperties { canFocus = false }) }

/** Holds what outlives any one screen. Logins and favourites are in the Windows user's own folder, not beside the program. */
class StreamBoxApp(folder: File = dataFolder) : Context(folder) {
    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .addInterceptor { it.proceed(if (it.request().header("User-Agent") != null) it.request() else it.request().newBuilder().header("User-Agent", USER_AGENT).build()) }
            .build()
    }
    val store by lazy { Store(this) }
}

internal val USER_AGENT = "StreamBox/${BuildConfig.VERSION_NAME}"
private val dataName = if (BuildConfig.OWN_SERVERS) "StreamBox No Panel" else "StreamBox"
internal val dataFolder = System.getenv("STREAMBOX_DATA")?.let(::File) ?: when {
    WINDOWS -> File(System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home"), dataName)
    MAC -> macData(dataName)
    else -> linuxData(dataName)
}

/** The key profiles are encrypted with. Windows locks it to this user, so the file is no use on another PC. */
internal fun profileKey(): SecretKey {
    val file = File(dataFolder, "profiles.key")
    if (!WINDOWS) return SecretKeySpec(if (MAC) macKey.bytes else linuxKey(file), "AES")
    try {
        if (file.exists()) return SecretKeySpec(Crypt32Util.cryptUnprotectData(file.readBytes()), "AES")
    } catch (_: Win32Exception) { } // From another user or PC. The logins can't be read, so start again.
    val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
    dataFolder.mkdirs()
    file.writeBytes(Crypt32Util.cryptProtectData(key))
    return SecretKeySpec(key, "AES")
}

internal fun askToOpenAtStart(@Suppress("UNUSED_PARAMETER") context: Context) = ""
/** On a PC reminders only show while StreamBox is open. */
internal fun scheduleReminders(@Suppress("UNUSED_PARAMETER") context: Context, @Suppress("UNUSED_PARAMETER") store: Store) = Unit
internal fun askToNotify(@Suppress("UNUSED_PARAMETER") context: Context) = Unit
internal fun ffmpegVersion(): String? = null

/** The panel only offers Android builds. On a PC the folder is replaced by hand. */
object Updater {
    var progress: Float? = null
    var error: String? = null
    fun install(@Suppress("UNUSED_PARAMETER") context: Context, http: OkHttpClient, url: String) { throw IOException("Replace the StreamBox folder to update.") }
}
