package com.lumaplay.app.player

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Rational
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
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
import com.lumaplay.app.ui.LiveChannelBadge
import com.lumaplay.app.ui.LumaColors
import com.lumaplay.app.ui.PlaybackSourceDialog
import com.lumaplay.app.ui.PlaybackSourcePicker
import com.lumaplay.app.ui.tvFocusRing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {

    private var exoPlayer: ExoPlayer? = null
    private lateinit var store: ProfileStore
    private lateinit var contentClient: ContentClient
    private lateinit var downloadManager: OfflineDownloadManager
    private val inPipModeState = mutableStateOf(false)
    private var videoAspectRatio = Rational(16, 9)
    private var isLiveContent = false
    private var keyEventHandler: ((KeyEvent) -> Boolean)? = null

    // Mutable snapshot of currently playing item (updated when switching episodes/channels so onStop saves accurately)
    private var activeProfileId: String = ""
    private var activeType: String = "vod"
    private var activeItemId: String = ""
    private var activeTitle: String = ""
    private var activePoster: String = ""
    private var activeExt: String = "mp4"
    private var activeSeason: String = "1"
    private var activeEpNum: Int = 1
    private var activeAbsNum: Int = 0
    private var activeEpId: String = ""
    private var activeEpTitle: String = ""

    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val player = exoPlayer ?: return
            when (intent?.action) {
                ACTION_PIP_PLAY_PAUSE -> {
                    if (player.isPlaying) player.pause() else player.play()
                    updatePipParams()
                }
                ACTION_PIP_REWIND -> {
                    player.seekTo((player.currentPosition - 10_000L).coerceAtLeast(0L))
                }
                ACTION_PIP_FORWARD -> {
                    val dur = player.duration.coerceAtLeast(0L)
                    val target = player.currentPosition + 10_000L
                    player.seekTo(if (dur > 0) target.coerceAtMost(dur) else target)
                }
            }
        }
    }

    companion object {
        private const val ACTION_PIP_PLAY_PAUSE = "com.lumaplay.app.PIP_PLAY_PAUSE"
        private const val ACTION_PIP_REWIND = "com.lumaplay.app.PIP_REWIND"
        private const val ACTION_PIP_FORWARD = "com.lumaplay.app.PIP_FORWARD"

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

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (keyEventHandler?.invoke(event) == true) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()

        store = ProfileStore(this)
        contentClient = PlayerSession.contentClientFor(store.source) ?: store.source.createClient(this)
        downloadManager = OfflineDownloadManager(this, enabled = store.source.kind == SourceKind.XTREAM)

        val initType = intent.getStringExtra(EXTRA_TYPE) ?: "vod"
        isLiveContent = (initType == "live" || initType == "twitch")
        val initUrl = intent.getStringExtra(EXTRA_URL) ?: ""
        val initTitle = intent.getStringExtra(EXTRA_TITLE) ?: ""
        val initSubtitle = intent.getStringExtra(EXTRA_SUBTITLE) ?: ""
        val initResumeSec = intent.getLongExtra(EXTRA_RESUME_SEC, 0L)
        val profileId = intent.getStringExtra(EXTRA_PROFILE_ID) ?: ""
        val initItemId = intent.getStringExtra(EXTRA_ITEM_ID) ?: ""
        val initPoster = intent.getStringExtra(EXTRA_POSTER) ?: ""
        val initExt = intent.getStringExtra(EXTRA_EXT) ?: "mp4"
        val initSeason = intent.getStringExtra(EXTRA_SEASON) ?: "1"
        val initEpNum = intent.getIntExtra(EXTRA_EP_NUM, 1)
        val initAbsNum = intent.getIntExtra(EXTRA_ABS_NUM, 0)
        val initEpId = intent.getStringExtra(EXTRA_EP_ID) ?: ""
        val initEpTitle = intent.getStringExtra(EXTRA_EP_TITLE) ?: ""
        val initImdbId = intent.getStringExtra(EXTRA_IMDB_ID) ?: ""

        activeProfileId = profileId
        activeType = initType
        activeItemId = initItemId
        activeTitle = initTitle
        activePoster = initPoster
        activeExt = initExt
        activeSeason = initSeason
        activeEpNum = initEpNum
        activeAbsNum = initAbsNum
        activeEpId = initEpId
        activeEpTitle = initEpTitle

        val trackSelector = DefaultTrackSelector(this)
        val loadControl = buildLoadControl(store.state.bufferMode)
        val player = ExoPlayer.Builder(this)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .build()
        exoPlayer = player

        player.setMediaItem(MediaItem.fromUri(initUrl))
        player.prepare()
        if (initResumeSec > 5 && !isLiveContent) {
            player.seekTo(initResumeSec * 1000L)
        }
        player.playWhenReady = true

        ContextCompat.registerReceiver(
            this,
            pipReceiver,
            IntentFilter().apply {
                addAction(ACTION_PIP_PLAY_PAUSE)
                addAction(ACTION_PIP_REWIND)
                addAction(ACTION_PIP_FORWARD)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        updatePipParams()

        val pipSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

        setContent {
            val isInPip by inPipModeState
            val scope = rememberCoroutineScope()

            // Dynamic media state (allows instant Prev/Next Episode & Live TV channel zapping)
            var curUrl by remember { mutableStateOf(initUrl) }
            var curTitle by remember { mutableStateOf(initTitle) }
            var curSubtitle by remember { mutableStateOf(initSubtitle) }
            var curItemId by remember { mutableStateOf(initItemId) }
            var curPoster by remember { mutableStateOf(initPoster) }
            var curExt by remember { mutableStateOf(initExt) }
            var curSeason by remember { mutableStateOf(initSeason) }
            var curEpNum by remember { mutableIntStateOf(initEpNum) }
            var curAbsNum by remember { mutableIntStateOf(initAbsNum) }
            var curEpId by remember { mutableStateOf(initEpId) }
            var curEpTitle by remember { mutableStateOf(initEpTitle) }
            var curImdbId by remember { mutableStateOf(initImdbId) }

            // Series episode queue & Live TV channel queue
            var seriesEpisodes by remember {
                mutableStateOf(
                    if (initType == "series" && PlayerSession.seriesDetail?.series?.seriesId?.toString() == initItemId)
                        PlayerSession.episodes
                    else emptyList()
                )
            }
            var curEpIndex by remember {
                mutableIntStateOf(
                    if (seriesEpisodes.isNotEmpty()) PlayerSession.currentEpisodeIndex else -1
                )
            }
            var liveChannels by remember {
                mutableStateOf(if (initType == "live") PlayerSession.liveChannels else emptyList())
            }
            var curChannelIndex by remember {
                mutableIntStateOf(if (initType == "live") PlayerSession.currentChannelIndex else -1)
            }

            // UI & playback states
            var resBadge by remember { mutableStateOf("") }
            var aspectMode by remember { mutableStateOf(store.state.aspectMode) }
            var showOptions by remember { mutableStateOf(false) }
            var showCastDialog by remember { mutableStateOf(false) }
            var showChannelDrawer by remember { mutableStateOf(false) }
            var channelDrawerFavOnly by remember { mutableStateOf(false) }
            var castDevices by remember { mutableStateOf<List<DlnaDevice>>(emptyList()) }
            var scanningCast by remember { mutableStateOf(false) }
            var activeCastDevice by remember { mutableStateOf<DlnaDevice?>(null) }
            var castStatusMsg by remember { mutableStateOf<String?>(null) }
            var skipSegments by remember { mutableStateOf<List<SkipSegment>>(emptyList()) }
            var activeSkip by remember { mutableStateOf<SkipSegment?>(null) }
            var tracksSnapshot by remember { mutableStateOf(Tracks.EMPTY) }
            var preferredTracksAppliedForUrl by remember { mutableStateOf("") }

            var controlsVisible by remember { mutableStateOf(true) }
            var interactionNonce by remember { mutableIntStateOf(0) }
            var isPlaying by remember { mutableStateOf(player.isPlaying) }
            var isBuffering by remember { mutableStateOf(player.playbackState == Player.STATE_BUFFERING) }
            var bufferingMsg by remember { mutableStateOf("Carregando $initTitle...") }
            var currentPosMs by remember { mutableLongStateOf(0L) }
            var durationMs by remember { mutableLongStateOf(0L) }
            var isScrubbing by remember { mutableStateOf(false) }
            var scrubPosMs by remember { mutableLongStateOf(0L) }
            var feedbackPill by remember { mutableStateOf<String?>(null) }
            var playbackError by remember { mutableStateOf<String?>(null) }
            var reconnectAttempts by remember { mutableIntStateOf(0) }
            var mediaSwitchJob by remember { mutableStateOf<Job?>(null) }
            val sourcePicker = remember { PlaybackSourcePicker() }
            PlaybackSourceDialog(sourcePicker)

            // Progressive seekbar acceleration state
            var scrubStreak by remember { mutableIntStateOf(0) }
            var lastScrubAt by remember { mutableLongStateOf(0L) }

            // Next episode banner (last 20s of series episode)
            var nextEpDismissed by remember { mutableStateOf(false) }
            var showNextEpBanner by remember { mutableStateOf(false) }

            // Clock (HH:mm)
            var clockText by remember { mutableStateOf(currentClockHHmm()) }

            // Favorite state
            fun computeIsFav(): Boolean {
                if (profileId.isBlank() || initType == "twitch") return false
                val pd = store.dataFor(profileId)
                val idInt = curItemId.toIntOrNull() ?: return false
                return when (initType) {
                    "live" -> pd.favChannels.any { it.streamId == idInt }
                    "vod" -> pd.favVods.any { it.streamId == idInt }
                    "series" -> pd.favSeries.any { it.seriesId == idInt }
                    else -> false
                }
            }
            var isFav by remember(curItemId) { mutableStateOf(computeIsFav()) }

            val prevEpisode = remember(seriesEpisodes, curEpIndex) {
                if (initType == "series" && curEpIndex > 0) seriesEpisodes.getOrNull(curEpIndex - 1) else null
            }
            val nextEpisode = remember(seriesEpisodes, curEpIndex) {
                if (initType == "series" && curEpIndex >= 0 && curEpIndex + 1 < seriesEpisodes.size) {
                    seriesEpisodes.getOrNull(curEpIndex + 1)
                } else null
            }

            val playPauseFocusRequester = remember { FocusRequester() }
            val nextEpPlayFocusRequester = remember { FocusRequester() }
            val retryFocusRequester = remember { FocusRequester() }

            fun wakeControls() {
                controlsVisible = true
                interactionNonce++
            }

            fun togglePlayPause() {
                if (player.isPlaying) player.pause() else player.play()
                isPlaying = player.isPlaying
                wakeControls()
            }

            fun seekBy(deltaMs: Long, customLabel: String? = null) {
                if (isLiveContent) return
                val dur = player.duration.coerceAtLeast(0L)
                val next = (player.currentPosition + deltaMs).let {
                    if (dur > 0) it.coerceIn(0L, dur) else it.coerceAtLeast(0L)
                }
                player.seekTo(next)
                currentPosMs = next
                feedbackPill = customLabel ?: formatSeekDelta(deltaMs)
                wakeControls()
            }

            fun stepSeekbarAccelerated(dir: Int) {
                if (isLiveContent) return
                val now = System.currentTimeMillis()
                if (now - lastScrubAt < 450L) scrubStreak++ else scrubStreak = 0
                lastScrubAt = now
                val stepSec = when {
                    scrubStreak >= 14 -> 120L
                    scrubStreak >= 8 -> 60L
                    scrubStreak >= 3 -> 30L
                    else -> 10L
                }
                seekBy(dir * stepSec * 1000L)
            }

            fun switchToEpisode(targetEp: EpisodeItem, targetIndex: Int, manual: Boolean = true) {
                mediaSwitchJob?.cancel()
                mediaSwitchJob = scope.launch {
                    // Save current episode progress before switching
                    val pos = player.currentPosition.coerceAtLeast(0L)
                    val dur = player.duration.coerceAtLeast(0L)
                    if (profileId.isNotBlank() && dur > 10_000) {
                        saveProgressNow(
                            profileId, activeType, activeItemId, activeTitle, activePoster, activeExt,
                            activeSeason, activeEpNum, activeAbsNum, activeEpId, activeEpTitle,
                            pos / 1000, dur / 1000
                        )
                    }

                    val localUri = downloadManager.getLocalFileUriIfReady("ep_${targetEp.id}")
                    val preferred = if (profileId.isNotBlank()) store.dataFor(profileId).episodeVersions[activeItemId] else null
                    if (localUri == null) {
                        feedbackPill = if (preferred == null) "Buscando versões de T${targetEp.season}E${targetEp.episodeNum}..."
                        else "Carregando T${targetEp.season}E${targetEp.episodeNum}..."
                    }
                    val options = localUri?.let { listOf(PlaybackOption(it)) } ?: try {
                        when {
                            preferred != null -> listOfNotNull(contentClient.preferredEpisodeOption(targetEp.id, targetEp.ext, preferred))
                            manual -> contentClient.episodeOptions(targetEp.id, targetEp.ext)
                            else -> listOfNotNull(contentClient.episodeUrl(targetEp.id, targetEp.ext)?.let { PlaybackOption(it) })
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                    if (options.isEmpty()) {
                        feedbackPill = "Episódio indisponível"
                        wakeControls()
                        return@launch
                    }
                    val picked = if (manual && preferred == null) sourcePicker.choose(options) else options.firstOrNull()
                    if (picked == null) return@launch
                    if (manual && preferred == null && options.size > 1 && profileId.isNotBlank()) {
                        picked.toEpisodeVersionPreference()?.let { store.setEpisodeVersion(profileId, activeItemId, it) }
                    }
                    val newUrl = picked.url
                    val absTxt = if (targetEp.absNum > 0) " (Ep. #${targetEp.absNum})" else ""
                    val optionInfo = listOf(picked.source, picked.quality).filter { it.isNotBlank() }.joinToString(" • ")
                    val newSub = "T${targetEp.season}E${targetEp.episodeNum}$absTxt — ${targetEp.title}" +
                        (if (localUri != null) " • Offline" else "") +
                        (if (optionInfo.isBlank()) "" else " • $optionInfo")

                    curUrl = newUrl
                    curSubtitle = newSub
                    curExt = targetEp.ext
                    curSeason = targetEp.season
                    curEpNum = targetEp.episodeNum
                    curAbsNum = targetEp.absNum
                    curEpId = targetEp.id
                    curEpTitle = targetEp.title
                    curEpIndex = targetIndex
                    PlayerSession.currentEpisodeIndex = targetIndex

                    activeExt = targetEp.ext
                    activeSeason = targetEp.season
                    activeEpNum = targetEp.episodeNum
                    activeAbsNum = targetEp.absNum
                    activeEpId = targetEp.id
                    activeEpTitle = targetEp.title

                    showNextEpBanner = false
                    nextEpDismissed = false
                    skipSegments = emptyList()
                    activeSkip = null
                    playbackError = null
                    resBadge = ""
                    preferredTracksAppliedForUrl = ""
                    bufferingMsg = "Carregando T${targetEp.season}E${targetEp.episodeNum}..."

                    player.setMediaItem(MediaItem.fromUri(newUrl))
                    player.prepare()
                    player.playWhenReady = true
                    feedbackPill = "T${targetEp.season}E${targetEp.episodeNum}"
                    wakeControls()
                }
            }

            fun switchToChannel(ch: LiveChannel, indexInQueue: Int) {
                mediaSwitchJob?.cancel()
                mediaSwitchJob = scope.launch {
                    val newUrl = try {
                        contentClient.liveUrl(ch.streamId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    if (newUrl.isNullOrBlank()) {
                        feedbackPill = "Canal indisponível"
                        wakeControls()
                        return@launch
                    }
                    curUrl = newUrl
                    curTitle = ch.name
                    curSubtitle = "TV ao Vivo" + ch.originLabel.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
                    curItemId = ch.streamId.toString()
                    curPoster = ch.streamIcon
                    if (indexInQueue >= 0) {
                        curChannelIndex = indexInQueue
                        PlayerSession.currentChannelIndex = indexInQueue
                    }

                    activeItemId = ch.streamId.toString()
                    activeTitle = ch.name
                    activePoster = ch.streamIcon
                    isFav = computeIsFav()

                    playbackError = null
                    reconnectAttempts = 0
                    resBadge = ""
                    preferredTracksAppliedForUrl = ""
                    bufferingMsg = "Sintonizando ${ch.name}..."

                    player.setMediaItem(MediaItem.fromUri(newUrl))
                    player.prepare()
                    player.playWhenReady = true
                    feedbackPill = ch.name
                    wakeControls()
                }
            }

            fun zapChannel(delta: Int) {
                if (initType != "live" || liveChannels.isEmpty()) return
                val baseIdx = if (curChannelIndex >= 0) curChannelIndex else 0
                val nextIdx = (baseIdx + delta + liveChannels.size) % liveChannels.size
                switchToChannel(liveChannels[nextIdx], nextIdx)
            }

            fun toggleFavorite() {
                if (profileId.isBlank() || initType == "twitch") return
                val idInt = curItemId.toIntOrNull() ?: return
                val added = when (initType) {
                    "live" -> {
                        val ch = liveChannels.find { it.streamId == idInt }
                            ?: liveChannels.getOrNull(curChannelIndex)
                            ?: LiveChannel(streamId = idInt, name = curTitle, streamIcon = curPoster)
                        store.toggleFavChannel(profileId, ch)
                    }
                    "vod" -> store.toggleFavVod(profileId, VodItem(streamId = idInt, name = curTitle, streamIcon = curPoster, containerExtension = curExt))
                    "series" -> store.toggleFavSeries(profileId, SeriesItem(seriesId = idInt, name = curTitle, cover = curPoster))
                    else -> false
                }
                isFav = added
                feedbackPill = if (added) "★ Adicionado aos Favoritos" else "Removido dos Favoritos"
            }

            fun retryPlayback() {
                playbackError = null
                reconnectAttempts = 0
                bufferingMsg = "Reconectando..."
                val resumeMs = if (!isLiveContent) currentPosMs else 0L
                player.setMediaItem(MediaItem.fromUri(curUrl))
                player.prepare()
                if (resumeMs > 5_000L) player.seekTo(resumeMs)
                player.playWhenReady = true
            }

            // Auto-load series episode list in background if opened directly (e.g. from Continue Watching)
            LaunchedEffect(initType, curItemId) {
                if (initType == "series" && seriesEpisodes.isEmpty() && curItemId.isNotBlank()) {
                    val sId = curItemId.toIntOrNull() ?: 0
                    if (sId > 0) {
                        val detail = runCatching {
                            contentClient.getSeriesDetail(SeriesItem(sId, curTitle, curPoster))
                        }.getOrNull()
                        if (detail != null && detail.allEpisodes.isNotEmpty()) {
                            PlayerSession.setSeriesQueue(detail, curEpId, curSeason, curEpNum)
                            seriesEpisodes = detail.allEpisodes
                            curEpIndex = PlayerSession.currentEpisodeIndex
                            if (curImdbId.isBlank() && detail.imdbId.isNotBlank()) {
                                curImdbId = detail.imdbId
                            }
                        }
                    }
                } else if (initType == "live" && liveChannels.isEmpty()) {
                    val fetched = runCatching { contentClient.getLiveStreams() }.getOrDefault(emptyList())
                    if (fetched.isNotEmpty()) {
                        val curIdInt = curItemId.toIntOrNull() ?: 0
                        PlayerSession.setLiveQueue(fetched, curIdInt)
                        liveChannels = fetched
                        curChannelIndex = PlayerSession.currentChannelIndex
                    }
                }
            }

            // Live clock ticker (every 15s)
            LaunchedEffect(Unit) {
                while (true) {
                    clockText = currentClockHHmm()
                    delay(15_000L)
                }
            }

            // Back button closes overlays first, then exits player
            BackHandler(enabled = true) {
                when {
                    showChannelDrawer -> showChannelDrawer = false
                    showOptions -> showOptions = false
                    showCastDialog -> showCastDialog = false
                    showNextEpBanner -> {
                        showNextEpBanner = false
                        nextEpDismissed = true
                    }
                    else -> finish()
                }
            }

            // Activity-level D-Pad & Remote Control handler (Hisense-parity!)
            DisposableEffect(
                controlsVisible, showOptions, showCastDialog, showChannelDrawer,
                showNextEpBanner, playbackError, activeSkip, isLiveContent, liveChannels, curChannelIndex
            ) {
                keyEventHandler = { event ->
                    if (isInPip) {
                        false
                    } else if (event.action == KeyEvent.ACTION_DOWN) {
                        when (event.keyCode) {
                            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                                togglePlayPause(); true
                            }
                            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                                player.play(); wakeControls(); true
                            }
                            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                                player.pause(); wakeControls(); true
                            }
                            KeyEvent.KEYCODE_MEDIA_REWIND -> {
                                seekBy(-15_000L); true
                            }
                            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                                seekBy(15_000L); true
                            }
                            KeyEvent.KEYCODE_CHANNEL_UP -> {
                                if (initType == "live") { zapChannel(-1); true } else false
                            }
                            KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                                if (initType == "live") { zapChannel(1); true } else false
                            }
                            else -> {
                                if (showOptions || showCastDialog || showChannelDrawer || showNextEpBanner || playbackError != null) {
                                    false
                                } else if (!controlsVisible) {
                                    when (event.keyCode) {
                                        KeyEvent.KEYCODE_DPAD_CENTER,
                                        KeyEvent.KEYCODE_ENTER,
                                        KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                                            // Hisense parity: OK skips intro immediately when Skip button is visible!
                                            val seg = activeSkip
                                            if (seg != null) {
                                                player.seekTo(seg.endMs)
                                                activeSkip = null
                                                feedbackPill = "${seg.label}!"
                                            } else {
                                                togglePlayPause()
                                            }
                                            true
                                        }
                                        KeyEvent.KEYCODE_SPACE -> {
                                            togglePlayPause(); true
                                        }
                                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                                            if (initType == "live") {
                                                showChannelDrawer = true
                                            } else if (!isLiveContent) {
                                                seekBy(-10_000L)
                                            } else {
                                                wakeControls()
                                            }
                                            true
                                        }
                                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                            if (!isLiveContent) seekBy(10_000L) else wakeControls()
                                            true
                                        }
                                        KeyEvent.KEYCODE_DPAD_UP -> {
                                            if (initType == "live") zapChannel(-1) else wakeControls()
                                            true
                                        }
                                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                                            if (initType == "live") zapChannel(1) else wakeControls()
                                            true
                                        }
                                        else -> false
                                    }
                                } else {
                                    if (event.keyCode != KeyEvent.KEYCODE_BACK) {
                                        interactionNonce++
                                    }
                                    false
                                }
                            }
                        }
                    } else {
                        false
                    }
                }
                onDispose { keyEventHandler = null }
            }

            // Auto-hide controls after 4.5s while playing
            LaunchedEffect(
                controlsVisible, interactionNonce, isPlaying,
                showOptions, showCastDialog, showChannelDrawer, isScrubbing, playbackError
            ) {
                if (controlsVisible && isPlaying && !showOptions && !showCastDialog &&
                    !showChannelDrawer && !isScrubbing && playbackError == null
                ) {
                    delay(4500L)
                    controlsVisible = false
                }
            }

            // Auto-clear feedback pill
            LaunchedEffect(feedbackPill) {
                if (feedbackPill != null) {
                    delay(1400L)
                    feedbackPill = null
                }
            }

            // Focus Play/Pause button when controls appear
            LaunchedEffect(controlsVisible, showOptions, showCastDialog, showChannelDrawer, playbackError) {
                if (controlsVisible && !showOptions && !showCastDialog && !showChannelDrawer && playbackError == null && !isInPip) {
                    delay(60)
                    runCatching { playPauseFocusRequester.requestFocus() }
                }
            }

            // Auto-focus Next Episode button when banner appears
            LaunchedEffect(showNextEpBanner) {
                if (showNextEpBanner) {
                    delay(80)
                    runCatching { nextEpPlayFocusRequester.requestFocus() }
                }
            }

            // Auto-focus Retry button on error
            LaunchedEffect(playbackError) {
                if (playbackError != null) {
                    delay(80)
                    runCatching { retryFocusRequester.requestFocus() }
                }
            }

            // Listen to ExoPlayer events (Video size, Playing, Buffering, Ended -> Auto-Play Next Ep, Error -> Auto-Reconnect, Tracks -> Preferred Lang)
            DisposableEffect(player, nextEpisode, curEpIndex, curUrl) {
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
                        if (w > 0 && h > 0) {
                            val ratio = w.toFloat() / h.toFloat()
                            videoAspectRatio = when {
                                ratio < 0.45f -> Rational(9, 20)
                                ratio > 2.35f -> Rational(235, 100)
                                else -> Rational(w, h)
                            }
                            updatePipParams()
                        }
                    }

                    override fun onIsPlayingChanged(playing: Boolean) {
                        isPlaying = playing
                        if (playing) {
                            reconnectAttempts = 0
                            playbackError = null
                        } else if (player.playbackState != Player.STATE_BUFFERING) {
                            controlsVisible = true
                        }
                        updatePipParams()
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        isBuffering = (playbackState == Player.STATE_BUFFERING)
                        if (playbackState == Player.STATE_READY) {
                            reconnectAttempts = 0
                            playbackError = null
                        } else if (playbackState == Player.STATE_ENDED) {
                            val nextEp = nextEpisode
                            if (initType == "series" && nextEp != null) {
                                switchToEpisode(nextEp, curEpIndex + 1, manual = false)
                            } else {
                                controlsVisible = true
                            }
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        if (isLiveContent && reconnectAttempts < 3) {
                            reconnectAttempts++
                            val attempt = reconnectAttempts
                            bufferingMsg = "Reconectando ($attempt/3)..."
                            feedbackPill = "Sinal instável — reconectando ($attempt/3)"
                            isBuffering = true
                            scope.launch {
                                delay(1400L)
                                player.setMediaItem(MediaItem.fromUri(curUrl))
                                player.prepare()
                                player.playWhenReady = true
                            }
                        } else {
                            isBuffering = false
                            playbackError = "Não foi possível reproduzir este conteúdo. Verifique a conexão ou tente novamente."
                        }
                    }

                    override fun onTracksChanged(tracks: Tracks) {
                        tracksSnapshot = tracks
                        if (preferredTracksAppliedForUrl != curUrl && tracks.groups.isNotEmpty()) {
                            preferredTracksAppliedForUrl = curUrl
                            applyPreferredTracks(player, tracks, store.state.preferredAudioLang, store.state.preferredSubtitleLang)
                        }
                    }
                }
                player.addListener(listener)
                onDispose { player.removeListener(listener) }
            }

            // Fetch Skip Intro timestamps for series (refetches whenever episode changes)
            LaunchedEffect(initType, curTitle, curSeason, curEpNum, curAbsNum, curImdbId) {
                if (initType == "series") {
                    skipSegments = SkipIntroService.getSegments(curTitle, curSeason, curEpNum, curAbsNum, curImdbId)
                }
            }

            // Smooth 500ms position update, Skip Intro check, Next Episode 20s banner & periodic 10s progress save
            LaunchedEffect(player, skipSegments, nextEpisode, nextEpDismissed, curEpId) {
                var halfSecTicks = 0
                while (true) {
                    delay(500)
                    val posMs = player.currentPosition.coerceAtLeast(0L)
                    val durMs = player.duration.coerceAtLeast(0L)
                    if (!isScrubbing) currentPosMs = posMs
                    durationMs = durMs
                    isPlaying = player.isPlaying

                    activeSkip = skipSegments.firstOrNull { posMs in it.startMs..(it.endMs - 1500) }

                    // Next Episode Banner during the last 20 seconds of a series episode
                    if (initType == "series" && nextEpisode != null && !nextEpDismissed &&
                        durMs > 60_000L && (durMs - posMs) in 1_000L..20_000L
                    ) {
                        showNextEpBanner = true
                    }

                    halfSecTicks++
                    if (halfSecTicks % 20 == 0 && profileId.isNotBlank() && durMs > 10_000) {
                        saveProgressNow(
                            profileId, activeType, activeItemId, activeTitle, activePoster, activeExt,
                            activeSeason, activeEpNum, activeAbsNum, activeEpId, activeEpTitle,
                            posMs / 1000, durMs / 1000
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        if (!showOptions && !showCastDialog && !showChannelDrawer && playbackError == null) {
                            controlsVisible = !controlsVisible
                            if (controlsVisible) interactionNonce++
                        }
                    }
            ) {
                // Pure video surface
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            this.player = player
                            useController = false
                            setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                        }
                    },
                    update = { view ->
                        view.useController = false
                        view.resizeMode = when (aspectMode) {
                            "zoom" -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                            "fill" -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )

                // Buffering spinner + status message
                if (isBuffering && !isInPip && playbackError == null) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xBB090C12))
                            .padding(horizontal = 24.dp, vertical = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(
                            color = LumaColors.Accent,
                            strokeWidth = 4.dp,
                            modifier = Modifier.size(44.dp)
                        )
                        Text(bufferingMsg, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    }
                }

                // Floating feedback pill (+10s, +30s, +1m, Favoritado, Pular Abertura!, etc.)
                if (!isInPip && feedbackPill != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 86.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color(0xDD090C12))
                            .border(1.5.dp, LumaColors.Accent, RoundedCornerShape(999.dp))
                            .padding(horizontal = 20.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = feedbackPill ?: "",
                            color = Color.White,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 16.sp
                        )
                    }
                }

                // Unified TV + Touch Controls Overlay
                AnimatedVisibility(
                    visible = !isInPip && controlsVisible && playbackError == null && !showChannelDrawer,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.fillMaxSize()
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        // Top gradient scrim
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(135.dp)
                                .align(Alignment.TopCenter)
                                .background(Brush.verticalGradient(listOf(Color(0xE005080F), Color.Transparent)))
                        )

                        // Bottom gradient scrim
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(210.dp)
                                .align(Alignment.BottomCenter)
                                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xF205080F))))
                        )

                        // Top Bar: Back + Title / Resolution / "Termina às HH:MM" + Actions + Clock
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.TopCenter)
                                .padding(horizontal = 24.dp, vertical = 18.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xCC0F172A))
                                        .tvFocusRing(999.dp)
                                        .clickable { finish() },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Rounded.ArrowBack,
                                        contentDescription = "Voltar",
                                        tint = Color.White,
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            text = curTitle,
                                            color = Color.White,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 18.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (resBadge.isNotEmpty()) {
                                            Text(
                                                text = resBadge,
                                                color = Color(0xFF38BDF8),
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.ExtraBold,
                                                modifier = Modifier
                                                    .background(Color(0xDD0F172A), RoundedCornerShape(6.dp))
                                                    .padding(horizontal = 8.dp, vertical = 2.dp)
                                            )
                                        }
                                        if (!isLiveContent && durationMs > 0L) {
                                            val endsTxt = formatEndsAtMs(durationMs - currentPosMs)
                                            if (endsTxt.isNotEmpty()) {
                                                Text(
                                                    text = endsTxt,
                                                    color = Color(0xFFE2E8F0),
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    modifier = Modifier
                                                        .background(Color(0xAA0F172A), RoundedCornerShape(6.dp))
                                                        .padding(horizontal = 8.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                    }
                                    if (curSubtitle.isNotBlank()) {
                                        Text(
                                            text = curSubtitle,
                                            color = Color(0xFFCBD5E1),
                                            fontSize = 13.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (pipSupported) {
                                    PlayerPillButton(label = "⧉ PiP") { enterPipModeIfSupported() }
                                }
                                PlayerPillButton(
                                    label = "📺 Transmitir",
                                    highlighted = activeCastDevice != null
                                ) {
                                    showCastDialog = true
                                    scanningCast = true
                                    castStatusMsg = null
                                    scope.launch {
                                        castDevices = DlnaCaster.discoverDevices()
                                        scanningCast = false
                                    }
                                }
                                Text(
                                    text = clockText,
                                    color = Color(0xFFE2E8F0),
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 15.sp,
                                    modifier = Modifier.padding(start = 6.dp)
                                )
                            }
                        }

                        // Bottom Area: Seekbar on top + Playback Controls directly below (keeps video center clean)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.BottomCenter)
                                .padding(horizontal = 28.dp, vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (isLiveContent) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(10.dp)
                                                .clip(CircleShape)
                                                .background(Color(0xFFEF4444))
                                        )
                                        Text(
                                            text = if (initType == "twitch") "TWITCH AO VIVO" else "AO VIVO",
                                            color = Color.White,
                                            fontWeight = FontWeight.ExtraBold,
                                            fontSize = 14.sp
                                        )
                                        if (initType == "live") {
                                            Text(
                                                text = "• ◀ Mini-Lista  •  ▲▼ Trocar Canal",
                                                color = Color(0xFF94A3B8),
                                                fontSize = 12.sp
                                            )
                                        }
                                    }

                                    if (initType == "live" && liveChannels.isNotEmpty()) {
                                        PlayerPillButton(label = "☰ Canais") {
                                            showChannelDrawer = true
                                        }
                                    }
                                }
                            } else {
                                val displayedPos = if (isScrubbing) scrubPosMs else currentPosMs
                                val safeDur = durationMs.coerceAtLeast(1L)
                                val sliderFraction = (displayedPos.toFloat() / safeDur.toFloat()).coerceIn(0f, 1f)
                                var seekBarFocused by remember { mutableStateOf(false) }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = formatTimeMs(displayedPos),
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp
                                    )
                                    Text(
                                        text = formatTimeMs(durationMs),
                                        color = Color(0xFFCBD5E1),
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp
                                    )
                                }

                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .border(
                                            width = if (seekBarFocused) 2.5.dp else 0.dp,
                                            color = if (seekBarFocused) Color.White else Color.Transparent,
                                            shape = RoundedCornerShape(10.dp)
                                        )
                                        .onFocusChanged { seekBarFocused = it.isFocused }
                                        .onPreviewKeyEvent { ev ->
                                            if (ev.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                                                when (ev.nativeKeyEvent.keyCode) {
                                                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                                                        stepSeekbarAccelerated(-1); true
                                                    }
                                                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                                        stepSeekbarAccelerated(1); true
                                                    }
                                                    else -> false
                                                }
                                            } else false
                                        }
                                        .focusable()
                                        .padding(horizontal = 6.dp)
                                ) {
                                    Slider(
                                        value = sliderFraction,
                                        onValueChange = { frac ->
                                            isScrubbing = true
                                            scrubPosMs = (frac * safeDur).toLong()
                                            interactionNonce++
                                        },
                                        onValueChangeFinished = {
                                            player.seekTo(scrubPosMs)
                                            currentPosMs = scrubPosMs
                                            isScrubbing = false
                                            interactionNonce++
                                        },
                                        colors = SliderDefaults.colors(
                                            thumbColor = Color.White,
                                            activeTrackColor = LumaColors.Accent,
                                            inactiveTrackColor = Color(0x55FFFFFF)
                                        ),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }

                            // Playback Controls Row directly below the progress bar + Options on bottom-right
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.align(Alignment.Center),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(20.dp)
                                ) {
                                    if (initType == "series" && prevEpisode != null) {
                                        PlayerCircleControl(
                                            icon = Icons.Rounded.SkipPrevious,
                                            contentDesc = "Episódio anterior",
                                            size = 48.dp,
                                            iconSize = 26.dp,
                                            onClick = { switchToEpisode(prevEpisode, curEpIndex - 1) }
                                        )
                                    }
                                    if (initType == "live" && liveChannels.size > 1) {
                                        PlayerCircleControl(
                                            icon = Icons.Rounded.SkipPrevious,
                                            contentDesc = "Canal anterior",
                                            size = 48.dp,
                                            iconSize = 26.dp,
                                            onClick = { zapChannel(-1) }
                                        )
                                    }
                                    if (!isLiveContent) {
                                        PlayerCircleControl(
                                            icon = Icons.Rounded.Replay10,
                                            contentDesc = "Voltar 10 segundos",
                                            size = 50.dp,
                                            iconSize = 28.dp,
                                            onClick = { seekBy(-10_000L) }
                                        )
                                    }

                                    PlayerCircleControl(
                                        icon = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                        contentDesc = if (isPlaying) "Pausar" else "Reproduzir",
                                        size = 62.dp,
                                        iconSize = 36.dp,
                                        isPrimary = true,
                                        modifier = Modifier.focusRequester(playPauseFocusRequester),
                                        onClick = { togglePlayPause() }
                                    )

                                    if (!isLiveContent) {
                                        PlayerCircleControl(
                                            icon = Icons.Rounded.Forward10,
                                            contentDesc = "Avançar 10 segundos",
                                            size = 50.dp,
                                            iconSize = 28.dp,
                                            onClick = { seekBy(10_000L) }
                                        )
                                    }
                                    if (initType == "live" && liveChannels.size > 1) {
                                        PlayerCircleControl(
                                            icon = Icons.Rounded.SkipNext,
                                            contentDesc = "Próximo canal",
                                            size = 48.dp,
                                            iconSize = 26.dp,
                                            onClick = { zapChannel(1) }
                                        )
                                    }
                                    if (initType == "series" && nextEpisode != null) {
                                        PlayerCircleControl(
                                            icon = Icons.Rounded.SkipNext,
                                            contentDesc = "Próximo episódio",
                                            size = 48.dp,
                                            iconSize = 26.dp,
                                            onClick = { switchToEpisode(nextEpisode, curEpIndex + 1) }
                                        )
                                    }
                                }

                                Box(modifier = Modifier.align(Alignment.CenterEnd)) {
                                    PlayerPillButton(label = "⚙ Opções") {
                                        showOptions = true
                                    }
                                }
                            }
                        }
                    }
                }

                // Skip Intro / Recap / Outro button (Netflix/Hisense style — OK skips directly when OSD is hidden!)
                if (!isInPip && playbackError == null && !showNextEpBanner) activeSkip?.let { seg ->
                    Button(
                        onClick = {
                            player.seekTo(seg.endMs)
                            activeSkip = null
                            feedbackPill = "${seg.label}!"
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF090C12)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 28.dp, bottom = if (controlsVisible) 172.dp else 34.dp)
                            .border(2.5.dp, Color(0xFF38BDF8), RoundedCornerShape(12.dp))
                    ) {
                        Text(
                            text = if (!controlsVisible) "OK • ⏭ ${seg.label}" else "⏭ ${seg.label}",
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 16.sp
                        )
                    }
                }

                // Next Episode Banner (last 20s of a series episode — Hisense parity!)
                if (!isInPip && showNextEpBanner && nextEpisode != null && playbackError == null) {
                    val absTxt = if (nextEpisode.absNum > 0) " (Ep. #${nextEpisode.absNum})" else ""
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 28.dp, bottom = if (controlsVisible) 172.dp else 32.dp)
                            .widthIn(max = 400.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xF00F172A))
                            .border(2.dp, LumaColors.Accent, RoundedCornerShape(16.dp))
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "PRÓXIMO EPISÓDIO",
                            color = LumaColors.Accent,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 12.sp,
                            letterSpacing = 1.sp
                        )
                        Text(
                            text = "T${nextEpisode.season}E${nextEpisode.episodeNum}$absTxt — ${nextEpisode.title}",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = { switchToEpisode(nextEpisode, curEpIndex + 1) },
                                colors = ButtonDefaults.buttonColors(containerColor = LumaColors.Accent, contentColor = Color(0xFF070A10)),
                                modifier = Modifier.focusRequester(nextEpPlayFocusRequester)
                            ) {
                                Text("▶ Assistir Agora", fontWeight = FontWeight.ExtraBold)
                            }
                            OutlinedButton(
                                onClick = {
                                    showNextEpBanner = false
                                    nextEpDismissed = true
                                }
                            ) {
                                Text("Fechar", color = Color.White)
                            }
                        }
                    }
                }

                // Playback Error Modal with "Tentar Novamente" + "Voltar"
                if (!isInPip && playbackError != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xCC05080F)),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            modifier = Modifier
                                .widthIn(max = 440.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(Color(0xFF121722))
                                .border(1.5.dp, Color(0xFF334155), RoundedCornerShape(18.dp))
                                .padding(26.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Text("Erro na reprodução", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 20.sp)
                            Text(playbackError ?: "", color = Color(0xFFCBD5E1), fontSize = 14.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Button(
                                    onClick = { retryPlayback() },
                                    colors = ButtonDefaults.buttonColors(containerColor = LumaColors.Accent, contentColor = Color(0xFF070A10)),
                                    modifier = Modifier.focusRequester(retryFocusRequester)
                                ) {
                                    Text("Tentar Novamente", fontWeight = FontWeight.ExtraBold)
                                }
                                OutlinedButton(onClick = { finish() }) {
                                    Text("Voltar", color = Color.White)
                                }
                            }
                        }
                    }
                }

                // Mini Channel List Drawer (TiviMate / Hisense style — left side for Live TV)
                if (!isInPip && showChannelDrawer && initType == "live") {
                    val favChannels = remember(profileId, isFav, channelDrawerFavOnly) {
                        if (profileId.isNotBlank()) store.dataFor(profileId).favChannels else emptyList()
                    }
                    val shownChannels = if (channelDrawerFavOnly) favChannels else liveChannels
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0x88000000))
                            .clickable { showChannelDrawer = false }
                    ) {
                        Surface(
                            color = Color(0xF50E1420),
                            shape = RoundedCornerShape(topEnd = 18.dp, bottomEnd = 18.dp),
                            modifier = Modifier
                                .align(Alignment.CenterStart)
                                .fillMaxHeight()
                                .width(360.dp)
                                .clickable(enabled = false) {}
                        ) {
                            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = if (channelDrawerFavOnly) "★ Favoritos (${shownChannels.size})" else "Canais (${shownChannels.size})",
                                        color = Color.White,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 18.sp
                                    )
                                    PlayerPillButton(
                                        label = if (channelDrawerFavOnly) "Todos" else "★ Favoritos",
                                        highlighted = channelDrawerFavOnly
                                    ) {
                                        channelDrawerFavOnly = !channelDrawerFavOnly
                                    }
                                }
                                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    itemsIndexed(shownChannels.take(200)) { idx, ch ->
                                        val isCurrent = ch.streamId.toString() == curItemId
                                        val chFav = favChannels.any { it.streamId == ch.streamId }
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(if (isCurrent) Color(0x3338BDF8) else Color(0xFF181F2E))
                                                .tvFocusRing(10.dp)
                                                .clickable {
                                                    showChannelDrawer = false
                                                    val fullIdx = liveChannels.indexOfFirst { it.streamId == ch.streamId }
                                                    switchToChannel(ch, fullIdx)
                                                }
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "${idx + 1}. ${ch.name}",
                                                color = Color.White,
                                                fontWeight = if (isCurrent) FontWeight.ExtraBold else FontWeight.SemiBold,
                                                fontSize = 14.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                                LiveChannelBadge(ch.originLabel)
                                                if (chFav) Text("★", color = LumaColors.Gold, fontWeight = FontWeight.Bold)
                                                if (isCurrent) Text("▶", color = LumaColors.Accent, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Cast / Screen Mirroring Dialog (DLNA TVs + Android Smart View / Cast)
                if (!isInPip && showCastDialog) {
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
                                                .tvFocusRing(10.dp)
                                                .clickable {
                                                    castStatusMsg = "Enviando para ${dev.friendlyName}..."
                                                    scope.launch {
                                                        val ok = DlnaCaster.castMedia(dev, curUrl, curTitle)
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
                if (!isInPip && showOptions) {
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
                            val lang = group.getTrackFormat(trackIndex).language.orEmpty()
                            if (lang.isNotBlank()) store.setPreferredAudioLang(lang)
                        },
                        onSelectSubtitle = { group, trackIndex ->
                            val builder = player.trackSelectionParameters.buildUpon()
                            if (group == null) {
                                builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                store.setPreferredSubtitleLang("off")
                            } else {
                                builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, trackIndex))
                                val lang = group.getTrackFormat(trackIndex).language.orEmpty()
                                if (lang.isNotBlank()) store.setPreferredSubtitleLang(lang)
                            }
                            player.trackSelectionParameters = builder.build()
                        },
                        onDismiss = { showOptions = false }
                    )
                }
            }
        }
    }

    private fun applyPreferredTracks(
        player: ExoPlayer,
        tracks: Tracks,
        prefAudio: String,
        prefSub: String
    ) {
        var builder = player.trackSelectionParameters.buildUpon()
        var changed = false

        if (prefAudio.isNotBlank()) {
            val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
            outer@ for (g in audioGroups) {
                for (i in 0 until g.length) {
                    val lang = g.getTrackFormat(i).language?.lowercase().orEmpty()
                    if (lang.startsWith(prefAudio)) {
                        if (!g.isTrackSelected(i)) {
                            builder = builder.setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
                            changed = true
                        }
                        break@outer
                    }
                }
            }
        }

        if (prefSub == "off") {
            builder = builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            changed = true
        } else if (prefSub.isNotBlank()) {
            val subGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
            outerSub@ for (g in subGroups) {
                for (i in 0 until g.length) {
                    val lang = g.getTrackFormat(i).language?.lowercase().orEmpty()
                    if (lang.startsWith(prefSub)) {
                        builder = builder
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                            .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
                        changed = true
                        break@outerSub
                    }
                }
            }
        }

        if (changed) {
            player.trackSelectionParameters = builder.build()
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
            if (activeProfileId.isNotBlank() && p.duration > 10_000) {
                saveProgressNow(
                    activeProfileId, activeType, activeItemId, activeTitle, activePoster, activeExt,
                    activeSeason, activeEpNum, activeAbsNum, activeEpId, activeEpTitle,
                    p.currentPosition / 1000, p.duration / 1000
                )
            }
            p.pause()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        recreate()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT in Build.VERSION_CODES.O until Build.VERSION_CODES.S) {
            if (exoPlayer?.isPlaying == true) {
                enterPipModeIfSupported()
            }
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPipModeState.value = isInPictureInPictureMode
        if (!isInPictureInPictureMode) {
            hideSystemBars()
        }
    }

    private fun enterPipModeIfSupported() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        ) {
            runCatching {
                enterPictureInPictureMode(buildPipParams())
            }
        }
    }

    private fun updatePipParams() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        ) {
            runCatching {
                setPictureInPictureParams(buildPipParams())
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun buildPipParams(): PictureInPictureParams {
        val isPlaying = exoPlayer?.isPlaying == true
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        val actions = mutableListOf<RemoteAction>()
        if (!isLiveContent) {
            val rewIntent = PendingIntent.getBroadcast(
                this, 101, Intent(ACTION_PIP_REWIND).setPackage(packageName), flags
            )
            actions.add(
                RemoteAction(
                    Icon.createWithResource(this, android.R.drawable.ic_media_rew),
                    "Voltar 10s",
                    "Voltar 10 segundos",
                    rewIntent
                )
            )
        }

        val toggleIntent = PendingIntent.getBroadcast(
            this, 102, Intent(ACTION_PIP_PLAY_PAUSE).setPackage(packageName), flags
        )
        actions.add(
            RemoteAction(
                Icon.createWithResource(
                    this,
                    if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
                ),
                if (isPlaying) "Pausar" else "Reproduzir",
                if (isPlaying) "Pausar vídeo" else "Reproduzir vídeo",
                toggleIntent
            )
        )

        if (!isLiveContent) {
            val ffIntent = PendingIntent.getBroadcast(
                this, 103, Intent(ACTION_PIP_FORWARD).setPackage(packageName), flags
            )
            actions.add(
                RemoteAction(
                    Icon.createWithResource(this, android.R.drawable.ic_media_ff),
                    "Avançar 10s",
                    "Avançar 10 segundos",
                    ffIntent
                )
            )
        }

        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(videoAspectRatio)
            .setActions(actions)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(isPlaying)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(pipReceiver) }
        exoPlayer?.release()
        exoPlayer = null
        if (isFinishing) {
            PlayerSession.clearSeriesQueue()
            PlayerSession.clearLiveQueue()
            PlayerSession.clearContentClient()
        }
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

private fun formatTimeMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%02d:%02d", m, s)
}

private fun currentClockHHmm(): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

private fun formatEndsAtMs(remainingMs: Long): String {
    if (remainingMs <= 10_000L) return ""
    val end = Date(System.currentTimeMillis() + remainingMs)
    val hhmm = SimpleDateFormat("HH:mm", Locale.getDefault()).format(end)
    return "Termina às $hhmm"
}

private fun formatSeekDelta(deltaMs: Long): String {
    val sec = deltaMs / 1000L
    val absSec = kotlin.math.abs(sec)
    val sign = if (sec >= 0) "+" else "-"
    return if (absSec >= 60L && absSec % 60L == 0L) "$sign${absSec / 60}m" else "$sign${absSec}s"
}

@Composable
private fun PlayerPillButton(
    label: String,
    highlighted: Boolean = false,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> LumaColors.Accent
        highlighted -> Color(0xFF0EA5E9)
        else -> Color(0xCC1E293B)
    }
    val textColor = if (focused) Color(0xFF070A10) else Color.White
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .border(
                width = if (focused) 2.5.dp else 1.dp,
                color = if (focused) Color.White else Color(0x33FFFFFF),
                shape = RoundedCornerShape(999.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = textColor,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp,
            maxLines = 1
        )
    }
}

@Composable
private fun PlayerCircleControl(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDesc: String,
    size: androidx.compose.ui.unit.Dp,
    iconSize: androidx.compose.ui.unit.Dp,
    isPrimary: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> Color.White
        isPrimary -> Color(0xDD0EA5E9)
        else -> Color(0xBB0F172A)
    }
    val tint = if (focused) Color(0xFF070A10) else Color.White
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(bg)
            .border(
                width = if (focused) 3.5.dp else 1.5.dp,
                color = if (focused) LumaColors.Accent else Color(0x55FFFFFF),
                shape = CircleShape
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDesc,
            tint = tint,
            modifier = Modifier.size(iconSize)
        )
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
                            val selected = aspectMode == id
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) LumaColors.Accent else Color(0xFF181F2E))
                                    .tvFocusRing(10.dp)
                                    .clickable { onSelectAspect(id) }
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    lbl,
                                    color = if (selected) Color(0xFF070A10) else Color.White,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp
                                )
                            }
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
                                .tvFocusRing(10.dp)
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
                                .tvFocusRing(10.dp)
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
                                .tvFocusRing(10.dp)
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
