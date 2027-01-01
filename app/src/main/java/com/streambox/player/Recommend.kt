package com.streambox.player

import com.google.gson.annotations.SerializedName
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.io.IOException

/** A film or series that was watched for a while. [id] is its IMDb number, if it was opened from an add-on. */
// Version 1.37 saved these under the short names the Android build had given them.
data class Viewed(
    @SerializedName("key", alternate = ["a"]) val key: String, @SerializedName("kind", alternate = ["b"]) val kind: Kind, @SerializedName("name", alternate = ["c"]) val name: String,
    @SerializedName("id", alternate = ["d"]) val id: String? = null, @SerializedName("year", alternate = ["e"]) val year: Int? = null,
)

/** What to watch after [name]. */
class Because(val key: String, val name: String, val titles: List<Title>)

/** Recommendations from TMDB. There are none in the version without a panel, which has no TMDB key. */
class Recommendations(private val http: OkHttpClient) {
    /** What TMDB calls something, and what it recommends after it. */
    private class Match(val id: String, val name: String, val titles: List<Title>)

    private val known = HashMap<String, Match?>()
    private val numbers = HashMap<String, String>()

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.asString.orEmpty().trim()
    private fun JsonObject.objects(key: String) = (get(key) as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()

    private suspend fun ask(path: String, vararg args: Pair<String, String>): JsonObject {
        val url = IntroDb.tmdbUrl.toHttpUrl().newBuilder().addPathSegments("3/$path").addQueryParameter("api_key", IntroDb.tmdbKey)
        args.forEach { (k, v) -> url.addQueryParameter(k, v) }
        return http.json(url.build()) { JsonParser.parseReader(it) as? JsonObject ?: throw IOException("Unexpected answer") }
    }

    /** A row for each of the latest things in [history] that TMDB knows, without anything already watched or in an earlier row. */
    suspend fun because(history: List<Viewed>): List<Because> {
        if (IntroDb.tmdbKey.isEmpty()) return emptyList()
        val matches = ArrayList<Pair<Viewed, Match>>()
        for (few in history.chunked(AT_ONCE)) {
            if (matches.size >= ROWS) break
            val answers = coroutineScope { few.map { v -> async { v to find(v) } }.awaitAll() }
            for ((v, match) in answers) if (match != null && match.titles.isNotEmpty() && matches.none { it.second.id == match.id && it.first.kind == v.kind }) matches += v to match
        }
        val used = history.mapNotNullTo(HashSet()) { v -> known[v.key]?.let { "${v.kind}/${it.id}" } }
        val names = history.mapTo(HashSet()) { "${it.kind}/${searchNames(it.name).lastOrNull()?.let(::plainTitle)}" }
        return matches.take(ROWS).map { (v, m) ->
            Because(v.key, m.name, m.titles.filter { "${v.kind}/${plainTitle(it.name)}" !in names && used.add("${v.kind}/${it.id.removePrefix(TMDB)}") })
        }.filter { it.titles.isNotEmpty() }
    }

    /** Null when TMDB doesn't know it, or doesn't answer. Then it is asked again next time. */
    private suspend fun find(v: Viewed): Match? = try { if (v.key in known) known[v.key] else look(v).also { known[v.key] = it } } catch (_: IOException) { null }

    private suspend fun look(v: Viewed): Match? {
        val film = v.kind == Kind.MOVIE
        val type = if (film) "movie" else "tv"
        val found = (if (v.id.orEmpty().startsWith("tt")) ask("find/${v.id}", "external_source" to "imdb_id").objects(if (film) "movie_results" else "tv_results").firstOrNull() else null)
            ?: searchNames(v.name).firstNotNullOfOrNull { words ->
                ask("search/$type", "query" to words).objects("results").firstOrNull { r ->
                    val year = year(r)
                    (v.year == null || year == null || Math.abs(v.year - year) <= 1) &&
                        listOf("title", "original_title", "name", "original_name").any { k -> plainTitle(r.text(k)).let { it.isNotEmpty() && sameTitle(v.name, it, year) } }
                }
            } ?: return null
        val id = found.text("id")
        return Match(id, name(found), ask("$type/$id/recommendations").objects("results").filter { it.text("adult") != "true" }.mapNotNull { title(it, if (film) "movie" else "series") })
    }

    private fun name(r: JsonObject) = r.text("title").ifEmpty { r.text("name") }
    private fun year(r: JsonObject) = r.text("release_date").ifEmpty { r.text("first_air_date") }.take(4).toIntOrNull()

    private fun title(r: JsonObject, type: String): Title? {
        val poster = r.text("poster_path")
        if (r.text("id").isEmpty() || name(r).isEmpty() || poster.isEmpty()) return null
        val rating = r.text("vote_average").toDoubleOrNull()?.takeIf { it > 0 }?.let { "${Math.round(it * 10) / 10.0} / 10" }
        return Title("", type, TMDB + r.text("id"), name(r), "https://image.tmdb.org/t/p/w342$poster", year(r), listOfNotNull(year(r)?.toString(), rating).joinToString("  ·  "), r.text("overview"))
    }

    /** [title] under its IMDb number, which is what add-ons go by. As it was if there is none: it can still be on the user's own servers. */
    suspend fun forAddons(title: Title): Title {
        if (!title.id.startsWith(TMDB)) return title
        val imdb = numbers[title.key] ?: try {
            ask("${if (title.kind == Kind.MOVIE) "movie" else "tv"}/${title.id.removePrefix(TMDB)}/external_ids").text("imdb_id").also { numbers[title.key] = it }
        } catch (_: IOException) { "" }
        return if (imdb.startsWith("tt")) title.copy(id = imdb) else title
    }

    private companion object {
        const val TMDB = "tmdb:"
        const val ROWS = 10
        const val AT_ONCE = 5
    }
}
