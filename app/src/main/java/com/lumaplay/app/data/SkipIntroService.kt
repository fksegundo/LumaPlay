package com.lumaplay.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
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

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    private val idCache = mutableMapOf<String, Pair<Int?, String?>>() // cleanTitle -> (malId, imdbId)

    private fun cleanTitle(name: String): String = name
        .replace(Regex("\\s*\\(\\d{4}\\)\\s*"), " ")
        .replace(Regex("\\s*\\[[^\\]]*\\]\\s*"), " ")
        .replace(Regex("\\b(LEG|DUB|DUBLADO|LEGENDADO|4K|FHD|HD|UHD)\\b", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun getJson(url: String): String? = runCatching {
        val req = Request.Builder().url(url).header("User-Agent", "LumaPlay/1.0").build()
        http.newCall(req).execute().use { if (it.isSuccessful) it.body?.string() else null }
    }.getOrNull()

    suspend fun getSegments(
        seriesName: String,
        season: String,
        episodeNum: Int,
        absNum: Int,
        existingImdb: String = ""
    ): List<SkipSegment> = withContext(Dispatchers.IO) {
        val clean = cleanTitle(seriesName)
        val key = clean.lowercase()
        val (malId, imdbId) = idCache[key] ?: run {
            val enc = URLEncoder.encode(clean, "UTF-8")
            val mal = getJson("https://api.jikan.moe/v4/anime?q=$enc&limit=1")?.let { raw ->
                runCatching {
                    json.parseToJsonElement(raw).jsonObject["data"]?.jsonArray?.firstOrNull()
                        ?.jsonObject?.get("mal_id")?.jsonPrimitive?.intOrNull
                }.getOrNull()
            }
            val imdb = existingImdb.ifBlank {
                getJson("https://api.tvmaze.com/singlesearch/shows?q=$enc")?.let { raw ->
                    runCatching {
                        json.parseToJsonElement(raw).jsonObject["externals"]?.jsonObject
                            ?.get("imdb")?.jsonPrimitive?.contentOrNull
                    }.getOrNull()
                } ?: ""
            }.ifBlank { null }
            (mal to imdb).also { idCache[key] = it }
        }

        // 1. Try IntroDB (Western TV shows)
        if (!imdbId.isNullOrBlank()) {
            val introSegs = fetchIntroDb(imdbId, season, episodeNum)
            if (introSegs.isNotEmpty()) return@withContext introSegs
        }

        // 2. Try AniSkip (Animes using absolute episode number first)
        if (malId != null) {
            val aniSegs = fetchAniSkip(malId, if (absNum > 0) absNum else episodeNum)
            if (aniSegs.isNotEmpty()) return@withContext aniSegs
            if (absNum > 0 && absNum != episodeNum) {
                return@withContext fetchAniSkip(malId, episodeNum)
            }
        }
        emptyList()
    }

    private fun fetchIntroDb(imdbId: String, season: String, ep: Int): List<SkipSegment> {
        val raw = getJson("https://api.introdb.app/segments?imdb_id=$imdbId&season=$season&episode=$ep") ?: return emptyList()
        return runCatching {
            val obj = json.parseToJsonElement(raw).jsonObject
            val out = mutableListOf<SkipSegment>()
            fun parse(key: String, label: String) {
                val seg = obj[key] as? kotlinx.serialization.json.JsonObject ?: return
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
