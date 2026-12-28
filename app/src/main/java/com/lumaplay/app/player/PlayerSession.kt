package com.lumaplay.app.player

import com.lumaplay.app.data.EpisodeItem
import com.lumaplay.app.data.LiveChannel
import com.lumaplay.app.data.SeriesDetail

/**
 * In-memory playback queue shared between MainActivity and PlayerActivity
 * to support instant Next/Prev Episode switching and Live TV zapping / Mini Channel Drawer
 * without exceeding Android Intent Binder limits.
 */
object PlayerSession {
    @Volatile
    var seriesDetail: SeriesDetail? = null

    @Volatile
    var episodes: List<EpisodeItem> = emptyList()

    @Volatile
    var currentEpisodeIndex: Int = -1

    @Volatile
    var liveChannels: List<LiveChannel> = emptyList()

    @Volatile
    var currentChannelIndex: Int = -1

    fun setSeriesQueue(detail: SeriesDetail, epId: String, season: String, epNum: Int) {
        seriesDetail = detail
        episodes = detail.allEpisodes
        currentEpisodeIndex = episodes.indexOfFirst {
            (epId.isNotBlank() && it.id == epId) || (it.season == season && it.episodeNum == epNum)
        }
    }

    fun setLiveQueue(channels: List<LiveChannel>, currentStreamId: Int) {
        liveChannels = channels
        currentChannelIndex = channels.indexOfFirst { it.streamId == currentStreamId }
    }

    fun clearSeriesQueue() {
        seriesDetail = null
        episodes = emptyList()
        currentEpisodeIndex = -1
    }
}
