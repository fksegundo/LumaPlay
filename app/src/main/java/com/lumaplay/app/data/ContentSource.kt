package com.lumaplay.app.data

import android.content.Context
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.security.MessageDigest

@Serializable
enum class SourceKind { XTREAM, M3U, ADDON, HYBRID }

@Serializable
data class SourceConfig(
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault val kind: SourceKind = SourceKind.XTREAM,
    val xtream: XtreamAccount = XtreamAccount(),
    val m3u: String = "",
    val manifest: String = "",
    val liveManifest: String = ""
) {
    val selectedKinds: Set<SourceKind>
        get() = when (kind) {
            SourceKind.HYBRID -> buildSet {
                if (xtream.isValid) add(SourceKind.XTREAM)
                if (m3u.isNotBlank()) add(SourceKind.M3U)
                if (manifest.isNotBlank() || liveManifest.isNotBlank()) add(SourceKind.ADDON)
            }
            else -> setOf(kind)
        }

    val isValid: Boolean
        get() = when (kind) {
            SourceKind.XTREAM -> xtream.isValid
            SourceKind.M3U -> m3u.isNotBlank()
            SourceKind.ADDON -> manifest.isNotBlank() || liveManifest.isNotBlank()
            SourceKind.HYBRID -> selectedKinds.size >= 2
        }

    val bucketSuffix: String
        get() {
            if (kind == SourceKind.XTREAM) return ""
            val digest = MessageDigest.getInstance("SHA-256")
                .digest((listOf(kind.name, m3u, manifest, liveManifest) + if (kind == SourceKind.HYBRID) listOf(xtream.normalizedServer(), xtream.username) else emptyList()).joinToString("\u0000").toByteArray(Charsets.UTF_8))
            return ":" + digest.joinToString("") { "%02x".format(it) }
        }
}

fun decodeSourceConfig(raw: String, json: Json = Json { ignoreUnknownKeys = true }): SourceConfig {
    val root = json.parseToJsonElement(raw).jsonObject
    return if ("kind" in root) json.decodeFromString<SourceConfig>(raw)
    else SourceConfig(xtream = json.decodeFromString<XtreamAccount>(raw))
}

private fun SourceConfig.createAddonClient(): ContentClient {
    val vod = manifest.takeIf { it.isNotBlank() }?.let { AddonClient(it, "") }
    val live = liveManifest.takeIf { it.isNotBlank() }?.let { AddonClient("", it) }
    return when {
        vod != null && live != null -> SplitAddonClient(vod, live)
        vod != null -> vod
        live != null -> live
        else -> AddonClient("", "")
    }
}

fun SourceConfig.createClient(context: Context): ContentClient = when (kind) {
    SourceKind.XTREAM -> XtreamClient(xtream, context.cacheDir)
    SourceKind.M3U -> M3uClient(m3u, context.applicationContext.contentResolver)
    SourceKind.ADDON -> createAddonClient()
    SourceKind.HYBRID -> CombinedContentClient(
        xtream = if (SourceKind.XTREAM in selectedKinds) XtreamClient(xtream, context.cacheDir) else null,
        addon = if (SourceKind.ADDON in selectedKinds) createAddonClient() else null,
        m3u = if (SourceKind.M3U in selectedKinds) M3uClient(m3u, context.applicationContext.contentResolver) else null
    )
}
