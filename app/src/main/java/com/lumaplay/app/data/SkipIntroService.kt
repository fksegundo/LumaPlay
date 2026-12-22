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
        val rating: String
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

        // 1. IntroDB (TV shows + many animes)
        if (!ids.imdbId.isNullOrBlank()) {
            val introSegs = fetchIntroDb(ids.imdbId, season, episodeNum)
            if (introSegs.isNotEmpty()) return@withContext introSegs
        }

        // 2. AniSkip (Animes using absolute episode number first)
        if (ids.malId != null) {
            val aniSegs = fetchAniSkip(ids.malId, if (absNum > 0) absNum else episodeNum)
            if (aniSegs.isNotEmpty()) return@withContext aniSegs
            if (absNum > 0 && absNum != episodeNum) {
                return@withContext fetchAniSkip(ids.malId, episodeNum)
            }
        }
        emptyList()
    }

    suspend fun getSeriesSeasonMetadata(
        seriesName: String,
        season: String,
        existingImdb: String,
        tmdbKey: String,
        omdbKey: String
    ): SeasonMetadata? = withContext(Dispatchers.IO) {
        val tKey = tmdbKey.trim()
        val oKey = omdbKey.trim()
        val clean = cleanTitle(seriesName)
        val cacheKey = "${clean.lowercase()}|s$season|${if (tKey.isNotEmpty()) "t" else ""}${if (oKey.isNotEmpty()) "o" else ""}"
        seasonMetaCache[cacheKey]?.let { return@withContext it }

        val ids = resolveExternalIds(seriesName, existingImdb)

        val result = coroutineScope {
            val dPrimary = async {
                if (tKey.isNotEmpty()) fetchTmdbSeason(clean, season, tKey)
                else {
                    val eps = fetchTvMazeSeason(ids.tvmazeId, season)
                    Triple(ids.tvmazePlot, ids.tvmazeRating, eps)
                }
            }
            val dOmdb = async {
                if (oKey.isNotEmpty() && !ids.imdbId.isNullOrBlank()) fetchOmdbSeason(ids.imdbId, season, oKey)
                else emptyMap()
            }

            val (sPlot, sRating, primaryEps) = dPrimary.await()
            val omdbEps = dOmdb.await()

            val merged = primaryEps.toMutableMap()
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
                seriesPlot = sPlot.ifBlank { ids.tvmazePlot },
                seriesRating = sRating.ifBlank { ids.tvmazeRating },
                episodes = merged
            )
        }

        seasonMetaCache[cacheKey] = result
        result
    }

    private fun fetchTmdbSeason(cleanName: String, season: String, apiKey: String): Triple<String, String, Map<Int, EpisodeMetadata>> {
        val key = cleanName.lowercase()
        val show = tmdbCache[key] ?: run {
            val enc = URLEncoder.encode(cleanName, "UTF-8")
            val raw = getJson("https://api.themoviedb.org/3/search/tv?api_key=${URLEncoder.encode(apiKey, "UTF-8")}&language=pt-BR&query=$enc")
                ?: return Triple("", "", emptyMap())
            runCatching {
                val first = json.parseToJsonElement(raw).jsonObject["results"]?.jsonArray?.firstOrNull()?.jsonObject
                    ?: return Triple("", "", emptyMap())
                val id = first["id"]?.jsonPrimitive?.intOrNull ?: return Triple("", "", emptyMap())
                val ov = first["overview"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val avg = first["vote_average"]?.jsonPrimitive?.doubleOrNull
                val rat = if (avg != null && avg > 0.0) String.format("%.1f", avg) else ""
                TmdbShowInfo(id, ov, rat).also { tmdbCache[key] = it }
            }.getOrNull() ?: return Triple("", "", emptyMap())
        }

        val rawSeason = getJson("https://api.themoviedb.org/3/tv/${show.id}/season/$season?api_key=${URLEncoder.encode(apiKey, "UTF-8")}&language=pt-BR")
            ?: return Triple(show.overview, show.rating, emptyMap())

        val eps = runCatching {
            val arr = json.parseToJsonElement(rawSeason).jsonObject["episodes"]?.jsonArray ?: return@runCatching emptyMap()
            arr.mapNotNull { el ->
                val o = el.jsonObject
                val num = o["episode_number"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
                val name = o["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val ov = o["overview"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val avg = o["vote_average"]?.jsonPrimitive?.doubleOrNull
                val rat = if (avg != null && avg > 0.0) String.format("%.1f", avg) else ""
                num to EpisodeMetadata(title = name, plot = ov, rating = rat, ratingSource = "TMDB")
            }.toMap()
        }.getOrDefault(emptyMap())

        return Triple(show.overview, show.rating, eps)
    }

    private fun fetchTvMazeSeason(tvmazeId: Int?, season: String): Map<Int, EpisodeMetadata> {
        if (tvmazeId == null) return emptyMap()
        val raw = getJson("https://api.tvmaze.com/shows/$tvmazeId/episodes") ?: return emptyMap()
        return runCatching {
            val arr = json.parseToJsonElement(raw).jsonArray
            arr.mapNotNull { el ->
                val o = el.jsonObject
                val s = o["season"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                if (s != season) return@mapNotNull null
                val num = o["number"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
                val name = o["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val plot = stripHtml(o["summary"]?.jsonPrimitive?.contentOrNull.orEmpty())
                val rat = o["rating"]?.jsonObject?.get("average")?.jsonPrimitive?.contentOrNull.orEmpty()
                num to EpisodeMetadata(title = name, plot = plot, rating = rat, ratingSource = "TVMaze")
            }.toMap()
        }.getOrDefault(emptyMap())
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
