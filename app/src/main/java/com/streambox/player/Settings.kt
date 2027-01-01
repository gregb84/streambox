package com.streambox.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

private val numbers = listOf(Key.Zero, Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine,
    Key.NumPad0, Key.NumPad1, Key.NumPad2, Key.NumPad3, Key.NumPad4, Key.NumPad5, Key.NumPad6, Key.NumPad7, Key.NumPad8, Key.NumPad9)

/** The number on a number key, or null for any other key. */
internal fun digit(key: Key): Int? = numbers.indexOf(key).takeIf { it >= 0 }?.rem(10)

internal fun isOk(key: Key) = key == Key.DirectionCenter || key == Key.Enter || key == Key.NumPadEnter

/** For dialogs opened by holding OK: ignores that same press until it is let go, so it can't choose the first button. */
@Composable
internal fun Modifier.freshPress(): Modifier {
    val fresh = remember { booleanArrayOf(false) }
    return onPreviewKeyEvent { e ->
        if (!isOk(e.key)) return@onPreviewKeyEvent false
        if (e.type == KeyEventType.KeyDown && e.repeats == 0) fresh[0] = true
        !fresh[0]
    }
}

@Composable
internal fun Heading(text: String) = Text(text, Modifier.padding(top = 10.dp, bottom = 2.dp), color = Accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)

// ---------------------------------------------------------------- Settings

private fun shiftLabel(minutes: Int): String {
    if (minutes == 0) return "None"
    val size = Math.abs(minutes)
    return (if (minutes > 0) "+" else "−") + "${size / 60}:%02d".format(size % 60)
}

@Composable
private fun SettingRow(title: String, note: String, value: String, modifier: Modifier = Modifier, onClick: () -> Unit) = Press(onClick, modifier.fillMaxWidth()) {
    Row(Modifier.heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Text(title, fontWeight = FontWeight.Medium)
            if (note.isNotEmpty()) Text(note, color = soft, fontSize = 13.sp, lineHeight = 17.sp)
        }
        Text(value, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

private class Choice(val title: String, val labels: List<String>, val current: Int, val pick: (Int) -> Unit)

@Composable
fun SettingsScreen(model: AppModel, session: Session) {
    val context = LocalContext.current
    val s = model.settings
    var choice by remember { mutableStateOf<Choice?>(null) }
    var bootNote by remember { mutableStateOf("") }
    val ffmpeg = remember { ffmpegVersion() }
    val crashFile = (context.applicationContext as StreamBoxApp).store.crashFile
    var crash by remember { mutableStateOf(try { crashFile.readText() } catch (_: java.io.IOException) { "" }) }
    var showCrash by remember { mutableStateOf(false) }
    var askPin by remember { mutableStateOf(false) }
    val back = remember { session.settingsFocus } // The group list we are coming back from.
    LaunchedEffect(Unit) { session.settingsFocus = null }

    fun toggleBoot() {
        val on = !s.startOnBoot
        model.change(s.copy(startOnBoot = on))
        bootNote = if (on) askToOpenAtStart(context) else ""
    }

    Column(Modifier.widthIn(max = 760.dp).verticalScroll(rememberScrollState()).padding(bottom = 24.dp), Arrangement.spacedBy(6.dp)) {
        Heading("Playback")
        SettingRow("Buffer", "Larger is steadier on a poor connection but slower to change channel.", s.buffer.label) {
            choice = Choice("Buffer", Buffer.entries.map { it.label }, s.buffer.ordinal) { model.change(s.copy(buffer = Buffer.entries[it])) }
        }
        SettingRow("Live stream format", "Tried first. The other one is used if it doesn't play.", if (s.hls) "HLS" else "MPEG-TS") {
            choice = Choice("Live stream format", listOf("MPEG-TS", "HLS"), if (s.hls) 1 else 0) { model.change(s.copy(hls = it == 1)) }
        }
        if (!IS_PC) SettingRow("Sound decoding", if (ffmpeg == null) "FFmpeg can't run on this device, so only its own formats will play." else "Use FFmpeg first if some channels or films have no sound. FFmpeg $ffmpeg is ready.", if (s.ffmpegSound) "FFmpeg first" else "Automatic") {
            choice = Choice("Sound decoding", listOf("Automatic", "FFmpeg first"), if (s.ffmpegSound) 1 else 0) { model.change(s.copy(ffmpegSound = it == 1)) }
        }
        SettingRow("Audio language", "For films and channels with more than one. You can still pick another while watching.", if (s.englishAudio) "English" else "Automatic") {
            choice = Choice("Audio language", listOf("English", "Automatic"), if (s.englishAudio) 0 else 1) { model.change(s.copy(englishAudio = it == 0)) }
        }
        SettingRow("Live picture size", "Fit shows everything, Zoom fills the screen by cropping, Stretch fills it by distorting.", s.picture.label) {
            choice = Choice("Live picture size", Picture.entries.map { it.label }, s.picture.ordinal) { model.change(s.copy(picture = Picture.entries[it])) }
        }

        Heading("Movies and series")
        SettingRow("Skip intros, recaps and credits", "For series episodes whose times are known to IntroDB, a free public list.", s.skipMode.label) {
            choice = Choice("Skip intros, recaps and credits", SkipMode.entries.map { it.label }, s.skipMode.ordinal) { model.change(s.copy(skipMode = SkipMode.entries[it])) }
        }
        SettingRow("Next episode", "From an add-on, it carries on with the same source when it can.", if (s.autoNext) "Plays by itself" else "Ask first") {
            choice = Choice("Next episode", listOf("Plays by itself", "Ask first"), if (s.autoNext) 0 else 1) { model.change(s.copy(autoNext = it == 0)) }
        }
        if (IntroDb.tmdbKey.isNotEmpty()) SettingRow("Because you watched", "Recommendations in Discover. What you watch is looked up on TMDB. This product uses the TMDB API but is not endorsed or certified by TMDB.", if (s.recommend) "On" else "Off") {
            choice = Choice("Because you watched", listOf("On", "Off"), if (s.recommend) 0 else 1) { model.change(s.copy(recommend = it == 0)) }
        }
        SettingRow("Poster size", "Smaller posters fit more on the screen.", s.posterSize.label) {
            choice = Choice("Poster size", PosterSize.entries.map { it.label }, s.posterSize.ordinal) { model.change(s.copy(posterSize = PosterSize.entries[it])) }
        }

        Heading("Guide and groups")
        SettingRow("Row size", "Smaller rows fit more channels and categories on the screen.", s.rowSize.label) {
            choice = Choice("Row size", RowSize.entries.map { it.label }, s.rowSize.ordinal) { model.change(s.copy(rowSize = RowSize.entries[it])) }
        }
        SettingRow("Guide time offset", "Use this if programmes show at the wrong time.", shiftLabel(s.guideShift)) {
            val steps = (-24..24).map { it * 30 }
            choice = Choice("Guide time offset", steps.map(::shiftLabel), steps.indexOf(s.guideShift)) { model.change(s.copy(guideShift = steps[it])) }
        }
        listOf(Kind.LIVE to "Live TV groups", Kind.MOVIE to "Movie groups", Kind.SERIES to "Series groups").forEach { (kind, title) ->
            val hidden = session.arrangement(kind).hidden.size
            SettingRow(title, "Hide groups or change their order.", if (hidden == 0) "" else "$hidden hidden", Modifier.startFocus(back == kind)) {
                session.settingsFocus = kind
                model.open(Screen.Groups(kind))
            }
        }

        Heading(Brand.name)
        SettingRow("Profile PIN", "Asked for when ${session.profile.name} is opened or removed.", if (session.profile.pin.isEmpty()) "Off" else "On") { askPin = true }
        SettingRow("Refresh playlists", model.refreshNote.ifEmpty { "Gets the latest channels, movies and series from your ${if (ownServers) "servers" else "provider, and any new server addresses"}." }, "") { model.refreshPlaylists() }
        SettingRow("Servers and logins",
            if (session.problems.isEmpty()) "Add another ${if (ownServers) "server" else "login"} to this profile. Everything appears in one list." else "Not connected: ${session.profile.logins.filter { it.key in session.problems }.joinToString { it.label }}",
            if (session.sources.size == 1) "1 server" else "${session.sources.size} servers",
        ) { model.open(Screen.Servers) }
        if (ownServers) SettingRow("Stremio add-ons", "Film and series lists and links for Discover.", if (session.addons.size == 1) "1 add-on" else "${session.addons.size} add-ons") { model.open(Screen.Addons) }
        if (IS_PC) SettingRow("Version", "To update, close StreamBox and run the newer installer, or replace its folder. Your logins and favourites are kept.", BuildConfig.VERSION_NAME) { }
        else SettingRow("Open when the device starts", bootNote.ifEmpty { "Goes straight to the last profile used, unless it has a PIN." }, if (s.startOnBoot) "On" else "Off") { toggleBoot() }
        if (!IS_PC && ownServers) SettingRow("Version", "To update, install the newer ${Brand.name} over this one. Your logins and favourites are kept.", BuildConfig.VERSION_NAME) { }
        else if (!IS_PC) SettingRow("Check for updates", model.updateNote.ifEmpty { "You have version ${BuildConfig.VERSION_NAME}." }, "") { model.checkForUpdate() }
        if (!IS_PC) SettingRow("Licence", "Free software under the GNU GPL version 3, without any warranty. It includes FFmpeg, through NextLib. Source code: ${BuildConfig.SOURCE_URL.ifEmpty { "ask whoever gave you this app" }}.", "GPL 3") { }
        if (crash.isNotEmpty()) SettingRow("Last crash", "What went wrong the last time ${Brand.name} closed by itself.", "") { showCrash = true }
        if (!wide) SettingRow("Switch profile", "Signed in as ${session.profile.name}.", "") { model.switchProfile() }
    }

    // Nothing else can be opened meanwhile, because a refresh replaces the whole session.
    if (model.refreshing) AlertDialog(
        onDismissRequest = { model.cancelRefresh() }, containerColor = Panel, shape = RoundedCornerShape(12.dp),
        title = { Text("Refreshing playlists") },
        text = { LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent, trackColor = Raised) },
        confirmButton = { TextButton("Cancel", { model.cancelRefresh() }, Modifier.startFocus()) },
    )

    if (askPin) PinDialog(session.profile, { model.setPin(it); askPin = false }, { askPin = false })

    if (showCrash) AlertDialog(
        onDismissRequest = { showCrash = false }, containerColor = Panel, shape = RoundedCornerShape(12.dp),
        title = { Text("Last crash") },
        text = { Text(crash, Modifier.verticalScroll(rememberScrollState()), color = Ink, fontSize = 11.sp, lineHeight = 14.sp) },
        confirmButton = { TextButton("Close", { showCrash = false }, Modifier.startFocus()) },
        dismissButton = { TextButton("Clear", { crashFile.delete(); crash = ""; showCrash = false }) },
    )

    choice?.let { c ->
        AlertDialog(
            onDismissRequest = { choice = null }, containerColor = Panel, shape = RoundedCornerShape(12.dp),
            title = { Text(c.title) },
            confirmButton = { TextButton("Cancel", { choice = null }) },
            text = {
                LazyColumn(state = rememberLazyListState(maxOf(0, c.current - 2)), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    itemsIndexed(c.labels) { i, label ->
                        TextButton(label, { c.pick(i); choice = null }, Modifier.fillMaxWidth().startFocus(i == c.current), i == c.current)
                    }
                }
            },
        )
    }
}

/** Sets, changes or removes a profile's PIN. The old one is needed first, so nobody else can change it while the profile is open. */
@Composable
private fun PinDialog(profile: Profile, onSave: (String) -> Unit, onClose: () -> Unit) {
    val locked = profile.pin.isNotEmpty()
    var old by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf("") }
    fun save(pin: String) {
        if (locked && old != profile.pin) { problem = "The current PIN isn't right."; old = "" }
        else if (pin.isNotEmpty() && pin.length != 4) problem = "The PIN has to be 4 digits."
        else onSave(pin)
    }
    val submit = { if (new.isEmpty()) problem = "Type a new 4-digit PIN." else save(new) }
    AlertDialog(
        onDismissRequest = onClose, containerColor = Panel, shape = RoundedCornerShape(12.dp),
        title = { Text(if (locked) "Change or remove PIN" else "Set a PIN") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (locked) Field("Current PIN", old, { v -> old = v.filter(Char::isDigit).take(4) }, Modifier.startFocus(), secret = true, digits = true)
                Field("New 4-digit PIN", new, { v -> new = v.filter(Char::isDigit).take(4) }, Modifier.startFocus(!locked), secret = true, digits = true, onDone = submit)
                if (problem.isNotEmpty()) Text(problem, color = Alert)
            }
        },
        confirmButton = { TextButton("Save", submit) },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (locked) TextButton("Remove PIN", { save("") })
                TextButton("Cancel", onClose)
            }
        },
    )
}

// ---------------------------------------------------------------- Hide and reorder groups

@Composable
fun GroupsScreen(session: Session, kind: Kind) {
    Loaded(kind, { session.categories(kind) }) { fromServer ->
        val arrangement = session.arrangement(kind)
        val groups = arrangement.sort(fromServer)
        val list = rememberLazyListState()
        val scope = rememberCoroutineScope()

        fun hide(ids: Set<String>) = session.arrange(kind, arrangement.copy(hidden = ids))
        val lines = session.lines(groups, foldable = false)
        fun reorder(order: List<Category>, moved: String) {
            session.arrange(kind, arrangement.copy(order = order.map { it.id }))
            val to = session.lines(order, foldable = false).indexOfFirst { it.key == moved }
            scope.launch { list.scrollToItem(maxOf(0, to - 3)) } // Keep what moved, and the remote, in view.
        }
        /** Groups only move within their own server. */
        fun move(g: Category, place: (Int) -> Int) {
            val from = groups.indexOf(g)
            val to = place(from)
            if (to != from && groups.getOrNull(to)?.server == g.server) reorder(groups.toMutableList().apply { add(to, removeAt(from)) }, g.id)
        }
        fun moveServerUp(line: GroupLine.Server) {
            val servers = groups.groupBy { it.server }.values.toMutableList()
            val from = servers.indexOfFirst { it.first().server == line.id }
            if (from > 0) reorder(servers.apply { add(from - 1, removeAt(from)) }.flatten(), line.key)
        }

        Column(Modifier.fillMaxSize().padding(horizontal = if (wide) 40.dp else 12.dp, vertical = 16.dp), Arrangement.spacedBy(12.dp)) {
            Text(when (kind) { Kind.LIVE -> "Live TV groups"; Kind.MOVIE -> "Movie groups"; Kind.SERIES -> "Series groups" }, color = Ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text("Hidden groups are also left out of search and All channels.", color = Muted, fontSize = 14.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton("Show all", { hide(emptySet()) }, Modifier.startFocus())
                TextButton("Hide all", { hide(groups.map { it.id }.toSet()) })
                TextButton("Reset order", { session.arrange(kind, arrangement.copy(order = emptyList())) })
            }
            if (groups.isEmpty()) Note("Your provider has nothing in this section.")
            LazyColumn(Modifier.weight(1f), list, PaddingValues(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(lines, key = { it.key }) { line ->
                    if (line is GroupLine.Server) {
                        val ids = groups.filter { it.server == line.id }.map { it.id }.toSet()
                        val allHidden = arrangement.hidden.containsAll(ids)
                        Row(Modifier.fillMaxWidth().padding(top = 12.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                            Text(line.label, Modifier.weight(1f), color = Accent, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            TextButton(if (allHidden) "Show server" else "Hide server", { hide(if (allHidden) arrangement.hidden - ids else arrangement.hidden + ids) })
                            TextButton("Move up", { moveServerUp(line) })
                        }
                        return@items
                    }
                    val g = (line as GroupLine.Group).category
                    val hidden = g.id in arrangement.hidden
                    val name: @Composable (Modifier) -> Unit = {
                        Text(g.name, it, color = if (hidden) Muted.copy(alpha = 0.55f) else Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    val buttons: @Composable () -> Unit = {
                        TextButton(if (hidden) "Show" else "Hide", { hide(if (hidden) arrangement.hidden - g.id else arrangement.hidden + g.id) }, Modifier.widthIn(min = 72.dp))
                        TextButton("Up", { move(g) { it - 1 } })
                        TextButton("Down", { move(g) { it + 1 } })
                        TextButton("Top", { move(g) { groups.indexOfFirst { o -> o.server == g.server } } })
                    }
                    if (wide) Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) { name(Modifier.weight(1f)); buttons() }
                    else Column(Modifier.padding(vertical = 4.dp), Arrangement.spacedBy(4.dp)) { name(Modifier); Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { buttons() } }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Servers and logins

@Composable
fun ServersScreen(model: AppModel, session: Session) {
    var address by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var removing by remember { mutableStateOf<Account?>(null) }
    val ready = user.isNotBlank() && pass.isNotBlank() && (address.isNotBlank() || !ownServers) && !model.busy
    val add = { if (ready) model.addLogin(user, pass, address) }
    val logins = session.profile.logins

    Column(Modifier.widthIn(max = 760.dp).verticalScroll(rememberScrollState()).padding(horizontal = if (wide) 40.dp else 16.dp, vertical = 16.dp), Arrangement.spacedBy(8.dp)) {
        Text("Servers and logins", color = Ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text("Channels, movies and series from every server that is on appear together in ${session.profile.name}.", color = Muted, fontSize = 14.sp)
        logins.forEachIndexed { i, login ->
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(login.label, color = Accent, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    session.problems[login.key]?.let { Text(it, color = Alert, fontSize = 13.sp) }
                }
                if (logins.size > 1) TextButton("Remove login", { removing = login }, Modifier.startFocus(i == 0), enabled = !model.busy)
            }
            session.allSources.filter { it.login == login.key }.forEach { source ->
                val on = source in session.sources
                val only = on && session.sources.size == 1
                SettingRow(source.label, if (only) "At least one server has to stay on." else "", if (on) "On" else "Off") { if (!only) model.useSource(source.id, !on) }
            }
        }
        Heading(if (ownServers) "Add a server" else "Add a login")
        Text(if (ownServers) "You can paste a whole playlist link into the first box." else "${Brand.name} finds which of your servers accept it.", color = Muted, fontSize = 14.sp)
        if (ownServers) ServerField(address, { address = it }, { u, p -> user = u; pass = p }, Modifier.startFocus(logins.size == 1))
        Field("Username", user, { user = it }, Modifier.startFocus(logins.size == 1 && !ownServers))
        Field("Password", pass, { pass = it }, secret = true, onDone = { add() })
        model.error?.let { Text(it, color = Alert) }
        TextButton(if (model.busy) "Checking…" else if (ownServers) "Add server" else "Add login", { add() }, selected = true, enabled = ready)
    }

    removing?.let { login ->
        AlertDialog(
            onDismissRequest = { removing = null }, containerColor = Panel, shape = RoundedCornerShape(12.dp),
            title = { Text("Remove ${login.label}?") },
            text = { Text("Its channels, movies and series will no longer appear in this profile.") },
            confirmButton = { TextButton("Remove", { removing = null; model.removeLogin(login.key) }) },
            dismissButton = { TextButton("Cancel", { removing = null }, Modifier.startFocus()) },
        )
    }
}

// ---------------------------------------------------------------- Add-ons, in the version without a panel

@Composable
fun AddonsScreen(model: AppModel, session: Session) {
    val addons = session.addons.map { it.addon }
    var address by remember(addons.size) { mutableStateOf("") } // Empty again once one is added.
    var removing by remember { mutableStateOf<Addon?>(null) }
    val add = { if (address.isNotBlank()) model.addAddon(address) }

    Column(Modifier.widthIn(max = 760.dp).verticalScroll(rememberScrollState()).padding(horizontal = if (wide) 40.dp else 16.dp, vertical = 16.dp), Arrangement.spacedBy(8.dp)) {
        Text("Stremio add-ons", color = Ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text("Their film and series lists appear in Discover, for every profile. Torrent links are not played.", color = Muted, fontSize = 14.sp)
        addons.forEach { addon ->
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(addon.name, color = Accent, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(hostOf(addon.url), color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) // The rest can hold a private key.
                }
                TextButton("Remove", { removing = addon }, enabled = !model.busy)
            }
        }
        Heading("Add an add-on")
        Text("Paste its address, which usually ends in /manifest.json, or its Stremio install link.", color = Muted, fontSize = 14.sp)
        Field("Add-on address", address, { address = it }, Modifier.startFocus(), onDone = { add() })
        model.error?.let { Text(it, color = Alert) }
        TextButton(if (model.busy) "Checking" else "Add add-on", { add() }, selected = true, enabled = address.isNotBlank() && !model.busy)
    }

    removing?.let { addon ->
        AlertDialog(
            onDismissRequest = { removing = null }, containerColor = Panel, shape = RoundedCornerShape(12.dp),
            title = { Text("Remove ${addon.name}?") },
            text = { Text("Its lists and links will no longer appear in Discover.") },
            confirmButton = { TextButton("Remove", { removing = null; model.removeAddon(addon.id) }) },
            dismissButton = { TextButton("Cancel", { removing = null }, Modifier.startFocus()) },
        )
    }
}

// ---------------------------------------------------------------- Updates

@Composable
fun UpdateDialog(model: AppModel, update: Update) {
    val progress = Updater.progress
    AlertDialog(
        onDismissRequest = { model.dismissUpdate() }, containerColor = Panel, shape = RoundedCornerShape(12.dp),
        title = { Text("${Brand.name} ${update.versionName} is ready") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (progress == null) "You have ${BuildConfig.VERSION_NAME}. $UPDATE_NOTE" else "Downloading…", color = Ink)
                if (progress != null) LinearProgressIndicator({ progress }, Modifier.fillMaxWidth(), color = Accent, trackColor = Raised)
                Updater.error?.let { Text(it, color = Alert) }
            }
        },
        confirmButton = { TextButton(if (Updater.error == null) "Update" else "Try again", { model.installUpdate(update) }, Modifier.startFocus(), enabled = progress == null) },
        dismissButton = { TextButton("Later", { model.dismissUpdate() }) },
    )
}
