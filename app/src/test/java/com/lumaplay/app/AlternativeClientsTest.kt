package com.lumaplay.app

import com.lumaplay.app.data.SourceConfig
import com.lumaplay.app.data.SourceKind
import com.lumaplay.app.data.XtreamAccount
import com.lumaplay.app.data.fetchText
import com.lumaplay.app.data.readCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AlternativeClientsTest {
    @Test fun m3uParsesBomCrlfQuotesAndRelative() {
        val base = "https://example.test/lists/index.m3u".toHttpUrl()
        val raw = "\uFEFF#EXTM3U x-tvg-url=\"https://epg.example.test/guide.xml\"\r\n#EXTINF:-1 tvg-name=\"Canal, A\" group-title=\"Grupo, X\" tvg-logo=\"https://img.test/a.png\",Nome, Principal\r\n../tv/canal.m3u8\r\n#EXTGRP:Filmes\r\n#EXTINF:-1 tvg-logo=\"ftp://bad\",Filme\r\nhttps://cdn.example.test/movies/a.mp4\r\n#EXTINF:-1 group-title=\"Stale\",Bad scheme\r\nftp://cdn.example.test/bad.mp4\r\n#EXTINF:-1 group-title=\"Stale pipe\",Bad pipe\r\nhttps://cdn.example.test/pipe.mp4|x=1\r\n#EXTINF:-1 group-title=\"Stale credential\",Bad credential\r\n//user:pass@cdn.example.test/network.mp4\r\n#EXTINF:-1,Sem Grupo\r\nhttps://cdn.example.test/movies/fresh.mp4\r\n"
        val entries = com.lumaplay.app.data.parseM3u(raw, base)
        assertEquals(3, entries.size)
        assertEquals("Nome, Principal", entries[0].name)
        assertEquals("Grupo, X", entries[0].group)
        assertEquals("https://example.test/tv/canal.m3u8", entries[0].url)
        assertEquals("Filmes", entries[1].group)
        assertTrue(entries[1].vod)
        assertEquals("", entries[1].logo)
        assertEquals("Sem Grupo", entries[2].name)
        assertEquals("Outros", entries[2].group)
    }

    @Test fun m3uLocalRejectsRelativeAndSchemesAndHlsRejected() {
        assertTrue(com.lumaplay.app.data.parseM3u("#EXTM3U\n#EXTINF:-1,X\nfile:///tmp/x.mp4\n").isEmpty())
        assertTrue(com.lumaplay.app.data.parseM3u("#EXTM3U\n#EXTINF:-1,X\nrelative/file.mp4\n").isEmpty())
        assertTrue(com.lumaplay.app.data.parseM3u("#EXTM3U\n#EXTINF:-1,X\nhttps://cdn.example.test/x.txt\n").isEmpty())
        assertTrue(com.lumaplay.app.data.parseM3u("#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXTINF:10,x\nseg.ts\n").isEmpty())
    }

    @Test fun addonEndpointPreservesEncodedPrefixAndIdSegment() {
        val m = "https://addon.test/prefix%7Cabc/manifest.json".toHttpUrl()
        val e = com.lumaplay.app.data.addonEndpoint(m, "stream", "series", "tt123:1:2")
        assertTrue(e.encodedPath.contains("/prefix%7Cabc/stream/series/"))
        assertEquals("tt123:1:2.json", e.pathSegments.last())
        val withSlash = com.lumaplay.app.data.addonEndpoint(m, "meta", "series", "a/b")
        assertEquals("a/b.json", withSlash.pathSegments.last())
        assertTrue(withSlash.encodedPath.endsWith("/meta/series/a%2Fb.json"))
    }

    @Test fun addonSeparatesPrimaryVodAndSecondaryLiveCatalogs() {
        val server = MockWebServer()
        server.start()
        fun manifest(name: String, catalogs: String) = server.enqueue(MockResponse().setBody("{\"id\":\"$name\",\"version\":\"1\",\"name\":\"$name\",\"resources\":[\"catalog\",\"meta\",\"stream\"],\"types\":[\"movie\",\"series\",\"tv\"],\"catalogs\":$catalogs}"))
        manifest("vod", "[{\"type\":\"movie\",\"id\":\"movies\",\"name\":\"Filmes\"},{\"type\":\"series\",\"id\":\"shows\",\"name\":\"Séries\"}]")
        server.enqueue(MockResponse().setBody("{\"metas\":[{\"id\":\"m1\",\"type\":\"movie\",\"name\":\"Movie\",\"poster\":\"https://img.test/m.jpg\"}]}"))
        server.enqueue(MockResponse().setBody("{\"metas\":[{\"id\":\"s1\",\"type\":\"series\",\"name\":\"Show\"}]}"))
        manifest("live", "[{\"type\":\"tv\",\"id\":\"tv\",\"name\":\"TV\"}]")
        server.enqueue(MockResponse().setBody("{\"metas\":[{\"id\":\"c1\",\"type\":\"tv\",\"name\":\"Channel\"}]}"))
        val base = server.url("/manifest.json").toString()
        val client = com.lumaplay.app.data.AddonClient(base, base)
        kotlinx.coroutines.runBlocking {
            assertTrue(client.authenticate())
            assertEquals(1, client.getVodStreams().size)
            assertEquals(1, client.getSeriesList().size)
            assertEquals(1, client.getLiveStreams().size)
            assertEquals("Movie", client.getVodStreams()[0].name)
            assertEquals("Channel", client.getLiveStreams()[0].name)
        }
        server.close()
    }

    @Test fun addonStreamFallbackPicksCleanHls() {
        val server = MockWebServer(); server.start()
        server.enqueue(MockResponse().setBody("{\"id\":\"x\",\"version\":\"1\",\"name\":\"x\",\"resources\":[\"catalog\",\"stream\"],\"types\":[\"tv\"],\"catalogs\":[{\"type\":\"tv\",\"id\":\"t\"}]}"))
        server.enqueue(MockResponse().setBody("{\"metas\":[{\"id\":\"c\",\"type\":\"tv\",\"name\":\"Canal\"}]}"))
        server.enqueue(MockResponse().setBody("{\"streams\":[{\"externalUrl\":\"https://bad.example/embed\"},{\"url\":\"" + server.url("/html.m3u8").toString() + "\"},{\"url\":\"" + server.url("/ad.m3u8").toString() + "\"},{\"url\":\"" + server.url("/headeronly.m3u8").toString() + "\"},{\"url\":\"" + server.url("/tagonly.m3u8").toString() + "\"},{\"url\":\"" + server.url("/good.m3u8").toString() + "\"}]}"))
        server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody("<html>embed</html>"))
        server.enqueue(MockResponse().setBody("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-CUE-OUT:30\n#EXTINF:4,\na.ts\n"))
        server.enqueue(MockResponse().setBody("#EXTM3U\n#EXTINF:4,\nb.ts\n"))
        server.enqueue(MockResponse().setBody("#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nb.ts\n"))
        server.enqueue(MockResponse().setBody("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nb.ts\n"))
        val client = com.lumaplay.app.data.AddonClient("", server.url("/manifest.json").toString())
        kotlinx.coroutines.runBlocking {
            assertTrue(client.authenticate())
            assertEquals(server.url("/good.m3u8").toString(), client.liveUrl(client.getLiveStreams()[0].streamId))
        }
        server.close()
    }


    @Test fun addonPaginationUsesObservedOffsetsAndCollectsAllIds() {
        val server = MockWebServer(); server.start()
        server.enqueue(MockResponse().setBody("{\"id\":\"x\",\"version\":\"1\",\"name\":\"x\",\"resources\":[\"catalog\"],\"types\":[\"movie\"],\"catalogs\":[{\"type\":\"movie\",\"id\":\"m\",\"extra\":[{\"name\":\"skip\"}]}]}"))
        server.enqueue(MockResponse().setBody("{\"metas\":[{\"id\":\"m1\",\"type\":\"movie\",\"name\":\"Um\"},{\"id\":\"m2\",\"type\":\"movie\",\"name\":\"Dois\"}]}"))
        server.enqueue(MockResponse().setBody("{\"metas\":[{\"id\":\"m3\",\"type\":\"movie\",\"name\":\"Três\"}]}"))
        server.enqueue(MockResponse().setBody("{\"metas\":[]}"))
        val client = com.lumaplay.app.data.AddonClient(server.url("/manifest.json").toString(), "")
        kotlinx.coroutines.runBlocking {
            assertTrue(client.authenticate())
            assertEquals(listOf("Um", "Dois", "Três"), client.getVodStreams().map { it.name })
        }
        assertEquals("/manifest.json", server.takeRequest().path)
        assertEquals("/catalog/movie/m.json", server.takeRequest().path)
        assertEquals("/catalog/movie/m/skip=2.json", server.takeRequest().path)
        assertEquals("/catalog/movie/m/skip=3.json", server.takeRequest().path)
        server.close()
    }

    @Test fun addonExtensionlessMp4KeepsOriginalQueryAndFollowsRedirectForProbe() {
        val server = MockWebServer(); server.start()
        fun mp4Body() = Buffer().writeInt(16).writeUtf8("ftypisom").writeInt(0)
        val original = server.url("/play?access=test%2Btoken").toString()
        server.enqueue(MockResponse().setBody("{\"id\":\"x\",\"version\":\"1\",\"name\":\"x\",\"resources\":[\"catalog\",\"stream\"],\"types\":[\"movie\"],\"catalogs\":[{\"type\":\"movie\",\"id\":\"m\"}]}"))
        server.enqueue(MockResponse().setBody("{\"metas\":[{\"id\":\"m1\",\"type\":\"movie\",\"name\":\"Movie\"}]}"))
        server.enqueue(MockResponse().setBody("{\"streams\":[{\"url\":\"" + original + "\"}]}"))
        server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", server.url("/media?ticket=example").toString()))
        server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Type", "video/mp4").setBody(mp4Body()))
        val client = com.lumaplay.app.data.AddonClient(server.url("/manifest.json").toString(), "")
        kotlinx.coroutines.runBlocking {
            assertTrue(client.authenticate())
            assertEquals(original, client.vodUrl(client.getVodStreams()[0].streamId))
        }
        assertEquals("/manifest.json", server.takeRequest().path)
        assertEquals("/catalog/movie/m.json", server.takeRequest().path)
        assertEquals("/stream/movie/m1.json", server.takeRequest().path)
        val initialProbe = server.takeRequest()
        assertEquals("/play?access=test%2Btoken", initialProbe.path)
        assertEquals("bytes=0-15", initialProbe.getHeader("Range"))
        assertEquals("/media?ticket=example", server.takeRequest().path)
        server.close()
    }

    @Test fun addonExtensionlessMp4SkipsHtmlAndInvalidBytesInOrder() {
        val server = MockWebServer(); server.start()
        fun mp4Body() = Buffer().writeInt(16).writeUtf8("ftypisom").writeInt(0)
        val html = server.url("/htmlmedia").toString()
        val invalid = server.url("/invalidmedia").toString()
        val valid = server.url("/validmedia").toString()
        server.enqueue(MockResponse().setBody("{\"id\":\"x\",\"version\":\"1\",\"name\":\"x\",\"resources\":[\"catalog\",\"stream\"],\"types\":[\"movie\"],\"catalogs\":[{\"type\":\"movie\",\"id\":\"m\"}]}"))
        server.enqueue(MockResponse().setBody("{\"metas\":[{\"id\":\"m1\",\"type\":\"movie\",\"name\":\"Movie\"}]}"))
        server.enqueue(MockResponse().setBody("{\"streams\":[{\"url\":\"" + html + "\"},{\"url\":\"" + invalid + "\"},{\"url\":\"" + valid + "\"}]}"))
        server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody("<html>not video</html>"))
        server.enqueue(MockResponse().setHeader("Content-Type", "video/mp4").setBody("0123456789abcdef"))
        server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Type", "video/mp4").setBody(mp4Body()))
        val client = com.lumaplay.app.data.AddonClient(server.url("/manifest.json").toString(), "")
        kotlinx.coroutines.runBlocking {
            assertTrue(client.authenticate())
            assertEquals(valid, client.vodUrl(client.getVodStreams()[0].streamId))
        }
        assertEquals("/manifest.json", server.takeRequest().path)
        assertEquals("/catalog/movie/m.json", server.takeRequest().path)
        assertEquals("/stream/movie/m1.json", server.takeRequest().path)
        assertEquals("/htmlmedia", server.takeRequest().path)
        assertEquals("/invalidmedia", server.takeRequest().path)
        assertEquals("/validmedia", server.takeRequest().path)
        server.close()
    }

    @Test fun addonExtensionlessMp4UpgradesOnlyProviderHttpRedirectToVerifiedHttps() {
        val server = MockWebServer(); server.start()
        val tls = MockWebServer()
        val heldCertificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverCertificates = HandshakeCertificates.Builder().heldCertificate(heldCertificate).build()
        tls.useHttps(serverCertificates.sslSocketFactory(), false)
        tls.start()
        val clientCertificates = HandshakeCertificates.Builder().addTrustedCertificate(heldCertificate.certificate).build()
        val probeHttp = OkHttpClient.Builder()
            .sslSocketFactory(clientCertificates.sslSocketFactory(), clientCertificates.trustManager)
            .followSslRedirects(false)
            .build()
        fun mp4Body() = Buffer().writeInt(16).writeUtf8("ftypisom").writeInt(0)
        fun insecureLocation(path: String) = tls.url(path).toString().replaceFirst("https://", "http://")
        val badPlay = tls.url("/playbad").toString()
        val goodPlay = tls.url("/playgood").toString()
        val goodMedia = tls.url("/media?grant=test%2Bvalue").toString()
        server.enqueue(MockResponse().setBody("{\"id\":\"x\",\"version\":\"1\",\"name\":\"x\",\"resources\":[\"catalog\",\"stream\"],\"types\":[\"movie\"],\"catalogs\":[{\"type\":\"movie\",\"id\":\"m\"}]}"))
        server.enqueue(MockResponse().setBody("{\"metas\":[{\"id\":\"m1\",\"type\":\"movie\",\"name\":\"Movie\"}]}"))
        server.enqueue(MockResponse().setBody("{\"streams\":[{\"url\":\"" + badPlay + "\"},{\"url\":\"" + goodPlay + "\"}]}"))
        tls.enqueue(MockResponse().setResponseCode(302).addHeader("Location", insecureLocation("/forbidden?grant=test%2Bvalue")))
        tls.enqueue(MockResponse().setResponseCode(403).setBody("denied"))
        tls.enqueue(MockResponse().setResponseCode(302).addHeader("Location", insecureLocation("/media?grant=test%2Bvalue")))
        tls.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Type", "video/mp4").setBody(mp4Body()))

        val client = com.lumaplay.app.data.AddonClient(server.url("/manifest.json").toString(), "", probeHttp)
        kotlinx.coroutines.runBlocking {
            assertTrue(client.authenticate())
            assertEquals(goodMedia, client.vodUrl(client.getVodStreams()[0].streamId))
        }

        assertEquals("/playbad", tls.takeRequest().path)
        val forbidden = tls.takeRequest()
        assertEquals("/forbidden?grant=test%2Bvalue", forbidden.path)
        assertEquals("bytes=0-15", forbidden.getHeader("Range"))
        assertEquals("/playgood", tls.takeRequest().path)
        val media = tls.takeRequest()
        assertEquals("/media?grant=test%2Bvalue", media.path)
        assertEquals("bytes=0-15", media.getHeader("Range"))
        assertEquals(4, tls.requestCount)
        server.close()
        tls.close()
    }

    @Test fun addonSeriesEpisodeResolvesLazily() {
        val server = MockWebServer(); server.start()
        server.enqueue(MockResponse().setBody("{\"id\":\"x\",\"version\":\"1\",\"name\":\"x\",\"resources\":[\"catalog\",\"meta\",\"stream\"],\"types\":[\"series\"],\"catalogs\":[{\"type\":\"series\",\"id\":\"shows\"}]}"))
        server.enqueue(MockResponse().setBody("{\"metas\":[{\"id\":\"tt100\",\"type\":\"series\",\"name\":\"Show\"}]}"))
        server.enqueue(MockResponse().setBody("{\"meta\":{\"id\":\"tt100\",\"type\":\"series\",\"videos\":[{\"id\":\"tt100:2:1\",\"season\":2,\"number\":1,\"title\":\"Season Two\"},{\"id\":\"tt100:0:1\",\"season\":0,\"episode\":1,\"name\":\"Special One\"},{\"id\":\"tt100:1:2\",\"season\":1,\"episode\":2,\"title\":\"Second\"},{\"id\":\"tt100:1:1\",\"season\":1,\"episode\":1,\"name\":\"Pilot\"}]}}"))
        server.enqueue(MockResponse().setBody("{\"streams\":[{\"url\":\"" + server.url("/ep.mp4").toString() + "\"}]}"))
        server.enqueue(MockResponse().setHeader("Content-Type", "video/mp4").setBody("0123456789abcdef"))
        val client = com.lumaplay.app.data.AddonClient(server.url("/manifest.json").toString(), "")
        kotlinx.coroutines.runBlocking {
            assertTrue(client.authenticate())
            assertEquals(2, server.requestCount)
            val series = client.getSeriesList()[0]
            val detail = client.getSeriesDetail(series)
            assertEquals(3, server.requestCount)
            assertEquals(listOf("1", "2", "0"), detail.seasons)
            val special = detail.episodesBySeason.getValue("0")[0]
            assertEquals(0, special.absNum)
            val pilot = detail.episodesBySeason.getValue("1").first { it.episodeNum == 1 }
            assertEquals(1, pilot.absNum)
            assertEquals("Pilot", pilot.title)
            val second = detail.episodesBySeason.getValue("1").first { it.episodeNum == 2 }
            assertEquals(2, second.absNum)
            assertEquals("Second", second.title)
            val seasonTwo = detail.episodesBySeason.getValue("2")[0]
            assertEquals(3, seasonTwo.absNum)
            assertEquals("tt100:2:1", seasonTwo.id.split(':', limit = 3)[2])
            val ep = pilot
            assertEquals("tt100:1:1", ep.id.split(':', limit = 3)[2])
            assertEquals(server.url("/ep.mp4").toString(), client.episodeUrl(ep.id, ep.ext))
            assertEquals(5, server.requestCount)
        }
        server.close()
    }

    @Test fun addonPlaybackOptionsValidateAndPreserveAdvertisedQuality() {
        val server = MockWebServer()
        fun mp4Body() = Buffer().writeInt(16).writeUtf8("ftypisom").writeInt(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/manifest.json" -> MockResponse().setBody("{\"id\":\"x\",\"version\":\"1\",\"name\":\"x\",\"resources\":[\"catalog\",\"stream\"],\"types\":[\"movie\"],\"catalogs\":[{\"type\":\"movie\",\"id\":\"m\"}]}")
                "/catalog/movie/m.json" -> MockResponse().setBody("{\"metas\":[{\"id\":\"m1\",\"type\":\"movie\",\"name\":\"Movie\"}]}")
                "/stream/movie/m1.json" -> {
                    val high = server.url("/high.mp4")
                    val low = server.url("/low.mp4")
                    val bad = server.url("/bad.mp4")
                    val malformed = server.url("/malformed.mp4")
                    MockResponse().setBody("{\"streams\":[{\"url\":{\"broken\":true},\"resolution\":{\"height\":1080}},{\"url\":\"$high\",\"resolution\":\"1080p\",\"name\":\"Release Dublado\",\"audioLanguages\":[\"pt\"]},{\"url\":\"$low\",\"title\":\"Versão 720p Legendado\"},{\"url\":\"$bad\",\"resolution\":\"360p\"},{\"url\":\"$malformed\",\"resolution\":{\"height\":1080},\"name\":{\"bad\":true},\"audioLanguages\":[{\"bad\":true},\"pt-BR\",\"not a valid language code\"]}]}")
                }
                "/high.mp4", "/low.mp4", "/malformed.mp4" -> MockResponse().setResponseCode(206).setHeader("Content-Type", "video/mp4").setBody(mp4Body())
                "/bad.mp4" -> MockResponse().setHeader("Content-Type", "text/html").setBody("<html>bad</html>")
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        val client = com.lumaplay.app.data.AddonClient(server.url("/manifest.json").toString(), "")
        kotlinx.coroutines.runBlocking {
            assertTrue(client.authenticate())
            val options = client.vodOptions(client.getVodStreams()[0].streamId)
            assertEquals(3, options.size)
            assertEquals(listOf("1080p", "720p", ""), options.map { it.quality })
            assertEquals(listOf("Add-on", "Add-on", "Add-on"), options.map { it.source })
            assertTrue(options[0].detail.contains("Dublado", true))
            assertTrue(options[1].detail.contains("Legendado", true))
            assertEquals("pt-BR", options[2].detail)
            assertFalse(options[2].quality.contains("height", true))
            assertTrue(options.none { it.url.endsWith("/bad.mp4") })
        }
        server.close()
    }

    @Test fun addonAllEmbedOrUnsafeStreamsReturnNull() {
        val server = MockWebServer(); server.start()
        server.enqueue(MockResponse().setBody("{\"id\":\"x\",\"version\":\"1\",\"name\":\"x\",\"resources\":[\"catalog\",\"stream\"],\"types\":[\"movie\"],\"catalogs\":[{\"type\":\"movie\",\"id\":\"m\"}]}"))
        server.enqueue(MockResponse().setBody("{\"metas\":[{\"id\":\"m1\",\"type\":\"movie\",\"name\":\"Movie\"}]}"))
        server.enqueue(MockResponse().setBody("{\"streams\":[{\"externalUrl\":\"https://embed.invalid/x\"},{\"ytId\":\"abc\"},{\"infoHash\":\"0123456789abcdef0123456789abcdef01234567\"}]}"))
        val client = com.lumaplay.app.data.AddonClient(server.url("/manifest.json").toString(), "")
        kotlinx.coroutines.runBlocking {
            assertTrue(client.authenticate())
            assertNull(client.vodUrl(client.getVodStreams()[0].streamId))
        }
        server.close()
    }


    @Test fun addonMarkedAdOnlyLiveStreamsReturnNull() {
        val server = MockWebServer(); server.start()
        server.enqueue(MockResponse().setBody("{\"id\":\"x\",\"version\":\"1\",\"name\":\"x\",\"resources\":[\"catalog\",\"stream\"],\"types\":[\"tv\"],\"catalogs\":[{\"type\":\"tv\",\"id\":\"t\"}]}"))
        server.enqueue(MockResponse().setBody("{\"metas\":[{\"id\":\"c\",\"type\":\"tv\",\"name\":\"Canal\"}]}"))
        server.enqueue(MockResponse().setBody("{\"streams\":[{\"url\":\"" + server.url("/ad.m3u8").toString() + "\"}]}"))
        server.enqueue(MockResponse().setBody("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-DATERANGE:ID=\"a\",SCTE35-OUT=YES\n#EXTINF:4,\na.ts\n"))
        val client = com.lumaplay.app.data.AddonClient("", server.url("/manifest.json").toString())
        kotlinx.coroutines.runBlocking {
            assertTrue(client.authenticate())
            assertNull(client.liveUrl(client.getLiveStreams()[0].streamId))
        }
        server.close()
    }


    @Test fun addonPreferredEpisodeRanksAndStopsAtFirstPlayableCandidate() {
        val server = MockWebServer()
        fun mp4Body() = Buffer().writeInt(16).writeUtf8("ftypisom").writeInt(0)
        val highHits = java.util.concurrent.atomic.AtomicInteger(0)
        val lowHits = java.util.concurrent.atomic.AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                when (request.path) {
                    "/high.mp4" -> highHits.incrementAndGet()
                    "/low.mp4" -> lowHits.incrementAndGet()
                }
                return when (request.path) {
                    "/manifest.json" -> MockResponse().setBody("{\"id\":\"x\",\"version\":\"1\",\"name\":\"x\",\"resources\":[\"catalog\",\"stream\",\"meta\"],\"types\":[\"series\"],\"catalogs\":[{\"type\":\"series\",\"id\":\"s\"}]}")
                    "/catalog/series/s.json" -> MockResponse().setBody("{\"metas\":[{\"id\":\"ser1\",\"type\":\"series\",\"name\":\"Series\"}]}")
                    "/meta/series/ser1.json" -> MockResponse().setBody("{\"meta\":{\"id\":\"ser1\",\"type\":\"series\",\"name\":\"Series\",\"videos\":[{\"id\":\"ser1:1:1\",\"season\":1,\"episode\":1,\"title\":\"Pilot\"}]}}")
                    "/stream/series/ser1:1:1.json" -> {
                        val high = server.url("/high.mp4")
                        val low = server.url("/low.mp4")
                        MockResponse().setBody("{\"streams\":[{\"url\":\"$high\",\"resolution\":\"1080p\"},{\"url\":\"$low\",\"resolution\":\"720p\"}]}")
                    }
                    "/high.mp4", "/low.mp4" -> MockResponse().setResponseCode(206).setHeader("Content-Type", "video/mp4").setBody(mp4Body())
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        val client = com.lumaplay.app.data.AddonClient(server.url("/manifest.json").toString(), "")
        kotlinx.coroutines.runBlocking {
            assertTrue(client.authenticate())
            val series = client.getSeriesList().single()
            val ep = client.getSeriesDetail(series).allEpisodes.single()
            val picked = client.preferredEpisodeOption(
                ep.id,
                ep.ext,
                com.lumaplay.app.data.EpisodeVersionPreference("Add-on", "720p")
            )
            assertEquals(server.url("/low.mp4").toString(), picked?.url)
            assertEquals("720p", picked?.quality)
            assertEquals(0, highHits.get())
            assertTrue(lowHits.get() > 0)
        }
        server.close()
    }


    @Test fun fetchTextHonorsExactLimitAndRejectsOneExtraByte() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("12345"))
        server.enqueue(MockResponse().setBody("123456"))
        server.start()
        runBlocking {
            val exact = fetchText(server.url("/exact"), 5)
            assertEquals("12345", exact.first)
            val failure = runCatching { fetchText(server.url("/oversized"), 5) }.exceptionOrNull()
            assertTrue(failure is java.io.IOException)
            assertEquals("Resposta muito grande", failure?.message)
        }
        server.close()
    }

    @Test fun readCancellableCancelsUnderlyingSlowCall() {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeadersDelay(300, TimeUnit.MILLISECONDS)
                .setBodyDelay(3, TimeUnit.SECONDS)
                .setBody("slow")
        )
        server.start()
        val canceledLatch = CountDownLatch(1)
        val client = OkHttpClient.Builder()
            .eventListener(object : okhttp3.EventListener() {
                override fun canceled(call: okhttp3.Call) {
                    canceledLatch.countDown()
                }
            })
            .build()
        runBlocking {
            val caller = launch {
                client.newCall(okhttp3.Request.Builder().url(server.url("/slow")).build())
                    .readCancellable { it.body!!.string() }
            }
            withContext(Dispatchers.IO) {
                assertNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            }
            caller.cancelAndJoin()
            assertTrue(canceledLatch.await(2, TimeUnit.SECONDS))
        }
        server.close()
    }

    @Test fun xtreamSeriesDetailSkipsMalformedAndBlankEpisodes() {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setBody("{\"info\":{\"plot\":\"Plot\"},\"episodes\":{\"1\":[\"bad\",{\"title\":\"Missing id\"},{\"id\":\"42\",\"episode_num\":1,\"title\":\"Pilot\",\"container_extension\":\"mp4\",\"info\":{}}]}}")
        )
        server.start()
        val client = com.lumaplay.app.data.XtreamClient(
            XtreamAccount(server.url("/").toString().trimEnd('/'), "fixture-user", "fixture-pass")
        )
        runBlocking {
            val detail = client.getSeriesDetail(com.lumaplay.app.data.SeriesItem(7, "Series"))
            assertEquals(1, detail.allEpisodes.size)
            assertEquals("42", detail.allEpisodes.single().id)
            assertEquals("Pilot", detail.allEpisodes.single().title)
            assertEquals(1, detail.allEpisodes.single().absNum)
        }
        server.close()
    }

    @Test fun sourceConfigRoundTripMigrationAndBucket() {
        val json = Json { ignoreUnknownKeys = true }
        val legacy = json.encodeToString(XtreamAccount.serializer(), XtreamAccount("https://s", "u", "p"))
        assertFalse("kind" in json.parseToJsonElement(legacy).toString())
        assertEquals(XtreamAccount("https://s", "u", "p"), com.lumaplay.app.data.decodeSourceConfig(legacy, json).xtream)
        val encodedDefault = json.encodeToString(SourceConfig.serializer(), SourceConfig())
        assertTrue(encodedDefault.contains("\"kind\""))
        assertEquals(SourceConfig(), json.decodeFromString(SourceConfig.serializer(), encodedDefault))
        val a = SourceConfig(kind = SourceKind.M3U, m3u = "content://x")
        assertNotEquals("", a.bucketSuffix)
        assertNotEquals(a.bucketSuffix, SourceConfig(kind = SourceKind.M3U, m3u = "content://y").bucketSuffix)
        assertEquals("", SourceConfig().bucketSuffix)
        assertNotNull(SourceConfig(kind = SourceKind.ADDON, liveManifest = "https://x/manifest.json").takeIf { it.isValid })
        assertNull(SourceConfig(kind = SourceKind.ADDON).takeIf { it.isValid })
        val hybrid = SourceConfig(
            kind = SourceKind.HYBRID,
            xtream = XtreamAccount("https://server.example", "user", "secret"),
            manifest = "https://addon.example/manifest.json"
        )
        assertTrue(hybrid.isValid)
        assertNotEquals("", hybrid.bucketSuffix)
        val hybridRoundTrip = json.decodeFromString(SourceConfig.serializer(), json.encodeToString(SourceConfig.serializer(), hybrid))
        assertEquals(hybrid, hybridRoundTrip)
        assertEquals(hybrid.bucketSuffix, hybrid.copy(xtream = hybrid.xtream.copy(password = "other")).bucketSuffix)
        assertNotEquals(hybrid.bucketSuffix, hybrid.copy(xtream = hybrid.xtream.copy(username = "other")).bucketSuffix)
        assertNotEquals(hybrid.bucketSuffix, hybrid.copy(xtream = hybrid.xtream.copy(server = "https://other.example")).bucketSuffix)
        assertEquals(setOf(SourceKind.XTREAM, SourceKind.ADDON), hybrid.selectedKinds)
        val triple = hybrid.copy(m3u = "https://list.example/list.m3u")
        assertEquals(setOf(SourceKind.XTREAM, SourceKind.M3U, SourceKind.ADDON), triple.selectedKinds)
        assertTrue(triple.isValid)
        assertEquals(triple, json.decodeFromString(SourceConfig.serializer(), json.encodeToString(SourceConfig.serializer(), triple)))
        assertEquals(setOf(SourceKind.M3U), SourceConfig(kind = SourceKind.M3U, m3u = "content://x").selectedKinds)

    }
}
