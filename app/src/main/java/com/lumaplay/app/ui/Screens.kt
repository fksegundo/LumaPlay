package com.lumaplay.app.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.lumaplay.app.data.*
import com.lumaplay.app.player.KickEmbedActivity
import com.lumaplay.app.player.PlayerActivity
import com.lumaplay.app.player.PlayerSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LumaPlayRoot(store: ProfileStore, client: XtreamClient) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val isCompact = LocalConfiguration.current.screenWidthDp < 600
    val downloadManager = remember { OfflineDownloadManager(ctx) }

    var account by remember { mutableStateOf(store.account) }
    var appState by remember { mutableStateOf(store.state) }
    var activeProfile by remember { mutableStateOf<UserProfile?>(null) }
    var activeTab by remember { mutableStateOf("ondemand") } // ondemand | live | streaming | downloads | search | settings
    var onDemandSub by remember { mutableStateOf("all") }    // all | vod | series
    var selectedSeries by remember { mutableStateOf<SeriesItem?>(null) }
    var selectedVod by remember { mutableStateOf<VodItem?>(null) }
    var snackMsg by remember { mutableStateOf<String?>(null) }
    var isOnline by remember { mutableStateOf(OfflineDownloadManager.isOnline(ctx)) }
    var downloadVersion by remember { mutableIntStateOf(0) }
    var lastBackPressAt by remember { mutableLongStateOf(0L) }

    fun refreshState() {
        appState = store.state
        activeProfile?.let { cur ->
            activeProfile = appState.profiles.find { it.id == cur.id }
        }
    }

    // Reload ProfileStore whenever returning from PlayerActivity so Continue Watching updates immediately
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                store.reload()
                refreshState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 1. Account Login Screen (standalone)
    if (!account.isValid) {
        AccountSetupScreen(
            initial = account,
            onConnected = { acc ->
                store.saveAccount(acc)
                client.updateAccount(acc)
                account = acc
            }
        )
        return
    }

    // 2. Profile Selector Screen ("Quem está assistindo?") — Always First!
    if (activeProfile == null) {
        ProfileSelectorScreen(
            profiles = appState.profiles,
            onSelect = { prof ->
                isOnline = OfflineDownloadManager.isOnline(ctx)
                activeProfile = prof
                activeTab = if (!isOnline) "downloads" else "ondemand"
            },
            onCreate = { name, color, isKids ->
                isOnline = OfflineDownloadManager.isOnline(ctx)
                val created = store.createProfile(name, color, isKids)
                refreshState()
                activeProfile = created
                activeTab = if (!isOnline) "downloads" else "ondemand"
            },
            onDelete = { pid ->
                store.deleteProfile(pid)
                refreshState()
            }
        )
        return
    }

    val prof = activeProfile!!
    val profData = appState.profileData[prof.id] ?: ProfileData()
    val inDetail = selectedSeries != null || selectedVod != null

    // Hierarchical Back navigation + double-press Back to exit at root
    BackHandler(enabled = true) {
        when {
            selectedSeries != null -> selectedSeries = null
            selectedVod != null -> selectedVod = null
            activeTab == "ondemand" && onDemandSub != "all" -> onDemandSub = "all"
            activeTab != "ondemand" -> activeTab = "ondemand"
            else -> {
                val now = System.currentTimeMillis()
                if (now - lastBackPressAt < 2500L) {
                    (ctx as? Activity)?.finish()
                } else {
                    lastBackPressAt = now
                    snackMsg = "Pressione Voltar novamente para sair"
                }
            }
        }
    }

    // 3. Adaptive Shell: Mobile Portrait (1-line Top Bar + Bottom Nav) vs Landscape/Tablet/TV (1-line Top Bar)
    Scaffold(
        containerColor = LumaColors.Bg,
        topBar = {
            if (!inDetail) {
                AdaptiveTopBar(
                    profile = prof,
                    activeTab = activeTab,
                    isCompact = isCompact,
                    showStreaming = appState.enableLiveStreaming && !prof.isKids,
                    onTab = {
                        selectedSeries = null
                        selectedVod = null
                        activeTab = it
                    },
                    onSwitchProfile = {
                        selectedSeries = null
                        selectedVod = null
                        activeProfile = null
                    }
                )
            }
        },
        bottomBar = {
            if (isCompact && !inDetail) {
                MobileBottomBar(
                    profile = prof,
                    activeTab = activeTab,
                    showStreaming = appState.enableLiveStreaming && !prof.isKids,
                    onTab = {
                        selectedSeries = null
                        selectedVod = null
                        activeTab = it
                    }
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color(0xFF0E1628), LumaColors.Bg, Color(0xFF05070C))
                    )
                )
                .padding(innerPadding)
        ) {
            when {
                selectedSeries != null -> SeriesDetailScreen(
                    series = selectedSeries!!,
                    profData = profData,
                    isCompact = isCompact,
                    client = client,
                    tmdbKey = appState.tmdbApiKey,
                    omdbKey = appState.omdbApiKey,
                    downloadManager = downloadManager,
                    downloadVersion = downloadVersion,
                    onDownloadChanged = { downloadVersion++ },
                    onSnack = { snackMsg = it },
                    onBack = { selectedSeries = null },
                    onToggleFav = {
                        store.toggleFavSeries(prof.id, selectedSeries!!)
                        refreshState()
                    },
                    onPlayEpisode = { detail, ep, resumeSec ->
                        PlayerSession.setSeriesQueue(detail, ep.id, ep.season, ep.episodeNum)
                        val absTxt = if (ep.absNum > 0) " (Ep. #${ep.absNum})" else ""
                        val localUri = downloadManager.getLocalFileUriIfReady("ep_${ep.id}")
                        ctx.startActivity(
                            PlayerActivity.createIntent(
                                context = ctx,
                                type = "series",
                                url = localUri ?: client.episodeUrl(ep.id, ep.ext),
                                title = detail.series.name,
                                subtitle = "T${ep.season}E${ep.episodeNum}$absTxt — ${ep.title}" + (if (localUri != null) " • Offline" else ""),
                                resumeSec = resumeSec,
                                profileId = prof.id,
                                itemId = detail.series.seriesId.toString(),
                                poster = detail.series.cover,
                                ext = ep.ext,
                                season = ep.season,
                                epNum = ep.episodeNum,
                                absNum = ep.absNum,
                                epId = ep.id,
                                epTitle = ep.title,
                                imdbId = detail.imdbId
                            )
                        )
                    }
                )
                selectedVod != null -> VodDetailScreen(
                    vod = selectedVod!!,
                    profData = profData,
                    isCompact = isCompact,
                    vodUrl = client.vodUrl(selectedVod!!.streamId, selectedVod!!.containerExtension),
                    downloadManager = downloadManager,
                    downloadVersion = downloadVersion,
                    onDownloadChanged = { downloadVersion++ },
                    onSnack = { snackMsg = it },
                    onBack = { selectedVod = null },
                    onToggleFav = {
                        store.toggleFavVod(prof.id, selectedVod!!)
                        refreshState()
                    },
                    onPlay = { resumeSec ->
                        val v = selectedVod!!
                        val localUri = downloadManager.getLocalFileUriIfReady("vod_${v.streamId}")
                        ctx.startActivity(
                            PlayerActivity.createIntent(
                                context = ctx,
                                type = "vod",
                                url = localUri ?: client.vodUrl(v.streamId, v.containerExtension),
                                title = v.name,
                                subtitle = if (localUri != null) "Filme • Offline" else "Filme VOD",
                                resumeSec = resumeSec,
                                profileId = prof.id,
                                itemId = v.streamId.toString(),
                                poster = v.streamIcon,
                                ext = v.containerExtension
                            )
                        )
                    }
                )
                activeTab == "ondemand" -> OnDemandScreen(
                    profile = prof,
                    profData = profData,
                    subTab = onDemandSub,
                    isCompact = isCompact,
                    onSubTab = { onDemandSub = it },
                    client = client,
                    onOpenVod = { selectedVod = it },
                    onOpenSeries = { selectedSeries = it },
                    onResumeContinue = { entry ->
                        if (entry.type == "vod") {
                            val localUri = downloadManager.getLocalFileUriIfReady("vod_${entry.id}")
                            ctx.startActivity(
                                PlayerActivity.createIntent(
                                    context = ctx, type = "vod",
                                    url = localUri ?: client.vodUrl(entry.id.toIntOrNull() ?: 0, entry.ext),
                                    title = entry.name,
                                    subtitle = if (localUri != null) "Filme • Offline" else "Filme VOD",
                                    resumeSec = entry.positionSec, profileId = prof.id,
                                    itemId = entry.id, poster = entry.poster, ext = entry.ext
                                )
                            )
                        } else {
                            val isFinished = entry.completed || (entry.durationSec > 10 && entry.positionSec.toDouble() / entry.durationSec.toDouble() >= 0.9)
                            if (!isFinished && entry.episodeId.isNotBlank()) {
                                PlayerSession.clearSeriesQueue()
                                val absTxt = if (entry.absNum > 0) " (Ep. #${entry.absNum})" else ""
                                val localUri = downloadManager.getLocalFileUriIfReady("ep_${entry.episodeId}")
                                val epTitlePart = if (entry.episodeTitle.isNotBlank()) " — ${entry.episodeTitle}" else ""
                                ctx.startActivity(
                                    PlayerActivity.createIntent(
                                        context = ctx,
                                        type = "series",
                                        url = localUri ?: client.episodeUrl(entry.episodeId, entry.ext),
                                        title = entry.name,
                                        subtitle = "T${entry.season}E${entry.episodeNum}$absTxt$epTitlePart" + (if (localUri != null) " • Offline" else ""),
                                        resumeSec = entry.positionSec,
                                        profileId = prof.id,
                                        itemId = entry.id,
                                        poster = entry.poster,
                                        ext = entry.ext,
                                        season = entry.season,
                                        epNum = entry.episodeNum,
                                        absNum = entry.absNum,
                                        epId = entry.episodeId,
                                        epTitle = entry.episodeTitle
                                    )
                                )
                            } else {
                                val seriesItem = SeriesItem(entry.id.toIntOrNull() ?: 0, entry.name, entry.poster)
                                scope.launch {
                                    snackMsg = "Carregando próximo episódio..."
                                    val detail = runCatching { client.getSeriesDetail(seriesItem) }.getOrNull()
                                    val allEps = detail?.allEpisodes.orEmpty()
                                    val curIdx = allEps.indexOfFirst {
                                        (entry.episodeId.isNotBlank() && it.id == entry.episodeId) ||
                                            (it.season == entry.season && it.episodeNum == entry.episodeNum)
                                    }
                                    val nextEp = if (curIdx >= 0 && curIdx + 1 < allEps.size) allEps[curIdx + 1] else null
                                    if (detail != null && nextEp != null) {
                                        PlayerSession.setSeriesQueue(detail, nextEp.id, nextEp.season, nextEp.episodeNum)
                                        val absTxt = if (nextEp.absNum > 0) " (Ep. #${nextEp.absNum})" else ""
                                        val localUri = downloadManager.getLocalFileUriIfReady("ep_${nextEp.id}")
                                        ctx.startActivity(
                                            PlayerActivity.createIntent(
                                                context = ctx,
                                                type = "series",
                                                url = localUri ?: client.episodeUrl(nextEp.id, nextEp.ext),
                                                title = detail.series.name,
                                                subtitle = "T${nextEp.season}E${nextEp.episodeNum}$absTxt — ${nextEp.title}" + (if (localUri != null) " • Offline" else ""),
                                                resumeSec = 0L,
                                                profileId = prof.id,
                                                itemId = detail.series.seriesId.toString(),
                                                poster = detail.series.cover,
                                                ext = nextEp.ext,
                                                season = nextEp.season,
                                                epNum = nextEp.episodeNum,
                                                absNum = nextEp.absNum,
                                                epId = nextEp.id,
                                                epTitle = nextEp.title,
                                                imdbId = detail.imdbId
                                            )
                                        )
                                    } else {
                                        selectedSeries = seriesItem
                                    }
                                }
                            }
                        }
                    },
                    onRemoveContinue = { entryId ->
                        store.removeFromContinueWatching(prof.id, entryId)
                        refreshState()
                        snackMsg = "Removido de Continuar Assistindo"
                    }
                )
                activeTab == "live" -> LiveTvScreen(
                    profile = prof,
                    profData = profData,
                    client = client,
                    onToggleFav = { ch ->
                        val added = store.toggleFavChannel(prof.id, ch)
                        refreshState()
                        snackMsg = if (added) "Adicionado aos Favoritos" else "Removido dos Favoritos"
                    },
                    onPlayChannel = { ch, queue ->
                        PlayerSession.setLiveQueue(queue, ch.streamId)
                        ctx.startActivity(
                            PlayerActivity.createIntent(
                                context = ctx, type = "live",
                                url = client.liveUrl(ch.streamId),
                                title = ch.name, subtitle = "TV ao Vivo",
                                profileId = prof.id, itemId = ch.streamId.toString(),
                                poster = ch.streamIcon
                            )
                        )
                    }
                )
                activeTab == "streaming" -> LiveStreamingScreen(
                    profile = prof,
                    streamers = profData.streamers,
                    onAdd = { plat, ch -> store.addStreamer(prof.id, plat, ch); refreshState() },
                    onRemove = { plat, ch -> store.removeStreamer(prof.id, plat, ch); refreshState() },
                    onWatch = { s ->
                        if (s.platform == "kick") {
                            ctx.startActivity(KickEmbedActivity.createIntent(ctx, s.channel))
                        } else {
                            scope.launch {
                                snackMsg = "Conectando Twitch @${s.channel}..."
                                val hls = TwitchResolver.resolveHlsUrl(s.channel)
                                if (hls != null) {
                                    ctx.startActivity(
                                        PlayerActivity.createIntent(
                                            context = ctx, type = "twitch", url = hls,
                                            title = s.label.ifBlank { s.channel },
                                            subtitle = "Twitch ao Vivo • @${s.channel}"
                                        )
                                    )
                                } else {
                                    snackMsg = "Canal @${s.channel} offline ou indisponível"
                                }
                            }
                        }
                    }
                )
                activeTab == "downloads" -> DownloadsScreen(
                    downloadManager = downloadManager,
                    downloadVersion = downloadVersion,
                    isOnline = isOnline,
                    onRetryOnline = {
                        val nowOnline = OfflineDownloadManager.isOnline(ctx)
                        isOnline = nowOnline
                        if (nowOnline) {
                            activeTab = "ondemand"
                            snackMsg = "Conexão restabelecida!"
                        } else {
                            snackMsg = "Ainda sem conexão com a internet"
                        }
                    },
                    onPlayOffline = { item, localUri ->
                        ctx.startActivity(
                            PlayerActivity.createIntent(
                                context = ctx,
                                type = item.type,
                                url = localUri,
                                title = item.title,
                                subtitle = if (item.subtitle.isNotBlank()) "${item.subtitle} • Offline" else "Reprodução Offline",
                                profileId = prof.id,
                                itemId = item.itemId,
                                poster = item.poster,
                                ext = item.ext,
                                season = item.season,
                                epNum = item.epNum,
                                absNum = item.absNum,
                                epId = item.epId,
                                epTitle = item.epTitle
                            )
                        )
                    },
                    onDelete = { key ->
                        downloadManager.removeDownload(key)
                        downloadVersion++
                        snackMsg = "Download removido"
                    }
                )
                activeTab == "search" -> SearchScreen(
                    profile = prof,
                    isCompact = isCompact,
                    client = client,
                    onPlayChannel = { ch ->
                        PlayerSession.setLiveQueue(listOf(ch), ch.streamId)
                        ctx.startActivity(
                            PlayerActivity.createIntent(
                                context = ctx, type = "live",
                                url = client.liveUrl(ch.streamId),
                                title = ch.name, subtitle = "TV ao Vivo",
                                profileId = prof.id, itemId = ch.streamId.toString(),
                                poster = ch.streamIcon
                            )
                        )
                    },
                    onOpenVod = { selectedVod = it },
                    onOpenSeries = { selectedSeries = it }
                )
                activeTab == "settings" -> SettingsScreen(
                    account = account,
                    appState = appState,
                    onBufferMode = { store.setBufferMode(it); refreshState(); snackMsg = "Buffer salvo" },
                    onAspectMode = { store.setAspectMode(it); refreshState(); snackMsg = "Proporção salva" },
                    onToggleLiveStreaming = { enabled ->
                        store.setEnableLiveStreaming(enabled)
                        refreshState()
                        snackMsg = if (enabled) "Aba Live Streaming ativada" else "Aba Live Streaming ocultada"
                    },
                    onSaveMetadataKeys = { tmdb, omdb ->
                        store.setMetadataKeys(tmdb, omdb)
                        refreshState()
                        snackMsg = "Chaves de metadados salvas!"
                    },
                    onUpdateKidsList = { pid, list -> store.updateKidsAllowlist(pid, list); refreshState(); snackMsg = "Allowlist atualizada" },
                    onRefreshCatalog = { client.clearCache(); snackMsg = "Cache limpo — catálogo será recarregado" },
                    onLogoutAccount = {
                        client.clearCache()
                        store.saveAccount(XtreamAccount())
                        account = XtreamAccount()
                        activeProfile = null
                    }
                )
            }

            // Floating sleek toast pill
            snackMsg?.let { msg ->
                LaunchedEffect(msg) {
                    kotlinx.coroutines.delay(2400)
                    snackMsg = null
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 18.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color(0xEE0F172A))
                        .border(1.dp, LumaColors.Accent, RoundedCornerShape(999.dp))
                        .padding(horizontal = 20.dp, vertical = 10.dp)
                ) {
                    Text(msg, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun AdaptiveTopBar(
    profile: UserProfile,
    activeTab: String,
    isCompact: Boolean,
    showStreaming: Boolean,
    onTab: (String) -> Unit,
    onSwitchProfile: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xE6090D16))
            .statusBarsPadding()
            .padding(horizontal = if (isCompact) 16.dp else 28.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (isCompact) 10.dp else 18.dp)
        ) {
            LumaWordmark(iconSize = if (isCompact) 30.dp else 34.dp, textSizeSp = if (isCompact) 19 else 21)

            // On Landscape / Tablet / Android TV, context tabs live right in the single-line Top Bar
            if (!isCompact) {
                Spacer(Modifier.width(12.dp))
                TopTabChip("On Demand", activeTab == "ondemand") { onTab("ondemand") }
                TopTabChip("TV ao Vivo", activeTab == "live") { onTab("live") }
                TopTabChip("Downloads", activeTab == "downloads") { onTab("downloads") }
                if (showStreaming) {
                    TopTabChip("Live Streaming", activeTab == "streaming") { onTab("streaming") }
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (isCompact) {
                TopIconButton(Icons.Rounded.DownloadForOffline, "Downloads", activeTab == "downloads") { onTab("downloads") }
            }
            TopIconButton(Icons.Rounded.Search, "Buscar", activeTab == "search") { onTab("search") }
            if (!isCompact && !profile.isKids) {
                TopIconButton(Icons.Rounded.Settings, "Configurações", activeTab == "settings") { onTab("settings") }
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0x1AFFFFFF))
                    .tvFocusRing(999.dp)
                    .clickable { onSwitchProfile() }
                    .padding(start = 4.dp, end = if (isCompact) 10.dp else 12.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(parseHexColor(profile.colorHex)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(profile.name.take(1).uppercase(), color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
                }
                Text(
                    text = if (profile.isKids) "${profile.name} ★" else profile.name,
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
            if (!isCompact) {
                var clockNow by remember { mutableStateOf(SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())) }
                LaunchedEffect(Unit) {
                    while (true) {
                        clockNow = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
                        kotlinx.coroutines.delay(15_000L)
                    }
                }
                Text(
                    text = clockNow,
                    color = Color(0xFFCBD5E1),
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 15.sp,
                    modifier = Modifier.padding(start = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun TopTabChip(label: String, active: Boolean, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) Color(0x2238BDF8) else Color.Transparent)
            .tvFocusRing(10.dp)
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 7.dp)
    ) {
        Text(
            text = label,
            color = if (active) Color.White else LumaColors.Muted,
            fontWeight = FontWeight.Bold,
            fontSize = 15.sp
        )
    }
}

@Composable
private fun TopIconButton(icon: ImageVector, desc: String, active: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(if (active) Color(0x3338BDF8) else Color(0x14FFFFFF))
            .tvFocusRing(999.dp)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = desc, tint = if (active) LumaColors.Accent else Color.White, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun MobileBottomBar(profile: UserProfile, activeTab: String, showStreaming: Boolean, onTab: (String) -> Unit) {
    NavigationBar(
        containerColor = Color(0xF50B101B),
        tonalElevation = 0.dp
    ) {
        NavigationBarItem(
            selected = activeTab == "ondemand",
            onClick = { onTab("ondemand") },
            icon = { Icon(Icons.Rounded.Movie, contentDescription = "On Demand") },
            label = { Text("On Demand", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
            colors = NavigationBarItemDefaults.colors(
                selectedIconColor = LumaColors.Accent,
                selectedTextColor = LumaColors.Accent,
                unselectedIconColor = LumaColors.Muted,
                unselectedTextColor = LumaColors.Muted,
                indicatorColor = Color(0x2238BDF8)
            )
        )
        NavigationBarItem(
            selected = activeTab == "live",
            onClick = { onTab("live") },
            icon = { Icon(Icons.Rounded.LiveTv, contentDescription = "TV ao Vivo") },
            label = { Text("TV ao Vivo", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
            colors = NavigationBarItemDefaults.colors(
                selectedIconColor = LumaColors.Accent,
                selectedTextColor = LumaColors.Accent,
                unselectedIconColor = LumaColors.Muted,
                unselectedTextColor = LumaColors.Muted,
                indicatorColor = Color(0x2238BDF8)
            )
        )
        if (showStreaming) {
            NavigationBarItem(
                selected = activeTab == "streaming",
                onClick = { onTab("streaming") },
                icon = { Icon(Icons.Rounded.Sensors, contentDescription = "Streaming") },
                label = { Text("Streaming", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = LumaColors.Accent,
                    selectedTextColor = LumaColors.Accent,
                    unselectedIconColor = LumaColors.Muted,
                    unselectedTextColor = LumaColors.Muted,
                    indicatorColor = Color(0x2238BDF8)
                )
            )
        }
        if (!profile.isKids) {
            NavigationBarItem(
                selected = activeTab == "settings",
                onClick = { onTab("settings") },
                icon = { Icon(Icons.Rounded.Settings, contentDescription = "Config") },
                label = { Text("Ajustes", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = LumaColors.Accent,
                    selectedTextColor = LumaColors.Accent,
                    unselectedIconColor = LumaColors.Muted,
                    unselectedTextColor = LumaColors.Muted,
                    indicatorColor = Color(0x2238BDF8)
                )
            )
        }
    }
}

@Composable
private fun AccountSetupScreen(initial: XtreamAccount, onConnected: (XtreamAccount) -> Unit) {
    val scope = rememberCoroutineScope()
    var server by remember { mutableStateOf(initial.server) }
    var user by remember { mutableStateOf(initial.username) }
    var pass by remember { mutableStateOf(initial.password) }
    var loading by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF10192E), LumaColors.Bg)))
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 440.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(LumaColors.Surface)
                .border(1.dp, LumaColors.Border, RoundedCornerShape(22.dp))
                .padding(26.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            LumaWordmark(iconSize = 42.dp, textSizeSp = 26)
            Text("Conecte sua conta Xtream Codes", color = LumaColors.Muted, fontSize = 14.sp)

            OutlinedTextField(value = server, onValueChange = { server = it }, label = { Text("URL do Servidor (http://...:8080)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = user, onValueChange = { user = it }, label = { Text("Usuário") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = pass, onValueChange = { pass = it }, label = { Text("Senha") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())

            err?.let { Text(it, color = LumaColors.Danger, fontSize = 13.sp) }

            Button(
                enabled = !loading,
                shape = RoundedCornerShape(12.dp),
                onClick = {
                    val acc = XtreamAccount(server.trim(), user.trim(), pass.trim())
                    if (!acc.isValid) { err = "Preencha todos os campos."; return@Button }
                    loading = true; err = null
                    scope.launch {
                        val ok = runCatching { XtreamClient(acc).authenticate() }.getOrElse {
                            err = "Erro: ${it.message}"; false
                        }
                        loading = false
                        if (ok) onConnected(acc) else if (err == null) err = "Usuário ou senha inválidos."
                    }
                },
                modifier = Modifier.fillMaxWidth().height(50.dp)
            ) {
                Text(if (loading) "Conectando..." else "Entrar", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
        }
    }
}

@Composable
private fun ProfileSelectorScreen(
    profiles: List<UserProfile>,
    onSelect: (UserProfile) -> Unit,
    onCreate: (String, String, Boolean) -> Unit,
    onDelete: (String) -> Unit
) {
    var creating by remember(profiles.size) { mutableStateOf(profiles.isEmpty()) }
    var manage by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var isKids by remember { mutableStateOf(false) }
    val colors = listOf("#3B82F6", "#8B5CF6", "#06B6D4", "#10B981", "#F59E0B", "#EC4899")
    var chosenColor by remember { mutableStateOf(colors.first()) }
    val ctx = LocalContext.current
    var lastBackAt by remember { mutableLongStateOf(0L) }
    var exitHint by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = true) {
        when {
            creating && profiles.isNotEmpty() -> creating = false
            manage -> manage = false
            else -> {
                val now = System.currentTimeMillis()
                if (now - lastBackAt < 2500L) {
                    (ctx as? Activity)?.finish()
                } else {
                    lastBackAt = now
                    exitHint = "Pressione Voltar novamente para sair"
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF10192E), LumaColors.Bg)))
            .statusBarsPadding()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Box(modifier = Modifier.padding(top = 6.dp)) {
            LumaWordmark(iconSize = 32.dp, textSizeSp = 21)
        }

        Box(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            if (creating) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 420.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(LumaColors.Surface)
                        .border(1.dp, LumaColors.Border, RoundedCornerShape(22.dp))
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(if (profiles.isEmpty()) "Crie seu primeiro perfil" else "Novo Perfil", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.ExtraBold)
                    OutlinedTextField(value = newName, onValueChange = { newName = it }, label = { Text("Nome do perfil") }, singleLine = true, modifier = Modifier.fillMaxWidth())

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        FilterChip(selected = !isKids, onClick = { isKids = false }, label = { Text("Adulto") }, modifier = Modifier.weight(1f))
                        FilterChip(selected = isKids, onClick = { isKids = true; chosenColor = "#F59E0B" }, label = { Text("★ Infantil") }, modifier = Modifier.weight(1f))
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        colors.forEach { hex ->
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(parseHexColor(hex))
                                    .border(if (chosenColor == hex) 3.dp else 0.dp, Color.White, CircleShape)
                                    .clickable { chosenColor = hex }
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { if (newName.isNotBlank()) onCreate(newName, chosenColor, isKids) },
                            modifier = Modifier.weight(1f).height(46.dp)
                        ) { Text("Criar e Entrar", fontWeight = FontWeight.Bold) }
                        if (profiles.isNotEmpty()) {
                            OutlinedButton(onClick = { creating = false }, modifier = Modifier.height(46.dp)) { Text("Cancelar") }
                        }
                    }
                }
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(26.dp)) {
                    Text(
                        if (manage) "Remover qual perfil?" else "Quem está assistindo?",
                        color = Color.White,
                        fontSize = 27.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        items(profiles) { p ->
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(18.dp))
                                    .tvFocusRing(18.dp)
                                    .clickable { if (manage) { onDelete(p.id); manage = false } else onSelect(p) }
                                    .padding(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(92.dp)
                                        .clip(RoundedCornerShape(24.dp))
                                        .background(parseHexColor(p.colorHex)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(p.name.take(1).uppercase(), color = Color.White, fontSize = 38.sp, fontWeight = FontWeight.ExtraBold)
                                }
                                Spacer(Modifier.height(8.dp))
                                Text(p.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                if (p.isKids) {
                                    Text(
                                        "KIDS",
                                        color = Color.White,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        modifier = Modifier
                                            .padding(top = 3.dp)
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(Brush.horizontalGradient(listOf(Color(0xFFF59E0B), Color(0xFFEC4899))))
                                            .padding(horizontal = 8.dp, vertical = 2.dp)
                                    )
                                }
                                if (manage) Text("✕ Remover", color = LumaColors.Danger, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                            }
                        }
                        item {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(18.dp))
                                    .tvFocusRing(18.dp)
                                    .clickable { manage = false; creating = true }
                                    .padding(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(92.dp)
                                        .clip(RoundedCornerShape(24.dp))
                                        .background(Color(0x16FFFFFF)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Rounded.Add, contentDescription = "Novo Perfil", tint = LumaColors.Muted, modifier = Modifier.size(38.dp))
                                }
                                Spacer(Modifier.height(8.dp))
                                Text("Novo Perfil", color = LumaColors.Muted, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            }
                        }
                    }
                    OutlinedButton(onClick = { manage = !manage }, shape = RoundedCornerShape(999.dp)) {
                        Text(if (manage) "Concluir" else "Gerenciar Perfis")
                    }
                }
            }
        }

        if (exitHint != null) {
            LaunchedEffect(exitHint) {
                kotlinx.coroutines.delay(2400)
                exitHint = null
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0xEE0F172A))
                    .border(1.5.dp, LumaColors.Accent, RoundedCornerShape(999.dp))
                    .padding(horizontal = 20.dp, vertical = 10.dp)
            ) {
                Text(exitHint ?: "", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            }
        } else {
            Spacer(Modifier.height(4.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun OnDemandScreen(
    profile: UserProfile,
    profData: ProfileData,
    subTab: String,
    isCompact: Boolean,
    onSubTab: (String) -> Unit,
    client: XtreamClient,
    onOpenVod: (VodItem) -> Unit,
    onOpenSeries: (SeriesItem) -> Unit,
    onResumeContinue: (ContinueEntry) -> Unit,
    onRemoveContinue: (String) -> Unit
) {
    var vods by remember { mutableStateOf<List<VodItem>>(emptyList()) }
    var series by remember { mutableStateOf<List<SeriesItem>>(emptyList()) }
    var vodCats by remember { mutableStateOf<List<XtreamCategory>>(emptyList()) }
    var serCats by remember { mutableStateOf<List<XtreamCategory>>(emptyList()) }
    var selectedVodCat by remember { mutableStateOf("ALL") }
    var selectedSerCat by remember { mutableStateOf("ALL") }
    var sortMode by remember { mutableStateOf("default") } // default | recent | rating | az
    var loading by remember { mutableStateOf(true) }
    var removeTarget by remember { mutableStateOf<ContinueEntry?>(null) }

    LaunchedEffect(profile.id) {
        loading = true
        val (fVods, fSer, fVC, fSC) = coroutineScope {
            val dV = async { runCatching { client.getVodStreams() }.getOrDefault(emptyList()) }
            val dS = async { runCatching { client.getSeriesList() }.getOrDefault(emptyList()) }
            val dVC = async { runCatching { client.getVodCategories() }.getOrDefault(emptyList()) }
            val dSC = async { runCatching { client.getSeriesCategories() }.getOrDefault(emptyList()) }
            val rawV = dV.await()
            val rawS = dS.await()
            val rawVC = dVC.await()
            val rawSC = dSC.await()
            withContext(Dispatchers.Default) {
                val fv = if (profile.isKids) rawV.filter { KidsFilter.isAllowedTitle(it.name, profile) } else rawV
                val fs = if (profile.isKids) rawS.filter { KidsFilter.isAllowedTitle(it.name, profile) } else rawS
                if (profile.isKids) {
                    val vIds = fv.map { it.categoryId }.toSet()
                    val sIds = fs.map { it.categoryId }.toSet()
                    listOf(fv, fs, rawVC.filter { it.categoryId in vIds }, rawSC.filter { it.categoryId in sIds })
                } else {
                    listOf(fv, fs, rawVC, rawSC)
                }
            }
        }
        @Suppress("UNCHECKED_CAST")
        vods = fVods as List<VodItem>
        @Suppress("UNCHECKED_CAST")
        series = fSer as List<SeriesItem>
        @Suppress("UNCHECKED_CAST")
        vodCats = fVC as List<XtreamCategory>
        @Suppress("UNCHECKED_CAST")
        serCats = fSC as List<XtreamCategory>
        loading = false
    }

    removeTarget?.let { entry ->
        AlertDialog(
            onDismissRequest = { removeTarget = null },
            title = { Text(entry.name) },
            text = { Text("Remover este título de Continuar Assistindo?") },
            confirmButton = {
                Button(onClick = { onRemoveContinue(entry.entryId); removeTarget = null }) { Text("Remover") }
            },
            dismissButton = {
                TextButton(onClick = { removeTarget = null }) { Text("Cancelar") }
            }
        )
    }

    if (loading) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = LumaColors.Accent) }
        return
    }

    val hPad = if (isCompact) 16.dp else 28.dp

    // Dedicated Category Browser + Sortable Grid when user selects "Filmes" or "Séries"
    if (subTab == "vod" || subTab == "series") {
        val isVod = subTab == "vod"
        val cats = if (isVod) vodCats else serCats
        val curCat = if (isVod) selectedVodCat else selectedSerCat

        Column(Modifier.fillMaxSize().padding(top = 8.dp)) {
            // Top sub-tabs: Tudo / Filmes / Séries
            Row(modifier = Modifier.padding(horizontal = hPad), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("all" to "Tudo", "vod" to "Filmes", "series" to "Séries").forEach { (id, lbl) ->
                    val selected = subTab == id
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (selected) Color.White else Color(0x18FFFFFF))
                            .tvFocusRing(999.dp)
                            .clickable { onSubTab(id) }
                            .padding(horizontal = 18.dp, vertical = 8.dp)
                    ) {
                        Text(lbl, color = if (selected) Color(0xFF070A10) else Color(0xFFCBD5E1), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // Horizontal Category Filter Bar
            LazyRow(
                contentPadding = PaddingValues(horizontal = hPad),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    FilterChip(
                        selected = curCat == "ALL",
                        onClick = { if (isVod) selectedVodCat = "ALL" else selectedSerCat = "ALL" },
                        label = { Text("Todas (${if (isVod) vods.size else series.size})") }
                    )
                }
                items(cats) { c ->
                    FilterChip(
                        selected = curCat == c.categoryId,
                        onClick = { if (isVod) selectedVodCat = c.categoryId else selectedSerCat = c.categoryId },
                        label = { Text(c.categoryName) }
                    )
                }
            }

            // Sort chips
            LazyRow(
                contentPadding = PaddingValues(horizontal = hPad, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(listOf("default" to "Padrão", "recent" to "Recentes", "rating" to "Melhor Nota", "az" to "A–Z")) { (sid, slbl) ->
                    FilterChip(
                        selected = sortMode == sid,
                        onClick = { sortMode = sid },
                        label = { Text(slbl, fontSize = 12.sp) }
                    )
                }
            }

            // Responsive Poster Grid
            val cols = if (isCompact) 3 else 5
            if (isVod) {
                val filteredVods = remember(vods, selectedVodCat, sortMode) {
                    val base = if (selectedVodCat == "ALL") vods else vods.filter { it.categoryId == selectedVodCat }
                    when (sortMode) {
                        "recent" -> base.sortedByDescending { it.added.toLongOrNull() ?: 0L }
                        "rating" -> base.sortedByDescending { it.rating.toFloatOrNull() ?: 0f }
                        "az" -> base.sortedBy { it.name.lowercase() }
                        else -> base
                    }
                }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(cols),
                    contentPadding = PaddingValues(horizontal = hPad, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    gridItems(filteredVods.take(180), key = { it.streamId }) { v ->
                        CinematicPosterCard(v.name, v.streamIcon, v.rating, isCompact) { onOpenVod(v) }
                    }
                }
            } else {
                val filteredSer = remember(series, selectedSerCat, sortMode) {
                    val base = if (selectedSerCat == "ALL") series else series.filter { it.categoryId == selectedSerCat }
                    when (sortMode) {
                        "recent" -> base.sortedByDescending { it.lastModified.toLongOrNull() ?: 0L }
                        "rating" -> base.sortedByDescending { it.rating.toFloatOrNull() ?: 0f }
                        "az" -> base.sortedBy { it.name.lowercase() }
                        else -> base
                    }
                }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(cols),
                    contentPadding = PaddingValues(horizontal = hPad, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    gridItems(filteredSer.take(180), key = { it.seriesId }) { s ->
                        CinematicPosterCard(s.name, s.cover, s.rating, isCompact) { onOpenSeries(s) }
                    }
                }
            }
        }
        return
    }

    val showVod = true
    val showSer = true
    val cont = profData.continueWatching

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(22.dp),
        contentPadding = PaddingValues(top = 8.dp, bottom = 28.dp)
    ) {
        // Sleek Filter Pills (Tudo / Filmes / Séries)
        item {
            Row(
                modifier = Modifier.padding(horizontal = hPad),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf("all" to "Tudo", "vod" to "Filmes", "series" to "Séries").forEach { (id, lbl) ->
                    val selected = subTab == id
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (selected) Color.White else Color(0x18FFFFFF))
                            .tvFocusRing(999.dp)
                            .clickable { onSubTab(id) }
                            .padding(horizontal = 18.dp, vertical = 8.dp)
                    ) {
                        Text(
                            lbl,
                            color = if (selected) Color(0xFF070A10) else Color(0xFFCBD5E1),
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                    }
                }
            }
        }

        // Rail 1: Continuar Assistindo (Cinematic 16:9 cards with center Play overlay)
        if (cont.isNotEmpty()) {
            item {
                Column {
                    Row(
                        modifier = Modifier.padding(horizontal = hPad),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Continuar Assistindo", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
                        Text("• segure para remover", color = LumaColors.Muted, fontSize = 12.sp)
                    }
                    Spacer(Modifier.height(10.dp))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = hPad),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(cont) { e ->
                            val pct = if (e.durationSec > 0) (e.positionSec.toFloat() / e.durationSec.toFloat()).coerceIn(0f, 1f) else 0f
                            Box(
                                modifier = Modifier
                                    .width(if (isCompact) 248.dp else 290.dp)
                                    .height(if (isCompact) 142.dp else 164.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(LumaColors.Card)
                                    .tvFocusRing(14.dp)
                                    .combinedClickable(
                                        onClick = { onResumeContinue(e) },
                                        onLongClick = { removeTarget = e }
                                    )
                            ) {
                                AsyncImage(model = e.poster, contentDescription = e.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x22000000), Color(0xEE05080F)))))
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xAA070A10))
                                        .border(1.5.dp, Color.White, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = "Continuar", tint = Color.White, modifier = Modifier.size(26.dp))
                                }
                                Column(Modifier.align(Alignment.BottomStart).padding(12.dp)) {
                                    Text(e.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val sub = if (e.type == "series") {
                                        if (e.completed) "T${e.season}E${e.episodeNum} concluído • Próximo ep."
                                        else "T${e.season}E${e.episodeNum}" + (if (e.absNum > 0) " • Ep. #${e.absNum}" else "")
                                    } else "Filme"
                                    Text(sub, color = if (e.completed) LumaColors.Accent else Color(0xFFCBD5E1), fontSize = 12.sp, fontWeight = if (e.completed) FontWeight.Bold else FontWeight.Normal)
                                    Spacer(Modifier.height(6.dp))
                                    LinearProgressIndicator(
                                        progress = { pct },
                                        color = LumaColors.Accent,
                                        trackColor = Color(0x44FFFFFF),
                                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp))
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Rail 2: Minha Lista
        val mySer = if (showSer) profData.favSeries else emptyList()
        val myVod = if (showVod) profData.favVods else emptyList()
        if (mySer.isNotEmpty() || myVod.isNotEmpty()) {
            item {
                PosterRail("Minha Lista", hPad) {
                    items(mySer) { s -> CinematicPosterCard(s.name, s.cover, s.rating, isCompact) { onOpenSeries(s) } }
                    items(myVod) { v -> CinematicPosterCard(v.name, v.streamIcon, v.rating, isCompact) { onOpenVod(v) } }
                }
            }
        }

        // Rail 3: Séries em Destaque
        if (showSer && series.isNotEmpty()) {
            item {
                val latestSer = remember(series) { series.sortedByDescending { it.lastModified.toLongOrNull() ?: 0L }.take(24) }
                PosterRail("Séries em Destaque", hPad) {
                    items(latestSer) { s -> CinematicPosterCard(s.name, s.cover, s.rating, isCompact) { onOpenSeries(s) } }
                }
            }
        }

        // Rail 4: Filmes Adicionados Recentemente
        if (showVod && vods.isNotEmpty()) {
            item {
                val latestVod = remember(vods) { vods.sortedByDescending { it.added.toLongOrNull() ?: 0L }.take(24) }
                PosterRail("Filmes Adicionados Recentemente", hPad) {
                    items(latestVod) { v -> CinematicPosterCard(v.name, v.streamIcon, v.rating, isCompact) { onOpenVod(v) } }
                }
            }
        }

        // Rail 5: Melhor Avaliados
        if (showVod && vods.isNotEmpty()) {
            item {
                val topVod = remember(vods) { vods.sortedByDescending { it.rating.toFloatOrNull() ?: 0f }.take(20) }
                PosterRail("Melhor Avaliados", hPad) {
                    items(topVod) { v -> CinematicPosterCard(v.name, v.streamIcon, v.rating, isCompact) { onOpenVod(v) } }
                }
            }
        }
    }
}

@Composable
private fun PosterRail(
    title: String,
    hPad: androidx.compose.ui.unit.Dp,
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit
) {
    Column {
        Text(
            text = title,
            color = Color.White,
            fontWeight = FontWeight.ExtraBold,
            fontSize = 18.sp,
            modifier = Modifier.padding(horizontal = hPad)
        )
        Spacer(Modifier.height(10.dp))
        LazyRow(
            contentPadding = PaddingValues(horizontal = hPad),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            content = content
        )
    }
}

@Composable
private fun CinematicPosterCard(title: String, imageUrl: String, rating: String, isCompact: Boolean, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val w = if (isCompact) 130.dp else 156.dp
    val h = if (isCompact) 194.dp else 232.dp
    val imgReq = remember(imageUrl) {
        ImageRequest.Builder(ctx)
            .data(imageUrl)
            .size(300, 450)
            .build()
    }
    Box(
        modifier = Modifier
            .width(w)
            .height(h)
            .clip(RoundedCornerShape(14.dp))
            .background(LumaColors.Card)
            .tvFocusRing(14.dp)
            .clickable { onClick() }
    ) {
        AsyncImage(model = imgReq, contentDescription = title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colorStops = arrayOf(
                            0.0f to Color.Transparent,
                            0.58f to Color.Transparent,
                            1.0f to Color(0xF005080F)
                        )
                    )
                )
        )
        if (rating.isNotBlank()) {
            Text(
                text = "★ $rating",
                color = LumaColors.Gold,
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(Color(0xCC070A10))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }
        Text(
            text = title,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            lineHeight = 16.sp,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 9.dp, vertical = 9.dp)
        )
    }
}

@Composable
private fun LiveTvScreen(
    profile: UserProfile,
    profData: ProfileData,
    client: XtreamClient,
    onToggleFav: (LiveChannel) -> Unit,
    onPlayChannel: (LiveChannel, List<LiveChannel>) -> Unit
) {
    var channels by remember { mutableStateOf<List<LiveChannel>>(emptyList()) }
    var categories by remember { mutableStateOf<List<XtreamCategory>>(emptyList()) }
    var selectedCat by remember { mutableStateOf(if (profData.favChannels.isNotEmpty()) "FAV" else "ALL") }
    var filterQuery by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(profile.id) {
        loading = true
        val (fCh, fCats) = coroutineScope {
            val dCh = async { runCatching { client.getLiveStreams() }.getOrDefault(emptyList()) }
            val dCats = async { runCatching { client.getLiveCategories() }.getOrDefault(emptyList()) }
            val rawCh = dCh.await()
            val rawCats = dCats.await()
            withContext(Dispatchers.Default) {
                val fc = if (profile.isKids) rawCh.filter { KidsFilter.isAllowedChannel(it.name, profile) } else rawCh
                val fcat = if (profile.isKids) {
                    val usedIds = fc.map { it.categoryId }.toSet()
                    rawCats.filter { it.categoryId in usedIds }
                } else rawCats
                fc to fcat
            }
        }
        channels = fCh
        categories = fCats
        loading = false
    }

    if (loading) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = LumaColors.Accent) }
        return
    }

    val favsAllowed = profData.favChannels.filter { KidsFilter.isAllowedChannel(it.name, profile) }
    val baseList = when (selectedCat) {
        "FAV" -> favsAllowed
        "ALL" -> channels
        else -> channels.filter { it.categoryId == selectedCat }
    }
    val q = filterQuery.trim().lowercase()
    val shown = if (q.isBlank()) baseList else baseList.filter { it.name.lowercase().contains(q) }

    Column(Modifier.fillMaxSize().padding(top = 8.dp)) {
        // Horizontal Live TV Categories bar
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                FilterChip(
                    selected = selectedCat == "FAV",
                    onClick = { selectedCat = "FAV" },
                    label = { Text("★ Favoritos (${favsAllowed.size})") }
                )
            }
            item {
                FilterChip(
                    selected = selectedCat == "ALL",
                    onClick = { selectedCat = "ALL" },
                    label = { Text("Todos (${channels.size})") }
                )
            }
            items(categories) { c ->
                FilterChip(
                    selected = selectedCat == c.categoryId,
                    onClick = { selectedCat = c.categoryId },
                    label = { Text(c.categoryName) }
                )
            }
        }

        // Inline channel search filter
        OutlinedTextField(
            value = filterQuery,
            onValueChange = { filterQuery = it },
            placeholder = { Text("Filtrar canal nesta categoria...") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        )

        LazyColumn(
            modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            items(shown.take(250), key = { it.streamId }) { ch ->
                val isFav = profData.favChannels.any { it.streamId == ch.streamId }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(LumaColors.Card)
                        .tvFocusRing(14.dp)
                        .clickable { onPlayChannel(ch, shown) }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AsyncImage(model = ch.streamIcon, contentDescription = ch.name, contentScale = ContentScale.Fit, modifier = Modifier.size(54.dp, 38.dp))
                    Text(ch.name, color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconButton(onClick = { onToggleFav(ch) }) {
                        Icon(
                            if (isFav) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                            contentDescription = "Favoritar",
                            tint = if (isFav) LumaColors.Gold else LumaColors.Muted
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VodDetailScreen(
    vod: VodItem,
    profData: ProfileData,
    isCompact: Boolean,
    vodUrl: String,
    downloadManager: OfflineDownloadManager,
    downloadVersion: Int,
    onDownloadChanged: () -> Unit,
    onSnack: (String) -> Unit,
    onBack: () -> Unit,
    onToggleFav: () -> Unit,
    onPlay: (Long) -> Unit
) {
    val prog = profData.continueWatching.find { it.entryId == "vod:${vod.streamId}" }
    val isFav = profData.favVods.any { it.streamId == vod.streamId }
    val dlKey = "vod_${vod.streamId}"
    var dlItem by remember(dlKey, downloadVersion) { mutableStateOf(downloadManager.findByKey(dlKey)) }
    var dlProgress by remember(dlKey, downloadVersion) { mutableStateOf(dlItem?.let { downloadManager.getProgress(it) }) }

    LaunchedEffect(dlItem?.downloadId, dlProgress?.state) {
        while (dlItem != null && (dlProgress?.state == "running" || dlProgress?.state == "pending")) {
            kotlinx.coroutines.delay(1500)
            dlProgress = dlItem?.let { downloadManager.getProgress(it) }
        }
    }

    fun triggerVodDownload() {
        val created = downloadManager.startDownload(
            key = dlKey,
            type = "vod",
            url = vodUrl,
            itemId = vod.streamId.toString(),
            title = vod.name,
            subtitle = "Filme",
            poster = vod.streamIcon,
            ext = vod.containerExtension
        )
        if (created != null) {
            dlItem = created
            dlProgress = downloadManager.getProgress(created)
            onDownloadChanged()
            onSnack("Baixando ${vod.name} em segundo plano...")
        } else {
            onSnack("Não foi possível iniciar o download")
        }
    }

    fun removeVodDownload() {
        downloadManager.removeDownload(dlKey)
        dlItem = null
        dlProgress = null
        onDownloadChanged()
        onSnack("Download removido")
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(vertical = 16.dp)
    ) {
        item {
            IconButton(
                onClick = onBack,
                modifier = Modifier.clip(CircleShape).background(Color(0x22FFFFFF))
            ) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Voltar", tint = Color.White) }
        }
        item {
            if (isCompact) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    AsyncImage(model = vod.streamIcon, contentDescription = vod.name, contentScale = ContentScale.Crop, modifier = Modifier.size(180.dp, 266.dp).clip(RoundedCornerShape(16.dp)))
                    Text(vod.name, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center)
                    if (vod.rating.isNotBlank()) Text("★ ${vod.rating}", color = LumaColors.Gold, fontWeight = FontWeight.Bold)
                    if (prog != null) {
                        Button(onClick = { onPlay(prog.positionSec) }, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().height(48.dp)) {
                            Text("▶ Continuar Assistindo", fontWeight = FontWeight.Bold)
                        }
                    }
                    Button(
                        onClick = { onPlay(0L) },
                        shape = RoundedCornerShape(12.dp),
                        colors = if (prog != null) ButtonDefaults.buttonColors(containerColor = LumaColors.Card) else ButtonDefaults.buttonColors(),
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) { Text(if (prog != null) "Assistir do Início" else "▶ Assistir Agora", fontWeight = FontWeight.Bold) }
                    OutlinedButton(onClick = onToggleFav, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().height(46.dp)) {
                        Text(if (isFav) "★ Na Minha Lista" else "+ Minha Lista")
                    }
                    when (dlProgress?.state) {
                        "completed" -> OutlinedButton(
                            onClick = { removeVodDownload() },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().height(46.dp)
                        ) {
                            Text("✓ Baixado (${OfflineDownloadManager.formatBytes(dlProgress?.totalBytes ?: 0L)}) • Apagar", color = Color(0xFF86EFAC))
                        }
                        "running", "pending" -> OutlinedButton(
                            onClick = { removeVodDownload() },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().height(46.dp)
                        ) {
                            Text("⬇ Baixando ${dlProgress?.progressPct ?: 0}% • Cancelar", color = LumaColors.Accent)
                        }
                        else -> OutlinedButton(
                            onClick = { triggerVodDownload() },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().height(46.dp)
                        ) {
                            Text("⬇ Baixar para Offline", color = Color.White, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    AsyncImage(model = vod.streamIcon, contentDescription = vod.name, contentScale = ContentScale.Crop, modifier = Modifier.size(180.dp, 266.dp).clip(RoundedCornerShape(16.dp)))
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.weight(1f)) {
                        Text(vod.name, color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold)
                        if (vod.rating.isNotBlank()) Text("★ ${vod.rating}", color = LumaColors.Gold, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (prog != null) Button(onClick = { onPlay(prog.positionSec) }) { Text("▶ Continuar") }
                            Button(onClick = { onPlay(0L) }) { Text(if (prog != null) "Do Início" else "▶ Assistir") }
                            OutlinedButton(onClick = onToggleFav) { Text(if (isFav) "★ Na Minha Lista" else "+ Minha Lista") }
                            when (dlProgress?.state) {
                                "completed" -> OutlinedButton(onClick = { removeVodDownload() }) { Text("✓ Baixado", color = Color(0xFF86EFAC)) }
                                "running", "pending" -> OutlinedButton(onClick = { removeVodDownload() }) { Text("⬇ ${dlProgress?.progressPct ?: 0}%", color = LumaColors.Accent) }
                                else -> OutlinedButton(onClick = { triggerVodDownload() }) { Text("⬇ Baixar") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SeriesDetailScreen(
    series: SeriesItem,
    profData: ProfileData,
    isCompact: Boolean,
    client: XtreamClient,
    tmdbKey: String,
    omdbKey: String,
    downloadManager: OfflineDownloadManager,
    downloadVersion: Int,
    onDownloadChanged: () -> Unit,
    onSnack: (String) -> Unit,
    onBack: () -> Unit,
    onToggleFav: () -> Unit,
    onPlayEpisode: (SeriesDetail, EpisodeItem, Long) -> Unit
) {
    var detail by remember { mutableStateOf<SeriesDetail?>(null) }
    var activeSeason by remember { mutableStateOf("1") }
    var seasonMeta by remember { mutableStateOf<SeasonMetadata?>(null) }
    val isFav = profData.favSeries.any { it.seriesId == series.seriesId }

    LaunchedEffect(series.seriesId) {
        val d = runCatching { client.getSeriesDetail(series) }.getOrNull()
        detail = d
        if (d != null && d.seasons.isNotEmpty()) {
            val lastWatchedSeason = profData.continueWatching
                .find { it.entryId == "series:${series.seriesId}" }
                ?.season
            activeSeason = if (lastWatchedSeason != null && lastWatchedSeason in d.seasons) {
                lastWatchedSeason
            } else {
                d.seasons.first()
            }
        }
    }

    LaunchedEffect(series.seriesId, activeSeason, detail?.imdbId, tmdbKey, omdbKey) {
        val dCur = detail ?: return@LaunchedEffect
        val seasonEps = dCur.episodesBySeason[activeSeason].orEmpty()
        val absRange = if (seasonEps.isNotEmpty()) {
            seasonEps.minOf { it.absNum }..seasonEps.maxOf { it.absNum }
        } else null
        seasonMeta = SkipIntroService.getSeriesSeasonMetadata(
            seriesName = series.name,
            season = activeSeason,
            existingImdb = dCur.imdbId,
            tmdbKey = tmdbKey,
            omdbKey = omdbKey,
            absRange = absRange
        )
    }

    val d = detail
    if (d == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = LumaColors.Accent) }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(vertical = 16.dp)
    ) {
        item {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color(0x22FFFFFF))
                    .tvFocusRing(999.dp)
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Voltar", tint = Color.White)
            }
        }
        item {
            val effectivePlot = d.plot.ifBlank { seasonMeta?.seriesPlot.orEmpty() }
            if (isCompact) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    AsyncImage(model = series.cover, contentDescription = series.name, contentScale = ContentScale.Crop, modifier = Modifier.size(160.dp, 236.dp).clip(RoundedCornerShape(16.dp)))
                    Text(series.name, color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center)
                    if (effectivePlot.isNotBlank()) Text(effectivePlot, color = LumaColors.Muted, fontSize = 13.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    OutlinedButton(onClick = onToggleFav, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(if (isFav) "★ Na Minha Lista" else "+ Minha Lista")
                    }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    AsyncImage(model = series.cover, contentDescription = series.name, contentScale = ContentScale.Crop, modifier = Modifier.size(150.dp, 220.dp).clip(RoundedCornerShape(16.dp)))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                        Text(series.name, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
                        if (effectivePlot.isNotBlank()) Text(effectivePlot, color = LumaColors.Muted, fontSize = 14.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
                        OutlinedButton(onClick = onToggleFav) { Text(if (isFav) "★ Na Minha Lista" else "+ Minha Lista") }
                    }
                }
            }
        }
        item {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(vertical = 4.dp)
            ) {
                items(d.seasons) { sKey ->
                    val isSelected = activeSeason == sKey
                    var isFocused by remember { mutableStateOf(false) }
                    val bgColor = when {
                        isSelected && isFocused -> Color.White
                        isSelected -> LumaColors.Accent
                        isFocused -> Color(0xFF263552)
                        else -> Color(0xFF161D2E)
                    }
                    val borderColor = when {
                        isFocused -> Color.White
                        isSelected -> Color(0xFFBAE6FD)
                        else -> Color(0xFF334155)
                    }
                    val borderWidth = when {
                        isFocused -> 3.dp
                        isSelected -> 2.dp
                        else -> 1.dp
                    }
                    val textColor = when {
                        isSelected -> Color(0xFF070A10)
                        isFocused -> Color.White
                        else -> Color(0xFFCBD5E1)
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(bgColor)
                            .border(borderWidth, borderColor, RoundedCornerShape(12.dp))
                            .onFocusChanged { isFocused = it.isFocused }
                            .clickable { activeSeason = sKey }
                            .padding(horizontal = 18.dp, vertical = 11.dp)
                    ) {
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = Color(0xFF070A10),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Text(
                            text = "Temporada $sKey",
                            color = textColor,
                            fontWeight = if (isSelected || isFocused) FontWeight.ExtraBold else FontWeight.SemiBold,
                            fontSize = 15.sp
                        )
                    }
                }
            }
        }
        items(d.episodesBySeason[activeSeason].orEmpty()) { ep ->
            val prog = profData.episodeProgress[ep.id]
            val epKey = "ep_${ep.id}"
            val epDl = remember(epKey, downloadVersion) { downloadManager.findByKey(epKey) }
            val epDlState = remember(epKey, downloadVersion, epDl) { epDl?.let { downloadManager.getProgress(it).state } }
            val epMeta = seasonMeta?.episodesByAbs?.get(ep.absNum) ?: seasonMeta?.episodes?.get(ep.episodeNum)
            val displayTitle = remember(ep.title, epMeta?.title) {
                val cur = ep.title.trim()
                val needsMeta = cur.isBlank() || cur.endsWith("-") || Regex("^Episódio\\s+\\d+$", RegexOption.IGNORE_CASE).matches(cur) ||
                    Regex("S\\d+E\\d+\\s*-\\s*(Episódio\\s+\\d+)?$", RegexOption.IGNORE_CASE).containsMatchIn(cur)
                if (needsMeta && !epMeta?.title.isNullOrBlank()) epMeta!!.title else ep.title
            }
            val displayPlot = ep.plot.ifBlank { epMeta?.plot.orEmpty() }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(LumaColors.Card)
                    .tvFocusRing(14.dp)
                    .clickable {
                        val enrichedDetail = if (d.imdbId.isBlank() && !seasonMeta?.imdbId.isNullOrBlank()) d.copy(imdbId = seasonMeta!!.imdbId) else d
                        onPlayEpisode(enrichedDetail, ep.copy(title = displayTitle), if (prog != null && !prog.completed) prog.positionSec else 0L)
                    }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Column(Modifier.width(72.dp)) {
                    Text("T${ep.season}E${ep.episodeNum}", color = LumaColors.Accent, fontWeight = FontWeight.ExtraBold)
                    Text("Ep. #${ep.absNum}", color = LumaColors.Muted, fontSize = 11.sp)
                }
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(displayTitle, color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f, fill = false), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (!epMeta?.rating.isNullOrBlank()) {
                            Text(
                                text = "★ ${epMeta!!.rating}" + (if (epMeta.ratingSource == "IMDb") " IMDb" else ""),
                                color = LumaColors.Gold,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0x28FACC15))
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (displayPlot.isNotBlank()) Text(displayPlot, color = LumaColors.Muted, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    if (prog?.completed == true) Text("Assistido", color = Color(0xFF86EFAC), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                IconButton(
                    onClick = {
                        when (epDlState) {
                            "completed", "running", "pending" -> {
                                downloadManager.removeDownload(epKey)
                                onDownloadChanged()
                                onSnack("Download de T${ep.season}E${ep.episodeNum} removido")
                            }
                            else -> {
                                val absTxt = if (ep.absNum > 0) " • Ep. #${ep.absNum}" else ""
                                val created = downloadManager.startDownload(
                                    key = epKey,
                                    type = "series",
                                    url = client.episodeUrl(ep.id, ep.ext),
                                    itemId = d.series.seriesId.toString(),
                                    title = d.series.name,
                                    subtitle = "T${ep.season}E${ep.episodeNum}$absTxt — ${ep.title}",
                                    poster = d.series.cover,
                                    ext = ep.ext,
                                    season = ep.season,
                                    epNum = ep.episodeNum,
                                    absNum = ep.absNum,
                                    epId = ep.id,
                                    epTitle = ep.title
                                )
                                if (created != null) {
                                    onDownloadChanged()
                                    onSnack("Baixando T${ep.season}E${ep.episodeNum}...")
                                } else {
                                    onSnack("Falha ao iniciar download")
                                }
                            }
                        }
                    }
                ) {
                    when (epDlState) {
                        "completed" -> Icon(Icons.Rounded.DownloadDone, contentDescription = "Baixado", tint = Color(0xFF86EFAC))
                        "running", "pending" -> CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = LumaColors.Accent)
                        else -> Icon(Icons.Rounded.Download, contentDescription = "Baixar episódio", tint = LumaColors.Muted)
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveStreamingScreen(
    profile: UserProfile,
    streamers: List<StreamerItem>,
    onAdd: (String, String) -> Unit,
    onRemove: (String, String) -> Unit,
    onWatch: (StreamerItem) -> Unit
) {
    var platform by remember { mutableStateOf("twitch") }
    var channel by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Live Streaming — ${profile.name}", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(selected = platform == "twitch", onClick = { platform = "twitch" }, label = { Text("Twitch") })
            FilterChip(selected = platform == "kick", onClick = { platform = "kick" }, label = { Text("Kick") })
            OutlinedTextField(value = channel, onValueChange = { channel = it }, label = { Text("Canal") }, singleLine = true, modifier = Modifier.weight(1f))
            Button(onClick = { if (channel.isNotBlank()) { onAdd(platform, channel); channel = "" } }) { Text("+") }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(streamers) { s ->
                val isKick = s.platform == "kick"
                Row(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(LumaColors.Card).tvFocusRing(14.dp).clickable { onWatch(s) }.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            if (isKick) "KICK" else "TWITCH",
                            color = if (isKick) Color.Black else Color.White,
                            fontWeight = FontWeight.ExtraBold, fontSize = 11.sp,
                            modifier = Modifier.background(if (isKick) LumaColors.Kick else LumaColors.Twitch, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                        Text("@${s.channel}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(onClick = { onWatch(s) }) { Text("▶") }
                        OutlinedButton(onClick = { onRemove(s.platform, s.channel) }) { Text("✕") }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchScreen(
    profile: UserProfile,
    isCompact: Boolean,
    client: XtreamClient,
    onPlayChannel: (LiveChannel) -> Unit,
    onOpenVod: (VodItem) -> Unit,
    onOpenSeries: (SeriesItem) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var liveHits by remember { mutableStateOf<List<LiveChannel>>(emptyList()) }
    var vodHits by remember { mutableStateOf<List<VodItem>>(emptyList()) }
    var serHits by remember { mutableStateOf<List<SeriesItem>>(emptyList()) }

    LaunchedEffect(query, profile.id) {
        val q = query.trim().lowercase()
        if (q.length < 2) { liveHits = emptyList(); vodHits = emptyList(); serHits = emptyList(); return@LaunchedEffect }
        liveHits = runCatching { client.getLiveStreams() }.getOrDefault(emptyList()).filter { KidsFilter.isAllowedChannel(it.name, profile) && it.name.lowercase().contains(q) }.take(15)
        vodHits = runCatching { client.getVodStreams() }.getOrDefault(emptyList()).filter { KidsFilter.isAllowedTitle(it.name, profile) && it.name.lowercase().contains(q) }.take(15)
        serHits = runCatching { client.getSeriesList() }.getOrDefault(emptyList()).filter { KidsFilter.isAllowedTitle(it.name, profile) && it.name.lowercase().contains(q) }.take(15)
    }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("Buscar canais, filmes ou séries...") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        }
        if (serHits.isNotEmpty()) {
            item {
                PosterRail("Séries (${serHits.size})", 0.dp) {
                    items(serHits) { s -> CinematicPosterCard(s.name, s.cover, s.rating, isCompact) { onOpenSeries(s) } }
                }
            }
        }
        if (vodHits.isNotEmpty()) {
            item {
                PosterRail("Filmes (${vodHits.size})", 0.dp) {
                    items(vodHits) { v -> CinematicPosterCard(v.name, v.streamIcon, v.rating, isCompact) { onOpenVod(v) } }
                }
            }
        }
        if (liveHits.isNotEmpty()) {
            item { Text("Canais (${liveHits.size})", color = Color.White, fontWeight = FontWeight.Bold) }
            items(liveHits) { ch ->
                Row(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(LumaColors.Card).clickable { onPlayChannel(ch) }.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AsyncImage(model = ch.streamIcon, contentDescription = ch.name, modifier = Modifier.size(44.dp, 30.dp))
                    Text(ch.name, color = Color.White, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun SettingsScreen(
    account: XtreamAccount,
    appState: AppState,
    onBufferMode: (String) -> Unit,
    onAspectMode: (String) -> Unit,
    onToggleLiveStreaming: (Boolean) -> Unit,
    onSaveMetadataKeys: (String, String) -> Unit,
    onUpdateKidsList: (String, List<String>) -> Unit,
    onRefreshCatalog: () -> Unit,
    onLogoutAccount: () -> Unit
) {
    val kidsProfiles = appState.profiles.filter { it.isKids }
    var newTerm by remember { mutableStateOf("") }
    var tmdbInput by remember(appState.tmdbApiKey) { mutableStateOf(appState.tmdbApiKey) }
    var omdbInput by remember(appState.omdbApiKey) { mutableStateOf(appState.omdbApiKey) }

    LazyColumn(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        item { Text("Ajustes", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold) }
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(LumaColors.Card)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Exibir aba Live Streaming", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text("Habilita Twitch e Kick dentro do app (padrão desativado)", color = LumaColors.Muted, fontSize = 12.sp)
                }
                Switch(
                    checked = appState.enableLiveStreaming,
                    onCheckedChange = onToggleLiveStreaming
                )
            }
        }
        item {
            Text("Buffer do Player (ExoPlayer)", color = LumaColors.Muted, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                listOf("low" to "⚡ Rápido", "balanced" to "Padrão", "high" to "Alto").forEach { (id, lbl) ->
                    FilterChip(selected = appState.bufferMode == id, onClick = { onBufferMode(id) }, label = { Text(lbl) })
                }
            }
        }
        item {
            Text("Proporção de Tela Padrão", color = LumaColors.Muted, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                listOf("fit" to "Ajustar", "zoom" to "Preencher", "fill" to "Esticar").forEach { (id, lbl) ->
                    FilterChip(selected = appState.aspectMode == id, onClick = { onAspectMode(id) }, label = { Text(lbl) })
                }
            }
        }
        if (kidsProfiles.isNotEmpty()) {
            item {
                val kp = kidsProfiles.first()
                Text("Allowlist Infantil (${kp.name} — ${kp.kidsAllowlist.size} franquias)", color = LumaColors.Gold, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                    OutlinedTextField(value = newTerm, onValueChange = { newTerm = it }, label = { Text("Liberar novo título") }, singleLine = true, modifier = Modifier.weight(1f))
                    Button(onClick = {
                        val t = newTerm.trim().lowercase()
                        if (t.isNotBlank() && t !in kp.kidsAllowlist) {
                            onUpdateKidsList(kp.id, listOf(t) + kp.kidsAllowlist)
                            newTerm = ""
                        }
                    }) { Text("+") }
                }
            }
        }
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(LumaColors.Card)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Sinopses e Notas por Episódio (Opcional)", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text("Sem chaves, o app usa TVMaze automaticamente. Cole chaves gratuitas abaixo para sinopses em PT-BR (TMDB) e nota IMDb oficial (OMDb).", color = LumaColors.Muted, fontSize = 12.sp)
                OutlinedTextField(
                    value = tmdbInput,
                    onValueChange = { tmdbInput = it },
                    label = { Text("TMDB API Key (PT-BR)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = omdbInput,
                    onValueChange = { omdbInput = it },
                    label = { Text("OMDb API Key (Nota IMDb)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(onClick = { onSaveMetadataKeys(tmdbInput, omdbInput) }) {
                    Text("Salvar Chaves", fontWeight = FontWeight.Bold)
                }
            }
        }
        item {
            Text("Servidor: ${account.server}\nUsuário: ${account.username}", color = LumaColors.Muted, fontSize = 13.sp)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onRefreshCatalog) { Text("Atualizar Catálogo") }
                OutlinedButton(onClick = onLogoutAccount) { Text("Trocar Conta", color = LumaColors.Danger) }
            }
        }
    }
}

@Composable
private fun DownloadsScreen(
    downloadManager: OfflineDownloadManager,
    downloadVersion: Int,
    isOnline: Boolean,
    onRetryOnline: () -> Unit,
    onPlayOffline: (DownloadedMedia, String) -> Unit,
    onDelete: (String) -> Unit
) {
    var items by remember(downloadVersion) { mutableStateOf(downloadManager.getAll()) }
    var tick by remember { mutableIntStateOf(0) }

    LaunchedEffect(items) {
        while (items.any { val s = downloadManager.getProgress(it).state; s == "running" || s == "pending" }) {
            kotlinx.coroutines.delay(1500)
            tick++
        }
    }

    val progressMap = remember(items, tick, downloadVersion) {
        items.associate { it.key to downloadManager.getProgress(it) }
    }
    val totalBytes = progressMap.values.filter { it.state == "completed" }.sumOf { it.totalBytes }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 28.dp)
    ) {
        if (!isOnline) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0x33F59E0B))
                        .border(1.dp, Color(0xFFF59E0B), RoundedCornerShape(14.dp))
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Modo Offline", color = Color(0xFFFDE68A), fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                        Text("Sem conexão com a internet. Exibindo suas mídias baixadas.", color = Color(0xFFFEF3C7), fontSize = 12.sp)
                    }
                    Spacer(Modifier.width(10.dp))
                    Button(onClick = onRetryOnline) { Text("Reconectar", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Downloads Offline", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
                    val summary = if (items.isEmpty()) "Nenhum vídeo salvo no aparelho"
                    else "${items.size} item(ns) • ${OfflineDownloadManager.formatBytes(totalBytes)} ocupados"
                    Text(summary, color = LumaColors.Muted, fontSize = 13.sp)
                }
            }
        }

        if (items.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 40.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(LumaColors.Surface)
                        .border(1.dp, LumaColors.Border, RoundedCornerShape(18.dp))
                        .padding(28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Rounded.DownloadForOffline, contentDescription = null, tint = LumaColors.Accent, modifier = Modifier.size(48.dp))
                    Text("Nada baixado ainda", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Text(
                        "Abra qualquer filme ou episódio de série e toque em Baixar para assistir mesmo sem internet.",
                        color = LumaColors.Muted,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            items(items, key = { it.key }) { item ->
                val p = progressMap[item.key] ?: DownloadProgress("pending", 0, 0L, 0L)
                val readyUri = if (p.state == "completed") downloadManager.getLocalFileUriIfReady(item.key) else null

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(LumaColors.Card)
                        .tvFocusRing(14.dp)
                        .clickable(enabled = readyUri != null) { if (readyUri != null) onPlayOffline(item, readyUri) }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AsyncImage(
                        model = item.poster,
                        contentDescription = item.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(64.dp, 92.dp).clip(RoundedCornerShape(10.dp)).background(LumaColors.Surface)
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(item.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (item.subtitle.isNotBlank()) {
                            Text(item.subtitle, color = LumaColors.Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        when (p.state) {
                            "completed" -> Text(
                                "✓ Pronto offline • ${OfflineDownloadManager.formatBytes(p.totalBytes)}",
                                color = Color(0xFF86EFAC),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            "running", "pending" -> {
                                Text("Baixando ${p.progressPct}%...", color = LumaColors.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                LinearProgressIndicator(
                                    progress = { (p.progressPct / 100f).coerceIn(0f, 1f) },
                                    color = LumaColors.Accent,
                                    trackColor = Color(0x33FFFFFF),
                                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp))
                                )
                            }
                            else -> Text("Falha no download — toque na lixeira para remover", color = LumaColors.Danger, fontSize = 12.sp)
                        }
                    }
                    if (readyUri != null) {
                        IconButton(onClick = { onPlayOffline(item, readyUri) }) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = "Assistir offline", tint = LumaColors.Accent)
                        }
                    }
                    IconButton(onClick = { onDelete(item.key) }) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remover download", tint = LumaColors.Danger)
                    }
                }
            }
        }
    }
}
