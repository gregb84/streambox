package android.content

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** The few parts of Android's Context that the shared code uses, kept in ordinary files. */
open class Context(val filesDir: File) {
    val cacheDir = File(filesDir, "cache")
    val applicationContext get() = this
    private val open = HashMap<String, SharedPreferences>()
    fun getSharedPreferences(name: String, @Suppress("UNUSED_PARAMETER") mode: Int) = open.getOrPut(name) { SharedPreferences(File(filesDir, "$name.json")) }
    companion object { const val MODE_PRIVATE = 0 }
}

class SharedPreferences(private val file: File) {
    private val gson = Gson()
    private val values: HashMap<String, String> = try {
        gson.fromJson<HashMap<String, String>>(file.readText(), object : TypeToken<HashMap<String, String>>() {}.type) ?: HashMap()
    } catch (_: IOException) { HashMap() } catch (_: com.google.gson.JsonParseException) {
        file.renameTo(File(file.path + ".damaged")); HashMap()
    }

    @Synchronized fun getString(key: String, default: String?): String? = values[key] ?: default
    fun edit() = Editor()

    inner class Editor {
        private val changes = LinkedHashMap<String, String?>()
        fun putString(key: String, value: String?) = apply { changes[key] = value }
        fun remove(key: String) = apply { changes[key] = null }
        fun apply() = save(changes)
    }

    /** Written beside the old file and then swapped in, so a power cut can't leave half a file. */
    @Synchronized private fun save(changes: Map<String, String?>) {
        for ((k, v) in changes) if (v == null) values.remove(k) else values[k] = v
        val fresh = File(file.path + ".new")
        try {
            file.parentFile.mkdirs()
            fresh.writeText(gson.toJson(values))
            Files.move(fresh.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) { } // Kept in memory; saved with the next change.
    }
}
