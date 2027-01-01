package com.streambox.player

import android.content.Context
import androidx.activity.compose.BackStack
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Image
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import java.io.File
import java.io.IOException
import java.lang.management.ManagementFactory
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Runs the real Windows app against a pretend panel and TV server, without opening a window. */
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class PcTest {
    /** Clips to play: dolby.ts, sd.ts, film.mp4 and subs.mkv. Tests that need them are skipped without it. */
    private val media = System.getenv("STREAMBOX_MEDIA")?.let(::File)
    private val asked = java.util.Collections.synchronizedList(ArrayList<String>())
    @Volatile private var lastAsked = 0L
    private lateinit var server: HttpServer
    private lateinit var app: StreamBoxApp
    private lateinit var model: AppModel
    private var scene: ImageComposeScene? = null
    private var closed = 0
    @Volatile private var panelAddons = ""
    private val longFile by lazy { File("build/hundred-seconds.mkv").apply { writeBytes(twoLanguages(100)) } }
    @Volatile private var address = "http://localhost:18099" // Where the pretend panel says the provider is.
    private var minimised = 0

    private fun <T> ui(block: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(block) }; return r!!.getOrThrow() }

    @Before fun setUp() {
        dataFolder.deleteRecursively()
        IntroDb.tmdbKey = ""; IntroDb.segmentsUrl = "http://localhost:18099"; IntroDb.catalogueUrl = "http://localhost:18099"
        ownServers = false // Whichever version is being built, both are tested.
        server = HttpServer.create(InetSocketAddress("localhost", 18099), 0)
        server.executor = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
        server.createContext("/") { x ->
            val path = x.requestURI.path
            val query = x.requestURI.query.orEmpty()
            if ("/ann/" in path) { lastAsked = System.currentTimeMillis(); asked += "$path ${x.requestHeaders.getFirst("User-Agent")}" }
            fun json(text: String) { val b = text.toByteArray(); x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.write(b) }
            val now = System.currentTimeMillis() / 1000
            fun groups() = json("""[{"category_id":"1","category_name":"News"},{"category_id":"2","category_name":"Sport"}]""")
            try {
                when {
                    path == "/api" -> json("""{"message":"","servers":[{"id":"s1","name":"Alpha","url":"$address"}],"update":{"versionCode":9999,"versionName":"9"}$panelAddons}""")
                    path == "/binge/manifest.json" -> json("""{"id":"b","name":"Binge","types":["series"],"resources":["stream","meta"],"catalogs":[]}""")
                    path == "/binge/meta/series/tt5.json" -> json("""{"meta":{"id":"tt5","name":"Binge Show","videos":[{"id":"tt5:1:1","title":"One","season":1,"episode":1},{"id":"tt5:1:2","title":"Two","season":1,"episode":2}]}}""")
                    path.startsWith("/binge/stream/series/") -> { val e = path.removeSuffix(".json").takeLast(1); json(listOf("sd", "hd").joinToString(",", """{"streams":[""", "]}") { """{"name":"Source $it $e","url":"http://localhost:18099/series/ann/x/b$e-$it.mkv","behaviorHints":{"bingeGroup":"binge|$it"}}""" }) }
                    path == "/lists/manifest.json" -> json("""{"id":"x","name":"My lists","types":["movie"],"resources":["catalog"],"catalogs":[{"type":"movie","id":"top","name":"Top films"}]}""")
                    path == "/lists/catalog/movie/top.json" -> json("""{"metas":[{"id":"tt1","type":"movie","name":"Film 7"},{"id":"tt2","type":"movie","name":"Another"}]}""")
                    path == "/empty/manifest.json" -> json("""{"id":"y","name":"Nothing","types":["tv"],"resources":["stream"]}""")
                    path == "/player_api.php" && "password=wrong" in query -> json("""{"user_info":{"auth":0}}""")
                    path == "/player_api.php" && "action" !in query -> json("""{"user_info":{"auth":1,"status":"Active"},"server_info":{}}""")
                    "categories" in query -> groups()
                    "get_live_streams" in query -> json((listOf("Dolby 1080", "Old 4:3 channel", "Broken channel") + (4..60).map { "Channel $it" }).mapIndexed { i, n -> """{"stream_id":${i + 1},"name":"$n","category_id":"${if (i < 40) 1 else 2}"}""" }.joinToString(",", "[", "]"))
                    "get_vod_streams" in query -> json((1..200).joinToString(",", "[", "]") { """{"stream_id":$it,"name":"Film $it","category_id":"1","container_extension":"${if (it == 2) "mkv" else "mp4"}"}""" })
                    "get_simple_data_table" in query -> json((0..8).joinToString(",", """{"epg_listings":[""", "]}") { """{"title":"UHJvZ3JhbW1l","start":"","start_timestamp":"${now - 600 + it * 2700}","stop_timestamp":"${now + 2100 + it * 2700}"}""" })
                    path == "/player_api.php" -> json("[]")
                    path == "/segments" -> json(if ("tt1234567" in query && "episode=1" in query) """{"intro":{"start_ms":2000,"end_ms":40000},"recap":null,"outro":{"start_ms":60000,"end_ms":80000}}""" else """{"intro":null}""")
                    path.startsWith("/catalog/series/top/") -> json("""{"metas":[{"id":"tt1234567","name":"Great Show","releaseInfo":"2020-"},{"id":"tt7654321","name":"Great Show Two","releaseInfo":"2022"}]}""")
                    path == "/two.mkv" -> { val b = twoLanguages(); x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.write(b) }
                    path.startsWith("/live/") -> {
                        val file = when (path.substringAfterLast('/')) { "1.ts" -> "dolby.ts"; "2.ts" -> "sd.ts"; "4.ts" -> "card.ts"; else -> null }?.let { File(media, it) }
                        if (file == null) x.sendResponseHeaders(404, -1) else {
                            x.responseHeaders.add("Content-Type", "video/mp2t")
                            x.sendResponseHeaders(200, 0)
                            val part = (file.length() / 52 / 10).toInt().coerceAtLeast(20_000) // A real channel sends no faster than it is watched.
                            file.inputStream().use { f -> val b = ByteArray(part); var n = 0; while (true) { val r = f.read(b); if (r < 0) break; x.responseBody.write(b, 0, r); if (++n > 30) Thread.sleep(100) } }
                        }
                    }
                    path.startsWith("/movie/") || path.startsWith("/series/") -> {
                        val file = if (path.startsWith("/series/")) longFile else File(media, if (path.endsWith("mkv")) "subs.mkv" else "film.mp4")
                        val from = x.requestHeaders.getFirst("Range")?.substringAfter("bytes=")?.substringBefore("-")?.toLongOrNull()
                        x.responseHeaders.add("Accept-Ranges", "bytes")
                        if (from != null) x.responseHeaders.add("Content-Range", "bytes $from-${file.length() - 1}/${file.length()}")
                        x.sendResponseHeaders(if (from != null) 206 else 200, file.length() - (from ?: 0))
                        file.inputStream().use { it.skip(from ?: 0); it.copyTo(x.responseBody) }
                    }
                    else -> x.sendResponseHeaders(404, -1)
                }
            } catch (_: IOException) { } // The player hung up.
            x.close()
        }
        server.start()
        app = StreamBoxApp()
        ui { prepare(app); Sound.mute(true) }
    }

    @After fun tearDown() {
        ui { scene?.close() }
        val until = System.currentTimeMillis() + 10_000
        Vlc.closing.toList().forEach { it.finish(until) } // Java can freeze for good if it closes down while VLC is still stopping.
        server.stop(0)
    }

    private fun open(width: Int = 1280, height: Int = 720) = ui {
        model = AppModel(app)
        scene = ImageComposeScene(width, height, coroutineContext = Dispatchers.Main) { Contents(app, model, { minimised++ }, { closed++ }) }
    }

    private fun draw(): Image = ui { scene!!.render(System.nanoTime()) }

    /** Keeps the app running, drawing as a screen would, until [done]. */
    private fun until(what: String, seconds: Int = 20, done: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (!ui(done)) { if (System.currentTimeMillis() > end) { picture("stuck"); error("Waited $seconds s for: $what") }; draw().close(); Thread.sleep(12) }
    }
    private fun run(ms: Long) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { draw().close(); Thread.sleep(12) } }
    private fun picture(name: String) { run(150); File("build/screens").apply { mkdirs() }.resolve("$name.png").writeBytes(draw().encodeToData()!!.bytes) }

    /** The way a key goes through the window. */
    private fun press(key: Key, times: Int = 1) {
        repeat(times) { ui { send(KeyEvent(key, KeyEventType.KeyDown)) } }
        ui { send(KeyEvent(key, KeyEventType.KeyUp)) }
        run(120)
    }
    private fun send(e: KeyEvent) { noteKey(e); if (!scene!!.sendKeyEvent(e)) windowKey(e) }
    private fun type(text: String) {
        for (c in text) ui {
            val typed = java.awt.event.KeyEvent(java.awt.Label(), java.awt.event.KeyEvent.KEY_TYPED, System.currentTimeMillis(), 0, java.awt.event.KeyEvent.VK_UNDEFINED, c)
            send(KeyEvent(Key.Unknown, KeyEventType.Unknown, codePoint = c.code, nativeEvent = typed))
        }
        run(100)
    }
    private fun click(x: Int, y: Int, button: PointerButton = PointerButton.Primary) {
        val at = Offset(x.toFloat(), y.toFloat())
        ui { scene!!.sendPointerEvent(PointerEventType.Move, at) }
        for (t in listOf(PointerEventType.Press, PointerEventType.Release)) ui { scene!!.sendPointerEvent(t, at, button = button) }
        run(150)
    }
    private val player get() = Sound.players.last()

    private fun signIn(): Session {
        open()
        run(300)
        ui { model.signIn("ann", "secret-pass", "Me") }
        until("sign-in") { model.session != null }
        return ui { model.session!! }
    }

    @Test fun keepsLoginsEncryptedAndSettingsOnDisk() {
        signIn()
        val saved = dataFolder.walk().filter { it.isFile }.map { it.readText() }.joinToString()
        assertTrue("streambox.json" in dataFolder.list()!!.toList() && "secret-pass" !in saved)
        ui { model.change(model.settings.copy(guideShift = 30)) }
        val again = StreamBoxApp()
        assertEquals("secret-pass", again.store.profiles.single().password)
        assertEquals(30, again.store.settings.guideShift)
        assertEquals(null, ui { model.update }, "The panel's Android update must not be offered on a PC")
        if (MAC) return assertTrue(!File(dataFolder, "profiles.key").exists(), "The key belongs in the keychain")
        File(dataFolder, "profiles.key").delete() // As if copied to another PC.
        assertEquals(emptyList(), StreamBoxApp().store.profiles)
    }

    @Test fun macKeepsItsKeyInTheKeychain() {
        assumeTrue("Only on a Mac", MAC)
        val folder = File(dataFolder, "key test")
        val first = MacKey(folder)
        try {
            assertEquals(32, first.bytes.size)
            assertTrue(first.bytes.contentEquals(MacKey(folder).bytes), "The same key the next time")
            assertTrue(!folder.exists(), "Nothing beside the settings")
        } finally { first.forget() }
    }

    @Test fun damagedSettingsDoNotStopItOpening() {
        dataFolder.mkdirs()
        File(dataFolder, "x.json").writeText("{ half a fi")
        val prefs = StreamBoxApp().getSharedPreferences("x", Context.MODE_PRIVATE)
        assertEquals(null, prefs.getString("a", null))
        prefs.edit().putString("a", "1").apply()
        assertEquals("1", StreamBoxApp().getSharedPreferences("x", Context.MODE_PRIVATE).getString("a", null))
    }

    @Test fun lettersAreOnlyShortcutsOutsideTextBoxes() {
        open()
        run(500)
        picture("sign-in")
        assertEquals(1, ui { Desk.boxes })
        press(Key.M)
        assertEquals(true, ui { Sound.muted })
        ui { model.signIn("ann", "secret-pass", "Me") }
        until("sign-in") { model.session != null }
        run(300)
        assertEquals(0, ui { Desk.boxes })
        press(Key.M)
        assertEquals(false, ui { Sound.muted })
        press(Key.M)
        assertEquals(true, ui { Sound.muted })
    }

    /** With no title bar, these are the ways out. */
    @Test fun closesAndMinimisesWithoutATitleBar() {
        signIn()
        until("the guide") { model.session!!.live.channel != null }
        run(500)
        press(Key.Escape)
        picture("close-question")
        assertEquals(0, closed + minimised, "It asks first")
        press(Key.Escape) // Never mind.
        press(Key.Enter); press(Key.Escape) // Into a channel and out again, without being asked.
        assertEquals(0, closed)
        press(Key.Escape); press(Key.Enter)
        assertEquals(1, closed)
        press(Key.Escape)
        fun buttons() = ui { Desk.atTop }
        ui { scene!!.sendPointerEvent(PointerEventType.Move, Offset(600f, 300f)) }
        assertTrue(!buttons())
        ui { scene!!.sendPointerEvent(PointerEventType.Move, Offset(1100f, 1f)) }
        picture("top-buttons")
        assertTrue(buttons())
        click(1245, 25)
        assertEquals(2, closed)
        ui { scene!!.sendPointerEvent(PointerEventType.Move, Offset(600f, 300f)) }
        run(100)
        assertTrue(!buttons())
    }

    /** Everything here is done with nothing but the keyboard, as on a remote. */
    @Test fun arrowKeysWorkTheMenuGroupsAndGuide() {
        val s = signIn()
        until("the guide") { s.live.channel != null }
        run(800)
        press(Key.DirectionDown); press(Key.DirectionDown)
        assertEquals(2, ui { s.live.row })
        press(Key.DirectionLeft) // To the groups.
        press(Key.DirectionDown); press(Key.Enter)
        run(500)
        assertTrue(ui { s.live.group }!!.endsWith("/2"), "group ${ui { s.live.group }}")
        press(Key.DirectionDown)
        assertEquals(1, ui { s.live.row }, "The keys should be back in the guide")
        press(Key.DirectionLeft); press(Key.DirectionLeft) // Through the groups to the side menu.
        picture("keys-menu")
        press(Key.DirectionRight); press(Key.DirectionRight); press(Key.DirectionDown)
        assertEquals(2, ui { s.live.row }, "And back again")
        press(MenuKey) // The channel menu, and down to the schedule.
        press(Key.DirectionDown)
        picture("keys-channel-menu")
        press(Key.Enter)
        until("the schedule") { model.stack.last() is Screen.Guide }
        press(Key.Escape)
    }

    private fun channel(n: Int) = Item(Kind.LIVE, "$n", "Channel $n", source = "s1:ann")

    @Test fun infoBarSwitchesToRecentChannels() {
        val s = signIn()
        until("the guide") { s.live.channel != null }
        ui { s.watched(channel(50)); s.watched(channel(6)); s.live.full = true }
        run(300)
        press(Key.DirectionRight); press(Key.DirectionRight)
        picture("live-recent")
        press(Key.Enter)
        assertEquals("Channel 50", ui { s.live.channel?.name }, "In another group")
    }

    @Test fun channelOpenedFromSearchSwitchesToRecentToo() {
        val s = signIn()
        until("the guide") { s.live.channel != null }
        ui { s.watched(channel(50)); s.watched(channel(6)); model.open(Screen.Play(listOf(channel(5)), 0)) }
        run(300)
        press(Key.DirectionRight); press(Key.DirectionRight)
        picture("search-recent")
        press(Key.Escape)
        assertTrue(ui { model.stack.last() is Screen.Play }, "Esc only closes the bar")
        press(Key.DirectionRight) // Brings the bar back, with nothing highlighted.
        press(Key.DirectionRight); press(Key.DirectionRight); press(Key.Enter)
        assertEquals(channel(50).key, ui { s.lastKey })
        run(300)
        click(110, 590) // The first of them, with the mouse.
        assertEquals(channel(6).key, ui { s.lastKey })
        press(Key.Escape)
        assertTrue(ui { model.stack.last() !is Screen.Play }, "With nothing highlighted, Esc closes the channel")
    }

    @Test fun arrowKeysWorkFilms() {
        val s = signIn()
        ui { s.section = Section.MOVIES }
        run(1200)
        ui { Desk.layers.last().clearFocus(true) } // As after clicking on nothing in particular.
        press(Key.DirectionDown); press(Key.DirectionRight); press(Key.DirectionRight)
        picture("keys-posters")
        repeat(14) { press(Key.DirectionDown) }
        picture("keys-posters-end")
        press(Key.Enter)
        val film = ui { model.stack.last() as Screen.Info }.item
        assertTrue(film.id.toInt() in 113..120, "Fourteen rows down with eight large posters across, not ${film.name}")
        run(600)
        picture("keys-film-page")
        press(Key.Enter)
        assertTrue(ui { model.stack.last() is Screen.Play }, "Play should be ready to press")
        press(Key.Escape)
        press(Key.Escape)
        run(300)
        press(Key.Enter)
        assertEquals(film, ui { model.stack.last() as Screen.Info }.item, "Back on the same poster")
        press(Key.Escape)
    }

    @Test fun arrowKeysWorkSettingsAndSearch() {
        val s = signIn()
        ui { s.section = Section.SETTINGS }
        run(800)
        press(Key.DirectionRight)
        repeat(15) { press(Key.DirectionUp) }
        press(Key.Enter) // Buffer, the first setting.
        picture("keys-setting")
        press(Key.DirectionDown); press(Key.Enter)
        assertEquals(Buffer.LARGE, ui { model.settings.buffer })
        repeat(15) { press(Key.DirectionDown) }
        picture("keys-settings-end")
        repeat(15) { press(Key.DirectionUp) }
        press(Key.Enter); press(Key.DirectionUp); press(Key.Enter)
        assertEquals(Buffer.NORMAL, ui { model.settings.buffer })

        // Refresh playlists, two above the last setting, after the provider moved.
        repeat(15) { press(Key.DirectionDown) }
        repeat(2) { press(Key.DirectionUp) }
        address = "http://127.0.0.1:18099"
        press(Key.Enter)
        until("a refresh") { model.session !== s && !model.refreshing }
        run(300)
        picture("keys-refreshed")
        val fresh = ui { model.session!! }
        assertTrue(fresh.sources.single().api.liveUrl("1", false).startsWith("http://127.0.0.1:18099/"), "The new address is used")
        assertEquals(Section.SETTINGS, ui { fresh.section })
        assertTrue("Refreshed at" in ui { model.refreshNote })
        address = "http://localhost:18098" // Nothing there.
        press(Key.Enter) // Still on the same setting.
        until("a failed refresh") { "Not refreshed" in model.refreshNote && !model.refreshing }
        assertTrue(ui { model.session === fresh && !model.busy }, "What was open stays open")
        address = "http://localhost:18099"
        ui { model.refreshPlaylists(); model.cancelRefresh() }
        run(1000)
        assertTrue(ui { model.session === fresh && !model.busy && !model.refreshing && model.refreshNote.isEmpty() }, "Cancelling changes nothing")
        run(300)

        ui { fresh.section = Section.SEARCH }
        until("search") { File(app.cacheDir, "search").list().orEmpty().isNotEmpty() }
        run(800)
        click(700, 50) // The search box.
        assertEquals(1, ui { Desk.boxes })
        type("film 7")
        run(2000)
        press(Key.DirectionDown); press(Key.DirectionDown); press(Key.DirectionUp)
        picture("keys-search")
        press(Key.Enter)
        assertEquals("Film 7", (ui { model.stack.last() } as Screen.Info).item.name)
        press(Key.Escape)
        run(300)
        repeat(3) { press(Key.DirectionUp) }
        assertEquals(1, ui { Desk.boxes }, "Up goes back to the search box")
    }

    @Test fun pinIsSetAndRemovedInSettings() {
        val s = signIn()
        fun saved() = ui { app.store.profiles.single().pin }
        ui { s.section = Section.SETTINGS }
        run(800)
        press(Key.DirectionRight)
        repeat(15) { press(Key.DirectionUp) }
        repeat(12) { press(Key.DirectionDown) }
        press(Key.Enter)
        run(300)
        assertEquals(1, ui { Desk.boxes }, "Only the new PIN is asked for")
        type("12"); press(Key.DirectionDown); repeat(3) { press(Key.DirectionRight) }; press(Key.Enter) // Save
        picture("pin-short")
        assertEquals("", saved(), "Two digits are not enough")
        press(Key.DirectionUp); type("34"); press(Key.DirectionDown); repeat(3) { press(Key.DirectionRight) }; press(Key.Enter)
        run(300)
        assertEquals("1234", saved())
        assertEquals("1234", ui { s.profile.pin })
        assertEquals(0, ui { Desk.boxes }, "The box closes")

        press(Key.Enter) // The same setting again.
        run(300)
        picture("pin-change")
        assertEquals(1, ui { Desk.boxes }, "The current PIN has the keyboard")
        type("0000"); repeat(2) { press(Key.DirectionDown) }; repeat(3) { press(Key.DirectionLeft) }; press(Key.Enter) // Remove PIN
        picture("pin-wrong")
        assertEquals("1234", saved(), "A wrong PIN changes nothing")
        repeat(2) { press(Key.DirectionUp) }
        type("1234"); repeat(2) { press(Key.DirectionDown) }; repeat(3) { press(Key.DirectionLeft) }; press(Key.Enter)
        run(300)
        assertEquals("", saved())
    }
    /** The version without a panel, using only the keyboard. The pretend panel must never be asked for anything. */
    @Test fun worksWithoutAPanel() {
        ownServers = true
        val panelAsked = java.util.concurrent.atomic.AtomicInteger()
        server.createContext("/api") { x -> panelAsked.incrementAndGet(); x.sendResponseHeaders(500, -1); x.close() }
        open()
        run(500)
        picture("own-sign-in")
        type("localhost:18099/"); press(Key.DirectionDown)
        type("ann"); press(Key.DirectionDown)
        type("wrong"); repeat(2) { press(Key.DirectionDown) }
        press(Key.Enter)
        until("a refusal") { model.error != null && !model.busy }
        assertTrue("wasn't accepted" in ui { model.error!! })
        ui { model.signIn("ann", "secret-pass", "Me", "http://") }
        assertTrue("address" in ui { model.error!! })
        ui { model.signIn("ann", "secret-pass", "Me", "localhost:18098") }
        until("no answer") { model.error != null && !model.busy }
        assertTrue("isn't answering" in ui { model.error!! })
        repeat(2) { press(Key.DirectionUp) }
        repeat(5) { press(Key.Backspace) }
        type("secret-pass"); repeat(2) { press(Key.DirectionDown) }
        press(Key.Enter)
        until("sign-in") { model.session != null }
        assertEquals("http://localhost:18099", ui { model.profiles.single().url })
        assertEquals("localhost", ui { model.session!!.sources.single().label })
        val film = Item(Kind.MOVIE, "7", "Film 7", ext = "mp4", source = ui { model.session!!.sources.single().id })

        // A second server that gave out the same username.
        ui { model.open(Screen.Servers); model.addLogin("ann", "other-pass", "127.0.0.1:18099") }
        until("a second server") { model.session!!.sources.size == 2 }
        run(300)
        picture("own-servers")
        assertEquals(Screen.Servers, ui { model.stack.last() })
        assertEquals(2, ui { model.session!!.sources.map { it.id }.toSet().size })
        ui { model.useSource(model.session!!.sources[0].id, false) }
        assertEquals(null, ui { model.session!!.api(film) }, "One server's film must not be asked of another")
        ui { model.useSource(model.session!!.allSources[0].id, true); model.removeLogin(model.session!!.profile.logins[1].key) }
        until("one server again") { model.session!!.sources.size == 1 && !model.busy }
        assertEquals("secret-pass", ui { model.profiles.single().password })
        press(Key.Escape)

        // Add-ons, starting from an empty Discover.
        ui { model.session!!.section = Section.DISCOVER }
        run(500)
        picture("own-discover-empty")
        ui { model.open(Screen.Addons) }
        run(400)
        type("http://localhost:18099/nothing"); press(Key.DirectionDown); press(Key.Enter)
        until("no add-on there") { model.error != null && !model.busy }
        assertEquals(0, ui { model.session!!.addons.size })
        ui { model.addAddon("http://localhost:18099/empty/manifest.json") }
        until("an add-on of no use") { "Nothing has no" in model.error.orEmpty() && !model.busy }
        ui { model.addAddon("http://localhost:18099/lists/configure") }
        until("the add-on") { model.session!!.addons.size == 1 && !model.busy }
        run(300)
        picture("own-addons")
        ui { model.addAddon("http://localhost:18099/lists/manifest.json") }
        assertTrue("already" in ui { model.error!! })
        press(Key.Escape)
        assertEquals(Section.DISCOVER, ui { model.session!!.section })
        run(1200)
        picture("own-discover")
        assertEquals("My lists", ui { model.session!!.addons.single().addon.name })

        // All of it is kept, and nothing private is readable.
        val again = StreamBoxApp()
        assertEquals("http://localhost:18099/lists/manifest.json", again.store.addons.single().url)
        assertEquals("http://localhost:18099", again.store.profiles.single().url)
        val saved = File(dataFolder, "streambox.json").readText()
        assertTrue("secret-pass" !in saved && "/lists" !in saved && "18099" !in saved, "Private addresses in $saved")
        ui { model.removeAddon(model.session!!.addons.single().addon.id) }
        assertEquals(0, StreamBoxApp().store.addons.size)
        assertEquals(0, panelAsked.get(), "There is no panel to ask")
    }

    @Test fun readsAddressesAsPeoplePasteThem() {
        fun server(text: String) = ServerLink.read(text)?.let { listOf(it.url, it.username, it.password).filter(String::isNotEmpty).joinToString(" ") }
        assertEquals("http://tv.example.com:8080", server(" tv.example.com:8080/ "))
        assertEquals("https://tv.example.com", server("https://TV.example.com"))
        assertEquals("http://tv.example.com:8080 ann p&w", server("http://tv.example.com:8080/get.php?username=ann&password=p%26w&type=m3u_plus&output=ts"))
        assertEquals("http://tv.example.com/sub", server("http://tv.example.com/sub/player_api.php"))
        assertEquals(null, server("not an address"))
        assertEquals(null, server("ftp://tv.example.com"))
        assertEquals("https://a.example.com/key=1%7C2/manifest.json", addonAddress("stremio://a.example.com/key=1%7C2/manifest.json"))
        assertEquals("https://a.example.com/manifest.json", addonAddress("https://a.example.com/"))
        assertEquals("https://a.example.com/x/manifest.json", addonAddress("a.example.com/x/configure"))
        assertEquals(null, addonAddress("two words"))
    }

    @Test fun playsLiveTv() {
        assumeTrue("Set STREAMBOX_MEDIA to a folder of clips", media?.isDirectory == true)
        val s = signIn()
        val t = System.currentTimeMillis()
        until("a live picture") { Sound.players.isNotEmpty() && player.frame != null }
        println("PC live picture after ${System.currentTimeMillis() - t} ms, ${ui { "${player.frame!!.width}x${player.frame!!.height}" }}")
        until("sound details") { player.quality.size >= 3 }
        println("PC live quality ${ui { player.quality }} audio ${ui { player.audioTracks.map { it.name } }}")
        assertTrue("5.1" in ui { player.quality } && "FHD" in ui { player.quality })
        run(4000)
        picture("live-guide")
        press(Key.Enter)
        assertTrue(ui { s.live.full })
        press(Key.DirectionRight)
        picture("live-full")
        measure("live 1080p full window")
        press(Key.Escape)
        assertTrue(ui { !s.live.full }, "Esc goes back to the guide")
        // Holding Enter, the menu key and a right click all open the channel menu; Esc closes it and nothing else.
        press(Key.Enter, times = 5)
        picture("channel-menu")
        press(Key.Escape)
        press(Key.DirectionDown); press(Key.Enter)
        assertEquals(0, ui { s.favourites.size }, "Esc should have closed the menu")
        until("the second channel") { s.live.channel?.name == "Old 4:3 channel" && player.frame != null }
        until("its shape") { "SD" in player.quality }
        println("PC sd frame ${ui { "${player.frame!!.width}x${player.frame!!.height} shape ${player.shape}" }} ${ui { player.quality }}")
        assertTrue(ui { Sound.players.size } == 1 && asked.last().contains("StreamBox/"))
        press(Key.DirectionDown); press(Key.Enter)
        until("giving up on a broken channel", 40) { asked.any { "/3." in it } && System.currentTimeMillis() - lastAsked > 4000 }
        picture("live-broken")
        assertTrue(asked.any { "/3.m3u8" in it }, "It should try the other format too")
    }

    /** With the real player: the picture stays, the channel is recorded, and playing goes on from there. */
    @Test fun pausesLiveTv() {
        assumeTrue("Set STREAMBOX_MEDIA to a folder of clips", media?.isDirectory == true)
        val s = signIn()
        until("a live picture") { Sound.players.isNotEmpty() && player.frame != null }
        press(Key.Enter)
        run(2000)
        val recordings = LivePause.folder(app.cacheDir)
        fun size() = recordings.walk().filter { it.isFile }.sumOf { it.length() }
        val before = asked.count { "/1.ts" in it }
        press(Key.Spacebar)
        run(3000)
        assertTrue(ui { player.frame != null && !player.active && player.holding }, "The last picture should stay")
        assertEquals(before + 1, asked.count { "/1.ts" in it }, "One new connection, to record")
        val early = size()
        assertTrue(early > 100_000, "Only $early bytes recorded")
        picture("live-paused")
        press(Key.Spacebar)
        until("the recording to play") { player.playing && player.position > 0 && player.frame != null }
        run(1500)
        press(Key.DirectionRight)
        picture("live-behind")
        press(Key.Spacebar) // Again, this time in the recording.
        run(1500)
        val at = ui { player.position }
        run(1000)
        assertEquals(at, ui { player.position }, "Paused in the recording")
        press(Key.Enter) // Enter carries on too.
        until("it to carry on") { player.position > at }
        press(MenuKey)
        picture("live-pause-menu")
        press(Key.Escape)
        assertEquals(before + 1, asked.count { "/1.ts" in it }, "Still the same connection")
        press(Key.Escape); press(Key.DirectionDown); press(Key.Enter) // Another channel.
        until("the other channel") { s.live.channel?.name == "Old 4:3 channel" && player.frame != null }
        assertEquals(0, size(), "The recording is thrown away")
    }

    @Test fun clickingAProgrammeSetsAReminder() {
        val s = signIn()
        until("the guide") { s.live.channel != null && s.schedules.isNotEmpty() }
        run(800)
        click(1150, 300)
        picture("reminder-menu")
        press(Key.Enter)
        assertEquals(1, ui { s.reminders.size })
        picture("reminder-set")
        val channel = channel(50)
        val now = System.currentTimeMillis() / 1000
        ui { s.section = Section.MOVIES; s.toggleReminder(channel, Programme("The match", "", "", now + 20, now + 3000, false)) }
        run(6000)
        picture("reminder-popup")
        press(Key.Enter)
        until("the channel") { s.section == Section.LIVE && s.live.channel?.key == channel.key && s.live.full }
        run(500)
        press(Key.Escape)
        assertTrue(ui { !s.live.full }, "The keys still work afterwards")
    }

    /** The clip is grey with a red line along the top, blue along the bottom and green down the right. */
    @Test fun showsTheWholePictureAndNothingElse() {
        assumeTrue("Set STREAMBOX_MEDIA to a folder of clips", media?.isDirectory == true)
        org.jetbrains.skiko.Library.load() // The window normally does this.
        val p = ui { VlcPlayer(Settings()).also { it.open("http://localhost:18099/live/ann/x/4.ts") } }
        val end = System.currentTimeMillis() + 15_000
        while (ui { p.frame == null || p.quality.isEmpty() } && System.currentTimeMillis() < end) Thread.sleep(5)
        val colours = ui {
            val image = assertNotNull(p.frame, "No picture; ${p.quality} ${p.position}")
            val b = org.jetbrains.skia.Bitmap.makeFromImage(image)
            listOf(b.getColor(900, 0), b.getColor(900, image.height - 1), b.getColor(image.width - 3, 500), b.getColor(900, 500)).map { c -> listOf(16, 8, 0).map { (c shr it and 0xFF) / 86 } }
        }
        assertEquals(16f / 9, ui { p.shape }, 0.001f)
        ui { p.release() }
        assertEquals(listOf(listOf(2, 0, 0), listOf(0, 0, 2), listOf(0, 2, 0), listOf(1, 1, 1)), colours)
    }

    /** Silent Matroska with two soundtracks: French, marked as the default, then English. */
    private fun twoLanguages(seconds: Int = 5): ByteArray {
        fun join(vararg parts: ByteArray) = java.io.ByteArrayOutputStream().also { o -> parts.forEach(o::write) }.toByteArray()
        fun bytes(n: Long, size: Int) = ByteArray(size) { (n shr (8 * (size - 1 - it))).toByte() }
        fun el(id: Long, body: ByteArray) = join(bytes(id, (1..4).first { id shr (8 * it) == 0L }), byteArrayOf(1), bytes(body.size.toLong(), 7), body)
        fun num(id: Long, n: Long) = el(id, bytes(n, 4))
        fun real(id: Long, n: Double) = el(id, bytes(n.toRawBits(), 8))
        fun text(id: Long, s: String) = el(id, s.toByteArray())
        fun track(n: Long, language: String, default: Long) = el(0xAE, join(num(0xD7, n), num(0x73C5, n), num(0x83, 2), num(0x88, default), num(0x9C, 0), text(0x22B59C, language),
            text(0x86, "A_PCM/INT/LIT"), el(0xE1, join(real(0xB5, 8000.0), num(0x9F, 1), num(0x6264, 16)))))
        val head = el(0x1A45DFA3, join(num(0x4286, 1), num(0x42F7, 1), num(0x42F2, 4), num(0x42F3, 8), text(0x4282, "matroska"), num(0x4287, 4), num(0x4285, 2)))
        val info = el(0x1549A966, join(num(0x2AD7B1, 1_000_000), real(0x4489, seconds * 1000.0), text(0x4D80, "test"), text(0x5741, "test")))
        val sound = (0L until seconds * 1000L step 100).map { t -> el(0x1F43B675, join(num(0xE7, t), *(1..2).map { n -> el(0xA3, byteArrayOf((0x80 or n).toByte(), 0, 0, 0x80.toByte()) + ByteArray(1600)) }.toTypedArray())) }
        return join(head, el(0x18538067, join(info, el(0x1654AE6B, join(track(1, "fre", 1), track(2, "eng", 0))), *sound.toTypedArray())))
    }

    /** With the real player: the question comes up in the last seconds, and can be sent away or taken up. */
    @Test fun offersTheNextEpisodeDuringTheCredits() {
        val s = signIn()
        val show = Item(Kind.SERIES, "9", "Great Show", source = "s1:ann")
        val all = (1..4).map { Item(Kind.SERIES, "90$it", "Great Show - Part $it", ext = "mkv", source = "s1:ann", note = "S1 E$it") }
        fun nearTheEnd(id: String) {
            until("episode $id") { asked.any { "/$id.mkv" in it } && player.duration > 90_000 && player.position in 300..50_000 }
            ui { player.seek(95_600) }
            until("its last seconds") { player.position > 95_100 }
            run(1300)
        }
        ui { model.open(Screen.Play(all, 0, series = show)) }
        nearTheEnd("901")
        picture("next-up")
        press(Key.Escape) // Keep watching.
        assertTrue(ui { model.stack.last() is Screen.Play && player.playing }, "Only the question closes")
        assertTrue(asked.none { "/902.mkv" in it })
        nearTheEnd("902") // Reached by itself at the end.
        assertEquals("S1 E2", ui { s.continuing(Kind.SERIES).single().item.note }, "The first counts as watched")
        assertEquals(listOf(true, false), ui { all.take(2).map { s.isWatched(it.key) } })
        press(Key.Enter) // Without waiting for the end.
        ui { model.change(model.settings.copy(autoNext = false)) }
        nearTheEnd("903")
        press(Key.Escape)
        until("the end") { !player.active }
        run(1500)
        picture("next-question")
        assertTrue(asked.none { "/904.mkv" in it }, "It was told to ask first")
        press(Key.Enter)
        until("the fourth") { asked.any { "/904.mkv" in it } }
        press(Key.Escape)
    }

    /** From an add-on, the same source is found again for the next episode, though another is listed first. */
    @Test fun carriesOnWithTheSameSource() {
        panelAddons = ""","addons":[{"id":"b","name":"Binge","url":"http://localhost:18099/binge/manifest.json"}]"""
        val s = signIn()
        val title = Title("b", "series", "tt5", "Binge Show", "", null, "", "")
        val (one, two) = kotlinx.coroutines.runBlocking { s.about(title) }.videos
        val link = kotlinx.coroutines.runBlocking { s.links("series", one.id) }.single().second.list.last()
        assertEquals("binge|hd", link.group)
        ui { model.open(Screen.Episode(title, one)); model.open(Screen.Play(listOf(Item(Kind.SERIES, one.id, "Binge Show")), 0, link = link, title = title, video = one)) }
        until("the first") { Sound.players.isNotEmpty() && player.duration > 90_000 && player.position in 300..50_000 }
        ui { player.seek(96_500) }
        until("the second") { asked.any { "/b2-" in it } }
        until("it to play") { Sound.players.isNotEmpty() && player.duration > 90_000 && player.position in 300..50_000 }
        val now = ui { model.stack.toList() }
        assertEquals("http://localhost:18099/series/ann/x/b2-hd.mkv", (now.last() as Screen.Play).link!!.url)
        assertEquals(Screen.Episode(title, two), now[now.size - 2])
        assertEquals(1, now.count { it is Screen.Play })
        assertEquals(two.id, ui { s.watching.single().video!!.id }, "The first counts as watched")
        assertEquals(listOf(true, false), ui { listOf(one, two).map { s.isWatched(title, it) } })
        press(Key.Escape)
    }

    /** With the real player, for a show on the user's own server, found by its name. */
    @Test fun skipsIntrosAndCredits() {
        val s = signIn()
        val show = Item(Kind.SERIES, "9", "EN - Great Show (2020)", source = "s1:ann")
        val episode = Item(Kind.SERIES, "901", "Part 1", ext = "mkv", source = "s1:ann", note = "S1 E1")
        fun play() { ui { model.open(Screen.Play(listOf(episode), 0, restart = true, series = show)) }; until("playing") { Sound.players.isNotEmpty() && player.duration > 90_000 && player.position in 300..30_000 } }
        play()
        until("the intro") { player.position > 2100 }
        run(1200)
        picture("skip-intro")
        press(Key.Enter)
        until("after the intro") { player.position > 40_300 }
        assertTrue(ui { player.position < 50_000 && player.playing }, "at ${ui { player.position }}")
        press(Key.Enter) // Nothing on offer, so this pauses as usual.
        until("pause") { !player.playing }
        press(Key.Escape)
        ui { model.change(model.settings.copy(skipMode = SkipMode.AUTO)) }
        play()
        until("skipping by itself") { player.position > 40_300 }
        ui { player.seek(10_000) }
        until("going back") { player.position in 10_000..20_000 }
        run(2000)
        assertTrue(ui { player.position } < 25_000, "Going back to watch the intro is allowed")
        ui { player.seek(59_500) }
        until("skipping the credits") { player.position > 80_100 }
        press(Key.Escape)
        ui { s.section = Section.MOVIES; model.change(model.settings.copy(skipMode = SkipMode.OFF)) }
        play()
        run(3500)
        picture("skip-off")
        assertTrue(ui { player.position } < 30_000)
        press(Key.Escape)
    }

    /** Stands in for a secure address whose certificate Windows has yet to install. */
    @Test fun triesAgainOnceWindowsHasTheCertificate() {
        val there = java.util.concurrent.atomic.AtomicBoolean()
        server.createContext("/secure") { x ->
            val b = twoLanguages()
            try { if (there.get()) { x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.write(b) } else x.sendResponseHeaders(404, -1) } catch (_: IOException) { }
            x.close()
        }
        val usual = Certificates.fetch
        var fetched = 0
        var errors = 0
        fun wait(what: String, done: () -> Boolean) { val end = System.currentTimeMillis() + 15_000; while (!ui(done)) { if (System.currentTimeMillis() > end) error("Waited for: $what"); Thread.sleep(20) } }
        val p = ui { VlcPlayer(Settings()).also { it.onError = { errors++ } } }
        try {
            Certificates.fetch = { _, _ -> fetched++; false }
            ui { p.open("http://localhost:18099/secure/never.mkv") }
            wait("giving up") { errors == 1 }
            assertTrue(ui { !p.active && !p.buffering })
            ui { p.open("http://localhost:18099/secure/never.mkv") }
            wait("giving up again") { errors == 2 }
            assertEquals(1, fetched, "Windows is only asked once about each address")
            Certificates.fetch = { _, _ -> fetched++; there.set(true); true }
            ui { p.open("http://localhost:18099/secure/later.mkv") }
            wait("playing after all") { p.position > 0 }
            assertEquals(2 to 2, fetched to errors)
        } finally { Certificates.fetch = usual; ui { p.release() } }
    }

    /** Needs the internet and an address whose certificate this PC lacks, so it only runs when given one. */
    @Test fun getsAMissingCertificateFromWindows() {
        val url = System.getenv("STREAMBOX_CERTIFICATE")
        assumeTrue("Set STREAMBOX_CERTIFICATE to a secure address", url != null)
        assertTrue(Certificates.askWindows(url, emptyMap()), "Windows should have installed one")
        assertTrue(!Certificates.askWindows(url, emptyMap()), "And then has nothing to add")
    }

    @Test fun picksEnglishSound() {
        fun chosen(settings: Settings): String {
            val p = ui { VlcPlayer(settings).also { it.open("http://localhost:18099/two.mkv") } }
            val end = System.currentTimeMillis() + 15_000
            while (ui { p.audioTracks.size < 2 || p.audioTrack < 0 || p.position == 0L }) { if (System.currentTimeMillis() > end) error("No sound; ${ui { p.audioTracks.map { it.name } }} ${ui { p.audioTrack }} ${ui { p.position }}"); Thread.sleep(20) }
            Thread.sleep(300)
            println("PC sound tracks ${ui { p.audioTracks.map { "${it.id} ${it.name}" } }}, chosen ${ui { p.audioTrack }}")
            return ui { p.audioTracks.single { it.id == p.audioTrack }.name.also { p.release() } }
        }
        val english = chosen(Settings())
        assertTrue("English" in english, english)
        val own = chosen(Settings(englishAudio = false))
        assertTrue("French" in own, own)
    }

    @Test fun playsFilms() {
        assumeTrue("Set STREAMBOX_MEDIA to a folder of clips", media?.isDirectory == true)
        val s = signIn()
        ui { s.section = Section.MOVIES }
        run(1500)
        picture("movies")
        fun film(n: Int) = Item(Kind.MOVIE, "$n", "Film $n", ext = if (n == 2) "mkv" else "mp4", source = "s1:ann")
        ui { model.open(Screen.Play(listOf(film(1)), 0)) }
        until("a film picture") { player.frame != null && player.position > 500 }
        assertTrue(ui { player.duration } in 51_000..53_000, "duration ${ui { player.duration }}")
        press(Key.DirectionRight); press(Key.DirectionRight)
        until("skipping ahead") { player.position > 20_500 && !player.buffering }
        run(1500)
        measure("film 1080p")
        press(Key.Spacebar)
        until("pause") { !player.playing }
        val at = ui { player.position }
        picture("film-paused")
        run(1000)
        assertEquals(at, ui { player.position })
        press(Key.Escape)
        run(100)
        val kept = ui { s.progress.single() }
        assertTrue(kept.position in 20_000..45_000, "kept ${kept.position}")
        ui { model.open(Screen.Play(listOf(film(1)), 0)) }
        until("carrying on where it was left") { player.frame != null && player.position > 1000 }
        assertTrue(ui { player.position } > kept.position - 5000, "resumed at ${ui { player.position }}, kept ${kept.position}")
        ui { player.seek(player.duration - 2500) }
        until("closing at the end") { model.stack.last() !is Screen.Play }
        assertEquals(0, ui { s.progress.size })
        run(200)

        ui { model.open(Screen.Play(listOf(film(2)), 0)) }
        until("subtitles") { player.textTracks.isNotEmpty() && player.position > 1500 }
        println("PC subtitles ${ui { player.textTracks.map { it.name } }}, chosen ${ui { player.textTrack }}")
        println("PC sound tracks ${ui { player.audioTracks.map { it.name } }}, chosen ${ui { player.audioTrack }}")
        press(MenuKey)
        picture("options")
        press(Key.Escape)
        assertTrue(ui { model.stack.last() is Screen.Play }, "Esc should only close the menu")
        ui { player.pickText(player.textTracks.first()); player.pickAudio(player.audioTracks.last()) }
        run(3500)
        assertEquals(ui { player.audioTracks.last().id }, ui { player.audioTrack })
        picture("film-subtitles")
        press(Key.Escape)
    }

    /** Opens the real window on this PC's screen for a few seconds, so it only runs when STREAMBOX_OPEN=last asks for it. */
    @Test fun opensOnTheWholeRealScreen() {
        assumeTrue("Set STREAMBOX_OPEN=last to open a real window", System.getenv("STREAMBOX_OPEN") == "last" && media?.isDirectory == true)
        val s = signIn()
        until("a channel") { s.live.channel != null }
        ui { scene?.close(); scene = null; Sound.players.toList().forEach { it.release() } }
        Thread { main() }.apply { isDaemon = true }.start()
        fun wait(what: String, done: () -> Boolean) { val end = System.currentTimeMillis() + 15_000; while (!ui(done)) { if (System.currentTimeMillis() > end) error("Waited for: $what"); Thread.sleep(20) } }
        fun frame() = java.awt.Frame.getFrames().firstOrNull { it.isShowing && it.title == "StreamBox" }
        wait("the window") { frame() != null }
        val screen = java.awt.Toolkit.getDefaultToolkit().screenSize
        val first = ui { frame()!!.size }
        wait("a live picture") { Sound.players.lastOrNull()?.frame != null }
        Thread.sleep(1500)
        // What Windows itself says, and a picture of this window alone, never of the rest of the screen.
        val hwnd = com.sun.jna.platform.win32.WinDef.HWND(com.sun.jna.Native.getComponentPointer(frame()!!))
        val user = com.sun.jna.platform.win32.User32.INSTANCE
        val monitor = com.sun.jna.platform.win32.WinUser.MONITORINFO().also { user.GetMonitorInfo(user.MonitorFromWindow(hwnd, 2), it) }.rcMonitor
        fun check(whenever: String) {
            val client = com.sun.jna.platform.win32.WinDef.RECT().also { user.GetClientRect(hwnd, it) }
            val outer = com.sun.jna.platform.win32.WinDef.RECT().also { user.GetWindowRect(hwnd, it) }
            println("PC window $whenever: outer $outer client ${client.right}x${client.bottom} monitor $monitor style ${Integer.toHexString(user.GetWindowLong(hwnd, -16))}")
            assertEquals(monitor.toString(), outer.toString(), "The whole screen $whenever")
            assertEquals(monitor.right - monitor.left to monitor.bottom - monitor.top, client.right to client.bottom, "No title bar or edges $whenever")
        }
        try {
            assertEquals(screen, first, "Full from the first moment")
            check("after opening")
            photograph(hwnd, screen.width, screen.height, File("build/screens/real-window.png"))
            ui { frame()!!.extendedState = java.awt.Frame.ICONIFIED }
            Thread.sleep(800)
            ui { frame()!!.extendedState = java.awt.Frame.NORMAL }
            Thread.sleep(1200)
            check("after minimising")
        } finally { ui { frame()?.isVisible = false } }
    }

    private fun photograph(window: com.sun.jna.platform.win32.WinDef.HWND, w: Int, h: Int, file: File) {
        val user = com.sun.jna.platform.win32.User32.INSTANCE
        val gdi = com.sun.jna.platform.win32.GDI32.INSTANCE
        val from = user.GetDC(window)
        val dc = gdi.CreateCompatibleDC(from)
        val bitmap = gdi.CreateCompatibleBitmap(from, w, h)
        val old = gdi.SelectObject(dc, bitmap)
        user.PrintWindow(window, dc, 2) // 2 includes what the graphics card draws.
        gdi.SelectObject(dc, old)
        val info = com.sun.jna.platform.win32.WinGDI.BITMAPINFO().apply { bmiHeader.biWidth = w; bmiHeader.biHeight = -h; bmiHeader.biPlanes = 1; bmiHeader.biBitCount = 32; bmiHeader.biCompression = 0 }
        val bits = com.sun.jna.Memory(w * h * 4L)
        gdi.GetDIBits(dc, bitmap, 0, h, bits, info, 0)
        val image = java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB)
        image.setRGB(0, 0, w, h, bits.getIntArray(0, w * h), 0, w)
        javax.imageio.ImageIO.write(image, "png", file)
        gdi.DeleteObject(bitmap); gdi.DeleteDC(dc); user.ReleaseDC(window, from)
    }
    /** How smoothly it plays, and what it costs. */
    private fun measure(what: String) {
        val os = ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean
        val cpu = os.processCpuTime
        val start = System.nanoTime()
        var last: Any? = null
        var frames = 0
        while (System.nanoTime() - start < 5_000_000_000) { ui { if (player.frame !== last) { frames++; last = player.frame } }; Thread.sleep(8) }
        val time = System.nanoTime() - start
        println("PC $what: ${"%.1f".format(frames * 1e9 / time)} pictures a second, ${"%.0f".format((os.processCpuTime - cpu) * 100.0 / time / os.availableProcessors)}% of the processor")
    }
}