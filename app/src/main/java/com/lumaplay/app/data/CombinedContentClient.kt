package com.lumaplay.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.text.Normalizer
import java.util.Locale

internal enum class Origin(val label: String) {
    XTREAM("Xtream Codes"),
    ADDON("Add-on"),
    M3U("M3U")
}

internal data class Bound<T>(val origin: Origin, val value: T)

internal data class CombinedRefs(
    val channels: Map<Int, Bound<LiveChannel>>,
    val movies: Map<Int, List<Bound<VodItem>>>,
    val series: Map<Int, List<Bound<SeriesItem>>>
)

private suspend fun <T> availableOr(default: T, block: suspend () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    default
}

internal class CombinedContentClient(
    private val xtream: ContentClient?,
    private val addon: ContentClient?,
    private val m3u: ContentClient? = null
) : SnapshotCatalogClient() {

    private val sources: Map<Origin, ContentClient> = linkedMapOf<Origin, ContentClient>().apply {
        xtream?.let { put(Origin.XTREAM, it) }
        addon?.let { put(Origin.ADDON, it) }
        m3u?.let { put(Origin.M3U, it) }
    }

    private data class SourceSnapshot(
        val live: List<LiveChannel> = emptyList(),
        val vod: List<VodItem> = emptyList(),
        val series: List<SeriesItem> = emptyList(),
        val liveCategories: List<XtreamCategory> = emptyList(),
        val vodCategories: List<XtreamCategory> = emptyList(),
        val seriesCategories: List<XtreamCategory> = emptyList()
    )

    private data class CombinedDetail(
        val detail: SeriesDetail,
        val refsByEpisode: Map<String, List<Bound<EpisodeItem>>>
    )

    private class DetailsCache : LinkedHashMap<Int, CombinedDetail>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, CombinedDetail>?): Boolean = size > 8
    }

    @Volatile private var details = DetailsCache()
    private val liveMemo = CatalogMemo()

    private fun client(origin: Origin): ContentClient = sources.getValue(origin)
    private fun originRank(origin: Origin): Int = sources.keys.indexOf(origin).takeIf { it >= 0 } ?: 99

    override suspend fun authenticate(): Boolean = coroutineScope {
        sources.values.map { async { it.authenticate() } }.awaitAll().all { it }
    }

    private suspend fun read(client: ContentClient, liveOnly: Boolean): SourceSnapshot = coroutineScope {
        if (liveOnly) {
            val channels = async { availableOr(emptyList()) { client.getLiveStreams() } }
            val categories = async { availableOr(emptyList()) { client.getLiveCategories() } }
            SourceSnapshot(live = channels.await(), liveCategories = categories.await())
        } else {
            val vod = async { availableOr(emptyList()) { client.getVodStreams() } }
            val series = async { availableOr(emptyList()) { client.getSeriesList() } }
            val vodCats = async { availableOr(emptyList()) { client.getVodCategories() } }
            val seriesCats = async { availableOr(emptyList()) { client.getSeriesCategories() } }
            SourceSnapshot(
                vod = vod.await(),
                series = series.await(),
                vodCategories = vodCats.await(),
                seriesCategories = seriesCats.await()
            )
        }
    }

    private fun hybridCategory(origin: Origin, id: String): String = "${origin.name}:$id"

    private fun titleKey(label: String): String = Normalizer.normalize(label, Normalizer.Form.NFD)
        .lowercase(Locale.ROOT)
        .replace(Regex("\\p{M}+"), "")
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()

    private fun <T> pairTitles(items: List<Bound<T>>, name: (T) -> String): List<List<Bound<T>>> {
        val indexed = items.map { titleKey(name(it.value)) to it }
        val groups = indexed.groupBy({ it.first }, { it.second })
        val ambiguous = groups.filterValues { group -> group.map { it.origin }.toSet().size != group.size }.keys
        val emitted = mutableSetOf<String>()
        return buildList {
            for ((key, item) in indexed) {
                if (key.isBlank() || key in ambiguous) {
                    add(listOf(item))
                } else if (emitted.add(key)) {
                    add(groups.getValue(key).sortedBy { originRank(it.origin) })
                }
            }
        }
    }

    private inner class IdAllocator(private val prefix: String) {
        private val used = mutableMapOf<Int, String>()
        fun allocate(key: String): Int? {
            val id = stableCatalogId("$prefix:$key")
            val prior = used[id]
            if (prior == null) {
                used[id] = key
                return id
            }
            return if (prior == key) id else null
        }
    }

    private suspend fun liveCatalog(): CatalogSnapshot = liveMemo.get { loadCombined(liveOnly = true) }
    override suspend fun loadSnapshot(): CatalogSnapshot = loadCombined(liveOnly = false)

    private suspend fun loadCombined(liveOnly: Boolean): CatalogSnapshot = coroutineScope {
        val snapshots = sources.entries.map { (origin, source) ->
            async { origin to read(source, liveOnly) }
        }.awaitAll().toMap()

        val liveOut = mutableListOf<LiveChannel>()
        val liveRefs = mutableMapOf<Int, Bound<LiveChannel>>()
        val liveIds = IdAllocator("live")
        if (liveOnly) {
            sources.keys.forEach { origin ->
                snapshots[origin]?.live.orEmpty().forEach { channel ->
                    val key = "${origin.name}:${channel.streamId}"
                    val id = liveIds.allocate(key) ?: return@forEach
                    if (id in liveRefs) return@forEach
                    liveRefs[id] = Bound(origin, channel)
                    liveOut += channel.copy(
                        streamId = id,
                        categoryId = hybridCategory(origin, channel.categoryId),
                        originLabel = origin.label
                    )
                }
            }
        }

        fun <T> combineMedia(
            mediaType: String,
            name: (T) -> String,
            idOf: (T) -> Int,
            categoryOf: (T) -> String,
            copyItem: (T, Int, String) -> T,
            values: (SourceSnapshot) -> List<T>
        ): Pair<List<T>, Map<Int, List<Bound<T>>>> {
            val refs = mutableMapOf<Int, List<Bound<T>>>()
            val output = mutableListOf<T>()
            val ids = IdAllocator(mediaType)
            val boundItems = sources.keys.flatMap { origin ->
                snapshots[origin]?.let(values).orEmpty().map { Bound(origin, it) }
            }
            pairTitles(boundItems, name).forEach { bindings ->
                val primary = bindings.minByOrNull { originRank(it.origin) } ?: return@forEach
                val key = "${primary.origin.name}:${idOf(primary.value)}"
                val id = ids.allocate(key) ?: return@forEach
                if (id in refs) return@forEach
                refs[id] = bindings
                output += copyItem(primary.value, id, hybridCategory(primary.origin, categoryOf(primary.value)))
            }
            return output to refs
        }

        val vodPair = if (liveOnly) emptyList<VodItem>() to emptyMap() else combineMedia(
            "movie",
            name = { it.name }, idOf = { it.streamId }, categoryOf = { it.categoryId },
            copyItem = { item, id, cat -> item.copy(streamId = id, categoryId = cat) },
            values = { it.vod }
        )
        val seriesPair = if (liveOnly) emptyList<SeriesItem>() to emptyMap() else combineMedia(
            "series",
            name = { it.name }, idOf = { it.seriesId }, categoryOf = { it.categoryId },
            copyItem = { item, id, cat -> item.copy(seriesId = id, categoryId = cat) },
            values = { it.series }
        )

        val liveCats = linkedMapOf<String, String>()
        val vodCats = linkedMapOf<String, String>()
        val seriesCats = linkedMapOf<String, String>()
        if (liveOnly) {
            sources.keys.forEach { origin ->
                snapshots[origin]?.liveCategories.orEmpty().forEach { cat ->
                    liveCats[hybridCategory(origin, cat.categoryId)] = "${cat.categoryName} • ${origin.label}"
                }
            }
        } else {
            sources.keys.forEach { origin ->
                snapshots[origin]?.vodCategories.orEmpty().forEach { cat ->
                    vodCats[hybridCategory(origin, cat.categoryId)] = cat.categoryName
                }
                snapshots[origin]?.seriesCategories.orEmpty().forEach { cat ->
                    seriesCats[hybridCategory(origin, cat.categoryId)] = cat.categoryName
                }
            }
        }

        CatalogSnapshot(
            live = liveOut,
            vod = vodPair.first,
            series = seriesPair.first,
            liveCategories = liveCats.map { XtreamCategory(it.key, it.value) },
            vodCategories = vodCats.map { XtreamCategory(it.key, it.value) },
            seriesCategories = seriesCats.map { XtreamCategory(it.key, it.value) },
            combinedRefs = CombinedRefs(liveRefs, vodPair.second, seriesPair.second)
        )
    }

    override fun clearCache() {
        super.clearCache()
        liveMemo.clear()
        sources.values.forEach { it.clearCache() }
        details = DetailsCache()
    }

    override suspend fun getLiveStreams(): List<LiveChannel> = liveCatalog().live
    override suspend fun getLiveCategories(): List<XtreamCategory> = liveCatalog().liveCategories

    override suspend fun liveUrl(streamId: Int): String? {
        val bound = liveCatalog().combinedRefs?.channels?.get(streamId) ?: return null
        return client(bound.origin).liveUrl(bound.value.streamId)
    }

    override suspend fun vodOptions(streamId: Int, ext: String): List<PlaybackOption> {
        val bindings = catalog().combinedRefs?.movies?.get(streamId).orEmpty()
        if (bindings.isEmpty()) return emptyList()
        return coroutineScope {
            bindings.map { binding ->
                async {
                    availableOr(emptyList()) {
                        client(binding.origin).vodOptions(binding.value.streamId, binding.value.containerExtension)
                    }.filter { it.url.isNotBlank() }.map {
                        it.copy(
                            source = binding.origin.label,
                            quality = it.quality.ifBlank { advertisedQuality(binding.value.name) }
                        )
                    }
                }
            }.awaitAll().flatten().distinctBy { it.source + "\u0000" + it.url }
        }
    }

    override suspend fun vodUrl(streamId: Int, ext: String): String? = vodOptions(streamId, ext).firstOrNull()?.url

    private fun metadataFallback(primary: SeriesDetail, others: List<SeriesDetail>, series: SeriesItem): SeriesDetail {
        fun firstText(selector: (SeriesDetail) -> String): String =
            selector(primary).ifBlank { others.asSequence().map(selector).firstOrNull { it.isNotBlank() }.orEmpty() }
        return primary.copy(
            series = series,
            plot = firstText { it.plot }.ifBlank { series.plot },
            genre = firstText { it.genre },
            releaseDate = firstText { it.releaseDate },
            imdbId = firstText { it.imdbId }
        )
    }

    private suspend fun loadCombinedDetail(seriesId: Int): CombinedDetail? {
        val cache = details
        synchronized(cache) { cache[seriesId] }?.let { return it }
        val bindings = catalog().combinedRefs?.series?.get(seriesId).orEmpty()
        if (bindings.isEmpty()) return null
        val canonical = catalog().series.firstOrNull { it.seriesId == seriesId } ?: bindings.first().value.copy(seriesId = seriesId)

        val fetched = coroutineScope {
            bindings.map { binding ->
                async {
                    availableOr<SeriesDetail?>(null) { client(binding.origin).getSeriesDetail(binding.value) }?.let { binding to it }
                }
            }.awaitAll().filterNotNull()
        }
        if (fetched.isEmpty()) return null

        val primaryPair = fetched.minByOrNull { originRank(it.first.origin) } ?: fetched.first()
        val conflict = primaryPair.second.imdbId.isNotBlank() && fetched.any { (_, detail) ->
            detail.imdbId.isNotBlank() && detail.imdbId != primaryPair.second.imdbId
        }
        val usable = if (conflict) listOf(primaryPair) else fetched

        data class EpisodeVersion(val binding: Bound<EpisodeItem>, val detail: SeriesDetail)
        val byCoordinate = linkedMapOf<Pair<Int, Int>, MutableList<EpisodeVersion>>()
        usable.forEach { (seriesBinding, detail) ->
            detail.allEpisodes.forEach { ep ->
                val season = ep.season.toIntOrNull() ?: return@forEach
                if (season < 0 || ep.episodeNum <= 0) return@forEach
                byCoordinate.getOrPut(season to ep.episodeNum) { mutableListOf() } +=
                    EpisodeVersion(Bound(seriesBinding.origin, ep), detail)
            }
        }
        if (byCoordinate.isEmpty()) return null

        val numericCoordinates = byCoordinate.keys.sortedWith(compareBy({ it.first }, { it.second }))
        val mergedEpisodes = mutableListOf<EpisodeItem>()
        val refsByEpisode = mutableMapOf<String, List<Bound<EpisodeItem>>>()
        var regularCount = 0
        numericCoordinates.forEach { (seasonNum, epNum) ->
            val versions = byCoordinate[seasonNum to epNum].orEmpty()
            if (versions.isEmpty()) return@forEach
            val primaryVersion = versions.minByOrNull { originRank(it.binding.origin) } ?: versions.first()
            val primaryEp = primaryVersion.binding.value
            val canonicalId = "mix:$seriesId:$seasonNum:$epNum"
            val abs = if (seasonNum == 0) 0 else ++regularCount
            val title = versions.asSequence().map { it.binding.value.title }.firstOrNull { it.isNotBlank() } ?: "Episódio $epNum"
            val plot = versions.asSequence().map { it.binding.value.plot }.firstOrNull { it.isNotBlank() }.orEmpty()
            val duration = versions.asSequence().map { it.binding.value.duration }.firstOrNull { it.isNotBlank() }.orEmpty()
            mergedEpisodes += primaryEp.copy(
                id = canonicalId,
                season = seasonNum.toString(),
                episodeNum = epNum,
                absNum = abs,
                title = title,
                plot = plot,
                duration = duration
            )
            refsByEpisode[canonicalId] = versions.sortedBy { originRank(it.binding.origin) }.map { it.binding }
        }

        val seasonKeys = mergedEpisodes.map { it.season }.distinct()
        val orderedSeasons = seasonKeys.filterNot { it == "0" }.sortedBy { it.toIntOrNull() ?: 999 } +
            seasonKeys.filter { it == "0" }
        val detailsOnly = usable.map { it.second }
        val base = metadataFallback(primaryPair.second, detailsOnly.filter { it != primaryPair.second }, canonical)
        val bySeason = orderedSeasons.associateWith { season -> mergedEpisodes.filter { it.season == season } }
        val detail = base.copy(
            seasons = orderedSeasons,
            episodesBySeason = bySeason,
            allEpisodes = mergedEpisodes
        )
        return CombinedDetail(detail, refsByEpisode).also { combined ->
            if (combined.detail.allEpisodes.isNotEmpty()) synchronized(cache) { cache[seriesId] = combined }
        }
    }

    override suspend fun getSeriesDetail(series: SeriesItem): SeriesDetail =
        loadCombinedDetail(series.seriesId)?.detail ?: SeriesDetail(series)

    private suspend fun episodeBindings(episodeId: String): List<Bound<EpisodeItem>> {
        val parts = episodeId.split(':', limit = 4)
        if (parts.size != 4 || parts[0] != "mix") return emptyList()
        val seriesId = parts[1].toIntOrNull() ?: return emptyList()
        return loadCombinedDetail(seriesId)?.refsByEpisode?.get(episodeId).orEmpty()
    }

    override suspend fun episodeOptions(episodeId: String, ext: String): List<PlaybackOption> {
        val bindings = episodeBindings(episodeId)
        if (bindings.isEmpty()) return emptyList()
        return coroutineScope {
            bindings.map { binding ->
                async {
                    availableOr(emptyList()) {
                        client(binding.origin).episodeOptions(binding.value.id, binding.value.ext)
                    }.filter { it.url.isNotBlank() }.map {
                        it.copy(
                            source = binding.origin.label,
                            quality = it.quality.ifBlank { advertisedQuality(binding.value.title) }
                        )
                    }
                }
            }.awaitAll().flatten().distinctBy { it.source + "\u0000" + it.url }
        }
    }

    override suspend fun preferredEpisodeOption(episodeId: String, ext: String, preference: EpisodeVersionPreference): PlaybackOption? {
        val bindings = episodeBindings(episodeId).sortedWith(
            compareByDescending<Bound<EpisodeItem>> { it.origin.label.equals(preference.source, true) }
                .thenBy { originRank(it.origin) }
        )
        for (binding in bindings) {
            availableOr<PlaybackOption?>(null) {
                client(binding.origin).preferredEpisodeOption(binding.value.id, binding.value.ext, preference)
            }?.takeIf { it.url.isNotBlank() }?.let {
                return it.copy(
                    source = binding.origin.label,
                    quality = it.quality.ifBlank { advertisedQuality(binding.value.title) }
                )
            }
        }
        return null
    }

    override suspend fun episodeUrl(episodeId: String, ext: String): String? {
        for (binding in episodeBindings(episodeId)) {
            availableOr<String?>(null) {
                client(binding.origin).episodeUrl(binding.value.id, binding.value.ext)
            }?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return null
    }
}
