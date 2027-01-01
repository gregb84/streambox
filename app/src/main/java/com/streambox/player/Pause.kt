package com.streambox.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

// Pausing live TV. The channel is recorded to storage while it is paused, and then played from there, still being recorded.

/**
 * Bytes written at one end and read at the other, kept in files of [piece] bytes in [folder]. Each file goes once
 * it has been read, so it never takes more room than what is still to be watched.
 */
class Spool(private val folder: File, private val limit: Long, private val piece: Long = 16L shl 20) : Closeable {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var written = 0L
    private var taken = 0L
    private var out: RandomAccessFile? = null
    private var input: RandomAccessFile? = null

    /** No more is coming, though what there is can still be read. */
    @Volatile var ended = false; private set
    @Volatile var closed = false; private set
    val full get() = lock.withLock { written - taken >= limit }
    val total get() = lock.withLock { written }

    /** Everything there will ever be has been read. */
    val done get() = lock.withLock { closed || (ended && taken == written) }

    private fun file(at: Long) = File(folder, "${at / piece}")

    /** Waits while there is no room. */
    fun write(bytes: ByteArray, count: Int) = lock.withLock {
        var from = 0
        while (from < count) {
            while (!ended && written - taken >= limit) changed.await()
            if (ended) throw IOException("Closed")
            val n = minOf((count - from).toLong(), piece - written % piece, limit - (written - taken)).toInt()
            try {
                if (written % piece == 0L) { out?.close(); folder.mkdirs(); out = RandomAccessFile(file(written), "rw") }
                out!!.write(bytes, from, n)
            } catch (e: IOException) { end(); throw e } // Storage is full or gone. What was kept still plays.
            written += n
            from += n
            changed.signalAll()
        }
    }

    /** Waits for something to read. -1 at the end. */
    fun read(to: ByteArray, offset: Int, count: Int): Int = lock.withLock {
        if (count == 0) return 0
        while (!closed && !ended && taken == written) changed.await()
        if (closed || taken == written) return -1
        val file = input ?: RandomAccessFile(file(taken), "r").also { input = it }
        val n = file.read(to, offset, minOf(count.toLong(), written - taken, piece - taken % piece).toInt())
        if (n <= 0) throw IOException("The recording was cut short")
        taken += n
        if (taken % piece == 0L) { file.close(); input = null; file(taken - 1).delete() }
        changed.signalAll()
        n
    }

    fun end() = lock.withLock { ended = true; changed.signalAll() }

    override fun close() = lock.withLock {
        if (closed) return
        ended = true
        closed = true
        try { out?.close(); input?.close() } catch (_: IOException) { }
        folder.deleteRecursively()
        changed.signalAll()
    }
}

/** Keeps recording a channel until closed, connecting again whenever it drops. [address] gives either live format. */
class Recording(private val http: OkHttpClient, private val address: (Boolean) -> String, private var hls: Boolean, folder: File, limit: Long, private val wait: Long = 2000) : Closeable {
    val spool = Spool(folder, limit)
    @Volatile private var call: Call? = null
    private var next = -1L // Number of the next piece of a playlist.
    private val worker = thread(isDaemon = true, name = "recording") { try { work() } catch (_: InterruptedException) { } finally { spool.end() } }

    private fun work() {
        var failures = 0
        while (!spool.ended) {
            val before = spool.total
            try { if (hls) playlist(address(true).toHttpUrl()) else open(address(false).toHttpUrl()).use(::keep) } catch (_: IOException) { }
            if (spool.total > before) failures = 0
            // Some providers only allow one of the two formats. Once one has worked, it stays.
            else { failures++; if (spool.total == 0L && failures > 1) hls = !hls }
            if (failures >= if (spool.total == 0L) 6 else 60) return
            Thread.sleep(if (failures == 0) wait / 8 else wait)
        }
    }

    private fun open(url: HttpUrl): Response {
        val c = http.newCall(Request.Builder().url(url).build())
        call = c
        if (spool.ended) throw IOException("Closed")
        val r = c.execute()
        if (!r.isSuccessful) { r.close(); throw IOException("Server answered ${r.code}") }
        return r
    }

    private fun keep(r: Response) {
        val source = r.body!!.source()
        // A web page saying why not is no use. In a transport stream, every 188th byte is the same.
        val head = ByteArray(188 * 3)
        if (!source.request(head.size.toLong())) throw IOException("Too short")
        source.peek().readFully(head)
        if ((0 until 188).none { head[it] == SYNC && head[it + 188] == SYNC }) throw IOException("Not a transport stream")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = source.read(buffer)
            if (n < 0) return
            spool.write(buffer, n)
        }
    }

    /** The other format: a list of short files that is fetched again and again. */
    private fun playlist(start: HttpUrl) {
        var list = start
        var news = System.nanoTime()
        while (!spool.ended) {
            val (at, text) = open(list).use { it.request.url to it.body!!.string() }
            if (!text.startsWith("#EXTM3U")) throw IOException("Not a playlist")
            val lines = text.lines().map { it.trim() }
            val files = lines.filter { it.isNotEmpty() && !it.startsWith("#") }.mapNotNull { at.resolve(it) }
            if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) { list = files.firstOrNull()?.takeIf { it != list } ?: throw IOException("Empty playlist"); continue }
            if (lines.any { it.startsWith("#EXT-X-MAP") || (it.startsWith("#EXT-X-KEY") && "METHOD=NONE" !in it) }) throw IOException("Can't be recorded")
            fun number(tag: String) = lines.firstOrNull { it.startsWith(tag) }?.substringAfter(':')?.toDoubleOrNull()
            val first = number("#EXT-X-MEDIA-SEQUENCE")?.toLong() ?: 0
            val end = first + files.size
            if (next < 0 || next > end) next = maxOf(first, end - 2) // Just started, or the server did.
            next = maxOf(next, first)
            while (next < end) { open(files[(next - first).toInt()]).use(::keep); next++; news = System.nanoTime() }
            if ("#EXT-X-ENDLIST" in lines || System.nanoTime() - news > 30_000_000_000) return
            Thread.sleep(((number("#EXT-X-TARGETDURATION") ?: 4.0) * 500).toLong().coerceIn(wait / 4, 5000))
        }
    }

    override fun close() { spool.close(); call?.cancel(); worker.interrupt() }

    private companion object { const val SYNC = 0x47.toByte() }
}

/** Whether the channel that is on is paused, and how far behind it is being watched. Each live player has one. */
class LivePause(private val http: OkHttpClient, private val folder: File) {
    var recording by mutableStateOf<Recording?>(null); private set
    var paused by mutableStateOf(false); private set

    /** Something to tell the user for a moment. */
    var note by mutableStateOf("")
    private var since = 0L
    private var before = 0L
    private var tries = 0

    private fun time() = System.nanoTime() / 1_000_000

    /** In seconds. */
    val behind get() = (before + if (paused) time() - since else 0) / 1000

    private fun room(): Long { folder.mkdirs(); return minOf(MOST, folder.usableSpace - SPARE) }

    /** False, after saying so, when there is no room to record. */
    fun possible(): Boolean {
        if (recording != null || room() >= LEAST) return true
        note = "There isn't enough free storage to pause live TV."
        return false
    }

    /** Pauses, and starts recording if it wasn't already. */
    fun hold(address: (Boolean) -> String, hls: Boolean) {
        if (recording == null) recording = Recording(http, address, hls, File(folder, "${System.nanoTime()}"), room())
        if (!paused) { since = time(); paused = true }
    }

    fun carryOn() { if (paused) { before += time() - since; paused = false; tries = 0 } }

    /** What to play now, or null for the channel itself. */
    fun source(): Spool? = recording?.spool?.let { if (it.done) { drop(); null } else it }

    /** After playing stopped by itself: gives up on a recording that is finished, or keeps failing. */
    fun stumbled() { if (recording != null && (recording!!.spool.done || ++tries > 3)) drop() }

    /** Back to live, without the recording. */
    fun drop() { recording?.close(); recording = null; paused = false; before = 0; tries = 0 }

    companion object {
        private const val MOST = 20L shl 30
        private const val SPARE = 500L shl 20 // Left for everything else on the device.
        private const val LEAST = 200L shl 20
        fun folder(cache: File) = File(cache, "live")
    }
}

/** Over the picture: how long it has been paused. Carries on by itself when there is no more room. */
@Composable
internal fun PauseBadge(pause: LivePause, modifier: Modifier = Modifier, onFull: () -> Unit) {
    var behind by remember { mutableLongStateOf(0) }
    var stopped by remember { mutableStateOf(false) }
    val full by rememberUpdatedState(onFull)
    LaunchedEffect(pause.paused) {
        while (pause.paused) {
            behind = pause.behind
            stopped = pause.recording?.spool?.ended == true
            if (pause.recording?.spool?.full == true) { pause.note = "Storage is full, so this is playing again."; full() }
            delay(500)
        }
    }
    LaunchedEffect(pause.note) { if (pause.note.isNotEmpty()) { delay(6000); pause.note = "" } }
    val text = if (pause.paused) "Paused  ${length(behind * 1000)}" + (if (stopped) "  ·  the channel stopped, so no more is being recorded" else "") else pause.note
    if (text.isNotEmpty()) Text(text, modifier.padding(12.dp).background(Color(0xE606254F), RoundedCornerShape(6.dp)).padding(horizontal = 12.dp, vertical = 5.dp), color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
}

/** For a menu, for remotes without a pause key. */
@Composable
internal fun PauseChoices(pause: LivePause, onPause: () -> Unit, onPlay: () -> Unit, onLive: () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(if (wide) 3.dp else 6.dp)) {
    TextButton(if (pause.paused) "Carry on watching" else "Pause live TV", if (pause.paused) onPlay else onPause, Modifier.fillMaxWidth())
    if (pause.recording != null) TextButton("Back to live", onLive, Modifier.fillMaxWidth())
}
