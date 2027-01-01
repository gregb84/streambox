package com.streambox.player

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class XtreamTest {
    private val web = MockWebServer()
    private val http = OkHttpClient()
    private var body = ""
    private lateinit var server: Server
    private lateinit var api: Xtream

    @Before fun start() {
        web.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setBody(body)
        }
        web.start()
        server = Server("a", "A", web.url("/").toString().trimEnd('/'))
        api = Xtream(http, server, "us er", "p/w")
    }

    @After fun stop() = web.shutdown()

    @Test fun loginAcceptsNumericOrTextAuth() = runBlocking {
        for (auth in listOf("1", "\"1\"")) {
            body = """{"user_info":{"auth":$auth,"status":"Active","exp_date":"1900000000","allowed_output_formats":["ts"]},"server_info":{}}"""
            assertEquals(LoginResult.Ok(listOf(server)), login(http, listOf(server), "u", "p"))
        }
    }

    @Test fun loginReportsRefusalExpiryAndOutage() = runBlocking {
        val dead = Server("d", "D", "http://127.0.0.1:1")
        body = """{"user_info":{"auth":0}}"""
        assertEquals(LoginResult.Refused(""), login(http, listOf(dead, server), "u", "p"))
        body = """{"user_info":{"auth":1,"status":"Expired"}}"""
        assertEquals(LoginResult.Refused("Expired"), login(http, listOf(server), "u", "p"))
        assertEquals(LoginResult.Unreachable, login(http, listOf(dead), "u", "p"))
        body = "<html>blocked</html>"
        assertEquals(LoginResult.Unreachable, login(http, listOf(server), "u", "p"))
    }

    @Test fun loginSkipsDeadServer() = runBlocking {
        body = """{"user_info":{"auth":1,"status":"Active","exp_date":null}}"""
        assertEquals(LoginResult.Ok(listOf(server)), login(http, listOf(Server("d", "D", "http://127.0.0.1:1"), server), "u", "p"))
    }

    @Test fun loginFindsEveryServerThatAcceptsIt() = runBlocking {
        body = """{"user_info":{"auth":1,"status":"Active"}}"""
        val twin = server.copy(id = "b")
        assertEquals(LoginResult.Ok(listOf(server, twin)), login(http, listOf(server, Server("d", "D", "http://127.0.0.1:1"), twin), "u", "p"))
    }

    /** Two servers can both have a stream 7 and a category 1. */
    @Test fun keepsServersApart() = runBlocking {
        body = """[{"stream_id":7,"name":"News","category_id":"1"}]"""
        val a = Xtream(http, server, "u", "p", "a:u").items(Kind.LIVE, "a:u/1").single()
        assertTrue(web.takeRequest().path!!.endsWith("category_id=1"))
        val b = Xtream(http, server, "v", "p", "b:v").items(Kind.LIVE).single()
        assertEquals(listOf("LIVE:a:u/7", "LIVE:b:v/7"), listOf(a.key, b.key))
        assertEquals("a:u/1", a.category)
        body = """[{"category_id":"1","category_name":"All news"}]"""
        assertEquals(listOf(Category("a:u/1", "All news")), Xtream(http, server, "u", "p", "a:u").categories(Kind.LIVE))
    }

    @Test fun olderProfilesGainLogins() {
        val old = com.google.gson.Gson().fromJson("""{"id":"1","name":"Me","username":"u","password":"p","serverId":"a","pin":""}""", Profile::class.java)
        val u = Account("u", "p"); val v = Account("v", "q")
        assertEquals(listOf(u), old.logins)
        assertEquals(listOf(u, v), old.withLogins(old.logins + v).logins)
        assertEquals(listOf(v), old.withLogins(listOf(v)).logins)
    }

    @Test fun readsChannelsFromArrayOrKeyedObject() = runBlocking {
        val one = """{"stream_id":7,"name":"News","stream_icon":null,"tv_archive":1,"category_ids":[1,2]}"""
        for (b in listOf("[$one]", """{"0":$one}""")) {
            body = b
            assertEquals(listOf(Item(Kind.LIVE, "7", "News", archive = true)), api.items(Kind.LIVE))
        }
    }

    @Test fun decodesGuideAndBuildsCatchUp() = runBlocking {
        body = """{"epg_listings":[{"title":"TmV3cyBhdCDigqw=","description":"","start":"2026-01-02 20:30:00","start_timestamp":"1000","stop_timestamp":"4600","has_archive":1}]}"""
        val p = api.guide("7", true).single()
        assertEquals("News at €", p.title)
        assertTrue(p.archived)
        assertTrue(api.catchUpUrl("7", p).endsWith("/timeshift/us%20er/p%2Fw/60/2026-01-02:20-30/7.ts"))
    }

    @Test fun guideShiftMovesTimesAndCatchUp() = runBlocking {
        body = """{"epg_listings":[{"title":"QQ==","start":"2026-01-01 23:30:00","start_timestamp":"1000","stop_timestamp":"4600","has_archive":1}]}"""
        api.guideShift = 60
        val p = api.guide("7", true).single()
        assertEquals(4600L to 8200L, p.start to p.stop)
        assertTrue(api.catchUpUrl("7", p).endsWith("/60/2026-01-02:00-30/7.ts"))
    }

    @Test fun arrangesGroups() {
        val a = Category("a", "A"); val b = Category("b", "B"); val c = Category("c", "C")
        assertEquals(listOf(a, b, c), Arrangement().visible(listOf(a, b, c)))
        assertEquals(listOf(c, b), Arrangement(listOf("c", "gone", "a"), setOf("a")).visible(listOf(a, b, c)))
    }

    @Test fun findsSkipsOnlyForTheRightShow() = runBlocking {
        val web = okhttp3.mockwebserver.MockWebServer()
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        web.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse {
                val url = request.requestUrl!!
                asked += url.encodedPath
                val id = url.queryParameter("imdb_id")
                return okhttp3.mockwebserver.MockResponse().setBody(if (id != null) """{"intro":{"start_ms":6000,"end_ms":105000},"recap":{"start_ms":0,"end_ms":1000},"outro":null,"asked":"$id"}"""
                    else """{"metas":[{"id":"tt0000001","name":"Twins","releaseInfo":"1978-1979"},{"id":"tt0000002","name":"Twins","releaseInfo":"2004-2009"},{"id":"tt0000003","name":"NCIS: Los Angeles","releaseInfo":"2009"}]}""")
            }
        }
        web.start()
        val (a, b) = IntroDb.segmentsUrl to IntroDb.catalogueUrl
        val key = IntroDb.tmdbKey
        IntroDb.tmdbKey = ""
        IntroDb.segmentsUrl = web.url("/").toString(); IntroDb.catalogueUrl = web.url("/").toString()
        try {
            val db = IntroDb(okhttp3.OkHttpClient())
            val intro = listOf(Skip("intro", 6000, 105_000)) // The recap is too short to be real.
            assertEquals(intro, db.skips("tt0944947", null, 1, 2))
            assertEquals(1, asked.size)
            assertEquals(emptyList<Skip>(), db.skips(null, "Twins", 1, 1)) // Could be either.
            assertEquals(intro, db.skips(null, "EN - Twins (2004) [4K]", 1, 1))
            assertEquals(intro, db.skips(null, "NCIS: Los Angeles", 1, 1))
            assertEquals(emptyList<Skip>(), db.skips(null, "Something Else", 1, 1))
            assertEquals(emptyList<Skip>(), db.skips("tt0944947", null, 0, 2))
            val before = asked.size
            db.skips("tt0944947", null, 1, 2); db.skips(null, "Twins", 1, 1)
            assertEquals("Asked once only", before, asked.size)
            assertEquals(98_500L, Skip("credits", 60_000, 120_000).target(100_000))
        } finally { IntroDb.segmentsUrl = a; IntroDb.catalogueUrl = b; IntroDb.tmdbKey = key; web.shutdown() }
        Unit
    }

    @Test fun recommendsForTheLastTenThingsWatched() = runBlocking {
        val web = okhttp3.mockwebserver.MockWebServer()
        web.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse {
                val url = request.requestUrl!!
                val n = url.encodedPath.split("/").getOrNull(3)
                val answer = okhttp3.mockwebserver.MockResponse()
                return when {
                    url.encodedPath == "/3/search/tv" -> url.queryParameter("query")!!.let { q -> if (q == "Show 3") answer.setResponseCode(500) else answer.setBody("""{"results":[{"id":${q.substringAfter(' ')},"name":"$q"}]}""") }
                    else -> answer.setBody("""{"results":[{"id":${n}00,"name":"After $n","poster_path":"/p.jpg"}]}""")
                }
            }
        }
        web.start()
        val (a, b) = IntroDb.tmdbUrl to IntroDb.tmdbKey
        IntroDb.tmdbUrl = web.url("/").toString()
        try {
            val history = (1..14).map { Viewed("SERIES:$it", Kind.SERIES, "Show $it") }
            IntroDb.tmdbKey = ""
            assertEquals(0, Recommendations(okhttp3.OkHttpClient()).because(history).size) // The version without a panel.
            IntroDb.tmdbKey = "k"
            val rows = Recommendations(okhttp3.OkHttpClient()).because(history)
            assertEquals((1..11).filter { it != 3 }.map { "Show $it" }, rows.map { it.name }) // Ten, latest first, past one that failed.
            assertEquals("After 11", rows.last().titles.single().name)
        } finally { IntroDb.tmdbUrl = a; IntroDb.tmdbKey = b; web.shutdown() }
        Unit
    }

    @Test fun findsShowsThroughTmdb() = runBlocking {
        val web = okhttp3.mockwebserver.MockWebServer()
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        var down = false
        web.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse {
                val url = request.requestUrl!!
                asked += url.encodedPath
                val answer = okhttp3.mockwebserver.MockResponse()
                if (url.encodedPath.startsWith("/3/") && (down || url.queryParameter("api_key") != "k")) return answer.setResponseCode(401)
                return answer.setBody(when (url.encodedPath) {
                    "/3/search/tv" -> """{"results":[{"id":11,"name":"Twins","original_name":"Twins","first_air_date":"1978-01-01"},{"id":12,"name":"Twins","original_name":"Twins","first_air_date":"2004-01-01"},{"id":13,"name":"Money Job","original_name":"La casa","first_air_date":"2017-05-02"}]}"""
                    "/3/tv/12/external_ids" -> """{"imdb_id":"tt0000012"}"""
                    "/3/tv/13/external_ids" -> """{"imdb_id":"tt0000013"}"""
                    "/3/tv/99/external_ids" -> """{"imdb_id":null}"""
                    "/segments" -> """{"intro":{"start_ms":${url.queryParameter("imdb_id")!!.takeLast(2)}000,"end_ms":90000}}"""
                    else -> """{"metas":[{"id":"tt0000044","name":"Money Job","releaseInfo":"2017"}]}"""
                })
            }
        }
        web.start()
        val (a, b) = IntroDb.segmentsUrl to IntroDb.catalogueUrl
        val (c, d) = IntroDb.tmdbUrl to IntroDb.tmdbKey
        val here = web.url("/").toString()
        IntroDb.segmentsUrl = here; IntroDb.catalogueUrl = here; IntroDb.tmdbUrl = here; IntroDb.tmdbKey = "k"
        try {
            val db = IntroDb(okhttp3.OkHttpClient())
            suspend fun start(name: String, show: String, tmdb: String? = null) = db.skips(null, name, 1, 1, show) { tmdb }.singleOrNull()?.from
            assertEquals(12_000L, start("Twins", "one", "12")) // The provider said which.
            assertEquals(null, start("Twins", "two"))
            assertEquals(12_000L, start("Twins (2004)", "three"))
            assertEquals(13_000L, start("ES - La Casa", "four")) // By its original name.
            assertEquals(null, start("Anything", "five", "99"))
            assertTrue(asked.none { "catalog" in it })
            down = true
            assertEquals(44_000L, start("Money Job", "six")) // Falls back.
        } finally { IntroDb.segmentsUrl = a; IntroDb.catalogueUrl = b; IntroDb.tmdbUrl = c; IntroDb.tmdbKey = d; web.shutdown() }
        Unit
    }

    /** What earlier versions saved must still load. */
    @Test fun loadsOlderSavedData() {
        val gson = com.google.gson.Gson()
        assertEquals(Settings(hls = true), gson.fromJson("""{"hls":true}""", Settings::class.java))
        // Small in 1.8 is the size now called Medium.
        assertEquals(28, gson.fromJson("""{"rows":"SMALL"}""", Settings::class.java).rowSize.row)
        // Posters saved by 1.10 get the default size.
        assertEquals(92, gson.fromJson("""{"posters":"SMALL"}""", Settings::class.java).posterSize.width)
        val old = gson.fromJson("""{"kind":"LIVE","id":"7","name":"News","icon":"","ext":"","archive":false}""", Item::class.java)
        assertEquals(Item(Kind.LIVE, "7", "News"), old)
        assertEquals(old.hashCode(), old.copy().hashCode())
    }

    @Test fun readsSeriesInBothShapes() = runBlocking {
        val ep = """{"id":"55","episode_num":1,"title":"Pilot","container_extension":"mkv","info":{"movie_image":"x"}}"""
        for (episodes in listOf("""{"1":[$ep]}""", "[[$ep]]")) {
            body = """{"seasons":[],"info":{"plot":"P","cover":"c"},"episodes":$episodes}"""
            val d = api.details(Item(Kind.SERIES, "3", "Show"))
            assertEquals("P", d.plot)
            assertEquals("1", d.seasons.single().number)
            assertTrue(api.videoUrl(d.seasons.single().episodes.single()).endsWith("/series/us%20er/p%2Fw/55.mkv"))
        }
    }

    @Test fun guideFillsGapsAndClipsOverlaps() {
        fun p(start: Long, stop: Long) = Programme("$start", "", "", start, stop, false)
        val a = p(0, 15); val b = p(20, 40); val c = p(30, 35); val d = p(35, 90)
        assertEquals(
            listOf(Cell(10, 15, a), Cell(15, 20, null), Cell(20, 40, b), Cell(40, 60, d)),
            guideCells(listOf(a, b, c, d), 10, 60),
        )
        assertEquals(listOf(Cell(10, 60, null)), guideCells(emptyList(), 10, 60))
    }

    @Test fun toleratesEmptyInfo() = runBlocking {
        body = """{"info":[],"movie_data":{}}"""
        assertEquals("", api.details(Item(Kind.MOVIE, "3", "Film", ext = "mp4")).plot)
    }

    @Test fun readsPanel() = runBlocking {
        body = """{"message":"Hi","servers":[{"id":"a","name":"Main","url":"http://x.test:8080"},{"id":"b","name":"Bad","url":"nope"}]}"""
        assertEquals(PanelInfo("Hi", listOf(Server("a", "Main", "http://x.test:8080"))), fetchPanel(http, server.url))
        body = """{"message":"","servers":[],"update":{"versionCode":3,"versionName":"1.2"}}"""
        assertEquals(Update(3, "1.2"), fetchPanel(http, server.url).update)
        body = """{"message":"","servers":[],"addons":[{"id":"x","name":"Lists","url":"https://a.test/manifest.json"},{"id":"y","name":"Bad","url":"nope"}]}"""
        assertEquals(listOf(Addon("x", "Lists", "https://a.test/manifest.json")), fetchPanel(http, server.url).addons)
        body = """{"message":"","servers":[],"update":null}"""
        assertEquals(null, fetchPanel(http, server.url).update)
    }
}
