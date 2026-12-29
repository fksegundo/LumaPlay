package com.lumaplay.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class XtreamAccount(
    val server: String = "",
    val username: String = "",
    val password: String = ""
) {
    val isValid: Boolean get() = server.isNotBlank() && username.isNotBlank() && password.isNotBlank()
    fun normalizedServer(): String = server.trim().trimEnd('/')
}

@Serializable
data class XtreamCategory(
    @SerialName("category_id") val categoryId: String = "",
    @SerialName("category_name") val categoryName: String = ""
)

@Serializable
data class LiveChannel(
    @SerialName("stream_id") val streamId: Int = 0,
    val name: String = "",
    @SerialName("stream_icon") val streamIcon: String = "",
    @SerialName("category_id") val categoryId: String = "",
    val originLabel: String = ""
)

@Serializable
data class EpgProgram(
    val title: String = "",
    val description: String = "",
    val start: String = "",
    val end: String = "",
    val startTimestamp: Long = 0L,
    val stopTimestamp: Long = 0L
)

@Serializable
data class VodItem(
    @SerialName("stream_id") val streamId: Int = 0,
    val name: String = "",
    @SerialName("stream_icon") val streamIcon: String = "",
    @SerialName("category_id") val categoryId: String = "",
    @SerialName("container_extension") val containerExtension: String = "mp4",
    val rating: String = "",
    val added: String = ""
)

@Serializable
data class SeriesItem(
    @SerialName("series_id") val seriesId: Int = 0,
    val name: String = "",
    val cover: String = "",
    @SerialName("category_id") val categoryId: String = "",
    val rating: String = "",
    @SerialName("last_modified") val lastModified: String = "",
    val plot: String = ""
)

@Serializable
data class EpisodeItem(
    val id: String = "",
    val season: String = "1",
    val episodeNum: Int = 1,
    val absNum: Int = 1,
    val title: String = "",
    val ext: String = "mp4",
    val duration: String = "",
    val plot: String = ""
)

@Serializable
data class SeriesDetail(
    val series: SeriesItem,
    val plot: String = "",
    val genre: String = "",
    val releaseDate: String = "",
    val imdbId: String = "",
    val seasons: List<String> = emptyList(),
    val episodesBySeason: Map<String, List<EpisodeItem>> = emptyMap(),
    val allEpisodes: List<EpisodeItem> = emptyList()
)

@Serializable
data class StreamerItem(
    val platform: String = "twitch", // "twitch" | "kick"
    val channel: String = "",
    val label: String = ""
)

@Serializable
data class ContinueEntry(
    val entryId: String = "",
    val type: String = "vod", // "vod" | "series"
    val id: String = "",
    val name: String = "",
    val poster: String = "",
    val ext: String = "mp4",
    val season: String = "1",
    val episodeNum: Int = 1,
    val absNum: Int = 0,
    val episodeId: String = "",
    val episodeTitle: String = "",
    val positionSec: Long = 0L,
    val durationSec: Long = 0L,
    val completed: Boolean = false,
    val updatedAt: Long = 0L
)

@Serializable
data class EpisodeProgress(
    val episodeId: String = "",
    val positionSec: Long = 0L,
    val durationSec: Long = 0L,
    val completed: Boolean = false
)

@Serializable
data class UserProfile(
    val id: String = "",
    val name: String = "",
    val colorHex: String = "#3B82F6",
    val isKids: Boolean = false,
    val kidsAllowlist: List<String> = emptyList()
)

@Serializable
data class EpisodeVersionPreference(
    val source: String,
    val quality: String = "",
    val detail: String = ""
)

@Serializable
data class ProfileData(
    val favChannels: List<LiveChannel> = emptyList(),
    val favVods: List<VodItem> = emptyList(),
    val favSeries: List<SeriesItem> = emptyList(),
    val continueWatching: List<ContinueEntry> = emptyList(),
    val episodeProgress: Map<String, EpisodeProgress> = emptyMap(),
    val streamers: List<StreamerItem> = emptyList(),
    val episodeVersions: Map<String, EpisodeVersionPreference> = emptyMap()
)

@Serializable
data class AppState(
    val profiles: List<UserProfile> = emptyList(),
    val profileData: Map<String, ProfileData> = emptyMap(),
    val bufferMode: String = "balanced", // "low" | "balanced" | "high"
    val aspectMode: String = "fit",      // "fit" | "zoom" | "fill"
    val enableLiveStreaming: Boolean = false,
    val tmdbApiKey: String = "",
    val omdbApiKey: String = "",
    val preferredAudioLang: String = "",
    val preferredSubtitleLang: String = ""
)

data class EpisodeMetadata(
    val title: String = "",
    val plot: String = "",
    val rating: String = "",
    val ratingSource: String = "" // "IMDb" | "TMDB" | "TVMaze"
)

data class SeasonMetadata(
    val imdbId: String = "",
    val seriesPlot: String = "",
    val seriesRating: String = "",
    val episodes: Map<Int, EpisodeMetadata> = emptyMap(),
    val episodesByAbs: Map<Int, EpisodeMetadata> = emptyMap()
)

data class SkipSegment(
    val type: String,
    val label: String,
    val startMs: Long,
    val endMs: Long
)
