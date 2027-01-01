package com.streambox.player

import android.content.Context
import android.util.Base64
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec

/** [url] is the server typed in with it, in the version without a panel. */
data class Account(val username: String, val password: String, val url: String? = null) {
    /** Tells a profile's logins apart. Different servers may give out the same username. */
    val key get() = if (url == null) username else "$username $url"
    val label get() = if (url == null) username else "$username at ${hostOf(url)}"
}

data class Profile(
    val id: String,
    val name: String,
    val username: String,
    val password: String,
    val serverId: String,
    val pin: String,
    val extra: List<Account>? = null, // More logins. Null in profiles saved by version 1.2 and earlier.
    val off: List<String>? = null, // Ids of servers the user turned off.
    val url: String? = null, // The first login's server, in the version without a panel.
) {
    val logins get() = listOf(Account(username, password, url)) + extra.orEmpty()
    fun withLogins(all: List<Account>) = copy(username = all.first().username, password = all.first().password, url = all.first().url, extra = all.drop(1))
}

/** Something part-watched. Position 0 is an episode that comes next and hasn't been started. */
data class Progress(val item: Item, val position: Long, val duration: Long, val series: Item? = null) {
    /** One entry for each film or series. */
    val key get() = series?.key ?: item.key
    val done get() = if (duration > 0) position.toFloat() / duration else 0f
}

enum class Buffer(val label: String) { SMALL("Small"), NORMAL("Normal"), LARGE("Large") }
enum class Picture(val label: String) { FIT("Fit"), ZOOM("Zoom"), STRETCH("Stretch") }

/** Heights in dp of a guide or category row, and of a two-line row in the full-screen channel list; then the text size. */
enum class RowSize(val label: String, val row: Int, val tall: Int, val text: Int) {
    SMALL("Small", 24, 30, 12), MEDIUM("Medium", 28, 34, 13), LARGE("Large", 34, 40, 14)
}

/** Narrowest a poster may be, in dp; as many as fit go across. Then the title's text size and lines. */
enum class PosterSize(val label: String, val width: Int, val text: Int, val lines: Int) {
    SMALL("Small", 52, 10, 1), MEDIUM("Medium", 68, 11, 1), LARGE("Large", 92, 12, 1), HUGE("Extra large", 114, 13, 2)
}

/** Choices for this device, shared by all profiles. Every value needs a default so older saved settings still load. */
data class Settings(
    val guideShift: Int = 0, // Minutes
    val buffer: Buffer = Buffer.NORMAL,
    val hls: Boolean = false,
    val picture: Picture = Picture.FIT,
    val ffmpegSound: Boolean = false, // Before the device's own decoders, instead of only when they can't.
    val startOnBoot: Boolean = false,
    val englishAudio: Boolean = true, // Where there is a choice. Otherwise whichever the stream puts first.
    val skipMode: SkipMode = SkipMode.BUTTON, // Intros, recaps and credits.
    val autoNext: Boolean = true, // Otherwise it asks at the end of an episode.
    val posterSize: PosterSize = PosterSize.LARGE, // Was "posters" in 1.10, where the same names meant larger sizes.
    val recommend: Boolean = true, // Rows in Discover. Looking them up tells TMDB what was watched.
    val rowSize: RowSize = RowSize.MEDIUM, // Was "rows" in 1.8, where the same names meant larger sizes.
)

/** The channel Live TV was last on, and the group it was picked from. */
data class LastChannel(val group: String, val item: Item)

/** How a profile wants its groups. Groups missing from [order], such as new ones, go last. Each server's groups stay together. */
data class Arrangement(val order: List<String> = emptyList(), val hidden: Set<String> = emptySet()) {
    fun sort(groups: List<Category>): List<Category> {
        val place = order.withIndex().associate { it.value to it.index }
        return groups.distinctBy { it.id }.sortedBy { place[it.id] ?: Int.MAX_VALUE }.groupBy { it.server }.values.flatten()
    }
    fun visible(groups: List<Category>) = sort(groups).filter { it.id !in hidden }
}

/** Profiles hold logins, so they are encrypted with a key that never leaves the device. */
class Store(private val context: Context) {
    private val prefs = context.getSharedPreferences("streambox", Context.MODE_PRIVATE)
    private val gson = Gson()

    /** Where search keeps its lists. */
    val searchDir = File(context.cacheDir, "search")

    /** The last crash, for the Settings screen. */
    val crashFile = File(context.filesDir, "crash.txt")

    var profiles: List<Profile>
        get() = unlock("profiles", object : TypeToken<List<Profile>>() {})
        set(value) = lock("profiles", value)

    /** Add-ons added in the app itself, in the version without a panel. Their addresses can contain private keys. */
    var addons: List<Addon>
        get() = unlock("addons", object : TypeToken<List<Addon>>() {})
        set(value) = lock("addons", value)

    private fun <T> unlock(key: String, type: TypeToken<List<T>>): List<T> {
        val raw = prefs.getString(key, null)?.let { Base64.decode(it, Base64.NO_WRAP) } ?: return emptyList()
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, profileKey(), GCMParameterSpec(128, raw, 0, 12))
            gson.fromJson(String(cipher.doFinal(raw, 12, raw.size - 12)), type.type)
        } catch (e: GeneralSecurityException) {
            emptyList() // The device key was reset; the user has to sign in again.
        }
    }

    private fun lock(key: String, value: Any) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, profileKey()) }
        val bytes = cipher.iv + cipher.doFinal(gson.toJson(value).toByteArray())
        prefs.edit().putString(key, Base64.encodeToString(bytes, Base64.NO_WRAP)).apply()
    }

    /** Last good answer from the panel, used when the panel cannot be reached. */
    var panel: PanelInfo?
        get() = prefs.getString("panel", null)?.let { gson.fromJson(it, PanelInfo::class.java) }
        set(value) = prefs.edit().putString("panel", gson.toJson(value)).apply()

    var settings: Settings
        get() = prefs.getString("settings", null)?.let { gson.fromJson(it, Settings::class.java) } ?: Settings()
        set(value) = write("settings", value)

    var lastProfile: String?
        get() = prefs.getString("lastProfile", null)
        set(value) = prefs.edit().putString("lastProfile", value).apply()

    fun recent(profile: String): List<Item> = read("recent:$profile", object : TypeToken<List<Item>>() {})
    fun setRecent(profile: String, items: List<Item>) = write("recent:$profile", items)
    fun last(profile: String): LastChannel? = prefs.getString("last:$profile", null)?.let { gson.fromJson(it, LastChannel::class.java) }
    fun setLast(profile: String, last: LastChannel) = write("last:$profile", last)
    fun arrangement(profile: String, kind: Kind): Arrangement =
        prefs.getString("groups:$profile:$kind", null)?.let { gson.fromJson(it, Arrangement::class.java) } ?: Arrangement()
    fun setArrangement(profile: String, kind: Kind, value: Arrangement) = write("groups:$profile:$kind", value)

    /** Servers whose groups are folded away. */
    fun folded(profile: String): List<String> = read("folded:$profile", object : TypeToken<List<String>>() {})
    fun setFolded(profile: String, servers: List<String>) = write("folded:$profile", servers)

    fun favourites(profile: String): List<Item> = read("fav:$profile", object : TypeToken<List<Item>>() {})
    fun setFavourites(profile: String, items: List<Item>) = write("fav:$profile", items)
    fun progress(profile: String): List<Progress> = read("seen:$profile", object : TypeToken<List<Progress>>() {})
    fun setProgress(profile: String, items: List<Progress>) = write("seen:$profile", items)

    /** Keys of everything finished or marked as watched, oldest first. */
    fun watched(profile: String): List<String> = read("watched:$profile", object : TypeToken<List<String>>() {})
    fun setWatched(profile: String, keys: Collection<String>) = write("watched:$profile", keys)

    fun watching(profile: String): List<Watching> = read("discover:$profile", object : TypeToken<List<Watching>>() {})
    fun setWatching(profile: String, items: List<Watching>) = write("discover:$profile", items)

    /** What was watched for a while, latest first. Null before version 1.37. */
    fun history(profile: String): List<Viewed>? = prefs.getString("history:$profile", null)?.let { read("history:$profile", object : TypeToken<List<Viewed>>() {}) }
    fun setHistory(profile: String, items: List<Viewed>) = write("history:$profile", items)

    fun reminders(profile: String): List<Reminder> = read("reminders:$profile", object : TypeToken<List<Reminder>>() {})
    fun setReminders(profile: String, items: List<Reminder>) { write("reminders:$profile", items); scheduleReminders(context, this) }

    fun forget(profile: String) { prefs.edit().run {
        listOf("fav", "seen", "recent", "last", "folded", "discover", "watched", "history", "reminders").forEach { remove("$it:$profile") }
        Kind.entries.forEach { remove("groups:$profile:$it") }
        apply()
    }; scheduleReminders(context, this) }

    private fun <T> read(key: String, type: TypeToken<List<T>>): List<T> =
        prefs.getString(key, null)?.let { gson.fromJson<List<T>>(it, type.type) } ?: emptyList()

    private fun write(key: String, value: Any) = prefs.edit().putString(key, gson.toJson(value)).apply()
}
