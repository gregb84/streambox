package com.streambox.player

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.concurrent.thread
import kotlin.random.Random

/** Recording a channel while it is paused. */
class PauseTest {
    private val folder: File = Files.createTempDirectory("pause").toFile()
    private val web = MockWebServer()

    @After fun tearDown() { web.shutdown(); folder.deleteRecursively() }

    private fun Spool.readAll(size: Int = 1000): ByteArray = java.io.ByteArrayOutputStream().also { o -> val b = ByteArray(size); while (true) { val n = read(b, 0, size); if (n < 0) break; o.write(b, 0, n) } }.toByteArray()
    private fun packets(n: Int, mark: Int) = ByteArray(188 * n) { if (it % 188 == 0) 0x47 else mark.toByte() }

    @Test(timeout = 20_000) fun readsWhatWasWrittenAndCleansUp() {
        val dir = File(folder, "a")
        val spool = Spool(dir, 3000, piece = 1000) // Smaller than the data, so the writer has to wait for the reader.
        val data = Random(1).nextBytes(50_123)
        thread { for (at in data.indices step 777) { val part = data.copyOfRange(at, minOf(at + 777, data.size)); spool.write(part, part.size) }; spool.end() }
        Thread.sleep(300)
        assertTrue(spool.full)
        assertTrue("Never more than the limit", dir.listFiles()!!.sumOf { it.length() } <= 4000)
        assertArrayEquals(data, spool.readAll())
        assertTrue(spool.done)
        spool.close()
        assertTrue(!dir.exists())
    }

    @Test(timeout = 20_000) fun closingLetsGoOfAWaitingReader() {
        val spool = Spool(File(folder, "b"), 1000)
        var got = 0
        val reader = thread { got = spool.read(ByteArray(10), 0, 10) }
        Thread.sleep(200)
        spool.close()
        reader.join()
        assertEquals(-1, got)
    }

    private fun record(answer: (String) -> MockResponse): Recording {
        web.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = answer(request.path!!) }
        web.start()
        return Recording(OkHttpClient(), { web.url(if (it) "/1.m3u8" else "/1.ts").toString() }, false, File(folder, "r"), 10_000_000, wait = 40)
    }

    @Test(timeout = 20_000) fun carriesOnAfterTheConnectionDrops() {
        var asked = 0
        val r = record { if (++asked > 3) MockResponse().setResponseCode(404) else MockResponse().setBody(Buffer().write(packets(50, asked))) }
        val all = r.spool.readAll()
        assertArrayEquals(packets(50, 1) + packets(50, 2) + packets(50, 3), all)
        r.close()
    }

    @Test(timeout = 20_000) fun recordsTheOtherFormatWhenItHasTo() {
        var lists = 0
        val r = record { path ->
            when {
                path == "/1.ts" -> MockResponse().setBody("<html>${"Not allowed ".repeat(100)}</html>")
                path == "/1.m3u8" -> MockResponse().setBody("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nlist/x.m3u8\n")
                path == "/list/x.m3u8" -> { // Moves along by one each time, and keeps three.
                    val first = lists++.coerceAtMost(4)
                    MockResponse().setBody("#EXTM3U\n#EXT-X-TARGETDURATION:0.01\n#EXT-X-MEDIA-SEQUENCE:$first\n" + (first..first + 2).joinToString("") { "#EXTINF:2,\n$it.ts\n" } + if (first == 4) "#EXT-X-ENDLIST\n" else "")
                }
                else -> MockResponse().setBody(Buffer().write(packets(4, path.removeSuffix(".ts").takeLast(1).toInt())))
            }
        }
        val want = (1..6).map { packets(4, it) }.reduce { a, b -> a + b }
        val got = ByteArray(want.size)
        var at = 0
        while (at < got.size) { val n = r.spool.read(got, at, got.size - at); assertTrue("Ended at $at", n > 0); at += n }
        assertArrayEquals("Each piece once and in order, from the last two on", want, got)
        r.close()
    }

    @Test(timeout = 20_000) fun givesUpOnAChannelThatNeverAnswers() {
        val r = record { MockResponse().setResponseCode(403) }
        assertEquals(0, r.spool.readAll().size)
        assertTrue(r.spool.done)
        r.close()
    }
}
