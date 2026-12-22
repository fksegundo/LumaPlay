package com.lumaplay.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.lumaplay.app.data.*
import com.lumaplay.app.player.KickEmbedActivity
import com.lumaplay.app.player.PlayerActivity
import kotlinx.coroutines.launch

@Composable
fun LumaPlayRoot(store: ProfileStore, client: XtreamClient) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var account by remember { mutableStateOf(store.account) }
    var appState by remember { mutableStateOf(store.state) }
    var activeProfile by remember { mutableStateOf<UserProfile?>(null) }
    var activeTab by remember { mutableStateOf("ondemand") } // ondemand | live | streaming | search | settings
    var onDemandSub by remember { mutableStateOf("all") }    // all | vod | series
    var selectedSeries by remember { mutableStateOf<SeriesItem?>(null) }
    var selectedVod by remember { mutableStateOf<VodItem?>(null) }
    var snackMsg by remember { mutableStateOf<String?>(null) }

    fun refreshState() {
        appState = store.state
        activeProfile?.let { cur ->
            activeProfile = appState.profiles.find { it.id == cur.id }
        }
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
                activeProfile = prof
                activeTab = "ondemand"
            },
            onCreate = { name, color, isKids ->
                val created = store.createProfile(name, color, isKids)
                refreshState()
                activeProfile = created
                activeTab = "ondemand"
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

    // 3. Main App Shell (Top Bar + Active Context)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LumaColors.Bg)
            .statusBarsPadding()
    ) {
        // Translucent Top Bar (Netflix / Apple TV style)
        TopNavBar(
            profile = prof,
            activeTab = activeTab,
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

        snackMsg?.let { msg ->
            LaunchedEffect(msg) {
                kotlinx.coroutines.delay(2400)
                snackMsg = null
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF0EA5E9))
                    .padding(horizontal = 16.dp, vertical = 6.dp)
            ) {
                Text(msg, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                selectedSeries != null -> SeriesDetailScreen(
                    series = selectedSeries!!,
                    profile = prof,
                    profData = profData,
                    client = client,
                    onBack = { selectedSeries = null },
                    onToggleFav = {
                        store.toggleFavSeries(prof.id, selectedSeries!!)
                        refreshState()
                    },
                    onPlayEpisode = { detail, ep, resumeSec ->
                        val absTxt = if (ep.absNum > 0) " (Ep. #${ep.absNum})" else ""
                        ctx.startActivity(
                            PlayerActivity.createIntent(
                                context = ctx,
                                type = "series",
                                url = client.episodeUrl(ep.id, ep.ext),
                                title = detail.series.name,
                                subtitle = "T${ep.season}E${ep.episodeNum}$absTxt — ${ep.title}",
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
                    onBack = { selectedVod = null },
                    onToggleFav = {
                        store.toggleFavVod(prof.id, selectedVod!!)
                        refreshState()
                    },
                    onPlay = { resumeSec ->
                        val v = selectedVod!!
                        ctx.startActivity(
                            PlayerActivity.createIntent(
                                context = ctx,
                                type = "vod",
                                url = client.vodUrl(v.streamId, v.containerExtension),
                                title = v.name,
                                subtitle = "Filme VOD",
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
                    onSubTab = { onDemandSub = it },
                    client = client,
                    onOpenVod = { selectedVod = it },
                    onOpenSeries = { selectedSeries = it },
                    onResumeContinue = { entry ->
                        if (entry.type == "vod") {
                            ctx.startActivity(
                                PlayerActivity.createIntent(
                                    context = ctx, type = "vod",
                                    url = client.vodUrl(entry.id.toIntOrNull() ?: 0, entry.ext),
                                    title = entry.name, subtitle = "Filme VOD",
                                    resumeSec = entry.positionSec, profileId = prof.id,
                                    itemId = entry.id, poster = entry.poster, ext = entry.ext
                                )
                            )
                        } else {
                            selectedSeries = SeriesItem(entry.id.toIntOrNull() ?: 0, entry.name, entry.poster)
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
                    onPlayChannel = { ch ->
                        ctx.startActivity(
                            PlayerActivity.createIntent(
                                context = ctx, type = "live",
                                url = client.liveUrl(ch.streamId),
                                title = ch.name, subtitle = "TV ao Vivo",
                                profileId = prof.id, itemId = ch.streamId.toString()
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
                activeTab == "search" -> SearchScreen(
                    profile = prof,
                    client = client,
                    onPlayChannel = { ch ->
                        ctx.startActivity(PlayerActivity.createIntent(ctx, "live", client.liveUrl(ch.streamId), ch.name, "TV ao Vivo"))
                    },
                    onOpenVod = { selectedVod = it },
                    onOpenSeries = { selectedSeries = it }
                )
                activeTab == "settings" -> SettingsScreen(
                    account = account,
                    appState = appState,
                    onBufferMode = { store.setBufferMode(it); refreshState(); snackMsg = "Buffer salvo" },
                    onAspectMode = { store.setAspectMode(it); refreshState(); snackMsg = "Proporção salva" },
                    onUpdateKidsList = { pid, list -> store.updateKidsAllowlist(pid, list); refreshState(); snackMsg = "Allowlist atualizada" },
                    onLogoutAccount = {
                        store.saveAccount(XtreamAccount())
                        account = XtreamAccount()
                        activeProfile = null
                    }
                )
            }
        }
    }
}

@Composable
private fun TopNavBar(
    profile: UserProfile,
    activeTab: String,
    onTab: (String) -> Unit,
    onSwitchProfile: () -> Unit
) {
    val isCompact = LocalConfiguration.current.screenWidthDp < 600

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xD9121926))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Brush.linearGradient(listOf(LumaColors.Indigo, LumaColors.Accent))),
                    contentAlignment = Alignment.Center
                ) {
                    Text("LP", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
                }
                Text("LumaPlay", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp)
                if (!isCompact) {
                    Spacer(Modifier.width(8.dp))
                    NavTabButton("On Demand", activeTab == "ondemand") { onTab("ondemand") }
                    NavTabButton("TV ao Vivo", activeTab == "live") { onTab("live") }
                    if (!profile.isKids) {
                        NavTabButton("Live Streaming", activeTab == "streaming") { onTab("streaming") }
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                NavTabButton("🔍", activeTab == "search") { onTab("search") }
                if (!profile.isKids) {
                    NavTabButton("⚙", activeTab == "settings") { onTab("settings") }
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color(0x18FFFFFF))
                        .tvFocusRing(999.dp)
                        .clickable { onSwitchProfile() }
                        .padding(start = 4.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier.size(26.dp).clip(CircleShape).background(parseHexColor(profile.colorHex)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(profile.name.take(1).uppercase(), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    Text(
                        text = if (profile.isKids) "${profile.name} ★" else profile.name,
                        color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1
                    )
                }
            }
        }

        if (isCompact) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                NavTabButton("On Demand", activeTab == "ondemand") { onTab("ondemand") }
                NavTabButton("TV ao Vivo", activeTab == "live") { onTab("live") }
                if (!profile.isKids) {
                    NavTabButton("Live Streaming", activeTab == "streaming") { onTab("streaming") }
                }
            }
        }
    }
}

@Composable
private fun NavTabButton(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) Color(0x3338BDF8) else Color.Transparent)
            .tvFocusRing(10.dp)
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 7.dp)
    ) {
        Text(
            text = label,
            color = if (active) Color.White else LumaColors.Muted,
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp
        )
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

    Box(Modifier.fillMaxSize().background(LumaColors.Bg).padding(24.dp), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(LumaColors.Surface)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("LumaPlay — Conectar Xtream Codes", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.ExtraBold)
            Text("Funciona standalone no celular (4G/5G) e na Android TV.", color = LumaColors.Muted, fontSize = 13.sp)

            OutlinedTextField(value = server, onValueChange = { server = it }, label = { Text("URL do Servidor (http://...:8080)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = user, onValueChange = { user = it }, label = { Text("Usuário") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = pass, onValueChange = { pass = it }, label = { Text("Senha") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())

            err?.let { Text(it, color = LumaColors.Danger, fontSize = 13.sp) }

            Button(
                enabled = !loading,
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
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (loading) "Validando..." else "Entrar", fontWeight = FontWeight.Bold)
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

    Box(Modifier.fillMaxSize().background(LumaColors.Bg).padding(24.dp), contentAlignment = Alignment.Center) {
        if (creating) {
            Column(
                modifier = Modifier
                    .widthIn(max = 440.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(LumaColors.Surface)
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(if (profiles.isEmpty()) "Crie seu primeiro perfil" else "Novo Perfil", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
                OutlinedTextField(value = newName, onValueChange = { newName = it }, label = { Text("Nome do perfil") }, singleLine = true, modifier = Modifier.fillMaxWidth())

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    FilterChip(selected = !isKids, onClick = { isKids = false }, label = { Text("Adulto") }, modifier = Modifier.weight(1f))
                    FilterChip(selected = isKids, onClick = { isKids = true; chosenColor = "#F59E0B" }, label = { Text("★ Infantil (Allowlist)") }, modifier = Modifier.weight(1f))
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    colors.forEach { hex ->
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(parseHexColor(hex))
                                .tvFocusRing(999.dp)
                                .clickable { chosenColor = hex }
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { if (newName.isNotBlank()) onCreate(newName, chosenColor, isKids) },
                        modifier = Modifier.weight(1f)
                    ) { Text("Criar e Entrar") }
                    if (profiles.isNotEmpty()) {
                        OutlinedButton(onClick = { creating = false }) { Text("Cancelar") }
                    }
                }
            }
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(24.dp)) {
                Text(if (manage) "Remover qual perfil?" else "Quem está assistindo?", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    items(profiles) { p ->
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .tvFocusRing(16.dp)
                                .clickable { if (manage) { onDelete(p.id); manage = false } else onSelect(p) }
                                .padding(12.dp)
                        ) {
                            Box(
                                modifier = Modifier.size(96.dp).clip(RoundedCornerShape(22.dp)).background(parseHexColor(p.colorHex)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(p.name.take(1).uppercase(), color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.ExtraBold)
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(p.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            if (p.isKids) Text("KIDS", color = LumaColors.Gold, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
                            if (manage) Text("✕ Remover", color = LumaColors.Danger, fontSize = 12.sp)
                        }
                    }
                    item {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .tvFocusRing(16.dp)
                                .clickable { manage = false; creating = true }
                                .padding(12.dp)
                        ) {
                            Box(
                                modifier = Modifier.size(96.dp).clip(RoundedCornerShape(22.dp)).background(LumaColors.Card),
                                contentAlignment = Alignment.Center
                            ) { Text("+", color = LumaColors.Muted, fontSize = 42.sp) }
                            Spacer(Modifier.height(8.dp))
                            Text("Novo Perfil", color = LumaColors.Muted, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        }
                    }
                }
                OutlinedButton(onClick = { manage = !manage }) {
                    Text(if (manage) "Concluir" else "Gerenciar Perfis")
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun OnDemandScreen(
    profile: UserProfile,
    profData: ProfileData,
    subTab: String,
    onSubTab: (String) -> Unit,
    client: XtreamClient,
    onOpenVod: (VodItem) -> Unit,
    onOpenSeries: (SeriesItem) -> Unit,
    onResumeContinue: (ContinueEntry) -> Unit,
    onRemoveContinue: (String) -> Unit
) {
    var vods by remember { mutableStateOf<List<VodItem>>(emptyList()) }
    var series by remember { mutableStateOf<List<SeriesItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var removeTarget by remember { mutableStateOf<ContinueEntry?>(null) }

    LaunchedEffect(profile.id) {
        loading = true
        val rawV = runCatching { client.getVodStreams() }.getOrDefault(emptyList())
        val rawS = runCatching { client.getSeriesList() }.getOrDefault(emptyList())
        vods = rawV.filter { KidsFilter.isAllowedTitle(it.name, profile) }
        series = rawS.filter { KidsFilter.isAllowedTitle(it.name, profile) }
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

    val showVod = subTab == "all" || subTab == "vod"
    val showSer = subTab == "all" || subTab == "series"
    val cont = profData.continueWatching.filter { (showVod && it.type == "vod") || (showSer && it.type == "series") }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        contentPadding = PaddingValues(bottom = 28.dp)
    ) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("all" to "Tudo", "vod" to "Filmes", "series" to "Séries").forEach { (id, lbl) ->
                    FilterChip(selected = subTab == id, onClick = { onSubTab(id) }, label = { Text(lbl) })
                }
            }
        }

        if (cont.isNotEmpty()) {
            item {
                Text("Continuar Assistindo  •  Segure para remover", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Spacer(Modifier.height(10.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(cont) { e ->
                        val pct = if (e.durationSec > 0) (e.positionSec.toFloat() / e.durationSec.toFloat()).coerceIn(0f, 1f) else 0f
                        Box(
                            modifier = Modifier
                                .width(240.dp)
                                .height(136.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(LumaColors.Card)
                                .tvFocusRing(14.dp)
                                .combinedClickable(
                                    onClick = { onResumeContinue(e) },
                                    onLongClick = { removeTarget = e }
                                )
                        ) {
                            AsyncImage(model = e.poster, contentDescription = e.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xEE06090F)))))
                            Column(Modifier.align(Alignment.BottomStart).padding(10.dp)) {
                                Text(e.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val sub = if (e.type == "series") "T${e.season}E${e.episodeNum}" + (if (e.absNum > 0) " • Ep. #${e.absNum}" else "") else "Filme"
                                Text(sub, color = Color(0xFFCBD5E1), fontSize = 12.sp)
                                Spacer(Modifier.height(5.dp))
                                LinearProgressIndicator(progress = { pct }, color = LumaColors.Accent, trackColor = Color(0x44FFFFFF), modifier = Modifier.fillMaxWidth().height(4.dp))
                            }
                        }
                    }
                }
            }
        }

        val mySer = if (showSer) profData.favSeries else emptyList()
        val myVod = if (showVod) profData.favVods else emptyList()
        if (mySer.isNotEmpty() || myVod.isNotEmpty()) {
            item {
                Text("Minha Lista", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Spacer(Modifier.height(10.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(mySer) { s -> PosterTile(s.name, s.cover, s.rating) { onOpenSeries(s) } }
                    items(myVod) { v -> PosterTile(v.name, v.streamIcon, v.rating) { onOpenVod(v) } }
                }
            }
        }

        if (showSer && series.isNotEmpty()) {
            item {
                Text("Séries em Destaque", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Spacer(Modifier.height(10.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(series.sortedByDescending { it.lastModified.toLongOrNull() ?: 0L }.take(24)) { s ->
                        PosterTile(s.name, s.cover, s.rating) { onOpenSeries(s) }
                    }
                }
            }
        }

        if (showVod && vods.isNotEmpty()) {
            item {
                Text("Filmes Adicionados Recentemente", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Spacer(Modifier.height(10.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(vods.sortedByDescending { it.added.toLongOrNull() ?: 0L }.take(24)) { v ->
                        PosterTile(v.name, v.streamIcon, v.rating) { onOpenVod(v) }
                    }
                }
            }
        }
    }
}

@Composable
private fun PosterTile(title: String, imageUrl: String, rating: String, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .width(136.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(LumaColors.Card)
            .tvFocusRing(12.dp)
            .clickable { onClick() }
    ) {
        Box(Modifier.fillMaxWidth().height(198.dp).background(Color(0xFF0D121C))) {
            AsyncImage(model = imageUrl, contentDescription = title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            if (rating.isNotBlank()) {
                Text(
                    "★ $rating", color = LumaColors.Gold, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(6.dp).background(Color(0xCC090C12), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
        Text(title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(8.dp))
    }
}

@Composable
private fun LiveTvScreen(
    profile: UserProfile,
    profData: ProfileData,
    client: XtreamClient,
    onToggleFav: (LiveChannel) -> Unit,
    onPlayChannel: (LiveChannel) -> Unit
) {
    var channels by remember { mutableStateOf<List<LiveChannel>>(emptyList()) }
    var filterFav by remember { mutableStateOf(profData.favChannels.isNotEmpty()) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(profile.id) {
        loading = true
        channels = runCatching { client.getLiveStreams() }.getOrDefault(emptyList())
            .filter { KidsFilter.isAllowedChannel(it.name, profile) }
        loading = false
    }

    if (loading) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = LumaColors.Accent) }
        return
    }

    val shown = if (filterFav) profData.favChannels.filter { KidsFilter.isAllowedChannel(it.name, profile) } else channels

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 12.dp)) {
            FilterChip(selected = filterFav, onClick = { filterFav = true }, label = { Text("★ Favoritos (${profData.favChannels.size})") })
            FilterChip(selected = !filterFav, onClick = { filterFav = false }, label = { Text("Todos (${channels.size})") })
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            items(shown.take(200)) { ch ->
                val isFav = profData.favChannels.any { it.streamId == ch.streamId }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(LumaColors.Card)
                        .tvFocusRing(12.dp)
                        .clickable { onPlayChannel(ch) }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AsyncImage(model = ch.streamIcon, contentDescription = ch.name, contentScale = ContentScale.Fit, modifier = Modifier.size(52.dp, 36.dp))
                    Text(ch.name, color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { onToggleFav(ch) }) {
                        Text(if (isFav) "★" else "☆", color = if (isFav) LumaColors.Gold else LumaColors.Muted, fontSize = 20.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun VodDetailScreen(vod: VodItem, profData: ProfileData, onBack: () -> Unit, onToggleFav: () -> Unit, onPlay: (Long) -> Unit) {
    val prog = profData.continueWatching.find { it.entryId == "vod:${vod.streamId}" }
    val isFav = profData.favVods.any { it.streamId == vod.streamId }

    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        OutlinedButton(onClick = onBack) { Text("← Voltar") }
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            AsyncImage(model = vod.streamIcon, contentDescription = vod.name, contentScale = ContentScale.Crop, modifier = Modifier.size(150.dp, 220.dp).clip(RoundedCornerShape(12.dp)))
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.weight(1f)) {
                Text(vod.name, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
                if (vod.rating.isNotBlank()) Text("★ ${vod.rating}", color = LumaColors.Gold, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (prog != null) {
                        Button(onClick = { onPlay(prog.positionSec) }) { Text("▶ Continuar") }
                    }
                    Button(onClick = { onPlay(0L) }) { Text(if (prog != null) "Do Início" else "▶ Assistir") }
                    OutlinedButton(onClick = onToggleFav) { Text(if (isFav) "★ Na Lista" else "+ Minha Lista") }
                }
            }
        }
    }
}

@Composable
private fun SeriesDetailScreen(
    series: SeriesItem,
    profile: UserProfile,
    profData: ProfileData,
    client: XtreamClient,
    onBack: () -> Unit,
    onToggleFav: () -> Unit,
    onPlayEpisode: (SeriesDetail, EpisodeItem, Long) -> Unit
) {
    var detail by remember { mutableStateOf<SeriesDetail?>(null) }
    var activeSeason by remember { mutableStateOf("1") }
    val isFav = profData.favSeries.any { it.seriesId == series.seriesId }

    LaunchedEffect(series.seriesId) {
        val d = runCatching { client.getSeriesDetail(series) }.getOrNull()
        detail = d
        if (d != null && d.seasons.isNotEmpty()) activeSeason = d.seasons.first()
    }

    val d = detail
    if (d == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = LumaColors.Accent) }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 28.dp)
    ) {
        item { OutlinedButton(onClick = onBack) { Text("← Voltar") } }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                AsyncImage(model = series.cover, contentDescription = series.name, contentScale = ContentScale.Crop, modifier = Modifier.size(130.dp, 190.dp).clip(RoundedCornerShape(12.dp)))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    Text(series.name, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
                    if (d.plot.isNotBlank()) Text(d.plot, color = LumaColors.Muted, fontSize = 13.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    OutlinedButton(onClick = onToggleFav) { Text(if (isFav) "★ Na Minha Lista" else "+ Minha Lista") }
                }
            }
        }
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(d.seasons) { sKey ->
                    FilterChip(selected = activeSeason == sKey, onClick = { activeSeason = sKey }, label = { Text("Temporada $sKey") })
                }
            }
        }
        items(d.episodesBySeason[activeSeason].orEmpty()) { ep ->
            val prog = profData.episodeProgress[ep.id]
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(LumaColors.Card)
                    .tvFocusRing(12.dp)
                    .clickable { onPlayEpisode(d, ep, if (prog != null && !prog.completed) prog.positionSec else 0L) }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Column(Modifier.width(72.dp)) {
                    Text("T${ep.season}E${ep.episodeNum}", color = LumaColors.Accent, fontWeight = FontWeight.ExtraBold)
                    Text("Ep. #${ep.absNum}", color = LumaColors.Muted, fontSize = 11.sp)
                }
                Column(Modifier.weight(1f)) {
                    Text(ep.title, color = Color.White, fontWeight = FontWeight.Bold)
                    if (ep.plot.isNotBlank()) Text(ep.plot, color = LumaColors.Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (prog?.completed == true) Text("Assistido", color = Color(0xFF86EFAC), fontSize = 12.sp, fontWeight = FontWeight.Bold)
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

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Live Streaming — ${profile.name}", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(selected = platform == "twitch", onClick = { platform = "twitch" }, label = { Text("Twitch") })
            FilterChip(selected = platform == "kick", onClick = { platform = "kick" }, label = { Text("Kick") })
            OutlinedTextField(value = channel, onValueChange = { channel = it }, label = { Text("Canal (ex: gaules)") }, singleLine = true, modifier = Modifier.weight(1f))
            Button(onClick = { if (channel.isNotBlank()) { onAdd(platform, channel); channel = "" } }) { Text("+ Add") }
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
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onWatch(s) }) { Text("▶ Assistir") }
                        OutlinedButton(onClick = { onRemove(s.platform, s.channel) }) { Text("Remover") }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchScreen(
    profile: UserProfile,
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

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("Buscar canais, filmes ou séries...") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        }
        if (serHits.isNotEmpty()) {
            item {
                Text("Séries (${serHits.size})", color = Color.White, fontWeight = FontWeight.Bold)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 8.dp)) {
                    items(serHits) { s -> PosterTile(s.name, s.cover, s.rating) { onOpenSeries(s) } }
                }
            }
        }
        if (vodHits.isNotEmpty()) {
            item {
                Text("Filmes (${vodHits.size})", color = Color.White, fontWeight = FontWeight.Bold)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 8.dp)) {
                    items(vodHits) { v -> PosterTile(v.name, v.streamIcon, v.rating) { onOpenVod(v) } }
                }
            }
        }
        if (liveHits.isNotEmpty()) {
            item { Text("Canais (${liveHits.size})", color = Color.White, fontWeight = FontWeight.Bold) }
            items(liveHits) { ch ->
                Row(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(LumaColors.Card).clickable { onPlayChannel(ch) }.padding(12.dp),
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
    onUpdateKidsList: (String, List<String>) -> Unit,
    onLogoutAccount: () -> Unit
) {
    val kidsProfiles = appState.profiles.filter { it.isKids }
    var newTerm by remember { mutableStateOf("") }

    LazyColumn(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        item { Text("Configurações — LumaPlay", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold) }
        item {
            Text("Buffer do Player (ExoPlayer)", color = LumaColors.Muted, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                listOf("low" to "⚡ Rápido", "balanced" to "Padrão", "high" to "Alto (Anti-Trava)").forEach { (id, lbl) ->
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
                    OutlinedTextField(value = newTerm, onValueChange = { newTerm = it }, label = { Text("Adicionar título à allowlist") }, singleLine = true, modifier = Modifier.weight(1f))
                    Button(onClick = {
                        val t = newTerm.trim().lowercase()
                        if (t.isNotBlank() && t !in kp.kidsAllowlist) {
                            onUpdateKidsList(kp.id, listOf(t) + kp.kidsAllowlist)
                            newTerm = ""
                        }
                    }) { Text("+ Liberar") }
                }
            }
        }
        item {
            Text("Conta Conectada: ${account.server} (${account.username})", color = LumaColors.Muted, fontSize = 14.sp)
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onLogoutAccount) { Text("Trocar Conta Xtream Codes", color = LumaColors.Danger) }
        }
    }
}
