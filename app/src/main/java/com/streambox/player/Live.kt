package com.streambox.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val RECENT = "recent"
private const val FAVOURITES = "favourites"
private const val ALL = "all"
private const val SLOT = 1800L // The guide moves in half hours
private const val SPAN = 4 * SLOT // and shows two hours at a time.
private const val AHEAD = 48 * 3600L
private val ChannelWidth = 256.dp
private val Line = Color(0x2EFFFFFF)
private val Glass = Color(0xF006254F)

private fun today(seconds: Long): String = SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date(seconds * 1000))

/** Where the user is in Live TV. Kept in the session so it survives rotation and other screens. */
class LiveState {
    var group by mutableStateOf<String?>(null)
    var row by mutableIntStateOf(0)
    var channel by mutableStateOf<Item?>(null)
    var full by mutableStateOf(false)

    /** A channel to switch to from outside, such as from a reminder. */
    var wanted by mutableStateOf<Item?>(null)

    /** Time highlighted in the guide, or 0 to follow the current time. */
    var cursor by mutableLongStateOf(0)
    var page by mutableLongStateOf(0)
}

data class Cell(val start: Long, val stop: Long, val programme: Programme?)

/** Fills [from]..[to] with programmes, clipping overlaps and marking gaps with a null programme. */
fun guideCells(list: List<Programme>, from: Long, to: Long): List<Cell> {
    val out = ArrayList<Cell>()
    var t = from
    for (p in list) {
        if (p.stop <= t) continue
        if (p.start >= to || t >= to) break
        if (p.start > t) { out += Cell(t, p.start, null); t = p.start }
        val end = minOf(p.stop, to)
        out += Cell(t, end, p)
        t = end
    }
    if (t < to) out += Cell(t, to, null)
    return out
}

@Composable
fun LiveScreen(model: AppModel, session: Session, tv: LivePlayer) {
    val live = session.live
    DisposableEffect(tv) { onDispose { if (session.section != Section.LIVE) { live.full = false; tv.stop() } } }
    Loaded("live", { session.categories(Kind.LIVE) }) { categories ->
        val favourites = session.favourites.filter { it.kind == Kind.LIVE }
        val visible = session.arrangement(Kind.LIVE).visible(categories)
        val groups = listOf(Category(RECENT, "Recent"), Category(FAVOURITES, "Favourites"), Category(ALL, "All channels")) + visible
        val lines = session.lines(groups)
        val group = (live.group ?: session.last?.group)?.takeIf { id -> groups.any { it.id == id } } ?: visible.firstOrNull()?.id ?: ALL
        val recent = remember(group) { session.recent } // Fixed while open, so it doesn't reorder under the remote.

        var attempt by remember { mutableIntStateOf(0) }
        var loaded by remember { mutableStateOf<Pair<String, List<Item>>?>(null) }
        var broken by remember { mutableStateOf(false) }
        LaunchedEffect(group, attempt) {
            broken = false
            if (group != FAVOURITES && group != RECENT) try {
                val hidden = session.arrangement(Kind.LIVE).hidden
                loaded = group to if (group == ALL) session.items(Kind.LIVE, null).filter { it.category !in hidden } else session.items(Kind.LIVE, group)
            } catch (e: IOException) { broken = true }
        }
        val channels = if (group == FAVOURITES) favourites else if (group == RECENT) recent else loaded?.takeIf { it.first == group }?.second

        LaunchedEffect(channels) {
            if (channels.isNullOrEmpty()) return@LaunchedEffect
            // Starting up: go back to the channel that was on last time.
            if (live.channel == null) live.row = channels.indexOfFirst { it.key == session.last?.item?.key }.coerceAtLeast(0)
            live.row = live.row.coerceIn(channels.indices)
            val start = live.channel ?: channels[live.row]
            live.channel = start
            tv.tune(start)
        }

        LaunchedEffect(live.wanted) {
            val item = live.wanted ?: return@LaunchedEffect
            live.wanted = null
            channels?.indexOfFirst { it.key == item.key }?.let { if (it >= 0) live.row = it }
            live.channel = item
            tv.tune(item)
        }

        LaunchedEffect(tv.channel, channels) {
            val watching = tv.channel ?: return@LaunchedEffect
            delay(5000)
            session.watched(watching)
            if (channels?.any { it.key == watching.key } == true) session.leftOffAt(group, watching)
        }

        val retry = { if (broken) attempt++ }
        val choose: (String) -> Unit = {
            if (it != group) {
                live.group = it
                live.row = 0
                live.cursor = 0
            }
        }
        val empty: @Composable () -> Unit = {
            when {
                broken -> Note("Couldn't load these channels.") { TextButton("Try again", { attempt++ }) }
                channels == null -> Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) { CircularProgressIndicator() }
                group == RECENT -> Note("Channels you watch will show up here.")
                group == FAVOURITES -> Note("No favourite channels yet. $HOLD_OK a channel to add one.")
                else -> Note("This group is empty.")
            }
        }
        Immersive(live.full)
        if (wide || live.full) Stage(model, session, tv, groups, lines, group, choose, channels.orEmpty(), retry, empty)
        else PhoneLive(model, session, tv, lines, group, choose, channels.orEmpty(), empty)
    }
}

@Composable
internal fun rememberNow(): Long {
    val now by produceState(System.currentTimeMillis() / 1000) {
        while (true) { delay(15_000); value = System.currentTimeMillis() / 1000 }
    }
    return now
}

private fun Session.onAt(channel: Item, time: Long) = schedules[channel.key]?.firstOrNull { time >= it.start && time < it.stop }

// ---------------------------------------------------------------- TV layout

/**
 * Guide and full-screen video in one. It is a single focus target that handles remote keys itself,
 * so moving through a large guide stays fast and never loses its place.
 */
@Composable
private fun Stage(
    model: AppModel, session: Session, tv: LivePlayer, groups: List<Category>, lines: List<GroupLine>, group: String, choose: (String) -> Unit,
    channels: List<Item>, retry: () -> Unit, empty: @Composable () -> Unit,
) {
    val live = session.live
    val now = rememberNow()
    val base = now / SLOT * SLOT
    val from = if (live.cursor == 0L) base else maxOf(live.page, base)
    val time = maxOf(live.cursor, now)
    val row = live.row.coerceIn(0, maxOf(0, channels.lastIndex))
    val selected = channels.getOrNull(row)
    val here = groups.firstOrNull { it.id == group }
    val groupName = here?.let(session::title).orEmpty()

    var focused by remember { mutableStateOf(false) }
    var groupsOpen by remember { mutableStateOf(false) }
    var toGuide by remember { mutableIntStateOf(0) } // Bumped to put focus back in the guide.
    var listOpen by remember { mutableStateOf(false) }
    var listRow by remember { mutableIntStateOf(0) }
    var groupRow by remember { mutableIntStateOf(-1) } // Position in the full-screen group list, or -1 when closed.
    var menu by remember { mutableStateOf<Item?>(null) }
    var menuProgramme by remember { mutableStateOf<Programme?>(null) } // The one still to come that the menu was opened on.
    var options by remember { mutableStateOf(false) }
    var info by remember { mutableIntStateOf(0) } // Bumped to show the info bar again.
    var infoShown by remember { mutableStateOf(false) }
    var recentAt by remember { mutableIntStateOf(-1) } // Which recent channel in the info bar is highlighted, or -1 for none.
    var digits by remember { mutableStateOf("") }
    val okHeld = remember { booleanArrayOf(false, false) } // Pressed here; already handled as a long press.
    val stage = remember { FocusRequester() }
    val video = remember(tv) { movableContentOf { m: Modifier -> Video(tv, m, if (live.full) model.settings.picture else Picture.FIT) } }

    val recents = session.recentBut(tv.channel, recentRoom())
    val picking = live.full && infoShown && !listOpen && recentAt in recents.indices

    val dialog = menu != null || options
    LaunchedEffect(toGuide, live.full, dialog) { if (!groupsOpen && !dialog) stage.requestFocus() }
    LaunchedEffect(channels) { if (listOpen) listRow = channels.indexOfFirst { it.key == tv.channel?.key }.coerceAtLeast(0) }
    LaunchedEffect(listOpen, live.full) { if (!listOpen || !live.full) groupRow = -1 }
    LaunchedEffect(info, live.full) { infoShown = live.full; if (live.full) { delay(if (recentAt >= 0) 8000 else 4000); infoShown = false }; recentAt = -1 }

    fun play(index: Int) {
        val item = channels.getOrNull(index) ?: return
        live.row = index
        live.channel = item
        tv.tune(item)
    }
    fun zap(by: Int) {
        if (channels.isEmpty()) return
        play((row + by + channels.size) % channels.size)
        recentAt = -1
        info++
    }
    fun jump(item: Item) {
        val index = channels.indexOfFirst { it.key == item.key }
        if (index >= 0) play(index) else { live.channel = item; tv.tune(item) }
        recentAt = -1
        info++
    }
    fun jumpBack() { session.previous(tv.channel)?.let(::jump) }
    fun activate(index: Int) {
        val item = channels.getOrNull(index) ?: return
        live.cursor = 0
        // First press previews the channel; pressing again on the same channel fills the screen.
        if (item.key == tv.channel?.key && !tv.failed) { live.row = index; live.full = true; listOpen = false } else play(index)
    }
    fun moveTime(forward: Boolean) {
        val cell = guideCells(selected?.let { session.schedules[it.key] }.orEmpty(), from, from + SPAN).firstOrNull { time < it.stop } ?: return
        if (forward) {
            // A programme can run past the edge of the page, so use its real end.
            val next = cell.programme?.stop ?: cell.stop
            if (next > now + AHEAD) return
            live.page = if (next >= from + SPAN - SLOT) next / SLOT * SLOT - SLOT else from
            live.cursor = next
        } else if (cell.start <= now) {
            live.cursor = 0
            groupsOpen = true
        } else {
            val previous = cell.start - 1
            live.page = if (previous < from) maxOf(base, previous / SLOT * SLOT) else from
            live.cursor = if (previous <= now) 0 else previous
        }
    }
    LaunchedEffect(digits) {
        if (digits.isEmpty()) return@LaunchedEffect
        delay(1500)
        val index = (digits.toIntOrNull() ?: 0) - 1
        if (digits == "0") jumpBack()
        digits = ""
        if (index in channels.indices) { play(index); info++ }
    }

    fun closeGroups() { groupsOpen = false; toGuide++ }

    BackHandler(live.full || groupsOpen || live.cursor != 0L) {
        when {
            groupRow >= 0 -> groupRow = -1
            listOpen -> listOpen = false
            picking -> { recentAt = -1; infoShown = false }
            live.full -> live.full = false
            groupsOpen -> closeGroups()
            else -> live.cursor = 0
        }
    }

    /** The programme highlighted in the guide, if it is still to come. */
    fun upcoming() = if (live.full || live.cursor == 0L) null else selected?.let { session.onAt(it, time) }?.takeIf { it.start > now }
    fun openMenu(item: Item?, p: Programme? = null) { menuProgramme = p; menu = item }

    fun marked() = if (picking) recents[recentAt] else channels.getOrNull(if (listOpen) listRow else row)

    fun onKey(key: Key): Boolean {
        val size = channels.size
        if (groupRow >= 0) {
            when (key) {
                Key.DirectionUp -> groupRow = maxOf(0, groupRow - 1)
                Key.DirectionDown -> groupRow = minOf(lines.lastIndex, groupRow + 1)
                Key.DirectionRight -> groupRow = -1
                Key.DirectionLeft, MenuKey -> Unit
                else -> return false
            }
            return true
        }
        when (key) {
            Key.DirectionUp -> if (listOpen) listRow = maxOf(0, listRow - 1) else if (live.full) zap(-1) else live.row = maxOf(0, row - 1)
            Key.DirectionDown -> if (listOpen) listRow = minOf(maxOf(0, size - 1), listRow + 1) else if (live.full) zap(1) else live.row = minOf(maxOf(0, size - 1), row + 1)
            Key.ChannelUp, Key.PageUp -> if (live.full) zap(1) else live.row = maxOf(0, row - 8)
            Key.ChannelDown, Key.PageDown -> if (live.full) zap(-1) else live.row = minOf(maxOf(0, size - 1), row + 8)
            Key.DirectionLeft -> if (listOpen) groupRow = lines.place(here)
                else if (picking) { recentAt--; info++ }
                else if (live.full) { listRow = row; listOpen = true; infoShown = false } else moveTime(false)
            Key.DirectionRight -> if (listOpen) listOpen = false else if (live.full) { recentAt = if (infoShown) minOf(recentAt + 1, recents.lastIndex) else -1; info++ } else moveTime(true)
            Key.LastChannel -> jumpBack()
            MenuKey -> openMenu(marked(), upcoming())
            else -> return false
        }
        return true
    }
    fun pick(line: GroupLine?) {
        when (line) {
            is GroupLine.Server -> { groupRow = lines.indexOf(line); session.fold(line.id) } // The heading stays where it is.
            is GroupLine.Group -> { choose(line.category.id); groupRow = -1 }
            null -> groupRow = -1
        }
    }
    fun onOk() = when {
        groupRow >= 0 -> pick(lines.getOrNull(groupRow))
        picking -> jump(recents[recentAt])
        channels.isEmpty() -> retry()
        listOpen -> { play(listRow); listOpen = false; info++ }
        live.full && tv.pause.paused -> { tv.carryOn(); info++ }
        live.full -> if (tv.failed) tv.channel?.let(tv::tune) ?: Unit else if (infoShown) infoShown = false else info++
        else -> upcoming()?.let { openMenu(selected, it) } ?: activate(row)
    }

    Row(Modifier.fillMaxSize()) {
        // A PC has room to keep the groups in view, ready to click.
        if ((groupsOpen || IS_PC) && !live.full) key(groupsOpen) { GroupList(lines, lines.place(here), group, groupsOpen, onFold = session::fold, onChoose = { choose(it); closeGroups() }, onRight = ::closeGroups) }
        Box(
            Modifier.weight(1f).fillMaxHeight()
                .onPreviewKeyEvent { e ->
                    val down = e.type == KeyEventType.KeyDown
                    if (e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter) {
                        if (down && e.repeats == 0) { okHeld[0] = true; okHeld[1] = false }
                        else if (down && okHeld[0] && !okHeld[1]) { okHeld[1] = true; if (groupRow < 0) openMenu(marked(), upcoming()) }
                        else if (!down && okHeld[0]) { okHeld[0] = false; if (!okHeld[1]) onOk() }
                        true
                    } else if (digit(e.key) != null) {
                        if (down && e.repeats == 0) digits = (digits + digit(e.key)).takeLast(5)
                        true
                    } else if (e.key in PauseKeys) {
                        if (down && e.repeats == 0) { tv.onPauseKey(e.key); info++ }
                        true
                    } else down && onKey(e.key)
                }
                .focusRequester(stage).onFocusChanged { focused = it.isFocused }.focusable(),
        ) {
            if (live.full) {
                video(Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().screenMouse { if (!infoShown && !listOpen) info++ }.pointerInput(tv) { detectTapGestures { if (listOpen) listOpen = false else if (tv.failed) tv.channel?.let(tv::tune) else if (tv.pause.paused) { tv.carryOn(); info++ } else if (infoShown) infoShown = false else info++ } })
                if (infoShown && !listOpen) InfoBar(session, tv.channel, if (channels.getOrNull(row)?.key == tv.channel?.key) row + 1 else 0, tv.quality, now, Modifier.align(Alignment.BottomCenter), { RecentRow(session, recents, recentAt, now, ::jump) }, tv.pause.behind) {
                    PauseButton(tv.pause, tv::hold, tv::carryOn, tv::goLive) { info++ }
                    TextButton("Channels", { listRow = row; listOpen = true })
                    TextButton("Previous", { zap(-1) })
                    TextButton("Next", { zap(1) })
                    TextButton("Options", { options = true })
                    WindowButtons { live.full = false }
                }
                if (listOpen) Row(Modifier.fillMaxHeight()) {
                    if (groupRow >= 0) GroupOverlay(lines, groupRow, group, ::pick)
                    ChannelOverlay(session, groupName, channels, listRow, groupRow < 0, tv.channel, now, empty,
                        onGroups = { groupRow = lines.place(here) }) { play(it); listOpen = false; info++ }
                }
            } else Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().height(if (LocalConfiguration.current.screenHeightDp >= 500) 162.dp else 120.dp).padding(bottom = 8.dp)) {
                    video(Modifier.fillMaxHeight().aspectRatio(16f / 9f).clip(RoundedCornerShape(4.dp)).pointerInput(tv) { detectTapGestures { if (tv.channel != null) live.full = true } })
                    Details(session, selected, if (channels.isEmpty()) groupName else "$groupName   ${row + 1} / ${channels.size}", time, now, Modifier.weight(1f).padding(start = 20.dp)) { groupsOpen = true }
                }
                if (channels.isEmpty()) empty()
                else Guide(session, channels, row, tv.channel, from, time, now, focused,
                    onGroups = { groupsOpen = true },
                    onTap = { index, at ->
                        if (IS_PC) { groupsOpen = false; toGuide++ }
                        val p = at?.let { session.onAt(channels[index], it) }?.takeIf { it.start > now }
                        if (p == null) activate(index) else { live.row = index; live.page = from; live.cursor = maxOf(p.start, from); openMenu(channels[index], p) }
                    },
                    onHold = { openMenu(channels[it]) })
            }
            if (digits.isNotEmpty()) Text(digits, Modifier.align(Alignment.TopEnd).padding(24.dp).background(Glass, RoundedCornerShape(8.dp)).padding(horizontal = 20.dp, vertical = 8.dp), color = Ink, fontSize = 32.sp, fontWeight = FontWeight.Bold)
        }
    }
    menu?.let { ChannelMenu(model, session, tv, it, ::jump, { options = true }, menuProgramme) { menu = null } }
    if (options) StreamOptions(model, tv.player) { options = false }
}

/** What pauses live TV, on a remote or a keyboard. */
internal val PauseKeys = setOf(Key.MediaPlayPause, Key.MediaPause, Key.MediaPlay, Key.Spacebar)

private fun LivePlayer.onPauseKey(key: Key) = when {
    key != Key.MediaPlay && !pause.paused -> hold()
    key != Key.MediaPause && pause.paused -> carryOn()
    else -> Unit
}

/** In the info bar, for touch or a mouse. */
@Composable
internal fun PauseButton(pause: LivePause, onPause: () -> Unit, onPlay: () -> Unit, onLive: () -> Unit, then: () -> Unit) {
    TextButton(if (pause.paused) "Play" else "Pause", { if (pause.paused) onPlay() else onPause(); then() })
    if (pause.recording != null) TextButton("Live", { onLive(); then() })
}

/** The channels watched last, apart from the one that is on. */
internal fun Session.recentBut(playing: Item?, count: Int) = recent.filter { it.key != playing?.key }.take(count)

/** How many recent channels fit side by side. */
@Composable
internal fun recentRoom() = (LocalConfiguration.current.screenWidthDp / 150).coerceIn(2, 6)

private fun Session.previous(playing: Item?) = recent.firstOrNull { it.key != playing?.key }

@Composable
private fun GroupList(lines: List<GroupLine>, index: Int, current: String, focus: Boolean, onFold: (String) -> Unit, onChoose: (String) -> Unit, onRight: () -> Unit) {
    // Only on opening. Folding a server later must not move the remote.
    var start by remember { mutableStateOf(if (focus) lines.getOrNull(index)?.key else null) }
    LazyColumn(
        Modifier.width(230.dp).fillMaxHeight().padding(end = 12.dp)
            .onPreviewKeyEvent { e -> (e.key == Key.DirectionRight).also { if (it && e.type == KeyEventType.KeyDown) onRight() } },
        rememberLazyListState(maxOf(0, index - 3)),
    ) {
        items(lines, key = { it.key }) { line ->
            val modifier = Modifier.fillMaxWidth().startFocus(line.key == start)
            when (line) {
                is GroupLine.Server -> ServerHeading(line, modifier) { start = null; onFold(line.id) }
                is GroupLine.Group -> CategoryRow(line.category.name, { onChoose(line.category.id) }, modifier, line.category.id == current)
            }
        }
    }
}

@Composable
private fun Details(session: Session, channel: Item?, group: String, time: Long, now: Long, modifier: Modifier, onGroups: () -> Unit) {
    val p = channel?.let { session.onAt(it, time) }
    Column(modifier, Arrangement.spacedBy(5.dp)) {
        Text(group, Modifier.pointerInput(Unit) { detectTapGestures { onGroups() } }, color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(listOfNotNull(channel?.name, channel?.let(session::label)?.ifEmpty { null }).joinToString("  ·  "), color = Accent, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(p?.title ?: if (channel == null) "" else "No information", color = Ink, fontSize = 21.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (p != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${clock(p.start)} – ${clock(p.stop)}", color = Ink, fontSize = 14.sp)
                if (now >= p.start && now < p.stop) {
                    ProgressLine(p, now, Modifier.width(120.dp))
                    Text("${(p.stop - now + 59) / 60} min left", color = Muted, fontSize = 14.sp)
                } else Text("${(p.stop - p.start) / 60} min", color = Muted, fontSize = 14.sp)
            }
            Text(p.description, color = Muted, fontSize = 14.sp, lineHeight = 19.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ProgressLine(p: Programme, now: Long, modifier: Modifier) =
    LinearProgressIndicator({ ((now - p.start).toFloat() / (p.stop - p.start)).coerceIn(0f, 1f) }, modifier.height(3.dp), color = Accent, trackColor = Color(0x38FFFFFF), gapSize = 0.dp, drawStopIndicator = {})

@Composable
private fun Guide(
    session: Session, channels: List<Item>, row: Int, playing: Item?, from: Long, time: Long, now: Long, focused: Boolean,
    onGroups: () -> Unit, onTap: (Int, Long?) -> Unit, onHold: (Int) -> Unit, // With the time that was tapped, if it was on a programme.
) {
    val list = rememberLazyListState(maxOf(0, row - 2))
    val rows = LocalRows.current
    LaunchedEffect(row, channels) { list.reveal(row) }
    Row(Modifier.fillMaxWidth().height(28.dp).background(Color(0x4D3C9BEB)), verticalAlignment = Alignment.CenterVertically) {
        Text("${today(now)}, ${clock(now)}", Modifier.width(ChannelWidth).pointerInput(Unit) { detectTapGestures { onGroups() } }.padding(start = 12.dp), color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        for (i in 0 until SPAN / SLOT) Text(clock(from + i * SLOT), Modifier.weight(1f).padding(start = 10.dp), color = Muted, fontSize = 14.sp)
    }
    LazyColumn(
        Modifier.fillMaxSize().clipToBounds().drawBehind { // Under the titles, so they stay readable.
            val left = ChannelWidth.toPx()
            val x = left + (size.width - left) * (now - from) / SPAN
            if (now >= from) {
                drawLine(Accent, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
            }
        },
        list,
    ) {
        itemsIndexed(channels, key = { i, c -> "$i/${c.key}" }) { i, channel ->
            LaunchedEffect(channel.key) { delay(200); session.loadSchedule(channel) } // Skips rows only scrolled past.
            val current = i == row
            val on = channel.key == playing?.key
            Row(
                Modifier.fillMaxWidth().height(rows.row.dp).background(if (current) Color(0x1FFFFFFF) else Color.Transparent)
                    .drawWithContent {
                        drawContent()
                        val line = if (current) Focus else Line
                        if (current) drawLine(line, Offset.Zero, Offset(size.width, 0f), 1.dp.toPx())
                        drawLine(line, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
                    }
                    .rightClick { onHold(i) }.pointerInput(channel.key, playing?.key, from) {
                        val left = ChannelWidth.toPx()
                        detectTapGestures(onLongPress = { onHold(i) }) { at -> onTap(i, if (at.x < left) null else from + ((at.x - left) / (size.width - left) * SPAN).toLong()) }
                    },
            ) {
                Row(Modifier.width(ChannelWidth).fillMaxHeight().padding(start = 8.dp, end = 10.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    Text("${i + 1}", Modifier.width(26.dp), color = Muted, fontSize = 12.sp, maxLines = 1)
                    Logo(channel.icon, Modifier.size(42.dp, (rows.row - 8).dp).background(Color(0x24FFFFFF), RoundedCornerShape(3.dp)).padding(2.dp))
                    Text(channel.name, Modifier.weight(1f), color = if (on) Accent else Ink, fontSize = rows.text.sp, lineHeight = (rows.text + 3).sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (session.isFavourite(channel)) Icon(painterResource(R.drawable.ic_star), null, Modifier.size(13.dp), tint = Accent)
                    if (on) Icon(painterResource(R.drawable.ic_play), null, Modifier.size(18.dp), tint = Accent)
                    else if (channel.archive) Icon(painterResource(R.drawable.ic_history), "Catch-up", Modifier.size(16.dp), tint = Muted)
                }
                Row(Modifier.weight(1f).fillMaxHeight()) {
                    guideCells(session.schedules[channel.key].orEmpty(), from, from + SPAN).forEach { cell ->
                        val chosen = current && time >= cell.start && time < cell.stop
                        val lit = chosen && focused
                        val passed = ((now - cell.start).toFloat() / (cell.stop - cell.start)).coerceIn(0f, 1f)
                        Box(
                            Modifier.weight((cell.stop - cell.start).toFloat()).fillMaxHeight().background(if (lit) Focus else if (chosen) Raised else Color(0x26001433))
                                .drawBehind {
                                    // The part already broadcast is a shade lighter.
                                    if (!lit && passed > 0f) drawRect(Color(0x12FFFFFF), size = Size(size.width * passed, size.height))
                                    drawLine(Line, Offset.Zero, Offset(0f, size.height), 1.dp.toPx())
                                }
                                .padding(horizontal = 10.dp),
                            Alignment.CenterStart,
                        ) {
                            val bell = cell.programme != null && session.isReminded(channel, cell.programme)
                            if (bell) Icon(painterResource(R.drawable.ic_bell), "Reminder set", Modifier.size(14.dp), tint = if (lit) OnFocus else Accent)
                            Text(cell.programme?.title ?: "No information", Modifier.padding(start = if (bell) 19.dp else 0.dp), color = if (lit) OnFocus else if (cell.programme == null) Muted else Ink, fontSize = rows.text.sp, lineHeight = (rows.text + 3).sp, fontWeight = if (lit) FontWeight.Medium else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

/** Where [group] is in the list, or its server's heading when it is folded away. */
private fun List<GroupLine>.place(group: Category?): Int =
    (indexOfFirst { it.key == group?.id }.takeIf { it >= 0 } ?: indexOfFirst { it is GroupLine.Server && it.id == group?.server }).coerceAtLeast(0)

/** Scrolls just enough to keep [row] visible with a neighbour on each side. */
private suspend fun LazyListState.reveal(row: Int) {
    val shown = layoutInfo.visibleItemsInfo
    val full = shown.filter { it.offset >= 0 && it.offset + it.size <= layoutInfo.viewportEndOffset }
    if (full.isEmpty()) return scrollToItem(maxOf(0, row - 2))
    if (row <= full.first().index) scrollToItem(maxOf(0, row - 1))
    else if (row >= full.last().index) scrollToItem(maxOf(0, row - full.size + 2))
}

@Composable
internal fun InfoBar(session: Session, channel: Item?, number: Int, quality: List<String>, now: Long, modifier: Modifier, above: @Composable () -> Unit = {}, behind: Long = 0, buttons: @Composable () -> Unit) {
    if (channel == null) return
    LaunchedEffect(channel.key) { session.loadSchedule(channel) }
    val at = now - behind // What is being watched, after pausing, is from a while ago.
    val p = session.onAt(channel, at)
    val next = session.schedules[channel.key]?.firstOrNull { it.start > at }
    Column(modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Glass, Glass))).padding(start = 32.dp, end = 32.dp, top = 40.dp, bottom = 16.dp), Arrangement.spacedBy(12.dp)) {
        above()
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Logo(channel.icon, Modifier.padding(end = 4.dp).size(72.dp, 54.dp).background(Panel, RoundedCornerShape(6.dp)).padding(6.dp))
            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (number > 0) "$number   ${channel.name}" else channel.name, Modifier.weight(1f, false), color = Accent, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    quality.forEach { Text(it, Modifier.background(Raised, RoundedCornerShape(3.dp)).padding(horizontal = 5.dp), color = Ink, fontSize = 10.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
                }
                Text(p?.title ?: "No information", color = Ink, fontSize = 17.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (p != null) Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(clock(p.start), color = Ink, fontSize = 12.sp, lineHeight = 16.sp)
                    ProgressLine(p, at, Modifier.weight(1f, false).widthIn(max = 420.dp))
                    Text(clock(p.stop), color = Ink, fontSize = 12.sp, lineHeight = 16.sp)
                    Text("${(p.stop - at + 59) / 60} min left", color = Muted, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1)
                }
                if (behind > 0) Text("${length(behind * 1000)} behind live", color = Accent, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1)
                if (next != null) Text("Next  ${clock(next.start)}  ${next.title}", color = Muted, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            // Buttons are for touch; a remote uses its arrow keys instead.
            if (hasPointer()) buttons()
            else Text(clock(now), Modifier.align(Alignment.Top), color = Ink, fontSize = 17.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/** The channels watched last, in the info bar. The one at [at] is highlighted for the remote. */
@Composable
internal fun RecentRow(session: Session, channels: List<Item>, at: Int, now: Long, onPick: (Item) -> Unit) {
    if (channels.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(if (hasPointer()) "Last watched" else "Last watched  ·  press right to choose", color = Muted, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            channels.forEachIndexed { i, channel -> key(channel.key) {
                LaunchedEffect(Unit) { delay(200); session.loadSchedule(channel) }
                val on = i == at
                Row(
                    Modifier.weight(1f).height(44.dp).background(if (on) Focus else Raised, RoundedCornerShape(6.dp))
                        .pointerInput(channel) { detectTapGestures { onPick(channel) } }.padding(horizontal = 8.dp),
                    Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
                ) {
                    Logo(channel.icon, Modifier.size(32.dp, 28.dp))
                    Column(Modifier.weight(1f)) {
                        Text(channel.name, color = if (on) OnFocus else Ink, fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        session.onAt(channel, now)?.let { Text(it.title, color = if (on) OnFocus.copy(alpha = 0.68f) else Muted, fontSize = 10.sp, lineHeight = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
            } }
            repeat(recentRoom() - channels.size) { Spacer(Modifier.weight(1f)) } // Same width however many there are.
        }
    }
}

@Composable
private fun GroupOverlay(lines: List<GroupLine>, row: Int, current: String, onTap: (GroupLine) -> Unit) {
    val list = rememberLazyListState(maxOf(0, row - 3))
    val rows = LocalRows.current
    LaunchedEffect(row) { list.reveal(row) }
    Column(Modifier.width(200.dp).fillMaxHeight().background(Glass).padding(start = 10.dp, end = 4.dp, top = 14.dp)) {
        Text("Groups", Modifier.padding(start = 10.dp, bottom = 6.dp), color = Ink, fontSize = (rows.text + 1).sp, lineHeight = (rows.text + 5).sp, fontWeight = FontWeight.Bold)
        LazyColumn(Modifier.fillMaxSize(), list) {
            itemsIndexed(lines, key = { _, l -> l.key }) { i, line ->
                val on = i == row
                val server = line as? GroupLine.Server
                Box(
                    Modifier.fillMaxWidth().height(rows.row.dp).background(if (on) Focus else Color.Transparent, RoundedCornerShape(6.dp))
                        .pointerInput(line) { detectTapGestures { onTap(line) } }.padding(horizontal = 10.dp),
                    Alignment.CenterStart,
                ) { Text(server?.text ?: (line as GroupLine.Group).category.name, color = if (on) OnFocus else if (server != null || line.key == current) Accent else Ink, fontSize = rows.text.sp, lineHeight = (rows.text + 4).sp, fontWeight = if (server != null) FontWeight.Bold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}

@Composable
private fun ChannelOverlay(
    session: Session, group: String, channels: List<Item>, row: Int, focused: Boolean, playing: Item?, now: Long, empty: @Composable () -> Unit,
    onGroups: () -> Unit, onTap: (Int) -> Unit,
) {
    val list = rememberLazyListState(maxOf(0, row - 3))
    val rows = LocalRows.current
    LaunchedEffect(row, channels) { list.reveal(row) }
    Column(Modifier.width(345.dp).fillMaxHeight().background(Glass).padding(start = 10.dp, end = 10.dp, top = 14.dp)) {
        Text("‹  $group", Modifier.fillMaxWidth().pointerInput(group) { detectTapGestures { onGroups() } }.padding(start = 8.dp, bottom = 6.dp), color = Ink, fontSize = (rows.text + 1).sp, lineHeight = (rows.text + 5).sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (channels.isEmpty()) empty()
        else LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            itemsIndexed(channels, key = { i, c -> "$i/${c.key}" }) { i, channel ->
                LaunchedEffect(channel.key) { delay(200); session.loadSchedule(channel) }
                val here = i == row
                val on = here && focused
                val p = session.onAt(channel, now)
                Row(
                    Modifier.fillMaxWidth().height(rows.tall.dp).background(if (on) Focus else if (here) Raised else Color.Transparent, RoundedCornerShape(6.dp))
                        .pointerInput(channel.key) { detectTapGestures { onTap(i) } }.padding(horizontal = 8.dp),
                    Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
                ) {
                    val faint = if (on) OnFocus.copy(alpha = 0.68f) else Muted
                    Text("${i + 1}", Modifier.width(24.dp), color = faint, fontSize = 11.sp, maxLines = 1)
                    Logo(channel.icon, Modifier.size(32.dp, (rows.tall - 10).dp))
                    Column(Modifier.weight(1f)) {
                        Text(channel.name, color = if (on) OnFocus else if (channel.key == playing?.key) Accent else Ink, fontSize = rows.text.sp, lineHeight = (rows.text + 2).sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (p != null) {
                            Text(p.title, color = faint, fontSize = (rows.text - 2).sp, lineHeight = rows.text.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            ProgressLine(p, now, Modifier.padding(top = 1.dp).fillMaxWidth().height(2.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChannelMenu(model: AppModel, session: Session, tv: LivePlayer, channel: Item, onJump: (Item) -> Unit, onOptions: () -> Unit, programme: Programme? = null, onClose: () -> Unit) {
    val previous = session.previous(tv.channel)
    val context = LocalContext.current
    CompactMenu(model.settings.rowSize) { AlertDialog(
        onDismissRequest = onClose, modifier = if (wide) Modifier.width(320.dp) else Modifier, containerColor = Panel, shape = RoundedCornerShape(12.dp), confirmButton = {},
        title = { Text(channel.name, fontSize = if (wide) 16.sp else 24.sp, lineHeight = if (wide) 20.sp else 30.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.freshPress(), Arrangement.spacedBy(if (wide) 3.dp else 6.dp)) {
                if (programme != null) {
                    Text("${clock(programme.start)}  ${programme.title}", color = Muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    TextButton(if (session.isReminded(channel, programme)) "Remove reminder" else "Remind me", { session.toggleReminder(channel, programme); onClose(); askToNotify(context) }, Modifier.fillMaxWidth().startFocus())
                    TextButton("Watch this channel now", { onClose(); session.live.cursor = 0; onJump(channel) }, Modifier.fillMaxWidth())
                }
                if (tv.channel?.key == channel.key && !tv.failed) PauseChoices(tv.pause, { onClose(); tv.hold() }, { onClose(); tv.carryOn() }, { onClose(); tv.goLive() })
                if (previous != null) TextButton("Back to ${previous.name}", { onClose(); onJump(previous) }, Modifier.fillMaxWidth().startFocus(programme == null))
                if (tv.channel?.key == channel.key) TextButton("Audio, subtitles and picture", { onClose(); onOptions() }, Modifier.fillMaxWidth())
                TextButton(if (session.isFavourite(channel)) "Remove from favourites" else "Add to favourites", { session.toggleFavourite(channel); onClose() }, Modifier.fillMaxWidth().startFocus(previous == null && programme == null))
                TextButton("Full schedule and catch-up", { onClose(); session.live.full = false; model.open(Screen.Guide(channel)) }, Modifier.fillMaxWidth())
                TextButton("Close", onClose, Modifier.fillMaxWidth())
            }
        },
    ) }
}

// ---------------------------------------------------------------- Phone layout

@Composable
private fun PhoneLive(
    model: AppModel, session: Session, tv: LivePlayer, lines: List<GroupLine>, group: String, choose: (String) -> Unit,
    channels: List<Item>, empty: @Composable () -> Unit,
) {
    val live = session.live
    val now = rememberNow()
    var menu by remember { mutableStateOf<Item?>(null) }
    var options by remember { mutableStateOf(false) }
    val list = rememberLazyListState(maxOf(0, live.row - 2))
    LaunchedEffect(group, channels.isEmpty()) { if (channels.isNotEmpty()) list.scrollToItem(maxOf(0, live.row - 2)) }
    fun jump(item: Item) {
        channels.indexOfFirst { it.key == item.key }.let { if (it >= 0) live.row = it }
        live.channel = item
        tv.tune(item)
    }
    Column(Modifier.fillMaxSize()) {
        Video(tv, Modifier.fillMaxWidth().aspectRatio(16f / 9f).pointerInput(tv) {
            detectTapGestures { if (tv.failed) tv.channel?.let(tv::tune) else if (tv.channel != null) live.full = true }
        })
        LazyRow(Modifier.padding(vertical = 8.dp), rememberLazyListState(lines.indexOfFirst { it.key == group }.coerceAtLeast(0)), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(lines, key = { it.key }) { line ->
                when (line) {
                    is GroupLine.Server -> ServerHeading(line) { session.fold(line.id) }
                    is GroupLine.Group -> CategoryRow(line.category.name, { choose(line.category.id) }, selected = line.category.id == group)
                }
            }
        }
        if (channels.isEmpty()) empty()
        else LazyColumn(Modifier.weight(1f), list, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            itemsIndexed(channels, key = { i, c -> "$i/${c.key}" }) { i, channel ->
                LaunchedEffect(channel.key) { delay(200); session.loadSchedule(channel) }
                val p = session.onAt(channel, now)
                val playing = channel.key == tv.channel?.key
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Press({ if (playing && !tv.failed) live.full = true else { live.row = i; live.channel = channel; tv.tune(channel) } }, Modifier.weight(1f), selected = playing) {
                        Row(Modifier.heightIn(min = 60.dp).padding(horizontal = 10.dp, vertical = 6.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                            Text("${i + 1}", color = soft, fontSize = 12.sp)
                            Logo(channel.icon, Modifier.size(48.dp, 40.dp))
                            Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                                Text(channel.name, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (p != null) {
                                    Text(p.title, color = soft, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    ProgressLine(p, now, Modifier.fillMaxWidth())
                                }
                            }
                        }
                    }
                    TextButton("More", { menu = channel })
                }
            }
        }
    }
    menu?.let { ChannelMenu(model, session, tv, it, ::jump, { options = true }) { menu = null } }
    if (options) StreamOptions(model, tv.player) { options = false }
}
