package com.streambox.player

import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException

private const val FIND = "FIND"
private const val WATCHING = "WATCHING"

/** Lists from Stremio add-ons. */
@Composable
fun Discover(model: AppModel, session: Session) {
    if (session.addons.isEmpty()) return Note("Add a Stremio add-on to see its films and series here.") { TextButton("Add an add-on", { model.open(Screen.Addons) }) }
    Loaded("addons", { session.manifests() }) { manifests ->
        val catalogs = manifests.values.flatMap { it.catalogs }
        val canSearch = manifests.values.any { it.searches.isNotEmpty() }
        if (catalogs.isEmpty() && !canSearch) return@Loaded Note("Your add-ons have no film or series lists.")
        val watching = session.watching
        var chosen by rememberSaveable { mutableStateOf(if (watching.isNotEmpty()) WATCHING else catalogs.firstOrNull()?.key ?: FIND) }
        var typing by remember { mutableStateOf(false) } // Search was just selected, so the box takes the remote.
        val current = catalogs.firstOrNull { it.key == chosen } ?: catalogs.firstOrNull()
        val showing = when {
            chosen == WATCHING && watching.isNotEmpty() -> WATCHING
            chosen == FIND && canSearch -> FIND
            else -> current?.key ?: FIND
        }
        val lines = listOfNotNull(
            if (watching.isEmpty()) null else GroupLine.Group(Category(WATCHING, "Continue watching")),
            if (canSearch) GroupLine.Group(Category(FIND, "Search add-ons")) else null,
        ) + manifests.flatMap { (client, m) ->
            val id = "addon:${client.addon.id}"
            val open = !session.isFolded(id)
            if (m.catalogs.isEmpty()) emptyList()
            else listOf(GroupLine.Server(id, client.addon.name, open, m.catalogs.size)) +
                if (open) m.catalogs.map { GroupLine.Group(Category(it.key, "${it.name} · ${if (it.type == "movie") "Movies" else "Series"}")) } else emptyList()
        }
        val line: @Composable (GroupLine, Modifier) -> Unit = { l, m ->
            when (l) {
                is GroupLine.Server -> ServerHeading(l, m) { session.fold(l.id) }
                is GroupLine.Group -> CategoryRow(l.category.name, { session.lastKey = null; chosen = l.category.id; typing = chosen == FIND }, m, l.category.id == showing)
            }
        }
        val grid: @Composable () -> Unit = {
            when {
                showing == WATCHING -> PosterGrid(model, session, watching, { Tile(it.title.key, it.title.poster, it.title.name, it.note, it.done) }) { carryOn(model, session, it) }
                showing == FIND || current == null -> FindTitles(model, session, typing)
                else -> CatalogGrid(model, session, current)
            }
        }
        if (wide) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            LazyColumn(Modifier.width(210.dp).fillMaxHeight(), contentPadding = PaddingValues(bottom = 16.dp)) { items(lines, key = { it.key }) { line(it, Modifier.fillMaxWidth()) } }
            Box(Modifier.weight(1f)) { grid() }
        } else Column {
            LazyRow(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) { items(lines, key = { it.key }) { line(it, Modifier) } }
            Box(Modifier.weight(1f)) { grid() }
        }
    }
}

@Composable
private fun CatalogGrid(model: AppModel, session: Session, catalog: Catalog) = Column {
    val genre = session.genres[catalog.key] ?: catalog.genre
    if (catalog.genres.isNotEmpty()) Box(Modifier.padding(start = 8.dp, top = 8.dp)) {
        // Some lists can't be shown without a genre, so those have no "All genres".
        val options = (if (catalog.genre == null) listOf(Option<String?>(null, "All genres")) else emptyList()) + catalog.genres.map { Option<String?>(it, it) }
        DropDown(options, genre) { session.lastKey = null; session.genres[catalog.key] = it }
    }
    val pages = session.pages(catalog.copy(genre = genre))
    // A new list starts at its top.
    key(pages) {
        val scope = rememberCoroutineScope()
        LaunchedEffect(Unit) { if (pages.titles.isEmpty()) pages.more() }
        when {
            pages.titles.isNotEmpty() -> PosterGrid(model, session, pages.titles, { Tile(it.key, it.poster, it.name, seen = session.isWatched(it.key)) }, onEnd = { scope.launch { pages.more() } }) { openTitle(model, session, it) }
            pages.failed -> Note("This add-on isn't answering.") { TextButton("Try again", { pages.failed = false; scope.launch { pages.more() } }) }
            pages.ended -> Note(if (genre == null) "This list is empty." else "Nothing in this genre.")
            else -> Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) { CircularProgressIndicator() }
        }
    }
}

/** Opens the page to carry on from: the film, the episode, or the series on the user's own server. */
private fun carryOn(model: AppModel, session: Session, w: Watching) {
    session.lastKey = w.title.key
    model.open(
        when {
            w.own != null && w.title.kind == Kind.SERIES -> Screen.Info(w.own)
            w.video != null -> { session.lastEpisode = w.video.id; Screen.Episode(w.title, w.video) }
            else -> Screen.About(w.title)
        },
    )
}

/** Buttons at the top of a page for something part-watched. */
private fun LazyListScope.resume(model: AppModel, session: Session, w: Watching?, name: String, focus: Boolean) {
    if (w == null) return
    val play = { restart: Boolean ->
        if (w.own != null) model.open(Screen.Play(listOf(w.own), 0, restart))
        else if (w.link != null) model.open(Screen.Play(listOf(Item(w.title.kind, w.video?.id ?: w.title.id, name, w.title.poster)), 0, restart, link = w.link, title = w.title, video = w.video))
    }
    item { Heading("Continue watching") }
    item {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (w.position > 0) {
                TextButton("Resume at ${length(w.position)}", { play(false) }, Modifier.startFocus(focus), selected = true)
                TextButton("Start over", { play(true) })
            }
            TextButton("Remove", { session.stopWatching(w.title); model.back() })
        }
    }
    if (w.link != null) item { Text("Last played from ${w.link.label}. If that has stopped working, any other link carries on from the same place.", color = Muted, fontSize = 13.sp, lineHeight = 17.sp) }
}

private fun openTitle(model: AppModel, session: Session, title: Title) {
    session.lastKey = title.key
    model.open(Screen.About(title))
}

/** Films and series from every add-on that can search. */
@Composable
private fun FindTitles(model: AppModel, session: Session, typing: Boolean) = Column {
    var query by rememberSaveable { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val first = remember { FocusRequester() }
    // To the best match, not whichever poster is below the middle of the box.
    fun toResults() { try { first.requestFocus() } catch (_: IllegalStateException) { focus.moveFocus(FocusDirection.Down) } }
    Field(
        "Search add-ons for movies and series", query, { session.lastKey = null; query = it },
        Modifier.padding(start = 8.dp, top = 8.dp, end = 16.dp).startFocus(typing).onPreviewKeyEvent { e ->
            (e.key == Key.DirectionDown).also { if (it && e.type == KeyEventType.KeyDown) toResults() }
        },
        onDone = { keyboard?.hide(); toResults() },
    )
    val words = query.trim()
    key(words, attempt) {
        val hits by produceState(session.foundTitles(words)?.let { Result.success(it) }) {
            if (value != null || words.length < 2) return@produceState
            delay(500) // Wait for a pause in the typing.
            value = try { Result.success(session.findTitles(words)) } catch (e: IOException) { Result.failure(e) }
        }
        val found = hits?.getOrNull()
        when {
            words.length < 2 -> Note("Type at least 2 letters.")
            hits == null -> Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) { CircularProgressIndicator() }
            found == null -> Note("Your add-ons aren't answering.") { TextButton("Try again", { attempt++ }) }
            found.isEmpty() -> Note("Nothing matches \"$words\".")
            else -> PosterGrid(model, session, found, { Tile(it.key, it.poster, it.name, listOfNotNull(if (it.type == "movie") "Movie" else "Series", it.year).joinToString(" "), seen = session.isWatched(it.key)) }, first = first) { openTitle(model, session, it) }
        }
    }
}

/** A film or series from an add-on: where it can be played, own servers first. */
@Composable
fun TitleScreen(model: AppModel, session: Session, title: Title) {
    Loaded(title.key, { session.about(title) }) { info ->
        val t = info.title
        val owned by produceState<List<Item>?>(null, t.key) { value = try { session.match(t) } catch (_: IOException) { emptyList() } }
        val seasons = info.videos.map { it.season }.distinct()
        var season by rememberSaveable { mutableIntStateOf(seasons.firstOrNull() ?: 0) }
        // Back from an episode, the remote returns to it.
        val back = remember { info.videos.filter { it.season == season }.indexOfFirst { it.id == session.lastEpisode } }
        // The user's own servers take the remote first, add-ons only if those have nothing. Never once it has been moved.
        val seen = if (t.kind == Kind.MOVIE) session.watching(t) else session.watching.firstOrNull { it.title.key == t.key && it.video != null }
        val resuming = remember { back < 0 && seen != null && (seen.position > 0 || seen.video != null) }
        val claimed = remember { booleanArrayOf(back >= 0 || resuming) }

        val shown = info.videos.filter { it.season == season }
        TitlePage(session, t, t.facts, rememberLazyListState(if (back > 5) back - 1 else 0), {
            if (t.kind == Kind.MOVIE) session.isWatched(t.key).let { on -> WatchedButton(on) { session.markWatched(t, null, !on) } }
            else if (shown.isNotEmpty()) shown.all { session.isWatched(t, it) }.let { on -> WatchedButton(on, "season") { session.markWatched(t, shown, !on) } }
        }) {
            if (t.kind == Kind.MOVIE) resume(model, session, seen, t.name, resuming)
            else seen?.video?.let { v ->
                item { Heading("Continue watching") }
                item {
                    TextButton(if (seen.position > 0) "Resume ${v.number} at ${length(seen.position)}" else "Next: ${v.number}", { session.lastEpisode = v.id; model.open(Screen.Episode(t, v)) }, Modifier.startFocus(resuming), selected = true)
                }
            }
            item { Heading("On your servers") }
            val mine = owned
            when {
                mine == null -> item { Busy("Looking for it on your servers. The first time can take a while.") }
                mine.isEmpty() -> item { Text("Not found on your servers.", color = Muted, fontSize = 14.sp) }
                else -> items(mine, key = { it.key }) { found ->
                    ChoiceRow(model, found.name, listOf(session.label(found), if (t.kind == Kind.SERIES) "All episodes" else "").filter { it.isNotEmpty() }.joinToString("  ·  "), claimed) {
                        // A series opens its own page, which keeps track of episodes.
                        session.openedFrom(t, found)
                        model.open(if (t.kind == Kind.SERIES) Screen.Info(found) else Screen.Play(listOf(found), 0))
                    }
                }
            }
            if (t.kind == Kind.MOVIE) {
                item { Heading("From add-ons") }
                item { LinkList(model, session, t, null, t.name, claimed, owned?.isEmpty() == true) }
            } else if (info.videos.isNotEmpty() && session.hasLinks(t.type, info.videos.first().id)) {
                item { Heading("Episodes from add-ons") }
                item {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(seasons) { s -> TextButton(if (s == 0) "Specials" else "Season $s", { season = s }, selected = s == season) }
                    }
                }
                items(shown, key = { "${it.season}/${it.episode}/${it.id}" }) { v ->
                    // Exactly level with its tick on a TV. If that were any lower, Down would go to it at the foot of the screen.
                    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides if (wide) 0.dp else 48.dp) { Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) { Box(Modifier.weight(1f)) { ChoiceRow(model, "E${v.episode}   ${v.name.ifEmpty { "Episode ${v.episode}" }}", "", claimed, owned?.isEmpty() == true, here = back >= 0 && v.id == session.lastEpisode) {
                        session.lastEpisode = v.id
                        model.open(Screen.Episode(t, v))
                    } }
                    session.isWatched(t, v).let { on -> WatchedToggle(on, (model.settings.rowSize.row + 6).dp) { session.markWatched(t, listOf(v), !on) } } } }
                }
            }
        }
    }
}

/** One episode, laid out like a film: the user's own servers first, then add-on links. */
@Composable
fun EpisodeScreen(model: AppModel, session: Session, title: Title, video: Video) {
    val number = video.number
    val owned by produceState<List<OwnEpisode>?>(null, video.id) { value = try { session.match(title, video) } catch (_: IOException) { emptyList() } }
    LaunchedEffect(title.key) { session.loadEpisodes(title) }
    val part = session.watching(title, video)
    val resuming = remember { part != null && part.position > 0 }
    val claimed = remember { booleanArrayOf(resuming) }
    TitlePage(session, title, listOf(number, video.name).filter { it.isNotEmpty() }.joinToString("  ·  "), mark = {
        session.isWatched(title, video).let { on -> WatchedButton(on) { session.markWatched(title, listOf(video), !on) } }
    }) {
        resume(model, session, part, "${title.name}  ·  $number", resuming)
        item { Heading("On your servers") }
        val mine = owned
        when {
            mine == null -> item { Busy("Looking for it on your servers. The first time can take a while.") }
            mine.isEmpty() -> item { Text("Not found on your servers.", color = Muted, fontSize = 14.sp) }
            else -> items(mine, key = { it.show.key }) { found ->
                val seen = session.progressOf(found.all[found.at])
                ChoiceRow(model, found.show.name, listOf(session.label(found.show), number, if (seen != null) "Resume at ${length(seen.position)}" else "").filter { it.isNotEmpty() }.joinToString("  ·  "), claimed) {
                    session.openedFrom(title, found.show)
                    model.open(Screen.Play(found.all, found.at, series = found.show))
                }
            }
        }
        item { Heading("From add-ons") }
        item { LinkList(model, session, title, video, "${title.name}  ·  $number", claimed, owned?.isEmpty() == true) }
    }
}

/** The film or series on the left, [choices] on the right. One above the other on a phone. */
@Composable
private fun TitlePage(session: Session, t: Title, facts: String, state: LazyListState = rememberLazyListState(), mark: @Composable () -> Unit = {}, choices: LazyListScope.() -> Unit) {
    if (wide) Row(Modifier.fillMaxSize().padding(start = 32.dp, end = 24.dp, top = 24.dp), Arrangement.spacedBy(28.dp)) {
        AboutPane(session, Item(t.kind, t.id, t.name, t.poster), Details(t.plot, facts, t.poster), buttons = mark, star = false) {
            if (t.plot.isNotBlank()) Text(t.plot, Modifier.weight(1f, false), color = Muted, fontSize = 13.sp, lineHeight = 18.sp, overflow = TextOverflow.Ellipsis)
        }
        LazyColumn(Modifier.weight(1f).fillMaxHeight(), state, contentPadding = PaddingValues(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(5.dp), content = choices)
    } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Poster(t.poster, t.name, Modifier.width(110.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(t.name, color = Ink, fontSize = 24.sp, lineHeight = 29.sp, fontWeight = FontWeight.Bold)
                    Text(facts, color = Muted, fontSize = 13.sp)
                }
            }
        }
        if (t.plot.isNotBlank()) item { Text(t.plot, color = Ink, lineHeight = 22.sp) }
        item { mark() }
        choices()
    }
}

@Composable
private fun Busy(text: String) = Row(Modifier.padding(vertical = 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    CircularProgressIndicator(Modifier.size(22.dp))
    Text(text, color = Muted, fontSize = 14.sp)
}

@Composable
private fun LinkList(model: AppModel, session: Session, title: Title, video: Video?, name: String, claimed: BooleanArray, ready: Boolean) {
    val id = video?.id ?: title.id
    val answers by produceState<List<Pair<Addon, Links>>?>(null, id) { value = session.links(title.type, id) }
    val all = answers
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        if (all == null) return@Column Busy("Asking your add-ons.")
        val only = all.firstOrNull { it.first.id == session.linkAddon }
        val shown = if (only == null) all else listOf(only)
        if (all.isNotEmpty()) AddonPicker(all, only?.first) { session.linkAddon = it?.id }
        if (shown.all { it.second.list.isEmpty() }) {
            val who = only?.first?.name
            Text(
                if (shown.any { it.second.torrents > 0 }) "${who ?: "Your add-ons"} only ${if (who == null) "have" else "has"} torrent links for this, which ${Brand.name} doesn't play."
                else "${who ?: "Your add-ons"} ${if (who == null) "have" else "has"} no links for this.",
                color = Muted, fontSize = 14.sp,
            )
        } else shown.forEach { (addon, links) ->
            links.list.forEach { link ->
                // With several add-ons mixed together, say which one each link is from.
                val from = if (only == null && all.size > 1 && link.label != addon.name) addon.name else ""
                ChoiceRow(model, link.label, listOf(from, link.note).filter { it.isNotEmpty() }.joinToString("  ·  "), claimed, ready) { model.open(Screen.Play(listOf(Item(title.kind, id, name, title.poster)), 0, link = link, title = title, video = video)) }
            }
        }
    }
}

/** Drop-down for choosing whose links to show. */
@Composable
private fun AddonPicker(all: List<Pair<Addon, Links>>, chosen: Addon?, onChoose: (Addon?) -> Unit) {
    fun count(links: Int) = if (links == 1) "1 link" else "$links links"
    DropDown(listOf(Option<Addon?>(null, "All add-ons", count(all.sumOf { it.second.list.size }))) + all.map { (a, links) -> Option(a, a.name, count(links.list.size)) }, chosen, onChoose)
}

private class Option<T>(val value: T, val name: String, val note: String = "")

@Composable
private fun <T> DropDown(options: List<Option<T>>, chosen: T, onChoose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.padding(bottom = 4.dp)) {
        TextButton("${options.firstOrNull { it.value == chosen }?.name.orEmpty()}  ▾", { open = true })
        DropdownMenu(open, { open = false }, containerColor = Panel, shape = RoundedCornerShape(10.dp)) {
            options.forEach { o ->
                Press({ open = false; onChoose(o.value) }, Modifier.padding(horizontal = 6.dp, vertical = 2.dp).width(300.dp).startFocus(o.value == chosen), o.value == chosen) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        Text(o.name, Modifier.weight(1f), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (o.note.isNotEmpty()) Text(o.note, color = soft, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun ChoiceRow(model: AppModel, name: String, note: String, claimed: BooleanArray, ready: Boolean = true, here: Boolean = false, onClick: () -> Unit) {
    val rows = model.settings.rowSize
    val first = remember(ready) { ready && !claimed[0].also { claimed[0] = true } }
    Press(onClick, Modifier.fillMaxWidth().onFocusChanged { if (it.hasFocus) claimed[0] = true }.startFocus(first || here)) {
        Row(Modifier.heightIn(min = (rows.row + 6).dp).padding(horizontal = 12.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Column {
                Text(name, fontSize = (rows.text + 1).sp, lineHeight = (rows.text + 5).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (note.isNotEmpty()) Text(note, color = soft, fontSize = 12.sp, lineHeight = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
