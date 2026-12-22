package com.lumaplay.app.player

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.lumaplay.app.data.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {

    private var exoPlayer: ExoPlayer? = null
    private lateinit var store: ProfileStore

    companion object {
        const val EXTRA_TYPE = "type" // live | vod | series | twitch
        const val EXTRA_URL = "url"
        const val EXTRA_TITLE = "title"
        const val EXTRA_SUBTITLE = "subtitle"
        const val EXTRA_RESUME_SEC = "resume_sec"
        const val EXTRA_PROFILE_ID = "profile_id"
        const val EXTRA_ITEM_ID = "item_id"
        const val EXTRA_POSTER = "poster"
        const val EXTRA_EXT = "ext"
        const val EXTRA_SEASON = "season"
        const val EXTRA_EP_NUM = "ep_num"
        const val EXTRA_ABS_NUM = "abs_num"
        const val EXTRA_EP_ID = "ep_id"
        const val EXTRA_EP_TITLE = "ep_title"
        const val EXTRA_IMDB_ID = "imdb_id"

        fun createIntent(
            context: Context,
            type: String,
            url: String,
            title: String,
            subtitle: String = "",
            resumeSec: Long = 0L,
            profileId: String = "",
            itemId: String = "",
            poster: String = "",
            ext: String = "mp4",
            season: String = "1",
            epNum: Int = 1,
            absNum: Int = 0,
            epId: String = "",
            epTitle: String = "",
            imdbId: String = ""
        ): Intent = Intent(context, PlayerActivity::class.java).apply {
            putExtra(EXTRA_TYPE, type)
            putExtra(EXTRA_URL, url)
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_SUBTITLE, subtitle)
            putExtra(EXTRA_RESUME_SEC, resumeSec)
            putExtra(EXTRA_PROFILE_ID, profileId)
            putExtra(EXTRA_ITEM_ID, itemId)
            putExtra(EXTRA_POSTER, poster)
            putExtra(EXTRA_EXT, ext)
            putExtra(EXTRA_SEASON, season)
            putExtra(EXTRA_EP_NUM, epNum)
            putExtra(EXTRA_ABS_NUM, absNum)
            putExtra(EXTRA_EP_ID, epId)
            putExtra(EXTRA_EP_TITLE, epTitle)
            putExtra(EXTRA_IMDB_ID, imdbId)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()

        store = ProfileStore(this)
        val type = intent.getStringExtra(EXTRA_TYPE) ?: "vod"
        val url = intent.getStringExtra(EXTRA_URL) ?: ""
        val title = intent.getStringExtra(EXTRA_TITLE) ?: ""
        val subtitle = intent.getStringExtra(EXTRA_SUBTITLE) ?: ""
        val resumeSec = intent.getLongExtra(EXTRA_RESUME_SEC, 0L)
        val profileId = intent.getStringExtra(EXTRA_PROFILE_ID) ?: ""
        val itemId = intent.getStringExtra(EXTRA_ITEM_ID) ?: ""
        val poster = intent.getStringExtra(EXTRA_POSTER) ?: ""
        val ext = intent.getStringExtra(EXTRA_EXT) ?: "mp4"
        val season = intent.getStringExtra(EXTRA_SEASON) ?: "1"
        val epNum = intent.getIntExtra(EXTRA_EP_NUM, 1)
        val absNum = intent.getIntExtra(EXTRA_ABS_NUM, 0)
        val epId = intent.getStringExtra(EXTRA_EP_ID) ?: ""
        val epTitle = intent.getStringExtra(EXTRA_EP_TITLE) ?: ""
        val imdbId = intent.getStringExtra(EXTRA_IMDB_ID) ?: ""

        val trackSelector = DefaultTrackSelector(this)
        val loadControl = buildLoadControl(store.state.bufferMode)
        val player = ExoPlayer.Builder(this)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .build()
        exoPlayer = player

        player.setMediaItem(MediaItem.fromUri(url))
        player.prepare()
        if (resumeSec > 5 && type != "live" && type != "twitch") {
            player.seekTo(resumeSec * 1000L)
        }
        player.playWhenReady = true

        setContent {
            var resBadge by remember { mutableStateOf("") }
            var aspectMode by remember { mutableStateOf(store.state.aspectMode) }
            var showOptions by remember { mutableStateOf(false) }
            var showCastDialog by remember { mutableStateOf(false) }
            var castDevices by remember { mutableStateOf<List<DlnaDevice>>(emptyList()) }
            var scanningCast by remember { mutableStateOf(false) }
            var activeCastDevice by remember { mutableStateOf<DlnaDevice?>(null) }
            var castStatusMsg by remember { mutableStateOf<String?>(null) }
            var skipSegments by remember { mutableStateOf<List<SkipSegment>>(emptyList()) }
            var activeSkip by remember { mutableStateOf<SkipSegment?>(null) }
            var tracksSnapshot by remember { mutableStateOf(Tracks.EMPTY) }
            val scope = rememberCoroutineScope()

            // Listen to video size (4K CinemaScope aware) and tracks
            DisposableEffect(player) {
                val listener = object : Player.Listener {
                    override fun onVideoSizeChanged(videoSize: VideoSize) {
                        val w = videoSize.width
                        val h = videoSize.height
                        resBadge = when {
                            w >= 3200 || h >= 2000 -> "4K UHD"
                            w >= 2400 || h >= 1400 -> "1440p QHD"
                            w >= 1700 || h >= 1000 -> "1080p FHD"
                            w >= 1100 || h >= 700 -> "720p HD"
                            h > 0 -> "${h}p"
                            else -> ""
                        }
                    }

                    override fun onTracksChanged(tracks: Tracks) {
                        tracksSnapshot = tracks
                    }
                }
                player.addListener(listener)
                onDispose { player.removeListener(listener) }
            }

            // Fetch Skip Intro timestamps for series
            LaunchedEffect(type, title, season, epNum, absNum) {
                if (type == "series") {
                    skipSegments = SkipIntroService.getSegments(title, season, epNum, absNum, imdbId)
                }
            }

            // Periodic progress save & Skip Intro check
            LaunchedEffect(player, skipSegments) {
                var tick = 0
                while (true) {
                    delay(1000)
                    val posMs = player.currentPosition
                    val durMs = player.duration.coerceAtLeast(0L)
                    activeSkip = skipSegments.firstOrNull { posMs in it.startMs..(it.endMs - 1500) }
                    tick++
                    if (tick % 10 == 0 && profileId.isNotBlank() && durMs > 10_000) {
                        saveProgressNow(profileId, type, itemId, title, poster, ext, season, epNum, absNum, epId, epTitle, posMs / 1000, durMs / 1000)
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            ) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            this.player = player
                            useController = true
                            controllerAutoShow = true
                            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                        }
                    },
                    update = { view ->
                        view.resizeMode = when (aspectMode) {
                            "zoom" -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                            "fill" -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )

                // Top-left Title + Resolution badge + Top-right Options button
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "←",
                            color = Color.White,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .background(Color(0xAA090C12), RoundedCornerShape(10.dp))
                                .clickable { finish() }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                                if (resBadge.isNotEmpty()) {
                                    Text(
                                        text = resBadge,
                                        color = Color(0xFF38BDF8),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        modifier = Modifier
                                            .background(Color(0xCC0F172A), RoundedCornerShape(6.dp))
                                            .padding(horizontal = 8.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            if (subtitle.isNotBlank()) {
                                Text(subtitle, color = Color(0xFFCBD5E1), fontSize = 13.sp)
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                showCastDialog = true
                                scanningCast = true
                                castStatusMsg = null
                                scope.launch {
                                    castDevices = DlnaCaster.discoverDevices()
                                    scanningCast = false
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (activeCastDevice != null) Color(0xFF0EA5E9) else Color(0xCC1E293B)
                            )
                        ) {
                            Text("📺 Transmitir", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                        Button(
                            onClick = { showOptions = true },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xCC1E293B))
                        ) {
                            Text("⚙ Opções", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                // Skip Intro / Recap / Outro button (Netflix style)
                activeSkip?.let { seg ->
                    Button(
                        onClick = {
                            player.seekTo(seg.endMs)
                            activeSkip = null
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF090C12)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 28.dp, bottom = 92.dp)
                            .border(2.dp, Color(0xFF38BDF8), RoundedCornerShape(12.dp))
                    ) {
                        Text("⏭ ${seg.label}", fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                    }
                }

                // Cast / Screen Mirroring Dialog (DLNA TVs + Android Smart View / Cast)
                if (showCastDialog) {
                    AlertDialog(
                        onDismissRequest = { showCastDialog = false },
                        containerColor = Color(0xFF121722),
                        title = { Text("Transmitir / Espelhar para TV", color = Color.White, fontWeight = FontWeight.ExtraBold) },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                activeCastDevice?.let { dev ->
                                    Text("Transmitindo para: ${dev.friendlyName}", color = Color(0xFF38BDF8), fontWeight = FontWeight.Bold)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(onClick = { scope.launch { DlnaCaster.play(dev) } }) { Text("▶") }
                                        Button(onClick = { scope.launch { DlnaCaster.pause(dev) } }) { Text("⏸") }
                                        OutlinedButton(onClick = {
                                            scope.launch {
                                                DlnaCaster.stop(dev)
                                                activeCastDevice = null
                                            }
                                        }) { Text("Parar", color = Color(0xFFEF4444)) }
                                    }
                                }

                                if (scanningCast) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = Color(0xFF38BDF8))
                                        Text("Procurando TVs na Wi-Fi (DLNA)...", color = Color(0xFF94A3B8))
                                    }
                                } else if (castDevices.isEmpty()) {
                                    Text("Nenhuma TV DLNA encontrada automaticamente.", color = Color(0xFF94A3B8), fontSize = 13.sp)
                                } else {
                                    Text("TVs encontradas na rede:", color = Color(0xFF94A3B8), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                    castDevices.forEach { dev ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(Color(0xFF181F2E), RoundedCornerShape(10.dp))
                                                .clickable {
                                                    castStatusMsg = "Enviando para ${dev.friendlyName}..."
                                                    scope.launch {
                                                        val ok = DlnaCaster.castMedia(dev, url, title)
                                                        if (ok) {
                                                            activeCastDevice = dev
                                                            player.pause()
                                                            castStatusMsg = "Reproduzindo em ${dev.friendlyName}!"
                                                        } else {
                                                            castStatusMsg = "TV recusou o stream direto. Tente Espelhar Tela abaixo."
                                                        }
                                                    }
                                                }
                                                .padding(12.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column {
                                                Text(dev.friendlyName, color = Color.White, fontWeight = FontWeight.Bold)
                                                Text(dev.host, color = Color(0xFF94A3B8), fontSize = 12.sp)
                                            }
                                            Text("Transmitir ▶", color = Color(0xFF38BDF8), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                        }
                                    }
                                }

                                castStatusMsg?.let { Text(it, color = Color(0xFF38BDF8), fontSize = 13.sp) }

                                HorizontalDivider(color = Color(0xFF253045))
                                Button(
                                    onClick = {
                                        showCastDialog = false
                                        runCatching {
                                            startActivity(Intent(Settings.ACTION_CAST_SETTINGS))
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Espelhar Tela (Smart View / Cast)", fontWeight = FontWeight.Bold)
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { showCastDialog = false }) { Text("Fechar", color = Color(0xFF38BDF8)) }
                        }
                    )
                }

                // Consolidated Player Options Drawer (Audio / Subtitles / Aspect Ratio)
                if (showOptions) {
                    PlayerOptionsOverlay(
                        tracks = tracksSnapshot,
                        aspectMode = aspectMode,
                        onSelectAspect = { mode ->
                            aspectMode = mode
                            store.setAspectMode(mode)
                        },
                        onSelectAudio = { group, trackIndex ->
                            player.trackSelectionParameters = player.trackSelectionParameters
                                .buildUpon()
                                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, trackIndex))
                                .build()
                        },
                        onSelectSubtitle = { group, trackIndex ->
                            val builder = player.trackSelectionParameters.buildUpon()
                            if (group == null) {
                                builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                            } else {
                                builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, trackIndex))
                            }
                            player.trackSelectionParameters = builder.build()
                        },
                        onDismiss = { showOptions = false }
                    )
                }
            }
        }
    }

    private fun buildLoadControl(mode: String): DefaultLoadControl {
        return when (mode) {
            "low" -> DefaultLoadControl.Builder()
                .setBufferDurationsMs(1500, 6000, 800, 1500)
                .build()
            "high" -> DefaultLoadControl.Builder()
                .setBufferDurationsMs(35000, 75000, 3000, 6000)
                .build()
            else -> DefaultLoadControl.Builder()
                .setBufferDurationsMs(15000, 30000, 2000, 4000)
                .build()
        }
    }

    private fun saveProgressNow(
        profileId: String, type: String, itemId: String, title: String, poster: String,
        ext: String, season: String, epNum: Int, absNum: Int, epId: String, epTitle: String,
        posSec: Long, durSec: Long
    ) {
        if (type == "vod") {
            store.saveVodProgress(profileId, VodItem(itemId.toIntOrNull() ?: 0, title, poster, "", ext), posSec, durSec)
        } else if (type == "series") {
            store.saveSeriesProgress(
                profileId,
                SeriesItem(itemId.toIntOrNull() ?: 0, title, poster),
                EpisodeItem(epId, season, epNum, absNum, epTitle, ext),
                posSec, durSec
            )
        }
    }

    override fun onStop() {
        super.onStop()
        exoPlayer?.let { p ->
            val profileId = intent.getStringExtra(EXTRA_PROFILE_ID) ?: ""
            val type = intent.getStringExtra(EXTRA_TYPE) ?: "vod"
            if (profileId.isNotBlank() && p.duration > 10_000) {
                saveProgressNow(
                    profileId, type,
                    intent.getStringExtra(EXTRA_ITEM_ID) ?: "",
                    intent.getStringExtra(EXTRA_TITLE) ?: "",
                    intent.getStringExtra(EXTRA_POSTER) ?: "",
                    intent.getStringExtra(EXTRA_EXT) ?: "mp4",
                    intent.getStringExtra(EXTRA_SEASON) ?: "1",
                    intent.getIntExtra(EXTRA_EP_NUM, 1),
                    intent.getIntExtra(EXTRA_ABS_NUM, 0),
                    intent.getStringExtra(EXTRA_EP_ID) ?: "",
                    intent.getStringExtra(EXTRA_EP_TITLE) ?: "",
                    p.currentPosition / 1000, p.duration / 1000
                )
            }
            p.pause()
        }
    }

    override fun onDestroy() {
        exoPlayer?.release()
        exoPlayer = null
        super.onDestroy()
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }
}

@Composable
private fun PlayerOptionsOverlay(
    tracks: Tracks,
    aspectMode: String,
    onSelectAspect: (String) -> Unit,
    onSelectAudio: (Tracks.Group, Int) -> Unit,
    onSelectSubtitle: (Tracks.Group?, Int) -> Unit,
    onDismiss: () -> Unit
) {
    val audioOptions = remember(tracks) {
        tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.flatMap { g ->
            (0 until g.length).map { i ->
                val fmt = g.getTrackFormat(i)
                val label = listOfNotNull(fmt.label, fmt.language?.uppercase()).distinct().joinToString(" • ").ifBlank { "Áudio ${i + 1}" }
                Triple(g, i, label to g.isTrackSelected(i))
            }
        }
    }
    val subOptions = remember(tracks) {
        tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }.flatMap { g ->
            (0 until g.length).map { i ->
                val fmt = g.getTrackFormat(i)
                val label = listOfNotNull(fmt.label, fmt.language?.uppercase()).distinct().joinToString(" • ").ifBlank { "Legenda ${i + 1}" }
                Triple(g, i, label to g.isTrackSelected(i))
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x99000000))
            .clickable { onDismiss() }
    ) {
        Surface(
            color = Color(0xF2121722),
            shape = RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp),
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(340.dp)
                .clickable(enabled = false) {}
        ) {
            LazyColumn(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Opções do Player", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 19.sp)
                        TextButton(onClick = onDismiss) { Text("Fechar", color = Color(0xFF38BDF8)) }
                    }
                }
                item {
                    Text("Proporção de Tela", color = Color(0xFF94A3B8), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                        listOf("fit" to "Ajustar", "zoom" to "Preencher", "fill" to "Esticar").forEach { (id, lbl) ->
                            FilterChip(
                                selected = aspectMode == id,
                                onClick = { onSelectAspect(id) },
                                label = { Text(lbl) }
                            )
                        }
                    }
                }
                if (audioOptions.size > 1) {
                    item { Text("Faixas de Áudio", color = Color(0xFF94A3B8), fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp)) }
                    items(audioOptions) { (g, idx, pair) ->
                        val (lbl, active) = pair
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (active) Color(0x3338BDF8) else Color(0xFF181F2E), RoundedCornerShape(10.dp))
                                .clickable { onSelectAudio(g, idx); onDismiss() }
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(lbl, color = Color.White, fontWeight = FontWeight.SemiBold)
                            if (active) Text("✓", color = Color(0xFF38BDF8), fontWeight = FontWeight.Bold)
                        }
                    }
                }
                if (subOptions.isNotEmpty()) {
                    item { Text("Legendas", color = Color(0xFF94A3B8), fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp)) }
                    item {
                        val anyActive = subOptions.any { it.third.second }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (!anyActive) Color(0x3338BDF8) else Color(0xFF181F2E), RoundedCornerShape(10.dp))
                                .clickable { onSelectSubtitle(null, 0); onDismiss() }
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Desativadas", color = Color.White, fontWeight = FontWeight.SemiBold)
                            if (!anyActive) Text("✓", color = Color(0xFF38BDF8), fontWeight = FontWeight.Bold)
                        }
                    }
                    items(subOptions) { (g, idx, pair) ->
                        val (lbl, active) = pair
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (active) Color(0x3338BDF8) else Color(0xFF181F2E), RoundedCornerShape(10.dp))
                                .clickable { onSelectSubtitle(g, idx); onDismiss() }
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(lbl, color = Color.White, fontWeight = FontWeight.SemiBold)
                            if (active) Text("✓", color = Color(0xFF38BDF8), fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}
