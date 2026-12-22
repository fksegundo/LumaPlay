package com.lumaplay.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

object SkipIntroService {

    private data class ExternalIds(
        val malId: Int?,
        val imdbId: String?,
        val tvmazeId: Int?,
        val tvmazePlot: String,
        val tvmazeRating: String
    )

    private data class TmdbShowInfo(
        val id: Int,
        val overview: String,
        val rating: String,
        val seasonCounts: List<Pair<Int, Int>> // (seasonNumber, episodeCount)
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    private val idCache = mutableMapOf<String, ExternalIds>()
    private val tmdbCache = mutableMapOf<String, TmdbShowInfo>()
    private val seasonMetaCache = mutableMapOf<String, SeasonMetadata>()

    private fun cleanTitle(name: String): String = name
        .replace(Regex("\\s*\\(\\d{4}\\)\\s*"), " ")
        .replace(Regex("\\s*\\[[^\\]]*\\]\\s*"), " ")
        .replace(Regex("\\b(LEG|DUB|DUBLADO|LEGENDADO|4K|FHD|HD|UHD)\\b", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun stripHtml(html: String): String =
        html.replace(Regex("<[^>]*>"), "").replace(Regex("\\s+"), " ").trim()

    private fun getJson(url: String): String? = runCatching {
        val req = Request.Builder().url(url).header("User-Agent", "LumaPlay/1.2").build()
        http.newCall(req).execute().use { if (it.isSuccessful) it.body?.string() else null }
    }.getOrNull()

    private fun resolveExternalIds(seriesName: String, existingImdb: String): ExternalIds {
        val clean = cleanTitle(seriesName)
        val key = clean.lowercase()
        idCache[key]?.let { return it }

        val enc = URLEncoder.encode(clean, "UTF-8")
        var imdbId: String? = existingImdb.ifBlank { null }
        var tvmazeId: Int? = null
        var tvmazePlot = ""
        var tvmazeRating = ""

        getJson("https://api.tvmaze.com/singlesearch/shows?q=$enc")?.let { raw ->
            runCatching {
                val obj = json.parseToJsonElement(raw).jsonObject
                tvmazeId = obj["id"]?.jsonPrimitive?.intOrNull
                if (imdbId.isNullOrBlank()) {
                    imdbId = obj["externals"]?.jsonObject?.get("imdb")?.jsonPrimitive?.contentOrNull
                }
                tvmazePlot = stripHtml(obj["summary"]?.jsonPrimitive?.contentOrNull.orEmpty())
                tvmazeRating = obj["rating"]?.jsonObject?.get("average")?.jsonPrimitive?.contentOrNull.orEmpty()
            }
        }

        // Fast ARM imdb -> MyAnimeList ID lookup (avoids Jikan timeouts)
        val malId = if (!imdbId.isNullOrBlank()) {
            getJson("https://arm.haglund.dev/api/v2/imdb?id=${URLEncoder.encode(imdbId, "UTF-8")}")?.let { raw ->
                runCatching {
                    val arr = json.parseToJsonElement(raw).jsonArray
                    val tv = arr.firstOrNull { el ->
                        val o = el.jsonObject
                        o["media"]?.jsonPrimitive?.contentOrNull == "TV" && o["myanimelist"]?.jsonPrimitive?.intOrNull != null
                    } ?: arr.firstOrNull { it.jsonObject["myanimelist"]?.jsonPrimitive?.intOrNull != null }
                    tv?.jsonObject?.get("myanimelist")?.jsonPrimitive?.intOrNull
                }.getOrNull()
            }
        } else null

        return ExternalIds(malId, imdbId, tvmazeId, tvmazePlot, tvmazeRating).also { idCache[key] = it }
    }

    suspend fun getSegments(
        seriesName: String,
        season: String,
        episodeNum: Int,
        absNum: Int,
        existingImdb: String = ""
    ): List<SkipSegment> = withContext(Dispatchers.IO) {
        val ids = resolveExternalIds(seriesName, existingImdb)

        // 1. For animes (malId present), prioritize AniSkip using absolute episode number (immune to IPTV season splits)
        if (ids.malId != null) {
            val aniSegs = fetchAniSkip(ids.malId, if (absNum > 0) absNum else episodeNum)
            if (aniSegs.isNotEmpty()) return@withContext aniSegs
            if (absNum > 0 && absNum != episodeNum) {
                val fallbackAni = fetchAniSkip(ids.malId, episodeNum)
                if (fallbackAni.isNotEmpty()) return@withContext fallbackAni
            }
        }

        // 2. IntroDB (primary for Western TV shows, fallback for animes)
        if (!ids.imdbId.isNullOrBlank()) {
            val introSegs = fetchIntroDb(ids.imdbId, season, episodeNum)
            if (introSegs.isNotEmpty()) return@withContext introSegs
        }
        emptyList()
    }

    suspend fun getSeriesSeasonMetadata(
        seriesName: String,
        season: String,
        existingImdb: String,
        tmdbKey: String,
        omdbKey: String,
        absRange: IntRange? = null
    ): SeasonMetadata? = withContext(Dispatchers.IO) {
        val tKey = tmdbKey.trim()
        val oKey = omdbKey.trim()
        val clean = cleanTitle(seriesName)
        val rangeTag = absRange?.let { "${it.first}-${it.last}" } ?: ""
        val cacheKey = "${clean.lowercase()}|s$season|r$rangeTag|${if (tKey.isNotEmpty()) "t" else ""}${if (oKey.isNotEmpty()) "o" else ""}"
        seasonMetaCache[cacheKey]?.let { return@withContext it }

        val ids = resolveExternalIds(seriesName, existingImdb)

        val result = coroutineScope {
            val dPrimary = async {
                if (tKey.isNotEmpty()) fetchTmdbSeason(clean, season, tKey, absRange)
                else {
                    val (byEp, byAbs) = fetchTvMazeSeason(ids.tvmazeId, season)
                    SeasonMetadata(
                        imdbId = ids.imdbId.orEmpty(),
                        seriesPlot = ids.tvmazePlot,
                        seriesRating = ids.tvmazeRating,
                        episodes = byEp,
                        episodesByAbs = byAbs
                    )
                }
            }
            val dOmdb = async {
                if (oKey.isNotEmpty() && !ids.imdbId.isNullOrBlank()) fetchOmdbSeason(ids.imdbId, season, oKey)
                else emptyMap()
            }

            val primary = dPrimary.await()
            val omdbEps = dOmdb.await()

            val merged = primary.episodes.toMutableMap()
            omdbEps.forEach { (epNum, pair) ->
                val cur = merged[epNum] ?: EpisodeMetadata(title = pair.first)
                merged[epNum] = cur.copy(
                    title = cur.title.ifBlank { pair.first },
                    rating = pair.second,
                    ratingSource = "IMDb"
                )
            }

            SeasonMetadata(
                imdbId = ids.imdbId.orEmpty(),
                seriesPlot = primary.seriesPlot.ifBlank { ids.tvmazePlot },
                seriesRating = primary.seriesRating.ifBlank { ids.tvmazeRating },
                episodes = merged,
                episodesByAbs = primary.episodesByAbs
            )
        }

        seasonMetaCache[cacheKey] = result
        result
    }

    private fun fetchTmdbSeason(cleanName: String, season: String, apiKey: String, absRange: IntRange?): SeasonMetadata {
        val key = cleanName.lowercase()
        val encKey = URLEncoder.encode(apiKey, "UTF-8")
        val show = tmdbCache[key] ?: run {
            val enc = URLEncoder.encode(cleanName, "UTF-8")
            val raw = getJson("https://api.themoviedb.org/3/search/tv?api_key=$encKey&language=pt-BR&query=$enc")
                ?: return SeasonMetadata()
            val firstId = runCatching {
                json.parseToJsonElement(raw).jsonObject["results"]?.jsonArray?.firstOrNull()
                    ?.jsonObject?.get("id")?.jsonPrimitive?.intOrNull
            }.getOrNull() ?: return SeasonMetadata()

            // Fetch show details to get exact season numbers and episode counts for absNum mapping
            val detailRaw = getJson("https://api.themoviedb.org/3/tv/$firstId?api_key=$encKey&language=pt-BR")
            runCatching {
                val obj = json.parseToJsonElement(detailRaw ?: raw).jsonObject
                val ov = obj["overview"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val avg = obj["vote_average"]?.jsonPrimitive?.doubleOrNull
                val rat = if (avg != null && avg > 0.0) String.format("%.1f", avg) else ""
                val counts = obj["seasons"]?.jsonArray?.mapNotNull { el ->
                    val o = el.jsonObject
                    val sn = o["season_number"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
                    val cnt = o["episode_count"]?.jsonPrimitive?.intOrNull ?: 0
                    if (sn > 0 && cnt > 0) sn to cnt else null
                }?.sortedBy { it.first } ?: emptyList()
                TmdbShowInfo(firstId, ov, rat, counts).also { tmdbCache[key] = it }
            }.getOrNull() ?: return SeasonMetadata()
        }

        // Determine which TMDB seasons cover the requested season AND the absRange
        val seasonsToFetch = linkedSetOf<Int>()
        season.toIntOrNull()?.let { if (it > 0) seasonsToFetch.add(it) }
        val seasonOffsets = mutableMapOf<Int, Int>() // seasonNum -> starting 0-based abs offset
        var runningOffset = 0
        for ((sn, cnt) in show.seasonCounts) {
            seasonOffsets[sn] = runningOffset
            val sStart = runningOffset + 1
            val sEnd = runningOffset + cnt
            if (absRange != null && sStart <= absRange.last && sEnd >= absRange.first) {
                seasonsToFetch.add(sn)
            }
            runningOffset += cnt
        }
        // Cap to avoid excessive calls on huge shows, prioritizing requested + matching range
        val targetSeasons = seasonsToFetch.take(5)

        val byEp = mutableMapOf<Int, EpisodeMetadata>()
        val byAbs = mutableMapOf<Int, EpisodeMetadata>()
        val reqSeasonInt = season.toIntOrNull()

        for (sn in targetSeasons) {
            val rawSeason = getJson("https://api.themoviedb.org/3/tv/${show.id}/season/$sn?api_key=$encKey&language=pt-BR")
                ?: continue
            val offset = seasonOffsets[sn] ?: 0
            runCatching {
                val arr = json.parseToJsonElement(rawSeason).jsonObject["episodes"]?.jsonArray ?: return@runCatching
                arr.forEachIndexed { idx, el ->
                    val o = el.jsonObject
                    val num = o["episode_number"]?.jsonPrimitive?.intOrNull ?: (idx + 1)
                    val name = o["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val ov = o["overview"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val avg = o["vote_average"]?.jsonPrimitive?.doubleOrNull
                    val rat = if (avg != null && avg > 0.0) String.format("%.1f", avg) else ""
                    val meta = EpisodeMetadata(title = name, plot = ov, rating = rat, ratingSource = "TMDB")
                    if (sn == reqSeasonInt) byEp[num] = meta
                    byAbs[offset + idx + 1] = meta
                }
            }
        }

        return SeasonMetadata(
            seriesPlot = show.overview,
            seriesRating = show.rating,
            episodes = byEp,
            episodesByAbs = byAbs
        )
    }

    private fun fetchTvMazeSeason(tvmazeId: Int?, season: String): Pair<Map<Int, EpisodeMetadata>, Map<Int, EpisodeMetadata>> {
        if (tvmazeId == null) return emptyMap<Int, EpisodeMetadata>() to emptyMap()
        val raw = getJson("https://api.tvmaze.com/shows/$tvmazeId/episodes") ?: return emptyMap<Int, EpisodeMetadata>() to emptyMap()
        return runCatching {
            val arr = json.parseToJsonElement(raw).jsonArray
            val byEp = mutableMapOf<Int, EpisodeMetadata>()
            val byAbs = mutableMapOf<Int, EpisodeMetadata>()
            var absCounter = 0
            arr.forEach { el ->
                val o = el.jsonObject
                val s = o["season"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                val num = o["number"]?.jsonPrimitive?.intOrNull ?: return@forEach
                absCounter++
                val name = o["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val plot = stripHtml(o["summary"]?.jsonPrimitive?.contentOrNull.orEmpty())
                val rat = o["rating"]?.jsonObject?.get("average")?.jsonPrimitive?.contentOrNull.orEmpty()
                val meta = EpisodeMetadata(title = name, plot = plot, rating = rat, ratingSource = "TVMaze")
                byAbs[absCounter] = meta
                if (s == season) byEp[num] = meta
            }
            byEp to byAbs
        }.getOrDefault(emptyMap<Int, EpisodeMetadata>() to emptyMap())
    }

    private fun fetchOmdbSeason(imdbId: String, season: String, apiKey: String): Map<Int, Pair<String, String>> {
        val raw = getJson("https://www.omdbapi.com/?i=${URLEncoder.encode(imdbId, "UTF-8")}&Season=$season&apikey=${URLEncoder.encode(apiKey, "UTF-8")}")
            ?: return emptyMap()
        return runCatching {
            val arr = json.parseToJsonElement(raw).jsonObject["Episodes"]?.jsonArray ?: return@runCatching emptyMap()
            arr.mapNotNull { el ->
                val o = el.jsonObject
                val num = o["Episode"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
                val rat = o["imdbRating"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (rat.isBlank() || rat == "N/A") return@mapNotNull null
                val title = o["Title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                num to (title to rat)
            }.toMap()
        }.getOrDefault(emptyMap())
    }

    private fun fetchIntroDb(imdbId: String, season: String, ep: Int): List<SkipSegment> {
        val raw = getJson("https://api.introdb.app/segments?imdb_id=$imdbId&season=$season&episode=$ep") ?: return emptyList()
        return runCatching {
            val obj = json.parseToJsonElement(raw).jsonObject
            val out = mutableListOf<SkipSegment>()
            fun parse(key: String, label: String) {
                val seg = obj[key] as? JsonObject ?: return
                val s = seg["start_sec"]?.jsonPrimitive?.doubleOrNull ?: return
                val e = seg["end_sec"]?.jsonPrimitive?.doubleOrNull ?: return
                if (e > s) out.add(SkipSegment(key, label, (s * 1000).toLong(), (e * 1000).toLong()))
            }
            parse("recap", "Pular Recap")
            parse("intro", "Pular Abertura")
            parse("outro", "Pular Encerramento")
            out
        }.getOrDefault(emptyList())
    }

    private fun fetchAniSkip(malId: Int, ep: Int): List<SkipSegment> {
        val raw = getJson("https://api.aniskip.com/v2/skip-times/$malId/$ep?types[]=op&types[]=ed&types[]=recap&episodeLength=0")
            ?: return emptyList()
        return runCatching {
            val results = json.parseToJsonElement(raw).jsonObject["results"]?.jsonArray ?: return@runCatching emptyList()
            results.mapNotNull { el ->
                val o = el.jsonObject
                val interval = o["interval"]?.jsonObject ?: return@mapNotNull null
                val s = interval["startTime"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                val e = interval["endTime"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                if (e <= s) return@mapNotNull null
                val t = o["skipType"]?.jsonPrimitive?.contentOrNull ?: "op"
                val label = when (t) {
                    "ed", "mixed-ed" -> "Pular Encerramento"
                    "recap" -> "Pular Recap"
                    else -> "Pular Abertura"
                }
                SkipSegment(t, label, (s * 1000).toLong(), (e * 1000).toLong())
            }
        }.getOrDefault(emptyList())
    }
}
