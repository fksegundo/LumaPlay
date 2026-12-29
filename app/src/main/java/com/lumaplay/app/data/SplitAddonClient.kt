package com.lumaplay.app.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

internal class SplitAddonClient(
    private val vod: ContentClient,
    private val live: ContentClient
) : ContentClient by vod {
    override suspend fun authenticate(): Boolean = coroutineScope {
        val a = async { vod.authenticate() }
        val b = async { live.authenticate() }
        listOf(a, b).awaitAll().all { it }
    }

    override fun clearCache() {
        vod.clearCache()
        live.clearCache()
    }

    override suspend fun getLiveStreams() = live.getLiveStreams()
    override suspend fun getLiveCategories() = live.getLiveCategories()
    override suspend fun liveUrl(streamId: Int) = live.liveUrl(streamId)
}
