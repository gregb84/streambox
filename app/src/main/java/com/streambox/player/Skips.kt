package com.streambox.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.io.IOException

enum class SkipMode(val label: String) { OFF("Off"), BUTTON("Show a button"), AUTO("Automatic") }

/** Part of an episode that can be passed over, in milliseconds. */
data class Skip(val name: String, val from: Long, val to: Long) {
    /** Where to carry on. Credits that run to the end stop just short of it, so the episode still ends in the usual way. */
    fun target(duration: Long) = if (duration > 0) minOf(to, duration - 1500) else to
    fun covers(position: Long) = position >= from && position < to - 2000
}

/**
 * Intro, recap and credits times from introdb.app. It knows shows by IMDb number, which TMDB gives for the provider's own
 * TMDB number or for the show's name. Stremio's public catalogue stands in when TMDB can't be used.
 */
class IntroDb(private val http: OkHttpClient) {
    private val numbers = HashMap<String, String?>()
    private val found = HashMap<String, List<Skip>>()

    private suspend fun fetch(url: HttpUrl) = http.json(url) { JsonParser.parseReader(it) as? JsonObject ?: throw IOException("Unexpected answer") }
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.asString.orEmpty()

    /** Nothing when the episode isn't known. [id] is used if it is an IMDb number. [tmdb] asks the provider for the show's TMDB number, and [show] tells shows of the same name apart. */
    suspend fun skips(id: String?, name: String?, season: Int, episode: Int, show: String? = name, tmdb: suspend () -> String? = { null }): List<Skip> {
        if (season < 1 || episode < 1) return emptyList()
        return try {
            val imdb = id?.takeIf(IMDB::matches) ?: imdb(show, name, tmdb) ?: return emptyList()
            found["$imdb/$season/$episode"] ?: segments(imdb, season, episode).also { found["$imdb/$season/$episode"] = it }
        } catch (_: IOException) { emptyList() } // It plays just as well without.
    }

    private suspend fun segments(imdb: String, season: Int, episode: Int): List<Skip> {
        val url = segmentsUrl.toHttpUrl().newBuilder().addPathSegment("segments").addQueryParameter("imdb_id", imdb).addQueryParameter("season", "$season").addQueryParameter("episode", "$episode").build()
        val all = fetch(url)
        return listOf("recap" to "recap", "intro" to "intro", "outro" to "credits").mapNotNull { (key, label) ->
            val s = all.get(key) as? JsonObject ?: return@mapNotNull null
            val from = s.text("start_ms").toDoubleOrNull()?.toLong() ?: return@mapNotNull null
            val to = s.text("end_ms").toDoubleOrNull()?.toLong() ?: return@mapNotNull null
            Skip(label, from, to).takeIf { from >= 0 && to - from in 4_000..900_000 }
        }
    }

    private suspend fun imdb(show: String?, name: String?, tmdb: suspend () -> String?): String? {
        if (show != null && show in numbers) return numbers[show]
        val number = try {
            if (tmdbKey.isEmpty()) name?.let { fromCatalogue(it) }
            else (tmdb() ?: name?.let { fromTmdb(it) })?.let { t -> ask("tv/$t/external_ids").text("imdb_id").takeIf(IMDB::matches) }
        } catch (e: IOException) { if (tmdbKey.isEmpty()) throw e else name?.let { fromCatalogue(it) } }
        if (show != null) numbers[show] = number
        return number
    }

    private suspend fun ask(path: String, vararg args: Pair<String, String>) =
        fetch(tmdbUrl.toHttpUrl().newBuilder().addPathSegments("3/$path").addQueryParameter("api_key", tmdbKey).apply { args.forEach { (k, v) -> addQueryParameter(k, v) } }.build())

    /** Null unless exactly one show fits, because another show's times would skip the wrong things. The same goes for the catalogue. */
    private suspend fun fromTmdb(name: String): String? {
        for (words in searchNames(name)) {
            val ids = (ask("search/tv", "query" to words).get("results") as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
                .filter { r -> listOf("name", "original_name").any { sameTitle(name, plainTitle(r.text(it)).ifEmpty { return@any false }, r.text("first_air_date").take(4).toIntOrNull()) } }
                .map { it.text("id") }.distinct()
            if (ids.isNotEmpty()) return ids.singleOrNull()
        }
        return null
    }

    private suspend fun fromCatalogue(name: String): String? {
        for (words in searchNames(name)) {
            val url = catalogueUrl.toHttpUrl().newBuilder().addPathSegments("catalog/series/top").addPathSegment("search=$words.json").build()
            val ids = (fetch(url).get("metas") as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
                .filter { sameTitle(name, plainTitle(it.text("name")), Regex("\\d{4}").find(it.text("releaseInfo"))?.value?.toInt()) }
                .map { it.text("id") }.filter(IMDB::matches).distinct()
            if (ids.isNotEmpty()) return ids.singleOrNull()
        }
        return null
    }

    companion object {
        private val IMDB = Regex("tt\\d{7,8}")
        internal var segmentsUrl = "https://api.introdb.app" // Only tests change these.
        internal var catalogueUrl = "https://v3-cinemeta.strem.io"
        internal var tmdbUrl = "https://api.themoviedb.org"
        internal var tmdbKey = BuildConfig.TMDB_KEY
    }
}

/** Offers to pass over part of an episode. OK takes it up without the button needing the remote's focus. */
@Composable
fun SkipButton(skip: Skip, modifier: Modifier = Modifier, onSkip: () -> Unit) = Text(
    "Skip ${skip.name}   ›   ${if (IS_PC) "Enter" else "OK"}",
    modifier.padding(end = 40.dp, bottom = 110.dp).clip(RoundedCornerShape(8.dp)).background(Focus).focusProperties { canFocus = false }.clickable(onClick = onSkip).padding(horizontal = 18.dp, vertical = 12.dp),
    color = OnFocus, fontSize = 16.sp, fontWeight = FontWeight.Bold,
)

@Composable
fun SkippedNote(skip: Skip, modifier: Modifier = Modifier) = Text(
    "Skipped ${skip.name}", modifier.padding(end = 40.dp, bottom = 110.dp).background(Color(0xCC000000), RoundedCornerShape(8.dp)).padding(horizontal = 14.dp, vertical = 8.dp), color = Ink, fontSize = 14.sp,
)