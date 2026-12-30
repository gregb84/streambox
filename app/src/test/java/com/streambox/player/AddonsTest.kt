package com.streambox.player

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AddonsTest {
    private val web = MockWebServer()
    private val answers = HashMap<String, String>()
    private lateinit var client: AddonClient

    @Before fun start() {
        web.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                answers[request.path!!]?.let { MockResponse().setBody(it) } ?: MockResponse().setResponseCode(404)
        }
        web.start()
        client = AddonClient(OkHttpClient(), Addon("a", "Test", web.url("/key/manifest.json").toString()))
    }

    @After fun stop() = web.shutdown()

    @Test fun readsWhatAnAddonOffers() = runBlocking {
        answers["/key/manifest.json"] = """{"name":"T","types":["movie","series","tv"],"idPrefixes":["tt"],
            "resources":["catalog",{"name":"stream","types":["movie"],"idPrefixes":["tt","kitsu:"]}],
            "catalogs":[{"type":"movie","id":"top","name":"Popular","extra":[{"name":"skip"}]},
                {"type":"series","id":"year","name":"New","extra":[{"name":"genre","isRequired":true,"options":["2026","2025"]}]},
                {"type":"movie","id":"find","name":"Search","extra":[{"name":"search","isRequired":true}]},
                {"type":"tv","id":"live","name":"TV"}]}"""
        val m = client.manifest()
        assertEquals(listOf(Catalog("a", "movie", "top", "Popular", null, true), Catalog("a", "series", "year", "New", "2026", false, listOf("2026", "2025"))), m.catalogs)
        assertEquals(listOf("find"), m.searches.map { it.id }) // Can only be searched, so it isn't a list to browse.
        assertTrue(m.offers("stream", "movie", "kitsu:1"))
        assertFalse(m.offers("stream", "series", "tt1"))
        assertFalse(m.offers("stream", "movie", "xx1"))
        assertFalse(m.offers("meta", "movie", "tt1"))
    }

    @Test fun loadsListsPageByPage() = runBlocking {
        answers["/key/catalog/movie/top.json"] = """{"metas":[{"id":"tt1","name":"One","releaseInfo":"2020","imdbRating":"7.5","genres":["Drama"]},{"id":"tt2","name":"Two"},{"name":"No id"}]}"""
        answers["/key/catalog/movie/top/skip=2.json"] = """{"metas":[{"id":"tt2","name":"Two"},{"id":"tt3","name":"Three"}]}"""
        answers["/key/catalog/movie/top/skip=4.json"] = """{"metas":[]}"""
        val pages = CatalogPages(client, Catalog("a", "movie", "top", "Popular", null, true))
        repeat(4) { pages.more() }
        assertEquals(listOf("One", "Two", "Three"), pages.titles.map { it.name })
        assertTrue(pages.ended && !pages.failed)
        assertEquals(2020 to "2020  ·  Drama  ·  7.5 / 10", pages.titles[0].run { year to facts })
        answers["/key/catalog/series/x/genre=Sci-Fi%20%26%20Fantasy.json"] = """{"metas":[{"id":"tt9","name":"Nine"}]}"""
        assertEquals("Nine", client.catalog(Catalog("a", "series", "x", "X", "Sci-Fi & Fantasy", false), 0).single().name)
        answers["/key/catalog/movie/top/search=tom%20%26%20jerry%2F2.json"] = """{"metas":[{"id":"tt8","name":"Eight"}]}"""
        assertEquals("Eight", client.catalog(Catalog("a", "movie", "top", "Popular", null, true), 0, "tom & jerry/2").single().name)
        val broken = CatalogPages(client, Catalog("a", "movie", "gone", "Gone", null, true)).apply { more() }
        assertTrue(broken.failed && !broken.ended)
    }

    @Test fun sortsEpisodesWithSpecialsLast() = runBlocking {
        answers["/key/meta/series/tt5.json"] = """{"meta":{"id":"tt5","name":"Show","videos":[{"id":"tt5:0:1","season":0,"episode":1},{"id":"tt5:1:2","season":1,"number":2,"name":"B"},{"id":"tt5:1:1","season":1,"episode":1,"title":"A"}]}}"""
        assertEquals(listOf("tt5:1:1", "tt5:1:2", "tt5:0:1"), client.info("series", "tt5")!!.videos.map { it.id })
    }

    @Test fun keepsOnlyDirectWebLinks() = runBlocking {
        answers["/key/stream/series/tt5%3A1%3A1.json"] = """{"streams":[{"infoHash":"abc","name":"T"},{"ytId":"x"},{"externalUrl":"https://e.test"},
            {"url":"magnet:?xt=1"},{"url":"https://v.test/a.mp4","name":"HD\n1080p","title":"Big","behaviorHints":{"bingeGroup":"x|1080p","proxyHeaders":{"request":{"Referer":"https://r.test"}}}}]}"""
        val links = client.links("series", "tt5:1:1")
        assertEquals(listOf(Link("https://v.test/a.mp4", "HD  ·  1080p", "Big", mapOf("Referer" to "https://r.test"), group = "x|1080p")), links.list.map { it.copy(addon = null) })
        val all = listOf(Link("1", "SD", "", addon = "a", group = "sd"), Link("2", "HD", "", addon = "b", group = "hd"), Link("3", "HD new", "", addon = "a", group = "hd"))
        fun next(label: String, addon: String?, group: String?) = sameSource(Link("0", label, "", addon = addon, group = group), all)?.url
        assertEquals(listOf("3", "1", "2", null), listOf(next("HD", "a", "hd"), next("SD", "a", null), next("HD", null, null), next("4K", "a", "4k")))
        assertEquals(1, links.torrents)
    }

    @Test fun matchesProviderNames() {
        fun same(name: String, wanted: String, year: Int?) = sameTitle(name, plainTitle(wanted), year)
        for (name in listOf("The Matrix", "EN - The Matrix (1999)", "|UK| The Matrix 1999", "[4K] The Matrix (1999) [HDR]", "THE MATRIX - 1999", "The Matrix (1999) (Multi)")) assertTrue(name, same(name, "The Matrix", 1999))
        assertTrue(same("Amelie (2001)", "Amélie", 2001))
        assertTrue(same("1917 (2019)", "1917", 2019))
        assertTrue(same("Fast and Furious", "Fast & Furious", 2009))
        assertTrue(same("IT: Chapter Two (2019)", "It Chapter Two", 2019))
        assertFalse(same("The Matrix Reloaded (2003)", "The Matrix", 1999))
        assertFalse(same("Dune (1984)", "Dune", 2021))
        assertFalse(same("Blade Runner 2049 (2017)", "Blade Runner", 1982))
    }
}
