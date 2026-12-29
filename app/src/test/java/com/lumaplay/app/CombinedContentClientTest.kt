package com.lumaplay.app

import com.lumaplay.app.data.CombinedContentClient
import com.lumaplay.app.data.ContentClient
import com.lumaplay.app.data.EpisodeItem
import com.lumaplay.app.data.EpisodeVersionPreference
import com.lumaplay.app.data.LiveChannel
import com.lumaplay.app.data.PlaybackOption
import com.lumaplay.app.data.SeriesDetail
import com.lumaplay.app.data.SeriesItem
import com.lumaplay.app.data.VodItem
import com.lumaplay.app.data.XtreamCategory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedContentClientTest {
    private class FakeClient(
        var live: List<LiveChannel> = emptyList(),
        var vod: List<VodItem> = emptyList(),
        var series: List<SeriesItem> = emptyList(),
        var details: Map<Int, SeriesDetail> = emptyMap(),
        var vodUrls: Map<Int, String> = emptyMap(),
        var episodeUrls: Map<String, String> = emptyMap(),
        var liveUrlPrefix: String = "fake://live",
        var failCatalog: Boolean = false
    ) : ContentClient {
        var optionRequests = 0
        var liveRequests = 0
        var vodRequests = 0
        override suspend fun authenticate(): Boolean = true
        override fun clearCache() {}
        private fun fail() { if (failCatalog) throw RuntimeException("catalog unavailable") }
        override suspend fun getLiveCategories(): List<XtreamCategory> { fail(); return listOf(XtreamCategory("1", "Canais")) }
        override suspend fun getLiveStreams(): List<LiveChannel> { liveRequests++; fail(); return live }
        override suspend fun getVodCategories(): List<XtreamCategory> { fail(); return listOf(XtreamCategory("1", "Filmes")) }
        override suspend fun getVodStreams(): List<VodItem> { vodRequests++; fail(); return vod }
        override suspend fun getSeriesCategories(): List<XtreamCategory> { fail(); return listOf(XtreamCategory("1", "Séries")) }
        override suspend fun getSeriesList(): List<SeriesItem> { fail(); return series }
        override suspend fun getSeriesDetail(series: SeriesItem): SeriesDetail = details[series.seriesId] ?: SeriesDetail(series)
        override suspend fun liveUrl(streamId: Int): String? = "$liveUrlPrefix/$streamId"
        override suspend fun vodUrl(streamId: Int, ext: String): String? = vodUrls[streamId]
        override suspend fun episodeUrl(episodeId: String, ext: String): String? = episodeUrls[episodeId]
        override suspend fun vodOptions(streamId: Int, ext: String): List<PlaybackOption> {
            optionRequests++
            return listOfNotNull(vodUrls[streamId]?.let { PlaybackOption(it) })
        }
        override suspend fun episodeOptions(episodeId: String, ext: String): List<PlaybackOption> {
            optionRequests++
            return listOfNotNull(episodeUrls[episodeId]?.let { PlaybackOption(it) })
        }
        override suspend fun preferredEpisodeOption(episodeId: String, ext: String, preference: EpisodeVersionPreference): PlaybackOption? =
            episodeUrls[episodeId]?.let { PlaybackOption(it) }
    }

    @Test fun combinedTitlesLiveRoutingAndFailureIsolation() = runBlocking {
        val xMovie = VodItem(11, "O Filme", categoryId = "1")
        val aMovie = VodItem(22, "o filme", categoryId = "1")
        val xOnly = VodItem(12, "Somente Xtream", categoryId = "1")
        val aOnly = VodItem(23, "Somente Addon", categoryId = "1")
        val xtream = FakeClient(
            live = listOf(LiveChannel(7, "Canal A", categoryId = "1")),
            vod = listOf(xMovie, xOnly),
            vodUrls = mapOf(11 to "fake://x/movie"),
            liveUrlPrefix = "fake://x/live"
        )
        val addon = FakeClient(
            live = listOf(LiveChannel(7, "Canal A", categoryId = "1")),
            vod = listOf(aMovie, aOnly),
            vodUrls = mapOf(22 to "fake://a/movie"),
            liveUrlPrefix = "fake://a/live"
        )
        val combined = CombinedContentClient(xtream, addon)

        val movies = combined.getVodStreams()
        assertEquals(3, movies.size)
        val matched = movies.first { it.name == "O Filme" }
        val options = combined.vodOptions(matched.streamId)
        assertEquals(listOf("Xtream Codes", "Add-on"), options.map { it.source })
        assertEquals(listOf("fake://x/movie", "fake://a/movie"), options.map { it.url })

        val channels = combined.getLiveStreams()
        assertEquals(2, channels.size)
        assertNotEquals(channels[0].streamId, channels[1].streamId)
        assertEquals(listOf("Xtream Codes", "Add-on"), channels.map { it.originLabel })
        assertEquals("fake://x/live/7", combined.liveUrl(channels[0].streamId))
        assertEquals("fake://a/live/7", combined.liveUrl(channels[1].streamId))

        val failing = FakeClient(failCatalog = true)
        val partial = CombinedContentClient(failing, addon)
        assertTrue(partial.getVodStreams().isNotEmpty())
        assertTrue(partial.getLiveStreams().isNotEmpty())
    }

    @Test fun combinedSeriesMergesCoordinatesWithoutStreamRequestsAndIdsRebuild() = runBlocking {
        val xSeries = SeriesItem(31, "A Série", categoryId = "1")
        val aSeries = SeriesItem(32, "a serie", categoryId = "1")
        val xe1 = EpisodeItem("xe1", "1", 1, 1, "Pilot")
        val xe2 = EpisodeItem("xe2", "2", 1, 2, "Second season")
        val ae1 = EpisodeItem("ae1", "1", 1, 1, "Pilot addon")
        val ae2 = EpisodeItem("ae2", "1", 2, 2, "Episode two")
        fun detailFor(series: SeriesItem, eps: List<EpisodeItem>, imdb: String) = SeriesDetail(
            series = series,
            plot = "Plot",
            imdbId = imdb,
            seasons = eps.map { it.season }.distinct(),
            episodesBySeason = eps.groupBy { it.season },
            allEpisodes = eps
        )
        val xtream = FakeClient(
            series = listOf(xSeries),
            details = mapOf(31 to detailFor(xSeries, listOf(xe1, xe2), "ttsame")),
            episodeUrls = mapOf("xe1" to "fake://x/e1")
        )
        val addon = FakeClient(
            series = listOf(aSeries),
            details = mapOf(32 to detailFor(aSeries, listOf(ae1, ae2), "ttsame")),
            episodeUrls = mapOf("ae1" to "fake://a/e1")
        )
        val combined = CombinedContentClient(xtream, addon)
        val canonical = combined.getSeriesList().single()
        val detail = combined.getSeriesDetail(canonical)
        assertEquals(0, xtream.optionRequests)
        assertEquals(0, addon.optionRequests)
        assertEquals(listOf("1", "2"), detail.seasons)
        val e1 = detail.episodesBySeason.getValue("1").first { it.episodeNum == 1 }
        assertTrue(e1.id.startsWith("mix:${canonical.seriesId}:1:1"))
        assertEquals(listOf("Xtream Codes", "Add-on"), combined.episodeOptions(e1.id).map { it.source })
        assertEquals(listOf("fake://x/e1", "fake://a/e1"), combined.episodeOptions(e1.id).map { it.url })
        val xRequestsBeforeUrl = xtream.optionRequests
        val aRequestsBeforeUrl = addon.optionRequests
        assertEquals("fake://x/e1", combined.episodeUrl(e1.id))
        assertEquals(xRequestsBeforeUrl, xtream.optionRequests)
        assertEquals(aRequestsBeforeUrl, addon.optionRequests)
        assertFalse(e1.id == "xe1" || e1.id == "ae1")

        val rebuilt = CombinedContentClient(
            FakeClient(series = listOf(xSeries), details = xtream.details, episodeUrls = xtream.episodeUrls),
            FakeClient(series = listOf(aSeries), details = addon.details, episodeUrls = addon.episodeUrls)
        )
        val rebuiltCanonical = rebuilt.getSeriesList().single()
        assertEquals(canonical.seriesId, rebuiltCanonical.seriesId)
        val rebuiltDetail = rebuilt.getSeriesDetail(rebuiltCanonical)
        assertEquals(e1.id, rebuiltDetail.episodesBySeason.getValue("1").first { it.episodeNum == 1 }.id)
    }

    @Test fun ambiguousAndDistinctTitlesRemainSeparate() = runBlocking {
        val xtream = FakeClient(vod = listOf(
            VodItem(1, "Repetido"),
            VodItem(2, "Repetido"),
            VodItem(3, "Só X")
        ))
        val addon = FakeClient(vod = listOf(
            VodItem(4, "repetido"),
            VodItem(5, "Só A")
        ))
        val combined = CombinedContentClient(xtream, addon)
        val movies = combined.getVodStreams()
        assertEquals(5, movies.size)
        assertEquals(3, movies.count { it.name.equals("Repetido", true) })
        assertTrue(movies.any { it.name == "Só X" })
        assertTrue(movies.any { it.name == "Só A" })
    }
    @Test fun combinedThreeSourcesSplitLiveAndVodCatalogs() = runBlocking {
        val xtream = FakeClient(live = listOf(LiveChannel(1, "Canal X")))
        val addon = FakeClient(live = listOf(LiveChannel(1, "Canal A")))
        val m3u = FakeClient(live = listOf(LiveChannel(1, "Canal M")))
        val combined = CombinedContentClient(xtream, addon, m3u)

        val channels = combined.getLiveStreams()
        assertEquals(3, channels.size)
        assertEquals(listOf("Xtream Codes", "Add-on", "M3U"), channels.map { it.originLabel })
        assertEquals(1, xtream.liveRequests)
        assertEquals(1, addon.liveRequests)
        assertEquals(1, m3u.liveRequests)
        assertEquals(0, xtream.vodRequests)
        assertEquals(0, addon.vodRequests)
        assertEquals(0, m3u.vodRequests)

        combined.getVodStreams()
        assertEquals(1, xtream.liveRequests)
        assertEquals(1, xtream.vodRequests)
        assertEquals(1, addon.vodRequests)
        assertEquals(1, m3u.vodRequests)
    }

    @Test fun combinedPreferredEpisodeUsesPreferredFirstAndFallsBackWithoutEnumeration() = runBlocking {
        val xSeries = SeriesItem(31, "A Série")
        val aSeries = SeriesItem(32, "a serie")
        val xe1 = EpisodeItem("xe1", "1", 1, 1, "Pilot")
        val ae1 = EpisodeItem("ae1", "1", 1, 1, "Pilot")
        fun detailFor(series: SeriesItem, ep: EpisodeItem) = SeriesDetail(
            series = series,
            seasons = listOf("1"),
            episodesBySeason = mapOf("1" to listOf(ep)),
            allEpisodes = listOf(ep)
        )
        val xtream = FakeClient(series = listOf(xSeries), details = mapOf(31 to detailFor(xSeries, xe1)))
        val addon = FakeClient(
            series = listOf(aSeries),
            details = mapOf(32 to detailFor(aSeries, ae1)),
            episodeUrls = mapOf("ae1" to "fake://a/e1")
        )
        val combined = CombinedContentClient(xtream, addon)
        val canonical = combined.getSeriesList().single()
        val ep = combined.getSeriesDetail(canonical).allEpisodes.single()
        val picked = combined.preferredEpisodeOption(ep.id, ep.ext, EpisodeVersionPreference("Add-on", "1080p"))

        assertEquals("fake://a/e1", picked?.url)
        assertEquals("Add-on", picked?.source)
        assertEquals(0, xtream.optionRequests)
        assertEquals(0, addon.optionRequests)
    }

}
