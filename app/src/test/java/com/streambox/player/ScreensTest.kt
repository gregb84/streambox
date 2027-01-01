package com.streambox.player

import androidx.compose.ui.test.hasContentDescription
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.requestFocus
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Opens the real screens at TV size against two pretend servers whose channel and group ids clash. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-hdpi")
class ScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun provider(tag: String) = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val now = System.currentTimeMillis() / 1000
                val url = request.requestUrl!!
                val group = url.queryParameter("category_id")
                val body = when (url.queryParameter("action")) {
                    "get_live_categories", "get_vod_categories", "get_series_categories" ->
                        """[{"category_id":"1","category_name":"News"},{"category_id":"2","category_name":"Sport"}]"""
                    "get_live_streams" -> listOf("1", "2").filter { group == null || it == group }
                        .joinToString(",", "[", "]") { """{"stream_id":$it,"name":"$tag channel $it","category_id":"$it"}""" }
                    "get_simple_data_table" -> """{"epg_listings":[{"title":"$tag show","start":"","start_timestamp":"${now - 600}","stop_timestamp":"${now + 3000}"}]}"""
                    else -> return if (url.encodedPath == "/player_api.php") MockResponse().setBody("[]") else MockResponse().setResponseCode(404)
                }
                return MockResponse().setBody(body)
            }
        }
        start()
    }

    private val one = provider("One")
    private val two = provider("Two")
    private lateinit var app: StreamBoxApp
    private lateinit var model: AppModel
    private val profile = Profile("p", "Me", "ann", "x", "s1", "", extra = listOf(Account("bob", "y")))

    private fun source(web: MockWebServer, id: String, name: String, user: String) =
        Source("$id:$user", name, user, Xtream(app.http, Server(id, name, web.url("/").toString().trimEnd('/')), user, "x", "$id:$user"))

    private fun session(count: Int = 2) = Session(profile, listOf(source(one, "s1", "Alpha", "ann"), source(two, "s2", "Beta", "bob")).take(count), emptyMap(), app.store)

    private val realKey = IntroDb.tmdbKey

    @Before fun setUp() {
        IntroDb.tmdbKey = "" // Nothing made up here is looked up for real.
        ownServers = false // Whichever version is being built.
        app = rule.activity.application as StreamBoxApp
        model = AppModel(app)
    }

    @After fun tearDown() { IntroDb.tmdbKey = realKey; one.shutdown(); two.shutdown() }

    /** The simulator starts in touch mode, where buttons can't take focus. A TV doesn't. */
    private val remote = object : InputModeManager {
        override val inputMode = InputMode.Keyboard
        override fun requestInputMode(inputMode: InputMode) = inputMode == InputMode.Keyboard
    }

    private fun show(screen: @androidx.compose.runtime.Composable () -> Unit) = rule.setContent {
        MaterialTheme(darkColorScheme(primary = Accent, onPrimary = OnAccent, background = Ground, surface = Panel, onSurface = Ink, onBackground = Ink)) {
            CompositionLocalProvider(LocalInputModeManager provides remote) { Box(Modifier.fillMaxSize().background(Backdrop)) { screen() } }
        }
    }

    private fun waitFor(text: String) = rule.waitUntil(15_000) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    private fun picture(name: String) {
        rule.waitForIdle()
        val view = rule.activity.window.decorView
        rule.runOnUiThread {
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            File("build/screens").apply { mkdirs() }.resolve("$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test fun mergesServersAndKeepsThemApart() = runBlocking {
        val s = session()
        assertEquals(listOf("Alpha · News", "Alpha · Sport", "Beta · News", "Beta · Sport"), s.categories(Kind.LIVE).map(s::title))
        assertEquals(listOf("One channel 1", "One channel 2", "Two channel 1", "Two channel 2"), s.items(Kind.LIVE, null).map { it.name })
        val beta = s.items(Kind.LIVE, "s2:bob/1").single()
        assertEquals("Two channel 1", beta.name)
        assertTrue(s.api(beta)!!.liveUrl(beta.id, false).startsWith(two.url("/live/bob/").toString()))
        s.toggleFavourite(beta)
        assertTrue(s.isFavourite(beta) && !s.isFavourite(s.items(Kind.LIVE, "s1:ann/1").single()))
        // Kept but hidden while that server is away.
        assertEquals(emptyList<Item>(), session(1).favourites)
        assertEquals(listOf(beta.key), session().favourites.map { it.key })
    }

    @Test fun oneServerDownStillShowsTheOther() = runBlocking {
        val s = session()
        two.shutdown()
        assertEquals(listOf("Alpha · News", "Alpha · Sport"), s.categories(Kind.LIVE).map(s::title))
        assertEquals(2, s.items(Kind.LIVE, null).size)
    }

    @Test fun olderFavouritesStayWithTheirServer() {
        app.store.setFavourites("p", listOf(Item(Kind.LIVE, "1", "Old")))
        assertEquals("LIVE:s1:ann/1", session().favourites.single().key)
        assertEquals("s1:ann", app.store.favourites("p").single().source)
    }

    @Test fun reopensWhereLiveTvWasLeft() {
        session().let { s -> runBlocking { s.leftOffAt("s2:bob/2", s.items(Kind.LIVE, "s2:bob/2").single()) } }
        val s = session()
        show { HomeScreen(model, s) }
        waitFor("Two show")
        assertEquals("Two channel 2", s.live.channel?.name)
        picture("live")
    }

    @Test fun remoteOpensChannelMenuAndOptions() {
        val s = session()
        show { HomeScreen(model, s) }
        waitFor("One show")
        rule.waitUntil(15_000) { s.live.channel != null }
        rule.runOnUiThread { rule.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU)) }
        waitFor("Audio, subtitles and picture")
        rule.onNodeWithText("Audio, subtitles and picture").performClick()
        waitFor("Picture size")
        rule.onNodeWithText("Zoom").performClick()
        rule.waitForIdle()
        assertEquals(Picture.ZOOM, app.store.settings.picture)
    }

    @Test fun settingsChangeAndPersist() {
        val s = session()
        s.section = Section.SETTINGS
        show { HomeScreen(model, s) }
        waitFor("Buffer")
        picture("settings")
        rule.onNodeWithText("Buffer").performClick()
        waitFor("Large")
        rule.onNode(hasText("Large") and !hasText("Poster size")).performClick() // The Poster size row says Large too.
        rule.onNodeWithText("Guide time offset").performScrollTo().performClick()
        waitFor("+0:30")
        rule.onNodeWithText("+0:30").performClick()
        rule.waitForIdle()
        assertEquals(Settings(guideShift = 30, buffer = Buffer.LARGE), app.store.settings)
    }

    @Test fun groupsHideAndMove() {
        val s = session()
        show { GroupsScreen(s, Kind.LIVE) }
        waitFor("Hide server")
        rule.onAllNodesWithText("Hide")[0].performClick()
        rule.waitForIdle()
        rule.onAllNodesWithText("Top")[3].performClick() // Sport, on Beta
        rule.waitForIdle()
        rule.onAllNodesWithText("Move up")[1].performClick()
        rule.waitForIdle()
        picture("groups")
        val names = runBlocking { session().run { arrangement(Kind.LIVE).visible(categories(Kind.LIVE)).map(::title) } }
        assertEquals(listOf("Beta · Sport", "Beta · News", "Alpha · Sport"), names)
    }

    private fun press(vararg codes: Int) = codes.forEach { code ->
        rule.runOnUiThread { for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) rule.activity.dispatchKeyEvent(KeyEvent(action, code)) }
        rule.waitForIdle()
    }

    @Test fun serversFoldInTheGuideWithTheRemote() {
        val s = session()
        show { HomeScreen(model, s) }
        waitFor("One show")
        press(KeyEvent.KEYCODE_DPAD_LEFT) // Opens the groups, on Alpha's News.
        waitFor("▾  Beta")
        picture("groups-open")
        press(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_CENTER)
        waitFor("▸  Alpha  (2)")
        assertEquals(1, rule.onAllNodesWithText("Sport").fetchSemanticsNodes().size)
        picture("groups-folded")
        press(KeyEvent.KEYCODE_DPAD_CENTER) // Still on the heading, so this opens it again.
        waitFor("▾  Alpha")
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        waitFor("▸  Alpha  (2)")
        assertEquals(listOf("server:s1:ann", "server:s2:bob", "s2:bob/1", "s2:bob/2"), runBlocking { session().run { lines(categories(Kind.LIVE)) } }.map { it.key })
    }

    @Test fun serversFoldInFullScreen() {
        val s = session()
        s.live.full = true
        show { HomeScreen(model, s) }
        rule.waitUntil(15_000) { s.live.channel != null }
        press(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_CENTER)
        waitFor("▸  Alpha  (2)")
        picture("full-folded")
        press(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("s2:bob/1", s.live.group)
    }

    @Test fun infoBarSwitchesToRecentChannels() {
        val s = session()
        val all = runBlocking { s.items(Kind.LIVE, null) }.associateBy { it.name }
        listOf("Two channel 1", "One channel 2", "One channel 1").forEach { s.watched(all.getValue(it)) }
        s.live.full = true
        show { HomeScreen(model, s) }
        rule.waitUntil(15_000) { s.live.channel != null }
        assertEquals("One channel 1", s.live.channel?.name)
        fun bar() = rule.onAllNodesWithText("Last watched", substring = true).fetchSemanticsNodes().isNotEmpty()
        fun showBar() { if (!bar()) press(KeyEvent.KEYCODE_DPAD_CENTER); assertTrue(bar()) }
        showBar()
        press(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT)
        picture("info-recent")
        press(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("On another server and in another group", "Two channel 1", s.live.channel?.name)
        showBar()
        press(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("Straight back", "One channel 1", s.live.channel?.name)
        showBar()
        press(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_BACK)
        assertTrue("Back only closes the bar", s.live.full && !bar())
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue(bar())
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue("OK with nothing highlighted still hides the bar", !bar() && s.live.channel?.name == "One channel 1")
    }

    @Test fun channelOpenedFromSearchSwitchesToRecentToo() {
        val s = session()
        val all = runBlocking { s.items(Kind.LIVE, null) }.associateBy { it.name }
        listOf("Two channel 1", "One channel 2").forEach { s.watched(all.getValue(it)) }
        show { PlayerScreen(model, s, Screen.Play(listOf(all.getValue("One channel 1")), 0)) {} }
        fun bar() = rule.onAllNodesWithText("Last watched", substring = true).fetchSemanticsNodes().isNotEmpty()
        rule.waitUntil(15_000) { rule.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty() }
        if (!bar()) press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue(bar())
        press(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("Two channel 1", all.values.first { it.key == s.lastKey }.name)
    }

    @Test fun oneServerHasNoHeading() {
        val s = session(1)
        assertEquals(listOf("s1:ann/1", "s1:ann/2"), runBlocking { s.lines(s.categories(Kind.LIVE)) }.map { it.key })
    }

    @Test fun searchFindsThingsOnEveryServer() {
        val s = session()
        s.section = Section.SEARCH
        show { HomeScreen(model, s) }
        waitFor("Type at least 2 letters")
        rule.onNode(hasSetTextAction()).performTextInput("ch")
        waitFor("Two channel 2")
        rule.onNode(hasSetTextAction()).performTextInput("annel")
        waitFor("Two channel 2")
        waitFor("One channel 1")
        picture("search")
        rule.onNode(hasSetTextAction()).performTextInput("zzz")
        waitFor("Nothing matches")
    }

    @Test fun guideShowsManyChannels() {
        val plain = one.dispatcher
        one.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                if (request.requestUrl!!.queryParameter("action") != "get_live_streams") plain.dispatch(request)
                else MockResponse().setBody((1..40).joinToString(",", "[", "]") { """{"stream_id":$it,"name":"Channel $it with a longer name HD","category_id":"1","tv_archive":1}""" })
        }
        val s = session()
        show { HomeScreen(model, s) }
        waitFor("One show")
        picture("guide-many")
        rule.onNodeWithText("Channel 10 with", substring = true).assertIsDisplayed()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        fun top(text: String) = rule.onNodeWithText(text, substring = true, useUnmergedTree = true).getUnclippedBoundsInRoot().run { (top + bottom).value / 2 }
        for (size in RowSize.entries) {
            rule.runOnUiThread { model.change(model.settings.copy(rowSize = size)) }
            rule.waitForIdle()
            assertEquals(size.row.toFloat(), top("Channel 3 with") - top("Channel 2 with"), 0.7f)
            assertEquals(size.row.toFloat(), top("All channels") - top("Favourites"), 0.7f)
            picture("rows-${size.name.lowercase()}")
        }
        rule.runOnUiThread { model.change(model.settings.copy(rowSize = RowSize.SMALL)) }
        press(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_DPAD_LEFT)
        waitFor("‹")
        picture("full-many")
        for (size in RowSize.entries) {
            rule.runOnUiThread { model.change(model.settings.copy(rowSize = size)) }
            rule.waitForIdle()
            assertEquals(size.tall + 1f, top("Channel 3 with") - top("Channel 2 with"), 0.7f)
            // Both lines and the progress bar have to fit.
            val row = rule.onNodeWithText("Channel 3 with", substring = true, useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertTrue("$row", (row.bottom - row.top).value >= size.text + 1)
        }
        rule.runOnUiThread { model.change(model.settings.copy(rowSize = RowSize.MEDIUM)) }
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        waitFor("Groups")
        picture("full-lists")
        press(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT)
        waitFor("min left")
        picture("full-info")
        press(KeyEvent.KEYCODE_MENU)
        waitFor("Full schedule and catch-up")
        popup("full-menu")
        rule.onNodeWithText("Audio, subtitles and picture").performClick()
        waitFor("Picture size")
        popup("full-options")
    }

    /** The menu on top of the screen. */
    private fun popup(name: String) {
        rule.waitForIdle()
        rule.runOnUiThread {
            val menu = android.view.inspector.WindowInspector.getGlobalWindowViews().last()
            val bitmap = Bitmap.createBitmap(menu.width, menu.height, Bitmap.Config.ARGB_8888)
            menu.draw(Canvas(bitmap))
            File("build/screens/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    /** Now, and then something each hour. */
    private fun hourly() {
        val plain = one.dispatcher
        val now = System.currentTimeMillis() / 1000
        one.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = if (request.requestUrl!!.queryParameter("action") != "get_simple_data_table") plain.dispatch(request)
                else MockResponse().setBody((0..5).joinToString(",", """{"epg_listings":[""", "]}") { """{"title":"Programme $it","start":"","start_timestamp":"${now + it * 3600 - 600}","stop_timestamp":"${now + it * 3600 + 3000}"}""" })
        }
    }

    @Test fun remindersAreSetInTheGuide() {
        hourly()
        val s = session()
        show { HomeScreen(model, s) }
        waitFor("Programme 1")
        val on = s.live.channel
        press(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER)
        waitFor("Remind me")
        picture("reminder-menu")
        rule.onNodeWithText("Remind me").performClick()
        rule.waitForIdle()
        assertEquals(listOf("Programme 1"), app.store.reminders("p").map { it.title })
        assertEquals("OK on something still to come doesn't change the channel or fill the screen", on to false, s.live.channel to s.live.full)
        picture("reminder-set")
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        waitFor("Remove reminder")
        rule.onNodeWithText("Remove reminder").performClick()
        rule.waitForIdle()
        assertEquals(emptyList<Reminder>(), s.reminders)
    }

    @Test fun remindersAreSetInTheSchedule() {
        hourly()
        val s = session()
        val channel = runBlocking { s.items(Kind.LIVE, "s1:ann/1").single() }
        show { GuideScreen(model, s, channel) }
        waitFor("On now")
        press(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)
        waitFor("Reminder set")
        picture("reminder-schedule")
        assertEquals("Programme 1", s.reminders.single().title)
    }

    @Test fun reminderComesUpAndIsForgotten() {
        val s = session()
        val channel = runBlocking { s.items(Kind.LIVE, "s1:ann/2").single() }
        val now = System.currentTimeMillis() / 1000
        s.toggleReminder(channel, Programme("Later", "", "", now + 3600, now + 7200, false))
        s.toggleReminder(channel, Programme("The match", "", "", now + 30, now + 3600, false))
        show { ReminderPopup(model, s) }
        waitFor("The match")
        waitFor("on One channel 2")
        picture("reminder-popup")
        rule.onNodeWithText("Dismiss").performClick()
        rule.waitForIdle()
        assertEquals(0, rule.onAllNodesWithText("The match").fetchSemanticsNodes().size)
        assertEquals(listOf("Later"), app.store.reminders("p").map { it.title })
    }

    @Test fun androidRemindsWhenTheAppIsClosed() {
        val s = session()
        val channel = runBlocking { s.items(Kind.LIVE, "s1:ann/2").single() }
        val now = System.currentTimeMillis() / 1000
        val alarms = org.robolectric.Shadows.shadowOf(app.getSystemService(android.app.AlarmManager::class.java))
        s.toggleReminder(channel, Programme("Later", "", "", now + 3600, now + 7200, false))
        assertEquals((now + 3540) * 1000, alarms.scheduledAlarms.single().triggerAtMs)
        s.toggleReminder(channel, Programme("The match", "", "", now + 30, now + 3600, false))
        ReminderReceiver().onReceive(app, android.content.Intent())
        val shown = org.robolectric.Shadows.shadowOf(app.getSystemService(android.app.NotificationManager::class.java)).allNotifications
        assertEquals(listOf("The match"), shown.map { it.extras.getString("android.title") })
        assertEquals("The next one is still to come", (now + 3540) * 1000, alarms.scheduledAlarms.single().triggerAtMs)
    }

    @Test fun pausesLiveTvWithTheRemote() {
        val s = session()
        s.live.full = true
        show { HomeScreen(model, s) }
        rule.waitUntil(15_000) { s.live.channel != null }
        press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        waitFor("Paused")
        picture("paused")
        press(KeyEvent.KEYCODE_MENU)
        waitFor("Carry on watching")
        waitFor("Back to live")
        picture("paused-menu")
        rule.onNodeWithText("Back to live").performClick()
        rule.waitForIdle()
        assertEquals(0, rule.onAllNodesWithText("Paused", substring = true).fetchSemanticsNodes().size)
        press(KeyEvent.KEYCODE_MEDIA_PAUSE)
        waitFor("Paused")
        press(KeyEvent.KEYCODE_DPAD_CENTER) // OK carries on too.
        assertEquals(0, rule.onAllNodesWithText("Paused", substring = true).fetchSemanticsNodes().size)
    }

    /** The real player, as far as it goes without a screen: it finds the sound and picture in a recording still being made. */
    @Test fun playerReadsARecording() {
        val clip = System.getenv("STREAMBOX_MEDIA")?.let { File(it, "sd.ts") }
        org.junit.Assume.assumeTrue(clip?.exists() == true)
        val spool = Spool(File(app.cacheDir, "spool"), 1L shl 30)
        kotlin.concurrent.thread { clip!!.inputStream().use { f -> val b = ByteArray(100_000); while (true) { val n = f.read(b); if (n < 0) break; spool.write(b, n); Thread.sleep(20) } } }
        lateinit var player: androidx.media3.exoplayer.ExoPlayer
        rule.runOnUiThread { player = newPlayer(rule.activity, Settings()); player.playWhenReady = false; player.setMediaSource(recorded(spool)); player.prepare() }
        var kinds = emptyList<Int>()
        try {
            rule.waitUntil(15_000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                rule.runOnUiThread { kinds = player.currentTracks.groups.map { it.type }; assertEquals(null, player.playerError) }
                kinds.size >= 2
            }
        } finally { rule.runOnUiThread { player.release() } }
        assertTrue(androidx.media3.common.C.TRACK_TYPE_VIDEO in kinds && androidx.media3.common.C.TRACK_TYPE_AUDIO in kinds)
        spool.close()
    }

    @Test fun readsHistoryFromTheVersionThatShortenedIt() {
        val old = com.google.gson.Gson().fromJson("""{"a":"MOVIE:1","b":"MOVIE","c":"Film","e":2020}""", Viewed::class.java)
        assertEquals(Viewed("MOVIE:1", Kind.MOVIE, "Film", year = 2020), old)
    }

    @Test fun fullScheduleIsCompact() {
        val plain = one.dispatcher
        one.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.requestUrl!!.queryParameter("action") != "get_simple_data_table") return plain.dispatch(request)
                val now = System.currentTimeMillis() / 1000
                return MockResponse().setBody((-5..20).joinToString(",", """{"epg_listings":[""", "]}") { """{"title":"Programme $it","description":"${"What happens in it, told at some length. ".repeat(9)}","start":"2026-01-01 10:00:00","start_timestamp":"${now + it * 3600 - 600}","stop_timestamp":"${now + it * 3600 + 3000}","has_archive":1}""" })
            }
        }
        val s = session()
        val channel = runBlocking { s.items(Kind.LIVE, "s1:ann/1").single() }
        show { GuideScreen(model, s, channel) }
        waitFor("On now")
        picture("schedule")
        onRemote().assert(hasText("Programme 0"))
        fun top(n: Int) = rule.onNodeWithText("Programme $n", useUnmergedTree = true).getUnclippedBoundsInRoot().top.value
        // A date heading can fall between one of these pairs, but not both.
        assertTrue(minOf(top(3) - top(2), top(5) - top(4)) < 47)
    }

    @Test fun playersIncludeFfmpeg() {
        fun sound(ffmpegFirst: Boolean): List<String> {
            var names = emptyList<String>()
            rule.runOnUiThread {
                val player = newPlayer(rule.activity, Settings(ffmpegSound = ffmpegFirst))
                names = (0 until player.rendererCount).filter { player.getRendererType(it) == androidx.media3.common.C.TRACK_TYPE_AUDIO }.map { player.getRenderer(it).name }
                player.release()
            }
            return names
        }
        assertTrue("${sound(false)}", sound(false).size == 2 && "Ffmpeg" in sound(false)[1])
        assertEquals(sound(false).reversed(), sound(true))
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

    /** The real player screen: OK takes up a skip instead of opening the player's controls. */
    @Test fun okSkipsTheIntro() {
        val plain = one.dispatcher
        one.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.requestUrl!!.encodedPath.startsWith("/series/") -> MockResponse().setBody(okio.Buffer().write(twoLanguages(100)))
                request.requestUrl!!.encodedPath == "/segments" -> MockResponse().setBody("""{"intro":{"start_ms":0,"end_ms":80000}}""")
                request.requestUrl!!.encodedPath.startsWith("/catalog/") -> MockResponse().setBody("""{"metas":[{"id":"tt0000001","name":"Great Show","releaseInfo":"2020"}]}""")
                else -> plain.dispatch(request)
            }
        }
        val before = listOf(IntroDb.segmentsUrl, IntroDb.catalogueUrl, IntroDb.tmdbKey)
        IntroDb.segmentsUrl = one.url("/").toString(); IntroDb.catalogueUrl = one.url("/").toString(); IntroDb.tmdbKey = ""
        try {
            val s = session()
            val open = androidx.compose.runtime.mutableStateOf(true)
            show { if (open.value) PlayerScreen(model, s, Screen.Play(listOf(episode(1), episode(2)), 0, series = show)) { } }
            fun idle(ms: Long) = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(ms, java.util.concurrent.TimeUnit.MILLISECONDS)
            rule.waitUntil(20_000) { idle(50); rule.onAllNodesWithText("Skip intro", substring = true).fetchSemanticsNodes().isNotEmpty() }
            fun find(v: android.view.View): androidx.media3.ui.PlayerView? = v as? androidx.media3.ui.PlayerView ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
            var seeks = 0
            rule.runOnUiThread {
                val view = find(rule.activity.window.decorView)!!
                view.player!!.addListener(object : androidx.media3.common.Player.Listener {
                    override fun onPositionDiscontinuity(old: androidx.media3.common.Player.PositionInfo, new: androidx.media3.common.Player.PositionInfo, reason: Int) { if (reason == androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK) seeks++ }
                })
                view.isFocusableInTouchMode = true // The simulator is always in touch mode. A TV isn't, and there the player takes focus itself.
                view.requestFocus()
                view.hideController()
            }
            rule.waitForIdle()
            idle(1000)
            rule.waitForIdle()
            picture("skip-intro")
            rule.runOnUiThread { assertTrue("The player has the remote", find(rule.activity.window.decorView)!!.hasFocus()) }
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            assertEquals(1, seeks)
            assertEquals(0, rule.onAllNodesWithText("Skip intro", substring = true).fetchSemanticsNodes().size)
            press(KeyEvent.KEYCODE_DPAD_CENTER) // Back to being the player's own.
            assertEquals(1, seeks)
            open.value = false
            rule.waitForIdle()
        } finally { IntroDb.segmentsUrl = before[0]; IntroDb.catalogueUrl = before[1]; IntroDb.tmdbKey = before[2] }
    }

    @Test fun picksEnglishSound() {
        val web = MockWebServer().apply { start() }
        fun chosen(settings: Settings): String? {
            web.enqueue(MockResponse().setBody(okio.Buffer().write(twoLanguages())))
            lateinit var player: androidx.media3.exoplayer.ExoPlayer
            rule.runOnUiThread { player = newPlayer(rule.activity, settings); player.playWhenReady = false; player.setMediaItem(androidx.media3.common.MediaItem.fromUri(web.url("/film.mkv").toString())); player.prepare() }
            var languages = emptyList<Pair<String?, Boolean>>()
            try {
                rule.waitUntil(15_000) {
                    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                    rule.runOnUiThread { languages = player.currentTracks.groups.map { it.getTrackFormat(0).language to it.isTrackSelected(0) } }
                    languages.any { it.second }
                }
            } finally { rule.runOnUiThread { player.release() } }
            assertEquals(listOf("fr", "en"), languages.map { it.first })
            return languages.single { it.second }.first
        }
        try {
            assertEquals("en", chosen(Settings()))
            assertEquals("fr", chosen(Settings(englishAudio = false)))
        } finally { web.shutdown() }
    }

    private val show = Item(Kind.SERIES, "9", "Great Show", source = "s1:ann")
    private fun episode(n: Int) = Item(Kind.SERIES, "90$n", "Great Show - Part $n", ext = "mkv", source = "s1:ann", note = "S1 E$n")

    @Test fun finishingAnEpisodeMovesToTheNext() {
        val s = session()
        val film = Item(Kind.MOVIE, "5", "Film", ext = "mp4", source = "s1:ann")
        s.saveProgress(film, 50_000, 100_000)
        s.saveProgress(episode(1), 40_000, 100_000, show, episode(2))
        assertEquals("S1 E1", s.continuing(Kind.SERIES).single().item.note)
        s.saveProgress(episode(1), 99_000, 100_000, show, episode(2))
        s.saveProgress(episode(1), 100_000, 100_000, show, episode(2)) // Saved again on closing.
        val next = session().continuing(Kind.SERIES).single() // Still there after a restart.
        assertEquals("S1 E2" to 0L, next.item.note to next.position)
        assertEquals(null, s.progressOf(episode(2)))
        s.saveProgress(episode(2), 99_000, 100_000, show, null)
        assertEquals(emptyList<Progress>(), s.continuing(Kind.SERIES))
        assertEquals(listOf(film.key), s.continuing(Kind.MOVIE).map { it.key })
    }

    /** In an app made for someone else, everything comes from brand.json. The blank app is tested with -PBRAND_TEMPLATE=true. */
    @Test fun brandedAppUsesItsOwnNameAndPanel() = runBlocking {
        val blank = try { app.assets.open("brand.json").close(); true } catch (_: java.io.IOException) { false }
        assertEquals(blank, Brand.custom)
        val before = listOf(Brand.name, Brand.panels, Brand.api, Brand.apk)
        if (blank) assertEquals(listOf("BrandTemplateName", "", "/api/index.php", "/app.php", 1, 192), before + Brand.versionCode + Brand.logo!!.width)
        else assertEquals(listOf("StreamBox", "/api", "/app.apk", null), listOf(Brand.name, Brand.api, Brand.apk, Brand.logo))
        try {
            Brand.name = "Télé Plus"; Brand.api = "/api/index.php"
            assertEquals("TlPlus/${BuildConfig.VERSION_NAME}", Brand.agent)
            one.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = if (request.path == "/panel/api/index.php") MockResponse().setBody("""{"message":"Hi","servers":[],"addons":[],"update":{"versionCode":33001,"versionName":"1.32"}}""") else MockResponse().setResponseCode(404)
            }
            assertEquals(33001, fetchPanel(app.http, one.url("/panel").toString()).update!!.versionCode)
            show { SignInScreen(model) }
            waitFor("Télé Plus")
            picture("branded")
        } finally { Brand.name = before[0]; Brand.panels = before[1]; Brand.api = before[2]; Brand.apk = before[3] }
    }

    @Test fun remembersWhatWasWatched() {
        val s = session()
        val film = Item(Kind.MOVIE, "5", "Film", ext = "mp4", source = "s1:ann")
        val all = (1..4).map(::episode)
        fun ticks() = session().let { now -> all.map { now.isWatched(it.key) } + now.isWatched(show.key) } // As after a restart.
        s.saveProgress(film, 50_000, 100_000)
        assertEquals(false, s.isWatched(film.key))
        s.saveProgress(film, 99_000, 100_000)
        assertEquals(true, session().isWatched(film.key))
        s.saveProgress(all[0], 99_000, 100_000, show, all[1], all)
        assertEquals(listOf(true, false, false, false, false), ticks())
        s.markWatched(listOf(all[2]), true, show, all)
        assertEquals("S1 E2", s.continuing(Kind.SERIES).single().item.note)
        s.markWatched(listOf(all[1]), true, show, all)
        assertEquals("S1 E4", s.continuing(Kind.SERIES).single().item.note) // Past the one already marked.
        s.saveProgress(all[3], 99_000, 100_000, show, null, all)
        assertEquals(listOf(true, true, true, true, true), ticks())
        s.markWatched(listOf(all[1]), false, show, all)
        assertEquals(listOf(true, false, true, true, false), ticks())
        s.markWatched(all, true, show, all)
        s.settle(show, all + episode(5)) // A new one came out.
        assertEquals(listOf(true, true, true, true, false), ticks())
        s.saveProgress(film, 50_000, 100_000)
        s.markWatched(listOf(film), true)
        assertEquals(emptyList<Progress>(), session().progress)
    }

    @Test fun addonThingsAreMarkedWatched() = runBlocking {
        val s = withAddon()
        val videos = s.about(greatShow).videos
        s.saveWatching(greatShow, videos[0], direct, 99_000, 100_000)
        assertEquals(listOf(true, false), videos.take(2).map { withAddon().isWatched(greatShow, it) })
        s.markWatched(greatShow, videos.subList(1, 4), true)
        assertEquals("S1 E5", s.watching.single().note)
        s.markWatched(greatShow, videos, true)
        assertTrue(s.isWatched(greatShow.key) && s.watching.isEmpty())
        s.markWatched(greatShow, listOf(videos[6]), false)
        assertEquals(false, s.isWatched(greatShow.key))
        // Watched on the user's own server, after opening it from Discover.
        val own = Item(Kind.SERIES, "80", "Great Show (2020)", source = "s1:ann")
        s.openedFrom(greatShow, own)
        s.saveProgress(Item(Kind.SERIES, "807", "P7", source = "s1:ann", note = "S1 E07"), 99_000, 100_000, own, null)
        assertTrue(s.isWatched(greatShow, videos[6]) && s.isWatched(greatShow.key))
        s.saveWatching(film1, null, direct, 50_000, 100_000)
        s.markWatched(film1, null, true)
        assertTrue(withAddon().isWatched(film1.key) && s.watching.isEmpty())
    }

    @Test fun marksEpisodesWithTheRemote() {
        val plain = one.dispatcher
        one.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                if (request.requestUrl!!.queryParameter("action") != "get_series_info") plain.dispatch(request)
                else MockResponse().setBody((1..8).joinToString(",", """{"info":{"plot":"P"},"episodes":{"1":[""", "]}}") { """{"id":"90$it","episode_num":$it,"title":"Great Show - Part $it","container_extension":"mkv"}""" })
        }
        val s = session()
        s.saveProgress(episode(1), 40_000, 100_000, show, episode(2))
        show { InfoScreen(model, s, show) }
        waitFor("Resume S1 E1")
        rule.onNode(hasText("Part 1") and hasClickAction()).requestFocus()
        press(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue(s.isWatched(episode(1).key))
        waitFor("Play next: S1 E2")
        press(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue(s.isWatched(episode(2).key))
        picture("watched-series")
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(false, s.isWatched(episode(2).key))
        rule.onNodeWithText("Mark season watched").performClick()
        assertTrue(s.isWatched(show.key))
        waitFor("Mark season unwatched")
    }

    @Test fun postersShowWhatWasWatched() {
        val s = withAddon()
        s.markWatched(film1, null, true)
        s.section = Section.DISCOVER
        show {
            val screen = model.stack.last()
            androidx.compose.runtime.key(screen) { if (screen is Screen.About) TitleScreen(model, s, screen.title) else HomeScreen(model, s) }
        }
        waitFor("Film 2")
        assertEquals(1, rule.onAllNodes(hasContentDescription("Watched"), useUnmergedTree = true).fetchSemanticsNodes().size)
        picture("watched-posters")
        rule.runOnUiThread { model.open(Screen.About(greatShow)) }
        waitFor("Mark season watched")
        rule.onAllNodes(hasContentDescription("Mark as watched"))[0].performClick()
        assertTrue(s.isWatched(greatShow, Video("tt9:1:1", "", 1, 1)))
        picture("watched-title")
    }

    @Test fun continueWatchingOpensFirstAndPlaysTheSeries() {
        val plain = one.dispatcher
        one.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                if (request.requestUrl!!.queryParameter("action") != "get_series_info") plain.dispatch(request)
                else MockResponse().setBody("""{"info":{"plot":"P"},"episodes":{"1":[{"id":"901","episode_num":1,"title":"Great Show - Part 1","container_extension":"mkv"}],"2":[{"id":"902","episode_num":1,"title":"Great Show - Part 2","container_extension":"mkv"}]}}""")
        }
        val s = session()
        s.saveProgress(episode(1), 40_000, 100_000, show, episode(2))
        s.section = Section.SERIES
        show { HomeScreen(model, s) }
        waitFor("S1 E1")
        picture("continue")
        rule.onNode(hasText("Great Show") and hasClickAction()).performClick()
        waitFor("Resume at 0:40")
        rule.onNodeWithText("Resume at 0:40").performClick()
        rule.waitUntil(10_000) { model.stack.last() is Screen.Play }
        val play = model.stack.last() as Screen.Play
        assertEquals(listOf("S1 E1", "S2 E1"), play.queue.map { it.note }) // Carries on into the next season.
        assertEquals(0 to show, play.index to play.series)
    }

    @Test fun seriesPageFitsManyEpisodes() {
        val plain = one.dispatcher
        fun season(s: Int) = (1..20).joinToString(",", "\"$s\":[", "]") { """{"id":"9$s$it","episode_num":$it,"title":"Great Show - S0${s}E${"%02d".format(it)} - The One With Part $it","container_extension":"mkv"}""" }
        one.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                if (request.requestUrl!!.queryParameter("action") != "get_series_info") plain.dispatch(request)
                else MockResponse().setBody("""{"info":{"plot":"${"A family moves to a quiet town where nothing is quite as it seems. ".repeat(6)}","genre":"Drama","releaseDate":"2024-01-01"},"episodes":{${(1..4).joinToString(",") { season(it) }}}}""")
        }
        val s = session()
        s.saveProgress(Item(Kind.SERIES, "923", "Great Show - S02E03", ext = "mkv", source = "s1:ann", note = "S2 E3"), 40_000, 100_000, show, null)
        show { InfoScreen(model, s, show) }
        waitFor("Resume S2 E3")
        onRemote().assert(hasText("Resume S2 E3"))
        picture("series")
        rule.onNodeWithText("The One With Part 12").assertIsDisplayed()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        repeat(25) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        onRemote().assert(hasText("The One With Part 20"))
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("S2 E20", (model.stack.last() as Screen.Play).run { queue[index].note })
    }

    @Test fun moviePageMatchesTheSeriesPage() {
        val plain = one.dispatcher
        one.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                if (request.requestUrl!!.queryParameter("action") != "get_vod_info") plain.dispatch(request)
                else MockResponse().setBody("""{"info":{"plot":"${"A retired pilot is asked to make one last flight across the ocean. ".repeat(14)}","genre":"Drama, Adventure","releasedate":"2024-01-01","duration":"01:52:00","rating":7.14,"director":"A. Director","cast":"${"First Actor, Second Actor, Third Actor, ".repeat(6)}"}}""")
        }
        val s = session()
        val film = Item(Kind.MOVIE, "5", "The Last Flight", ext = "mp4", source = "s1:ann")
        s.saveProgress(film, 1_500_000, 6_720_000)
        show { InfoScreen(model, s, film) }
        waitFor("Resume at 25:00")
        picture("movie")
        rule.onNodeWithText("First Actor", substring = true).getUnclippedBoundsInRoot().run { assertTrue("$this", bottom.value <= 520 && (bottom - top).value > 40) }
        for (text in listOf("7.1 / 10", "A. Director", "Cast")) rule.onNodeWithText(text).assertIsDisplayed()
        onRemote().assert(hasText("Resume at 25:00"))
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        onRemote().assert(hasText("Start over"))
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue((model.stack.last() as Screen.Play).restart)
    }

    /** Turns server two into an add-on, and gives server one a film to find. */
    private fun withAddon(second: Boolean = false): Session {
        val plain = one.dispatcher
        one.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                if (request.requestUrl!!.queryParameter("action") == "get_series") MockResponse().setBody("""[{"series_id":80,"name":"Great Show (2020)","category_id":"1"}]""")
                else if (request.requestUrl!!.queryParameter("action") == "get_series_info") MockResponse().setBody("""{"info":{},"episodes":{"1":[{"id":"801","episode_num":1,"title":"A"},{"id":"802","episode_num":"02","title":"B"},{"id":"803","episode_num":3,"title":"C"}]}}""")
                else if (request.requestUrl!!.queryParameter("action") != "get_vod_streams") plain.dispatch(request)
                else MockResponse().setBody("""[{"stream_id":70,"name":"EN - Film 1 (2020) [4K]","category_id":"1","container_extension":"mkv"},{"stream_id":71,"name":"Film 10","category_id":"1"}]""").setHeadersDelay(1, java.util.concurrent.TimeUnit.SECONDS) // Slower than the add-on.
        }
        two.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path!!.startsWith("/b/stream/")) return MockResponse().setBody("""{"streams":[{"url":"https://w.test/two.mp4","name":"Other 720p"}]}""")
                val path = request.path!!.removePrefix("/b")
                val skip = Regex("skip=(\\d+)").find(path)?.groupValues?.get(1)?.toInt() ?: 0
                return when {
                    path == "/manifest.json" -> MockResponse().setBody("""{"name":"Lists","types":["movie","series"],"resources":["catalog","stream","meta"],"catalogs":[{"type":"movie","id":"top","name":"Popular","extra":[{"name":"skip"},{"name":"search"},{"name":"genre","options":["Action","Drama"]}]},{"type":"series","id":"top","name":"Popular","extra":[{"name":"search"}]}]}""")
                    "genre=Drama" in path -> MockResponse().setBody(if (skip > 0) """{"metas":[]}""" else """{"metas":[{"id":"tt501","name":"Sad Film"},{"id":"tt1","name":"Film 1"}]}""")
                    path == "/catalog/movie/top/search=dune.json" -> MockResponse().setBody("""{"metas":[{"id":"tt601","name":"Dune","releaseInfo":"2021"},{"id":"tt602","name":"Dune Two","releaseInfo":"2024"}]}""")
                    path == "/catalog/series/top/search=dune.json" -> MockResponse().setBody("""{"metas":[{"id":"tt603","name":"Dune Prophecy","releaseInfo":"2024-"}]}""")
                    "search=" in path -> MockResponse().setBody("""{"metas":[]}""")
                    path.startsWith("/catalog/movie/top") -> MockResponse().setBody((skip + 1..minOf(skip + 50, 120)).joinToString(",", """{"metas":[""", "]}") { """{"id":"tt$it","name":"Film $it","releaseInfo":"2020","description":"About film $it"}""" })
                    path == "/meta/series/tt9.json" -> MockResponse().setBody((1..30).joinToString(",", """{"meta":{"id":"tt9","name":"Great Show","releaseInfo":"2020","description":"A show.","videos":[""", "]}}") { """{"id":"tt9:1:$it","season":1,"episode":$it,"name":"Part $it"}""" })
                    path.startsWith("/stream/series/tt9") -> MockResponse().setBody("""{"streams":[{"url":"https://v.test/ep.mp4","name":"Episode link"}]}""")
                    path == "/stream/movie/tt1.json" -> MockResponse().setBody("""{"streams":[{"infoHash":"abc"},{"url":"https://v.test/one.mp4","name":"Direct 1080p"}]}""")
                    path.startsWith("/stream/") -> MockResponse().setBody("""{"streams":[{"infoHash":"abc"}]}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val addon = AddonClient(app.http, Addon("x", "Lists", two.url("/manifest.json").toString()))
        return Session(profile, listOf(source(one, "s1", "Alpha", "ann")), emptyMap(), app.store, listOfNotNull(addon, if (second) AddonClient(app.http, Addon("y", "More Links", two.url("/b/manifest.json").toString())) else null))
    }

    @Test fun discoverOnlyShowsWithAddons() {
        assertTrue(Section.DISCOVER !in session().sections)
        assertTrue(Section.DISCOVER in withAddon().sections)
    }

    @Test fun discoverLoadsMoreAndOpensTitles() {
        val s = withAddon()
        s.section = Section.DISCOVER
        show { HomeScreen(model, s) }
        waitFor("Film 1")
        rule.onAllNodes(hasText("See all", substring = true) and hasClickAction())[0].performClick()
        waitFor("All genres")
        picture("discover")
        val pages = s.pages(Catalog("x", "movie", "top", "Popular", null, true))
        rule.onNode(hasText("Film 1") and hasClickAction()).requestFocus()
        repeat(20) { press(KeyEvent.KEYCODE_DPAD_DOWN) } // Fewer posters fit beside the details.
        rule.waitUntil(10_000) { pages.titles.size == 120 }
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        rule.waitUntil(10_000) { model.stack.last() is Screen.About }
    }

    @Test fun discoverRowsLikeStremio() {
        val s = withAddon()
        val plain = two.dispatcher
        fun list(id: String, type: String) = """{"type":"$type","id":"$id","name":"${id.replaceFirstChar { it.uppercase() }}"}"""
        two.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = when {
                request.path == "/manifest.json" -> MockResponse().setBody("""{"name":"Lists","types":["movie","series"],"resources":["catalog","meta"],"catalogs":[${listOf(list("popular", "movie"), list("popular", "series"), list("empty", "movie"), list("featured", "movie"), list("featured", "series"), list("new", "movie")).joinToString(",")}]}""")
                "/empty" in request.path!! -> MockResponse().setBody("""{"metas":[]}""")
                request.path!!.startsWith("/catalog/") -> request.path!!.split("/")[3].removeSuffix(".json").let { id -> MockResponse().setBody((1..40).joinToString(",", """{"metas":[""", "]}") { """{"id":"tt$it","name":"$id $it"}""" }) }
                else -> plain.dispatch(request)
            }
        }
        s.section = Section.DISCOVER
        show {
            val screen = model.stack.last()
            androidx.compose.runtime.key(screen) { if (screen is Screen.About) Box(Modifier) else HomeScreen(model, s) }
        }
        waitFor("popular 1")
        waitFor("Popular - Series")
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Empty", substring = true).fetchSemanticsNodes().isEmpty() }
        rule.onAllNodes(hasText("popular 1") and hasClickAction())[0].requestFocus()
        picture("discover-rows")
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        onRemote().assert(hasText("popular 2"))
        val seen = (1..4).map { press(KeyEvent.KEYCODE_DPAD_DOWN); rule.waitForIdle(); onRemote().fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].first().text }
        assertEquals(listOf("popular", "featured", "featured", "new"), seen.map { it.substringBefore(' ') }) // One row each time, including ones that weren't on the screen.
        rule.onNodeWithText("New - Movies").assertIsDisplayed() // With its heading.
        picture("discover-rows-end")
        repeat(4) { press(KeyEvent.KEYCODE_DPAD_UP) }
        rule.onNodeWithText("Popular - Movies").assertIsDisplayed()
        onRemote().assert(hasText("popular 2"))
        for (n in 3..30) { press(KeyEvent.KEYCODE_DPAD_RIGHT); onRemote().assert(hasText("popular $n")) }
        press(KeyEvent.KEYCODE_DPAD_RIGHT) // Past the last one is the rest of them.
        onRemote().assert(hasText("See all", substring = true))
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        waitFor("All lists")
        waitFor("popular 7")
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        waitFor("Popular - Movies")
        rule.waitForIdle()
        onRemote().assert(hasText("See all", substring = true))
        rule.onAllNodes(hasText("popular 3") and hasClickAction())[0].performClick()
        assertEquals("tt3", (model.stack.last() as Screen.About).title.id)
        rule.waitUntil(5_000) { rule.onAllNodesWithText("popular 3").fetchSemanticsNodes().isEmpty() } // Its page is open.
        rule.runOnUiThread { model.back() }
        waitFor("popular 3")
        rule.waitForIdle()
        onRemote().assert(hasText("popular 3")) // The one it was opened from, though other rows have it too.
    }

    @Test fun discoverRecommendsAfterWatching() {
        val s = withAddon()
        val heist = Item(Kind.MOVIE, "9", "EN - Heist (2001) [4K]", source = "s1:ann")
        s.saveProgress(heist.copy(id = "8", name = "Only a look"), 60_000, 6_000_000)
        assertEquals(emptyList<Viewed>(), s.history)
        s.saveProgress(heist, 5_900_000, 6_000_000) // Finished, so nothing else remembers its name.
        s.saveWatching(film1, null, direct, 1_500_000, 6_000_000)
        assertEquals(listOf("Film 1", heist.name), withAddon().history.map { it.name }) // Still there after a restart.
        val plain = two.dispatcher
        fun film(id: Int, name: String) = """{"id":$id,"title":"$name","poster_path":"/$id.jpg","release_date":"2001-02-03","overview":"Plot $id","vote_average":7.46}"""
        two.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = when (request.requestUrl!!.encodedPath) {
                "/3/find/tt1" -> MockResponse().setBody("""{"movie_results":[${film(100, "Film 1")}],"tv_results":[]}""")
                "/3/search/movie" -> MockResponse().setBody("""{"results":[${film(200, "Other Thing")},${film(201, "Heist")}]}""")
                "/3/movie/100/recommendations" -> MockResponse().setBody("""{"results":[${film(300, "Like One")},${film(201, "Heist")},${film(301, "Like Both")},{"id":302,"title":"No picture"}]}""")
                "/3/movie/201/recommendations" -> MockResponse().setBody("""{"results":[${film(301, "Like Both")},${film(303, "Like Heist")}]}""")
                "/3/movie/303/external_ids" -> MockResponse().setBody("""{"imdb_id":"tt5"}""")
                else -> plain.dispatch(request)
            }
        }
        val url = IntroDb.tmdbUrl
        IntroDb.tmdbUrl = two.url("/").toString(); IntroDb.tmdbKey = "k"
        try {
            s.section = Section.DISCOVER
            show {
                val holder = androidx.compose.runtime.saveable.rememberSaveableStateHolder() // Keeps the place, as the app itself does.
                val screen = model.stack.last()
                holder.SaveableStateProvider("${model.stack.size}") { if (screen is Screen.About) TitleScreen(model, s, screen.title) else HomeScreen(model, s) }
            }
            waitFor("Because you watched Film 1")
            assertEquals(listOf(listOf("Like One", "Like Both"), listOf("Like Heist")), s.because.map { b -> b.titles.map { it.name } }) // Nothing watched, and nothing twice.
            assertEquals("2001  ·  7.5 / 10", s.because[0].titles[0].facts)
            picture("discover-because")
            rule.onNode(hasText("Like One") and hasClickAction()).requestFocus()
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            onRemote().assert(hasText("Like Heist"))
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            rule.waitUntil(5_000) { model.stack.last() is Screen.About }
            assertEquals("tt5", (model.stack.last() as Screen.About).title.id) // As add-ons know it.
            waitFor("Plot 303")
            rule.runOnUiThread { model.back() }
            waitFor("Like Heist")
            rule.waitForIdle()
            onRemote().assert(hasText("Like Heist"))
            s.markWatched(film1, null, false)
            assertEquals(1, s.history.size)
            rule.runOnUiThread { model.change(model.settings.copy(recommend = false)) }
            rule.waitUntil(5_000) { s.because.isEmpty() }
        } finally { IntroDb.tmdbUrl = url }
    }

    @Test fun discoverShowsWhatTheRemoteIsOn() {
        val s = withAddon()
        s.section = Section.DISCOVER
        show { HomeScreen(model, s) }
        waitFor("Film 1")
        rule.onAllNodes(hasText("See all", substring = true) and hasClickAction())[0].performClick()
        waitFor("About film 1") // The first one, until the remote gets there.
        rule.onNode(hasText("Film 2") and hasClickAction()).requestFocus()
        waitFor("About film 2")
        picture("discover-beside")
        press(KeyEvent.KEYCODE_DPAD_UP)
        onRemote().assert(hasText("▾", substring = true)) // Up from the posters goes to the filters.
        rule.onNodeWithText("Movies  ▾").performClick()
        waitFor("Series")
        picture("discover-types")
        rule.onAllNodes(hasText("Series") and hasClickAction()).onLast().performClick()
        rule.onNodeWithText("Series  ▾").assertIsDisplayed()
        rule.onNodeWithText("Popular  ▾").assertIsDisplayed()
    }

    @Test fun discoverFiltersByGenre() {
        val s = withAddon()
        s.section = Section.DISCOVER
        show { HomeScreen(model, s) }
        waitFor("Film 1")
        rule.onAllNodes(hasText("See all", substring = true) and hasClickAction())[0].performClick()
        waitFor("Film 9")
        rule.onNodeWithText("All genres  ▾").performClick()
        rule.onNode(hasText("Drama") and hasClickAction()).performClick()
        waitFor("Sad Film")
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Film 9").fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithText("Drama  ▾").assertIsDisplayed()
        picture("discover-genre")
        rule.onNodeWithText("Drama  ▾").performClick()
        rule.onNode(hasText("All genres") and hasClickAction()).performClick()
        waitFor("Film 9")
    }

    @Test fun discoverSearchesAddons() {
        val s = withAddon()
        s.section = Section.DISCOVER
        show { HomeScreen(model, s) }
        waitFor("Search add-ons")
        rule.onNodeWithText("Search add-ons").performClick()
        waitFor("Type at least 2 letters")
        val box = rule.onNode(hasSetTextAction())
        box.assertIsFocused()
        box.performTextInput("dune")
        waitFor("Dune Prophecy")
        picture("discover-search")
        box.assertIsFocused() // Results arriving must not interrupt typing.
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        onRemote().assert(hasText("Dune")) // Best match first.
        press(KeyEvent.KEYCODE_DPAD_UP)
        box.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("tt603", (model.stack.last() as Screen.About).title.id) // Movies and series take turns.
        box.performTextInput("zzz")
        waitFor("Nothing matches")
    }

    private val film1 = Title("x", "movie", "tt1", "Film 1", "", 2020, "2020", "About film 1")
    private val greatShow = Title("x", "series", "tt9", "Great Show", "", 2020, "2020", "")
    private val direct = Link("https://v.test/one.mp4", "Direct 1080p", "", mapOf("Referer" to "r"))

    @Test fun discoverKeepsThePlaceInAddonLinks() = runBlocking {
        val s = withAddon()
        val videos = s.about(greatShow).videos
        s.saveWatching(film1, null, direct, 5_000, 100_000) // Too little to count.
        assertEquals(emptyList<Watching>(), s.watching)
        s.saveWatching(film1, null, direct, 50_000, 100_000)
        s.saveWatching(greatShow, videos[0], direct, 99_000, 100_000)
        s.saveWatching(greatShow, videos[0], direct, 100_000, 100_000) // Saved again on closing.
        assertEquals(listOf("S1 E2" to 0L, null to 50_000L), withAddon().watching.map { it.note to it.position }) // Still there after a restart.
        assertEquals(direct, withAddon().watching(film1)!!.link)
        s.saveWatching(greatShow, videos.last(), direct, 99_000, 100_000)
        assertEquals(listOf("Film 1"), s.watching.map { it.title.name })
        s.saveWatching(film1, null, direct, 99_000, 100_000)
        assertEquals(emptyList<Watching>(), withAddon().watching)
    }

    @Test fun discoverFollowsProgressOnOwnServers() {
        val s = withAddon()
        val own = Item(Kind.SERIES, "80", "Great Show (2020)", source = "s1:ann")
        fun part(n: Int) = Item(Kind.SERIES, "80$n", "P$n", source = "s1:ann", note = "S1 E$n")
        s.saveProgress(part(1), 50_000, 100_000, own, part(2))
        assertEquals(emptyList<Watching>(), s.watching) // Not started from Discover.
        s.openedFrom(greatShow, own)
        s.saveProgress(part(1), 60_000, 100_000, own, part(2))
        assertEquals("S1 E1" to 60_000L, s.watching.single().run { note to position })
        val later = withAddon()
        later.saveProgress(part(1), 99_000, 100_000, own, part(2)) // Carried on from the Series page.
        assertEquals("S1 E2" to 0L, later.watching.single().run { note to position })
        later.saveProgress(part(2), 99_000, 100_000, own, null)
        assertEquals(emptyList<Watching>(), later.watching)
    }

    @Test fun nextAddonEpisodeSkipsSpecialsAndUnreleased() = runBlocking {
        val plain = withAddon()
        val addon = two.dispatcher
        two.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = if (request.path != "/meta/series/tt9.json") addon.dispatch(request) else MockResponse().setBody(
                """{"meta":{"id":"tt9","name":"Great Show","videos":[{"id":"s","season":0,"episode":1},{"id":"a","season":1,"episode":1,"released":"2020-01-01T00:00:00.000Z"},{"id":"b","season":2,"episode":1,"released":"2020-02-01T00:00:00.000Z"},{"id":"c","season":2,"episode":2,"released":"2999-01-01T00:00:00.000Z"}]}}""")
        }
        val v = plain.about(greatShow).videos
        assertEquals(listOf("a", "b", "c", "s"), v.map { it.id })
        assertEquals(listOf("b", null, null), v.take(3).map { plain.nextVideo(greatShow, it)?.id })
    }

    @Test fun discoverContinueWatchingResumes() {
        val s = withAddon()
        s.saveWatching(film1, null, direct, 1_500_000, 6_000_000)
        s.saveWatching(greatShow, Video("tt9:1:2", "Part 2", 1, 2), direct, 60_000, 100_000)
        s.section = Section.DISCOVER
        show {
            val screen = model.stack.last()
            androidx.compose.runtime.key(screen) { if (screen is Screen.About) TitleScreen(model, s, screen.title) else if (screen is Screen.Episode) EpisodeScreen(model, s, screen.title, screen.video) else HomeScreen(model, s) }
        }
        waitFor("S1 E2")
        picture("discover-continue")
        rule.onNode(hasText("Great Show") and hasClickAction()).performClick()
        waitFor("Resume at 1:00")
        assertEquals("tt9:1:2", (model.stack.last() as Screen.Episode).video.id)
        rule.runOnUiThread { model.back() }
        waitFor("Film 2")
        onRemote().assert(hasText("Great Show")) // Back on the poster it was opened from.
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        onRemote().assert(hasText("Film 1")) // Straight down to the next row, and back.
        press(KeyEvent.KEYCODE_DPAD_UP)
        onRemote().assert(hasText("Great Show"))
        rule.onAllNodes(hasText("Film 1") and hasClickAction())[0].performClick() // Continue watching comes before the lists, which have it too.
        waitFor("Resume at 25:00")
        waitFor("EN - Film 1")
        waitFor("Direct 1080p")
        picture("title-resume")
        onRemote().assert(hasText("Resume at 25:00")) // Not pulled away by what loaded later.
        rule.onNodeWithText("Remove").performClick()
        waitFor("S1 E2")
        assertEquals(listOf("Great Show"), s.watching.map { it.title.name })
        rule.runOnUiThread { model.open(Screen.About(film1)) }
        waitFor("Direct 1080p")
        rule.onNodeWithText("Direct 1080p").performClick()
        (model.stack.last() as Screen.Play).run { assertEquals(film1.key to null, title!!.key to video) }
    }

    @Test fun nextEpisodeReplacesTheFinishedOne() {
        val a = Video("a", "A", 1, 1); val b = Video("b", "B", 1, 2)
        val before = model.stack.size
        model.open(Screen.About(greatShow)); model.open(Screen.Episode(greatShow, a)); model.open(Screen.Play(listOf(episode(1)), 0, link = direct, title = greatShow, video = a))
        model.openNext(greatShow, b)
        assertEquals(listOf(Screen.About(greatShow), Screen.Episode(greatShow, b)), model.stack.drop(before))
    }

    @Test fun titlePlaysFromOwnServerOrDirectLink() {
        val s = withAddon()
        show { TitleScreen(model, s, Title("x", "movie", "tt1", "Film 1", "", 2020, "2020", "About film 1")) }
        waitFor("EN - Film 1 (2020) [4K]")
        waitFor("Direct 1080p")
        picture("title")
        onRemote().assert(hasText("EN - Film 1 (2020) [4K]")) // Own servers first, although the add-on answered sooner.
        assertEquals(0, rule.onAllNodesWithText("Film 10").fetchSemanticsNodes().size)
        rule.onNodeWithText("EN - Film 1 (2020) [4K]").performClick()
        assertEquals("70" to null, (model.stack.last() as Screen.Play).run { queue.single().id to link })
        rule.onNodeWithText("Direct 1080p").performClick()
        assertEquals("https://v.test/one.mp4", (model.stack.last() as Screen.Play).link?.url)
    }

    @Test fun titleSaysWhenThereIsNothingToPlay() {
        val s = withAddon()
        show { TitleScreen(model, s, Title("x", "movie", "tt2", "Film 2", "", 2020, "2020", "")) }
        waitFor("Not found on your servers.")
        waitFor("only have torrent links")
    }

    @Test fun episodeOpensAPageLikeAFilm() {
        val s = withAddon()
        model.open(Screen.About(Title("x", "series", "tt9", "Great Show", "", 2020, "2020", "")))
        show {
            val screen = model.stack.last()
            androidx.compose.runtime.key(screen) {
                if (screen is Screen.Episode) EpisodeScreen(model, s, screen.title, screen.video) else if (screen is Screen.About) TitleScreen(model, s, screen.title)
            }
        }
        waitFor("Part 2")
        waitFor("All episodes")
        rule.onNode(hasText("Part 2", substring = true) and hasClickAction()).performClick()
        waitFor("Great Show (2020)")
        waitFor("Episode link")
        picture("episode")
        onRemote().assert(hasText("Great Show (2020)"))
        rule.onNodeWithText("S1 E2  ·  Part 2").assertIsDisplayed()
        rule.runOnUiThread { model.back() }
        // Back on the list, the remote is on the episode just looked at, even far down.
        rule.waitUntil(10_000) { rule.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty() }
        waitFor("All episodes")
        onRemote().assert(hasText("Part 2", substring = true))
        repeat(20) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        waitFor("S1 E22")
        rule.waitUntil(10_000) { rule.onAllNodesWithText("Not found on your servers.").fetchSemanticsNodes().isNotEmpty() }
        rule.runOnUiThread { model.back() }
        waitFor("Part 22")
        rule.waitUntil(10_000) { rule.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty() }
        onRemote().assert(hasText("Part 22", substring = true))
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        repeat(6) { press(KeyEvent.KEYCODE_DPAD_DOWN) } // Down the ticks, past the foot of the screen.
        onRemote().assert(hasContentDescription("Mark as watched"))
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        onRemote().assert(hasText("Part 28", substring = true))
    }

    @Test fun ownEpisodePlaysWithItsSeries() {
        val s = withAddon()
        val title = Title("x", "series", "tt9", "Great Show", "", 2020, "2020", "")
        show { EpisodeScreen(model, s, title, Video("tt9:1:2", "Part 2", 1, 2)) }
        waitFor("Great Show (2020)")
        waitFor("Episode link")
        rule.onNodeWithText("Great Show (2020)").performClick()
        (model.stack.last() as Screen.Play).run { assertEquals(listOf("802", "80", 3), listOf(queue[index].id, series!!.id, queue.size)) }
        rule.onNodeWithText("Episode link").performClick()
        assertEquals("https://v.test/ep.mp4", (model.stack.last() as Screen.Play).link?.url)
    }

    @Test fun dropDownPicksOneAddon() {
        val s = withAddon(second = true)
        var title by androidx.compose.runtime.mutableStateOf(Title("x", "movie", "tt1", "Film 1", "", 2020, "2020", "About film 1"))
        show { androidx.compose.runtime.key(title.id) { TitleScreen(model, s, title) } }
        waitFor("Other 720p")
        waitFor("Direct 1080p")
        waitFor("EN - Film 1")
        picture("title-all")
        rule.onNodeWithText("All add-ons  ▾").performClick()
        waitFor("2 links")
        rule.runOnUiThread {
            val menu = android.view.inspector.WindowInspector.getGlobalWindowViews().last()
            val bitmap = Bitmap.createBitmap(menu.width, menu.height, Bitmap.Config.ARGB_8888)
            menu.draw(Canvas(bitmap))
            File("build/screens/title-menu.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        rule.onNode(hasText("Lists") and hasText("1 link") and hasClickAction()).performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Other 720p").fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithText("Direct 1080p").assertIsDisplayed()
        // Still chosen on the next title, where that add-on has only torrents and the other has a link.
        title = title.copy(id = "tt2", name = "Film 2")
        waitFor("Lists only has torrent links")
        rule.onNodeWithText("Lists  ▾").performClick()
        waitFor("1 link")
        rule.onNode(hasText("More Links") and hasClickAction()).performClick()
        waitFor("Other 720p")
        rule.onNodeWithText("Other 720p").performClick()
        assertEquals("https://w.test/two.mp4", (model.stack.last() as Screen.Play).link?.url)
    }

    @Test fun addonLinkIsChosenWhenServersHaveNothing() {
        val s = withAddon()
        show { TitleScreen(model, s, Title("x", "movie", "tt1", "Another Film", "", 2020, "2020", "")) }
        waitFor("Not found on your servers.")
        waitFor("Direct 1080p")
        onRemote().assert(hasText("Direct 1080p"))
    }

    @Test fun episodeTitles() {
        assertEquals("Pilot", episodeTitle("Great Show", "Great Show - S01E01 - Pilot"))
        assertEquals("", episodeTitle("Great Show", "Great Show S01 E01"))
        assertEquals("The Seven", episodeTitle("Great Show", "The Seven"))
    }

    @Test fun nextEpisodeQuestion() {
        var played = 0
        show { NextEpisode(episode(2), { played++ }, {}) }
        waitFor("Play the next episode?")
        picture("next-episode")
        onRemote().assert(hasText("Play next episode"))
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, played)
    }

    @Test fun offersTheNextEpisodeDuringTheCredits() {
        val hour = 3_600_000L
        assertEquals(listOf(false, true, false), listOf(hour - 46_000, hour - 44_000, hour).map { nearEnd(it, hour) })
        assertEquals(listOf(false, true), listOf(280_000L, 290_000L).map { nearEnd(it, 300_000) }) // Short ones only once they count as watched.
        assertTrue(!nearEnd(0, 0) && !nearEnd(5000, Long.MIN_VALUE + 1))
        var played = 0
        var stayed = 0
        show { NextUp(episode(2), { played++ }, { stayed++ }) }
        waitFor("Up next")
        picture("next-up")
        onRemote().assert(hasText("Play next episode"))
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        press(KeyEvent.KEYCODE_DPAD_RIGHT); press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1 to 1, played to stayed)
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals("Back closes only the question", 2, stayed)
    }

    /** Down has to keep going when no part of the next row is on the screen yet. */
    @Test fun remoteScrollsThroughAllPosters() {
        val s = films()
        show { HomeScreen(model, s) }
        waitFor("Film 1:")
        for ((size, across) in PosterSize.entries.zip(listOf(10, 8, 6, 5))) {
            rule.runOnUiThread { model.change(model.settings.copy(posterSize = size)) }
            rule.waitForIdle()
            rule.onNode(hasText("Film 1:", substring = true) and hasClickAction()).requestFocus()
            val rows = 60 / across - 1
            for (row in 1..rows) {
                press(KeyEvent.KEYCODE_DPAD_DOWN)
                onRemote().assert(hasText("Film ${row * across + 1}:", substring = true))
                onRemote().assertIsDisplayed()
            }
            if (size == PosterSize.MEDIUM) picture("posters-scrolled")
            for (row in rows - 1 downTo 0) {
                press(KeyEvent.KEYCODE_DPAD_UP)
                onRemote().assert(hasText("Film ${row * across + 1}:", substring = true))
            }
        }
    }

    private fun films(): Session {
        val plain = one.dispatcher
        one.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                if (request.requestUrl!!.queryParameter("action") != "get_vod_streams") plain.dispatch(request)
                else MockResponse().setBody((1..60).joinToString(",", "[", "]") { """{"stream_id":$it,"name":"Film $it: A Rather Long Title (2024)","category_id":"1"}""" })
        }
        return session().apply { section = Section.MOVIES }
    }

    @Test fun posterSizes() {
        val s = films()
        show { HomeScreen(model, s) }
        waitFor("Film 1:")
        // Each title is on the poster and under it.
        fun acrossTop(): Int {
            fun top(n: Int) = rule.onAllNodesWithText("Film $n:", substring = true, useUnmergedTree = true)[1].getUnclippedBoundsInRoot().top
            return (2..12).first { (top(it) - top(1)).value > 20 } - 1 // Not just a rounded pixel.
        }
        val across = PosterSize.entries.map { size ->
            rule.runOnUiThread { model.change(model.settings.copy(posterSize = size)) }
            rule.waitForIdle()
            picture("posters-${size.name.lowercase()}")
            acrossTop()
        }
        assertEquals(listOf(10, 8, 6, 5), across)
    }

    private fun onRemote() = rule.onNode(isFocused())

    @Test fun remoteLeavesTheSearchBox() {
        val s = session()
        s.section = Section.SEARCH
        show { HomeScreen(model, s) }
        waitFor("Type at least 2 letters")
        val box = rule.onNode(hasSetTextAction())
        box.requestFocus()
        box.performTextInput("channel")
        waitFor("One channel 1")
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        onRemote().assert(hasText("One channel 1"))
        picture("search-down")
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        onRemote().assert(hasText("One channel 2"))
        press(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_UP)
        box.assertIsFocused()
        box.performImeAction() // Done on the keyboard goes to the results too.
        rule.waitForIdle()
        onRemote().assert(hasText("One channel 1"))
    }

    @Test fun crashReportLeavesOutLogins() {
        val text = describe(IllegalStateException("bad http://tv.test/live/ann/secret/1.ts here", OutOfMemoryError("heap")))
        assertTrue(text, "secret" !in text && "OutOfMemoryError" in text && "[address] here" in text)
    }

    /** Two big providers. Reports how much memory the lists for search hold on to and need while loading. */
    @Test fun searchMemory() = runBlocking {
        val n = 60_000
        val body = (1..n).joinToString(",", "[", "]") {
            """{"num":$it,"name":"EN - Some Movie Title Number $it (2024)","stream_id":$it,"series_id":$it,"stream_icon":"http://images.example.com/t/p/w600/abcdefghijklmnopqrstuvwxyz$it.jpg","rating":"7.1","added":"1700000000","category_id":"${it % 200}","container_extension":"mkv","custom_sid":"","direct_source":"","plot":"A plot that some providers send with every single title in the list, which nobody needs for search."}"""
        }
        for (web in listOf(one, two)) web.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = MockResponse().setBody(body) }
        fun used() = Runtime.getRuntime().run { repeat(3) { gc(); Thread.sleep(50) }; (totalMemory() - freeMemory()) / 1_000_000 }
        val s = session()
        val before = used()
        s.prepareSearch()
        val start = System.nanoTime()
        val hits = s.search("number 59999")
        val ms = (System.nanoTime() - start) / 1_000_000
        val held = used() - before
        println("MEMORY ${6 * n} items hold $held MB, searched in $ms ms")
        assertEquals(6, hits.size)
        assertEquals(s.items(Kind.MOVIE, null).first { it.name == hits[2].name }, hits[2])
        assertTrue("$held MB", held < 20)
    }

    /** The simulator has no Android key store, which saving a login needs. */
    class PretendKeys : java.security.Provider("PretendKeys", 1.0, "") {
        init { put("KeyStore.AndroidKeyStore", Keys::class.java.name) }
        companion object { val key = javax.crypto.spec.SecretKeySpec(ByteArray(16) { it.toByte() }, "AES") }
        class Keys : java.security.KeyStoreSpi() {
            override fun engineGetKey(alias: String?, password: CharArray?) = key
            override fun engineLoad(stream: java.io.InputStream?, password: CharArray?) = Unit
            override fun engineGetCertificateChain(alias: String?) = null
            override fun engineGetCertificate(alias: String?) = null
            override fun engineGetCreationDate(alias: String?) = null
            override fun engineSetKeyEntry(alias: String?, key: java.security.Key?, password: CharArray?, chain: Array<out java.security.cert.Certificate>?) = Unit
            override fun engineSetKeyEntry(alias: String?, key: ByteArray?, chain: Array<out java.security.cert.Certificate>?) = Unit
            override fun engineSetCertificateEntry(alias: String?, cert: java.security.cert.Certificate?) = Unit
            override fun engineDeleteEntry(alias: String?) = Unit
            override fun engineAliases() = java.util.Collections.emptyEnumeration<String>()
            override fun engineContainsAlias(alias: String?) = true
            override fun engineSize() = 1
            override fun engineIsKeyEntry(alias: String?) = true
            override fun engineIsCertificateEntry(alias: String?) = false
            override fun engineGetCertificateAlias(cert: java.security.cert.Certificate?) = null
            override fun engineStore(stream: java.io.OutputStream?, password: CharArray?) = Unit
        }
    }

    @Test fun signsInWithoutAPanel() {
        val channels = one.dispatcher
        one.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                if (request.requestUrl!!.encodedPath == "/player_api.php" && request.requestUrl!!.queryParameter("action") == null) MockResponse().setBody("""{"user_info":{"auth":1,"status":"Active"}}""")
                else channels.dispatch(request)
        }
        val keys = PretendKeys()
        java.security.Security.addProvider(keys)
        try {
            ownServers = true
            val model = AppModel(app)
            show { model.session?.let { HomeScreen(model, it) } ?: SignInScreen(model) }
            waitFor("Server address")
            picture("own-sign-in")
            val address = one.url("/").toString().trimEnd('/')
            onRemote().assert(hasText("Server address")).performTextInput("$address/get.php?username=ann&password=secret&type=m3u_plus")
            rule.waitForIdle()
            onRemote().assert(hasText(address))
            assertEquals(0, rule.onAllNodesWithText("PIN", substring = true).fetchSemanticsNodes().size)
            press(*IntArray(4) { KeyEvent.KEYCODE_DPAD_DOWN })
            onRemote().assert(hasText("Sign in"))
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            assertTrue("Sign in did nothing", model.busy || model.session != null)
            rule.waitUntil(15_000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle() // Lets the answer reach the app.
                model.session != null || model.error != null
            }
            assertEquals(null, model.error)
            waitFor("One channel 1")
            picture("own-live")
            val saved = app.store.profiles.single()
            assertEquals(listOf(address, "ann", "secret"), listOf(saved.url, saved.username, saved.password))
            rule.runOnUiThread { model.session!!.section = Section.SETTINGS }
            waitFor("Stremio add-ons")
            rule.onNodeWithText("To update, install", substring = true).performScrollTo()
            assertEquals(0, rule.onAllNodesWithText("Check for updates").fetchSemanticsNodes().size)
            picture("own-settings")
            val before = model.session
            rule.onNodeWithText("Refresh playlists").performScrollTo().performClick()
            rule.waitUntil(15_000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                model.session !== before && !model.refreshing
            }
            waitFor("Refreshed at")
            assertEquals(Section.SETTINGS, model.session!!.section)
            picture("own-refreshed")

            // Text boxes in dialogs never settle in this simulator, so typing the PIN is tested in PcTest.
            rule.onNodeWithText("Profile PIN").performScrollTo()
            rule.runOnUiThread { model.setPin("1234") }
            rule.waitForIdle()
            assertEquals(listOf("1234", "1234"), listOf(app.store.profiles.single().pin, model.session!!.profile.pin))
            rule.runOnUiThread { model.setPin("") }
            assertEquals("", app.store.profiles.single().pin)
        } finally { java.security.Security.removeProvider(keys.name); ownServers = false }
    }

    @Test fun serversScreenListsLoginsAndServers() {
        val s = session()
        show { ServersScreen(model, s) }
        waitFor("Add a login")
        for (text in listOf("ann", "Alpha", "bob", "Beta")) assertNotNull(rule.onNodeWithText(text).fetchSemanticsNode())
        picture("servers")
    }
}
