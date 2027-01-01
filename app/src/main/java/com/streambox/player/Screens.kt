package com.streambox.player

import androidx.compose.foundation.Image
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.saveable.rememberSaveableStateHolder

val Ground = Color(0xFF05204A)
val Panel = Color(0xFF0D3768)
val Raised = Color(0xFF1D5491)
val Ink = Color(0xFFF1F5FA)
val Muted = Color(0xFFABC2DC)
val Accent = Color(0xFFF4E32B)
val OnAccent = Color(0xFF1C1900)
val Alert = Color(0xFFFFB0A8)
val Backdrop = Brush.linearGradient(listOf(Color(0xFF0C4C93), Color(0xFF07306A), Ground))

/** Whatever the remote is on is light with dark text, so it can be found from across a room. */
val Focus = Color(0xFFDCE8F5)
val OnFocus = Color(0xFF05204A)

internal val wide @Composable get() = LocalConfiguration.current.screenWidthDp >= 600

fun clock(seconds: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(seconds * 1000))
private fun day(seconds: Long): String = SimpleDateFormat("EEEE d MMMM", Locale.getDefault()).format(Date(seconds * 1000))

/** The app's one clickable surface. Turns light when a remote focuses it. A [plain] one has no background at rest. */
@Composable
fun Press(
    onClick: () -> Unit, modifier: Modifier = Modifier, selected: Boolean = false, enabled: Boolean = true, plain: Boolean = false,
    content: @Composable () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val here = remember { FocusRequester() }
    Surface(
        // On a PC, the arrow keys carry on from whatever was clicked.
        onClick = { if (IS_PC) here.requestFocus(); onClick() }, modifier = modifier.focusRequester(here), enabled = enabled, shape = RoundedCornerShape(4.dp), interactionSource = source,
        color = if (focused) Focus else if (selected) Raised else if (plain) Color.Transparent else Panel,
        contentColor = if (focused) OnFocus else if (enabled) Ink else Muted,
        content = content,
    )
}

/** Secondary text that stays readable when the [Press] around it is focused. */
internal val soft @Composable get() = LocalContentColor.current.copy(alpha = 0.68f)

@Composable
fun TextButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, selected: Boolean = false, enabled: Boolean = true, plain: Boolean = false) {
    val small = LocalCompact.current
    Press(onClick, modifier.heightIn(min = if (small != null) (small.row + 4).dp else if (plain) 42.dp else 46.dp), selected, enabled, plain) {
        Box(Modifier.padding(horizontal = if (small != null) 12.dp else 14.dp, vertical = if (small != null) 5.dp else 10.dp), Alignment.CenterStart) {
            Text(
                label, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = (small?.text ?: 15).sp, lineHeight = if (small != null) (small.text + 4).sp else TextUnit.Unspecified,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            )
        }
    }
}

/** Set inside menus shown over a channel, where buttons are as small as the rows. */
private val LocalCompact = compositionLocalOf<RowSize?> { null }

@Composable
internal fun CompactMenu(rows: RowSize, content: @Composable () -> Unit) =
    if (wide) CompositionLocalProvider(LocalCompact provides rows, LocalMinimumInteractiveComponentSize provides 0.dp, content = content) else content()

internal val LocalRows = compositionLocalOf { RowSize.MEDIUM }

/** A line in a category list, exactly as tall as a channel in the guide. On phones it is a larger touch button. */
@Composable
private fun ListRow(text: String, onClick: () -> Unit, modifier: Modifier, selected: Boolean, heading: Boolean) {
    val rows = LocalRows.current
    val list = wide
    // Material would otherwise pad every button to 48 dp.
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides if (list) 0.dp else 48.dp) {
        Press(onClick, modifier.height(if (list) rows.row.dp else 46.dp), selected, plain = list || heading) {
            Box(Modifier.padding(horizontal = 14.dp), Alignment.CenterStart) {
                Text(
                    text, color = if (heading && LocalContentColor.current != OnFocus) Accent else LocalContentColor.current,
                    fontSize = if (list) rows.text.sp else 15.sp, lineHeight = if (list) (rows.text + 4).sp else 19.sp,
                    fontWeight = if (heading || selected) FontWeight.Bold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun CategoryRow(name: String, onClick: () -> Unit, modifier: Modifier = Modifier, selected: Boolean) = ListRow(name, onClick, modifier, selected, false)

/** A server's name in a group list. Selecting it folds its groups away or brings them back. */
@Composable
internal fun ServerHeading(line: GroupLine.Server, modifier: Modifier = Modifier, onClick: () -> Unit) = ListRow(line.text, onClick, modifier, false, true)
internal val GroupLine.Server.text get() = if (open) "▾  $label" else "▸  $label  ($count)"

/** A channel logo, or a TV symbol when there is none. */
@Composable
internal fun Logo(url: String, modifier: Modifier) {
    val blank = painterResource(R.drawable.ic_channel)
    AsyncImage(url.ifEmpty { null }, null, modifier, error = blank, fallback = blank, contentScale = ContentScale.Fit)
}

/** Artwork that shows the title until, or instead of, the picture. */
@Composable
internal fun Poster(url: String, title: String, modifier: Modifier, text: Int = 13) =
    Box(modifier.aspectRatio(2f / 3f).clip(RoundedCornerShape(6.dp)).background(Raised), Alignment.Center) {
        Text(title, Modifier.padding(if (text < 13) 4.dp else 8.dp), color = Muted, fontSize = text.sp, lineHeight = (text + 3).sp, textAlign = TextAlign.Center, maxLines = 5, overflow = TextOverflow.Ellipsis)
        AsyncImage(url.ifEmpty { null }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }

@Composable
private fun BrandLogo(size: Dp) = Brand.logo.let { own ->
    if (own != null) Image(own, null, Modifier.size(size).clip(RoundedCornerShape(size / 6)))
    else Icon(painterResource(R.drawable.ic_logo), null, Modifier.size(size), tint = Color.Unspecified)
}

@Composable
private fun Brand(size: Int = 26) = Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
    BrandLogo((size * 1.4f).dp)
    Text(Brand.name, color = Ink, fontSize = size.sp, fontWeight = FontWeight.Bold)
}

@Composable
internal fun Note(text: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Column(modifier.fillMaxWidth().padding(24.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
        Text(text, color = Muted)
        action?.invoke()
    }
}

/** Runs [block], showing a spinner, then the content or an error with a retry button. */
@Composable
internal fun <T> Loaded(key: Any?, block: suspend () -> T, content: @Composable (T) -> Unit) {
    var attempt by remember(key) { mutableIntStateOf(0) }
    var result by remember(key) { mutableStateOf<Result<T>?>(null) }
    LaunchedEffect(key, attempt) {
        result = null
        result = try { Result.success(block()) } catch (e: IOException) { Result.failure(e) }
    }
    val r = result
    when {
        r == null -> Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) { CircularProgressIndicator() }
        r.isFailure -> Note("Couldn't load this. Check your connection and try again.") { TextButton("Try again", { attempt++ }) }
        else -> content(r.getOrThrow())
    }
}

/** Takes focus once when shown, so a remote always has somewhere to start. */
@Composable
internal fun Modifier.startFocus(active: Boolean = true): Modifier {
    if (!active) return this
    val requester = remember { FocusRequester() }
    LaunchedEffect(Unit) { try { requester.requestFocus() } catch (_: IllegalStateException) { } }
    return focusRequester(requester)
}

// ---------------------------------------------------------------- Sign in and profiles

@Composable
internal fun Field(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, secret: Boolean = false, digits: Boolean = false, onDone: (() -> Unit)? = null) {
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value, onChange,
        // A text box keeps the arrow keys for its cursor, which would trap a remote in it.
        modifier.fillMaxWidth().typing().onPreviewKeyEvent { e ->
            val way = when {
                e.key == Key.DirectionDown -> FocusDirection.Down
                e.key == Key.DirectionUp -> FocusDirection.Up
                e.key == Key.DirectionLeft && value.isEmpty() -> FocusDirection.Left
                else -> return@onPreviewKeyEvent false
            }
            if (e.type == KeyEventType.KeyDown) focus.moveFocus(way)
            true
        },
        label = { Text(label) }, singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = if (digits) KeyboardType.NumberPassword else if (secret) KeyboardType.Password else KeyboardType.Text,
            imeAction = if (onDone == null) ImeAction.Next else ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Down) }, onDone = { onDone?.invoke() }),
    )
}

/** A pasted playlist link is split into its address and login. */
@Composable
internal fun ServerField(value: String, onChange: (String) -> Unit, onLogin: (String, String) -> Unit, modifier: Modifier = Modifier) = Field("Server address", value, { text ->
    val link = if (text.length > value.length + 1) ServerLink.read(text)?.takeIf { it.username.isNotEmpty() && it.password.isNotEmpty() } else null
    onChange(link?.url ?: text)
    if (link != null) onLogin(link.username, link.password)
}, modifier)

@Composable
fun SignInScreen(model: AppModel) {
    var user by rememberSaveable { mutableStateOf("") }
    var pass by rememberSaveable { mutableStateOf("") }
    var address by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    val ready = user.isNotBlank() && pass.isNotBlank() && (address.isNotBlank() || !ownServers) && !model.busy
    val submit = { if (ready) model.signIn(user, pass, name, address) }
    Box(Modifier.fillMaxSize(), Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 460.dp).verticalScroll(rememberScrollState()).padding(24.dp), Arrangement.spacedBy(12.dp)) {
            Brand()
            Text(if (ownServers) "Enter the server address, username and password from your provider, or paste your whole playlist link into the first box." else "Sign in with the username and password from your provider.", Modifier.padding(bottom = 4.dp), color = Muted)
            if (model.message.isNotEmpty()) Text(model.message, color = Accent)
            if (ownServers) ServerField(address, { address = it }, { u, p -> user = u; pass = p }, Modifier.startFocus())
            Field("Username", user, { user = it }, Modifier.startFocus(!ownServers))
            Field("Password", pass, { pass = it }, secret = true)
            Field("Profile name (optional)", name, { name = it }, onDone = { submit() })
            model.error?.let { Text(it, color = Alert) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton("Sign in", { submit() }, selected = true, enabled = ready)
                if (model.busy) CircularProgressIndicator(Modifier.size(28.dp))
            }
        }
    }
}

@Composable
fun ProfilesScreen(model: AppModel) {
    var asking by remember { mutableStateOf<Pair<Profile, Boolean>?>(null) } // true = delete
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 32.dp),
        Arrangement.spacedBy(20.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        Brand(20)
        Text("Who's watching?", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Ink)
        if (model.message.isNotEmpty()) Text(model.message, Modifier.padding(horizontal = 24.dp), color = Accent)
        LazyRow(contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            itemsIndexed(model.profiles, key = { _, p -> p.id }) { i, p ->
                Column(Modifier.width(132.dp), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
                    ProfileTile(p.name, if (p.pin.isEmpty()) "" else "PIN", p.name.take(1).uppercase(), !model.busy, Modifier.startFocus(i == 0)) {
                        if (p.pin.isEmpty()) model.openProfile(p) else asking = p to false
                    }
                    TextButton("Remove", { asking = p to true }, enabled = !model.busy, plain = true)
                }
            }
            item { ProfileTile("Add profile", "", "+", !model.busy, Modifier.width(132.dp)) { model.open(Screen.SignIn) } }
        }
        Box(Modifier.heightIn(min = 40.dp), Alignment.Center) {
            if (model.busy) CircularProgressIndicator()
            model.error?.let { Text(it, Modifier.padding(horizontal = 24.dp), color = Alert) }
        }
    }
    asking?.let { (p, delete) ->
        var pin by remember { mutableStateOf("") }
        var wrong by remember { mutableStateOf(false) }
        val confirm = {
            if (pin != p.pin) { wrong = true; pin = "" } else {
                asking = null
                if (delete) model.deleteProfile(p) else model.openProfile(p)
            }
        }
        AlertDialog(
            onDismissRequest = { asking = null }, containerColor = Panel,
            title = { Text(if (delete) "Remove ${p.name}?" else p.name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (delete) Text("This also deletes its favourites and watch progress on this device.")
                    if (p.pin.isNotEmpty()) Field("PIN", pin, { v -> pin = v.filter(Char::isDigit).take(4) }, Modifier.startFocus(), secret = true, digits = true, onDone = confirm)
                    if (wrong) Text("That PIN isn't right.", color = Alert)
                }
            },
            confirmButton = { TextButton(if (delete) "Remove" else "Open", confirm) },
            dismissButton = { TextButton("Cancel", { asking = null }) },
        )
    }
}

@Composable
private fun ProfileTile(name: String, note: String, symbol: String, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) =
    Press(onClick, modifier.fillMaxWidth(), enabled = enabled) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 16.dp), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
            Box(Modifier.size(68.dp).background(if (symbol == "+") Raised else Accent, CircleShape), Alignment.Center) {
                Text(symbol, color = if (symbol == "+") Ink else OnAccent, fontSize = 30.sp, fontWeight = FontWeight.Bold)
            }
            Text(name, Modifier.padding(top = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
            Text(note, color = soft, fontSize = 12.sp, lineHeight = 14.sp)
        }
    }

// ---------------------------------------------------------------- Home

@Composable
fun HomeScreen(model: AppModel, session: Session) {
    val tv = rememberLivePlayer(model, session)
    val full = session.live.full && session.section == Section.LIVE
    val body: @Composable () -> Unit = {
        when (session.section) {
            Section.LIVE -> LiveScreen(model, session, tv)
            Section.MOVIES -> Browse(model, session, Kind.MOVIE)
            Section.SERIES -> Browse(model, session, Kind.SERIES)
            Section.FAVOURITES ->
                if (session.favourites.isEmpty()) Note("Select the star next to a channel, movie or series to keep it here.")
                else ItemList(model, session, session.favourites.sortedBy { it.kind })
            Section.DISCOVER -> Discover(model, session)
            Section.SEARCH -> Search(model, session)
            Section.SETTINGS -> SettingsScreen(model, session)
        }
    }
    var menuOpen by remember { mutableStateOf(false) }
    val menuWidth by animateDpAsState(if (menuOpen) 156.dp else 48.dp, label = "menu")
    // The page slides aside for the menu instead of being squeezed.
    CompositionLocalProvider(LocalRows provides model.settings.rowSize) { if (wide) Box(Modifier.fillMaxSize()) {
        Box(if (full) Modifier.fillMaxSize() else Modifier.fillMaxSize().offset { IntOffset((menuWidth - 48.dp).roundToPx(), 0) }.padding(start = 60.dp, end = 16.dp, top = 16.dp)) { body() }
        if (!full) Rail(model, session, menuOpen, menuWidth) { menuOpen = it }
    } else Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).padding(horizontal = if (full) 0.dp else 12.dp)) { body() }
        if (!full) Row(Modifier.fillMaxWidth().background(Panel).padding(4.dp)) {
            session.sections.forEach { s -> Tab(s.label, s.icon, s == session.section, Modifier.weight(1f)) { session.section = s } }
        }
    } }
}

@Composable
private fun Tab(label: String, icon: Int, selected: Boolean, modifier: Modifier, onClick: () -> Unit) = Press(onClick, modifier, plain = true) {
    val color = if (selected) Accent else soft
    Column(Modifier.padding(vertical = 8.dp), Arrangement.spacedBy(3.dp), Alignment.CenterHorizontally) {
        Icon(painterResource(icon), null, Modifier.size(22.dp), tint = color)
        Text(label, color = color, fontSize = 10.sp, lineHeight = 12.sp, maxLines = 1, softWrap = false)
    }
}

/** Icon menu that widens to show its labels while a remote is on it. Follows the row size setting. */
@Composable
private fun Rail(model: AppModel, session: Session, open: Boolean, width: Dp, onOpen: (Boolean) -> Unit) {
    val rows = LocalRows.current
    @Composable fun entry(label: String, icon: Int, selected: Boolean, modifier: Modifier, onClick: () -> Unit) =
        Press(onClick, modifier.fillMaxWidth(), selected && open, plain = true) {
            Row(Modifier.height((rows.row + 6).dp).padding(horizontal = 9.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Icon(painterResource(icon), label, Modifier.size(18.dp), tint = if (selected && !open) Accent else LocalContentColor.current)
                if (open) Text(label, fontSize = (rows.text + 1).sp, lineHeight = (rows.text + 5).sp, maxLines = 1, softWrap = false, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
            }
        }
    // Not when coming back to something further in, which takes focus itself.
    val takeFocus = remember { session.lastKey == null && session.settingsFocus == null }
    // Material would otherwise pad every entry to 48 dp.
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) { Column(
        Modifier.width(width).fillMaxHeight().background(Color(0x1FFFFFFF)).onFocusChanged { onOpen(it.hasFocus) }.verticalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 16.dp),
        Arrangement.spacedBy(2.dp),
    ) {
        Row(Modifier.height(36.dp).padding(start = 5.dp, bottom = 10.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            BrandLogo(26.dp)
            if (open) Text(session.profile.name, color = Ink, fontSize = (rows.text + 1).sp, lineHeight = (rows.text + 5).sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        }
        session.sections.forEach { s ->
            // Live TV takes focus itself, straight into the guide.
            entry(s.label, s.icon, s == session.section, Modifier.startFocus(s == session.section && s != Section.LIVE && takeFocus)) { session.section = s }
        }
        entry("Profiles", R.drawable.ic_person, false, Modifier, model::switchProfile)
    } }
}

private const val CONTINUE = "continue"

@Composable
private fun Browse(model: AppModel, session: Session, kind: Kind) {
    Loaded(kind, { session.categories(kind) }) { all ->
        val fromServer = session.arrangement(kind).visible(all)
        val watching = session.continuing(kind)
        val categories = if (watching.isEmpty()) fromServer else listOf(Category(CONTINUE, "Continue watching")) + fromServer
        if (categories.isEmpty()) return@Loaded Note(if (all.isEmpty()) "Your provider has nothing in this section." else "Every group here is hidden. You can show them again in Settings.")
        var chosen by rememberSaveable(kind) { mutableStateOf(if (watching.isEmpty()) fromServer.firstOrNull()?.id.orEmpty() else CONTINUE) }
        val current = if (categories.any { it.id == chosen }) chosen else categories.first().id

        val lines = session.lines(categories)
        val line: @Composable (GroupLine, Modifier) -> Unit = { l, m ->
            when (l) {
                is GroupLine.Server -> ServerHeading(l, m) { session.fold(l.id) }
                is GroupLine.Group -> CategoryRow(l.category.name, { chosen = l.category.id }, m, l.category.id == current)
            }
        }
        val list: @Composable () -> Unit = {
            if (current == CONTINUE) ContinueGrid(model, session, watching)
            else Loaded(kind to current, { session.items(kind, current) }) { found ->
                if (found.isEmpty()) Note("This category is empty.")
                else PosterGrid(model, session, found, { Tile(it.key, it.icon, it.name, seen = session.isWatched(it.key)) }) { openItem(model, session, it, found) }
            }
        }
        if (wide) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            LazyColumn(Modifier.width(210.dp).fillMaxHeight(), contentPadding = PaddingValues(bottom = 16.dp)) {
                items(lines, key = { it.key }) { line(it, Modifier.fillMaxWidth()) }
            }
            Box(Modifier.weight(1f)) { list() }
        } else Column {
            LazyRow(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(lines, key = { it.key }) { line(it, Modifier) }
            }
            Box(Modifier.weight(1f)) { list() }
        }
    }
}

private fun openItem(model: AppModel, session: Session, item: Item, around: List<Item>) {
    session.lastKey = item.key
    when {
        item.kind == Kind.LIVE -> {
            val queue = around.filter { it.kind == Kind.LIVE }
            model.open(Screen.Play(queue, queue.indexOf(item).coerceAtLeast(0)))
        }
        item.key.startsWith("EPISODE") -> model.open(Screen.Play(listOf(item), 0))
        else -> model.open(Screen.Info(item))
    }
}

@Composable
private fun ItemList(model: AppModel, session: Session, list: List<Item>) {
    LazyColumn(Modifier.fillMaxSize(), rememberLazyListState(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        itemsIndexed(list, key = { i, it -> "$i/${it.key}" }) { _, item ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Press({ openItem(model, session, item, list) }, Modifier.weight(1f).startFocus(item.key == session.lastKey)) {
                    Row(Modifier.heightIn(min = 60.dp).padding(8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        Logo(item.icon, Modifier.size(52.dp, 44.dp))
                        Column {
                            Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                            val line = when (item.kind) { Kind.LIVE -> nowLine(session, item); Kind.MOVIE -> "Movie"; Kind.SERIES -> "Series" } + if (session.isWatched(item.key)) "  ·  ✓ Watched" else ""
                            val from = session.label(item)
                            if (line.isNotEmpty() || from.isNotEmpty()) Text(listOf(from, line).filter { it.isNotEmpty() }.joinToString("  ·  "), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, color = soft)
                        }
                    }
                }
                if (item.kind == Kind.LIVE) TextButton("Guide", { session.lastKey = item.key; model.open(Screen.Guide(item)) })
                if (!item.key.startsWith("EPISODE")) Star(session, item)
            }
        }
    }
}

@Composable
private fun Star(session: Session, item: Item) {
    val on = session.isFavourite(item)
    TextButton(if (on) "★" else "☆", { session.toggleFavourite(item) }, Modifier.semantics {
        contentDescription = if (on) "Remove from favourites" else "Add to favourites"
    })
}

@Composable
private fun nowLine(session: Session, item: Item): String {
    val list by produceState(emptyList<Programme>(), item.key) {
        delay(250) // Skip rows that are only scrolled past.
        value = session.nowNext(item)
    }
    return list.take(if (wide) 2 else 1).joinToString("   ") { "${clock(it.start)} ${it.title}" }
}

/** Part-watched films, or the episode to watch next in each series. */
@Composable
private fun ContinueGrid(model: AppModel, session: Session, list: List<Progress>) {
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf<Progress?>(null) }
    var opening by remember { mutableStateOf(false) }
    PosterGrid(model, session, list, { p -> Tile(p.key, (p.series ?: p.item).icon, (p.series ?: p.item).name, if (p.series != null) p.item.note ?: p.item.name else null, p.done) }) { asking = it }
    if (opening) Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }

    fun play(p: Progress, restart: Boolean) {
        session.lastKey = p.key
        if (p.series == null) return model.open(Screen.Play(listOf(p.item), 0, restart))
        if (opening) return
        opening = true
        scope.launch {
            // The whole series, so the next episode is known. Just this one if that can't be loaded.
            val all = try { session.api(p.series, "Not connected").details(p.series).seasons.flatMap { it.episodes } } catch (_: IOException) { emptyList() }
            val at = all.indexOfFirst { it.key == p.item.key }
            opening = false
            model.open(if (at < 0) Screen.Play(listOf(p.item), 0, restart, series = p.series) else Screen.Play(all, at, restart, series = p.series))
        }
    }
    asking?.let { p ->
        AlertDialog(
            onDismissRequest = { asking = null }, containerColor = Panel, shape = RoundedCornerShape(12.dp), confirmButton = {},
            title = { Text((p.series ?: p.item).name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (p.series != null) Text(listOfNotNull(p.item.note, p.item.name).joinToString("  ·  "), color = Muted)
                    TextButton(if (p.position > 0) "Resume at ${length(p.position)}" else "Play", { asking = null; play(p, false) }, Modifier.fillMaxWidth().startFocus())
                    if (p.position > 0) TextButton("Start over", { asking = null; play(p, true) }, Modifier.fillMaxWidth())
                    TextButton(if (p.series != null) "All episodes" else "Details", { asking = null; session.lastKey = p.key; model.open(Screen.Info(p.series ?: p.item)) }, Modifier.fillMaxWidth())
                    TextButton("Remove from Continue watching", { asking = null; session.stopContinuing(p) }, Modifier.fillMaxWidth())
                }
            },
        )
    }
}

/** Ticks something off as watched, or takes the tick away. Sits beside an episode. */
@Composable
internal fun WatchedToggle(on: Boolean, height: Dp, onToggle: () -> Unit) = Press(onToggle, Modifier.size(44.dp, height).semantics { contentDescription = if (on) "Mark as unwatched" else "Mark as watched" }) {
    Box(contentAlignment = Alignment.Center) {
        val ink = LocalContentColor.current
        Text("✓", color = if (!on) ink.copy(alpha = 0.3f) else if (ink == OnFocus) ink else Accent, fontSize = 15.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold)
    }
}

/** The same as a button, for a film or, with [what], a season. */
@Composable
internal fun WatchedButton(on: Boolean, what: String = "", onToggle: () -> Unit) =
    TextButton(if (what.isEmpty()) (if (on) "Mark as unwatched" else "Mark as watched") else "Mark $what ${if (on) "unwatched" else "watched"}", onToggle)

/** A poster with an optional second line under it, how much has been watched, and a tick if all of it was. */
internal class Tile(val key: String, val icon: String, val name: String, val note: String? = null, val done: Float = 0f, val seen: Boolean = false)

@Composable
internal fun <T> PosterGrid(model: AppModel, session: Session, list: List<T>, tile: (T) -> Tile, onEnd: () -> Unit = {}, first: FocusRequester? = null, onFocus: (T) -> Unit = {}, onOpen: (T) -> Unit) {
    val size = model.settings.posterSize
    val grid = rememberLazyGridState()
    // Asks for more a couple of rows before the end.
    val nearEnd by remember(list) { derivedStateOf { (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= list.size - 20 } }
    LaunchedEffect(nearEnd, list.size) { if (nearEnd) onEnd() }
    val at = remember { intArrayOf(-1) } // The poster the remote is on.
    /** The remote can only move to a poster that exists, and rows off the screen don't yet. This brings in the next one. */
    fun bringRow(step: Int) {
        val shown = grid.layoutInfo.visibleItemsInfo
        val row = shown.firstOrNull { it.index == at[0] }?.row ?: return
        if (shown.none { it.row == row + step }) grid.dispatchRawDelta(step * shown.maxOf { it.size.height }.toFloat())
    }
    LazyVerticalGrid(
        GridCells.Adaptive(size.width.dp),
        Modifier.fillMaxSize().onPreviewKeyEvent { e ->
            if (e.type == KeyEventType.KeyDown) when (e.key) { Key.DirectionDown -> bringRow(1); Key.DirectionUp -> bringRow(-1) }
            false // The move itself happens as usual.
        },
        grid, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        itemsIndexed(list, key = { i, it -> "$i/${tile(it).key}" }) { i, entry ->
            val item = tile(entry)
            PosterCard(size, item, (if (i == 0 && first != null) Modifier.focusRequester(first) else Modifier).startFocus(item.key == session.lastKey), onFocus = { at[0] = i; onFocus(entry) }) { session.lastKey = item.key; onOpen(entry) }
        }
    }
}

/** One poster with its title. Grows a little under the remote. [button] is for the part that can be selected. */
@Composable
internal fun PosterCard(size: PosterSize, item: Tile, button: Modifier = Modifier, modifier: Modifier = Modifier, middle: Boolean = false, onFocus: () -> Unit = {}, onOpen: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val scale by animateFloatAsState(if (focused) 1.07f else 1f, label = "poster")
    val align = if (middle) TextAlign.Center else TextAlign.Start
    Column(modifier.onFocusChanged { if (it.hasFocus) onFocus() }.zIndex(if (focused) 1f else 0f).scale(scale)) {
        Surface(
            onOpen, button, shape = RoundedCornerShape(8.dp), color = Raised,
            border = if (focused) BorderStroke(3.dp, Focus) else null, interactionSource = source,
        ) {
            Box(contentAlignment = Alignment.BottomCenter) {
                Poster(item.icon, item.name, Modifier.fillMaxWidth().padding(if (focused) 3.dp else 0.dp), size.text)
                if (item.seen) Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(20.dp).background(Accent, CircleShape).semantics { contentDescription = "Watched" }, Alignment.Center) {
                    Text("✓", color = OnFocus, fontSize = 13.sp, lineHeight = 15.sp, fontWeight = FontWeight.Bold)
                }
                if (item.done > 0f) Box(Modifier.fillMaxWidth().padding(6.dp).height(4.dp).background(Color(0xB3000000), CircleShape)) {
                    Box(Modifier.fillMaxWidth(item.done.coerceIn(0.03f, 1f)).fillMaxHeight().background(Accent, CircleShape))
                }
            }
        }
        Text(item.name, Modifier.fillMaxWidth().padding(top = 4.dp), color = if (focused) Ink else Muted, textAlign = align, maxLines = size.lines, minLines = size.lines, overflow = TextOverflow.Ellipsis, fontSize = size.text.sp, lineHeight = (size.text + 3).sp)
        item.note?.let { Text(it, Modifier.fillMaxWidth(), color = Accent, textAlign = align, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = size.text.sp, lineHeight = (size.text + 3).sp) }
    }
}

@Composable
private fun Search(model: AppModel, session: Session) {
    var query by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Field("Search channels, movies and series", query, { query = it }, Modifier.padding(top = 8.dp), onDone = { keyboard?.hide(); focus.moveFocus(FocusDirection.Down) })
        Loaded("search", { session.prepareSearch() }) {
            val words = query.trim()
            val hits by produceState<List<Item>?>(null, words) {
                value = null
                if (words.length < 2) return@produceState
                delay(300)
                value = session.search(words)
            }
            when {
                words.length < 2 -> Note("Type at least 2 letters.")
                hits == null -> Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) { CircularProgressIndicator() }
                hits!!.isEmpty() -> Note("Nothing matches \"$words\".")
                else -> ItemList(model, session, hits!!)
            }
        }
    }
}

// ---------------------------------------------------------------- Guide and details

@Composable
fun GuideScreen(model: AppModel, session: Session, channel: Item) {
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp), Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Logo(channel.icon, if (wide) Modifier.size(40.dp, 30.dp) else Modifier.size(56.dp, 44.dp))
            Text(channel.name, fontSize = if (wide) 18.sp else 24.sp, fontWeight = FontWeight.Bold, color = Ink)
        }
        Loaded(channel.key, { session.api(channel, "Not connected").guide(channel.id, true) }) { list ->
            if (list.isEmpty()) return@Loaded Note("Your provider has no guide for this channel.")
            val now = System.currentTimeMillis() / 1000
            val current = list.indexOfFirst { it.stop > now }.let { if (it < 0) list.lastIndex else it }
            val rows = model.settings.rowSize
            val thin = wide
            val context = LocalContext.current
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides if (thin) 0.dp else 48.dp) { LazyColumn(state = rememberLazyListState(current), verticalArrangement = Arrangement.spacedBy(if (thin) 3.dp else 6.dp)) {
                itemsIndexed(list) { i, p ->
                    val live = now in p.start until p.stop
                    val replay = p.archived && p.stop <= now
                    val later = p.start > now
                    val label = if (live) "On now" else if (replay) "Watch again" else if (!later) "" else if (session.isReminded(channel, p)) "Reminder set" else "Remind me"
                    Column {
                        if (i == 0 || day(list[i - 1].start) != day(p.start)) Text(day(p.start), Modifier.padding(vertical = if (thin) 5.dp else 8.dp), color = Accent, fontSize = if (thin) (rows.text + 1).sp else TextUnit.Unspecified, fontWeight = FontWeight.Bold)
                        // Stays focusable even when it can't be played, so a remote can scroll the guide.
                        Press({
                            if (live) model.open(Screen.Play(listOf(channel), 0))
                            else if (replay) model.open(Screen.Play(listOf(channel), 0, catchUp = p))
                            else if (later) { session.toggleReminder(channel, p); askToNotify(context) }
                        }, Modifier.fillMaxWidth().startFocus(i == current), selected = live) {
                            if (thin) Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), Arrangement.spacedBy(12.dp)) {
                                val size = rows.text.sp
                                val height = (rows.text + 4).sp
                                Text("${clock(p.start)} – ${clock(p.stop)}", Modifier.width(92.dp), fontSize = size, lineHeight = height, color = soft, maxLines = 1)
                                Column(Modifier.weight(1f)) {
                                    Text(p.title, fontSize = size, lineHeight = height, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    // The programme the remote is on shows more of its description.
                                    if (p.description.isNotBlank()) Text(p.description, maxLines = if (LocalContentColor.current == OnFocus) 3 else 1, overflow = TextOverflow.Ellipsis, fontSize = (rows.text - 1).sp, lineHeight = (rows.text + 3).sp, color = soft)
                                }
                                if (label.isNotEmpty()) Text(label, fontSize = (rows.text - 1).sp, lineHeight = height, color = soft, maxLines = 1)
                            } else Column(Modifier.padding(12.dp)) {
                                Text("${clock(p.start)} – ${clock(p.stop)}   $label", fontSize = 13.sp, color = soft)
                                Text(p.title, fontWeight = FontWeight.Medium)
                                if (p.description.isNotBlank()) Text(p.description, maxLines = 3, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, color = soft)
                            }
                        }
                    }
                }
            } }
        }
    }
}

@Composable
fun InfoScreen(model: AppModel, session: Session, item: Item) {
    Loaded(item.key, { session.api(item, "Not connected").details(item) }) { d ->
        val upNext = session.continuing(Kind.SERIES).firstOrNull { it.key == item.key && item.kind == Kind.SERIES }
        val all = d.seasons.flatMap { it.episodes }
        var season by rememberSaveable { mutableIntStateOf(d.seasons.indexOfFirst { s -> s.episodes.any { it.key == upNext?.item?.key } }.coerceAtLeast(0)) }
        val episodes = d.seasons.getOrNull(season)?.episodes.orEmpty()
        LaunchedEffect(d) { if (item.kind == Kind.SERIES && all.isNotEmpty()) session.settle(item, all) } // There may be new episodes.
        // The artwork, faded out, sets the mood behind the details.
        AsyncImage(d.image.ifEmpty { null }, null, Modifier.fillMaxSize(), alpha = 0.22f, contentScale = ContentScale.Crop)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Ground.copy(alpha = 0.35f), Ground))))
        if (wide && item.kind == Kind.SERIES) return@Loaded SeriesPage(model, session, item, d, all, upNext, season) { season = it }
        if (wide) return@Loaded MoviePage(model, session, item, d)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(if (wide) 40.dp else 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Poster(d.image, item.name, Modifier.width(if (wide) 180.dp else 110.dp))
                    Column(Modifier.weight(1f), Arrangement.spacedBy(10.dp)) {
                        Text(item.name, fontSize = 28.sp, lineHeight = 33.sp, fontWeight = FontWeight.Bold, color = Ink)
                        if (d.facts.isNotEmpty()) Text(d.facts, color = Muted)
                        if (item.kind == Kind.MOVIE) {
                            val seen = session.progressOf(item)
                            TextButton(if (seen == null) "Play" else "Resume at ${length(seen.position)}", { model.open(Screen.Play(listOf(item), 0)) }, Modifier.startFocus(), selected = true)
                            if (seen != null) TextButton("Start over", { model.open(Screen.Play(listOf(item), 0, restart = true)) })
                        }
                        val at = all.indexOfFirst { it.key == upNext?.item?.key }
                        if (upNext != null && at >= 0) TextButton(
                            (if (upNext.position > 0) "Resume " else "Play next: ") + (all[at].note ?: all[at].name),
                            { model.open(Screen.Play(all, at, series = item)) }, Modifier.startFocus(), selected = true,
                        )
                        Star(session, item)
                        if (item.kind == Kind.MOVIE) session.isWatched(item.key).let { on -> WatchedButton(on) { session.markWatched(listOf(item), !on) } }
                        else if (episodes.isNotEmpty()) episodes.all { session.isWatched(it.key) }.let { on -> WatchedButton(on, "season") { session.markWatched(episodes, !on, item, all) } }
                    }
                }
            }
            if (d.plot.isNotBlank()) item { Text(d.plot, Modifier.widthIn(max = 720.dp), color = Ink, lineHeight = 23.sp) }
            if (item.kind == Kind.SERIES) {
                if (d.seasons.isEmpty()) item { Note("Your provider has no episodes for this series.") }
                item {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        itemsIndexed(d.seasons) { i, s -> TextButton("Season ${s.number}", { season = i }, Modifier.startFocus(i == season && upNext == null), i == season) }
                    }
                }
                itemsIndexed(episodes, key = { i, e -> "$i/${e.key}" }) { _, e ->
                    val seen = session.progressOf(e)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(if (seen == null) e.name else "${e.name}   (${length(seen.position)} watched)", { model.open(Screen.Play(all, all.indexOf(e), series = item)) }, Modifier.weight(1f))
                        session.isWatched(e.key).let { on -> WatchedToggle(on, 46.dp) { session.markWatched(listOf(e), !on, item, all) } }
                    }
                }
            }
        }
    }
}

/** An episode's own title. Providers often repeat the show's name and episode number in it. */
internal fun episodeTitle(series: String, name: String): String {
    val edges = charArrayOf(' ', '-', '–', ':', '.', '|', '_')
    val own = if (name.startsWith(series, ignoreCase = true)) name.drop(series.length) else name
    return own.replace(Regex("\\bS\\d+\\s*[.x-]?\\s*E\\d+\\b", RegexOption.IGNORE_CASE), " ").trim(*edges)
}

/** Left side of a film's or series' page. [buttons] go between the facts and the star, [mark] beside it, [below] after it. */
@Composable
internal fun AboutPane(session: Session, item: Item, d: Details, buttons: @Composable () -> Unit, star: Boolean = true, mark: @Composable () -> Unit = {}, below: @Composable ColumnScope.() -> Unit = {}) =
    Column(Modifier.width(250.dp).fillMaxHeight().padding(bottom = 20.dp), Arrangement.spacedBy(8.dp)) {
        Poster(d.image, item.name, Modifier.width(120.dp))
        Text(item.name, fontSize = 20.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, color = Ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (d.facts.isNotEmpty()) Text(d.facts, color = Muted, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        buttons()
        if (star) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { Star(session, item); mark() }
        below()
    }

/** TV layout for a film, matching [SeriesPage]. */
@Composable
private fun MoviePage(model: AppModel, session: Session, item: Item, d: Details) =
    Row(Modifier.fillMaxSize().padding(start = 32.dp, end = 40.dp, top = 24.dp), Arrangement.spacedBy(28.dp)) {
        AboutPane(session, item, d, mark = { session.isWatched(item.key).let { on -> WatchedButton(on) { session.markWatched(listOf(item), !on) } } }, buttons = {
            val seen = session.progressOf(item)
            TextButton(if (seen == null) "Play" else "Resume at ${length(seen.position)}", { model.open(Screen.Play(listOf(item), 0)) }, Modifier.startFocus(), selected = true)
            if (seen != null) TextButton("Start over", { model.open(Screen.Play(listOf(item), 0, restart = true)) })
        })
        Column(Modifier.weight(1f).fillMaxHeight().padding(bottom = 20.dp), Arrangement.spacedBy(6.dp)) {
            @Composable fun part(heading: String, text: String, lines: Int, modifier: Modifier = Modifier) {
                Text(heading, color = Accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text(text, modifier.padding(bottom = 12.dp), color = Ink, fontSize = 16.sp, lineHeight = 23.sp, maxLines = lines, overflow = TextOverflow.Ellipsis)
            }
            part("Description", d.plot.ifBlank { "Your provider has no description for this film." }, Int.MAX_VALUE, Modifier.weight(1f, false)) // What the rest leaves.
            d.more.forEach { (heading, text) -> part(heading, text, 2) }
        }
    }

/** TV layout for a series: the show on the left, and as many episodes as fit on the right. */
@Composable
private fun SeriesPage(model: AppModel, session: Session, item: Item, d: Details, all: List<Item>, upNext: Progress?, season: Int, onSeason: (Int) -> Unit) {
    val rows = model.settings.rowSize
    val next = all.indexOfFirst { it.key == upNext?.item?.key }
    val episodes = d.seasons.getOrNull(season)?.episodes.orEmpty()
    Row(Modifier.fillMaxSize().padding(start = 32.dp, end = 24.dp, top = 24.dp), Arrangement.spacedBy(28.dp)) {
        AboutPane(session, item, d, mark = {
            if (episodes.isNotEmpty()) episodes.all { session.isWatched(it.key) }.let { on -> WatchedButton(on, "season") { session.markWatched(episodes, !on, item, all) } }
        }, buttons = {
            if (upNext != null && next >= 0) TextButton(
                (if (upNext.position > 0) "Resume " else "Play next: ") + (all[next].note ?: all[next].name),
                { model.open(Screen.Play(all, next, series = item)) }, Modifier.startFocus(), selected = true,
            )
        }) {
            if (d.plot.isNotBlank()) Text(d.plot, Modifier.weight(1f, false), color = Muted, fontSize = 13.sp, lineHeight = 18.sp, overflow = TextOverflow.Ellipsis)
        }
        Column(Modifier.weight(1f).fillMaxHeight(), Arrangement.spacedBy(10.dp)) {
            if (d.seasons.isEmpty()) Note("Your provider has no episodes for this series.")
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
                LazyRow(state = rememberLazyListState(season), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(d.seasons) { i, s ->
                        Press({ onSeason(i) }, Modifier.height(34.dp).startFocus(i == season && next < 0), i == season) {
                            Box(Modifier.padding(horizontal = 12.dp), Alignment.Center) { Text("Season ${s.number}", fontSize = 13.sp, lineHeight = 17.sp, fontWeight = if (i == season) FontWeight.Bold else FontWeight.Normal) }
                        }
                    }
                }
                val list = remember(season) { LazyListState(maxOf(0, episodes.indexOfFirst { it.key == upNext?.item?.key } - 2)) }
                LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    itemsIndexed(episodes, key = { i, e -> "$i/${e.key}" }) { i, e ->
                        val seen = session.progressOf(e)
                        val number = e.note?.substringAfter(' ') ?: "E${i + 1}"
                        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) { Press({ model.open(Screen.Play(all, all.indexOf(e), series = item)) }, Modifier.weight(1f).height((rows.row + 6).dp), e.key == upNext?.item?.key) {
                            Row(Modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                                Text(number, Modifier.width(36.dp), color = soft, fontSize = rows.text.sp, lineHeight = (rows.text + 4).sp, maxLines = 1)
                                Text(episodeTitle(item.name, e.name).ifEmpty { "Episode ${number.drop(1)}" }, Modifier.weight(1f), fontSize = rows.text.sp, lineHeight = (rows.text + 4).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (seen != null) {
                                    Box(Modifier.width(70.dp).height(4.dp).background(LocalContentColor.current.copy(alpha = 0.25f), CircleShape)) {
                                        Box(Modifier.fillMaxWidth(seen.done.coerceIn(0.03f, 1f)).fillMaxHeight().background(if (LocalContentColor.current == OnFocus) OnFocus else Accent, CircleShape))
                                    }
                                    Text(length(seen.position), color = soft, fontSize = 12.sp, lineHeight = 15.sp, maxLines = 1)
                                }
                            }
                        }
                        session.isWatched(e.key).let { on -> WatchedToggle(on, (rows.row + 6).dp) { session.markWatched(listOf(e), !on, item, all) } } }
                    }
                }
            }
        }
    }
}

internal fun length(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** Asked when an episode ends. */
@Composable
fun NextEpisode(next: Item, onPlay: () -> Unit, onStop: () -> Unit, action: String = "Play next episode") = Column(
    Modifier.fillMaxSize().background(Color(0xD9000000)).padding(horizontal = 40.dp), Arrangement.spacedBy(12.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
) {
    Text("Play the next episode?", color = Ink, fontSize = 26.sp, fontWeight = FontWeight.Bold)
    Text(listOfNotNull(next.note, next.name).joinToString("  ·  "), color = Accent, fontSize = 17.sp, maxLines = 2, textAlign = TextAlign.Center)
    Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(10.dp)) {
        TextButton(action, onPlay, Modifier.startFocus())
        TextButton("Not now", onStop)
    }
}

/** The last 45 seconds, when the credits are usually running. Never more than counts as finished, so moving on doesn't leave the episode part-watched. */
fun nearEnd(position: Long, duration: Long) = duration > 0 && position < duration && duration - position <= 45_000 && position > duration * 95 / 100

/** Offers the next episode in a corner while this one plays on. */
@Composable
fun NextUp(next: Item, onPlay: () -> Unit, onStay: () -> Unit, modifier: Modifier = Modifier) {
    BackHandler(onBack = onStay)
    Column(modifier.padding(end = 40.dp, bottom = 110.dp).widthIn(max = 420.dp).background(Color(0xF00B2347), RoundedCornerShape(12.dp)).padding(16.dp), Arrangement.spacedBy(8.dp)) {
        Text("Up next", color = Accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Text(listOfNotNull(next.note, next.name).joinToString("  ·  "), color = Ink, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton("Play next episode", onPlay, Modifier.startFocus(), selected = true)
            TextButton("Keep watching", onStay, selected = true)
        }
    }
}

/** Whichever screen is open. [onExit] is for going back with nothing left to go back to. */
@Composable
fun StreamBox(model: AppModel, onExit: () -> Unit) {
    MaterialTheme(darkColorScheme(primary = Accent, onPrimary = OnAccent, background = Ground, surface = Panel, onSurface = Ink, onBackground = Ink)) {
        BackHandler { if (!model.back()) onExit() }
        val holder = rememberSaveableStateHolder()
        val screen = model.stack.last()
        val session = model.session
        val subject = when (screen) { is Screen.Info -> screen.item.key; is Screen.About -> screen.title.key; is Screen.Episode -> screen.video.id; is Screen.Guide -> screen.channel.key; is Screen.Groups -> screen.kind.name; is Screen.Play -> screen.video?.id.orEmpty(); else -> "" }
        Box(Modifier.fillMaxSize().background(Backdrop)) {
            // Keeps scroll positions for screens underneath the current one.
            holder.SaveableStateProvider("${session?.profile?.id}/${model.stack.size}/${screen::class.java.name}/$subject") {
                if (screen is Screen.Play && session != null) {
                    PlayerScreen(model, session, screen, onClose = { model.back() })
                } else Box(if (session?.live?.full == true && screen is Screen.Home) Modifier.fillMaxSize() else Modifier.fillMaxSize().safeDrawingPadding()) {
                    when {
                        screen is Screen.SignIn -> SignInScreen(model)
                        screen is Screen.Profiles || session == null -> ProfilesScreen(model)
                        screen is Screen.Guide -> GuideScreen(model, session, screen.channel)
                        screen is Screen.Groups -> GroupsScreen(session, screen.kind)
                        screen is Screen.Servers -> ServersScreen(model, session)
                        screen is Screen.Addons -> AddonsScreen(model, session)
                        screen is Screen.Episode -> EpisodeScreen(model, session, screen.title, screen.video)
                        screen is Screen.About -> TitleScreen(model, session, screen.title)
                        screen is Screen.Info -> InfoScreen(model, session, screen.item)
                        else -> HomeScreen(model, session)
                    }
                }
            }
            // Never on top of something being watched full screen.
            val watching = screen is Screen.Play || (screen is Screen.Home && session?.live?.full == true)
            model.update?.let { if (!watching) UpdateDialog(model, it) }
            session?.let { if (screen !is Screen.Profiles && screen !is Screen.SignIn) ReminderPopup(model, it) }
        }
    }
}
