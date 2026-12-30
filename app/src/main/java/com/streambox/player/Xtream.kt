package com.streambox.player

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.Reader
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class Server(val id: String, val name: String, val url: String)
data class Update(val versionCode: Int, val versionName: String)
data class PanelInfo(val message: String, val servers: List<Server>, val update: Update? = null, val addons: List<Addon>? = null)

/** Reads a server address the way people type or paste it: with or without http://, or a whole playlist link, which also holds the login. */
class ServerLink private constructor(val url: String, val username: String, val password: String) {
    companion object {
        fun read(text: String): ServerLink? {
            val clean = text.trim()
            val u = (if ("://" in clean) clean else "http://$clean").toHttpUrlOrNull() ?: return null
            val path = u.encodedPath.replace(Regex("/(player_api|get|xmltv|panel_api)\\.php$", RegexOption.IGNORE_CASE), "").trimEnd('/')
            val url = u.newBuilder().encodedPath(path.ifEmpty { "/" }).query(null).fragment(null).build().toString().trimEnd('/')
            return ServerLink(url, u.queryParameter("username").orEmpty(), u.queryParameter("password").orEmpty())
        }
    }
}

internal fun hostOf(url: String) = url.toHttpUrlOrNull()?.host ?: url

/** An id that stays the same for the same address, without showing it. */
internal fun idOf(url: String) = java.util.UUID.nameUUIDFromBytes(url.toByteArray()).toString()

enum class Kind { LIVE, MOVIE, SERIES }

/** A group. [server] is only set when a profile has more than one. */
data class Category(val id: String, val name: String, val server: String? = null)

/** A channel, movie, series or episode. Episodes use kind SERIES with a non-empty [ext]. */
data class Item(
    val kind: Kind,
    val id: String,
    val name: String,
    val icon: String = "",
    val ext: String = "",
    val archive: Boolean = false,
    val category: String? = null, // Null in lists saved by version 1.1 and earlier.
    /** The server and login this came from. Two servers can use the same [id] for different things. */
    val source: String? = null,
    /** Season and episode, such as "S1 E4". */
    val note: String? = null,
) {
    val key get() = (if (kind == Kind.SERIES && ext.isNotEmpty()) "EPISODE:" else "$kind:") + (if (source == null) id else "$source/$id")
}

data class Programme(
    val title: String,
    val description: String,
    /** Start in the server's own clock, "yyyy-MM-dd HH:mm:ss". Catch-up URLs need this form. */
    val serverStart: String,
    val start: Long,
    val stop: Long,
    val archived: Boolean,
)

data class Season(val number: String, val episodes: List<Item>)
data class Details(
    val plot: String, val facts: String, val image: String, val seasons: List<Season> = emptyList(),
    /** Headings and text, such as the cast. Only what the provider sends. */
    val more: List<Pair<String, String>> = emptyList(),
    /** Its number at themoviedb.org, from providers that send it. */
    val tmdb: String? = null,
)

sealed interface LoginResult {
    data class Ok(val servers: List<Server>) : LoginResult
    data class Refused(val status: String) : LoginResult
    data object Unreachable : LoginResult
}

/** Xtream servers disagree about number/string types, so every value is read as text. */
private fun JsonReader.text(): String = when (peek()) {
    JsonToken.STRING, JsonToken.NUMBER -> nextString()
    JsonToken.BOOLEAN -> if (nextBoolean()) "1" else "0"
    else -> { skipValue(); "" }
}

/** Reads an object's simple values, or only those in [wanted], which saves a lot of memory on big lists. */
private fun JsonReader.flatObject(wanted: Set<String>? = null): Map<String, String> {
    val map = HashMap<String, String>()
    beginObject()
    while (hasNext()) nextName().let { if (wanted == null || it in wanted) map[it] = text() else skipValue() }
    endObject()
    return map
}

/** Reads a list of objects sent either as an array or as an object keyed by index. */
private fun <T> JsonReader.objects(wanted: Set<String>? = null, convert: (Map<String, String>) -> T?): List<T> {
    val out = ArrayList<T>()
    fun one() { if (peek() == JsonToken.BEGIN_OBJECT) convert(flatObject(wanted))?.let(out::add) else skipValue() }
    when (peek()) {
        JsonToken.BEGIN_ARRAY -> { beginArray(); while (hasNext()) one(); endArray() }
        JsonToken.BEGIN_OBJECT -> { beginObject(); while (hasNext()) { nextName(); one() }; endObject() }
        else -> skipValue()
    }
    return out
}

private inline fun JsonReader.fields(onField: (String) -> Unit) {
    if (peek() != JsonToken.BEGIN_OBJECT) { skipValue(); return }
    beginObject()
    while (hasNext()) onField(nextName())
    endObject()
}

private fun decode64(s: String): String {
    val table = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    val clean = s.filterNot { it.isWhitespace() }.trimEnd('=')
    if (clean.isEmpty() || clean.any { it !in table }) return s
    val out = java.io.ByteArrayOutputStream(clean.length)
    var bits = 0
    var count = 0
    for (c in clean) {
        bits = ((bits shl 6) or table.indexOf(c)) and 0xFFFFFF
        count += 6
        if (count >= 8) { count -= 8; out.write((bits shr count) and 0xFF) }
    }
    val text = out.toString("UTF-8")
    return if ('\uFFFD' in text) s else text // Some servers send plain text instead.
}

/** Moves a "yyyy-MM-dd HH:mm:ss" time. It has no time zone, so UTC is used to avoid clock changes. */
private fun shiftClock(text: String, minutes: Int): String {
    if (minutes == 0) return text
    val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    return try { format.format(Date(format.parse(text)!!.time + minutes * 60_000L)) } catch (_: ParseException) { text }
}

private val ITEM_FIELDS = setOf("stream_id", "series_id", "name", "stream_icon", "cover", "container_extension", "tv_archive", "category_id")

internal suspend fun <T> OkHttpClient.json(url: HttpUrl, parse: (JsonReader) -> T): T = runInterruptible(Dispatchers.IO) {
    try {
        newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Server answered ${r.code}")
            val reader: Reader = r.body!!.charStream()
            parse(JsonReader(reader).apply { @Suppress("DEPRECATION") run { isLenient = true } })
        }
    } catch (e: RuntimeException) { // Gson signals wrong shapes with IllegalStateException.
        if (e is CancellationException) throw e
        throw IOException("Unexpected answer from server")
    }
}

suspend fun fetchPanel(http: OkHttpClient, panelUrl: String): PanelInfo {
    val url = "$panelUrl${Brand.api}".toHttpUrlOrNull() ?: throw IOException("Panel address is not set")
    return http.json(url) { r ->
        var message = ""
        var servers = emptyList<Server>()
        var update: Update? = null
        var addons = emptyList<Addon>()
        r.fields { name ->
            when (name) {
                "message" -> message = r.text()
                "servers" -> servers = r.objects { m ->
                    m["url"]?.toHttpUrlOrNull()?.let { Server(m["id"].orEmpty(), m["name"].orEmpty(), m["url"]!!) }
                }
                "addons" -> addons = r.objects { m -> m["url"]?.toHttpUrlOrNull()?.let { Addon(m["id"].orEmpty(), m["name"].orEmpty(), m["url"]!!) } }
                "update" -> if (r.peek() == JsonToken.BEGIN_OBJECT) r.flatObject().let { m ->
                    update = m["versionCode"]?.toIntOrNull()?.let { Update(it, m["versionName"].orEmpty()) }
                } else r.skipValue()
                else -> r.skipValue()
            }
        }
        PanelInfo(message, servers, update, addons.ifEmpty { null })
    }
}

/** Finds every server that accepts a login, in panel order. A refusal is reported in preference to an unreachable server. */
suspend fun login(http: OkHttpClient, servers: List<Server>, user: String, pass: String): LoginResult = coroutineScope {
    val answers = servers.map { server ->
        async { try { Xtream(http, server, user, pass).userInfo() } catch (e: IOException) { emptyMap() } }
    }.awaitAll()
    val accepted = ArrayList<Server>()
    var refused: LoginResult.Refused? = null
    for ((server, info) in servers.zip(answers)) {
        if (info.isEmpty()) continue // Unreachable, or not an Xtream answer, e.g. a block page.
        val status = info["status"].orEmpty()
        if (info["auth"] == "1" && (status.isEmpty() || status.equals("Active", true) || status.equals("Trial", true))) {
            accepted += server
        } else if (refused == null || info["auth"] == "1") refused = LoginResult.Refused(if (info["auth"] == "1") status else "")
    }
    if (accepted.isNotEmpty()) LoginResult.Ok(accepted) else refused ?: LoginResult.Unreachable
}

class Xtream(private val http: OkHttpClient, val server: Server, private val user: String, private val pass: String, private val source: String? = null) {
    /** Category ids are only unique within one server. */
    private fun tag(category: String) = if (source == null) category else "$source/$category"

    /** Minutes to move the guide by, for providers whose guide is on the wrong clock. */
    @Volatile var guideShift = 0

    private val base = server.url.toHttpUrlOrNull() ?: throw IOException("Bad server address")

    private suspend fun <T> call(action: String?, vararg args: Pair<String, String>, parse: (JsonReader) -> T): T {
        val url = base.newBuilder().addPathSegment("player_api.php")
            .addQueryParameter("username", user).addQueryParameter("password", pass)
        if (action != null) url.addQueryParameter("action", action)
        args.forEach { (k, v) -> url.addQueryParameter(k, v) }
        return http.json(url.build(), parse)
    }

    suspend fun userInfo(): Map<String, String> = call(null) { r ->
        var info = emptyMap<String, String>()
        r.fields { if (it == "user_info" && r.peek() == JsonToken.BEGIN_OBJECT) info = r.flatObject() else r.skipValue() }
        info
    }

    suspend fun categories(kind: Kind): List<Category> {
        val action = when (kind) { Kind.LIVE -> "get_live_categories"; Kind.MOVIE -> "get_vod_categories"; Kind.SERIES -> "get_series_categories" }
        return call(action) { r -> r.objects { m -> m["category_id"]?.let { Category(tag(it), m["category_name"].orEmpty()) } } }
    }

    /** All items of [kind], or one category's when [category] is given. */
    suspend fun items(kind: Kind, category: String? = null): List<Item> = ArrayList<Item>().also { list -> eachItem(kind, category) { list += it } }

    /** Hands over items one at a time, so a list of any length can be read without holding it. */
    suspend fun eachItem(kind: Kind, category: String? = null, onItem: (Item) -> Unit) {
        val action = when (kind) { Kind.LIVE -> "get_live_streams"; Kind.MOVIE -> "get_vod_streams"; Kind.SERIES -> "get_series" }
        val args = if (category == null) emptyArray() else arrayOf("category_id" to if (source == null) category else category.removePrefix("$source/"))
        val tags = HashMap<String, String>() // One copy of each category id, not one per item.
        call(action, *args) { r ->
            r.objects<Unit>(ITEM_FIELDS) { m ->
                val id = m[if (kind == Kind.SERIES) "series_id" else "stream_id"]
                if (!id.isNullOrEmpty()) onItem(Item(
                    kind, id, m["name"].orEmpty(),
                    m[if (kind == Kind.SERIES) "cover" else "stream_icon"].orEmpty(),
                    if (kind == Kind.MOVIE) m["container_extension"].orEmpty().ifEmpty { "mp4" } else "",
                    m["tv_archive"] == "1",
                    m["category_id"]?.let { tags.getOrPut(it) { tag(it) } }, source,
                ))
                null
            }
        }
    }

    /** Now and next when [full] is false; otherwise the whole schedule including past programmes. */
    suspend fun guide(channel: String, full: Boolean, limit: Int = 2): List<Programme> {
        val shift = guideShift
        val parse = { r: JsonReader ->
            var list = emptyList<Programme>()
            r.fields { name ->
                if (name != "epg_listings") r.skipValue() else list = r.objects { m ->
                    val start = m["start_timestamp"]?.toLongOrNull()
                    val stop = m["stop_timestamp"]?.toLongOrNull()
                    if (start == null || stop == null) null else Programme(
                        decode64(m["title"].orEmpty()), decode64(m["description"].orEmpty()),
                        shiftClock(m["start"].orEmpty(), shift), start + shift * 60, stop + shift * 60, m["has_archive"] == "1",
                    )
                }
            }
            list.sortedBy { it.start }
        }
        return if (full) call("get_simple_data_table", "stream_id" to channel, parse = parse)
        else call("get_short_epg", "stream_id" to channel, "limit" to "$limit", parse = parse)
    }

    suspend fun details(item: Item): Details {
        val series = item.kind == Kind.SERIES
        return call(if (series) "get_series_info" else "get_vod_info", (if (series) "series_id" else "vod_id") to item.id) { r ->
            var info = emptyMap<String, String>()
            val seasons = ArrayList<Season>()
            fun season(number: String) {
                val eps = ArrayList<Item>()
                fun episode() {
                    var id = ""; var title = ""; var ext = ""; var num = ""; var image = ""
                    r.fields { f ->
                        when (f) {
                            "id" -> id = r.text()
                            "title" -> title = r.text()
                            "episode_num" -> num = r.text()
                            "container_extension" -> ext = r.text()
                            "info" -> if (r.peek() == JsonToken.BEGIN_OBJECT) image = r.flatObject()["movie_image"].orEmpty() else r.skipValue()
                            else -> r.skipValue()
                        }
                    }
                    if (id.isNotEmpty()) eps += Item(Kind.SERIES, id, title.ifEmpty { "Episode $num" }, image.ifEmpty { item.icon }, ext.ifEmpty { "mp4" }, source = item.source, note = "S$number E${num.ifEmpty { "${eps.size + 1}" }}")
                }
                when (r.peek()) {
                    JsonToken.BEGIN_ARRAY -> { r.beginArray(); while (r.hasNext()) episode(); r.endArray() }
                    JsonToken.BEGIN_OBJECT -> r.fields { episode() }
                    else -> r.skipValue()
                }
                if (eps.isNotEmpty()) seasons += Season(number, eps)
            }
            r.fields { name ->
                when (name) {
                    "info" -> if (r.peek() == JsonToken.BEGIN_OBJECT) info = r.flatObject() else r.skipValue()
                    "episodes" -> if (r.peek() == JsonToken.BEGIN_ARRAY) {
                        r.beginArray(); var n = 1; while (r.hasNext()) season("${n++}"); r.endArray()
                    } else r.fields { season(it) }
                    else -> r.skipValue()
                }
            }
            val year = (info["releasedate"] ?: info["releaseDate"]).orEmpty().take(4)
            Details(
                info["plot"].orEmpty().ifEmpty { info["description"].orEmpty() },
                listOf(year, info["genre"].orEmpty(), info["duration"].orEmpty()).filter { it.isNotBlank() }.joinToString("  ·  "),
                (if (series) info["cover"] else info["movie_image"]).orEmpty().ifEmpty { item.icon },
                seasons.sortedBy { it.number.toIntOrNull() ?: Int.MAX_VALUE },
                listOf(
                    "Rating" to info["rating"].orEmpty().let { r -> r.toDoubleOrNull()?.let { if (it > 0) "${"%.1f".format(it)} / 10" else "" } ?: "" },
                    "Director" to info["director"].orEmpty().trim(),
                    "Cast" to info["cast"].orEmpty().ifBlank { info["actors"].orEmpty() }.trim(),
                ).filter { it.second.isNotEmpty() },
                listOf("tmdb_id", "tmdb").firstNotNullOfOrNull { k -> info[k]?.trim()?.takeIf { (it.toIntOrNull() ?: 0) > 0 } },
            )
        }
    }

    private fun stream(vararg parts: String): String =
        base.newBuilder().apply { parts.forEach { addPathSegment(it) } }.build().toString()

    fun liveUrl(id: String, hls: Boolean) = stream("live", user, pass, if (hls) "$id.m3u8" else "$id.ts")
    fun videoUrl(item: Item) = stream(if (item.kind == Kind.MOVIE) "movie" else "series", user, pass, "${item.id}.${item.ext}")

    fun catchUpUrl(channel: String, p: Programme): String {
        val minutes = ((p.stop - p.start + 59) / 60).coerceAtLeast(1)
        val start = p.serverStart.take(16).replace(' ', ':').let { it.take(11) + it.drop(11).replace(':', '-') }
        return stream("timeshift", user, pass, "$minutes", start, "$channel.ts")
    }
}
