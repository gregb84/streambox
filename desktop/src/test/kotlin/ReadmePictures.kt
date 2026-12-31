package com.streambox.player

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import java.io.File
import java.net.InetSocketAddress
import java.util.Base64
import java.util.concurrent.Executors
import javax.swing.SwingUtilities
import kotlin.test.Test

/**
 * Makes the README's pictures from the real app, with made-up channels and openly licensed films.
 * Skipped unless STREAMBOX_PICTURES names a folder of posters, 1 to 10. The README credits them.
 */
@OptIn(ExperimentalComposeUiApi::class)
class ReadmePictures {
    private class Film(val name: String, val poster: Int, val year: Int, val about: String)

    private val films = listOf(
        Film("Big Buck Bunny", 1, 2008, "A gentle giant of a rabbit has had enough of three bullying rodents, and plans his revenge."),
        Film("Sintel", 8, 2010, "A lonely young woman searches the world for the baby dragon she once rescued."),
        Film("Tears of Steel", 10, 2012, "A group of fighters and scientists gather in Amsterdam to save the world from robots."),
        Film("Cosmos Laundromat", 4, 2015, "On a desolate island, a sheep named Franck meets a salesman who offers him a new life."),
        Film("Sprite Fright", 9, 2021, "A group of rowdy teenagers trek into a forest and find peaceful mushroom creatures."),
        Film("Elephants Dream", 6, 2006, "Two characters explore a strange and endless machine."),
    )
    private val episodes = listOf("Llama Drama" to 7, "Gran Dillama" to 2, "Llamigos" to 3)
    private val channels = listOf("Example News", "Example Weather", "Example Nature", "Example Kids", "Example Science", "Example Travel", "Example Cooking", "Example Music", "Example History", "Example Garden")
    private val shows = listOf("Morning Headlines", "The Long Walk", "Garden Hour", "Ask a Scientist", "Rivers and Hills", "Cooking for Two", "Story Time", "Night Skies")

    private fun <T> ui(block: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(block) }; return r!!.getOrThrow() }

    @Test fun makePictures() {
        val folder = System.getenv("STREAMBOX_PICTURES")?.let(::File)
        assumeTrue("Only when asked for", folder != null)
        val out = File("build/readme").apply { deleteRecursively(); mkdirs() }
        dataFolder.deleteRecursively()
        val home = "http://localhost:18097"
        IntroDb.tmdbKey = ""; IntroDb.segmentsUrl = home; IntroDb.catalogueUrl = home
        ownServers = false
        val server = HttpServer.create(InetSocketAddress("localhost", 18099), 0) // Where the tests' panel address points.
        val pictures = HttpServer.create(InetSocketAddress("localhost", 18097), 0)
        val pool = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
        server.executor = pool; pictures.executor = pool
        pictures.createContext("/") { x ->
            val file = folder!!.listFiles()!!.firstOrNull { it.nameWithoutExtension == x.requestURI.path.trim('/') && it.extension in setOf("jpg", "png") }
            if (file == null) x.sendResponseHeaders(404, -1) else { x.sendResponseHeaders(200, file.length()); file.inputStream().use { it.copyTo(x.responseBody) } }
            x.close()
        }
        server.createContext("/") { x ->
            val query = x.requestURI.query.orEmpty()
            val id = Regex("(?:stream_id|vod_id)=(\\d+)").find(query)?.groupValues?.get(1)?.toInt() ?: 0
            val hour = System.currentTimeMillis() / 1000 / 1800 * 1800
            fun groups(vararg names: String) = names.mapIndexed { i, n -> """{"category_id":"${i + 1}","category_name":"$n"}""" }.joinToString(",", "[", "]")
            val body = when {
                x.requestURI.path == "/api" -> """{"message":"","servers":[{"id":"s1","name":"Example","url":"http://localhost:18099"}]}"""
                x.requestURI.path != "/player_api.php" -> null
                "action" !in query -> """{"user_info":{"auth":1,"status":"Active"},"server_info":{}}"""
                "get_live_categories" in query -> groups("Everyday", "Discovery and learning", "Family")
                "get_vod_categories" in query -> groups("Open films")
                "get_series_categories" in query -> groups("Open series")
                "get_live_streams" in query -> channels.mapIndexed { i, n -> """{"stream_id":${i + 1},"name":"$n","category_id":"${i % 3 + 1}"}""" }.joinToString(",", "[", "]")
                "get_vod_streams" in query -> films.mapIndexed { i, f -> """{"stream_id":${i + 1},"name":"${f.name}","stream_icon":"$home/${f.poster}","category_id":"1","container_extension":"mp4"}""" }.joinToString(",", "[", "]")
                "get_series_info" in query -> """{"info":{"name":"Caminandes","cover":"$home/3","plot":"Koro the llama tries to get to the other side of things in Patagonia.","genre":"Animation","releaseDate":"2013"},"episodes":{"1":[${episodes.mapIndexed { i, (n, p) -> """{"id":"${i + 1}","title":"$n","episode_num":"${i + 1}","container_extension":"mp4","info":{"movie_image":"$home/$p"}}""" }.joinToString(",")}]}}"""
                "get_series" in query -> """[{"series_id":1,"name":"Caminandes","cover":"$home/3","category_id":"1"}]"""
                "get_vod_info" in query -> films[id - 1].let { f -> """{"info":{"plot":"${f.about}","releasedate":"${f.year}","genre":"Open film","movie_image":"$home/${f.poster}"}}""" }
                "epg" in query || "data_table" in query -> (0..9).joinToString(",", """{"epg_listings":[""", "]}") { n ->
                    val start = hour - 1800 + n * 3600 - (id % 2) * 1800
                    """{"title":"${Base64.getEncoder().encodeToString(shows[(n + id * 3) % shows.size].toByteArray())}","description":"","start":"","start_timestamp":"$start","stop_timestamp":"${start + 3600}"}"""
                }
                else -> "[]"
            }?.toByteArray()
            if (body == null) x.sendResponseHeaders(404, -1) else { x.sendResponseHeaders(200, body.size.toLong()); x.responseBody.write(body) }
            x.close()
        }
        server.start(); pictures.start()

        val app = StreamBoxApp()
        lateinit var model: AppModel
        lateinit var scene: ImageComposeScene
        ui {
            prepare(app); Sound.mute(true)
            model = AppModel(app)
            scene = ImageComposeScene(1280, 720, coroutineContext = Dispatchers.Main) { Contents(app, model, { }, { }) }
        }
        fun run(ms: Long) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { ui { scene.render(System.nanoTime()) }.close(); Thread.sleep(12) } }
        fun picture(name: String, wait: Long = 2500) { run(wait); ui { scene.render(System.nanoTime()) }.use { File(out, "$name.png").writeBytes(it.encodeToData()!!.bytes) } }
        try {
            picture("sign-in", 4000) // Once the note about the sound has gone.
            ui { model.signIn("demo", "demo", "Demo") }
            val end = System.currentTimeMillis() + 15_000
            while (ui { model.session } == null) { check(System.currentTimeMillis() < end) { "Not signed in: ${ui { model.error }}" }; run(50) }
            val s = ui { model.session!! }
            picture("live")
            ui { s.section = Section.MOVIES }
            picture("movies")
            val film = runBlocking { s.items(Kind.MOVIE, null) }.first { it.name == "Sintel" }
            ui { model.open(Screen.Info(film)) }
            picture("film")
            ui { model.stack.removeAt(model.stack.lastIndex); s.section = Section.SERIES }
            val series = runBlocking { s.items(Kind.SERIES, null) }.first()
            ui { model.open(Screen.Info(series)) }
            picture("series")
            ui { model.stack.removeAt(model.stack.lastIndex); s.section = Section.SETTINGS }
            picture("settings", 1000)
        } finally {
            ui { scene.close() }
            val until = System.currentTimeMillis() + 10_000
            Vlc.closing.toList().forEach { it.finish(until) }
            server.stop(0); pictures.stop(0)
        }
    }
}
