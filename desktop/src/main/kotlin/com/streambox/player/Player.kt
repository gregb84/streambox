package com.streambox.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalContext
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import kotlin.concurrent.thread

// The Windows counterpart of the Android file with the same name. It plays through VLC.

private const val MAX_RETRIES = 5

/** The window decides its own size on a PC. */
@Composable
fun Immersive(@Suppress("UNUSED_PARAMETER") on: Boolean) = Unit

/** Hands a recording that is still being made to VLC, as if it were a channel, at an address only this PC can reach. */
internal class Relay(private val spool: Spool) {
    private val door = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 1000 }
    val url = "http://127.0.0.1:${door.localPort}/live.ts"

    init {
        thread(isDaemon = true, name = "relay") {
            door.use { while (!spool.closed) { val guest = try { it.accept() } catch (_: SocketTimeoutException) { continue } catch (_: IOException) { break }; thread(isDaemon = true, name = "relay guest") { serve(guest) } } }
        }
    }

    private fun serve(guest: Socket) = try {
        guest.use {
            val asked = it.getInputStream().bufferedReader()
            while (!asked.readLine().isNullOrEmpty()) Unit
            val out = it.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nConnection: close\r\n\r\n".toByteArray())
            val buffer = ByteArray(64 * 1024)
            while (true) { val n = spool.read(buffer, 0, buffer.size); if (n < 0) break; out.write(buffer, 0, n) }
        }
    } catch (_: IOException) { } // VLC hung up.
}

// ---------------------------------------------------------------- Films, episodes and catch-up

@Composable
fun PlayerScreen(model: AppModel, session: Session, play: Screen.Play, onClose: () -> Unit) {
    var index by remember { mutableIntStateOf(play.index) }
    var queue by remember { mutableStateOf(play.queue) } // Recent channels are added when switched to.
    val item = queue[index]
    val live = item.kind == Kind.LIVE && play.catchUp == null

    var hls by remember { mutableStateOf(model.settings.hls) }
    var options by remember { mutableStateOf(false) }
    var finished by remember(index) { mutableStateOf(false) } // An episode ended and there is another.
    var skip by remember(index) { mutableStateOf<Skip?>(null) } // On offer now.
    var skipped by remember(index) { mutableStateOf<Skip?>(null) } // Just passed over by itself.
    var offering by remember(index) { mutableStateOf(false) } // The next one, while the credits run.
    var declined by remember(index) { mutableStateOf(false) }
    var credits by remember(index) { mutableStateOf<Skip?>(null) } // When they are known to run.
    var retries by remember(index) { mutableIntStateOf(0) }
    var failed by remember(index) { mutableStateOf(false) }
    var broken by remember(index) { mutableIntStateOf(0) } // Counts failures; each one triggers a retry.
    var shown by remember { mutableIntStateOf(0) } // Bumped to show the controls again.
    var controls by remember { mutableStateOf(true) }
    var recentAt by remember { mutableIntStateOf(-1) } // Which recent channel in the info bar is highlighted, or -1 for none.
    var dragged by remember { mutableStateOf<Float?>(null) } // Where the time bar is being dragged to.

    val player = remember { VlcPlayer(model.settings) }
    val app = LocalContext.current as StreamBoxApp
    val pause = remember { LivePause(app.http, LivePause.folder(app.cacheDir)) }

    val left = remember { booleanArrayOf(false) } // Moved on to another link; nothing more to save for this one.
    fun save(done: Boolean = false) {
        if (left[0]) return
        val at = if (done) player.duration else player.position
        if (play.link != null) play.title?.let { session.saveWatching(it, play.video, play.link, at, player.duration) }
        else if (!live && play.catchUp == null) session.saveProgress(item, at, player.duration, play.series, play.queue.getOrNull(index + 1), play.queue)
    }
    /** After an add-on episode. Its links are only known once its page has asked for them. */
    fun nextVideo() = if (play.title != null && play.video != null) session.nextVideo(play.title, play.video) else null
    fun pass(over: Skip) { player.seek(over.target(player.duration)); skip = null }
    fun upNext(): Item? = if (live || play.catchUp != null) null else play.queue.getOrNull(index + 1) ?: nextVideo()?.let { Item(Kind.SERIES, it.id, it.name, note = it.number) }
    val scope = rememberCoroutineScope()
    var moving by remember(index) { mutableStateOf(false) }
    val nextLink = remember(index) { arrayOfNulls<Deferred<Link?>>(1) }
    /** Looks for the same source of the next episode ahead of time, so there is no wait at the end. */
    fun lookAhead() {
        val video = nextVideo()
        if (nextLink[0] == null && play.link != null && video != null) nextLink[0] = scope.async { withTimeoutOrNull(20_000) { session.nextLink(play.title!!, video, play.link) } }
    }
    fun playNext() {
        if (moving) return
        if (index < play.queue.lastIndex) { save(done = true); index++; return }
        val video = nextVideo() ?: return
        moving = true
        lookAhead()
        scope.launch {
            val link = nextLink[0]?.await() // Without one, the episode's page opens to choose from.
            save(done = true)
            left[0] = true
            model.openNext(play.title!!, video, link)
        }
    }
    /** Not after something very short, which is more likely a notice from the source than an episode. */
    fun byItself() = model.settings.autoNext && player.duration >= 90_000
    val saveCurrent by rememberUpdatedState({ save() }) // The close handler below outlives episode changes.
    fun start(from: Long) {
        play.link?.let { return player.open(it.url, from, it.headers) }
        val api = session.api(item)
        if (api == null) { failed = true; return }
        if (live) pause.source()?.let { return player.open(Relay(it).url) }
        player.open(when {
            play.catchUp != null -> api.catchUpUrl(item.id, play.catchUp)
            live -> api.liveUrl(item.id, hls)
            else -> api.videoUrl(item)
        }, from)
    }
    fun hold() {
        val api = session.api(item)
        if (!live || failed || pause.paused || api == null || !pause.possible()) return
        if (pause.recording != null) { player.pause(true); player.holding = true } else player.freeze()
        pause.hold({ api.liveUrl(item.id, it) }, hls)
    }
    fun carryOn() { if (pause.paused) { pause.carryOn(); player.holding = false; if (player.active) player.pause(false) else start(0) } }
    fun goLive() { pause.drop(); start(0) }
    fun move(by: Int) {
        if (queue.size < 2) return
        index = (index + by + queue.size) % queue.size
        recentAt = -1
        shown++
    }
    val recents = if (live) session.recentBut(item, recentRoom()) else emptyList()
    val picking = live && controls && !failed && recentAt in recents.indices
    fun jump(to: Item) {
        if (queue.none { it.key == to.key }) queue = queue + to
        index = queue.indexOfFirst { it.key == to.key }
        recentAt = -1
        shown++
    }
    BackHandler(picking) { recentAt = -1; controls = false }
    fun toggle() { if (!live) player.pause(player.playing) else if (pause.paused) carryOn() else hold(); shown++ }
    fun skip(by: Long) { if (player.duration > 0) player.seek(player.position + by); shown++ }

    DisposableEffect(index) {
        player.onReady = { retries = 0; failed = false }
        player.onError = { broken++ }
        player.onEnd = {
            if (live) broken++ // A live stream never ends by itself; the connection dropped.
            else { save(); if (index < play.queue.lastIndex || nextVideo() != null) finished = true else onClose() }
        }
        onDispose { player.onReady = {}; player.onError = {}; player.onEnd = {} }
    }

    LaunchedEffect(index) {
        pause.drop()
        if (live) session.lastKey = item.key
        start(if (live || play.catchUp != null || (play.restart && index == play.index)) 0
            // Links stop working after a while, so the place counts for any link to the same thing.
            else (if (play.link != null) play.title?.let { session.watching(it, play.video) }?.position else session.progressOf(item)?.position) ?: 0)
        while (true) {
            repeat(5) { delay(2000); if (player.stalled) { player.stop(); broken++ } }
            if (player.playing) save()
        }
    }

    LaunchedEffect(index, broken) {
        if (broken == 0) return@LaunchedEffect
        pause.stumbled()
        if (!live || retries >= MAX_RETRIES) { failed = true; return@LaunchedEffect }
        delay(if (retries == 0) 300 else 2000)
        // Some providers only allow one of the two live formats, so alternate until one works.
        if (retries > 0 && pause.recording == null) hls = !hls
        retries++
        start(0)
    }

    LaunchedEffect(index) { if (live) { delay(5000); session.watched(item) } }
    LaunchedEffect(index) {
        val rest = model.skips(play, item).toMutableList() // Each is offered once, so going back to watch it works.
        while (rest.isNotEmpty() || skip != null) {
            delay(500)
            val now = rest.firstOrNull { player.duration > 0 && it.covers(player.position) } ?: continue
            rest -= now
            // Credits at the very end are better passed over by starting the next episode.
            if (now.name == "credits" && model.settings.skipMode == SkipMode.BUTTON && player.duration - now.to < 30_000 && upNext() != null) { credits = now; continue }
            if (model.settings.skipMode == SkipMode.AUTO) { pass(now); skipped = now; delay(3000); skipped = null }
            else { skip = now; var left = 30; while (left-- > 0 && skip != null && now.covers(player.position)) delay(500); skip = null }
        }
    }
    LaunchedEffect(finished) { if (finished && byItself()) playNext() }
    LaunchedEffect(index) { if (!live) while (true) { delay(1000); if (player.duration > 0 && player.position > player.duration * 8 / 10) lookAhead(); offering = !declined && (nearEnd(player.position, player.duration) || credits?.covers(player.position) == true) && (offering || !options) && upNext() != null } }
    LaunchedEffect(shown, player.playing, dragged != null) { controls = true; if ((player.playing || live) && dragged == null) { delay(if (recentAt >= 0) 8000 else 4000); controls = false; recentAt = -1 } }
    DisposableEffect(Unit) { onDispose { saveCurrent(); pause.drop(); player.release() } }

    val focus = remember { FocusRequester() }
    LaunchedEffect(index, failed, finished, options, offering) { if (!failed && !finished && !options && !offering) focus.requestFocus() }

    Box(
        Modifier.fillMaxSize().background(Color.Black).onPreviewKeyEvent { e ->
            if (failed || finished) return@onPreviewKeyEvent false
            if (offering && e.key in listOf(Key.Enter, Key.NumPadEnter, Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown)) return@onPreviewKeyEvent false // For its buttons.
            val action: (() -> Unit)? = when (e.key) {
                MenuKey -> ({ options = true })
                Key.DirectionUp, Key.PageDown -> ({ if (live) move(-1) else Sound.change(5) })
                Key.DirectionDown, Key.PageUp -> ({ if (live) move(1) else Sound.change(-5) })
                Key.DirectionLeft -> ({ if (live) { if (picking) recentAt--; shown++ } else skip(-10_000) })
                Key.DirectionRight -> ({ if (live) { recentAt = if (controls) minOf(recentAt + 1, recents.lastIndex) else -1; shown++ } else skip(10_000) })
                Key.Enter, Key.NumPadEnter, Key.Spacebar -> ({ val s = skip; if (s != null && e.key != Key.Spacebar) { if (e.repeats == 0) pass(s) } else if (picking && e.key != Key.Spacebar) jump(recents[recentAt]) else if (live && e.key != Key.Spacebar) { carryOn(); shown++ } else if (e.repeats == 0) toggle() })
                else -> null
            }
            if (action != null && e.type == KeyEventType.KeyDown) action()
            action != null
        }.focusRequester(focus).focusable(),
    ) {
        Picture(player, if (live) model.settings.picture else Picture.FIT, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().screenMouse { shown++ }.clickable(remember { MutableInteractionSource() }, null) { if (live) { carryOn(); shown++ } else toggle() }.focusProperties { canFocus = false })
        if (player.buffering && !failed) CircularProgressIndicator(Modifier.align(Alignment.Center))

        if (live && !failed) PauseBadge(pause, Modifier.align(Alignment.TopStart)) { carryOn() }
        val over = controls && !failed && !finished
        if (live && over) InfoBar(session, item, 0, player.quality, rememberNow(), Modifier.align(Alignment.BottomCenter), { RecentRow(session, recents, recentAt, rememberNow(), ::jump) }, pause.behind) {
            PauseButton(pause, ::hold, ::carryOn, ::goLive) { shown++ }
            if (queue.size > 1) {
                MouseButton("Previous") { move(-1) }
                MouseButton("Next") { move(1) }
            }
            MouseButton("Options") { options = true }
            WindowButtons(onClose)
        }
        if (!live && over) {
            Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent))).padding(start = 40.dp, end = 40.dp, top = 28.dp, bottom = 48.dp)) {
                Text(play.catchUp?.title ?: item.name, color = Ink, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                if (play.catchUp != null) Text(item.name, color = Muted, fontSize = 14.sp, maxLines = 1)
            }
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000)))).padding(start = 40.dp, end = 40.dp, top = 48.dp, bottom = 16.dp)) {
                val at = dragged?.let { (it * player.duration).toLong() } ?: player.position
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(length(at), color = Ink, fontSize = 14.sp)
                    Bar(if (player.duration > 0) (at.toFloat() / player.duration).coerceIn(0f, 1f) else 0f, Modifier.weight(1f), player.duration > 0, { dragged = it }) {
                        dragged?.let { player.seek((it * player.duration).toLong()) }
                        dragged = null
                    }
                    Text(if (player.duration > 0) length(player.duration) else "", color = Muted, fontSize = 14.sp)
                }
                Row(Modifier.padding(top = 4.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                    MouseButton(if (player.playing) "Pause" else "Play", ::toggle)
                    MouseButton("− 10 s") { skip(-10_000) }
                    MouseButton("+ 10 s") { skip(10_000) }
                    if (index < play.queue.lastIndex) MouseButton("Next episode") { save(); move(1) }
                    Spacer(Modifier.weight(1f))
                    MouseButton(if (Sound.muted) "Unmute" else "Mute") { Sound.mute() }
                    Bar(if (Sound.muted) 0f else Sound.volume / 100f, Modifier.width(110.dp), true, { Sound.set((it * 100).toInt()); shown++ }) { }
                    MouseButton("Audio and subtitles") { options = true }
                    WindowButtons(onClose)
                }
            }
        }
        if (options) StreamOptions(model, player) { options = false }
        if (!finished && !failed && !offering) {
            skip?.let { SkipButton(it, Modifier.align(Alignment.BottomEnd)) { pass(it) } }
            skipped?.let { SkippedNote(it, Modifier.align(Alignment.BottomEnd)) }
        }
        if (offering && !moving && !finished && !failed) upNext()?.let { NextUp(it, ::playNext, { declined = true; offering = false }, Modifier.align(Alignment.BottomEnd)) }
        if (finished && !failed) { if (moving || byItself()) CircularProgressIndicator(Modifier.align(Alignment.Center)) else upNext()?.let { NextEpisode(it, ::playNext, onClose) } }
        if (failed) Column(
            Modifier.fillMaxSize().background(Color(0xCC000000)), Arrangement.spacedBy(14.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
        ) {
            Text("${item.name} isn't playing right now.", color = Ink, fontSize = 18.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton("Try again", { failed = false; retries = 0; start(if (live) 0 else player.position) }, Modifier.startFocus())
                TextButton("Go back", onClose)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Bar(value: Float, modifier: Modifier, enabled: Boolean, onChange: (Float) -> Unit, onDone: () -> Unit) =
    Slider(
        value, onChange, modifier.height(28.dp).focusProperties { canFocus = false }, enabled, onValueChangeFinished = onDone,
        colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent, inactiveTrackColor = Color(0x55FFFFFF)),
        track = { SliderDefaults.Track(it, Modifier.height(5.dp), colors = SliderDefaults.colors(activeTrackColor = Accent, inactiveTrackColor = Color(0x55FFFFFF)), drawStopIndicator = null, thumbTrackGapSize = 0.dp) },
        thumb = { Box(Modifier.width(12.dp).height(18.dp), Alignment.Center) { Box(Modifier.width(6.dp).height(18.dp).background(Accent, RoundedCornerShape(3.dp))) } },
    )

// ---------------------------------------------------------------- Live TV

/** Plays one live channel at a time and reconnects when a stream drops. */
class LivePlayer(app: StreamBoxApp, private val api: (Item) -> Xtream?, private val scope: CoroutineScope, settings: Settings) {
    private var hls = settings.hls
    val player = VlcPlayer(settings)
    val pause = LivePause(app.http, LivePause.folder(app.cacheDir))
    var channel by mutableStateOf<Item?>(null); private set
    private var waiting by mutableStateOf(false) // Between attempts.
    val buffering get() = waiting || player.buffering
    var failed by mutableStateOf(false); private set
    val quality get() = player.quality
    private var retries = 0
    private var job: Job? = null

    init {
        player.onReady = { retries = 0 }
        player.onEnd = ::reconnect
        player.onError = ::reconnect
        scope.launch { while (true) { delay(2000); if (player.stalled) { player.stop(); reconnect() } } }
    }

    fun tune(item: Item) {
        if (item.key == channel?.key && !failed && (pause.recording != null || player.active || waiting)) return
        pause.drop()
        channel = item
        retries = 0
        start()
    }

    fun stop() { job?.cancel(); waiting = false; pause.drop(); player.stop() }
    fun release() { job?.cancel(); pause.drop(); player.release() }

    /** Pauses. The first time, recording takes over from the player, as many providers only allow one connection. */
    fun hold() {
        val item = channel ?: return
        val server = api(item) ?: return
        if (failed || pause.paused || !pause.possible()) return
        job?.cancel()
        waiting = false
        if (pause.recording != null && player.active) { player.pause(true); player.holding = true } else player.freeze()
        pause.hold({ server.liveUrl(item.id, it) }, hls)
    }

    fun carryOn() {
        if (!pause.paused) return
        pause.carryOn()
        player.holding = false
        if (player.active) player.pause(false) else start()
    }

    fun goLive() { pause.drop(); retries = 0; start() }

    private fun start() {
        job?.cancel()
        waiting = false
        val item = channel!!
        val server = api(item)
        failed = server == null
        if (server != null) player.open(pause.source()?.let { Relay(it).url } ?: server.liveUrl(item.id, hls))
    }

    private fun reconnect() {
        pause.stumbled()
        if (retries >= MAX_RETRIES) { failed = true; waiting = false; return }
        job?.cancel()
        waiting = true
        job = scope.launch {
            delay(if (retries == 0) 300 else 2000)
            if (retries > 0 && pause.recording == null) hls = !hls // Some providers only allow one of the two formats.
            retries++
            start()
        }
    }
}

/** A live player that is released with the screen. It keeps playing while the window is minimised. */
@Composable
fun rememberLivePlayer(model: AppModel, session: Session): LivePlayer {
    val scope = rememberCoroutineScope()
    val settings = model.settings
    val app = LocalContext.current as StreamBoxApp
    val tv = remember(session, settings.buffer, settings.hls, settings.englishAudio) { LivePlayer(app, { session.api(it) }, scope, settings) }
    DisposableEffect(tv) { onDispose { tv.release() } }
    return tv
}

@Composable
internal fun Video(tv: LivePlayer, modifier: Modifier, picture: Picture = Picture.FIT) {
    Box(modifier.background(Color.Black)) {
        Picture(tv.player, picture, Modifier.fillMaxSize())
        if (tv.failed) Text("This channel isn't playing right now.\nClick or press Enter to try again.", Modifier.align(Alignment.Center).padding(12.dp), color = Ink)
        else if (tv.buffering) CircularProgressIndicator(Modifier.align(Alignment.Center))
        PauseBadge(tv.pause, Modifier.align(Alignment.TopStart), tv::carryOn)
    }
}

// ---------------------------------------------------------------- Audio, subtitles and picture

@Composable
fun StreamOptions(model: AppModel, player: VlcPlayer, onClose: () -> Unit) {
    @Composable fun line(name: String, on: Boolean, pick: () -> Unit) = TextButton((if (on) "✓  " else "") + name, pick, Modifier.fillMaxWidth(), on)
    CompactMenu(model.settings.rowSize) { PcDialog(
        onDismissRequest = onClose, modifier = Modifier.width(320.dp), containerColor = Panel, shape = RoundedCornerShape(12.dp),
        confirmButton = { TextButton("Close", onClose) },
        text = {
            Column(Modifier.freshPress().verticalScroll(rememberScrollState()), Arrangement.spacedBy(3.dp)) {
                Heading("Picture size")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Picture.entries.forEach { p ->
                        val on = p == model.settings.picture
                        TextButton(p.label, { model.change(model.settings.copy(picture = p)) }, Modifier.startFocus(on), on)
                    }
                }
                Heading("Audio")
                if (player.audioTracks.isEmpty()) Text("No audio tracks to choose from.", color = Muted, fontSize = 13.sp)
                player.audioTracks.forEach { t -> line(t.name, t.id == player.audioTrack) { player.pickAudio(t) } }
                Heading("Subtitles")
                if (player.textTracks.isEmpty()) Text("There are no subtitles here.", color = Muted, fontSize = 13.sp)
                else {
                    line("Off", player.textTrack < 0) { player.pickText(null) }
                    player.textTracks.forEach { t -> line(t.name, t.id == player.textTrack) { player.pickText(t) } }
                }
            }
        },
    ) }
}
