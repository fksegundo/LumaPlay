package com.lumaplay.app.data

import android.content.Context
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

class ProfileStore(context: Context) {

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }
    private val accountFile = File(context.filesDir, "lumaplay_account.json")
    private val stateFile = File(context.filesDir, "lumaplay_state.json")

    var state: AppState = loadState()
        private set

    var source: SourceConfig = loadSource()
        private set

    private fun loadSource(): SourceConfig = runCatching {
        decodeSourceConfig(accountFile.readText(), json)
    }.getOrDefault(SourceConfig())

    fun saveSource(config: SourceConfig) {
        accountFile.writeText(json.encodeToString(config))
        source = config
    }

    private fun loadState(): AppState = runCatching {
        if (stateFile.exists()) json.decodeFromString<AppState>(stateFile.readText())
        else AppState()
    }.getOrDefault(AppState())

    fun reload() {
        state = loadState()
        source = loadSource()
    }

    private fun persist(newState: AppState) {
        state = newState
        runCatching { stateFile.writeText(json.encodeToString(newState)) }
    }

    fun createProfile(name: String, colorHex: String, isKids: Boolean): UserProfile {
        val prof = UserProfile(
            id = "p_${UUID.randomUUID().toString().take(8)}",
            name = name.trim().take(24),
            colorHex = colorHex,
            isKids = isKids,
            kidsAllowlist = if (isKids) KidsFilter.DEFAULT_ALLOWLIST else emptyList()
        )
        persist(
            state.copy(
                profiles = state.profiles + prof,
                profileData = state.profileData + (prof.id to ProfileData())
            )
        )
        return prof
    }

    fun deleteProfile(profileId: String) {
        persist(
            state.copy(
                profiles = state.profiles.filterNot { it.id == profileId },
                profileData = state.profileData.filterKeys { it != profileId && !it.startsWith("$profileId:") }
            )
        )
    }

    fun updateKidsAllowlist(profileId: String, newList: List<String>) {
        val updated = state.profiles.map {
            if (it.id == profileId) it.copy(kidsAllowlist = newList) else it
        }
        persist(state.copy(profiles = updated))
    }

    private fun bucketKey(profileId: String) = profileId + source.bucketSuffix

    fun dataFor(profileId: String): ProfileData {
        val scoped = state.profileData[bucketKey(profileId)] ?: ProfileData()
        return scoped.copy(streamers = state.profileData[profileId]?.streamers.orEmpty())
    }

    private fun updateBucket(profileId: String, transform: (ProfileData) -> ProfileData) {
        updateBucketKey(bucketKey(profileId), transform)
    }

    private fun updateUnscopedBucket(profileId: String, transform: (ProfileData) -> ProfileData) {
        updateBucketKey(profileId, transform)
    }

    private fun updateBucketKey(key: String, transform: (ProfileData) -> ProfileData) {
        val cur = state.profileData[key] ?: ProfileData()
        persist(state.copy(profileData = state.profileData + (key to transform(cur))))
    }

    fun setEpisodeVersion(profileId: String, seriesId: String, pref: EpisodeVersionPreference?) {
        if (seriesId.isBlank() || seriesId == "0") return
        updateBucket(profileId) { data ->
            data.copy(
                episodeVersions = if (pref == null) data.episodeVersions - seriesId
                else data.episodeVersions + (seriesId to pref)
            )
        }
    }

    fun toggleFavChannel(profileId: String, ch: LiveChannel): Boolean {
        var added = false
        updateBucket(profileId) { b ->
            val exists = b.favChannels.any { it.streamId == ch.streamId }
            added = !exists
            val next = if (exists) b.favChannels.filterNot { it.streamId == ch.streamId } else listOf(ch) + b.favChannels
            b.copy(favChannels = next)
        }
        return added
    }

    fun toggleFavVod(profileId: String, vod: VodItem): Boolean {
        var added = false
        updateBucket(profileId) { b ->
            val exists = b.favVods.any { it.streamId == vod.streamId }
            added = !exists
            val next = if (exists) b.favVods.filterNot { it.streamId == vod.streamId } else listOf(vod) + b.favVods
            b.copy(favVods = next)
        }
        return added
    }

    fun toggleFavSeries(profileId: String, series: SeriesItem): Boolean {
        var added = false
        updateBucket(profileId) { b ->
            val exists = b.favSeries.any { it.seriesId == series.seriesId }
            added = !exists
            val next = if (exists) b.favSeries.filterNot { it.seriesId == series.seriesId } else listOf(series) + b.favSeries
            b.copy(favSeries = next)
        }
        return added
    }

    fun saveVodProgress(profileId: String, vod: VodItem, posSec: Long, durSec: Long) {
        if (durSec < 30) return
        val entryId = "vod:${vod.streamId}"
        val ratio = posSec.toDouble() / durSec.toDouble()
        updateBucket(profileId) { b ->
            val filtered = b.continueWatching.filterNot { it.entryId == entryId }
            val next = if (ratio < 0.93 && posSec > 10) {
                listOf(
                    ContinueEntry(
                        entryId = entryId, type = "vod", id = vod.streamId.toString(),
                        name = vod.name, poster = vod.streamIcon, ext = vod.containerExtension,
                        positionSec = posSec, durationSec = durSec, updatedAt = System.currentTimeMillis()
                    )
                ) + filtered
            } else filtered
            b.copy(continueWatching = next.take(30))
        }
    }

    fun saveSeriesProgress(profileId: String, series: SeriesItem, ep: EpisodeItem, posSec: Long, durSec: Long) {
        val ratio = if (durSec > 10) posSec.toDouble() / durSec.toDouble() else 0.0
        val completed = ratio >= 0.9
        val entryId = "series:${series.seriesId}"
        updateBucket(profileId) { b ->
            val epProg = EpisodeProgress(ep.id, posSec, durSec, completed)
            val filtered = b.continueWatching.filterNot { it.entryId == entryId }
            val next = listOf(
                ContinueEntry(
                    entryId = entryId, type = "series", id = series.seriesId.toString(),
                    name = series.name, poster = series.cover, ext = ep.ext,
                    season = ep.season, episodeNum = ep.episodeNum, absNum = ep.absNum,
                    episodeId = ep.id, episodeTitle = ep.title,
                    positionSec = posSec, durationSec = durSec, completed = completed,
                    updatedAt = System.currentTimeMillis()
                )
            ) + filtered
            b.copy(
                continueWatching = next.take(30),
                episodeProgress = b.episodeProgress + (ep.id to epProg)
            )
        }
    }

    fun removeFromContinueWatching(profileId: String, entryId: String) {
        updateBucket(profileId) { b ->
            b.copy(continueWatching = b.continueWatching.filterNot { it.entryId == entryId })
        }
    }

    fun addStreamer(profileId: String, platform: String, channel: String) {
        val clean = channel.trim().lowercase().replace(Regex("[^a-z0-9_-]"), "")
        if (clean.isBlank()) return
        updateUnscopedBucket(profileId) { b ->
            if (b.streamers.any { it.platform == platform && it.channel == clean }) b
            else b.copy(streamers = listOf(StreamerItem(platform, clean, clean)) + b.streamers)
        }
    }

    fun removeStreamer(profileId: String, platform: String, channel: String) {
        updateUnscopedBucket(profileId) { b ->
            b.copy(streamers = b.streamers.filterNot { it.platform == platform && it.channel == channel })
        }
    }

    fun setBufferMode(mode: String) {
        if (mode in listOf("low", "balanced", "high")) persist(state.copy(bufferMode = mode))
    }

    fun setAspectMode(mode: String) {
        if (mode in listOf("fit", "zoom", "fill")) persist(state.copy(aspectMode = mode))
    }

    fun setEnableLiveStreaming(enabled: Boolean) {
        persist(state.copy(enableLiveStreaming = enabled))
    }

    fun setMetadataKeys(tmdbKey: String, omdbKey: String) {
        persist(state.copy(tmdbApiKey = tmdbKey.trim(), omdbApiKey = omdbKey.trim()))
    }

    fun setPreferredAudioLang(lang: String) {
        persist(state.copy(preferredAudioLang = lang.trim().lowercase()))
    }

    fun setPreferredSubtitleLang(lang: String) {
        persist(state.copy(preferredSubtitleLang = lang.trim().lowercase()))
    }
}
