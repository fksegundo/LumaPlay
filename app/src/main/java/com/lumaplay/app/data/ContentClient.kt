package com.lumaplay.app.data

data class PlaybackOption(
    val url: String,
    val source: String = "",
    val quality: String = "",
    val detail: String = ""
)

internal fun advertisedQuality(text: String): String {
    val match = Regex("(?i)\\b(?:[248]k|(?:2160|1440|1080|720|576|540|480|360)p|FHD|UHD|HD|SD)\\b").find(text)?.value ?: return ""
    return when (match.uppercase()) {
        "2160P", "UHD" -> "4K"
        "FHD" -> "1080p"
        "4K", "8K", "2K", "HD", "SD" -> match.uppercase()
        else -> match.lowercase()
    }
}

internal fun PlaybackOption.preferenceRank(pref: EpisodeVersionPreference): Int =
    (if (source.equals(pref.source, true)) 4 else 0) +
        (if (pref.quality.isNotBlank() && quality.equals(pref.quality, true)) 2 else 0) +
        (if (pref.detail.isNotBlank() && detail.equals(pref.detail, true)) 1 else 0)

fun PlaybackOption.toEpisodeVersionPreference(): EpisodeVersionPreference? =
    source.takeIf { it.isNotBlank() }?.let { EpisodeVersionPreference(it, quality, detail) }

interface ContentClient {
    suspend fun authenticate(): Boolean
    fun clearCache()
    suspend fun getLiveCategories(): List<XtreamCategory>
    suspend fun getLiveStreams(): List<LiveChannel>
    suspend fun getVodCategories(): List<XtreamCategory>
    suspend fun getVodStreams(): List<VodItem>
    suspend fun getSeriesCategories(): List<XtreamCategory>
    suspend fun getSeriesList(): List<SeriesItem>
    suspend fun getSeriesDetail(series: SeriesItem): SeriesDetail
    suspend fun liveUrl(streamId: Int): String?
    suspend fun vodUrl(streamId: Int, ext: String = "mp4"): String?
    suspend fun episodeUrl(episodeId: String, ext: String = "mp4"): String?
    suspend fun vodOptions(streamId: Int, ext: String = "mp4"): List<PlaybackOption> =
        listOfNotNull(vodUrl(streamId, ext)?.let { PlaybackOption(it) })
    suspend fun episodeOptions(episodeId: String, ext: String = "mp4"): List<PlaybackOption> =
        listOfNotNull(episodeUrl(episodeId, ext)?.let { PlaybackOption(it) })

    suspend fun preferredEpisodeOption(episodeId: String, ext: String, preference: EpisodeVersionPreference): PlaybackOption? =
        episodeOptions(episodeId, ext).sortedByDescending { it.preferenceRank(preference) }.firstOrNull()
}
