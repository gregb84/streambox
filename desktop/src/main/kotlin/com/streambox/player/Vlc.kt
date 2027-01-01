package com.streambox.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinBase
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Pixmap
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.factory.discovery.NativeDiscovery
import uk.co.caprica.vlcj.media.TrackType
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter
import uk.co.caprica.vlcj.player.embedded.EmbeddedMediaPlayer
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormat
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormatCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.RenderCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.format.RV32BufferFormat
import java.io.File
import java.nio.ByteBuffer
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.swing.SwingUtilities
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/** On Windows and Macs, the copy of VLC that comes with StreamBox. On Linux, the one that is installed. */
object Vlc {
    private val folder = File(System.getProperty("streambox.vlc") ?: (System.getProperty("compose.application.resources.dir").orEmpty() + "/vlc"))

    internal val closing = Collections.synchronizedSet(HashSet<VlcPlayer>())

    /**
     * Ends the program. Leaving the usual way can hang for good while Windows unloads VLC, and a hidden StreamBox
     * would then stop the next one from opening. Everything has been saved by now.
     */
    fun exit() {
        val until = System.currentTimeMillis() + 2000
        closing.toList().forEach { it.finish(until) }
        if (WINDOWS) Kernel32.INSTANCE.TerminateProcess(Kernel32.INSTANCE.GetCurrentProcess(), 0) else Runtime.getRuntime().halt(0)
    }

    val factory: MediaPlayerFactory by lazy {
        if (WINDOWS) for (name in listOf("libvlc", "libvlccore")) NativeLibrary.addSearchPath(name, folder.absolutePath)
        if (MAC) macVlc(folder)
        MediaPlayerFactory(if (WINDOWS || MAC) null else NativeDiscovery(), "--quiet", "--no-video-title-show", "--no-osd", "--no-snapshot-preview", "--no-sub-autodetect-file", "--no-lua")
    }
}

/** Volume, the same for everything that plays and kept for next time. */
object Sound {
    var volume by mutableIntStateOf(100); private set
    var muted by mutableStateOf(false)
        private set

    /** Bumped to show the volume on the screen for a moment. */
    var shown by mutableIntStateOf(0); private set
    var save: (Int) -> Unit = {}
    internal val players = HashSet<VlcPlayer>()

    fun set(value: Int) { volume = value.coerceIn(0, 100); muted = false; apply(); save(volume) }
    fun change(by: Int) { set(volume + by); shown++ }
    fun mute(on: Boolean = !muted) { muted = on; apply(); shown++ }
    private fun apply() = players.forEach { it.applyVolume() }
}

class Track(val id: Int, val name: String)

/**
 * One VLC player. Everything here is called from, and reports to, the window's thread. VLC itself is worked from
 * a thread of its own, because stopping a dead stream can take it seconds.
 *
 * VLC hands over finished pictures and Compose draws them, so menus can lie on top of the video.
 */
class VlcPlayer(private val settings: Settings) {
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "vlc").apply { isDaemon = true } }
    private lateinit var vlc: EmbeddedMediaPlayer // Only touched by the worker.

    var buffering by mutableStateOf(false); private set
    var playing by mutableStateOf(false); private set

    /** Live TV is paused. The screen stays on, so the PC doesn't go to sleep while it is being recorded. */
    var holding by mutableStateOf(false)

    /** False before anything was opened, and after stopping or failing. */
    var active = false; private set
    var position by mutableLongStateOf(0); private set
    var duration by mutableLongStateOf(0); private set
    var quality by mutableStateOf(emptyList<String>()); private set
    var audioTracks by mutableStateOf(emptyList<Track>()); private set
    var audioTrack by mutableIntStateOf(-1); private set
    var textTracks by mutableStateOf(emptyList<Track>()); private set
    var textTrack by mutableIntStateOf(-1); private set

    var onReady: () -> Unit = {}
    var onEnd: () -> Unit = {}
    var onError: () -> Unit = {}

    // Picked by hand. The next channel starts with the same ones when it has them.
    private var wantedAudio: String? = null
    private var wantedText: String? = null

    private var turn = 0 // Which opening is current; news from earlier ones is ignored.
    @Volatile private var playingTurn = 0
    private var ready = false
    private var lastSign = 0L
    private var paused = false

    // ---- Pictures

    internal var frame by mutableStateOf<Image?>(null); private set
    private val waiting = AtomicReference<Image?>()

    /**
     * Width over height, as the stream says it should be shown. What VLC hands over can differ: it rounds the size
     * up a little and stretches to fit, and old channels often have oblong pixels.
     */
    private var proportion by mutableStateOf(0f)
    internal val shape get() = if (proportion > 0) proportion else frame?.let { it.width.toFloat() / it.height } ?: 0f

    private val format = object : BufferFormatCallback {
        /** Larger pictures than this are shrunk by VLC, which costs far less than moving them around whole. */
        override fun getBufferFormat(width: Int, height: Int): BufferFormat {
            // The size includes a few spare lines and columns, so 1080p comes in a little above 1080.
            if (width <= 1984 && height <= 1152) return RV32BufferFormat(width, height)
            val k = minOf(1920f / width, 1088f / height)
            return RV32BufferFormat((width * k).roundToInt() and 1.inv(), (height * k).roundToInt() and 1.inv())
        }
        override fun newFormatSize(bufferWidth: Int, bufferHeight: Int, displayWidth: Int, displayHeight: Int) = Unit
        override fun allocatedBuffers(buffers: Array<out ByteBuffer>) = Unit
    }

    private val render = object : RenderCallback {
        override fun lock(player: MediaPlayer) = Unit
        override fun unlock(player: MediaPlayer) = Unit
        override fun display(player: MediaPlayer, buffers: Array<out ByteBuffer>, format: BufferFormat, displayWidth: Int, displayHeight: Int) {
            val address = Pointer.nativeValue(Native.getDirectBufferPointer(buffers[0]))
            val image = Pixmap.make(ImageInfo(format.width, format.height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE), address, format.pitches[0]).use { Image.makeFromPixmap(it) }
            val of = playingTurn
            waiting.getAndSet(image)?.close() // The window was too busy to show that one.
            SwingUtilities.invokeLater {
                val next = waiting.getAndSet(null) ?: return@invokeLater
                if (of != turn || !active) return@invokeLater next.close()
                val old = frame
                frame = next
                old?.close()
            }
        }
    }

    private val events = object : MediaPlayerEventAdapter() {
        override fun buffering(player: MediaPlayer, percent: Float) = tell { buffering = percent < 100f; sign() }
        override fun playing(player: MediaPlayer) { tell { playing = true; paused = false; sign() }; work { setVolume() } }
        override fun paused(player: MediaPlayer) = tell { playing = false }
        override fun lengthChanged(player: MediaPlayer, length: Long) = tell { duration = length }
        override fun timeChanged(player: MediaPlayer, time: Long) = tell {
            position = time
            sign()
            if (!ready && time > 0) { ready = true; buffering = false; onReady(); look() }
        }
        override fun finished(player: MediaPlayer) = tell {
            playing = false; buffering = false; active = false
            // VLC also calls it finished when there was nothing to play at all.
            if (!ready) fail() else { if (duration > 0) position = duration; onEnd() }
        }
        override fun error(player: MediaPlayer) = tell { playing = false; buffering = false; active = false; fail() }
        override fun videoOutput(player: MediaPlayer, count: Int) = look()
        override fun elementaryStreamAdded(player: MediaPlayer, type: TrackType, id: Int) = look()
        override fun elementaryStreamDeleted(player: MediaPlayer, type: TrackType, id: Int) = look()
        override fun elementaryStreamSelected(player: MediaPlayer, type: TrackType, id: Int) = look()
    }

    init {
        Sound.players += this
        work {
            vlc = Vlc.factory.mediaPlayers().newEmbeddedMediaPlayer()
            vlc.videoSurface().set(Vlc.factory.videoSurfaces().newVideoSurface(format, render, true))
            vlc.events().addMediaPlayerEventListener(events)
        }
    }

    /** Waits for a released player to let go of its stream. */
    internal fun finish(until: Long) { worker.awaitTermination(maxOf(0, until - System.currentTimeMillis()), TimeUnit.MILLISECONDS) }

    private fun work(task: () -> Unit) { try { worker.execute(task) } catch (_: RejectedExecutionException) { } }

    /** Passes on something VLC reported, unless it is about something no longer wanted. */
    private fun tell(news: () -> Unit) {
        val of = playingTurn
        SwingUtilities.invokeLater { if (of == turn && active) news() }
    }

    private fun sign() { lastSign = System.currentTimeMillis() }

    /** Nothing has been heard for too long, though it should be playing. */
    val stalled get() = active && !paused && System.currentTimeMillis() - lastSign > 20_000

    // ---- Controls

    private val asked = AtomicReference<(() -> Unit)?>()

    /** Opening and stopping. Changing channel quickly only carries out the last one. */
    private fun ask(task: () -> Unit) { asked.set(task); work { asked.getAndSet(null)?.invoke() } }

    private var again: (() -> Unit)? = null
    private var address = "" to emptyMap<String, String>()

    /** Something that never started may only lack a certificate, so it gets one more go if Windows can supply that. */
    private fun fail() {
        val (url, headers) = address
        if (ready || !Certificates.worthAsking(url)) return onError()
        val mine = turn
        active = true
        buffering = true
        sign()
        thread(isDaemon = true, name = "certificates") {
            val found = Certificates.fetch(url, headers)
            SwingUtilities.invokeLater {
                if (mine != turn) return@invokeLater // Something else was opened, or it was closed.
                if (found) again?.invoke() else { active = false; buffering = false; onError() }
            }
        }
    }

    fun open(url: String, from: Long = 0, headers: Map<String, String> = emptyMap()) {
        val mine = ++turn
        address = url to headers
        again = { open(url, from, headers) }
        clear()
        active = true
        buffering = true
        paused = false
        sign()
        fun header(name: String) = headers.entries.firstOrNull { it.key.equals(name, true) }?.value
        val options = listOfNotNull(
            ":http-user-agent=${header("User-Agent") ?: USER_AGENT}",
            header("Referer")?.let { ":http-referrer=$it" },
            ":network-caching=" + when (settings.buffer) { Buffer.SMALL -> 600; Buffer.NORMAL -> 1500; Buffer.LARGE -> 6000 },
            if (from > 0) ":start-time=${from / 1000}" else null,
            if (settings.englishAudio) ":audio-language=en" else null,
        )
        ask {
            vlc.controls().stop()
            playingTurn = mine
            if (!vlc.media().play(url, *options.toTypedArray())) tell { active = false; buffering = false; fail() }
        }
    }

    private fun clear() {
        holding = false
        ready = false; proportion = 0f; playing = false; buffering = false; position = 0; duration = 0
        quality = emptyList(); audioTracks = emptyList(); textTracks = emptyList()
        frame.also { frame = null }?.close()
    }

    /** Stops, but leaves the last picture on the screen. */
    fun freeze() { turn++; active = false; playing = false; buffering = false; holding = true; ask { vlc.controls().stop() } }

    fun stop() { turn++; active = false; clear(); ask { vlc.controls().stop() } }

    fun release() {
        turn++
        active = false
        Sound.players -= this
        clear()
        work { vlc.controls().stop(); vlc.release() }
        worker.shutdown()
        Vlc.closing += this
        Vlc.closing.removeAll { it.worker.isTerminated }
    }

    fun pause(on: Boolean) { paused = on; if (!on) sign(); work { vlc.controls().setPause(on) } }

    fun seek(to: Long) {
        position = to.coerceIn(0, maxOf(0, duration - 1000))
        val time = position
        work { vlc.controls().setTime(time) }
    }

    internal fun applyVolume() = work(::setVolume)
    private fun setVolume() { vlc.audio().isMute = Sound.muted; vlc.audio().setVolume(Sound.volume) }

    fun pickAudio(track: Track) { wantedAudio = track.name; audioTrack = track.id; work { vlc.audio().setTrack(track.id) } }
    fun pickText(track: Track?) { wantedText = track?.name; textTrack = track?.id ?: -1; work { vlc.subpictures().setTrack(track?.id ?: -1) } }

    /** Finds out what the stream holds. */
    private fun look() = work {
        val info = vlc.media().info() ?: return@work
        val picture = info.videoTracks().firstOrNull()
        val sound = info.audioTracks().firstOrNull { it.id() == vlc.audio().track() } ?: info.audioTracks().firstOrNull()
        val audio = vlc.audio().trackDescriptions().filter { it.id() >= 0 }.map { Track(it.id(), it.description()) }
        val text = vlc.subpictures().trackDescriptions().filter { it.id() >= 0 }.map { Track(it.id(), it.description()) }
        val audioNow = vlc.audio().track()
        val textNow = vlc.subpictures().track()
        tell {
            proportion = if (picture == null || picture.width() <= 0 || picture.height() <= 0) 0f else {
                val oblong = picture.sampleAspectRatio() > 0 && picture.sampleAspectRatioBase() > 0
                picture.width().toFloat() / picture.height() * if (oblong) picture.sampleAspectRatio().toFloat() / picture.sampleAspectRatioBase() else 1f
            }
            quality = buildList {
                picture?.let {
                    if (it.height() > 0) add(when { it.height() >= 2160 -> "4K"; it.height() >= 1080 -> "FHD"; it.height() >= 720 -> "HD"; else -> "SD" })
                    if (it.frameRate() > 0 && it.frameRateBase() > 0) add("${(it.frameRate().toFloat() / it.frameRateBase()).roundToInt()} FPS")
                }
                when (sound?.channels()) { 1 -> add("Mono"); 2 -> add("Stereo"); 6 -> add("5.1"); 8 -> add("7.1") }
            }
            audioTracks = audio; audioTrack = audioNow; textTracks = text; textTrack = textNow
            audio.firstOrNull { it.name == wantedAudio }?.let { if (it.id != audioNow) pickAudio(it) }
            text.firstOrNull { it.name == wantedText }?.let { if (it.id != textNow) pickText(it) }
        }
    }
}

/** The picture, on black. */
@Composable
fun Picture(player: VlcPlayer, picture: Picture, modifier: Modifier) {
    val awake = player.playing || player.holding
    LaunchedEffect(awake) {
        if (!WINDOWS) { if (awake) (if (MAC) MacAwake() else LinuxAwake()).use { awaitCancellation() }; return@LaunchedEffect }
        // Keeps the screen on. Windows wants reminding.
        while (awake) { Kernel32.INSTANCE.SetThreadExecutionState(WinBase.ES_DISPLAY_REQUIRED or WinBase.ES_SYSTEM_REQUIRED); delay(30_000) }
    }
    Canvas(modifier.background(Color.Black).clipToBounds()) {
        val image = player.frame ?: return@Canvas
        val shape = player.shape
        val wider = shape > size.width / size.height
        val (w, h) = when {
            picture == Picture.STRETCH -> size.width to size.height
            wider == (picture == Picture.FIT) -> size.width to size.width / shape
            else -> size.height * shape to size.height
        }
        drawIntoCanvas {
            it.nativeCanvas.drawImageRect(image, Rect.makeWH(image.width.toFloat(), image.height.toFloat()), Rect.makeXYWH((size.width - w) / 2, (size.height - h) / 2, w, h), SamplingMode.LINEAR, null, true)
        }
    }
}
