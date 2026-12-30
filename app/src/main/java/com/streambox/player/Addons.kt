package com.streambox.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.URLEncoder
import java.text.Normalizer

/** A Stremio add-on, from the panel or added in the app. [url] is its manifest address. */
data class Addon(val id: String, val name: String, val url: String)

/** One list an add-on offers. [genre] is the one asked for, filled in from the start when the add-on insists on one. */
data class Catalog(
    val addon: String, val type: String, val id: String, val name: String, val genre: String?, val pages: Boolean,
    val genres: List<String> = emptyList(),
) {
    val key get() = "$addon/$type/$id"
}

/** What an add-on can do. [searches] are the lists that accept a search. Empty prefixes mean it accepts any id. */
class Manifest(val catalogs: List<Catalog>, val searches: List<Catalog>, private val resources: Map<String, Pair<Set<String>, List<String>>>, val name: String = "") {
    /** Whether it has anything this app can show or play. */
    val useful get() = catalogs.isNotEmpty() || searches.isNotEmpty() || resources["stream"]?.first.orEmpty().any { it in TYPES }
    fun offers(resource: String, type: String, id: String): Boolean {
        val (types, prefixes) = resources[resource] ?: return false
        return type in types && (prefixes.isEmpty() || prefixes.any(id::startsWith))
    }
}

/** A film or series in an add-on's list. [type] is "movie" or "series". */
data class Title(val addon: String, val type: String, val id: String, val name: String, val poster: String, val year: Int?, val facts: String, val plot: String) {
    val key get() = "TITLE:$type/$id"
    val kind get() = if (type == "movie") Kind.MOVIE else Kind.SERIES
}

data class Video(val id: String, val name: String, val season: Int, val episode: Int, val released: String = "") {
    val number get() = "S$season E$episode"
}

/**
 * Something started from Discover. Either [own], a film or series on the user's servers whose place is kept with the
 * rest of their progress, or an add-on [link]. Position 0 is an episode that comes next. [note] is its number.
 */
data class Watching(val title: Title, val own: Item? = null, val video: Video? = null, val link: Link? = null, val position: Long = 0, val duration: Long = 0, val note: String? = null) {
    val done get() = if (duration > 0) position.toFloat() / duration else 0f
}
data class OwnEpisode(val show: Item, val all: List<Item>, val at: Int)
data class TitleInfo(val title: Title, val videos: List<Video>)

/** A web address that can be played directly. An add-on gives links to the same source for different episodes the same [group]. */
data class Link(val url: String, val label: String, val note: String, val headers: Map<String, String> = emptyMap(), val addon: String? = null, val group: String? = null)

/** The link among [all] that carries on with the source of [last], or null if there is no telling. */
internal fun sameSource(last: Link, all: List<Link>): Link? {
    val own = all.filter { last.addon == null || it.addon == last.addon }
    return own.firstOrNull { last.group != null && it.group == last.group } ?: own.firstOrNull { it.label == last.label }
}
data class Links(val list: List<Link>, val torrents: Int)

private val TYPES = setOf("movie", "series")
private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.asString.orEmpty().trim()
private fun JsonObject.list(key: String): List<JsonElement> = (get(key) as? JsonArray)?.toList().orEmpty()
private fun JsonObject.texts(key: String) = list(key).mapNotNull { (it as? JsonPrimitive)?.asString }
private fun JsonObject.objects(key: String) = list(key).filterIsInstance<JsonObject>()
private fun oneLine(text: String) = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.joinToString("  ·  ")

/** An add-on's manifest address, or null. Accepts Stremio's own install links and an add-on's settings page. */
internal fun addonAddress(text: String): String? {
    val clean = text.trim().replace(Regex("^stremio://", RegexOption.IGNORE_CASE), "https://")
    val u = (if ("://" in clean) clean else "https://$clean").toHttpUrlOrNull() ?: return null
    val path = u.encodedPath.replace(Regex("/(manifest\\.json|configure)?/*$", RegexOption.IGNORE_CASE), "")
    return u.newBuilder().encodedPath("$path/manifest.json").query(null).fragment(null).build().toString()
}

/** Speaks the Stremio add-on protocol. */
class AddonClient(private val http: OkHttpClient, val addon: Addon) {
    private val base = addon.url.removeSuffix("/manifest.json")

    private suspend fun fetch(vararg path: String): JsonObject {
        val url = base.toHttpUrlOrNull()?.newBuilder() ?: throw IOException("Bad add-on address")
        path.forEach { url.addEncodedPathSegment(it) }
        return http.json(url.build()) { JsonParser.parseReader(it) as? JsonObject ?: throw IOException("Unexpected answer from add-on") }
    }

    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    suspend fun manifest(): Manifest {
        val m = fetch("manifest.json")
        val types = m.texts("types").toSet()
        val prefixes = m.texts("idPrefixes")
        val resources = m.list("resources").mapNotNull { r ->
            when (r) {
                is JsonPrimitive -> r.asString to (types to prefixes)
                is JsonObject -> r.text("name") to (r.texts("types").toSet().ifEmpty { types } to if (r.has("idPrefixes")) r.texts("idPrefixes") else prefixes)
                else -> null
            }
        }.toMap()
        val searches = ArrayList<Catalog>()
        val catalogs = m.objects("catalogs").mapNotNull { c ->
            val extra = c.objects("extra")
            // Older add-ons use two lists of names instead.
            val required = extra.filter { it.text("isRequired") == "true" }.map { it.text("name") }.ifEmpty { c.texts("extraRequired") }
            val genres = extra.firstOrNull { it.text("name") == "genre" }?.texts("options").orEmpty().ifEmpty { c.texts("genres") }
            if (c.text("type") !in TYPES) return@mapNotNull null
            val catalog = Catalog(
                addon.id, c.text("type"), c.text("id"), c.text("name").ifEmpty { "Catalogue" }, if ("genre" in required) genres.firstOrNull() else null,
                extra.any { it.text("name") == "skip" } || "skip" in c.texts("extraSupported"),
                genres.filter { it.isNotBlank() }.distinct(),
            )
            if (required.all { it == "search" } && (extra.any { it.text("name") == "search" } || "search" in c.texts("extraSupported") + required)) searches += catalog
            catalog.takeIf { required.all { it == "genre" } && ("genre" !in required || genres.isNotEmpty()) }
        }
        return Manifest(catalogs.distinctBy { it.key }, searches.distinctBy { it.key }, resources, oneLine(m.text("name")).take(80))
    }

    private fun title(m: JsonObject, type: String): Title? {
        val id = m.text("id")
        val name = m.text("name")
        if (id.isEmpty() || name.isEmpty()) return null
        val released = m.text("releaseInfo").ifEmpty { m.text("year") }
        val rating = m.text("imdbRating").takeIf { (it.toDoubleOrNull() ?: 0.0) > 0 }?.let { "$it / 10" }
        val genres = (m.texts("genres").ifEmpty { m.texts("genre") }).take(3).joinToString(", ")
        return Title(
            addon.id, type, id, name, m.text("poster"), Regex("(19|20)\\d\\d").find(released)?.value?.toInt(),
            listOfNotNull(released, genres, m.text("runtime"), rating).filter { it.isNotEmpty() }.joinToString("  ·  "), m.text("description"),
        )
    }

    suspend fun catalog(c: Catalog, skip: Int, search: String = ""): List<Title> {
        val extra = listOfNotNull(if (search.isEmpty()) null else "search=${encode(search)}", c.genre?.let { "genre=${encode(it)}" }, if (skip > 0) "skip=$skip" else null).joinToString("&")
        val path = if (extra.isEmpty()) arrayOf("catalog", encode(c.type), encode(c.id) + ".json") else arrayOf("catalog", encode(c.type), encode(c.id), "$extra.json")
        return fetch(*path).objects("metas").mapNotNull { title(it, c.type) }
    }

    suspend fun info(type: String, id: String): TitleInfo? {
        val m = fetch("meta", encode(type), encode(id) + ".json").get("meta") as? JsonObject ?: return null
        val videos = m.objects("videos").mapNotNull { v ->
            val season = v.text("season").toDoubleOrNull()?.toInt() ?: return@mapNotNull null
            val episode = v.text("episode").ifEmpty { v.text("number") }.toDoubleOrNull()?.toInt() ?: return@mapNotNull null
            Video(v.text("id"), v.text("title").ifEmpty { v.text("name") }, season, episode, v.text("released"))
        }
        return title(m, type)?.let { TitleInfo(it, videos.sortedWith(compareBy({ v -> if (v.season == 0) Int.MAX_VALUE else v.season }, { v -> v.episode }))) }
    }

    /** Only plain web links. Torrents, web pages and YouTube videos aren't something the player can open. */
    suspend fun links(type: String, id: String): Links {
        var torrents = 0
        val list = fetch("stream", encode(type), encode(id) + ".json").objects("streams").mapNotNull { s ->
            if (s.has("infoHash")) torrents++
            val url = s.text("url")
            if (url.toHttpUrlOrNull() == null) return@mapNotNull null
            val hints = s.get("behaviorHints") as? JsonObject
            val headers = (hints?.get("proxyHeaders") as? JsonObject)?.get("request") as? JsonObject
            Link(
                url, oneLine(s.text("name")).ifEmpty { addon.name }, oneLine(s.text("title").ifEmpty { s.text("description") }),
                headers?.entrySet()?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.let { k to it.asString } }?.toMap().orEmpty(),
                addon.id, hints?.text("bingeGroup")?.ifEmpty { null },
            )
        }
        return Links(list, torrents)
    }
}

/** A list that loads further pages as it is scrolled. Kept in the session, so coming back finds it as it was. */
class CatalogPages(private val client: AddonClient, private val catalog: Catalog) {
    val titles = mutableStateListOf<Title>()
    var ended by mutableStateOf(false); private set
    var failed by mutableStateOf(false)
    private var skip = 0
    private var busy = false

    suspend fun more() {
        if (busy || ended) return
        busy = true
        try {
            val page = client.catalog(catalog, skip)
            skip += page.size
            val known = titles.mapTo(HashSet()) { it.key }
            val fresh = page.filter { known.add(it.key) }
            titles += fresh
            ended = !catalog.pages || fresh.isEmpty()
        } catch (e: IOException) { failed = true } finally { busy = false }
    }
}

// ---------------------------------------------------------------- Finding a title on the user's own servers

private val QUALITY = setOf("4k", "uhd", "hdr", "hdr10", "fhd", "hd", "sd", "1080p", "2160p", "720p", "hevc", "h265", "x265", "multi", "3d")
private val PREFIX = Regex("^\\s*[\\[(|]?\\s*[A-Z0-9+]{2,5}\\s*[\\])|:\\-]+\\s*") // "EN - ", "|UK| ", "[4K] "
private val YEAR = Regex("[\\[(\\-\\s]*\\b(19\\d\\d|20[0-3]\\d)\\b[\\])]?\\s*$")
private val MARKS = Regex("\\p{Mn}+")
private val BRACKETS = Regex("\\[[^\\]]*]|\\([^)]*\\)|\\|[^|]*\\|")
private val OTHER = Regex("[^\\p{L}\\p{N}]+")

/** A title reduced to plain lower-case words. */
internal fun plainTitle(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").lowercase()
    .replace("&", " and ").replace("'", "").replace("’", "").split(OTHER).filter { it.isNotEmpty() && it !in QUALITY }.joinToString(" ")

/** What to search for to find a show a provider calls [name]: as it is without year and tags, then without what may be a language in front. */
internal fun searchNames(name: String): List<String> {
    var bare = name
    repeat(3) { bare = bare.replaceFirst(PREFIX, "") }
    return listOf(name, bare).map { it.replace(BRACKETS, " ").replace(YEAR, "").replace(Regex("\\s+"), " ").trim() }.filter { it.isNotEmpty() }.distinct()
}

/** Whether a provider's [name], with its usual tags and year, is the film or series called [wanted] (already plain). */
internal fun sameTitle(name: String, wanted: String, year: Int?): Boolean {
    var bare = name
    repeat(3) { bare = bare.replaceFirst(PREFIX, "") }
    for (form in setOf(name, bare)) {
        if (plainTitle(form) == wanted) return true
        // Drop tags after the year, such as "(2024) [4K]", before looking for it at the end.
        val untagged = form.replace(Regex("\\s*(\\[[^\\]]*]|\\((?!(19|20)\\d\\d\\))[^)]*\\)|\\b(4K|UHD|FHD|HD|HDR|MULTI)\\b)\\s*$", RegexOption.IGNORE_CASE), "")
        val found = YEAR.find(untagged)
        val stripped = (if (found == null) untagged else untagged.removeRange(found.range)).replace(BRACKETS, " ")
        val its = found?.groupValues?.get(1)?.toInt()
        if (plainTitle(stripped) == wanted && (its == null || year == null || Math.abs(its - year) <= 1)) return true
    }
    return false
}
