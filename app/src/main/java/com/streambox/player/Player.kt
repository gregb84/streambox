package com.streambox.player

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Handler
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.rememberCoroutineScope
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.ui.DefaultTrackNameProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.InterruptedIOException

private const val MAX_RETRIES = 5

/** The device's own decoders first, then FFmpeg for formats it doesn't have. */
@OptIn(UnstableApi::class)
private class Decoders(context: Context, private val ffmpegSound: Boolean) : Renderers(context) {
    init {
        setEnableDecoderFallback(true)
        setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON)
    }

    override fun buildAudioRenderers(
        context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector, enableDecoderFallback: Boolean,
        audioSink: AudioSink, eventHandler: Handler, eventListener: AudioRendererEventListener, out: ArrayList<Renderer>,
    ) = super.buildAudioRenderers(
        context, if (ffmpegSound) EXTENSION_RENDERER_MODE_PREFER else extensionRendererMode, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, out,
    )
}

@OptIn(UnstableApi::class)
fun newPlayer(context: Context, settings: Settings): ExoPlayer =
    ExoPlayer.Builder(context, Decoders(context, settings.ffmpegSound))
        .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory((context.applicationContext as StreamBoxApp).http)))
        .setLoadControl(DefaultLoadControl.Builder().apply {
            when (settings.buffer) { // Kept at least, kept at most, needed to start, needed after a stall.
                Buffer.SMALL -> setBufferDurationsMs(15_000, 30_000, 500, 1500)
                Buffer.NORMAL -> Unit
                Buffer.LARGE -> setBufferDurationsMs(60_000, 120_000, 5000, 8000)
            }
        }.build())
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .build().apply {
            playWhenReady = true
            if (settings.englishAudio) trackSelectionParameters = trackSelectionParameters.buildUpon().setPreferredAudioLanguage("en").build()
        }

@OptIn(UnstableApi::class)
fun PlayerView.show(picture: Picture) {
    resizeMode = when (picture) {
        Picture.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        Picture.ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        Picture.STRETCH -> AspectRatioFrameLayout.RESIZE_MODE_FILL
    }
}

/** Lets the player read a recording that is still being made. */
@OptIn(UnstableApi::class)
internal class SpoolSource(private val spool: Spool) : BaseDataSource(false) {
    private var uri: Uri? = null
    override fun open(spec: DataSpec): Long { uri = spec.uri; transferInitializing(spec); transferStarted(spec); return C.LENGTH_UNSET.toLong() }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = try {
        spool.read(buffer, offset, length).let { if (it < 0) C.RESULT_END_OF_INPUT else it.also(::bytesTransferred) }
    } catch (_: InterruptedException) { Thread.currentThread().interrupt(); throw InterruptedIOException() } // The player wants to stop.
    override fun getUri() = uri
    override fun close() { if (uri != null) { uri = null; transferEnded() } }
}

@OptIn(UnstableApi::class)
internal fun recorded(spool: Spool): MediaSource = ProgressiveMediaSource.Factory({ SpoolSource(spool) }).createMediaSource(MediaItem.fromUri("recording:///live.ts"))

/** Landscape without system bars while [on]. */
@Composable
fun Immersive(on: Boolean) {
    val activity = LocalContext.current as Activity
    DisposableEffect(on) {
        if (!on) return@DisposableEffect onDispose { }
        val before = activity.requestedOrientation
        val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            bars.show(WindowInsetsCompat.Type.systemBars())
            activity.requestedOrientation = before
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(model: AppModel, session: Session, play: Screen.Play, onClose: () -> Unit) {
    val context = LocalContext.current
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
    val video = remember { arrayOfNulls<PlayerView>(1) }
    var retries by remember(index) { mutableIntStateOf(0) }
    var failed by remember(index) { mutableStateOf(false) }
    var broken by remember(index) { mutableIntStateOf(0) } // Counts failures; each one triggers a retry.
    var buffering by remember { mutableStateOf(true) }
    var bannerShown by remember { mutableIntStateOf(0) } // Bumped to show the live banner again.
    var banner by remember { mutableStateOf(live) }
    var recentAt by remember { mutableIntStateOf(-1) } // Which recent channel in the banner is highlighted, or -1 for none.
    var controls by remember { mutableStateOf(false) }

    val player = remember { newPlayer(context, model.settings) }
    val pause = remember { LivePause((context.applicationContext as StreamBoxApp).http, LivePause.folder(context.cacheDir)) }

    val left = remember { booleanArrayOf(false) } // Moved on to another link; nothing more to save for this one.
    fun save(done: Boolean = false) {
        if (left[0]) return
        val at = if (done) player.duration else player.currentPosition
        if (play.link != null) play.title?.let { session.saveWatching(it, play.video, play.link, at, player.duration) }
        else if (!live && play.catchUp == null) session.saveProgress(item, at, player.duration, play.series, play.queue.getOrNull(index + 1), play.queue)
    }
    /** After an add-on episode. Its links are only known once its page has asked for them. */
    fun nextVideo() = if (play.title != null && play.video != null) session.nextVideo(play.title, play.video) else null
    fun pass(over: Skip) { player.seekTo(over.target(player.duration)); skip = null }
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
        play.link?.let { link ->
            val web = OkHttpDataSource.Factory((context.applicationContext as StreamBoxApp).http).setDefaultRequestProperties(link.headers)
            player.setMediaSource(DefaultMediaSourceFactory(web).createMediaSource(MediaItem.fromUri(link.url)), from)
            player.prepare()
            return
        }
        val api = session.api(item)
        if (api == null) { failed = true; return }
        if (live) {
            player.playWhenReady = !pause.paused
            pause.source()?.let { player.setMediaSource(recorded(it)); player.prepare(); return }
            video[0]?.setKeepContentOnPlayerReset(false)
        }
        val url = when {
            play.catchUp != null -> api.catchUpUrl(item.id, play.catchUp)
            live -> api.liveUrl(item.id, hls)
            else -> api.videoUrl(item)
        }
        player.setMediaItem(MediaItem.fromUri(url), from)
        player.prepare()
    }
    fun hold() {
        val api = session.api(item)
        if (!live || failed || pause.paused || api == null || !pause.possible()) return
        if (pause.recording != null) player.pause() else { video[0]?.setKeepContentOnPlayerReset(true); player.stop() }
        pause.hold({ api.liveUrl(item.id, it) }, hls)
    }
    fun carryOn() { if (pause.paused) { pause.carryOn(); if (player.playbackState == Player.STATE_IDLE) start(C.TIME_UNSET) else player.play() } }
    fun goLive() { pause.drop(); start(C.TIME_UNSET) }
    fun move(by: Int) {
        if (queue.size < 2) return
        index = (index + by + queue.size) % queue.size
        recentAt = -1
        bannerShown++
    }
    val recents = if (live) session.recentBut(item, recentRoom()) else emptyList()
    val picking = live && banner && !failed && recentAt in recents.indices
    fun jump(to: Item) {
        if (queue.none { it.key == to.key }) queue = queue + to
        index = queue.indexOfFirst { it.key == to.key }
        recentAt = -1
        bannerShown++
    }
    BackHandler(picking) { recentAt = -1; banner = false }

    LaunchedEffect(index) {
        pause.drop()
        session.lastKey = if (live) item.key else session.lastKey
        start(if (live || play.catchUp != null || (play.restart && index == play.index)) C.TIME_UNSET
            // Links stop working after a while, so the place counts for any link to the same thing.
            else (if (play.link != null) play.title?.let { session.watching(it, play.video) }?.position?.takeIf { it > 0 } else session.progressOf(item)?.position) ?: C.TIME_UNSET)
        while (true) { delay(10_000); if (player.isPlaying) save() }
    }

    DisposableEffect(index) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_READY) { retries = 0; failed = false }
                if (state == Player.STATE_ENDED) {
                    if (live) broken++ // A live stream never ends by itself; the connection dropped.
                    else { save(); if (index < play.queue.lastIndex || nextVideo() != null) finished = true else onClose() }
                }
            }
            override fun onPlayerError(error: PlaybackException) { broken++ }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }

    LaunchedEffect(index, broken) {
        if (broken == 0) return@LaunchedEffect
        pause.stumbled()
        if (!live || retries >= MAX_RETRIES) { failed = true; return@LaunchedEffect }
        delay(if (retries == 0) 300 else 2000)
        // Some providers only allow one of the two live formats, so alternate until one works.
        if (retries > 0 && pause.recording == null) hls = !hls
        retries++
        start(C.TIME_UNSET)
    }

    LaunchedEffect(index) { if (live) { delay(5000); session.watched(item) } }
    LaunchedEffect(index) {
        val rest = model.skips(play, item).toMutableList() // Each is offered once, so going back to watch it works.
        while (rest.isNotEmpty() || skip != null) {
            delay(500)
            val now = rest.firstOrNull { player.duration > 0 && it.covers(player.currentPosition) } ?: continue
            rest -= now
            // Credits at the very end are better passed over by starting the next episode.
            if (now.name == "credits" && model.settings.skipMode == SkipMode.BUTTON && player.duration - now.to < 30_000 && upNext() != null) { credits = now; continue }
            if (model.settings.skipMode == SkipMode.AUTO) { pass(now); skipped = now; delay(3000); skipped = null }
            else { skip = now; var left = 30; while (left-- > 0 && skip != null && now.covers(player.currentPosition)) delay(500); skip = null }
        }
    }
    // Not while the controls are in use, but once offered it stays.
    LaunchedEffect(finished) { if (finished && byItself()) playNext() }
    LaunchedEffect(index) { if (!live) while (true) { delay(1000); if (player.duration > 0 && player.currentPosition > player.duration * 8 / 10) lookAhead(); offering = !declined && (nearEnd(player.currentPosition, player.duration) || credits?.covers(player.currentPosition) == true) && (offering || !controls) && upNext() != null } }
    LaunchedEffect(bannerShown) { if (live) { banner = true; delay(if (recentAt >= 0) 8000 else 4000); banner = false; recentAt = -1 } }

    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, index) {
        var stopped = false
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) { save(); stopped = true; if (live) { pause.drop(); player.stop() } else player.pause() }
            if (event == Lifecycle.Event.ON_START && stopped) { stopped = false; if (live) start(C.TIME_UNSET) }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    Immersive(true)
    DisposableEffect(Unit) {
        onDispose {
            saveCurrent()
            pause.drop()
            player.release()
        }
    }

    /** OK while a skip is on offer. Otherwise the player view would take it to show its controls. */
    val takeSkip by rememberUpdatedState { val s = skip; if (s == null || controls || offering || finished || failed) false else { pass(s); true } }

    val focus = remember { FocusRequester() }
    // A film's controls belong to the player view, which needs the remote back after a question.
    LaunchedEffect(index, failed, finished, offering) { if (!live && !failed && !finished && !offering) video[0]?.requestFocus() }
    LaunchedEffect(live, failed, options) { if (live && !failed && !options) focus.requestFocus() }

    Box(
        Modifier.fillMaxSize().background(Color.Black).onPreviewKeyEvent { e ->
            if (!live || failed) return@onPreviewKeyEvent false
            val action: (() -> Unit)? = when (e.key) {
                // Same directions as in Live TV: arrows follow the list, channel keys follow the numbers.
                Key.DirectionDown, Key.ChannelUp -> ({ move(1) })
                Key.DirectionUp, Key.ChannelDown -> ({ move(-1) })
                Key.Menu -> ({ options = true })
                Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> ({ if (e.nativeKeyEvent.repeatCount > 0) options = true else if (picking) jump(recents[recentAt]) else { carryOn(); bannerShown++ } })
                Key.DirectionLeft -> ({ if (picking) recentAt--; bannerShown++ })
                Key.DirectionRight -> ({ recentAt = if (banner) minOf(recentAt + 1, recents.lastIndex) else -1; bannerShown++ })
                in PauseKeys -> ({
                    if (e.nativeKeyEvent.repeatCount == 0) { if (!pause.paused && e.key != Key.MediaPlay) hold() else if (pause.paused && e.key != Key.MediaPause) carryOn() }
                    bannerShown++
                })
                else -> null
            }
            if (action != null && e.type == KeyEventType.KeyDown) action()
            action != null
        }.then(if (live) Modifier.focusRequester(focus).focusable() else Modifier),
    ) {
        AndroidView(
            factory = {
                object : PlayerView(it) {
                    private var taken = false
                    override fun dispatchKeyEvent(e: android.view.KeyEvent): Boolean {
                        if (e.keyCode != android.view.KeyEvent.KEYCODE_DPAD_CENTER && e.keyCode != android.view.KeyEvent.KEYCODE_ENTER && e.keyCode != android.view.KeyEvent.KEYCODE_NUMPAD_ENTER) return super.dispatchKeyEvent(e)
                        if (e.action == android.view.KeyEvent.ACTION_DOWN && e.repeatCount == 0) taken = takeSkip()
                        return taken || super.dispatchKeyEvent(e)
                    }
                }.apply {
                    video[0] = this
                    this.player = player
                    keepScreenOn = true
                    useController = !live
                    setShowSubtitleButton(true)
                    setShowNextButton(false)
                    setShowPreviousButton(false)
                    setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v -> controls = v == android.view.View.VISIBLE })
                    findViewById<DefaultTimeBar>(androidx.media3.ui.R.id.exo_progress)?.apply { setPlayedColor(Accent.toArgb()); setScrubberColor(Accent.toArgb()) }
                    if (!live) { isFocusable = true; requestFocus() }
                }
            },
            modifier = Modifier.fillMaxSize(),
            update = { if (live) it.show(model.settings.picture) else it.useController = !failed && !finished },
            onRelease = { it.player = null },
        )
        if (live) Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) { carryOn(); bannerShown++ })
        if (buffering && !failed && !pause.paused) CircularProgressIndicator(Modifier.align(Alignment.Center))
        if (live && !failed) PauseBadge(pause, Modifier.align(Alignment.TopStart)) { carryOn() }
        if (live && banner && !failed) InfoBar(session, item, 0, badges(player), rememberNow(), Modifier.align(Alignment.BottomCenter), { RecentRow(session, recents, recentAt, rememberNow(), ::jump) }, pause.behind) {
            PauseButton(pause, ::hold, ::carryOn, ::goLive) { bannerShown++ }
            if (queue.size > 1) {
                TextButton("Previous", { move(-1) })
                TextButton("Next", { move(1) })
            }
            TextButton("Options", { options = true })
        }
        if (!live && controls && !failed) Column(
            Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent))).padding(start = 40.dp, end = 40.dp, top = 28.dp, bottom = 48.dp),
        ) {
            Text(play.catchUp?.title ?: item.name, color = Ink, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            if (play.catchUp != null) Text(item.name, color = Muted, fontSize = 14.sp, maxLines = 1)
        }
        if (options) StreamOptions(model, player, {
            if (live && !failed) PauseChoices(pause, { options = false; hold() }, { options = false; carryOn() }, { options = false; goLive() })
        }) { options = false }
        if (!finished && !failed && !offering) {
            skip?.let { SkipButton(it, Modifier.align(Alignment.BottomEnd)) { pass(it) } }
            skipped?.let { SkippedNote(it, Modifier.align(Alignment.BottomEnd)) }
        }
        if (offering && !moving && !finished && !failed) upNext()?.let { NextUp(it, ::playNext, { declined = true; offering = false }, Modifier.align(Alignment.BottomEnd)) }
        if (finished && !failed) { if (moving || byItself()) CircularProgressIndicator(Modifier.align(Alignment.Center)) else upNext()?.let { NextEpisode(it, ::playNext, onClose) } }
        if (failed) Column(
            Modifier.fillMaxSize().background(Color(0xCC000000)), Arrangement.spacedBy(14.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
        ) {
            val retry = remember { FocusRequester() }
            LaunchedEffect(Unit) { retry.requestFocus() }
            Text("${item.name} isn't playing right now.", color = Ink, fontSize = 18.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton("Try again", {
                    failed = false; retries = 0
                    start(if (live) C.TIME_UNSET else player.currentPosition)
                }, Modifier.focusRequester(retry))
                TextButton("Go back", onClose)
            }
        }
    }
}

// ---------------------------------------------------------------- Live TV

/** What the stream really delivers, such as FHD, 50 FPS and 5.1. */
@OptIn(UnstableApi::class)
internal fun badges(player: ExoPlayer): List<String> = buildList {
    player.videoFormat?.let {
        if (it.height > 0) add(when { it.height >= 2160 -> "4K"; it.height >= 1080 -> "FHD"; it.height >= 720 -> "HD"; else -> "SD" })
        if (it.frameRate > 0) add("${Math.round(it.frameRate)} FPS")
    }
    when (player.audioFormat?.channelCount) { 1 -> add("Mono"); 2 -> add("Stereo"); 6 -> add("5.1"); 8 -> add("7.1") }
}

/** Plays one live channel at a time and reconnects when a stream drops. */
class LivePlayer(context: Context, private val api: (Item) -> Xtream?, private val scope: CoroutineScope, settings: Settings) {
    private var hls = settings.hls
    val player = newPlayer(context, settings)
    var channel by mutableStateOf<Item?>(null); private set
    var buffering by mutableStateOf(false); private set
    var failed by mutableStateOf(false); private set
    var quality by mutableStateOf(emptyList<String>()); private set
    private var retries = 0
    private var job: Job? = null
    val pause = LivePause((context.applicationContext as StreamBoxApp).http, LivePause.folder(context.cacheDir))

    /** Keeps the last picture on the screen while nothing is playing. */
    internal var freeze: (Boolean) -> Unit = {}

    init {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_READY) { retries = 0; quality = badges(player) }
                if (state == Player.STATE_ENDED) reconnect()
            }
            override fun onRenderedFirstFrame() { quality = badges(player) }
            override fun onVideoSizeChanged(size: VideoSize) { quality = badges(player) }
            override fun onPlayerError(error: PlaybackException) = reconnect()
        })
    }

    fun tune(item: Item) {
        if (item.key == channel?.key && !failed && (pause.recording != null || player.playbackState != Player.STATE_IDLE)) return
        pause.drop()
        channel = item
        quality = emptyList()
        // A track picked by hand belongs to the old channel. Its language is still preferred.
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().clearOverrides().build()
        retries = 0
        start()
    }

    fun stop() { job?.cancel(); pause.drop(); player.stop() }
    fun release() { job?.cancel(); pause.drop(); player.release() }

    /** Pauses. The first time, recording takes over from the player, as many providers only allow one connection. */
    fun hold() {
        val item = channel ?: return
        val server = api(item) ?: return
        if (failed || pause.paused || !pause.possible()) return
        if (pause.recording != null) player.pause() else { job?.cancel(); freeze(true); player.stop() }
        pause.hold({ server.liveUrl(item.id, it) }, hls)
        buffering = false
    }

    fun carryOn() {
        if (!pause.paused) return
        pause.carryOn()
        if (player.playbackState == Player.STATE_IDLE) start() else player.play()
    }

    fun goLive() { pause.drop(); retries = 0; start() }

    private fun start() {
        job?.cancel()
        val item = channel!!
        val server = api(item)
        failed = server == null
        if (server == null) return
        player.playWhenReady = !pause.paused
        val recording = pause.source()
        if (recording != null) player.setMediaSource(recorded(recording))
        else { freeze(false); player.setMediaItem(MediaItem.fromUri(server.liveUrl(item.id, hls))) }
        player.prepare()
    }

    private fun reconnect() {
        pause.stumbled()
        if (retries >= 5) { failed = true; buffering = false; return }
        job?.cancel()
        job = scope.launch {
            buffering = true
            delay(if (retries == 0) 300 else 2000)
            if (retries > 0 && pause.recording == null) hls = !hls // Some providers only allow one of the two formats.
            retries++
            start()
        }
    }
}

/** A live player that pauses with the app and is released with the screen. */
@Composable
fun rememberLivePlayer(model: AppModel, session: Session): LivePlayer {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = model.settings
    val tv = remember(session, settings.buffer, settings.hls, settings.ffmpegSound, settings.englishAudio) { LivePlayer(context, { session.api(it) }, scope, settings) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(tv, owner) {
        var stopped = false
        val observer = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_STOP) { stopped = true; tv.stop() }
            if (e == Lifecycle.Event.ON_START && stopped) {
                stopped = false
                if (session.section == Section.LIVE) tv.channel?.let(tv::tune)
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); tv.release() }
    }
    return tv
}

@Composable
internal fun Video(tv: LivePlayer, modifier: Modifier, picture: Picture = Picture.FIT) {
    Box(modifier.background(Color.Black)) {
        AndroidView(
            factory = { PlayerView(it).apply { useController = false; keepScreenOn = true; isFocusable = false; descendantFocusability = PlayerView.FOCUS_BLOCK_DESCENDANTS } },
            modifier = Modifier.fillMaxSize(),
            update = { it.player = tv.player; it.show(picture); tv.freeze = it::setKeepContentOnPlayerReset },
            onRelease = { it.player = null },
        )
        if (tv.failed) Text("This channel isn't playing right now.\nPress OK to try again.", Modifier.align(Alignment.Center).padding(12.dp), color = Ink)
        else if (tv.buffering) CircularProgressIndicator(Modifier.align(Alignment.Center))
        PauseBadge(tv.pause, Modifier.align(Alignment.TopStart), tv::carryOn)
    }
}

// ---------------------------------------------------------------- Audio, subtitles and picture

@OptIn(UnstableApi::class)
@Composable
fun StreamOptions(model: AppModel, player: Player, top: @Composable () -> Unit = {}, onClose: () -> Unit) {
    val names = DefaultTrackNameProvider(LocalContext.current.resources)
    var tracks by remember { mutableStateOf(player.currentTracks) }
    DisposableEffect(player) {
        val listener = object : Player.Listener { override fun onTracksChanged(now: Tracks) { tracks = now } }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    fun pick(group: Tracks.Group, index: Int) {
        val language = group.getTrackFormat(index).language
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(group.type, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
            // The next channel starts in the same language when it has it. Sound that doesn't say its language changes nothing.
            .apply { if (group.type != C.TRACK_TYPE_AUDIO) setPreferredTextLanguage(language) else if (language != null) setPreferredAudioLanguage(language) }
            .build()
    }
    @Composable fun list(type: Int) = tracks.groups.filter { it.type == type }.forEach { g ->
        for (i in 0 until g.length) if (g.isTrackSupported(i)) {
            val on = g.isTrackSelected(i)
            TextButton((if (on) "✓  " else "") + names.getTrackName(g.getTrackFormat(i)), { pick(g, i) }, Modifier.fillMaxWidth(), on)
        }
    }
    fun has(type: Int) = tracks.groups.any { it.type == type && it.isSupported }

    CompactMenu(model.settings.rowSize) { AlertDialog(
        onDismissRequest = onClose, modifier = if (wide) Modifier.width(320.dp) else Modifier, containerColor = Panel, shape = RoundedCornerShape(12.dp),
        confirmButton = { TextButton("Close", onClose) },
        text = {
            Column(Modifier.freshPress().verticalScroll(rememberScrollState()), Arrangement.spacedBy(if (wide) 3.dp else 6.dp)) {
                top()
                Heading("Picture size")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Picture.entries.forEach { p ->
                        val on = p == model.settings.picture
                        TextButton(p.label, { model.change(model.settings.copy(picture = p)) }, Modifier.startFocus(on), on)
                    }
                }
                Heading("Audio")
                if (has(C.TRACK_TYPE_AUDIO)) list(C.TRACK_TYPE_AUDIO) else Text("No audio tracks to choose from.", color = Muted, fontSize = 13.sp)
                Heading("Subtitles")
                if (has(C.TRACK_TYPE_TEXT)) {
                    val off = !tracks.isTypeSelected(C.TRACK_TYPE_TEXT)
                    TextButton(if (off) "✓  Off" else "Off", {
                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                    }, Modifier.fillMaxWidth(), off)
                    list(C.TRACK_TYPE_TEXT)
                } else Text("This channel has no subtitles.", color = Muted, fontSize = 13.sp)
            }
        },
    ) }
}
