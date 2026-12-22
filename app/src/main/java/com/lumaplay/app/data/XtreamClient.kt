package com.lumaplay.app.data

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class XtreamClient(private var account: XtreamAccount, private val cacheDir: File? = null) {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private var liveCatsCache: List<XtreamCategory>? = null
    private var liveStreamsCache: List<LiveChannel>? = null
    private var vodCatsCache: List<XtreamCategory>? = null
    private var vodStreamsCache: List<VodItem>? = null
    private var seriesCatsCache: List<XtreamCategory>? = null
    private var seriesListCache: List<SeriesItem>? = null

    fun updateAccount(newAccount: XtreamAccount) {
        account = newAccount
        clearCache()
    }

    fun clearCache() {
        liveCatsCache = null
        liveStreamsCache = null
        vodCatsCache = null
        vodStreamsCache = null
        seriesCatsCache = null
        seriesListCache = null
        cacheDir?.listFiles { f -> f.name.startsWith("xt_cache_") }?.forEach { it.delete() }
    }

    private suspend fun fetchCached(cacheKey: String, ttlMs: Long = 30 * 60_000L, url: String): String = withContext(Dispatchers.IO) {
        val file = cacheDir?.let { File(it, "xt_cache_${account.username.hashCode()}_$cacheKey.json") }
        if (file != null && file.exists() && (System.currentTimeMillis() - file.lastModified()) < ttlMs) {
            runCatching { return@withContext file.readText() }
        }
        val raw = fetchString(url)
        if (file != null && raw.isNotBlank()) {
            runCatching { file.writeText(raw) }
        }
        raw
    }

    private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8")

    private fun apiUrl(params: Map<String, String> = emptyMap()): String {
        val base = "${account.normalizedServer()}/player_api.php?username=${enc(account.username)}&password=${enc(account.password)}"
        if (params.isEmpty()) return base
        val q = params.entries.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" }
        return "$base&$q"
    }

    private suspend fun fetchString(url: String): String = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "LumaPlay/1.0")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Servidor respondeu HTTP ${resp.code}")
            resp.body?.string() ?: ""
        }
    }

    suspend fun authenticate(): Boolean {
        val raw = fetchString(apiUrl())
        val obj = json.parseToJsonElement(raw).jsonObject
        val userInfo = obj["user_info"]?.jsonObject ?: return false
        return userInfo["auth"]?.jsonPrimitive?.contentOrNull != "0"
    }

    suspend fun getLiveCategories(): List<XtreamCategory> {
        liveCatsCache?.let { return it }
        val raw = fetchCached("live_cats", url = apiUrl(mapOf("action" to "get_live_categories")))
        return withContext(Dispatchers.Default) { json.decodeFromString<List<XtreamCategory>>(raw) }.also { liveCatsCache = it }
    }

    suspend fun getLiveStreams(): List<LiveChannel> {
        liveStreamsCache?.let { return it }
        val raw = fetchCached("live_streams", url = apiUrl(mapOf("action" to "get_live_streams")))
        return withContext(Dispatchers.Default) { json.decodeFromString<List<LiveChannel>>(raw) }.also { liveStreamsCache = it }
    }

    suspend fun getShortEpg(streamId: Int, limit: Int = 5): List<EpgProgram> = runCatching {
        val raw = fetchString(apiUrl(mapOf("action" to "get_short_epg", "stream_id" to streamId.toString(), "limit" to limit.toString())))
        val listings = json.parseToJsonElement(raw).jsonObject["epg_listings"]?.jsonArray ?: return@runCatching emptyList()
        listings.map { el ->
            val o = el.jsonObject
            EpgProgram(
                title = decodeB64(o["title"]?.jsonPrimitive?.contentOrNull ?: ""),
                description = decodeB64(o["description"]?.jsonPrimitive?.contentOrNull ?: ""),
                start = o["start"]?.jsonPrimitive?.contentOrNull ?: "",
                end = o["end"]?.jsonPrimitive?.contentOrNull ?: "",
                startTimestamp = o["start_timestamp"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L,
                stopTimestamp = o["stop_timestamp"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
            )
        }
    }.getOrDefault(emptyList())

    suspend fun getVodCategories(): List<XtreamCategory> {
        vodCatsCache?.let { return it }
        val raw = fetchCached("vod_cats", url = apiUrl(mapOf("action" to "get_vod_categories")))
        return withContext(Dispatchers.Default) { json.decodeFromString<List<XtreamCategory>>(raw) }.also { vodCatsCache = it }
    }

    suspend fun getVodStreams(): List<VodItem> {
        vodStreamsCache?.let { return it }
        val raw = fetchCached("vod_streams", url = apiUrl(mapOf("action" to "get_vod_streams")))
        return withContext(Dispatchers.Default) { json.decodeFromString<List<VodItem>>(raw) }.also { vodStreamsCache = it }
    }

    suspend fun getSeriesCategories(): List<XtreamCategory> {
        seriesCatsCache?.let { return it }
        val raw = fetchCached("ser_cats", url = apiUrl(mapOf("action" to "get_series_categories")))
        return withContext(Dispatchers.Default) { json.decodeFromString<List<XtreamCategory>>(raw) }.also { seriesCatsCache = it }
    }

    suspend fun getSeriesList(): List<SeriesItem> {
        seriesListCache?.let { return it }
        val raw = fetchCached("ser_list", url = apiUrl(mapOf("action" to "get_series")))
        return withContext(Dispatchers.Default) { json.decodeFromString<List<SeriesItem>>(raw) }.also { seriesListCache = it }
    }

    suspend fun getSeriesDetail(series: SeriesItem): SeriesDetail {
        val raw = fetchString(apiUrl(mapOf("action" to "get_series_info", "series_id" to series.seriesId.toString())))
        val root = json.parseToJsonElement(raw).jsonObject
        val info = root["info"]?.jsonObject
        val episodesEl = root["episodes"]

        val bySeason = linkedMapOf<String, List<EpisodeItem>>()
        val all = mutableListOf<EpisodeItem>()
        var absCounter = 0

        if (episodesEl is JsonObject) {
            val sortedSeasons = episodesEl.keys.sortedBy { it.toIntOrNull() ?: 9999 }
            for (sKey in sortedSeasons) {
                val arr = episodesEl[sKey] as? JsonArray ?: continue
                val list = arr.mapIndexed { idx, el ->
                    val o = el.jsonObject
                    absCounter++
                    val epInfo = o["info"] as? JsonObject
                    val rawTitle = (o["title"]?.jsonPrimitive?.contentOrNull ?: "").trim().replace(Regex("\\s*-\\s*$"), "")
                    val ep = EpisodeItem(
                        id = o["id"]?.jsonPrimitive?.contentOrNull ?: "",
                        season = sKey,
                        episodeNum = o["episode_num"]?.jsonPrimitive?.intOrNull ?: (idx + 1),
                        absNum = absCounter,
                        title = rawTitle.ifBlank { "Episódio ${idx + 1}" },
                        ext = o["container_extension"]?.jsonPrimitive?.contentOrNull ?: "mp4",
                        duration = epInfo?.get("duration")?.jsonPrimitive?.contentOrNull ?: "",
                        plot = epInfo?.get("plot")?.jsonPrimitive?.contentOrNull ?: ""
                    )
                    all.add(ep)
                    ep
                }
                bySeason[sKey] = list
            }
        }

        return SeriesDetail(
            series = series,
            plot = info?.get("plot")?.jsonPrimitive?.contentOrNull ?: series.plot,
            genre = info?.get("genre")?.jsonPrimitive?.contentOrNull ?: "",
            releaseDate = info?.get("releaseDate")?.jsonPrimitive?.contentOrNull ?: "",
            imdbId = info?.get("imdb_id")?.jsonPrimitive?.contentOrNull ?: "",
            seasons = bySeason.keys.toList(),
            episodesBySeason = bySeason,
            allEpisodes = all
        )
    }

    fun liveUrl(streamId: Int): String =
        "${account.normalizedServer()}/live/${enc(account.username)}/${enc(account.password)}/$streamId.m3u8"

    fun vodUrl(streamId: Int, ext: String = "mp4"): String =
        "${account.normalizedServer()}/movie/${enc(account.username)}/${enc(account.password)}/$streamId.${ext.trimStart('.')}"

    fun episodeUrl(episodeId: String, ext: String = "mp4"): String =
        "${account.normalizedServer()}/series/${enc(account.username)}/${enc(account.password)}/$episodeId.${ext.trimStart('.')}"

    private fun decodeB64(input: String): String {
        if (input.isBlank()) return ""
        return runCatching {
            String(Base64.decode(input, Base64.DEFAULT), Charsets.UTF_8)
        }.getOrDefault(input)
    }
}
