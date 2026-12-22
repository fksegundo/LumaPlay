package com.lumaplay.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

object TwitchResolver {

    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    suspend fun resolveHlsUrl(channel: String): String? = withContext(Dispatchers.IO) {
        val ch = channel.trim().lowercase().replace(Regex("[^a-z0-9_]"), "")
        if (ch.isBlank()) return@withContext null

        val bodyJson = """
            {"operationName":"PlaybackAccessToken_Template","query":"query PlaybackAccessToken_Template(${'$'}login: String!, ${'$'}isLive: Boolean!, ${'$'}vodID: ID!, ${'$'}isVod: Boolean!, ${'$'}playerType: String!) { streamPlaybackAccessToken(channelName: ${'$'}login, params: {platform: \"web\", playerBackend: \"mediaplayer\", playerType: ${'$'}playerType}) @include(if: ${'$'}isLive) { value signature } }","variables":{"isLive":true,"login":"$ch","isVod":false,"vodID":"","playerType":"site"}}
        """.trimIndent()

        val req = Request.Builder()
            .url("https://gql.twitch.tv/gql")
            .header("Client-ID", "kimne78kx3ncx6brgo4mv6wki5h1ko")
            .post(bodyJson.toRequestBody("application/json".toMediaType()))
            .build()

        val respBody = runCatching {
            http.newCall(req).execute().use { if (it.isSuccessful) it.body?.string() else null }
        }.getOrNull() ?: return@withContext null

        val tokObj = runCatching {
            json.parseToJsonElement(respBody).jsonObject["data"]?.jsonObject
                ?.get("streamPlaybackAccessToken")?.jsonObject
        }.getOrNull() ?: return@withContext null

        val token = tokObj["value"]?.jsonPrimitive?.contentOrNull ?: return@withContext null
        val sig = tokObj["signature"]?.jsonPrimitive?.contentOrNull ?: return@withContext null

        "https://usher.ttvnw.net/api/channel/hls/$ch.m3u8?allow_source=true&allow_audio_only=true&fast_bread=true&player_backend=mediaplayer&p=987654&sig=${URLEncoder.encode(sig, "UTF-8")}&token=${URLEncoder.encode(token, "UTF-8")}"
    }
}
