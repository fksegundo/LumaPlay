package com.lumaplay.app.data

import android.content.ContentResolver
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.TimeUnit

internal fun httpUrl(value: String): HttpUrl? =
    value.trim().toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() }

internal class SanitizedHttpException(val status: Int) : IOException("HTTP $status")

internal val altJson = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }
internal val altHttp: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(18, TimeUnit.SECONDS)
    .callTimeout(25, TimeUnit.SECONDS)
    .followRedirects(true)
    .build()

private val mp4ProbeHttp = altHttp.newBuilder().followSslRedirects(false).build()
private val optionProbePermits = Semaphore(4)

internal suspend fun <T> okhttp3.Call.readCancellable(read: (Response) -> T): T = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : okhttp3.Callback {
        override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
            continuation.resumeWith(Result.failure(e))
        }

        override fun onResponse(call: okhttp3.Call, response: Response) {
            if (!continuation.isActive) {
                response.close()
                return
            }
            val result = try {
                Result.success(response.use { read(it) })
            } catch (e: Exception) {
                Result.failure(e)
            }
            continuation.resumeWith(result)
        }
    })
}

internal suspend fun fetchText(url: HttpUrl, limit: Long): Pair<String, HttpUrl> {
    val request = Request.Builder().url(url).header("User-Agent", "LumaPlay/1.0").build()
    return altHttp.newCall(request).readCancellable { response ->
        if (!response.isSuccessful) throw SanitizedHttpException(response.code)
        val body = response.body ?: throw IOException("Resposta vazia")
        val source = body.source()
        source.request(limit + 1)
        if (source.buffer.size > limit) throw IOException("Resposta muito grande")
        source.readUtf8() to response.request.url
    }
}

internal suspend fun fetchProbe(url: HttpUrl, limit: Long = 64 * 1024): Pair<String, String> {
    val request = Request.Builder().url(url).header("User-Agent", "LumaPlay/1.0").build()
    return altHttp.newCall(request).readCancellable { response ->
        if (!response.isSuccessful) throw SanitizedHttpException(response.code)
        val type = response.body?.contentType()?.toString().orEmpty()
        val source = response.body?.source() ?: return@readCancellable "" to type
        source.request(limit)
        source.readUtf8(minOf(limit, source.buffer.size)) to type
    }
}

internal fun stableCatalogId(key: String): Int {
    val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
    val value = ((digest[0].toInt() and 0xff) shl 23) or ((digest[1].toInt() and 0xff) shl 15) or
        ((digest[2].toInt() and 0xff) shl 7) or (digest[3].toInt() and 0x7f)
    return (value and Int.MAX_VALUE).coerceAtLeast(1)
}

internal data class CatalogSnapshot(
    val live: List<LiveChannel> = emptyList(),
    val vod: List<VodItem> = emptyList(),
    val series: List<SeriesItem> = emptyList(),
    val liveCategories: List<XtreamCategory> = emptyList(),
    val vodCategories: List<XtreamCategory> = emptyList(),
    val seriesCategories: List<XtreamCategory> = emptyList(),
    val liveUrls: Map<Int, String> = emptyMap(),
    val vodUrls: Map<Int, String> = emptyMap(),
    val addonRefs: Map<Int, AddonRef> = emptyMap(),
    val combinedRefs: CombinedRefs? = null
)

internal class CatalogMemo {
    private data class CatalogState(val snapshot: CatalogSnapshot? = null)

    private val mutex = Mutex()
    private val state = AtomicReference(CatalogState())

    suspend fun get(load: suspend () -> CatalogSnapshot): CatalogSnapshot = mutex.withLock {
        while (true) {
            val current = state.get()
            current.snapshot?.let { return@withLock it }
            val loaded = withContext(Dispatchers.IO) { load() }
            if (state.compareAndSet(current, CatalogState(loaded))) return@withLock loaded
        }
        error("unreachable")
    }

    fun clear() {
        state.set(CatalogState())
    }
}

internal abstract class SnapshotCatalogClient : ContentClient {
    private val memo = CatalogMemo()

    protected abstract suspend fun loadSnapshot(): CatalogSnapshot

    protected suspend fun catalog(): CatalogSnapshot = memo.get { loadSnapshot() }

    override fun clearCache() {
        memo.clear()
    }
    override suspend fun getLiveCategories() = catalog().liveCategories
    override suspend fun getLiveStreams() = catalog().live
    override suspend fun getVodCategories() = catalog().vodCategories
    override suspend fun getVodStreams() = catalog().vod
    override suspend fun getSeriesCategories() = catalog().seriesCategories
    override suspend fun getSeriesList() = catalog().series
    override suspend fun liveUrl(streamId: Int): String? = catalog().liveUrls[streamId]
    override suspend fun vodUrl(streamId: Int, ext: String): String? = catalog().vodUrls[streamId]
    override suspend fun episodeUrl(episodeId: String, ext: String): String? = null
}

internal data class M3uEntry(val name: String, val group: String, val logo: String, val url: String, val vod: Boolean)

internal fun parseM3u(rawInput: String, baseUrl: HttpUrl? = null): List<M3uEntry> {
    val raw = rawInput.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
    val lines = raw.lines()
    val header = lines.firstOrNull { it.isNotBlank() }?.trim() ?: return emptyList()
    if (header != "#EXTM3U" && !header.startsWith("#EXTM3U ") && !header.startsWith("#EXTM3U\t")) return emptyList()
    if (lines.any { it.trimStart().startsWith("#EXT-X-", ignoreCase = true) }) return emptyList()

    val entries = mutableListOf<M3uEntry>()
    var info: String? = null
    var groupOverride = ""
    for (line0 in lines) {
        val line = line0.trim()
        if (line.isEmpty()) continue
        if (line.startsWith("#EXTINF:", true)) {
            info = line.substringAfter(':')
            continue
        }
        if (line.startsWith("#EXTGRP:", true)) {
            groupOverride = line.substringAfter(':').trim()
            continue
        }
        if (line.startsWith("#")) continue

        val currentInfo = info
        val explicitGroup = groupOverride
        info = null
        groupOverride = ""
        if (currentInfo == null || line.contains('|')) continue

        val media = (httpUrl(line) ?: baseUrl?.resolve(line))
            ?.takeIf {
                it.username.isEmpty() && it.password.isEmpty() &&
                    !it.encodedPath.endsWith(".txt", ignoreCase = true)
            } ?: continue
        val comma = findFirstCommaOutsideQuotes(currentInfo)
        val attrs = if (comma >= 0) currentInfo.substring(0, comma) else currentInfo
        val rawName = if (comma >= 0) currentInfo.substring(comma + 1).trim() else ""
        val attrMap = parseM3uAttrs(attrs)
        val name = rawName.ifBlank { attrMap["tvg-name"].orEmpty() }.ifBlank { media.pathSegments.lastOrNull().orEmpty() }
        if (name.isBlank()) continue
        val group = attrMap["group-title"]?.ifBlank { null } ?: explicitGroup.ifBlank { "Outros" }
        val logo = attrMap["tvg-logo"].orEmpty().takeIf { it.startsWith("http://") || it.startsWith("https://") }.orEmpty()
        val path = media.encodedPath.lowercase()
        val ext = path.substringAfterLast('/').substringAfterLast('.', "")
        val vod = path.contains("/movie/") || path.contains("/vod/") || ext in m3uVodExtensions
        entries += M3uEntry(name, group.ifBlank { "Outros" }, logo, media.toString(), vod)
        if (entries.size >= 100_000) break
    }
    return entries
}

private val m3uVodExtensions = setOf("mp4", "mkv", "webm", "mov")
private val m3uAttrRegex = Regex("([A-Za-z0-9_-]+)=\"([^\"]*)\"")

private fun findFirstCommaOutsideQuotes(value: String): Int {
    var quoted = false
    value.forEachIndexed { index, c ->
        if (c == '"') quoted = !quoted
        if (c == ',' && !quoted) return index
    }
    return -1
}

private fun parseM3uAttrs(value: String): Map<String, String> {
    val result = linkedMapOf<String, String>()
    m3uAttrRegex.findAll(value).forEach { result[it.groupValues[1].lowercase()] = it.groupValues[2] }
    return result
}

internal class M3uClient(private val source: String, private val contentResolver: ContentResolver? = null) : SnapshotCatalogClient() {
    override suspend fun authenticate(): Boolean = catalog().let { it.live.isNotEmpty() || it.vod.isNotEmpty() }

    override suspend fun loadSnapshot(): CatalogSnapshot {
        val trimmed = source.trim()
        val (raw, base) = if (trimmed.startsWith("content://")) {
            val resolver = contentResolver ?: throw IOException("Arquivo indisponível")
            val text = withContext(Dispatchers.IO) {
                resolver.openInputStream(Uri.parse(trimmed))?.use { input ->
                    val max = 16 * 1024 * 1024
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val read = input.read(buf)
                        if (read < 0) break
                        total += read
                        if (total > max) throw IOException("Lista muito grande")
                        out.write(buf, 0, read)
                    }
                    String(out.toByteArray(), Charsets.UTF_8)
                } ?: throw IOException("Arquivo indisponível")
            }
            text to null
        } else {
            val url = httpUrl(trimmed) ?: throw IOException("Endereço inválido")
            fetchText(url, 16L * 1024 * 1024)
        }
        val entries = withContext(Dispatchers.Default) { parseM3u(raw, base) }
        if (entries.isEmpty()) throw IOException("Lista sem mídias compatíveis")

        val used = mutableMapOf<Int, String>()
        fun idFor(key: String): Int? {
            val id = stableCatalogId(key)
            val prior = used[id]
            if (prior == null) { used[id] = key; return id }
            return if (prior == key) id else null
        }
        val live = mutableListOf<LiveChannel>()
        val vod = mutableListOf<VodItem>()
        val liveUrls = mutableMapOf<Int, String>()
        val vodUrls = mutableMapOf<Int, String>()
        val liveCats = linkedMapOf<String, String>()
        val vodCats = linkedMapOf<String, String>()
        val seenEntries = mutableSetOf<String>()
        entries.forEach { e ->
            val key = "${if (e.vod) "vod" else "live"}:${e.url}:${e.name}"
            if (!seenEntries.add(key)) return@forEach
            val id = idFor(key) ?: return@forEach
            val cat = stableCatalogId("cat:${e.group}").toString()
            if (e.vod) {
                vod += VodItem(id, e.name, e.logo, cat, httpUrl(e.url)?.encodedPath?.substringAfterLast('/')?.substringAfterLast('.', "")?.lowercase().orEmpty().ifBlank { "mp4" })
                vodUrls[id] = e.url
                vodCats[cat] = e.group
            } else {
                live += LiveChannel(id, e.name, e.logo, cat)
                liveUrls[id] = e.url
                liveCats[cat] = e.group
            }
        }
        return CatalogSnapshot(
            live = live,
            vod = vod,
            liveCategories = liveCats.map { XtreamCategory(it.key, it.value) },
            vodCategories = vodCats.map { XtreamCategory(it.key, it.value) },
            liveUrls = liveUrls,
            vodUrls = vodUrls
        )
    }

    override suspend fun getSeriesDetail(series: SeriesItem): SeriesDetail = SeriesDetail(series)
}

internal data class AddonRef(val manifest: HttpUrl, val type: String, val remoteId: String)

internal fun addonEndpoint(manifest: HttpUrl, resource: String, type: String, id: String, extra: String? = null): HttpUrl =
    manifest.newBuilder()
        .removePathSegment(manifest.pathSegments.lastIndex)
        .addPathSegment(resource)
        .addPathSegment(type)
        .apply {
            if (extra == null) addPathSegment("$id.json") else {
                addPathSegment(id)
                addPathSegment("$extra.json")
            }
        }
        .build()

internal class AddonClient(
    manifestValue: String,
    liveManifestValue: String,
    private val mp4Http: OkHttpClient = mp4ProbeHttp
) : SnapshotCatalogClient() {
    private val vodManifestInput = manifestValue.trim()
    private val liveManifestInput = liveManifestValue.trim()

    override suspend fun authenticate(): Boolean {
        val snap = catalog()
        return snap.live.isNotEmpty() || snap.vod.isNotEmpty() || snap.series.isNotEmpty()
    }

    override suspend fun loadSnapshot(): CatalogSnapshot {
        val refs = mutableMapOf<Int, AddonRef>()
        val usedKeys = mutableMapOf<Int, String>()
        val vodOut = if (vodManifestInput.isNotBlank()) loadAddon(vodManifestInput, false, refs, usedKeys) else AddonLoad()
        val liveOut = if (liveManifestInput.isNotBlank()) loadAddon(liveManifestInput, true, refs, usedKeys) else AddonLoad()
        if ((vodManifestInput.isNotBlank() && vodOut.isEmpty) || (liveManifestInput.isNotBlank() && liveOut.isEmpty)) {
            throw IOException("Nenhum catálogo compatível encontrado")
        }
        if (vodOut.isEmpty && liveOut.isEmpty) throw IOException("Nenhum catálogo compatível encontrado")
        return CatalogSnapshot(
            live = liveOut.live,
            vod = vodOut.vod,
            series = vodOut.series,
            liveCategories = liveOut.liveCategories,
            vodCategories = vodOut.vodCategories,
            seriesCategories = vodOut.seriesCategories,
            addonRefs = refs.toMap()
        )
    }

    private data class AddonLoad(
        val live: List<LiveChannel> = emptyList(),
        val vod: List<VodItem> = emptyList(),
        val series: List<SeriesItem> = emptyList(),
        val liveCategories: List<XtreamCategory> = emptyList(),
        val vodCategories: List<XtreamCategory> = emptyList(),
        val seriesCategories: List<XtreamCategory> = emptyList()
    ) {
        val isEmpty: Boolean get() = live.isEmpty() && vod.isEmpty() && series.isEmpty()
    }

    private fun isRequired(extra: JsonObject): Boolean =
        extra["isRequired"]?.jsonPrimitive?.contentOrNull.equals("true", ignoreCase = true)

    private suspend fun loadAddon(
        value: String,
        liveOnly: Boolean,
        refs: MutableMap<Int, AddonRef>,
        usedKeys: MutableMap<Int, String>
    ): AddonLoad {
        val manifest = httpUrl(value)?.takeIf { it.encodedPath.endsWith("/manifest.json") }
            ?: throw IOException("Manifesto inválido")
        val manifestRaw = fetchText(manifest, 1024 * 1024).first
        val root = runCatching { altJson.parseToJsonElement(manifestRaw).jsonObject }.getOrElse { throw IOException("Manifesto inválido") }
        if (root["id"]?.jsonPrimitive?.contentOrNull.isNullOrBlank()) throw IOException("Manifesto inválido")
        val catalogs = (root["catalogs"] as? JsonArray).orEmpty()
        val live = mutableListOf<LiveChannel>()
        val vod = mutableListOf<VodItem>()
        val series = mutableListOf<SeriesItem>()
        val liveCats = linkedMapOf<String, String>()
        val vodCats = linkedMapOf<String, String>()
        val seriesCats = linkedMapOf<String, String>()
        val seenRemoteItems = mutableSetOf<String>()

        fun allocate(key: String): Int? {
            val id = stableCatalogId(key)
            val prior = usedKeys[id]
            if (prior == null) {
                usedKeys[id] = key
                return id
            }
            return if (prior == key) id else null
        }

        for (catEl in catalogs) {
            val cat = catEl as? JsonObject ?: continue
            val type = cat["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val catalogId = cat["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (catalogId.isBlank()) continue
            val wanted = if (liveOnly) type in listOf("tv", "channel") else type in listOf("movie", "series")
            if (!wanted) continue
            val extras = (cat["extra"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            if (extras.any { isRequired(it) && it["name"]?.jsonPrimitive?.contentOrNull != "skip" }) continue
            val skipExtra = extras.firstOrNull { it["name"]?.jsonPrimitive?.contentOrNull == "skip" }
            val canSkip = skipExtra != null
            val skipRequired = skipExtra?.let(::isRequired) == true
            val catName = cat["name"]?.jsonPrimitive?.contentOrNull?.ifBlank { null } ?: catalogId

            var offset = 0
            var pageCount = 0
            var extra = if (skipRequired) "skip=0" else null
            var previousFirstValidId = ""
            while (pageCount < 5) {
                val endpoint = addonEndpoint(manifest, "catalog", type, catalogId, extra)
                val raw = fetchText(endpoint, 4L * 1024 * 1024).first
                val arr = runCatching { altJson.parseToJsonElement(raw).jsonObject["metas"]?.jsonArray }.getOrNull().orEmpty()
                if (arr.isEmpty()) break
                val firstValidId = arr.mapNotNull { (it as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank) }.firstOrNull()
                if (firstValidId != null && firstValidId == previousFirstValidId) break

                for (metaEl in arr) {
                    val meta = metaEl as? JsonObject ?: continue
                    val remoteId = meta["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (remoteId.isBlank()) continue
                    val key = "$manifest|$type|$remoteId"
                    if (!seenRemoteItems.add(key)) continue
                    val id = allocate(key) ?: continue
                    refs[id] = AddonRef(manifest, type, remoteId)
                    val name = meta["name"]?.jsonPrimitive?.contentOrNull ?: remoteId
                    val poster = meta["poster"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val desc = meta["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val catKey = stableCatalogId("addoncat:$manifest:$type:$catalogId").toString()
                    when (type) {
                        "movie" -> {
                            vod += VodItem(id, name, poster, catKey, "mp4", meta["imdbRating"]?.jsonPrimitive?.contentOrNull.orEmpty())
                            vodCats[catKey] = catName
                        }
                        "series" -> {
                            series += SeriesItem(id, name, poster, catKey, meta["imdbRating"]?.jsonPrimitive?.contentOrNull.orEmpty(), plot = desc)
                            seriesCats[catKey] = catName
                        }
                        else -> {
                            live += LiveChannel(id, name, poster, catKey)
                            liveCats[catKey] = catName
                        }
                    }
                }

                pageCount++
                if (!canSkip) break
                previousFirstValidId = firstValidId.orEmpty()
                offset += arr.size
                extra = "skip=$offset"
            }
        }
        return AddonLoad(
            live = live.distinctBy { it.streamId },
            vod = vod.distinctBy { it.streamId },
            series = series.distinctBy { it.seriesId },
            liveCategories = liveCats.map { XtreamCategory(it.key, it.value) },
            vodCategories = vodCats.map { XtreamCategory(it.key, it.value) },
            seriesCategories = seriesCats.map { XtreamCategory(it.key, it.value) }
        )
    }

    override suspend fun getSeriesDetail(series: SeriesItem): SeriesDetail {
        val ref = catalog().addonRefs[series.seriesId] ?: return SeriesDetail(series)
        if (ref.type != "series") return SeriesDetail(series)
        val raw = fetchText(addonEndpoint(ref.manifest, "meta", "series", ref.remoteId), 4L * 1024 * 1024).first
        val obj = altJson.parseToJsonElement(raw).jsonObject["meta"]?.jsonObject ?: return SeriesDetail(series)
        val videos = (obj["videos"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val epsBeforeNumbering = videos.mapNotNull { v ->
            val remoteId = v["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val season = v["season"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()?.takeIf { it >= 0 } ?: return@mapNotNull null
            val epnum = (v["episode"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                ?: v["number"]?.jsonPrimitive?.contentOrNull?.toIntOrNull())?.takeIf { it > 0 } ?: return@mapNotNull null
            EpisodeItem(
                id = "addon:${series.seriesId}:$remoteId",
                season = season.toString(),
                episodeNum = epnum,
                title = sequenceOf("title", "name")
                    .mapNotNull { v[it]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank) }
                    .firstOrNull() ?: "Episódio $epnum",
                plot = sequenceOf("overview", "description")
                    .mapNotNull { v[it]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank) }
                    .firstOrNull().orEmpty()
            )
        }.sortedWith(compareBy({ it.season.toIntOrNull() ?: 999 }, { it.episodeNum }))
        var regularEpisodeCount = 0
        val eps = epsBeforeNumbering.map { ep ->
            if (ep.season == "0") ep.copy(absNum = 0) else ep.copy(absNum = ++regularEpisodeCount)
        }
        val bySeason = eps.groupBy { it.season }
        return SeriesDetail(
            series = series.copy(plot = obj["description"]?.jsonPrimitive?.contentOrNull ?: series.plot),
            plot = obj["description"]?.jsonPrimitive?.contentOrNull ?: series.plot,
            genre = (obj["genres"] as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }.joinToString(", "),
            releaseDate = obj["releaseInfo"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            imdbId = obj["imdb_id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            seasons = bySeason.keys.filterNot { it == "0" } + bySeason.keys.filter { it == "0" },
            episodesBySeason = bySeason,
            allEpisodes = eps
        )
    }

    override suspend fun liveUrl(streamId: Int): String? {
        val ref = catalog().addonRefs[streamId] ?: return null
        if (ref.type !in listOf("tv", "channel")) return null
        return resolveStream(ref, requireHls = true)
    }

    override suspend fun vodUrl(streamId: Int, ext: String): String? {
        val ref = catalog().addonRefs[streamId] ?: return null
        if (ref.type != "movie") return null
        return resolveStream(ref, requireHls = false)
    }

    private suspend fun episodeRef(episodeId: String): AddonRef? {
        val refs = catalog().addonRefs
        val parts = episodeId.split(':', limit = 3)
        if (parts.size != 3 || parts[0] != "addon") return null
        val seriesId = parts[1].toIntOrNull() ?: return null
        val seriesRef = refs[seriesId] ?: return null
        if (seriesRef.type != "series") return null
        return AddonRef(seriesRef.manifest, "series", parts[2])
    }

    override suspend fun episodeUrl(episodeId: String, ext: String): String? {
        val ref = episodeRef(episodeId) ?: return null
        return resolveStream(ref, requireHls = false)
    }

    override suspend fun vodOptions(streamId: Int, ext: String): List<PlaybackOption> {
        val ref = catalog().addonRefs[streamId] ?: return emptyList()
        if (ref.type != "movie") return emptyList()
        return streamOptions(ref, requireHls = false)
    }

    override suspend fun episodeOptions(episodeId: String, ext: String): List<PlaybackOption> {
        val ref = episodeRef(episodeId) ?: return emptyList()
        return streamOptions(ref, requireHls = false)
    }

    override suspend fun preferredEpisodeOption(episodeId: String, ext: String, preference: EpisodeVersionPreference): PlaybackOption? {
        val ref = episodeRef(episodeId) ?: return null
        return preferredStream(ref, preference)
    }

    private suspend fun resolveStream(ref: AddonRef, requireHls: Boolean): String? = try {
        resolveStreamUncached(ref, requireHls)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private data class StreamCandidate(val url: HttpUrl, val quality: String, val detail: String)

    private suspend fun listedStreams(ref: AddonRef): List<StreamCandidate> {
        val raw = fetchText(addonEndpoint(ref.manifest, "stream", ref.type, ref.remoteId), 2L * 1024 * 1024).first
        val streams = altJson.parseToJsonElement(raw).jsonObject["streams"]?.jsonArray.orEmpty()
        return streams.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            if (obj["externalUrl"] != null || obj["infoHash"] != null || obj["ytId"] != null) return@mapNotNull null
            val hints = obj["behaviorHints"] as? JsonObject
            val drmKeys = listOf("drm", "widevine", "playready", "fairplay")
            if (drmKeys.any { obj[it] != null || hints?.get(it) != null }) return@mapNotNull null
            val proxyHeaders = (hints?.get("proxyHeaders") as? JsonObject)?.get("request") as? JsonObject
            if (!proxyHeaders.isNullOrEmpty()) return@mapNotNull null
            val urlValue = (obj["url"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val url = httpUrl(urlValue) ?: return@mapNotNull null

            val resolution = (obj["resolution"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val labelText = sequenceOf("title", "name")
                .mapNotNull { (obj[it] as? JsonPrimitive)?.contentOrNull }
                .joinToString(" ")
            val resolutionQuality = advertisedQuality(resolution)
            val height = resolution.toIntOrNull()
            val quality = when {
                resolutionQuality.isNotBlank() -> resolutionQuality
                height == 2160 -> "4K"
                height in listOf(1440, 1080, 720, 576, 540, 480, 360) -> "${height}p"
                else -> advertisedQuality(labelText)
            }
            val language = Regex("(?i)\\b(?:dublado|legendado|dual audio|dual áudio)\\b").find(labelText)?.value.orEmpty()
            val audioCode = Regex("^[A-Za-z]{2,3}(?:[-_][A-Za-z0-9]{2,8})?$")
            val audio = (obj["audioLanguages"] as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { code -> audioCode.matches(code) } }
                .take(6)
                .joinToString(", ")
            val detail = listOf(language, audio).filter { it.isNotBlank() }.distinct().joinToString(" • ")
            StreamCandidate(url, quality, detail)
        }
    }

    private suspend fun verifiedUrl(url: HttpUrl, requireHls: Boolean): String? {
        val path = url.encodedPath.lowercase()
        return when {
            path.endsWith(".m3u8") -> url.toString().takeIf { isCleanHls(url) }
            requireHls -> null
            listOf(".mp4", ".mkv", ".webm").any { path.endsWith(it) } -> url.toString().takeUnless { looksLikeHtml(url) }
            '.' !in url.pathSegments.lastOrNull().orEmpty() -> resolveDirectMp4(url)?.toString()
            else -> null
        }
    }

    private suspend fun resolveStreamUncached(ref: AddonRef, requireHls: Boolean): String? {
        for (candidate in listedStreams(ref)) {
            verifiedUrl(candidate.url, requireHls)?.let { return it }
        }
        return null
    }

    private suspend fun preferredStream(ref: AddonRef, preference: EpisodeVersionPreference): PlaybackOption? = try {
        val candidates = listedStreams(ref).distinctBy { it.url }
            .sortedByDescending { PlaybackOption("", "Add-on", it.quality, it.detail).preferenceRank(preference) }
        for (candidate in candidates) {
            verifiedUrl(candidate.url, requireHls = false)?.let {
                return PlaybackOption(it, source = "Add-on", quality = candidate.quality, detail = candidate.detail)
            }
        }
        null
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private suspend fun streamOptions(ref: AddonRef, requireHls: Boolean): List<PlaybackOption> = try {
        val candidates = listedStreams(ref).distinctBy { it.url }
        coroutineScope {
            candidates.map { candidate ->
                async {
                    optionProbePermits.withPermit {
                        val playable = try {
                            verifiedUrl(candidate.url, requireHls)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                        playable?.let { PlaybackOption(it, source = "Add-on", quality = candidate.quality, detail = candidate.detail) }
                    }
                }
            }.awaitAll().filterNotNull().distinctBy { it.url }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }

    private suspend fun resolveDirectMp4(url: HttpUrl): HttpUrl? {
        return try {
            val probed = mp4Http.newCall(mp4ProbeRequest(url)).readCancellable { response ->
                if (response.isMp4Prefix()) {
                    url to true
                } else {
                    val location = response.header("Location") ?: return@readCancellable null
                    val target = response.request.url.resolve(location) ?: return@readCancellable null
                    if (!response.isRedirect || url.scheme != "https" || target.scheme != "http" ||
                        target.username.isNotEmpty() || target.password.isNotEmpty()
                    ) {
                        null
                    } else {
                        target.newBuilder().scheme("https").build() to false
                    }
                }
            } ?: return null
            val (target, alreadyVerified) = probed
            if (alreadyVerified) {
                target
            } else {
                mp4Http.newCall(mp4ProbeRequest(target)).readCancellable { response ->
                    target.takeIf { response.isMp4Prefix() }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            null
        }
    }

    private fun mp4ProbeRequest(url: HttpUrl): Request = Request.Builder().url(url)
        .header("User-Agent", "LumaPlay/1.0")
        .header("Range", "bytes=0-15")
        .build()

    private fun Response.isMp4Prefix(): Boolean {
        val body = body ?: return false
        val type = body.contentType() ?: return false
        if (!isSuccessful || type.type != "video" || type.subtype != "mp4") return false
        val source = body.source()
        return source.request(12) && source.peek().apply { skip(4) }.readUtf8(4) == "ftyp"
    }

    private suspend fun isCleanHls(url: HttpUrl): Boolean {
        val (text, type) = try { fetchProbe(url, 96 * 1024) } catch (e: CancellationException) { throw e } catch (_: Exception) { return false }
        if (type.contains("html", true)) return false
        val playlist = text.removePrefix("\uFEFF").trimStart()
        val lines = playlist.lineSequence()
        if (lines.firstOrNull()?.trim() != "#EXTM3U" || !playlist.lineSequence().any { it.startsWith("#EXT-X-") }) return false
        val lower = playlist.lowercase()
        val bad = listOf("#ext-x-cue-out", "scte35", "com.apple.hls.interstitial")
        if (bad.any { lower.contains(it) }) return false
        return !playlist.lineSequence().filter { it.startsWith("#EXT-X-DATERANGE", true) }
            .any { line ->
                val upper = line.uppercase()
                upper.contains("SCTE35") || upper.contains("CUE-OUT") || Regex("\\bAD\\b").containsMatchIn(upper)
            }
    }

    private suspend fun looksLikeHtml(url: HttpUrl): Boolean {
        val (text, type) = try { fetchProbe(url, 8 * 1024) } catch (e: CancellationException) { throw e } catch (_: Exception) { return true }
        return type.contains("html", true) || text.take(512).contains("<html", true) || text.take(512).contains("<!doctype html", true)
    }
}
