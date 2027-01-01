package com.streambox.player

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.Locale
import java.text.SimpleDateFormat
import java.util.Date
import java.util.UUID
import java.util.concurrent.TimeUnit

/** A short crash report. Addresses are left out because they contain the login. */
fun describe(e: Throwable): String = "${Brand.name} ${BuildConfig.VERSION_NAME}, ${Date()}\n" +
    generateSequence(e) { it.cause }.take(3).joinToString("\nCaused by ") { "$it\n" + it.stackTrace.take(8).joinToString("\n") }.replace(Regex("https?://[^\\s\"]+"), "[address]")

/** True in the version without a panel, where people type in their own servers and add-ons. Only tests change it. */
internal var ownServers = BuildConfig.OWN_SERVERS

sealed interface Screen {
    data object Profiles : Screen
    data object SignIn : Screen
    data object Home : Screen
    data class Guide(val channel: Item) : Screen
    data class Groups(val kind: Kind) : Screen
    data object Servers : Screen
    data object Addons : Screen
    data class Info(val item: Item) : Screen
    data class About(val title: Title) : Screen
    data class Episode(val title: Title, val video: Video) : Screen
    data class Play(val queue: List<Item>, val index: Int, val restart: Boolean = false, val catchUp: Programme? = null, val series: Item? = null, val link: Link? = null, val title: Title? = null, val video: Video? = null) : Screen
}

enum class Section(val label: String, val icon: Int) {
    SEARCH("Search", R.drawable.ic_search), LIVE("Live TV", R.drawable.ic_tv), MOVIES("Movies", R.drawable.ic_movie),
    SERIES("Series", R.drawable.ic_series), DISCOVER("Discover", R.drawable.ic_discover), FAVOURITES("Favourites", R.drawable.ic_star), SETTINGS("Settings", R.drawable.ic_settings)
}

/** One login on one server. [login] is the key of its [Account]. */
class Source(val id: String, val label: String, val username: String, val api: Xtream, val login: String = username)

/** A line in a group list: a server that can be folded away, or a group. */
sealed interface GroupLine {
    val key: String
    data class Server(val id: String, val label: String, val open: Boolean, val count: Int) : GroupLine { override val key get() = "server:$id" }
    data class Group(val category: Category) : GroupLine { override val key get() = category.id }
}

/** Everything belonging to the signed-in profile. Lists are cached until the profile is closed. */
class Session(profile: Profile, val allSources: List<Source>, /** Logins that failed, by their key. */ val problems: Map<String, String>, private val store: Store, val addons: List<AddonClient> = emptyList()) {
    /** Replaced only when its PIN changes. Anything else about it needs a new session. */
    var profile by mutableStateOf(profile)

    /** Discover only shows when the panel lists add-ons. Without a panel it is where to add them. */
    val sections get() = Section.entries.filter { it != Section.DISCOVER || ownServers || addons.isNotEmpty() }

    /** Servers in use: all that accepted a login, less those turned off. */
    val sources = allSources.filter { it.id !in profile.off.orEmpty() }.ifEmpty { allSources }
    private val byId = sources.associateBy { it.id }

    /** Null when the item's server isn't connected. A lone server also stands in for one the same login used before. */
    private fun source(item: Item) = byId[item.source] ?: sources.singleOrNull()?.takeIf { s -> s.username == item.source?.substringAfter(':') && profile.logins.count { it.username == s.username } == 1 }
    fun api(item: Item): Xtream? = source(item)?.api
    fun api(item: Item, orFail: String): Xtream = api(item) ?: throw IOException(orFail)

    /** The server's name, or nothing when there is only one. */
    fun label(item: Item) = if (sources.size < 2) "" else source(item)?.label.orEmpty()

    // Versions before 1.3 had one server per profile and didn't record it.
    private fun Item.placed() = if (source != null) this else copy(source = "${profile.serverId}:${profile.username}")

    var section by mutableStateOf(Section.LIVE)

    // Items from servers that aren't connected are kept, but not shown.
    private var allFavourites by mutableStateOf(store.favourites(profile.id).map { it.placed() })
    private var allProgress by mutableStateOf(store.progress(profile.id).map { it.copy(item = it.item.placed()) })
    private var allRecent by mutableStateOf(store.recent(profile.id).map { it.placed() })
    init { // Written back now, while the login they came from is still the profile's first.
        if (store.favourites(profile.id).any { it.source == null }) store.setFavourites(profile.id, allFavourites)
        if (store.progress(profile.id).any { it.item.source == null }) store.setProgress(profile.id, allProgress)
        if (store.recent(profile.id).any { it.source == null }) store.setRecent(profile.id, allRecent)
    }
    val favourites by derivedStateOf { allFavourites.filter { api(it) != null } }
    val progress by derivedStateOf { allProgress.filter { api(it.item) != null } }

    /** Channels watched for a few seconds or more, latest first. */
    val recent by derivedStateOf { allRecent.filter { api(it) != null } }

    var last: LastChannel? = store.last(profile.id); private set
    private val arrangements = mutableStateMapOf<Kind, Arrangement>().apply { Kind.entries.forEach { put(it, store.arrangement(profile.id, it)) } }

    /** Set while a group list opened from Settings is showing. */
    var settingsFocus: Kind? = null

    val live = LiveState()

    /** Guide data by channel key, filled in as channels come into view. */
    val schedules = mutableStateMapOf<String, List<Programme>>()

    /** Last item opened, so the remote's focus returns to it. */
    var lastKey: String? = null

    /** The same for an add-on's episodes. */
    var lastEpisode: String? = null

    private val categories = HashMap<Kind, List<Category>>()
    private val items = HashMap<Pair<Kind, String?>, List<Item>>()
    private val nowNext = HashMap<String, List<Programme>>()
    private val guideLimit = Semaphore(3)

    /** Joins what every server returns. Servers that fail are left out, unless they all do; [keep] runs only when none did. */
    private suspend fun <T> merge(load: suspend (Source) -> List<T>, keep: (List<T>) -> Unit): List<T> = coroutineScope {
        val parts = sources.map { s -> async { try { load(s) } catch (e: IOException) { null } } }.awaitAll()
        if (parts.all { it == null }) throw IOException("No server answered")
        parts.filterNotNull().flatten().also { if (null !in parts) keep(it) }
    }

    private var folded by mutableStateOf(store.folded(profile.id))

    fun isFolded(server: String) = server in folded

    fun fold(server: String) {
        folded = if (server in folded) folded - server else folded + server
        store.setFolded(profile.id, folded)
    }

    /** [groups] under a heading for each server, or just the groups when there is one server. */
    fun lines(groups: List<Category>, foldable: Boolean = true): List<GroupLine> = groups.groupBy { it.server }.flatMap { (server, list) ->
        val rows = list.map { GroupLine.Group(it) }
        if (server == null) rows else {
            val open = !foldable || server !in folded
            listOf(GroupLine.Server(server, byId[server]?.label.orEmpty(), open, list.size)) + if (open) rows else emptyList()
        }
    }

    /** A group's name where it stands alone, with its server when there are several. */
    fun title(group: Category) = byId[group.server]?.let { "${it.label} · ${group.name}" } ?: group.name

    /** Groups from every server. */
    suspend fun categories(kind: Kind) = categories[kind] ?: merge(
        { s -> s.api.categories(kind).map { if (sources.size < 2) it else it.copy(server = s.id) } },
    ) { categories[kind] = it }

    suspend fun items(kind: Kind, category: String?): List<Item> = items[kind to category] ?: if (category == null) {
        merge({ it.api.items(kind, null) }) { items[kind to null] = it }
    } else {
        // Usernames can contain anything, so take the longest id that fits.
        val source = sources.filter { category.startsWith("${it.id}/") }.maxByOrNull { it.id.length } ?: throw IOException("Unknown group")
        source.api.items(kind, category).also { items[kind to category] = it }
    }

    /** Current and following programmes, or an empty list when the server has none. */
    private val searchLock = Mutex() // Search and add-on titles both fill these lists.
    private val searchLists = LinkedHashMap<Pair<Kind, Source>, File>()

    /**
     * Saves everything search needs to storage, one line per item. Held in memory, the lists of
     * a large provider can use more than a TV box allows an app.
     */
    suspend fun prepareSearch(kinds: List<Kind> = Kind.entries) = searchLock.withLock {
        if (searchLists.isEmpty()) withContext(Dispatchers.IO) { store.searchDir.deleteRecursively(); store.searchDir.mkdirs() }
        for (kind in kinds) for (source in sources) {
            if (kind to source in searchLists) continue
            val file = File(store.searchDir, "$kind-${sources.indexOf(source)}")
            try {
                withContext(Dispatchers.IO) { file.bufferedWriter() }.use { out -> source.api.eachItem(kind) { out.write(searchLine(it)); out.write("\n") } }
                searchLists[kind to source] = file
            } catch (_: IOException) { } // The rest can still be searched. Tried again next time.
        }
        if (searchLists.keys.none { it.first in kinds }) throw IOException("No server answered")
    }

    /** Up to 60 matches of each kind from each server. */
    suspend fun search(words: String): List<Item> = scan(Kind.entries, 60) { line ->
        val at = line.indexOf(words, ignoreCase = true)
        at >= 0 && at + words.length <= line.indexOf('\t') // The name comes first.
    }

    /** The same film or series on the user's own servers. */
    suspend fun match(title: Title): List<Item> {
        val wanted = plainTitle(title.name)
        if (wanted.isEmpty()) return emptyList()
        // Checking one long word first saves comparing whole titles with every line.
        val word = title.name.split(Regex("[^A-Za-z0-9]+")).maxByOrNull { it.length }.orEmpty()
        prepareSearch(listOf(title.kind))
        return scan(listOf(title.kind), 10) { it.contains(word, true) && sameTitle(it.substringBefore('\t'), wanted, title.year) }
    }

    /** One episode on the user's own servers, each with its whole series so the next one is known. */
    suspend fun match(title: Title, video: Video): List<OwnEpisode> = coroutineScope {
        match(title).map { show ->
            async {
                val all = try { api(show, "Not connected").details(show).seasons.flatMap { it.episodes } } catch (_: IOException) { emptyList() }
                val at = all.indexOfFirst { e -> Regex("\\d+").findAll(e.note.orEmpty()).mapNotNull { it.value.toIntOrNull() }.toList() == listOf(video.season, video.episode) }
                if (at < 0) null else OwnEpisode(show, all, at)
            }
        }.awaitAll().filterNotNull()
    }

    private var manifests: Map<AddonClient, Manifest>? = null
    private val catalogPages = HashMap<String, CatalogPages>()

    /** What each add-on offers, leaving out any that don't answer. */
    suspend fun manifests(): Map<AddonClient, Manifest> = manifests ?: coroutineScope {
        val answers = addons.map { a -> async { try { a to a.manifest() } catch (_: IOException) { null } } }.awaitAll()
        if (answers.all { it == null }) throw IOException("No add-on answered")
        answers.filterNotNull().toMap().also { if (null !in answers) manifests = it }
    }

    /** The genre picked for each list. */
    val genres = mutableStateMapOf<String, String?>()

    private var lastFound: Pair<String, List<Title>>? = null

    /** The last search's results, if it was for these words. */
    fun foundTitles(words: String) = lastFound?.takeIf { it.first == words }?.second

    /** Asks every add-on that can search. The best matches of each list come first. */
    suspend fun findTitles(words: String): List<Title> = foundTitles(words) ?: coroutineScope {
        val answers = manifests().flatMap { (client, m) -> m.searches.map { c -> async { try { client.catalog(c.copy(genre = null), 0, words) } catch (_: IOException) { null } } } }.awaitAll()
        if (answers.all { it == null }) throw IOException("No add-on answered")
        val lists = answers.filterNotNull()
        val found = (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { i -> lists.mapNotNull { it.getOrNull(i) } }.distinctBy { it.key }
        if (null !in answers) lastFound = words to found
        found
    }

    fun pages(catalog: Catalog) = catalogPages.getOrPut("${catalog.key}/${catalog.genre}") { CatalogPages(addons.first { it.addon.id == catalog.addon }, catalog) }

    /** Full details from whichever add-on has them, starting with the one the title came from. */
    suspend fun about(title: Title): TitleInfo {
        for ((client, m) in manifests().entries.sortedByDescending { it.key.addon.id == title.addon }) {
            if (m.offers("meta", title.type, title.id)) try { client.info(title.type, title.id)?.let { videos[title.key] = it.videos; settle(title); return it } } catch (_: IOException) { }
        }
        return TitleInfo(title, emptyList())
    }

    // ---- Continue watching in Discover

    private val videos = HashMap<String, List<Video>>()
    private val opened = HashMap<String, Title>()
    private var allWatching by mutableStateOf(store.watching(profile.id))

    /** Latest first. Things on the user's own servers show where they have got to now, and go once finished. */
    val watching get() = allWatching.mapNotNull { w ->
        if (w.own == null) w else progress.firstOrNull { it.key == w.own.key }?.let { w.copy(position = it.position, duration = it.duration, note = if (it.series == null) null else it.item.note) }
    }

    fun watching(title: Title, video: Video? = null) = watching.firstOrNull { it.title.key == title.key && it.video?.id == video?.id }

    /** Remembers which Discover title [own] was opened from, so it is listed there once some of it has been watched. */
    fun openedFrom(title: Title, own: Item) { opened[own.key] = title }
    fun titleOf(own: Item) = opened[own.key] ?: allWatching.firstOrNull { it.own?.key == own.key }?.title

    private fun setWatching(title: Title, entry: Watching?) {
        allWatching = (listOfNotNull(entry) + allWatching.filter { it.title.key != title.key }).take(50)
        store.setWatching(profile.id, allWatching)
    }

    fun stopWatching(title: Title) = setWatching(title, null)

    /** Makes sure the episode after this one is known by the time it ends. */
    suspend fun loadEpisodes(title: Title) { if (title.key !in videos) try { about(title) } catch (_: IOException) { } }

    /** Specials don't follow the last season, and episodes that aren't out yet don't count. */
    fun nextVideo(title: Title, video: Video): Video? {
        val all = videos[title.key].orEmpty()
        val next = all.getOrNull(all.indexOfFirst { it.id == video.id }.let { if (it < 0) return null else it + 1 }) ?: return null
        return next.takeIf { (it.season != 0 || video.season == 0) && isOut(it) }
    }

    private fun isOut(video: Video) = video.released.take(10) <= SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    /** Keeps the place in an add-on link. Near the end counts as finished, and a series moves on to its next episode. */
    fun saveWatching(title: Title, video: Video?, link: Link, position: Long, duration: Long) {
        if (duration <= 0 || position < 10_000) return
        if (counts(position, duration)) remember(viewed(title))
        if (position <= duration * 95 / 100) return setWatching(title, Watching(title, null, video, link, position, duration, video?.number))
        setSeen(listOf(if (video == null) title.key else videoKey(title, video)), true)
        settle(title)
        // Without the episode list there is no telling whether this was the last one.
        val next = if (video != null && title.key !in videos) video else video?.let { nextVideo(title, it) }
        setWatching(title, next?.let { Watching(title, video = it, note = it.number) })
    }

    fun hasLinks(type: String, id: String) = manifests.orEmpty().values.any { it.offers("stream", type, id) }

    /** The add-on whose links are shown, or null for all of them. Kept from one title to the next. */
    var linkAddon by mutableStateOf<String?>(null)

    /** Where to play [video] from after watching the episode before it from [last]. */
    suspend fun nextLink(title: Title, video: Video, last: Link): Link? = sameSource(last, links(title.type, video.id).flatMap { it.second.list })

    /** What every add-on that can be asked about this title answered. */
    suspend fun links(type: String, id: String): List<Pair<Addon, Links>> = coroutineScope {
        val known = try { manifests() } catch (_: IOException) { emptyMap() }
        known.filter { it.value.offers("stream", type, id) }.keys
            .map { async { it.addon to try { it.links(type, id) } catch (_: IOException) { Links(emptyList(), 0) } } }.awaitAll()
    }

    private suspend fun scan(kinds: List<Kind>, limit: Int, wanted: (String) -> Boolean): List<Item> = withContext(Dispatchers.IO) {
        val found = ArrayList<Item>()
        for ((key, file) in searchLists.toList().filter { it.first.first in kinds }.sortedBy { it.first.first }) {
            val hidden = arrangement(key.first).hidden
            var count = 0
            var read = 0
            try {
                file.bufferedReader().use { lines ->
                    while (count < limit) {
                        val line = lines.readLine() ?: break
                        if (read++ % 500 == 0) ensureActive() // The user typed another letter.
                        if (!wanted(line)) continue
                        val item = searchItem(line, key.first, key.second.id) ?: continue
                        if (item.category !in hidden) { found += item; count++ }
                    }
                }
            } catch (_: IOException) { searchLists.remove(key) } // Android cleared the cache; made again next time.
        }
        found
    }

    suspend fun nowNext(channel: Item): List<Programme> {
        val now = System.currentTimeMillis() / 1000
        nowNext[channel.key]?.let { if (it.isEmpty() || it.first().stop > now) return it }
        return guideLimit.withPermit {
            try {
                api(channel, "Not connected").guide(channel.id, false).filter { it.stop > now }.also { nowNext[channel.key] = it }
            } catch (e: IOException) { emptyList() }
        }
    }

    fun shiftGuide(minutes: Int) {
        if (allSources.all { it.api.guideShift == minutes }) return
        allSources.forEach { it.api.guideShift = minutes }
        schedules.clear()
        nowNext.clear()
    }

    fun arrangement(kind: Kind) = arrangements.getValue(kind)
    fun arrange(kind: Kind, value: Arrangement) { arrangements[kind] = value; store.setArrangement(profile.id, kind, value) }

    fun watched(channel: Item) {
        if (allRecent.firstOrNull()?.key == channel.key) return
        allRecent = (listOf(channel) + allRecent.filter { it.key != channel.key }).take(30)
        store.setRecent(profile.id, allRecent)
    }

    fun leftOffAt(group: String, channel: Item) { LastChannel(group, channel).let { if (it != last) { last = it; store.setLast(profile.id, it) } } }

    suspend fun loadSchedule(channel: Item) {
        val now = System.currentTimeMillis() / 1000
        val api = api(channel) ?: return
        schedules[channel.key]?.let { if (it.isEmpty() || it.last().stop > now) return }
        guideLimit.withPermit {
            try {
                // Programmes that ended in the last half hour still show at the left of the guide.
                val all = api.guide(channel.id, true).filter { it.stop > now - 1800 }
                schedules[channel.key] = if (all.any { it.stop > now }) all else api.guide(channel.id, false, 20).filter { it.stop > now }
            } catch (_: IOException) { } // Tried again when the channel next comes into view.
        }
    }

    // ---- Reminders

    private var allReminders by mutableStateOf(store.reminders(profile.id).filter { it.stop > System.currentTimeMillis() / 1000 })
    val reminders get() = allReminders

    fun isReminded(channel: Item, p: Programme) = allReminders.any { it.channel.key == channel.key && it.start == p.start }

    fun toggleReminder(channel: Item, p: Programme) = setReminders(
        if (isReminded(channel, p)) allReminders.filter { it.channel.key != channel.key || it.start != p.start }
        else (allReminders + Reminder(channel, p.title, p.start, p.stop)).sortedBy { it.start },
    )

    fun forget(reminder: Reminder) = setReminders(allReminders - reminder)
    private fun setReminders(all: List<Reminder>) { allReminders = all; store.setReminders(profile.id, all) }

    fun isFavourite(item: Item) = allFavourites.any { it.key == item.key }

    fun toggleFavourite(item: Item) {
        allFavourites = if (isFavourite(item)) allFavourites.filter { it.key != item.key } else allFavourites + item
        store.setFavourites(profile.id, allFavourites)
    }

    fun progressOf(item: Item) = progress.firstOrNull { it.item.key == item.key && it.position > 0 }

    /** What to carry on with, latest first: films, or one episode of each series. */
    fun continuing(kind: Kind) = progress.filter { it.item.kind == kind }.distinctBy { it.key }

    fun stopContinuing(entry: Progress) {
        allProgress = allProgress.filter { it.key != entry.key }
        store.setProgress(profile.id, allProgress)
    }

    // ---- Because you watched

    /** Latest first. Starts from what was part-watched before version 1.37, which didn't keep this. */
    var history by mutableStateOf(store.history(profile.id) ?: (
        allWatching.filter { it.own == null && (it.position == 0L || counts(it.position, it.duration)) }.map { viewed(it.title) } +
            allProgress.filter { it.position == 0L || counts(it.position, it.duration) }.mapNotNull { viewed(it.item, it.series) }
        ).distinctBy { it.key }.take(HISTORY)); private set

    /** The rows made from it, kept so that coming back to Discover finds them there. */
    var because by mutableStateOf<List<Because>>(emptyList())

    private fun viewed(title: Title) = Viewed(title.key, title.kind, title.name, title.id, title.year)
    private fun viewed(item: Item, series: Item?): Viewed? {
        titleOf(series ?: item)?.let { return viewed(it) }
        val own = series ?: item.takeIf { it.kind == Kind.MOVIE } ?: return null
        return Viewed(own.key, own.kind, own.name)
    }

    /** More than a look: five minutes, or half of something short. */
    private fun counts(position: Long, duration: Long) = position >= minOf(300_000, duration / 2)

    private fun remember(v: Viewed?, on: Boolean = true) {
        if (v == null || (on && history.firstOrNull() == v) || (!on && history.none { it.key == v.key })) return
        history = ((if (on) listOf(v) else emptyList()) + history.filter { it.key != v.key }).take(HISTORY)
        store.setHistory(profile.id, history)
    }

    // ---- Watched

    private var seen by mutableStateOf<Set<String>>(LinkedHashSet(store.watched(profile.id)))

    /** [key] is that of a film, a series, an episode or a [Title]. A series counts once all its episodes do. */
    fun isWatched(key: String) = key in seen
    fun isWatched(title: Title, video: Video) = videoKey(title, video) in seen

    private fun setSeen(keys: Collection<String>, on: Boolean) {
        val now = if (on) seen + keys else seen - keys.toSet()
        if (now.size == seen.size) return
        seen = if (now.size > 10_000) now.drop(now.size - 10_000).toSet() else now
        store.setWatched(profile.id, seen)
    }

    /** By number where there is one, so that an episode is the same one whichever add-on or server it came from. */
    private fun videoKey(title: Title, video: Video) = "${title.key} ${if (video.episode > 0) video.number else video.id}"

    /** What [item] is called in Discover, if it was opened from there. */
    private fun twin(item: Item, series: Item?): String? {
        val title = titleOf(series ?: item) ?: return null
        if (title.kind == Kind.MOVIE) return title.key
        val (s, e) = Regex("\\d+").findAll(item.note.orEmpty()).mapNotNull { it.value.toIntOrNull() }.toList().takeIf { it.size == 2 } ?: return null
        return videoKey(title, Video("", "", s, e))
    }

    private fun settle(key: String, episodes: List<String>) = setSeen(listOf(key), episodes.isNotEmpty() && episodes.all { it in seen })

    /** Works out again whether a series is watched. Specials don't matter, and a new episode makes it unwatched. */
    fun settle(series: Item, all: List<Item>) = settle(series.key, all.filter { !it.note.orEmpty().startsWith("S0 ") }.ifEmpty { all }.map { it.key })

    private fun settle(title: Title) {
        val all = videos[title.key]?.filter(::isOut)
        if (!all.isNullOrEmpty()) settle(title.key, all.filter { it.season != 0 }.ifEmpty { all }.map { videoKey(title, it) })
    }

    /** Marks a film, or episodes out of [all] of a series. Continue watching moves on past what is marked. */
    fun markWatched(items: List<Item>, on: Boolean, series: Item? = null, all: List<Item> = emptyList()) {
        if (items.isEmpty()) return
        remember(viewed(items.first(), series), on)
        setSeen(items.map { it.key } + items.mapNotNull { twin(it, series) }, on)
        if (series != null) settle(series, all)
        titleOf(series ?: items.first())?.let { settle(it) }
        val keys = items.map { it.key }.toSet()
        if (!on || allProgress.none { it.item.key in keys }) return
        val current = series?.let { s -> allProgress.firstOrNull { it.key == s.key } }?.item?.key
        val rest = allProgress.filter { it.item.key !in keys }
        allProgress = if (series == null || current !in keys) rest
            else moveOn(series, all.drop(all.indexOfFirst { it.key == current } + 1).firstOrNull { it.key !in seen }, rest)
        store.setProgress(profile.id, allProgress)
    }

    /** The same for a film from an add-on, or for episodes of a series from one. */
    fun markWatched(title: Title, episodes: List<Video>?, on: Boolean) {
        remember(viewed(title), on)
        setSeen(episodes?.map { videoKey(title, it) } ?: listOf(title.key), on)
        if (episodes != null) settle(title)
        val now = allWatching.firstOrNull { it.title.key == title.key && it.own == null }
        if (!on || now == null) return
        if (episodes == null) return stopWatching(title)
        if (now.video == null || episodes.none { it.id == now.video.id }) return
        var next = nextVideo(title, now.video)
        while (next != null && isWatched(title, next)) next = nextVideo(title, next)
        setWatching(title, next?.let { Watching(title, video = it, note = it.number) })
    }

    /** [rest] with [next] as the episode to carry on with, or without the series when there is none. */
    private fun moveOn(series: Item, next: Item?, rest: List<Progress>): List<Progress> {
        if (next == null) return rest.filter { it.key != series.key }
        val begun = rest.firstOrNull { it.item.key == next.key }
        return listOf(Progress(next, begun?.position ?: 0, begun?.duration ?: 0, series)) + rest.filter { it.item.key != next.key }
    }

    /** Near the end counts as finished, and the series moves on to [next]. [all] is the whole series, if known. */
    fun saveProgress(item: Item, position: Long, duration: Long, series: Item? = null, next: Item? = null, all: List<Item> = emptyList()) {
        if (duration <= 0 || position < 10_000) return
        if (counts(position, duration)) remember(viewed(item, series))
        if (position > duration * 95 / 100) {
            setSeen(listOfNotNull(item.key, twin(item, series)), true)
            if (series != null && all.size > 1) settle(series, all) // A single one may be all that could be loaded.
            titleOf(series ?: item)?.let { settle(it) }
        }
        val rest = allProgress.filter { it.item.key != item.key }
        allProgress = when {
            position <= duration * 95 / 100 -> listOf(Progress(item, position, duration, series)) + rest
            series == null -> rest
            else -> moveOn(series, next, rest)
        }.take(100)
        store.setProgress(profile.id, allProgress)
        val own = series ?: item
        val title = opened[own.key] ?: allWatching.firstOrNull { it.own?.key == own.key }?.title ?: return
        if (progress.any { it.key == own.key }) setWatching(title, Watching(title, own))
    }
}

private const val HISTORY = 30

private fun clean(text: String) = text.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
internal fun searchLine(i: Item) = listOf(i.name, i.id, i.icon, i.ext, if (i.archive) "1" else "", i.category.orEmpty()).joinToString("\t", transform = ::clean)
internal fun searchItem(line: String, kind: Kind, source: String): Item? {
    val f = line.split('\t')
    return if (f.size != 6) null else Item(kind, f[1], f[0], f[2], f[3], f[4] == "1", f[5].ifEmpty { null }, source)
}

class AppModel(private val app: StreamBoxApp) : ViewModel() {
    private val http = app.http
    private val store = app.store

    var profiles by mutableStateOf(store.profiles); private set
    val stack = mutableStateListOf<Screen>(if (profiles.isEmpty()) Screen.SignIn else Screen.Profiles)
    var session by mutableStateOf<Session?>(null); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null)
    var message by mutableStateOf(store.panel?.message.orEmpty()); private set
    var settings by mutableStateOf(store.settings); private set
    var update by mutableStateOf<Update?>(null); private set
    var updateNote by mutableStateOf(""); private set
    var refreshing by mutableStateOf(false); private set
    var refreshNote by mutableStateOf(""); private set
    private var job: Job? = null
    private var updateJob: Job? = null
    private var panelUrl = ""

    /** For signing in, where one dead server shouldn't hold up the rest. */
    private val quickHttp = http.newBuilder().connectTimeout(5, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).build()
    private var declined = 0 // Build the user said "Later" to since the app opened.

    init {
        viewModelScope.launch(Dispatchers.IO) { LivePause.folder(app.cacheDir).deleteRecursively() } // Left behind if the app was ended while live TV was paused.
        scheduleReminders(app, store)
        if (!ownServers) viewModelScope.launch { try { servers() } catch (_: IOException) { } }
    }

    fun open(screen: Screen) { error = null; stack.add(screen) }

    /** Switches to [channel] in Live TV, from wherever the user is. */
    fun watch(channel: Item) {
        val live = session?.live ?: return
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        session?.section = Section.LIVE
        live.channel = channel
        live.wanted = channel
        live.cursor = 0
        live.full = true
    }

    private val introDb = IntroDb(quickHttp)
    val recommendations = Recommendations(quickHttp)

    /** What can be passed over in the episode [item]. Nothing is looked up when the setting is off. */
    suspend fun skips(play: Screen.Play, item: Item): List<Skip> {
        if (settings.skipMode == SkipMode.OFF || item.kind != Kind.SERIES || play.catchUp != null) return emptyList()
        val title = play.title ?: play.series?.let { session?.titleOf(it) }
        val (season, episode) = play.video?.let { listOf(it.season, it.episode) } ?: Regex("\\d+").findAll(item.note.orEmpty()).mapNotNull { it.value.toIntOrNull() }.toList().takeIf { it.size == 2 } ?: return emptyList()
        return introDb.skips(title?.id, title?.name ?: play.series?.name, season, episode, play.series?.key ?: title?.key) { play.series?.let { session?.api(it)?.details(it)?.tmdb } }
    }

    /** Swaps an episode that has ended, and the page it was opened from, for the next one's page, and plays it if there is a [link]. */
    fun openNext(title: Title, video: Video, link: Link? = null) {
        if (stack.last() is Screen.Play) stack.removeAt(stack.lastIndex)
        if (stack.last() is Screen.Episode) stack.removeAt(stack.lastIndex)
        session?.lastEpisode = video.id
        open(Screen.Episode(title, video))
        if (link != null) open(Screen.Play(listOf(Item(title.kind, video.id, "${title.name}  ·  ${video.number}", title.poster)), 0, link = link, title = title, video = video))
    }

    /** Returns false when there is nothing to go back to and the app should close. */
    fun back(): Boolean {
        job?.cancel(); busy = false; error = null
        if (stack.size > 1) { stack.removeAt(stack.lastIndex); return true }
        return false
    }

    fun change(value: Settings) {
        settings = value
        store.settings = value
        session?.shiftGuide(value.guideShift)
    }

    fun checkForUpdate() {
        if (updateJob?.isActive == true) return
        updateNote = "Checking…"
        declined = 0
        updateJob = viewModelScope.launch {
            updateNote = try {
                refresh()
                if (update == null) "Version ${BuildConfig.VERSION_NAME} is the latest." else ""
            } catch (e: IOException) { "Can't reach the ${Brand.name} service right now." }
        }
    }

    fun installUpdate(target: Update) {
        if (updateJob?.isActive == true) return
        Updater.error = null
        Updater.progress = 0f
        updateJob = viewModelScope.launch {
            try {
                Updater.install(app, http, "$panelUrl${Brand.apk}?v=${target.versionCode}")
            } catch (e: IOException) {
                Updater.error = "The download didn't finish. ${e.message.orEmpty()}"
            } catch (e: SecurityException) {
                Updater.error = "This device doesn't let ${Brand.name} install updates. Install the new version by hand."
            } finally { Updater.progress = null }
        }
    }

    /** Hides the offer until the app is next opened, or the user checks from Settings. */
    fun dismissUpdate() { updateJob?.cancel(); declined = update?.versionCode ?: 0; update = null; Updater.error = null }

    fun switchProfile() {
        session = null
        refreshNote = ""
        error = null
        stack.clear()
        stack.add(Screen.Profiles)
    }

    /** Asks each panel address in the order given to the build, so the main panel wins whenever it answers. */
    private suspend fun refresh(): PanelInfo {
        val urls = Brand.panels.split(',').filter { it.isNotEmpty() }
        val quick = http.newBuilder().connectTimeout(4, TimeUnit.SECONDS).build()
        var problem = IOException("No panel address")
        for (url in urls) {
            val info = try { fetchPanel(quick, url) } catch (e: IOException) { problem = e; continue }
            panelUrl = url
            store.panel = info
            message = info.message
            update = info.update?.takeIf { !IS_PC && it.versionCode > maxOf(Brand.versionCode, declined) }
            return info
        }
        throw problem
    }

    /** Current server list from the panel, or the last known one if the panel is down. */
    private suspend fun servers(): List<Server> {
        if (Brand.panels.isEmpty()) throw IOException("This build has no panel address. Set PANEL_URL and rebuild the app.")
        val info = try {
            refresh()
        } catch (e: IOException) {
            store.panel ?: throw IOException("Can't reach the ${Brand.name} service. Check your internet connection.")
        }
        message = info.message
        return info.servers
    }

    /** Opens the last profile without asking. Used when the app starts with the device, before the network may be up. */
    fun openLast() {
        val profile = profiles.firstOrNull { it.id == store.lastProfile && it.pin.isEmpty() } ?: return
        if (session == null) connect(profile, tries = 6)
    }

    private fun save(profile: Profile) {
        profiles = if (profiles.any { it.id == profile.id }) profiles.map { if (it.id == profile.id) profile else it } else profiles + profile
        store.profiles = profiles
    }

    /** Opens a session, on top of it [page] if one of the settings pages is what changed it. [stay] keeps the section that was open. */
    private fun show(session: Session, page: Screen? = null, stay: Boolean = page != null) {
        val section = this.session?.section
        this.session = session
        stack.clear()
        stack.add(Screen.Home)
        if (stay) session.section = section ?: Section.SETTINGS
        if (page != null) stack.add(page)
    }

    /** Signs in with every login the profile has. It opens if at least one works. [page] and [stay] are as in [show]. */
    private fun connect(profile: Profile, tries: Int = 1, page: Screen? = null, stay: Boolean = page != null) {
        job?.cancel()
        busy = true
        error = null
        job = viewModelScope.launch {
            for (attempt in 1..tries) {
                if (attempt > 1) { error = null; delay(5000) }
                try {
                    val servers = if (ownServers) emptyList() else servers().sortedByDescending { it.id == profile.serverId }
                    if (servers.isEmpty() && !ownServers) throw IOException("No servers are available right now.")
                    val results = coroutineScope { profile.logins.map { async { it to login(quickHttp, if (ownServers) own(it) else servers, it.username, it.password) } }.awaitAll() }
                    val accepted = results.flatMap { (a, r) -> (r as? LoginResult.Ok)?.servers.orEmpty().map { a to it } }
                    if (accepted.isNotEmpty()) {
                        val sources = accepted.map { (a, server) ->
                            val id = "${server.id}:${a.username}"
                            val shared = accepted.count { it.second.id == server.id } > 1
                            Source(id, if (shared) "${server.name} (${a.username})" else server.name, a.username,
                                Xtream(http, server, a.username, a.password, id).also { it.guideShift = this@AppModel.settings.guideShift }, a.key)
                        }.distinctBy { it.id }
                        // The first server a profile used stays recorded, because its older favourites belong to it.
                        val saved = if (profile.serverId.isEmpty()) profile.copy(serverId = accepted.first().second.id) else profile
                        save(saved)
                        store.lastProfile = saved.id
                        show(Session(saved, sources, results.filter { it.second !is LoginResult.Ok }.associate { (a, r) -> a.key to explain(r) }, store, (if (ownServers) store.addons else store.panel?.addons.orEmpty()).map { AddonClient(http, it) }), page, stay)
                        break
                    }
                    val refused = results.map { it.second }.firstOrNull { it is LoginResult.Refused }
                    error = explain(refused ?: LoginResult.Unreachable)
                    if (refused != null) break
                } catch (e: IOException) {
                    error = e.message
                }
            }
            busy = false
        }
    }

    /** The server that was typed in with a login. */
    private fun own(a: Account) = listOfNotNull(a.url?.let { Server(idOf(it), hostOf(it), it) })

    private fun explain(r: LoginResult) = when {
        r !is LoginResult.Refused && ownServers -> "That server isn't answering. Check the address, or try again in a few minutes."
        r !is LoginResult.Refused -> "The TV server isn't answering. Try again in a few minutes."
        r.status.isEmpty() -> "That username or password wasn't accepted."
        else -> "This account can't be used. Status: ${r.status}."
    }

    /** Checks another login and adds it, and every server that accepts it, to the open profile. */
    fun addLogin(username: String, password: String, address: String = "") {
        val profile = session?.profile ?: return
        if (busy) return
        val account = account(username, password, address) ?: return
        busy = true
        error = null
        job = viewModelScope.launch {
            try {
                val r = login(quickHttp, if (ownServers) own(account) else servers(), account.username, account.password)
                if (r is LoginResult.Ok) {
                    // The same login again means a new password.
                    val known = profile.logins.any { it.key == account.key }
                    connect(profile.withLogins(if (known) profile.logins.map { if (it.key == account.key) account else it } else profile.logins + account), page = Screen.Servers)
                    return@launch
                }
                error = explain(r)
            } catch (e: IOException) { error = e.message }
            busy = false
        }
    }

    fun removeLogin(key: String) {
        val profile = session?.profile ?: return
        val rest = profile.logins.filter { it.key != key }
        if (!busy && rest.isNotEmpty()) connect(profile.withLogins(rest), page = Screen.Servers)
    }

    fun useSource(id: String, on: Boolean) {
        val old = session ?: return
        val off = if (on) old.profile.off.orEmpty() - id else old.profile.off.orEmpty() + id
        if (busy || old.allSources.all { it.id in off }) return
        val profile = old.profile.copy(off = off)
        save(profile)
        show(Session(profile, old.allSources, old.problems, store, old.addons), Screen.Servers)
    }

    /** Null, with the reason in [error], if the server address can't be read. */
    private fun account(username: String, password: String, address: String): Account? {
        val url = if (ownServers) ServerLink.read(address)?.url ?: run { error = "That server address doesn't look right. It should be like http://example.com:8080"; return null } else null
        return Account(username.trim(), password.trim(), url)
    }

    /** Checks an add-on's address and adds it for every profile. */
    fun addAddon(address: String) {
        if (busy || session == null) return
        val url = addonAddress(address)
        val known = store.addons
        error = when {
            url == null -> "That add-on address doesn't look right. It usually ends in /manifest.json"
            known.any { it.url == url } -> "That add-on is already here."
            else -> null
        }
        if (url == null || error != null) return
        busy = true
        job = viewModelScope.launch {
            try {
                val addon = Addon(idOf(url), hostOf(url), url)
                val m = AddonClient(quickHttp, addon).manifest()
                when {
                    m.name.isEmpty() -> error = "No add-on answered at that address. Check it and try again."
                    !m.useful -> error = "${m.name} has no film or series lists or links that ${Brand.name} can use."
                    else -> useAddons(known + addon.copy(name = m.name))
                }
            } catch (e: IOException) { error = "No add-on answered at that address. Check it and try again." }
            busy = false
        }
    }

    fun removeAddon(id: String) { if (!busy) useAddons(store.addons.filter { it.id != id }) }

    private fun useAddons(all: List<Addon>) {
        store.addons = all
        val old = session ?: return
        show(Session(old.profile, old.allSources, old.problems, store, all.map { AddonClient(http, it) }), Screen.Addons)
    }

    fun signIn(username: String, password: String, name: String, address: String = "") {
        val a = account(username, password, address) ?: return
        connect(Profile(UUID.randomUUID().toString(), name.ifBlank { username }.trim(), a.username, a.password, "", "", url = a.url))
    }

    /** Locks the open profile with [pin], or unlocks it if that is empty. */
    fun setPin(pin: String) {
        val open = session ?: return
        if (busy) return
        val profile = open.profile.copy(pin = pin)
        save(profile)
        open.profile = profile
    }

    fun openProfile(profile: Profile) { refreshNote = ""; connect(profile) }

    /** Gets the panel's current servers and signs in again, which also drops every list kept so far. If it fails, the open session stays. */
    fun refreshPlaylists() {
        val old = session ?: return
        if (busy) return
        refreshing = true
        refreshNote = ""
        connect(old.profile, stay = true)
        val work = job
        viewModelScope.launch {
            work?.join()
            if (job !== work) return@launch // Cancelled, and something else begun.
            refreshing = false
            val now = session ?: return@launch
            val gone = old.allSources.filter { o -> now.allSources.none { it.id == o.id } }.map { it.label }.distinct()
            refreshNote = when {
                now === old -> error?.let { "Not refreshed. $it" }.orEmpty()
                gone.isNotEmpty() -> "Refreshed, but without ${gone.joinToString()}, which didn't accept the login or didn't answer."
                else -> "Refreshed at ${SimpleDateFormat("HH:mm", Locale.US).format(Date())}."
            }
            error = null
        }
    }

    fun cancelRefresh() { job?.cancel(); busy = false; refreshing = false }

    fun deleteProfile(profile: Profile) {
        profiles = profiles.filter { it.id != profile.id }
        store.profiles = profiles
        store.forget(profile.id)
        if (profiles.isEmpty()) { stack.clear(); stack.add(Screen.SignIn) }
    }
}
