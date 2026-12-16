package com.nuvio.app.features.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material3.Icon
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.AppIconResource
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.appIconPainter
import com.nuvio.app.core.ui.NuvioStatusModal
import com.nuvio.app.core.ui.NuvioIconActionButton
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.addons.resolveLearningTranslationServiceLetter
import com.nuvio.app.core.ui.LocalFold
import com.nuvio.app.features.p2p.P2pStreamingState
import com.nuvio.app.features.party.PartyRepository
import com.nuvio.app.features.p2p.formatP2pMegabytes
import com.nuvio.app.features.p2p.formatP2pSpeed
import com.nuvio.app.features.player.skip.internalSkipAction
import com.nuvio.app.features.servers.ServerStreams
import com.nuvio.app.features.streams.streamAddonInstanceId
import com.nuvio.app.features.usenet.UsenetPlayback
import com.nuvio.app.features.wordbook.WordbookDialog
import com.nuvio.app.features.wordbook.WordbookEntry
import com.nuvio.app.features.wordbook.WordbookRepository
import com.nuvio.app.isIos
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun PlayerScreenRuntime.RenderPlayerRuntimeUi(
    partyPanelWidth: Dp,
    partyPanelInset: Dp,
    dockPartyPanel: Boolean,
    learningMode: Boolean,
    containerHeight: Dp,
) {
    val runtime = this
    val exportSubtitleSrt = rememberPlayerSubtitleSrtExporter()
    var showSubtitleAutomationSettingsDialog by remember { mutableStateOf(false) }
    var showRelayDialog by remember { mutableStateOf(false) }
    var showWordbookDialog by remember { mutableStateOf(false) }
    var showClearSubtitleCacheConfirmation by remember { mutableStateOf(false) }
    var isClearingSubtitleCache by remember { mutableStateOf(false) }
    var subtitleCacheClearMessage by remember { mutableStateOf<String?>(null) }
    var learningSeekRequestId by remember { mutableStateOf(0L) }
    var learningSeekTargetMs by remember { mutableStateOf<Long?>(null) }
    val settingsCoroutineScope = rememberCoroutineScope()
    val importSubtitleLauncher = rememberImportedSubtitlePickerLauncher { result ->
        result.onSuccess { record ->
            settingsCoroutineScope.launch {
                applyImportedSubtitleRecord(record)
                PlayerLearningSubtitleState.showPanelMessage(
                    getString(Res.string.player_import_subtitle_success, record.fileName),
                )
            }
        }.onFailure {
            settingsCoroutineScope.launch {
                PlayerLearningSubtitleState.showPanelMessage(
                    getString(Res.string.player_import_subtitle_failed),
                )
            }
        }
    }
    val isInPip = rememberIsInPictureInPicture()
    // Lock screen / background pauses the learning pipeline's continuous
    // work (per-frame highlight position, embedded extraction): nobody sees
    // the panel then, and on a throttled SoC it starves torrent playback.
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val isPlayerUiVisible = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    LaunchedEffect(isPlayerUiVisible) {
        PlayerLearningSubtitleState.setUiVisible(isPlayerUiVisible)
    }
    val displayedPositionMs = scrubbingPositionMs ?: playbackSnapshot.positionMs
    val smoothLearningPositionMs = rememberSmoothLearningPositionMs(
        snapshotPositionMs = playbackSnapshot.positionMs,
        isPlaying = playbackSnapshot.isPlaying,
        playbackSpeed = playbackSnapshot.playbackSpeed,
        durationMs = playbackSnapshot.durationMs,
        enabled = isPlayerUiVisible && !isInPip &&
            (learningMode || playerSettingsUiState.landscapeLearningModeEnabled),
    )
    val displayedLearningPositionMs = scrubbingPositionMs ?: smoothLearningPositionMs
    val isEpisode = activeSeasonNumber != null && activeEpisodeNumber != null
    val currentGestureFeedback = liveGestureFeedback ?: gestureFeedback
    val isP2pPlaybackActive = activeTorrentInfoHash != null
    val p2pConnecting = p2pStreamingState as? P2pStreamingState.Connecting
    val p2pStats = p2pStreamingState as? P2pStreamingState.Streaming
    val p2pPeerInfo = p2pStats?.let { stats ->
        org.jetbrains.compose.resources.stringResource(
            nuvio.composeapp.generated.resources.Res.string.player_torrent_peer_info,
            stats.seeds,
            stats.peers,
        )
    }
    val p2pDownloadSpeed = p2pStats?.let { formatP2pSpeed(it.downloadSpeed) }
    val p2pLoadingBytes = p2pStats?.let { maxOf(it.downloadedBytes, it.deliveredBytes) } ?: 0L
    val connectingPeerInfo = p2pConnecting?.let { state ->
        org.jetbrains.compose.resources.stringResource(
            nuvio.composeapp.generated.resources.Res.string.player_torrent_peer_info,
            state.seeds,
            state.peers,
        )
    }
    val p2pInitialLoadingMessage = when {
        !isP2pPlaybackActive || initialLoadCompleted -> null
        p2pConnecting != null -> {
            if (p2pSettingsUiState.hideTorrentStats) {
                p2pConnectingPhaseLabel(p2pConnecting.phase)
            } else {
                org.jetbrains.compose.resources.stringResource(
                    nuvio.composeapp.generated.resources.Res.string.player_torrent_connecting_status,
                    p2pConnectingPhaseLabel(p2pConnecting.phase),
                    connectingPeerInfo.orEmpty(),
                    formatP2pSpeed(p2pConnecting.downloadSpeed),
                )
            }
        }
        p2pStats != null -> {
            if (p2pSettingsUiState.hideTorrentStats) {
                null
            } else {
                org.jetbrains.compose.resources.stringResource(
                    nuvio.composeapp.generated.resources.Res.string.player_torrent_loading_status,
                    formatP2pMegabytes(p2pLoadingBytes),
                    p2pPeerInfo.orEmpty(),
                    p2pDownloadSpeed.orEmpty(),
                )
            }
        }
        else -> org.jetbrains.compose.resources.stringResource(
            nuvio.composeapp.generated.resources.Res.string.player_torrent_starting_engine,
        )
    }
    val bufferedAheadMs = (playbackSnapshot.bufferedPositionMs - playbackSnapshot.positionMs)
        .coerceAtLeast(0L)
    val p2pInitialLoadingProgress = when {
        !isP2pPlaybackActive || initialLoadCompleted || p2pStats == null -> null
        else -> p2pInitialLoadingProgress(
            bufferedAheadMs = bufferedAheadMs,
            downloadedBytes = p2pStats.downloadedBytes,
            deliveredBytes = p2pStats.deliveredBytes,
        )
    }
    val showP2pRebufferStats = isP2pPlaybackActive &&
        initialLoadCompleted &&
        playbackSnapshot.isLoading &&
        p2pStats != null &&
        !p2pSettingsUiState.hideTorrentStats
    val p2pRebufferMessage = when {
        !showP2pRebufferStats -> null
        else -> {
            val bufferedSeconds = ((playbackSnapshot.bufferedPositionMs - playbackSnapshot.positionMs) / 1000L)
                .coerceAtLeast(0L)
            "${bufferedSeconds}s buffered · ${p2pPeerInfo.orEmpty()} · ${p2pDownloadSpeed.orEmpty()}"
        }
    }
    val p2pRebufferProgress = when {
        !showP2pRebufferStats -> null
        else -> {
            val bufferedSeconds = ((playbackSnapshot.bufferedPositionMs - playbackSnapshot.positionMs) / 1000f)
                .coerceAtLeast(0f)
            (bufferedSeconds / 10f).coerceIn(0f, 1f)
        }
    }
    val gestureCallbacks = rememberSurfaceGestureCallbacks()
    val fold = LocalFold.current?.takeIf { !isInPip }
    val density = LocalDensity.current
    val learningVideoAspectRatio = remember(playbackSnapshot.videoWidth, playbackSnapshot.videoHeight) {
        resolveLearningVideoAspectRatio(
            width = playbackSnapshot.videoWidth,
            height = playbackSnapshot.videoHeight,
        )
    }
    val learningVideoHeight = with(density) {
        if (layoutSize.width > 0) (layoutSize.width.toDp() / learningVideoAspectRatio).coerceAtMost(containerHeight)
        else containerHeight * 0.34f
    }
    val videoModifier = when {
        fold != null -> Modifier.fillMaxWidth().height(fold.top)
        learningMode -> Modifier.fillMaxWidth().aspectRatio(learningVideoAspectRatio)
        else -> Modifier.fillMaxSize()
    }
    val panelModifier = if (fold != null) Modifier.fillMaxSize().padding(top = fold.bottom) else Modifier.fillMaxSize()
    // Surface drag gestures (brightness/volume/seek) only apply inside the
    // video area; below it the learning panel owns vertical drags (scrolling).
    val dragGestureAreaHeightPx = with(density) {
        when {
            fold != null -> fold.top.toPx()
            learningMode -> learningVideoHeight.toPx()
            else -> null
        }
    }
    val playbackGesturesEnabled = initialLoadCompleted && errorMessage == null
    // Toggling learning mode is not a subtitle selection, so without this the
    // panel stays empty after re-entering learning mode until a track is
    // re-tapped. On the off->on transition, re-run the current selection's
    // learning registration, mirroring the entry sequence.
    var learningModeWasEnabled by remember { mutableStateOf(playerSettingsUiState.englishLearningEnabled) }
    LaunchedEffect(playerSettingsUiState.englishLearningEnabled) {
        val wasEnabled = learningModeWasEnabled
        learningModeWasEnabled = playerSettingsUiState.englishLearningEnabled
        if (!wasEnabled && playerSettingsUiState.englishLearningEnabled && initialLoadCompleted) {
            reloadLearningSelectionAfterModeEnabled()
        }
    }
    val keyFocusRequester = remember { FocusRequester() }
    LaunchedEffect(keyFocusRequester) {
        keyFocusRequester.requestFocus()
    }

    BindAutoSyncRuntimeEffects() // AutoSync hook

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(end = partyPanelInset)
            .clipToBounds()
            .onSizeChanged { layoutSize = it }
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown || playerControlsLocked) return@onKeyEvent false
                when {
                    event.key == Key.Spacebar -> togglePlayback()
                    event.key == Key.DirectionLeft && playbackGesturesEnabled -> seekBy(-10_000L)
                    event.key == Key.DirectionRight && playbackGesturesEnabled -> seekBy(10_000L)
                    event.key == Key.DirectionUp -> changeVolumeBy(PlayerKeyVolumeStep)
                    event.key == Key.DirectionDown -> changeVolumeBy(-PlayerKeyVolumeStep)
                    else -> return@onKeyEvent false
                }
                true
            }
            .focusRequester(keyFocusRequester)
            .focusable()
            .playerSurfaceTapGestures(
                layoutSize = layoutSize,
                playbackGesturesEnabled = playbackGesturesEnabled,
                playerControlsLockedState = gestureCallbacks.playerControlsLocked,
                onSurfaceTap = gestureCallbacks.onSurfaceTap,
                onSurfaceDoubleTap = gestureCallbacks.onSurfaceDoubleTap,
                activateHoldToSpeedState = gestureCallbacks.activateHoldToSpeed,
                deactivateHoldToSpeedState = gestureCallbacks.deactivateHoldToSpeed,
                revealLockedOverlayState = gestureCallbacks.revealLockedOverlay,
                gestureAreaHeightPx = dragGestureAreaHeightPx,
            )
            .playerSurfaceDragGestures(
                gestureController = gestureController,
                layoutSize = layoutSize,
                playbackGesturesEnabled = playbackGesturesEnabled,
                sideGestureSystemEdgeExclusionPx = sideGestureSystemEdgeExclusionPx,
                horizontalSeekSystemEdgeExclusionPx = horizontalSeekSystemEdgeExclusionPx,
                playerControlsLockedState = gestureCallbacks.playerControlsLocked,
                touchGesturesEnabledState = gestureCallbacks.touchGesturesEnabled,
                isHoldToSpeedGestureActiveState = gestureCallbacks.isHoldToSpeedGestureActive,
                currentPositionMsState = gestureCallbacks.currentPositionMs,
                currentDurationMsState = gestureCallbacks.currentDurationMs,
                deactivateHoldToSpeedState = gestureCallbacks.deactivateHoldToSpeed,
                showHorizontalSeekPreviewState = gestureCallbacks.showHorizontalSeekPreview,
                showBrightnessFeedbackState = gestureCallbacks.showBrightnessFeedback,
                showVolumeFeedbackState = gestureCallbacks.showVolumeFeedback,
                clearLiveGestureFeedbackState = gestureCallbacks.clearLiveGestureFeedback,
                revealLockedOverlayState = gestureCallbacks.revealLockedOverlay,
                commitHorizontalSeekState = gestureCallbacks.commitHorizontalSeek,
                gestureAreaHeightPx = dragGestureAreaHeightPx,
            ),
    ) {
        val playerSurfaceSourceUrl = if (isP2pPlaybackActive) p2pResolvedSourceUrl else activeSourceUrl
        val playbackKey = activePlaybackKey
        val initialPositionRequestKey = currentInitialPositionRequestKey()

        val resolvedAutoEngineState = remember(sourcePlaybackKey) {
            mutableStateOf<AndroidPlaybackEngine?>(null)
        }
        if (!initialLoadCompleted || resolvedAutoEngineState.value == null) {
            resolvedAutoEngineState.value = resolveAutoPlaybackEngine(
                playbackEngineSetting = playerSettingsUiState.androidPlaybackEngine,
                videoId = activeVideoId,
                streamFilename = activeTorrentFilename ?: activeStreamFilename,
                streamName = activeStreamTitle,
                streamDescription = activeStreamSubtitle,
                contentTitle = title,
                genres = playerMeta?.genres.orEmpty(),
                country = playerMeta?.country,
            )
        }
        val resolvedAutoEngine = resolvedAutoEngineState.value

        if (playerSurfaceSourceUrl != null) {
            key(playbackKey) {
                val active = remember { mutableStateOf(true) }
                DisposableEffect(Unit) {
                    onDispose { active.value = false }
                }
                PlatformPlayerSurface(
                    sourceUrl = playerSurfaceSourceUrl,
                    stableCacheIdentity = activeTorrentInfoHash
                        ?.trim()?.lowercase()?.takeIf(String::isNotBlank)
                        ?.let { hash ->
                            val fileIdentity = activeTorrentFileIdx?.let { "index:$it" }
                                ?: activeTorrentFilename?.trim()?.lowercase()?.takeIf(String::isNotBlank)?.let { "name:$it" }
                                ?: "index:unknown"
                            "torrent:$hash:$fileIdentity"
                        },
                    sourceAudioUrl = activeSourceAudioUrl,
                    sourceHeaders = activeSourceHeaders,
                    sourceResponseHeaders = activeSourceResponseHeaders,
                    externalSubtitles = externalSubtitles,
                    streamType = activeStreamType,
                    modifier = videoModifier,
                    playWhenReady = shouldPlay,
                    initialPositionMs = activeInitialPositionMs.takeIf { it > 0L },
                    initialPositionRequestKey = initialPositionRequestKey,
                    resizeMode = if (partyPanelInset > 0.dp) PlayerResizeMode.Fit else resizeMode,
                    playbackEngine = playbackEngineOverride ?: resolvedAutoEngine,
                    onInitialPositionHandled = { key, handled ->
                        if (active.value && playbackKey == activePlaybackKey && key == currentInitialPositionRequestKey()) {
                            initialSeekApplied = handled
                        }
                    },
                    onControllerReady = { controller ->
                        if (active.value && playbackKey == activePlaybackKey) {
                            playerController = controller
                            playerControllerSourceUrl = activeSourceUrl
                        }
                    },
                    onSnapshot = { snapshot ->
                        if (!active.value || !updatePlaybackSnapshot(snapshot, playbackKey)) return@PlatformPlayerSurface
                        refreshAudioTracksIfChanged()
                        if (!snapshot.isLoading) initialLoadCompleted = true
                        if (snapshot.isPlaying && !snapshot.isLoading) UsenetPlayback.onFirstFrame(activeSourceUrl)
                        if (snapshot.isEnded) {
                            shouldPlay = false
                            controlsVisible = !playerControlsLocked
                        }
                    },
                    onError = { message ->
                        if (!active.value || playbackKey != activePlaybackKey) return@PlatformPlayerSurface
                        if (message != null && tryRefreshExpiredLinkAfterError(message)) {
                            return@PlatformPlayerSurface
                        }
                        if (message != null && tryNextUsenetReleaseAfterError(message)) {
                            return@PlatformPlayerSurface
                        }
                        if (message != null && tryFallbackToNextSourceAfterError(message)) {
                            return@PlatformPlayerSurface
                        }
                        // Engine failover is decided here, driven by its own player setting;
                        // the engine's own decoder/MIME retries have already been tried.
                        if (message != null && maybeFailoverPlaybackEngine(resolvedAutoEngine)) {
                            return@PlatformPlayerSurface
                        }
                        errorMessage = message
                        if (message != null) {
                            scrubbingPositionMs = null
                            controlsVisible = !playerControlsLocked
                            removeFailedStreamFromCache()
                        }
                    },
                )
            }
        }

        // Lock screen unloads the learning UI entirely: even with the frame
        // loop paused, a composed panel keeps recomposing on cue publishes,
        // and that work starves lock-screen torrent playback. It recomposes
        // on return and re-aligns to the current cue.
        if (isPlayerUiVisible && playerSettingsUiState.landscapeLearningModeEnabled && !learningMode && !isInPip) {
            LandscapeLearningSubtitleOverlay(
                cues = PlayerLearningSubtitleState.cues,
                positionMs = displayedLearningPositionMs,
                subtitleStyle = playerSettingsUiState.subtitleStyle,
                modifier = if (fold != null) {
                    Modifier.fillMaxWidth().height(fold.top)
                } else {
                    Modifier.fillMaxSize()
                },
            )
        }

        if (isPlayerUiVisible && learningMode && fold == null && !isInPip) {
            LearningSubtitlePanel(
                sourceLabel = buildString {
                    append(title)
                    if (activeSeasonNumber != null && activeEpisodeNumber != null) {
                        append(" S")
                        append(activeSeasonNumber.toString().padStart(2, '0'))
                        append("E")
                        append(activeEpisodeNumber.toString().padStart(2, '0'))
                    }
                    activeEpisodeTitle?.takeIf { it.isNotBlank() }?.let {
                        append(" · ")
                        append(it)
                    }
                },
                translationService = resolveLearningTranslationServiceLetter(addonsUiState.addons),
                cues = PlayerLearningSubtitleState.cues,
                subtitleStyle = playerSettingsUiState.subtitleStyle,
                positionMs = displayedLearningPositionMs,
                isPlaying = playbackSnapshot.isPlaying,
                isScrubbing = scrubbingPositionMs != null,
                seekRequestId = learningSeekRequestId,
                seekRequestPositionMs = learningSeekTargetMs,
                onCueClick = { cue ->
                    playerController?.seekTo(cue.startTimeMs)
                    scrubbingPositionMs = null
                },
                onPlay = { playerController?.play(); shouldPlay = true },
                onPause = { playerController?.pause(); shouldPlay = false },
                onPauseAtCueEnd = { cue ->
                    playerController?.pause()
                    playerController?.seekTo(cue.endTimeMs)
                    scrubbingPositionMs = null
                    shouldPlay = false
                },
                onPrevious = { cue ->
                    playerController?.seekTo(cue.startTimeMs)
                    scrubbingPositionMs = null
                },
                onNext = { cue ->
                    playerController?.seekTo(cue.startTimeMs)
                    scrubbingPositionMs = null
                },
                timelineContent = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp),
                    ) {
                        PlayerTimeline(
                            snapshot = playbackSnapshot,
                            displayedPositionMs = displayedPositionMs,
                            onScrubChange = { positionMs ->
                                isScrubbingTimeline = true
                                scrubbingPositionMs = positionMs
                            },
                            onScrubFinished = { positionMs ->
                                val targetMs = if (isPartyControlLocked) ownSeekTarget(positionMs) else positionMs
                                if (targetMs == null) {
                                    isScrubbingTimeline = false
                                    scrubbingPositionMs = null
                                } else {
                                    finishTimelineScrub(targetMs)
                                    learningSeekTargetMs = targetMs
                                    learningSeekRequestId += 1L
                                    playerController?.seekTo(targetMs)
                                    scheduleProgressSyncAfterSeek()
                                    publishPartyPlayback(positionMs = targetMs)
                                }
                            },
                            chapters = chapters,
                        )
                        Text(
                            text = formatPlaybackRuntime(displayedPositionMs, playbackSnapshot.durationMs, showRemainingTime),
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = (metrics.timeSize.value + 2).sp),
                            color = Color(0xFF505762),
                            modifier = Modifier.align(Alignment.End).padding(end = 12.dp, bottom = 2.dp),
                        )
                    }
                },
                toolbarContent = {
                    PlayerControlActions(
                        playbackSnapshot = playbackSnapshot,
                        displayedPositionMs = displayedPositionMs,
                        showRemainingTime = showRemainingTime,
                        onRuntimeClick = { showRemainingTime = !showRemainingTime },
                        metrics = metrics,
                        resizeMode = resizeMode,
                        onSubtitleClick = {
                            refreshTracks()
                            showSubtitleModal = true
                        },
                        onAudioClick = {
                            refreshTracks()
                            showAudioModal = true
                        },
                        onSourcesClick = if (activeVideoId != null) { { openSourcesPanel() } } else null,
                        onEpisodesClick = if (isSeries) { { openEpisodesPanel() } } else null,
                        onChaptersClick = if (chapters.isNotEmpty()) { { openChaptersPanel() } } else null,
                        onNextEpisodeClick = if (nextEpisodeInfo?.hasAired == true && !nextEpisodeAutoPlaySearching && nextEpisodeAutoPlayCountdown == null) {
                            { if (!partyBlocksControl()) playNextEpisode() }
                        } else null,
                        onSpeedClick = { cyclePlaybackSpeed() },
                        onResizeModeClick = { cycleResizeMode() },
                        onVideoSettingsClick = if (isIos) { { showVideoSettingsModal = true; controlsVisible = true } } else null,
                        onOpenInExternalPlayer = null,
                        onStreamInfoClick = { openStreamInfo() },
                        onSubmitIntroClick = if (isSeries && playerSettingsUiState.introSubmitEnabled && playerSettingsUiState.introDbApiKey.isNotBlank()) {
                            { showSubmitIntroModal = true }
                        } else null,
                        onInteraction = { controlsActivityTick += 1 },
                        showRuntime = false,
                        iconTint = Color(0xFF343A43),
                        showResizeModeAction = false,
                        expandAllActions = true,
                        onSubtitleAutomationSettingsClick = { showSubtitleAutomationSettingsDialog = true },
                        onRelayClick = { showRelayDialog = true },
                        onWordbookClick = { showWordbookDialog = true },
                        onImportSubtitleClick = {
                            importSubtitleLauncher(
                                activeVideoId?.takeIf { it.isNotBlank() }
                                    ?: activeSourceUrl.orEmpty(),
                            )
                        },
                        onDownloadSubtitleClick = {
                            val srt = buildLearningSubtitleSrt(PlayerLearningSubtitleState.cues)
                            if (srt.isNotBlank()) {
                                // Name the export after the source subtitle's
                                // language, resolving the current selection
                                // the same way the subtitle modal does.
                                val sourceLanguage = if (useCustomSubtitles) {
                                    selectedAddonSubtitle?.language
                                } else {
                                    val tracks = serverSubtitleTracks.ifEmpty { subtitleTracks }
                                    val selectedIndex = if (serverSubtitleTracks.isEmpty()) {
                                        selectedSubtitleIndex
                                    } else {
                                        serverSubtitleTracks.firstOrNull { it.isSelected }?.index ?: -1
                                    }
                                    tracks.firstOrNull { it.index == selectedIndex }?.language
                                }
                                exportSubtitleSrt(
                                    learningSubtitleSrtFileName(
                                        title,
                                        activeSeasonNumber,
                                        activeEpisodeNumber,
                                        sourceLanguage,
                                    ),
                                    srt,
                                )
                            }
                        },
                    )
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height((containerHeight - learningVideoHeight).coerceAtLeast(0.dp)),
            )
        }

        AnimatedVisibility(
            visible = playerSettingsUiState.pauseOverlayEnabled && pausedOverlayVisible && !controlsVisible && !playerControlsLocked && fold == null && !learningMode,
            enter = fadeIn(animationSpec = tween(durationMillis = 220)),
            exit = fadeOut(animationSpec = tween(durationMillis = 180)),
        ) {
            PauseMetadataOverlay(
                title = title,
                logo = logo,
                isEpisode = isEpisode,
                seasonNumber = activeSeasonNumber,
                episodeNumber = activeEpisodeNumber,
                episodeTitle = activeEpisodeTitle,
                pauseDescription = activePauseDescription ?: activeStreamSubtitle,
                providerName = activeProviderName,
                metrics = metrics,
                horizontalSafePadding = horizontalSafePadding,
                modifier = Modifier.fillMaxSize(),
            )
        }

        RenderPlayerControls(
            displayedPositionMs = displayedPositionMs,
            isEpisode = isEpisode,
            folded = fold != null,
            learningMode = learningMode && fold == null && !isInPip,
            learningVideoHeight = learningVideoHeight,
            modifier = panelModifier,
        )
        Box(modifier = videoModifier) {
            RenderPlaybackOverlays(
                runtime = runtime,
                displayedPositionMs = displayedPositionMs,
                currentGestureFeedback = currentGestureFeedback,
                p2pInitialLoadingMessage = p2pInitialLoadingMessage,
                p2pInitialLoadingProgress = p2pInitialLoadingProgress,
                showP2pRebufferStats = showP2pRebufferStats,
                p2pRebufferMessage = p2pRebufferMessage,
                p2pRebufferProgress = p2pRebufferProgress,
                folded = fold != null,
            )
        }
    }
    Box(modifier = panelModifier) {
        RenderParty(
            runtime = runtime,
            panelWidth = partyPanelWidth,
            modal = !dockPartyPanel,
            panelVisible = showPartyPanel && !isInPip,
        )
        RenderPlayerModals(displayedPositionMs = displayedPositionMs)
    }

    if (showSubtitleAutomationSettingsDialog) {
        val switchColors = MaterialTheme.nuvio.colors
        Dialog(onDismissRequest = { showSubtitleAutomationSettingsDialog = false }) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("字幕设置", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                        NuvioIconActionButton(
                            icon = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            modifier = Modifier.size(40.dp),
                            tint = MaterialTheme.colorScheme.onSurface,
                            onClick = { showSubtitleAutomationSettingsDialog = false },
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("双语合并", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "自动获取并合并内置双语字幕",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = playerSettingsUiState.bilingualSubtitleMergeEnabled,
                            onCheckedChange = { PlayerSettingsRepository.setBilingualSubtitleMergeEnabled(it) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = switchColors.onAccent,
                                checkedTrackColor = switchColors.accent,
                                uncheckedThumbColor = switchColors.textMuted,
                                uncheckedTrackColor = switchColors.borderDefault,
                            ),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("横屏学习模式", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "横屏时用学习模式的合并双语字幕替代播放器字幕",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = playerSettingsUiState.landscapeLearningModeEnabled,
                            onCheckedChange = { PlayerSettingsRepository.setLandscapeLearningModeEnabled(it) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = switchColors.onAccent,
                                checkedTrackColor = switchColors.accent,
                                uncheckedThumbColor = switchColors.textMuted,
                                uncheckedTrackColor = switchColors.borderDefault,
                            ),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("自动翻译", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "自动翻译外挂字幕；关闭后仅在手动触发时翻译",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = playerSettingsUiState.automaticSubtitleTranslationEnabled,
                            onCheckedChange = { PlayerSettingsRepository.setAutomaticSubtitleTranslationEnabled(it) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = switchColors.onAccent,
                                checkedTrackColor = switchColors.accent,
                                uncheckedThumbColor = switchColors.textMuted,
                                uncheckedTrackColor = switchColors.borderDefault,
                            ),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("实时翻译", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "字幕逐条获取时自动翻译；默认关闭",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = playerSettingsUiState.realTimeSubtitleTranslationEnabled,
                            onCheckedChange = { PlayerSettingsRepository.setRealTimeSubtitleTranslationEnabled(it) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = switchColors.onAccent,
                                checkedTrackColor = switchColors.accent,
                                uncheckedThumbColor = switchColors.textMuted,
                                uncheckedTrackColor = switchColors.borderDefault,
                            ),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("自动弹出翻译检测弹框", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "翻译响应到达时自动打开检测弹框；关闭后仍会记录诊断数据。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = playerSettingsUiState.showTranslationDiagnostics,
                            onCheckedChange = PlayerSettingsRepository::setShowTranslationDiagnostics,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = switchColors.onAccent,
                                checkedTrackColor = switchColors.accent,
                                uncheckedThumbColor = switchColors.textMuted,
                                uncheckedTrackColor = switchColors.borderDefault,
                            ),
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("字幕缓存", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "清除已保存的内置字幕、双语合并和翻译缓存，不会删除播放记录。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        androidx.compose.material3.TextButton(
                            enabled = !isClearingSubtitleCache,
                            onClick = { showClearSubtitleCacheConfirmation = true },
                        ) {
                            if (isClearingSubtitleCache) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Text("清除字幕缓存")
                            }
                        }
                        subtitleCacheClearMessage?.let { message ->
                            Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }

    if (PlayerLearningSubtitleState.showTranslationDiagnostics) {
        val rawResponse = PlayerLearningSubtitleState.currentTranslationRawResponse
        val clipboardManager = LocalClipboardManager.current
        Dialog(onDismissRequest = { PlayerLearningSubtitleState.closeTranslationDiagnostics() }) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("翻译耗时诊断", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "从点击翻译开始计时；时间为累计耗时。下面显示本次请求 URL 和接口原始返回。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (rawResponse != null) {
                        Text("请求 URL", style = MaterialTheme.typography.titleSmall)
                        Text(
                            rawResponse.requestUrl,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            androidx.compose.material3.TextButton(
                                onClick = { clipboardManager.setText(AnnotatedString(rawResponse.requestUrl)) },
                            ) { Text("复制 URL") }
                            androidx.compose.material3.TextButton(
                                onClick = {
                                    clipboardManager.setText(
                                        AnnotatedString(PlayerLearningSubtitleState.buildTranslationDiagnosticsText())
                                    )
                                },
                            ) { Text("复制全部诊断") }
                        }
                        Text(
                            "HTTP ${rawResponse.httpCode} · 字幕 ${rawResponse.cueCount} 条 · 响应体 ${rawResponse.body.length} 字符",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            "等待响应头：${rawResponse.headerWaitMs} ms   读取响应体：${rawResponse.bodyReadMs} ms   请求总计：${rawResponse.totalRequestMs} ms",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().height(340.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(PlayerLearningSubtitleState.translationDiagnosticEvents) { index, event ->
                            Row(verticalAlignment = Alignment.Top) {
                                Text(
                                    "${event.elapsedMs} ms",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.width(76.dp),
                                )
                                Column {
                                    Text("${index + 1}. ${event.label}", style = MaterialTheme.typography.bodyMedium)
                                    if (event.detail.isNotBlank()) {
                                        Text(event.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                        item {
                            Text("接口返回原文", style = MaterialTheme.typography.titleSmall)
                            Text(
                                rawResponse?.body ?: "尚未收到该批次响应",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        if (rawResponse != null && rawResponse.batchNumber > 1) {
                            androidx.compose.material3.TextButton(
                                onClick = { PlayerLearningSubtitleState.showPreviousTranslationDiagnosticResponse() },
                            ) { Text("上一批") }
                        }
                        if (rawResponse != null && rawResponse.batchNumber < rawResponse.totalBatches) {
                            androidx.compose.material3.TextButton(
                                onClick = { PlayerLearningSubtitleState.showNextTranslationDiagnosticResponse() },
                            ) { Text("下一批") }
                        }
                        androidx.compose.material3.TextButton(
                            onClick = { PlayerLearningSubtitleState.closeTranslationDiagnostics() },
                        ) { Text("关闭") }
                    }
                }
            }
        }
    }

    if (showWordbookDialog) {
        WordbookDialog(onDismiss = { showWordbookDialog = false })
    }

    if (showRelayDialog) {
        SubtitleRelayDialog(
            uploadFileName = learningSubtitleSrtFileName(
                title,
                activeSeasonNumber,
                activeEpisodeNumber,
            ),
            videoKey = activeVideoId?.takeIf { it.isNotBlank() } ?: activeSourceUrl.orEmpty(),
            episodeKey = relayEpisodeKey(
                parentMetaId,
                activeSeasonNumber,
                activeEpisodeNumber,
                activeVideoId,
            ),
            onDismiss = { showRelayDialog = false },
            onBeforeUpload = { persistCurrentSourceSubtitlePreference() },
            onFetched = { record ->
                showRelayDialog = false
                settingsCoroutineScope.launch {
                    applyImportedSubtitleRecord(record)
                    PlayerLearningSubtitleState.showPanelMessage(
                        getString(Res.string.player_import_subtitle_success, record.fileName),
                    )
                }
            },
        )
    }

    if (showClearSubtitleCacheConfirmation) {
        Dialog(onDismissRequest = { if (!isClearingSubtitleCache) showClearSubtitleCacheConfirmation = false }) {
            Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text("清除字幕缓存？", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "这会删除已缓存的内置字幕、双语合并结果和翻译内容。下次播放时需要重新获取或翻译。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        androidx.compose.material3.TextButton(
                            enabled = !isClearingSubtitleCache,
                            onClick = { showClearSubtitleCacheConfirmation = false },
                        ) { Text("取消") }
                        androidx.compose.material3.TextButton(
                            enabled = !isClearingSubtitleCache,
                            onClick = {
                                isClearingSubtitleCache = true
                                settingsCoroutineScope.launch {
                                    val result = runCatching { clearPlayerSubtitleCaches() }
                                    subtitleCacheClearMessage = result.fold(
                                        onSuccess = { "已清除 $it 个字幕缓存文件" },
                                        onFailure = { "清除字幕缓存失败：${it.message ?: "未知错误"}" },
                                    )
                                    isClearingSubtitleCache = false
                                    showClearSubtitleCacheConfirmation = false
                                }
                            },
                        ) { Text("确认清除") }
                    }
                }
            }
        }
    }
}

@Composable
private fun p2pConnectingPhaseLabel(phase: String): String = when (phase) {
    "add_magnet" -> org.jetbrains.compose.resources.stringResource(
        nuvio.composeapp.generated.resources.Res.string.player_torrent_fetching_metadata,
    )
    "prepare_stream", "attach_route" -> org.jetbrains.compose.resources.stringResource(
        nuvio.composeapp.generated.resources.Res.string.player_torrent_preparing_stream,
    )
    else -> org.jetbrains.compose.resources.stringResource(
        nuvio.composeapp.generated.resources.Res.string.player_torrent_starting_engine,
    )
}

private val PlayerScreenRuntime.activeAddonLogo: String?
    get() = addonsUiState.addons.firstNotNullOfOrNull { addon ->
        addon.manifest?.takeIf { addon.streamAddonInstanceId(it.id) == activeProviderAddonId }?.logoUrl
    }

private fun PlayerScreenRuntime.currentInitialPositionRequestKey(): String? {
    val positionMs = activeInitialPositionMs.takeIf { it > 0L } ?: return null
    return "$activePlaybackIdentity:${activeVideoId.orEmpty()}:$positionMs"
}

@Composable
private fun PlayerScreenRuntime.RenderPlayerControls(
    displayedPositionMs: Long,
    isEpisode: Boolean,
    folded: Boolean,
    learningMode: Boolean,
    learningVideoHeight: Dp,
    modifier: Modifier,
) {
    val isInPip = rememberIsInPictureInPicture()
    val partyState by PartyRepository.state.collectAsStateWithLifecycle()
    val partyActive = partyState.party != null
    val playerBadges = rememberPlayerBadges()
    LaunchedEffect(folded) {
        if (folded) {
            controlsVisible = true
            showParentalGuide = false
        }
    }
    AnimatedVisibility(
        visible = (controlsVisible || folded || showParentalGuide) && !playerControlsLocked && !isInPip &&
            !(folded && isPanelOpen),
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        PlayerControlsShell(
            title = title,
            streamTitle = activeStreamTitle,
            providerName = activeProviderName,
            seasonNumber = activeSeasonNumber,
            episodeNumber = activeEpisodeNumber,
            episodeTitle = activeEpisodeTitle,
            playbackSnapshot = playbackSnapshot,
            displayedPositionMs = displayedPositionMs,
            metrics = metrics,
            resizeMode = resizeMode,
            isLocked = playerControlsLocked,
            useLegacyLayout = playerSettingsUiState.useLegacyPlayerLayout,
            showRemainingTime = showRemainingTime,
            onRuntimeClick = { showRemainingTime = !showRemainingTime },
            releaseInfo = metaUiState.meta?.takeIf { it.id == parentMetaId }?.releaseInfo,
            badges = playerBadges,
            hideDetails = activeSkipInterval != null && !skipIntervalDismissed,
            onNextEpisodeClick = if (nextEpisodeInfo?.hasAired == true && !nextEpisodeAutoPlaySearching && nextEpisodeAutoPlayCountdown == null) {
                {
                    if (!partyBlocksControl()) playNextEpisode()
                }
            } else null,
            onInteraction = { controlsActivityTick += 1 },
            showPlaybackControls = controlsVisible,
            onLockToggle = {
                if (playerControlsLocked) unlockPlayerControls() else lockPlayerControls()
            },
            onBack = {
                flushWatchProgress()
                args.onBack()
            },
            onPartyClick = if (PartyRepository.available.collectAsStateWithLifecycle().value) {
                { openPartyPanel() }
            } else {
                null
            },
            partyActive = partyActive,
            onTogglePlayback = { togglePlayback() },
            onSeekBack = { seekBy(-10_000L) },
            onSeekForward = { seekBy(10_000L) },
            onResizeModeClick = { cycleResizeMode() },
            onSpeedClick = { cyclePlaybackSpeed() },
            onSubtitleClick = {
                refreshTracks()
                showSubtitleModal = true
            },
            onAudioClick = {
                refreshTracks()
                showAudioModal = true
            },
            onVideoSettingsClick = if (isIos) {
                {
                    showVideoSettingsModal = true
                    controlsVisible = true
                }
            } else {
                null
            },
            onSourcesClick = if (activeVideoId != null) { { openSourcesPanel() } } else null,
            onEpisodesClick = if (isSeries) { { openEpisodesPanel() } } else null,
            chapters = chapters,
            onChaptersClick = if (chapters.isNotEmpty()) { { openChaptersPanel() } } else null,
            onOpenInExternalPlayer = args.onOpenInExternalPlayer
                ?.takeUnless { ServerStreams.isServerSourceId(activeProviderAddonId) }
                ?.let { openExternal ->
                {
                    val loadedSubtitles = addonSubtitles
                        .takeIf { it.isNotEmpty() }
                        ?.map { sub ->
                            SubtitleInput(
                                url = sub.url,
                                name = buildString {
                                    if (!sub.addonName.isNullOrBlank()) append("[${sub.addonName}] ")
                                    append(sub.display)
                                },
                                lang = sub.language,
                            )
                        }
                    PlayerStreamsRepository.pauseSearchForPlayback()
                    openExternal(
                        ExternalPlayerPlaybackRequest(
                            sourceUrl = activeSourceUrl,
                            title = title,
                            streamTitle = activeStreamTitle,
                            sourceHeaders = activeSourceHeaders,
                            resumePositionMs = playbackSnapshot.positionMs,
                            durationMs = playbackSnapshot.durationMs.takeIf { it > 0L },
                            playbackSession = playbackSession,
                            subtitles = loadedSubtitles,
                            season = activeSeasonNumber,
                            episode = activeEpisodeNumber,
                            episodeTitle = activeEpisodeTitle,
                        ),
                    )
                }
            },
            onSubmitIntroClick = if (
                isSeries &&
                playerSettingsUiState.introSubmitEnabled &&
                playerSettingsUiState.introDbApiKey.isNotBlank()
            ) {
                { showSubmitIntroModal = true }
            } else {
                null
            },
            onSwitchEngineClick = if (playerController?.playbackEngine != null) {
                { showSwitchEngineConfirm = true }
            } else {
                null
            },
            learningTranslationService = resolveLearningTranslationServiceLetter(addonsUiState.addons),
            onLearningModeClick = if (
                !isIos &&
                !playerSettingsUiState.externalPlayerEnabled &&
                playerSettingsUiState.androidPlaybackEngine != AndroidPlaybackEngine.Libmpv &&
                !isInPip
            ) {
                { PlayerSettingsRepository.setEnglishLearningEnabled(!learningMode) }
            } else {
                null
            },
            onStreamInfoClick = { openStreamInfo() },
            parentalWarnings = parentalWarnings,
            showParentalGuide = showParentalGuide,
            onParentalGuideAnimationComplete = { showParentalGuide = false },
            onScrubChange = { positionMs ->
                isScrubbingTimeline = true
                scrubbingPositionMs = positionMs
            },
            onScrubFinished = { positionMs ->
                val targetMs = if (isPartyControlLocked) ownSeekTarget(positionMs) else positionMs
                if (targetMs == null) {
                    isScrubbingTimeline = false
                    scrubbingPositionMs = null
                } else {
                    finishTimelineScrub(targetMs)
                    playerController?.seekTo(targetMs)
                    scheduleProgressSyncAfterSeek()
                    publishPartyPlayback(positionMs = targetMs)
                }
            },
            horizontalSafePadding = horizontalSafePadding,
            centerControlsAreaHeight = learningVideoHeight.takeIf { learningMode },
            modifier = modifier,
            foldLayout = folded,
            gestureController = gestureController,
            onWake = {
                controlsVisible = true
                controlsActivityTick += 1
            },
        )
    }
    AnimatedVisibility(
        visible = folded && playerControlsLocked && !isInPip,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        FoldLockedControls(
            onUnlock = { unlockPlayerControls() },
            modifier = modifier,
        )
    }
}

@Composable
private fun BoxScope.RenderPlaybackOverlays(
    runtime: PlayerScreenRuntime,
    displayedPositionMs: Long,
    currentGestureFeedback: GestureFeedbackState?,
    p2pInitialLoadingMessage: String?,
    p2pInitialLoadingProgress: Float?,
    showP2pRebufferStats: Boolean,
    p2pRebufferMessage: String?,
    p2pRebufferProgress: Float?,
    folded: Boolean,
) {
    runtime.run {
        PlayerPlaybackOverlays(
            playerControlsLocked = playerControlsLocked,
            useLegacyLayout = playerSettingsUiState.useLegacyPlayerLayout,
            lockedOverlayVisible = lockedOverlayVisible && !folded,
            showRemainingTime = showRemainingTime,
            playbackSnapshot = playbackSnapshot,
        displayedPositionMs = displayedPositionMs,
        metrics = metrics,
        horizontalSafePadding = horizontalSafePadding,
        onUnlock = { unlockPlayerControls() },
        showOpeningOverlay = playerSettingsUiState.showLoadingOverlay && !initialLoadCompleted && errorMessage == null,
        backdropArtwork = background ?: poster,
        logo = logo,
        title = title,
        onBackWithProgress = {
            flushWatchProgress()
            args.onBack()
        },
        openingLoadingMessage = if (playerSettingsUiState.showPlayerLoadingStatus) {
            p2pInitialLoadingMessage ?: playerLoadingStatusMessage(
                showStatus = true,
                controllerReady = playerController != null,
                snapshot = playbackSnapshot,
            )
        } else null,
        p2pInitialLoadingProgress = p2pInitialLoadingProgress,
        showP2pRebufferStats = showP2pRebufferStats,
        p2pRebufferMessage = p2pRebufferMessage,
        p2pRebufferProgress = p2pRebufferProgress,
        currentGestureFeedback = currentGestureFeedback,
        renderedGestureFeedback = renderedGestureFeedback,
        initialLoadCompleted = initialLoadCompleted,
        pausedOverlayVisible = pausedOverlayVisible,
        activeSkipInterval = activeSkipInterval,
        skipsToPostCredits = activeSkipInterval?.internalSkipAction(skipIntervals, playbackSnapshot.durationMs)?.skipsToPostCredits == true,
        skipIntervalDismissed = skipIntervalDismissed,
        controlsVisible = controlsVisible,
        onSkipInterval = { interval ->
            interval.internalSkipAction(skipIntervals, playbackSnapshot.durationMs)?.let { action ->
                val durationMs = playbackSnapshot.durationMs
                val requestedMs = if (durationMs > 0L) action.targetMs.coerceAtMost(durationMs - 1) else action.targetMs
                val seekMs = if (isPartyControlLocked) ownSeekTarget(requestedMs) else requestedMs
                if (seekMs != null) {
                    playerController?.seekTo(seekMs)
                    scheduleProgressSyncAfterSeek()
                    publishPartyPlayback(positionMs = seekMs)
                    skipIntervalDismissed = true
                }
            }
        },
        onDismissSkipInterval = { skipIntervalDismissed = true },
        sliderEdgePadding = sliderEdgePadding,
        overlayBottomPadding = overlayBottomPadding,
        isSeries = isSeries,
        nextEpisodeInfo = nextEpisodeInfo,
        showNextEpisodeCard = showNextEpisodeCard,
        nextEpisodeAutoPlaySearching = nextEpisodeAutoPlaySearching,
        nextEpisodeAutoPlaySourceName = nextEpisodeAutoPlaySourceName,
        nextEpisodeAutoPlayCountdown = nextEpisodeAutoPlayCountdown,
        blurUnwatchedEpisodes = metaScreenSettingsUiState.blurUnwatchedEpisodes,
        onPlayNextEpisode = {
            if (!partyBlocksControl()) playNextEpisode()
        },
        onDismissNextEpisode = {
            cancelNextEpisodeAutoPlay()
            nextEpisodeCardDismissed = true
            showNextEpisodeCard = false
        },
        errorMessage = errorMessage,
            onDismissError = {
                flushWatchProgress()
                args.onBack()
            },
        )
    }
}

@Composable
private fun PlayerScreenRuntime.RenderPlayerModals(displayedPositionMs: Long) {
    PlayerChaptersPanel(
        visible = showChaptersPanel && chapters.isNotEmpty(),
        chapters = chapters,
        positionMs = displayedPositionMs,
        durationMs = playbackSnapshot.durationMs,
        onChapterSelected = { selectChapter(it) },
        onDismiss = {
            showChaptersPanel = false
            controlsVisible = true
        },
    )
    // The getters below re-filter and re-scan every addon subtitle on each
    // access; this function recomposes per frame during learning playback,
    // so resolve them once per actual input change.
    val cachedVisibleAddonSubtitles = remember(
        addonSubtitles,
        importedAddonSubtitles,
        playerSettingsUiState,
        selectedAddonSubtitleId,
    ) { visibleAddonSubtitles }
    val cachedSelectedAddonSubtitle = remember(
        addonSubtitles,
        importedAddonSubtitles,
        selectedAddonSubtitleId,
    ) { selectedAddonSubtitle }
    val mergePickerTracks = serverSubtitleTracks.ifEmpty { subtitleTracks }.filter { track ->
        track.formatBadge != SubtitleFormatBadge.PGS &&
            track.formatBadge != SubtitleFormatBadge.VOBSUB &&
            track.formatBadge != SubtitleFormatBadge.DVB &&
            (useCustomSubtitles || track.index != selectedSubtitleIndex)
    }
    val selectedAddonForMerge = cachedSelectedAddonSubtitle
    val mergePickerAddons = cachedVisibleAddonSubtitles.filter { addon ->
        !useCustomSubtitles || selectedAddonForMerge == null ||
            addon.selectionKey != selectedAddonForMerge.selectionKey
    }
    val activeMergeOptionId = PlayerLearningSubtitleState.manualMergeTargetOptionId
    val activeMergeLanguageKey = activeMergeOptionId?.let { optionId ->
        mergePickerTracks.firstOrNull { SubtitleSelectionOption.BuiltIn(it).id == optionId }
            ?.let { subtitleLanguageKey(it.language) }
            ?: mergePickerAddons.firstOrNull { SubtitleSelectionOption.Addon(it).id == optionId }
                ?.let { subtitleLanguageKey(it.language) }
    }
    ManualMergeSubtitlePicker(
        visible = PlayerLearningSubtitleState.manualMergePickerVisible,
        subtitleTracks = mergePickerTracks,
        addonSubtitles = mergePickerAddons,
        preferredSubtitleLanguage = playerSettingsUiState.preferredSubtitleLanguage,
        secondaryPreferredSubtitleLanguage = playerSettingsUiState.secondaryPreferredSubtitleLanguage,
        activeOptionId = activeMergeOptionId,
        // An active merge target wins the landing language: reopening the
        // picker should start on the language of the subtitle already
        // merged in. Only with nothing selected does the configured
        // default apply (the translation add-on's target language, else
        // the device language).
        initialLanguageKey = activeMergeLanguageKey
            ?: PlayerLearningSubtitleState.manualMergeDefaultLanguageKey,
        onMergeTargetPicked = { request, optionId ->
            persistManualMergePreference(request)
            PlayerLearningSubtitleState.requestManualMergeTarget(request, optionId)
            PlayerLearningSubtitleState.manualMergePickerVisible = false
        },
        onCancelMerge = {
            persistManualMergePreference(null)
            PlayerLearningSubtitleState.requestManualMergeTarget(null)
        },
        onDismiss = { PlayerLearningSubtitleState.manualMergePickerVisible = false },
    )

    PlayerScreenModalHosts(
        pendingP2pSwitch = pendingP2pSwitch,
        onPendingP2pSwitchChanged = { pendingP2pSwitch = it },
        onP2pEpisodeStreamSelected = { stream, episode, isAutoPlay ->
            switchToP2pEpisodeStream(stream, episode, isAutoPlay)
        },
        onP2pSourceStreamSelected = { stream -> switchToP2pSourceStream(stream) },
        onNextEpisodeAutoPlaySearchingChanged = { nextEpisodeAutoPlaySearching = it },
        onNextEpisodeAutoPlayCountdownChanged = { nextEpisodeAutoPlayCountdown = it },
        onNextEpisodeAutoPlaySourceNameChanged = { nextEpisodeAutoPlaySourceName = it },
        showAudioModal = showAudioModal,
        audioTracks = serverAudioTracks.ifEmpty { audioTracks },
        selectedAudioIndex = serverAudioTracks.firstOrNull { it.isSelected }?.index ?: selectedAudioIndex,
        onAudioTrackSelected = { index ->
            if (serverAudioTracks.isNotEmpty()) {
                selectServerAudioTrack(index)
            } else {
                selectedAudioIndex = index
                persistAudioPreference(audioTracks.firstOrNull { it.index == index })
                playerController?.selectAudioTrack(index)
            }
            scope.launch {
                kotlinx.coroutines.delay(200)
                showAudioModal = false
            }
        },
        onAudioModalDismissed = { showAudioModal = false },
        showAudioDelay = playerController?.supportsAudioDelay == true,
        supportsAssStyleCustomization = playerController?.supportsAssStyleCustomization == true,
        audioDelayMs = audioDelayMs,
        onAudioDelayChanged = { delayMs -> setAudioDelay(delayMs) },
        showAudioAmplification = playerController?.supportsAudioAmplification == true,
        audioAmplificationDb = audioAmplificationDb,
        keepAudioAmplification = playerSettingsUiState.persistAudioAmplification,
        onAudioAmplificationChanged = { db -> setAudioAmplification(db) },
        onKeepAudioAmplificationChanged = { keep -> setKeepAudioAmplification(keep) },
        showCenterMix = centerMixAvailable,
        centerMixLevelDb = centerMixLevelDb,
        onCenterMixLevelChanged = { db -> setCenterMixLevel(db) },
        showNightMode = playerController?.supportsNightMode == true,
        nightMode = playerSettingsUiState.nightMode,
        onNightModeChanged = { mode -> setNightMode(mode) },
        showSubtitleModal = showSubtitleModal,
        subtitleTracks = serverSubtitleTracks.ifEmpty { subtitleTracks },
        selectedSubtitleIndex = if (serverSubtitleTracks.isEmpty()) {
            selectedSubtitleIndex
        } else {
            serverSubtitleTracks.firstOrNull { it.isSelected }?.index ?: -1
        },
        addonSubtitles = cachedVisibleAddonSubtitles,
        selectedAddonSubtitleId = selectedAddonSubtitleId,
        isLoadingAddonSubtitles = isLoadingAddonSubtitles,
        subtitleStyle = activeSubtitleStyle,
        subtitleDelayMs = subtitleDelayMs,
        selectedAddonSubtitle = cachedSelectedAddonSubtitle,
        subtitleAutoSyncState = subtitleAutoSyncState,
        onBuiltInSubtitleTrackSelected = { index ->
            if (serverSubtitleTracks.isNotEmpty() && index >= 0) {
                selectServerSubtitleTrack(index)
            } else {
                val wasCustom = useCustomSubtitles
                isUserExplicitSubtitleSelection = true
                preferredSubtitleSelectionApplied = true
                selectedSubtitleIndex = index
                selectedAddonSubtitleId = null
                useCustomSubtitles = false
                persistInternalSubtitlePreference(subtitleTracks.firstOrNull { it.index == index })
                if (wasCustom) {
                    playerController?.clearExternalSubtitleAndSelect(index)
                } else {
                    playerController?.selectSubtitleTrack(index)
                }
                if (hasBurnedInServerSubtitle) clearServerSubtitleTrack()
            }
        },
        onAddonSubtitleSelected = { addon ->
            isUserExplicitSubtitleSelection = true
            selectedAddonSubtitleId = addon.selectionKey
            selectedSubtitleIndex = -1
            useCustomSubtitles = true
            preferredSubtitleSelectionApplied = true
            persistAddonSubtitlePreference(addon)
            if (playerSettingsUiState.learningDataActive) {
                PlayerLearningSubtitleState.beginLoading(addon.display)
            }
            attachSelectedAddonSubtitleWithAutoSync(addon.url) // AutoSync hook
            if (hasBurnedInServerSubtitle) clearServerSubtitleTrack()
        },
        onFetchAddonSubtitles = { fetchAddonSubtitlesForActiveItem() },
        onSubtitleStyleChanged = { style ->
            if (isAssSubtitleStyleActive) {
                PlayerSettingsRepository.setAssSubtitleStyle(style)
            } else {
                PlayerSettingsRepository.setSubtitleStyle(style)
            }
        },
        onSubtitleDelayChanged = { delayMs -> setSubtitleDelay(delayMs) },
        onSubtitleDelayReset = { setSubtitleDelay(0) },
        onAutoSyncCapture = { captureSubtitleAutoSyncTime() },
        onAutoSyncCueSelected = { cue -> applySubtitleAutoSyncCue(cue) },
        onAutoSyncReload = { loadSubtitleAutoSyncCues(force = true) },
        onSubtitleModalDismissed = { showSubtitleModal = false },
        showVideoSettingsModal = showVideoSettingsModal,
        playerSettings = playerSettingsUiState,
        onVideoSettingsChanged = {
            playerController?.configureIosVideoOutput(PlayerSettingsRepository.uiState.value)
        },
        onVideoSettingsModalDismissed = { showVideoSettingsModal = false },
        showSourcesPanel = showSourcesPanel,
        sourceStreamsState = sourceStreamsState,
        contentTitle = title,
        activeEpisodeTitle = activeEpisodeTitle,
        currentStream = PlayerCurrentStream(
            url = activeSourceUrl,
            name = activeStreamTitle,
            description = activeStreamSubtitle,
            addonId = activeProviderAddonId,
            infoHash = activeStream?.p2pInfoHash ?: activeTorrentInfoHash,
            fileIdx = activeStream?.p2pFileIdx ?: activeTorrentFileIdx,
            filename = activeSourceFilename,
        ),
        onSourceFilterSelected = PlayerStreamsRepository::selectSourceFilter,
        onSourceStreamSelected = { stream -> switchToSource(stream) },
        onReloadSources = {
            val vid = activeVideoId
            if (vid != null) {
                PlayerStreamsRepository.loadSources(
                    type = contentType ?: parentMetaType,
                    parentMetaId = parentMetaId,
                    videoId = vid,
                    season = activeSeasonNumber,
                    episode = activeEpisodeNumber,
                    forceRefresh = true,
                )
            }
        },
        onSourcesPanelDismissed = {
            showSourcesPanel = false
            PlayerStreamsRepository.stopSourcesLoading()
            controlsVisible = true
        },
        isSeries = isSeries,
        showEpisodesPanel = showEpisodesPanel,
        allEpisodes = playerMetaVideos,
        parentMetaType = parentMetaType,
        parentMetaId = parentMetaId,
        activeSeasonNumber = activeSeasonNumber,
        activeEpisodeNumber = activeEpisodeNumber,
        watchProgressByVideoId = watchProgressUiState.byVideoIdForContent(parentMetaId),
        watchedKeys = watchedUiState.watchedKeys,
        blurUnwatchedEpisodes = metaScreenSettingsUiState.blurUnwatchedEpisodes,
        episodeStreamsPanelState = episodeStreamsPanelState,
        episodeStreamsRepoState = episodeStreamsRepoState,
        onEpisodeSelectedForDownload = { episode ->
            selectDownloadedEpisodeForPlayback(
                parentMetaId = parentMetaId,
                episode = episode,
                onDownloadedEpisodeSelected = { item, video -> switchToDownloadedEpisode(item, video) },
            )
        },
        onEpisodeStreamsRequested = { episode ->
            PlayerStreamsRepository.loadEpisodeStreams(
                type = contentType ?: parentMetaType,
                parentMetaId = parentMetaId,
                videoId = episode.id,
                season = episode.season,
                episode = episode.episode,
            )
            episodeStreamsPanelState = EpisodeStreamsPanelState(showStreams = true, selectedEpisode = episode)
        },
        onEpisodeStreamFilterSelected = PlayerStreamsRepository::selectEpisodeStreamsFilter,
        onEpisodeStreamSelected = { stream, episode -> switchToEpisodeStream(stream, episode) },
        onBackToEpisodes = {
            episodeStreamsPanelState = EpisodeStreamsPanelState()
            PlayerStreamsRepository.clearEpisodeStreams()
        },
        onReloadEpisodeStreams = {
            val episode = episodeStreamsPanelState.selectedEpisode
            if (episode != null) {
                PlayerStreamsRepository.loadEpisodeStreams(
                    type = contentType ?: parentMetaType,
                    parentMetaId = parentMetaId,
                    videoId = episode.id,
                    season = episode.season,
                    episode = episode.episode,
                    forceRefresh = true,
                )
            }
        },
        onEpisodesPanelDismissed = {
            showEpisodesPanel = false
            episodeStreamsPanelState = EpisodeStreamsPanelState()
            PlayerStreamsRepository.clearEpisodeStreams()
            controlsVisible = true
        },
        showSubmitIntroModal = showSubmitIntroModal,
        activeVideoId = activeVideoId,
        metaUiState = metaUiState,
        displayedPositionMs = displayedPositionMs,
        submitIntroSegmentType = submitIntroSegmentType,
        onSubmitIntroSegmentTypeChanged = { submitIntroSegmentType = it },
        submitIntroStartTimeStr = submitIntroStartTimeStr,
        onSubmitIntroStartTimeChanged = { submitIntroStartTimeStr = it },
        submitIntroEndTimeStr = submitIntroEndTimeStr,
        onSubmitIntroEndTimeChanged = { submitIntroEndTimeStr = it },
        onSubmitIntroDismissed = { showSubmitIntroModal = false },
        onSubmitIntroSuccess = {
            submitIntroStartTimeStr = "00:00"
            submitIntroEndTimeStr = "00:00"
            submitIntroSegmentType = "intro"
            showSubmitIntroModal = false
        },
    )
    StreamInfoOverlay(
        visible = showStreamInfo,
        addonName = activeProviderName,
        addonLogo = activeAddonLogo,
        streamName = activeStreamTitle,
        streamDescription = activeStreamSubtitle,
        playbackEngine = playerController?.playbackEngine,
        serverPlayback = serverPlaybackSummary(),
        mediaInfo = streamMediaInfo,
        audioTrack = audioTracks.firstOrNull { it.index == selectedAudioIndex },
        subtitleTrack = subtitleTracks.firstOrNull { it.index == selectedSubtitleIndex }.takeIf { !useCustomSubtitles },
        addonSubtitle = cachedSelectedAddonSubtitle.takeIf { useCustomSubtitles },
        onDismiss = { showStreamInfo = false },
    )
    val switchEngineTarget = playerController?.playbackEngine?.switchTarget
    if (switchEngineTarget != null) {
        NuvioStatusModal(
            isVisible = showSwitchEngineConfirm,
            title = stringResource(Res.string.player_engine_switch_title, switchEngineTarget.label),
            message = stringResource(Res.string.player_engine_switch_message),
            confirmText = stringResource(Res.string.action_switch),
            dismissText = stringResource(Res.string.action_cancel),
            onConfirm = {
                showSwitchEngineConfirm = false
                switchPlaybackEngine()
            },
            onDismiss = { showSwitchEngineConfirm = false },
        )
    }
}


/**
 * Landscape learning mode: the player's own subtitle rendering is suppressed
 * upstream, and the learning pipeline's cue at the playhead is drawn over the
 * video instead — a single cue, like ordinary subtitles, but merged bilingual
 * (and converted) rather than the raw track. Text cues render through the
 * app's styled subtitle renderer, so font, colours, background, outline and
 * bottom position follow the user's subtitle style exactly; the only addition
 * over the system look is the learning panel's word-by-word highlight on the
 * source line. Bitmap tracks (PGS/VobSub) draw their decoded images in the
 * original colours; the panel's inversion filter is for its light card only
 * and is not applied here.
 */
@Composable
private fun LandscapeLearningSubtitleOverlay(
    cues: List<LearningSubtitleCue>,
    positionMs: Long,
    subtitleStyle: SubtitleStyleState,
    modifier: Modifier = Modifier,
) {
    val cue = findLearningSubtitleIndex(cues, positionMs)
        .takeIf { it >= 0 }
        ?.let { cues[it] }
        ?: return
    Box(
        modifier = modifier,
        contentAlignment = Alignment.BottomCenter,
    ) {
        if (cue.imagePath != null) {
            Column(
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 26.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                AsyncImage(
                    model = cue.imagePath,
                    contentDescription = null,
                    modifier = imageCueProportionalModifier(
                        cue.imageWidthPx,
                        cue.imageHeightPx,
                        cue.imageCanvasWidthPx,
                    ),
                    contentScale = ContentScale.FillWidth,
                )
                if (cue.translationImagePath != null) {
                    Spacer(Modifier.height(6.dp))
                    AsyncImage(
                        model = cue.translationImagePath,
                        contentDescription = null,
                        modifier = imageCueProportionalModifier(
                            cue.translationImageWidthPx,
                            cue.translationImageHeightPx,
                            cue.translationImageCanvasWidthPx,
                        ),
                        contentScale = ContentScale.FillWidth,
                    )
                }
            }
        } else {
            val sourceText = normalizeLearningSubtitleText(cue.text)
            val translationText = cue.translationText?.let(::normalizeLearningSubtitleText)
            if (sourceText.isBlank() && translationText.isNullOrBlank()) return
            // The word range is computed over the joined highlightable lines
            // (the panel's rule), whose offsets do not line up with the full
            // text when a line is not highlightable — mixed-script cues, such
            // as a bilingual sidecar cue carrying both languages in one cue.
            // Map the range back through each line's start offset in the full
            // text; if either end cannot be placed inside one highlightable
            // line, the highlight is skipped rather than misplaced.
            val sourceLines = sourceText.split('\n')
            val highlightableLines = learningSubtitleHighlightableLines(sourceLines)
            val joinedHighlightableText = sourceLines
                .filterIndexed { index, _ -> highlightableLines[index] }
                .joinToString("\n")
            val activeWordRange = if (sourceText.isNotBlank() && joinedHighlightableText.isNotBlank()) {
                findLearningSubtitleWordRange(
                    text = joinedHighlightableText,
                    startTimeMs = cue.startTimeMs,
                    endTimeMs = learningSubtitleEffectiveEndMs(cue),
                    positionMs = positionMs,
                )?.let { joinedRange ->
                    mapJoinedHighlightRangeToFullText(sourceLines, highlightableLines, joinedRange)
                }
            } else {
                null
            }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                // Same bottom inset the styled overlay uses for native cues.
                val bottomInset = maxHeight * (0.0533f + subtitleStyle.bottomOffset.coerceIn(0, 200) / 1000f)
                Column(
                    modifier = Modifier.fillMaxSize().padding(bottom = bottomInset),
                    verticalArrangement = Arrangement.Bottom,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (sourceText.isNotBlank()) {
                        LandscapeLearningStyledText(
                            text = sourceText,
                            style = subtitleStyle,
                            highlightRange = activeWordRange,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (!translationText.isNullOrBlank()) {
                        StyledSubtitleText(
                            text = translationText,
                            style = subtitleStyle.copy(
                                fontSizeSp = (subtitleStyle.fontSizeSp - 3).coerceAtLeast(10),
                                textColor = subtitleStyle.textColor.copy(
                                    alpha = subtitleStyle.textColor.alpha * 0.75f,
                                ),
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Maps a word range computed over the joined highlightable lines back to
 * offsets in the full text. Each highlightable line keeps its own start
 * offset in both texts; a word never spans lines, so both ends must fall
 * inside the same highlightable line — otherwise the range is dropped.
 */
private fun mapJoinedHighlightRangeToFullText(
    lines: List<String>,
    highlightableLines: List<Boolean>,
    joinedRange: IntRange,
): IntRange? {
    var joinedOffset = 0
    var fullOffset = 0
    lines.forEachIndexed { index, line ->
        val lineLength = line.length
        if (highlightableLines.getOrElse(index) { false }) {
            val joinedLineEnd = joinedOffset + lineLength
            if (joinedRange.first in joinedOffset until joinedLineEnd) {
                if (joinedRange.last !in joinedOffset until joinedLineEnd) return null
                val shift = fullOffset - joinedOffset
                return (joinedRange.first + shift)..(joinedRange.last + shift)
            }
            joinedOffset = joinedLineEnd + 1
        }
        fullOffset += lineLength + 1
    }
    return null
}

/**
 * The styled subtitle renderer with one addition for landscape learning
 * mode: a rounded box around the currently spoken word, like the learning
 * panel's. StyledSubtitleText draws the whole line in one canvas pass and
 * exposes no per-word hook, so this mirrors its measuring and drawing and
 * adds the box from the union of the layout's per-character bounds — one
 * rect per line fragment, so a word that wraps still gets a correct box.
 */
@Composable
private fun LandscapeLearningStyledText(
    text: String,
    style: SubtitleStyleState,
    highlightRange: IntRange?,
    modifier: Modifier = Modifier,
) {
    val fontFamily = rememberSubtitleFontFamily(style.appearance.fontId)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(modifier) {
        val paddingX = with(density) { 8.dp.toPx() }
        val paddingY = with(density) { 4.dp.toPx() }
        val maxTextWidth = (constraints.maxWidth - paddingX * 2).toInt().coerceAtLeast(1)
        val textStyle = TextStyle(
            fontFamily = fontFamily,
            fontSize = style.fontSizeSp.sp,
            fontWeight = if (style.bold) FontWeight.Bold else FontWeight.Normal,
            textAlign = TextAlign.Center,
            textDirection = TextDirection.ContentOrLtr,
        )
        val layout = measurer.measure(
            text = AnnotatedString(text),
            style = textStyle,
            constraints = Constraints(maxWidth = maxTextWidth),
        )
        val textHeight = with(density) { (layout.size.height + paddingY * 2).toDp() }
        val radius = with(density) { style.appearance.backgroundRadius.dp.toPx() }
        val outline = with(density) { style.outlineWidth.dp.toPx() } / 2f
        val shadowSize = with(density) { style.appearance.shadowSize.dp.toPx() }
        // The word box follows the subtitle style like everything else here:
        // its colour is the font colour and its thickness the font outline
        // width (floored so the box never vanishes with a zero outline).
        val boxStroke = (outline * 2).coerceAtLeast(with(density) { 1.dp.toPx() })
        val boxPadX = with(density) { 3.dp.toPx() }
        val boxPadY = with(density) { 1.dp.toPx() }
        val boxRadius = with(density) { 7.dp.toPx() }
        Canvas(
            Modifier.fillMaxWidth().height(textHeight).semantics { this.text = AnnotatedString(text) },
        ) {
            val width = layout.size.width + paddingX * 2
            val boxLeft = (size.width - width) / 2f
            val origin = Offset(boxLeft + paddingX, paddingY)
            drawRoundRect(
                color = style.backgroundColor,
                topLeft = Offset(boxLeft, 0f),
                size = Size(width, size.height),
                cornerRadius = CornerRadius(radius),
            )
            if (style.outlineEnabled && outline > 0) {
                drawText(
                    layout, color = style.outlineColor.copy(alpha = style.outlineColor.alpha * style.textColor.alpha),
                    topLeft = origin, drawStyle = Stroke(outline * 2), shadow = Shadow.None,
                )
            }
            drawText(
                layout, color = style.textColor, topLeft = origin, drawStyle = Fill,
                shadow = if (style.appearance.shadowEnabled) Shadow(
                    color = Color.Black.copy(alpha = style.appearance.shadowOpacity / 100f * style.textColor.alpha),
                    offset = Offset(shadowSize, shadowSize),
                    blurRadius = shadowSize * 2,
                ) else Shadow.None,
            )
            if (highlightRange != null && highlightRange.first <= highlightRange.last &&
                highlightRange.first >= 0 && highlightRange.last < text.length
            ) {
                var fragmentStart = highlightRange.first
                while (fragmentStart <= highlightRange.last) {
                    val line = layout.getLineForOffset(fragmentStart)
                    var fragmentEnd = fragmentStart
                    while (fragmentEnd + 1 <= highlightRange.last &&
                        layout.getLineForOffset(fragmentEnd + 1) == line
                    ) {
                        fragmentEnd++
                    }
                    // The fragment's extent is the union of its characters'
                    // boxes. Endpoint boxes alone assume left-to-right order
                    // (the old width, last char's right minus first char's
                    // left, inverts for RTL text) and cover only part of a
                    // glyph cluster in cursive scripts: for Arabic the box
                    // collapsed to a sliver inside the word.
                    var left = Float.POSITIVE_INFINITY
                    var top = Float.POSITIVE_INFINITY
                    var right = Float.NEGATIVE_INFINITY
                    var bottom = Float.NEGATIVE_INFINITY
                    for (offset in fragmentStart..fragmentEnd) {
                        val charBox = layout.getBoundingBox(offset)
                        if (charBox.width <= 0f || charBox.height <= 0f) continue
                        left = minOf(left, charBox.left)
                        top = minOf(top, charBox.top)
                        right = maxOf(right, charBox.right)
                        bottom = maxOf(bottom, charBox.bottom)
                    }
                    if (left <= right && top <= bottom) {
                        drawRoundRect(
                            color = style.textColor,
                            topLeft = Offset(
                                origin.x + left - boxPadX,
                                origin.y + top - boxPadY,
                            ),
                            size = Size(
                                right - left + boxPadX * 2,
                                bottom - top + boxPadY * 2,
                            ),
                            cornerRadius = CornerRadius(boxRadius),
                            style = Stroke(width = boxStroke),
                        )
                    }
                    fragmentStart = fragmentEnd + 1
                }
            }
        }
    }
}

private data class SmoothPositionAnchor(
    val positionMs: Long,
    val frameMs: Long,
)

/**
 * Smooths the engines' 250 ms position snapshots for the learning UI only.
 *
 * Feeding the raw snapshot to the word highlight makes it advance in
 * coarse steps and skip short words entirely. While playing, this
 * re-anchors on every snapshot and advances the position per frame at
 * the current playback speed, so the highlight glides word by word.
 * Paused or buffering playback shows the snapshot value unchanged, and
 * a seek re-anchors on the next snapshot. The engine snapshot itself —
 * and every non-learning consumer of it — is untouched.
 */
@Composable
private fun rememberSmoothLearningPositionMs(
    snapshotPositionMs: Long,
    isPlaying: Boolean,
    playbackSpeed: Float,
    durationMs: Long,
    enabled: Boolean,
): Long {
    var anchor by remember { mutableStateOf(SmoothPositionAnchor(snapshotPositionMs, -1L)) }
    var smoothPositionMs by remember { mutableStateOf(snapshotPositionMs) }

    // Re-anchor on every fresh snapshot, on play/pause changes, on speed
    // changes (the old speed is baked into the elapsed window), and when the
    // highlight becomes visible again after a lock-screen pause.
    LaunchedEffect(snapshotPositionMs, isPlaying, playbackSpeed, enabled) {
        anchor = SmoothPositionAnchor(snapshotPositionMs, -1L)
        if (!isPlaying) {
            smoothPositionMs = snapshotPositionMs
        }
    }

    LaunchedEffect(isPlaying, playbackSpeed, enabled) {
        if (!isPlaying || !enabled) return@LaunchedEffect
        while (true) {
            withFrameMillis { frameMs ->
                if (!PlayerLearningSubtitleState.uiVisible.value) {
                    PlayerLearningSubtitleState.lockDiagFrame()
                }
                val current = anchor
                if (current.frameMs < 0L) {
                    anchor = current.copy(frameMs = frameMs)
                    smoothPositionMs = current.positionMs
                } else {
                    val advancedMs = ((frameMs - current.frameMs) * playbackSpeed).toLong()
                    val candidate = current.positionMs + advancedMs
                    smoothPositionMs = if (durationMs > 0L) {
                        candidate.coerceIn(0L, durationMs)
                    } else {
                        candidate.coerceAtLeast(0L)
                    }
                }
            }
        }
    }

    return smoothPositionMs
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LearningSubtitlePanel(
    sourceLabel: String,
    translationService: String,
    cues: List<LearningSubtitleCue>,
    subtitleStyle: SubtitleStyleState,
    positionMs: Long,
    isPlaying: Boolean,
    isScrubbing: Boolean,
    seekRequestId: Long,
    seekRequestPositionMs: Long?,
    onCueClick: (LearningSubtitleCue) -> Unit,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onPauseAtCueEnd: (LearningSubtitleCue) -> Unit,
    onPrevious: (LearningSubtitleCue) -> Unit,
    onNext: (LearningSubtitleCue) -> Unit,
    timelineContent: @Composable () -> Unit,
    toolbarContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val prefixMaxEndMs = remember(cues) {
        buildLearningSubtitlePrefixMaxEndMs(cues)
    }
    val activeIndex = remember(cues, prefixMaxEndMs, positionMs) {
        findLearningSubtitleIndex(cues, prefixMaxEndMs, positionMs)
    }
    // Highlighting and list navigation are separate: a subtitle gap has no active cue,
    // but playback still has a meaningful position in the subtitle timeline.
    val subtitleStatus = PlayerLearningSubtitleState.status
    val translatedCueCount = remember(cues) {
        cues.count { !it.translationText.isNullOrBlank() }
    }
    LaunchedEffect(translatedCueCount) {
        if (translatedCueCount > 0) {
            PlayerLearningSubtitleState.recordTranslationDiagnostic("首条中文显示", "当前已显示译文 ${translatedCueCount} 条")
        }
    }
    val isLiveCapture = PlayerLearningSubtitleState.isLiveCapture
    // Progressive extraction may lag the playhead (e.g. it pauses while the
    // screen is locked); counting/following must not wait for the partial
    // timeline to cover the position. Only the coverage gate is shared with
    // live capture -- seek waiting and cue closing stay live-only below.
    val isPartialCapture = PlayerLearningSubtitleState.isPartialCapture
    val scrollTargetIndex = remember(cues, positionMs, isLiveCapture, prefixMaxEndMs) {
        if (isLiveCapture) findLiveCaptureLearningSubtitleScrollIndex(cues, prefixMaxEndMs, positionMs)
        else findLearningSubtitleScrollIndex(cues, prefixMaxEndMs, positionMs)
    }
    val timelineCoversPosition = subtitleStatus == LearningSubtitleStatus.READY ||
        (cues.lastOrNull()?.endTimeMs ?: Long.MIN_VALUE) >= positionMs
    val displayLineIndex = scrollTargetIndex.takeIf {
        cues.isNotEmpty() && (isLiveCapture || isPartialCapture || timelineCoversPosition)
    }
    val listState = rememberLazyListState()
    var scrollAnchorCueKey by remember { mutableStateOf<String?>(null) }
    var scrollAnchorStartMs by remember { mutableStateOf<Long?>(null) }
    val controlScope = rememberCoroutineScope()
    var repeatCurrentCue by remember { mutableStateOf(false) }
    var repeatDelayMs by remember { mutableStateOf(1_000L) }
    var repeatJob by remember { mutableStateOf<Job?>(null) }
    var repeatCueStartMs by remember { mutableStateOf<Long?>(null) }
    val repeatCue = repeatCueStartMs?.let { startMs -> cues.firstOrNull { it.startTimeMs == startMs } }
    var tappedWordToken by remember { mutableStateOf<String?>(null) }
    var tappedWordSentenceEn by remember { mutableStateOf("") }
    var tappedWordSentenceZh by remember { mutableStateOf("") }
    var tappedWordTimeLabel by remember { mutableStateOf("") }
    var copyMenuCueKey by remember { mutableStateOf<String?>(null) }
    var subtitleSearchOpen by remember { mutableStateOf(false) }
    var subtitleSearchQuery by remember { mutableStateOf("") }
    var subtitleSearchMatchPos by remember { mutableStateOf(-1) }
    val subtitleSearchFocusRequester = remember { FocusRequester() }
    val subtitleSearchMatches = remember(cues, subtitleSearchQuery) {
        val query = subtitleSearchQuery.trim()
        if (query.isEmpty()) {
            emptyList()
        } else {
            cues.indices.filter { index ->
                cues[index].displayText.contains(query, ignoreCase = true)
            }
        }
    }
    val subtitleSearchCurrentCueIndex = subtitleSearchMatches.getOrNull(subtitleSearchMatchPos)
    fun jumpToSubtitleSearchMatch(pos: Int) {
        if (subtitleSearchMatches.isEmpty()) return
        val wrappedPos = ((pos % subtitleSearchMatches.size) + subtitleSearchMatches.size) %
            subtitleSearchMatches.size
        subtitleSearchMatchPos = wrappedPos
        val cueIndex = subtitleSearchMatches[wrappedPos]
        val cue = cues.getOrNull(cueIndex) ?: return
        // Search navigation only scrolls the list; it must not seek playback.
        // Tapping the cue card itself is what jumps the video.
        scrollAnchorCueKey = "${cue.startTimeMs}-${cue.endTimeMs}-${cue.text}"
        scrollAnchorStartMs = cue.startTimeMs
        controlScope.launch { listState.scrollToItem(cueIndex.coerceIn(0, cues.lastIndex)) }
    }
    val clipboardManager = LocalClipboardManager.current
    val currentLineNumber = displayLineIndex?.let { (it + 1).coerceIn(1, cues.size) } ?: 0

    // One effect owns every list scroll. Resolve against the latest cues and retain only
    // a stable cue identity, never an index from an older list.
    var lastObservedPositionMs by remember { mutableStateOf(positionMs) }
    var handledSeekRequestId by remember { mutableStateOf(seekRequestId) }
    var pendingLiveSeekPositionMs by remember { mutableStateOf<Long?>(null) }
    var waitingMarkerScrollPositionMs by remember { mutableStateOf<Long?>(null) }
    val isWaitingForLiveSubtitles = isLiveCapture && pendingLiveSeekPositionMs != null

    LaunchedEffect(cues, positionMs, isScrubbing, seekRequestId, seekRequestPositionMs, isLiveCapture, isPartialCapture, subtitleStatus) {
        if (isScrubbing) return@LaunchedEffect
        val explicitSeek = seekRequestId != handledSeekRequestId && seekRequestPositionMs != null
        val previousPositionMs = lastObservedPositionMs
        val targetPositionMs = if (explicitSeek) {
            handledSeekRequestId = seekRequestId
            seekRequestPositionMs!!.coerceAtLeast(0L)
        } else positionMs
        val isSeek = explicitSeek || (
            targetPositionMs != previousPositionMs &&
                kotlin.math.abs(targetPositionMs - previousPositionMs) > 2_000L
        )
        if (isSeek && isLiveCapture) {
            PlayerLearningSubtitleState.finishLiveCaptureAt(previousPositionMs)
            pendingLiveSeekPositionMs = targetPositionMs
            waitingMarkerScrollPositionMs = null
        }
        lastObservedPositionMs = targetPositionMs

        if (cues.isEmpty()) {
            scrollAnchorCueKey = null
            scrollAnchorStartMs = null
            if (isLiveCapture && (isSeek || pendingLiveSeekPositionMs != null)) pendingLiveSeekPositionMs = targetPositionMs
            return@LaunchedEffect
        }

        val effectivePositionMs = pendingLiveSeekPositionMs ?: targetPositionMs
        val targetIndex = if (isLiveCapture) {
            findLiveCaptureLearningSubtitleScrollIndex(cues, prefixMaxEndMs, effectivePositionMs)
        } else findLearningSubtitleScrollIndex(cues, prefixMaxEndMs, effectivePositionMs)
        val targetCue = cues.getOrNull(targetIndex)

        if (!isLiveCapture && !isPartialCapture) {
            val coversTarget = subtitleStatus == LearningSubtitleStatus.READY ||
                (cues.lastOrNull()?.endTimeMs ?: Long.MIN_VALUE) >= effectivePositionMs
            if (!coversTarget) return@LaunchedEffect
            pendingLiveSeekPositionMs = null
            waitingMarkerScrollPositionMs = null
        } else if (pendingLiveSeekPositionMs != null && targetCue != null) {
            pendingLiveSeekPositionMs = null
            waitingMarkerScrollPositionMs = null
        }

        if (targetCue == null) return@LaunchedEffect
        val targetKey = "${targetCue.startTimeMs}-${targetCue.endTimeMs}-${targetCue.text}"
        if (targetKey != scrollAnchorCueKey || isSeek) {
            // While earlier cues are still being published out of order, the computed
            // target can fall behind the cue the list already rests on (the finder
            // falls back to the newest loaded cue when the playback position is not
            // covered yet). Auto-follow must never drag the list backwards for that;
            // only an actual seek may move it back. The anchor is left untouched so
            // the playback cue re-wins as soon as it is the target again.
            // The suppression applies only to a target that has already ENDED at the
            // playback position (that stale fallback cue). A target still covering
            // the position always wins, even when it starts before the anchor: after
            // seeking into an unloaded stretch the anchor can sit on a future cue,
            // and the cues that fill in behind it during replay must be allowed to
            // pull the list back to the playhead.
            val anchorStartMs = scrollAnchorStartMs
            if (!isSeek && anchorStartMs != null && targetCue.startTimeMs < anchorStartMs &&
                targetCue.endTimeMs <= effectivePositionMs
            ) {
                return@LaunchedEffect
            }
            scrollAnchorCueKey = targetKey
            scrollAnchorStartMs = targetCue.startTimeMs
            listState.scrollToItem(targetIndex.coerceIn(0, cues.lastIndex))
        }
    }
    LaunchedEffect(repeatCurrentCue, repeatCueStartMs, repeatCue?.endTimeMs, positionMs, isPlaying) {
        if (!repeatCurrentCue || !isPlaying || repeatJob != null) return@LaunchedEffect
        val cue = repeatCue ?: return@LaunchedEffect
        // Do not wait for a playback-position snapshot to cross the cue boundary:
        // snapshots can arrive late enough for the next subtitle to become audible.
        // Schedule the stop from the remaining cue duration instead.
        val playbackPositionMs = maxOf(positionMs, cue.startTimeMs)
        val remainingCueMs = (cue.endTimeMs - playbackPositionMs).coerceAtLeast(0L)
        repeatJob = controlScope.launch {
            // Stop slightly before the boundary to absorb coroutine/player command
            // latency, then seek to the exact cue end while paused.
            delay((remainingCueMs - 80L).coerceAtLeast(0L))
            onPauseAtCueEnd(cue)
            delay(repeatDelayMs)
            if (repeatCurrentCue && repeatCueStartMs == cue.startTimeMs) {
                onCueClick(cue)
                onPlay()
            }
            repeatJob = null
        }
    }

    LaunchedEffect(subtitleSearchQuery) {
        subtitleSearchMatchPos = -1
    }
    LaunchedEffect(subtitleSearchOpen) {
        if (subtitleSearchOpen) {
            runCatching { subtitleSearchFocusRequester.requestFocus() }
        }
    }

    Column(
        modifier = modifier
            .background(Color(0xFFF3F4F6))
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        val loadingSubtitleName = PlayerLearningSubtitleState.loadingSubtitleName
        val emptyMessage = when {
            isWaitingForLiveSubtitles -> "Waiting for subtitles..."
            PlayerLearningSubtitleState.isLoadingFromCache -> "Loading from cache..."
            else -> when (PlayerLearningSubtitleState.status) {
            LearningSubtitleStatus.NONE -> "Choose a subtitle in the player's subtitle menu. The list follows your selection."
            LearningSubtitleStatus.LOADING -> loadingSubtitleName?.let { "Loading subtitle: $it" }
                ?: "Loading the selected subtitle..."
            LearningSubtitleStatus.READY -> ""
            LearningSubtitleStatus.PARTIAL -> ""
            LearningSubtitleStatus.UNSUPPORTED -> "The selected track cannot currently be extracted as a complete subtitle list. Try an SRT or VTT external subtitle."
            LearningSubtitleStatus.ERROR -> "The selected subtitle could not be read. Check the subtitle source and try selecting it again."
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // Fixed to the closed-state height (titleSmall line + 8dp
                // vertical padding) so opening search never grows the panel.
                .height(36.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = when {
                    isWaitingForLiveSubtitles -> "Waiting for subtitles"
                    PlayerLearningSubtitleState.isLoadingFromCache -> "Loading from cache"
                    cues.isEmpty() && PlayerLearningSubtitleState.status == LearningSubtitleStatus.LOADING ->
                        "Loading: ${loadingSubtitleName ?: "subtitle"}"
                    cues.isEmpty() -> "Subtitles"
                    PlayerLearningSubtitleState.status == LearningSubtitleStatus.PARTIAL ->
                        "$currentLineNumber/${cues.size} lines · live capture"
                    else -> "$currentLineNumber/${cues.size} lines"
                },
                style = MaterialTheme.typography.titleSmall,
                color = Color(0xFF262A30),
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            if (subtitleSearchOpen) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        // Shorter than the 36dp row, leaving a small gap
                        // above and below without expanding the panel.
                        .height(30.dp)
                        .clip(RoundedCornerShape(percent = 50))
                        .background(Color(0xFFFFFFFF))
                        .border(
                            width = 1.dp,
                            color = Color(0xFFE1E3E7),
                            shape = RoundedCornerShape(percent = 50),
                        )
                        .padding(start = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        if (subtitleSearchQuery.isEmpty()) {
                            Text(
                                text = "搜索字幕",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color(0xFF9299A3),
                            )
                        }
                        BasicTextField(
                            value = subtitleSearchQuery,
                            onValueChange = { subtitleSearchQuery = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = Color(0xFF25282D),
                            ),
                            cursorBrush = SolidColor(Color(0xFF3978C5)),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = { jumpToSubtitleSearchMatch(subtitleSearchMatchPos + 1) },
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(subtitleSearchFocusRequester),
                        )
                    }
                    if (subtitleSearchQuery.isNotBlank()) {
                        Text(
                            text = if (subtitleSearchMatches.isEmpty()) {
                                "无匹配"
                            } else {
                                "${subtitleSearchMatchPos + 1}/${subtitleSearchMatches.size}"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF9299A3),
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .clickable(enabled = subtitleSearchMatches.isNotEmpty()) {
                                jumpToSubtitleSearchMatch(subtitleSearchMatchPos - 1)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.KeyboardArrowUp,
                            contentDescription = "上一个",
                            tint = if (subtitleSearchMatches.isNotEmpty()) {
                                Color(0xFF343A43)
                            } else {
                                Color(0xFFB8BEC8)
                            },
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .clickable(enabled = subtitleSearchMatches.isNotEmpty()) {
                                jumpToSubtitleSearchMatch(subtitleSearchMatchPos + 1)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "下一个",
                            tint = if (subtitleSearchMatches.isNotEmpty()) {
                                Color(0xFF343A43)
                            } else {
                                Color(0xFFB8BEC8)
                            },
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .clickable {
                                subtitleSearchQuery = ""
                                subtitleSearchMatchPos = -1
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = "清除",
                            tint = Color(0xFF9299A3),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
        if (isWaitingForLiveSubtitles && cues.isNotEmpty()) {
            Text(
                text = "Waiting for subtitles at ${formatLearningSubtitleTime(pendingLiveSeekPositionMs ?: positionMs)}...",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF9299A3),
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
            )
        }
        if (cues.isEmpty()) {
            Text(
                text = emptyMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFB8BEC8),
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
            Spacer(Modifier.weight(1f))
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(
                    items = cues,
                    key = { _, cue -> "${cue.startTimeMs}-${cue.endTimeMs}-${cue.text}" },
                ) { index, cue ->
                    val cueKey = "${cue.startTimeMs}-${cue.endTimeMs}-${cue.text}"
                    val subtitleLines = cue.displayText.lines().filter { it.isNotBlank() }
                    // displayText always appends the translation after the source text.
                    // Lines that belong to the translation always take the translation
                    // style — the script classifier below only decides which SOURCE
                    // lines get word highlighting. Without this, a translation line
                    // containing a Latin-script name could out-vote its Han characters
                    // and be misrendered as a source line.
                    val translationLineCount = cue.translationText
                        ?.let(::normalizeLearningSubtitleText)
                        ?.takeIf(String::isNotBlank)
                        ?.lines()
                        ?.count { it.isNotBlank() }
                        ?: 0
                    val highlightableLines = remember(subtitleLines, translationLineCount) {
                        val classified = learningSubtitleHighlightableLines(subtitleLines)
                        if (translationLineCount <= 0) {
                            classified
                        } else {
                            val translationStart = (subtitleLines.size - translationLineCount).coerceAtLeast(0)
                            classified.mapIndexed { lineIndex, highlightable ->
                                highlightable && lineIndex < translationStart
                            }
                        }
                    }
                    val sourceText = remember(subtitleLines, highlightableLines) {
                        subtitleLines.filterIndexed { lineIndex, _ -> highlightableLines[lineIndex] }
                            .joinToString("\n")
                    }
                    val activeWordRange = if (index == activeIndex && sourceText.isNotBlank()) {
                        findLearningSubtitleWordRange(
                            text = sourceText,
                            startTimeMs = cue.startTimeMs,
                            endTimeMs = cue.endTimeMs,
                            positionMs = positionMs,
                        )
                    } else {
                        null
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color(0xFFFFFFFF))
                            .border(
                                width = if (index == subtitleSearchCurrentCueIndex) {
                                    1.5.dp
                                } else if (index == activeIndex) {
                                    1.5.dp
                                } else {
                                    1.dp
                                },
                                color = if (index == subtitleSearchCurrentCueIndex) {
                                    Color(0xFFB8C9DC)
                                } else if (index == activeIndex) {
                                    Color(0xFFB8C9DC)
                                } else {
                                    Color(0xFFE1E3E7)
                                },
                                shape = RoundedCornerShape(20.dp),
                            )
                            .combinedClickable(
                                onClick = {
                                    repeatJob?.cancel()
                                    repeatJob = null
                                    repeatCueStartMs = cue.startTimeMs
                                    onCueClick(cue)
                                },
                                onLongClick = {
                                    if (cue.imagePath == null) copyMenuCueKey = cueKey
                                },
                            )
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = formatLearningSubtitleTime(cue.startTimeMs),
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFF386CA8),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = "#${index + 1}",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFF9299A3),
                            )
                        if (copyMenuCueKey == cueKey) {
                            val translationForCopy = cue.translationText
                                ?.let(::normalizeLearningSubtitleText)
                                ?.takeIf(String::isNotBlank)
                            val menuDensity = LocalDensity.current
                            Popup(
                                alignment = Alignment.TopCenter,
                                offset = IntOffset(
                                    0,
                                    with(menuDensity) { (-58).dp.roundToPx() },
                                ),
                                onDismissRequest = { copyMenuCueKey = null },
                                properties = PopupProperties(focusable = true),
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(percent = 50),
                                    color = Color.White,
                                    shadowElevation = 6.dp,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        @Composable
                                        fun CopyMenuItem(
                                            label: String,
                                            enabled: Boolean = true,
                                            onClick: () -> Unit,
                                        ) {
                                            Text(
                                                text = label,
                                                fontSize = 15.sp,
                                                color = if (enabled) {
                                                    Color(0xFF25282D)
                                                } else {
                                                    Color(0xFFB8BEC8)
                                                },
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(percent = 50))
                                                    .clickable(enabled = enabled, onClick = onClick)
                                                    .padding(horizontal = 14.dp, vertical = 7.dp),
                                            )
                                        }
                                        CopyMenuItem("复制双语") {
                                            clipboardManager.setText(AnnotatedString(cue.displayText))
                                            copyMenuCueKey = null
                                        }
                                        CopyMenuItem("复制原文") {
                                            clipboardManager.setText(
                                                AnnotatedString(normalizeLearningSubtitleText(cue.text)),
                                            )
                                            copyMenuCueKey = null
                                        }
                                        CopyMenuItem(
                                            "复制译文",
                                            enabled = translationForCopy != null,
                                        ) {
                                            translationForCopy?.let {
                                                clipboardManager.setText(AnnotatedString(it))
                                            }
                                            copyMenuCueKey = null
                                        }
                                    }
                                }
                            }
                        }
                        }
                        if (cue.imagePath != null) {
                            // Bitmap (PGS) cue: the subtitle exists only as an image authored
                            // for dark video (light glyphs on transparency). The images are
                            // rendered with an RGB-inversion filter so they read as dark
                            // text on the light card; the bitmap translation (when the
                            // target track is itself PGS) shares the same area, stacked
                            // under the source image.
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    AsyncImage(
                                        model = cue.imagePath,
                                        contentDescription = null,
                                        modifier = imageCueProportionalModifier(
                                            cue.imageWidthPx,
                                            cue.imageHeightPx,
                                            cue.imageCanvasWidthPx,
                                        ),
                                        contentScale = ContentScale.FillWidth,
                                        colorFilter = pgsInvertedColorFilter,
                                    )
                                    if (cue.translationImagePath != null) {
                                        Spacer(Modifier.height(6.dp))
                                        AsyncImage(
                                            model = cue.translationImagePath,
                                            contentDescription = null,
                                            modifier = imageCueProportionalModifier(
                                                cue.translationImageWidthPx,
                                                cue.translationImageHeightPx,
                                                cue.translationImageCanvasWidthPx,
                                            ),
                                            contentScale = ContentScale.FillWidth,
                                            colorFilter = pgsInvertedColorFilter,
                                        )
                                    }
                                }
                            }
                        }
                        var sourceTextOffset = 0
                        subtitleLines.forEachIndexed { lineIndex, subtitleLine ->
                            val lineIsHighlightable = highlightableLines.getOrElse(lineIndex) { false }
                            val currentLineStart = sourceTextOffset
                            if (lineIsHighlightable) sourceTextOffset += subtitleLine.length + 1
                            val wordMatches = remember(subtitleLine) {
                                Regex("\\S+").findAll(subtitleLine).toList()
                            }
                            // Lines whose dominant script is right-to-left (Arabic,
                            // Hebrew) flow right-to-left — the correct paragraph
                            // direction for those scripts, matching the system
                            // subtitle renderer: first word at the right, dialogue
                            // dash at the right. Other lines keep the app's
                            // left-to-right flow. Only the flow direction of the
                            // word row changes; item order, highlight ranges and
                            // styling are untouched.
                            CompositionLocalProvider(
                                LocalLayoutDirection provides
                                    if (learningSubtitleLineIsRtl(subtitleLine)) LayoutDirection.Rtl else LayoutDirection.Ltr,
                            ) {
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(1.dp),
                                verticalArrangement = Arrangement.spacedBy(1.dp),
                            ) {
                                wordMatches.forEach { match ->
                                    val globalWordStart = currentLineStart + match.range.first
                                    val globalWordEnd = currentLineStart + match.range.last
                                    val wordIsActive = lineIsHighlightable &&
                                        activeWordRange != null &&
                                        globalWordStart <= activeWordRange.last &&
                                        globalWordEnd >= activeWordRange.first
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(7.dp))
                                            .border(
                                                width = 1.5.dp,
                                                color = if (wordIsActive) Color(0xFF3978C5) else Color.Transparent,
                                                shape = RoundedCornerShape(7.dp),
                                            )
                                            .combinedClickable(
                                                enabled = lineIsHighlightable,
                                                onClick = {
                                                    onPause()
                                                    tappedWordSentenceEn = cue.text
                                                    tappedWordSentenceZh = cue.translationText
                                                        ?.takeIf { it.isNotBlank() }
                                                        ?: cues.firstOrNull { other ->
                                                            !other.translationText.isNullOrBlank() &&
                                                                other.startTimeMs < cue.endTimeMs &&
                                                                other.endTimeMs > cue.startTimeMs
                                                        }?.translationText.orEmpty()
                                                    val totalSeconds = (cue.startTimeMs / 1000).coerceAtLeast(0)
                                                    val hours = totalSeconds / 3600
                                                    val minutes = (totalSeconds % 3600) / 60
                                                    val seconds = totalSeconds % 60
                                                    tappedWordTimeLabel = if (hours > 0) {
                                                        "$hours:" + minutes.toString().padStart(2, '0') +
                                                            ":" + seconds.toString().padStart(2, '0')
                                                    } else {
                                                        "$minutes:" + seconds.toString().padStart(2, '0')
                                                    }
                                                    tappedWordToken = match.value
                                                },
                                                onLongClick = {
                                                    if (cue.imagePath == null) copyMenuCueKey = cueKey
                                                },
                                            )
                                            .padding(horizontal = 2.dp, vertical = 0.dp),
                                    ) {
                                        val searchQuery = subtitleSearchQuery.trim()
                                        // Hit ranges inside this token. The highlight
                                        // background is drawn as a uniform rounded rect
                                        // behind the text (below) instead of a SpanStyle
                                        // background, whose per-glyph-run rectangles have
                                        // square/inconsistent corners.
                                        val searchHitRanges = remember(match.value, searchQuery) {
                                            buildList {
                                                if (searchQuery.isNotEmpty()) {
                                                    var searchFrom = 0
                                                    while (searchFrom < match.value.length) {
                                                        val hit = match.value.indexOf(
                                                            searchQuery,
                                                            startIndex = searchFrom,
                                                            ignoreCase = true,
                                                        )
                                                        if (hit < 0) break
                                                        add(hit until hit + searchQuery.length)
                                                        searchFrom = hit + searchQuery.length
                                                    }
                                                }
                                            }
                                        }
                                        var tokenTextLayout by remember(match.value) {
                                            mutableStateOf<TextLayoutResult?>(null)
                                        }
                                        val tokenText = if (searchHitRanges.isEmpty()) {
                                            AnnotatedString(match.value)
                                        } else {
                                            buildAnnotatedString {
                                                append(match.value)
                                                searchHitRanges.forEach { range ->
                                                    addStyle(
                                                        SpanStyle(color = Color(0xFF25282D)),
                                                        range.first,
                                                        range.last + 1,
                                                    )
                                                }
                                            }
                                        }
                                        val tokenFontSizeSp =
                                            (subtitleStyle.fontSizeSp - if (lineIsHighlightable) 0f else 2f)
                                                .coerceAtLeast(1f)
                                        Text(
                                            text = tokenText,
                                            style = MaterialTheme.typography.headlineSmall.copy(
                                                fontFamily = rememberSubtitleFontFamily(subtitleStyle.appearance.fontId),
                                                fontSize = tokenFontSizeSp.sp,
                                                fontWeight = if (subtitleStyle.bold) FontWeight.Bold else FontWeight.Normal,
                                            ),
                                            color = if (lineIsHighlightable) Color(0xFF25282D) else Color(0xFF50545B),
                                            onTextLayout = { tokenTextLayout = it },
                                            modifier = if (searchHitRanges.isEmpty()) {
                                                Modifier
                                            } else {
                                                Modifier.drawBehind {
                                                    val layout = tokenTextLayout ?: return@drawBehind
                                                    val expandX = 1.5.dp.toPx()
                                                    val corner = 4.dp.toPx()
                                                    searchHitRanges.forEach { range ->
                                                        var left = Float.MAX_VALUE
                                                        var top = Float.MAX_VALUE
                                                        var right = -Float.MAX_VALUE
                                                        var bottom = -Float.MAX_VALUE
                                                        for (offset in range) {
                                                            if (offset !in 0 until layout.layoutInput.text.length) {
                                                                continue
                                                            }
                                                            val box = layout.getBoundingBox(offset)
                                                            left = minOf(left, box.left)
                                                            top = minOf(top, box.top)
                                                            right = maxOf(right, box.right)
                                                            bottom = maxOf(bottom, box.bottom)
                                                        }
                                                        if (left == Float.MAX_VALUE) return@forEach
                                                        // Centre a font-height band in the line box
                                                        // so the rounded corners stay fully visible
                                                        // inside the token instead of being clipped
                                                        // by the word box.
                                                        val insetY = (
                                                            (bottom - top - tokenFontSizeSp.sp.toPx() * 1.18f) / 2f
                                                            ).coerceAtLeast(1.dp.toPx())
                                                        drawRoundRect(
                                                            color = Color(0xFFDCE9F5),
                                                            topLeft = Offset(left - expandX, top + insetY),
                                                            size = Size(
                                                                width = right - left + expandX * 2f,
                                                                height = bottom - top - insetY * 2f,
                                                            ),
                                                            cornerRadius = CornerRadius(corner, corner),
                                                        )
                                                    }
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                            }
                        }
                    }
                }
                if (isWaitingForLiveSubtitles) {
                    item(key = "live-capture-waiting") {
                        Text(
                            text = "Waiting for subtitles...",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF9299A3),
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        )
                    }
                }
            }
        }

        timelineContent()

        // The transport cluster (previous / play / next) is aligned to the
        // panel's true centre, independent of how wide the side clusters are:
        // with a SpaceBetween row, widening a side cluster pushed the
        // transport cluster off-centre. The merge button sits in the left
        // cluster, immediately after the repeat button (40dp + 8dp gap),
        // where the thumb reaches it without crossing the transport cluster.
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 4.dp),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable {
                        repeatCurrentCue = !repeatCurrentCue
                        repeatJob?.cancel()
                        repeatJob = null
                        repeatCueStartMs = if (repeatCurrentCue) {
                            cues.getOrNull(activeIndex.takeIf { it >= 0 } ?: scrollTargetIndex)?.startTimeMs
                        } else null
                    },
                contentAlignment = Alignment.Center,
            ) {
                val repeatTint = if (repeatCurrentCue) Color(0xFF3978C5) else Color(0xFF343A43)
                Icon(
                    painter = appIconPainter(AppIconResource.PlayerRepeatOne),
                    contentDescription = "Repeat current sentence",
                    tint = repeatTint,
                    modifier = Modifier.size(28.dp),
                )
            }
            Row(
                modifier = Modifier.align(Alignment.Center),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(enabled = cues.isNotEmpty()) {
                            val index = findLearningSubtitleScrollIndex(cues, prefixMaxEndMs, positionMs)
                            cues.getOrNull((index - 1).coerceAtLeast(0))?.let { cue ->
                                repeatJob?.cancel()
                                repeatJob = null
                                repeatCueStartMs = cue.startTimeMs
                                onPrevious(cue)
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous sentence", tint = Color(0xFF343A43), modifier = Modifier.size(34.dp))
                }
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF3978C5))
                        .clickable {
                            if (isPlaying) {
                                repeatJob?.cancel()
                                repeatJob = null
                                onPause()
                            } else {
                                repeatJob?.cancel()
                                repeatJob = null
                                onPlay()
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (isPlaying) "Pause" else "Play",
                        tint = Color.White,
                    )
                }
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(enabled = cues.isNotEmpty()) {
                            repeatJob?.cancel()
                            repeatJob = null
                            val index = findLearningSubtitleScrollIndex(cues, prefixMaxEndMs, positionMs)
                            cues.getOrNull((index + 1).coerceAtMost(cues.lastIndex))?.let { cue ->
                                repeatCueStartMs = cue.startTimeMs
                                onNext(cue)
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "Next sentence", tint = Color(0xFF343A43), modifier = Modifier.size(34.dp))
                }
            }
            val manualMergeActive = PlayerLearningSubtitleState.manualMergeTargetLabel != null
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = 48.dp)
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable(enabled = cues.isNotEmpty()) { PlayerLearningSubtitleState.manualMergePickerVisible = true },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = appIconPainter(AppIconResource.PlayerMergeSubtitles),
                    contentDescription = "Merge subtitles",
                    tint = if (manualMergeActive) Color(0xFF3978C5) else Color(0xFF343A43),
                    modifier = Modifier.size(24.dp),
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .offset(x = (-48).dp)
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable(enabled = cues.isNotEmpty()) {
                        subtitleSearchOpen = !subtitleSearchOpen
                        if (!subtitleSearchOpen) {
                            subtitleSearchQuery = ""
                            subtitleSearchMatchPos = -1
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Search,
                    contentDescription = "搜索字幕",
                    tint = if (subtitleSearchOpen) {
                        Color(0xFF3978C5)
                    } else {
                        Color(0xFF343A43)
                    },
                    modifier = Modifier.size(24.dp),
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable(enabled = cues.isNotEmpty() && !PlayerLearningSubtitleState.isTranslating) {
                        PlayerLearningSubtitleState.startTranslationDiagnostics()
                        controlScope.launch { PlayerLearningSubtitleState.translateManually(positionMs) }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (PlayerLearningSubtitleState.isTranslating) {
                    Box(
                        modifier = Modifier.size(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 1.8.dp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "${PlayerLearningSubtitleState.translationProgressPercent}%",
                            modifier = Modifier.offset(y = (-0.5).dp),
                            fontSize = 7.sp,
                            lineHeight = 7.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                } else {
                    Icon(
                        painter = appIconPainter(
                            when (translationService.uppercase()) {
                                "A" -> AppIconResource.LanguageLearningAI
                                "D" -> AppIconResource.LanguageLearningDeepL
                                else -> AppIconResource.LanguageLearningGoogle
                            },
                        ),
                        contentDescription = "Translate subtitles",
                        // Monochrome glyph: recolor like the neighbouring toolbar
                        // icons (SkipPrevious/SkipNext use the same tint), so the
                        // mark inverts with the panel instead of staying baked white.
                        tint = Color(0xFF343A43),
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }

        PlayerLearningSubtitleState.translationMessage?.let { message ->
            val messageGeneration = PlayerLearningSubtitleState.translationMessageGeneration
            LaunchedEffect(message, messageGeneration) {
                delay(5_000L)
                PlayerLearningSubtitleState.dismissTranslationMessage(message, messageGeneration)
            }
            Text(text = message, style = MaterialTheme.typography.labelSmall, color = Color(0xFFB45309), modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp))
        }
        if (PlayerLearningSubtitleState.LOCK_DIAG_DISPLAY_ENABLED) {
            PlayerLearningSubtitleState.lockDiagMessage?.let { message ->
                Text(text = message, style = MaterialTheme.typography.labelSmall, color = Color(0xFFB45309), modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp))
            }
        }
        Spacer(Modifier.height(2.dp))
        toolbarContent()
    }

    tappedWordToken?.let { token ->
        WordLookupDialog(
            token = token,
            sentenceEn = tappedWordSentenceEn,
            sentenceZh = tappedWordSentenceZh,
            sourceLabel = if (tappedWordTimeLabel.isBlank()) {
                sourceLabel
            } else {
                "${sourceLabel} · ${tappedWordTimeLabel}"
            },
            wordbookSource = sourceLabel,
            wordbookTimeLabel = tappedWordTimeLabel,
            onDismiss = { tappedWordToken = null },
        )
    }
}

/**
 * Tap-a-word dictionary card, laid out after the reference design the user
 * chose: word + phonetic with a UK/US toggle (US by default; UK IPA from
 * ipa-dict), per-syllable IPA with
 * stress labels, full/segmented/linked playback, Chinese meaning and
 * English definition. Styling follows this panel's own colors. The
 * save-to-wordbook button is placed but not wired yet.
 */
@Composable
private fun WordLookupDialog(
    token: String,
    sentenceEn: String,
    sentenceZh: String,
    sourceLabel: String,
    wordbookSource: String = "",
    wordbookTimeLabel: String = "",
    onDismiss: () -> Unit,
) {
    var entry by remember(token) { mutableStateOf<WordDictionaryEntry?>(null) }
    var lookupDone by remember(token) { mutableStateOf(false) }
    var british by remember(token) { mutableStateOf(false) }
    var saveStatus by remember(token) { mutableStateOf<String?>(null) }
    var saving by remember(token) { mutableStateOf(false) }
    val saveScope = rememberCoroutineScope()
    LaunchedEffect(token) {
        entry = withContext(Dispatchers.Default) { WordDictionary.lookup(token) }
        lookupDone = true
    }
    val displayWord = entry?.word ?: WordDictionary.normalizeToken(token)
    val accent = Color(0xFF386CA8)
    val ink = Color(0xFF25282D)
    val secondaryInk = Color(0xFF50545B)
    val faintInk = Color(0xFF9299A3)
    val cardFill = Color(0xFFF0F4FA)
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = Color(0xFFFFFFFF),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = displayWord,
                        style = MaterialTheme.typography.headlineMedium,
                        color = ink,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(21.dp))
                            .background(Color(0xFFE3EDF8))
                            .clickable { WordSpeaker.speak(displayWord, british) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                            contentDescription = "发音",
                            tint = accent,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                val phonetic = entry?.let {
                    if (british && it.ukPhonetic.isNotBlank()) it.ukPhonetic else it.phonetic
                }?.takeIf { it.isNotBlank() }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (phonetic != null) {
                        Text(
                            text = "/$phonetic/",
                            style = MaterialTheme.typography.titleMedium,
                            color = secondaryInk,
                        )
                    }
                    // UK/US toggle: switches the displayed IPA (UK data from
                    // ipa-dict, falling back to US when uncovered) and the
                    // TTS accent. Defaults to US.
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(percent = 50))
                            .background(Color(0xFFE8EDF4))
                            .padding(3.dp),
                    ) {
                        Text(
                            text = "英",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (british) Color(0xFFFFFFFF) else faintInk,
                            fontWeight = if (british) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier
                                .clip(RoundedCornerShape(percent = 50))
                                .background(if (british) accent else Color.Transparent)
                                .clickable { british = true }
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                        Text(
                            text = "美",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (british) faintInk else Color(0xFFFFFFFF),
                            fontWeight = if (british) FontWeight.Normal else FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(percent = 50))
                                .background(if (british) Color.Transparent else accent)
                                .clickable { british = false }
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                    }
                }
                when {
                    !lookupDone -> Text(
                        text = "查询中…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = faintInk,
                    )
                    entry == null -> Text(
                        text = "词典未收录这个词",
                        style = MaterialTheme.typography.bodyMedium,
                        color = faintInk,
                    )
                    else -> {
                        val wordEntry = entry!!
                        val syllables = wordEntry.syllables
                        val splitParts = wordEntry.syllableSplit
                            .takeIf { it.isNotBlank() }
                            ?.split('·')
                            .orEmpty()
                        if (syllables.isNotEmpty()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(cardFill)
                                    .padding(horizontal = 12.dp, vertical = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    syllables.forEachIndexed { index, syllable ->
                                        if (index > 0) {
                                            Text(
                                                text = "·",
                                                style = MaterialTheme.typography.titleMedium,
                                                color = faintInk,
                                                fontWeight = FontWeight.Bold,
                                            )
                                        }
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Text(
                                                text = syllable.text,
                                                style = MaterialTheme.typography.titleMedium,
                                                color = if (syllable.stress == 1) accent else ink,
                                                fontWeight = FontWeight.Bold,
                                            )
                                            Text(
                                                text = "/${syllable.ipa}/",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (syllable.stress == 1) accent else secondaryInk,
                                            )
                                            Text(
                                                text = when (syllable.stress) {
                                                    1 -> "主重音"
                                                    2 -> "次重音"
                                                    3 -> "次弱"
                                                    else -> "弱读"
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (syllable.stress == 1) {
                                                    Color(0xFFFFFFFF)
                                                } else {
                                                    secondaryInk
                                                },
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(percent = 50))
                                                    .background(
                                                        if (syllable.stress == 1) {
                                                            accent
                                                        } else {
                                                            Color(0xFFE0E7F0)
                                                        },
                                                    )
                                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                }
                                val primaryIndex = syllables.indexOfFirst { it.stress == 1 }
                                if (primaryIndex >= 0) {
                                    Text(
                                        text = "${syllables.size} 个音节 · 主重音在第 ${primaryIndex + 1} 音节",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = secondaryInk,
                                        modifier = Modifier.align(Alignment.CenterHorizontally),
                                    )
                                }
                            }
                        } else if (splitParts.size > 1) {
                            Text(
                                text = wordEntry.syllableSplit,
                                style = MaterialTheme.typography.titleMedium,
                                color = ink,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(cardFill)
                                .padding(horizontal = 8.dp, vertical = 12.dp),
                        ) {
                            WordPlayButton(
                                label = "完整播放",
                                detail = phonetic?.let { "/$it/" } ?: displayWord,
                                accent = accent,
                                modifier = Modifier.weight(1f),
                            ) { WordSpeaker.speak(displayWord, british) }
                            WordPlayButton(
                                label = "分段播放",
                                detail = if (splitParts.size > 1) {
                                    wordEntry.syllableSplit
                                } else {
                                    displayWord
                                },
                                accent = accent,
                                modifier = Modifier.weight(1f),
                            ) {
                                if (syllables.size > 1) {
                                    WordSpeaker.speakSegments(
                                        syllables.map { respellIpaForTts(it.ipa) },
                                        british,
                                    )
                                } else if (splitParts.size > 1) {
                                    WordSpeaker.speakSegments(splitParts, british)
                                } else {
                                    WordSpeaker.speak(displayWord, british)
                                }
                            }
                            WordPlayButton(
                                label = "连读播放",
                                detail = "自然发音",
                                accent = accent,
                                modifier = Modifier.weight(1f),
                            ) { WordSpeaker.speak(displayWord, british) }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "词义",
                                style = MaterialTheme.typography.titleSmall,
                                color = accent,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = wordEntry.translation,
                                style = MaterialTheme.typography.bodyLarge,
                                color = ink,
                            )
                        }
                        if (wordEntry.definition.isNotBlank()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(cardFill)
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "英文释义",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = accent,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    text = wordEntry.definition,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = secondaryInk,
                                )
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFFF3F4F6))
                            .clickable { onDismiss() }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "取消",
                            style = MaterialTheme.typography.titleSmall,
                            color = Color(0xFF343A43),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF386CA8))
                            .clickable(enabled = !saving) {
                                val wordEntry = entry
                                if (wordEntry == null) {
                                    saveStatus = "词典里没有这个词，无法保存"
                                } else {
                                    saving = true
                                    saveStatus = "正在保存…"
                                    saveScope.launch {
                                        // Built-in wordbook first: it always
                                        // succeeds locally; Anki is a bonus
                                        // copy and may fail (app not running).
                                        val phonetic = if (
                                            british && wordEntry.ukPhonetic.isNotBlank()
                                        ) {
                                            wordEntry.ukPhonetic
                                        } else {
                                            wordEntry.phonetic
                                        }
                                        runCatching {
                                            WordbookRepository.save(
                                                WordbookEntry(
                                                    word = wordEntry.word,
                                                    phonetic = phonetic,
                                                    translation = wordEntry.translation,
                                                    definition = wordEntry.definition,
                                                    sentenceEn = sentenceEn,
                                                    sentenceZh = sentenceZh,
                                                    source = wordbookSource,
                                                    timeLabel = wordbookTimeLabel,
                                                ),
                                            )
                                        }
                                        val ankiStatus = if (ANKI_SAVE_ENABLED) AnkiWordSaver.save(
                                            word = wordEntry.word,
                                            phonetic = if (british && wordEntry.ukPhonetic.isNotBlank()) {
                                                wordEntry.ukPhonetic
                                            } else {
                                                wordEntry.phonetic
                                            },
                                            translation = wordEntry.translation,
                                            definition = wordEntry.definition,
                                            sentenceEn = sentenceEn,
                                            sentenceZh = sentenceZh,
                                            source = sourceLabel,
                                            british = british,
                                        ) else null
                                        saveStatus = if (ankiStatus != null) {
                                            "已保存到生词本 · ${ankiStatus}"
                                        } else {
                                            "已保存到生词本"
                                        }
                                        saving = false
                                    }
                                }
                            }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (saving) "保存中…" else "保存生词",
                            style = MaterialTheme.typography.titleSmall,
                            color = Color(0xFFFFFFFF),
                        )
                    }
                }
                saveStatus?.let { status ->
                    Text(
                        text = status,
                        style = MaterialTheme.typography.bodySmall,
                        color = secondaryInk,
                    )
                }
            }
        }
    }
}

@Composable
private fun WordPlayButton(
    label: String,
    detail: String,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(
        modifier = modifier.clickable { onClick() },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0xFFFFFFFF)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = label,
                tint = accent,
                modifier = Modifier.size(24.dp),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = Color(0xFF25282D),
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = detail,
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFF50545B),
            maxLines = 1,
        )
    }
}

@Composable
private fun TranslationGlyph(
    modifier: Modifier = Modifier,
    tint: Color,
    surface: Color,
) {
    Canvas(modifier = modifier) {
        val sx = size.width / 24f
        val sy = size.height / 24f
        fun p(x: Float, y: Float) = androidx.compose.ui.geometry.Offset(x * sx, y * sy)
        val outline = 1.35.dp.toPx()
        val roundCap = androidx.compose.ui.graphics.StrokeCap.Round

        // Rear translation card: a thin rounded outline, partially hidden by the
        // foreground language card, matching the supplied two-card mark.
        drawRoundRect(
            color = tint,
            topLeft = p(8.9f, 5.0f),
            size = androidx.compose.ui.geometry.Size(12.8f * sx, 16.0f * sy),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.0f * sx, 2.0f * sy),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = outline),
        )

        // 文: the short top stroke, long crossbar and two descending strokes.
        drawLine(tint, p(16.1f, 6.9f), p(16.1f, 8.7f), outline, cap = roundCap)
        drawLine(tint, p(13.0f, 9.1f), p(19.4f, 9.1f), outline, cap = roundCap)
        val leftTextStroke = Path().apply {
            moveTo(14.0f * sx, 10.5f * sy)
            cubicTo(14.7f * sx, 12.7f * sy, 16.0f * sx, 14.8f * sy, 18.6f * sx, 16.0f * sy)
        }
        drawPath(leftTextStroke, color = tint, style = androidx.compose.ui.graphics.drawscope.Stroke(width = outline, cap = roundCap))
        val rightTextStroke = Path().apply {
            moveTo(18.6f * sx, 10.5f * sy)
            cubicTo(17.8f * sx, 12.8f * sy, 16.2f * sx, 14.8f * sy, 14.5f * sx, 16.0f * sy)
        }
        drawPath(rightTextStroke, color = tint, style = androidx.compose.ui.graphics.drawscope.Stroke(width = outline, cap = roundCap))

        // Foreground solid speech card, with the characteristic slanted right
        // edge and pointed lower-right tail from the supplied reference.
        val frontCard = Path().apply {
            moveTo(4.0f * sx, 1.4f * sy)
            lineTo(9.9f * sx, 1.4f * sy)
            cubicTo(10.8f * sx, 1.4f * sy, 11.3f * sx, 1.9f * sy, 11.6f * sx, 2.8f * sy)
            lineTo(14.2f * sx, 15.7f * sy)
            cubicTo(14.4f * sx, 16.5f * sy, 14.2f * sx, 17.1f * sy, 13.6f * sx, 17.8f * sy)
            lineTo(11.5f * sx, 20.1f * sy)
            lineTo(10.6f * sx, 16.9f * sy)
            lineTo(4.0f * sx, 16.9f * sy)
            cubicTo(2.4f * sx, 16.9f * sy, 1.5f * sx, 16.0f * sy, 1.5f * sx, 14.4f * sy)
            lineTo(1.5f * sx, 4.0f * sy)
            cubicTo(1.5f * sx, 2.4f * sy, 2.4f * sx, 1.4f * sy, 4.0f * sx, 1.4f * sy)
            close()
        }
        drawPath(frontCard, color = tint)

        // Cut the capital A out of the solid foreground card.
        val letterA = Path().apply {
            moveTo(3.0f * sx, 13.9f * sy)
            lineTo(5.9f * sx, 5.2f * sy)
            cubicTo(6.1f * sx, 4.7f * sy, 6.4f * sx, 4.5f * sy, 6.9f * sx, 4.5f * sy)
            lineTo(7.9f * sx, 4.5f * sy)
            cubicTo(8.3f * sx, 4.5f * sy, 8.6f * sx, 4.8f * sy, 8.8f * sx, 5.3f * sy)
            lineTo(11.8f * sx, 13.9f * sy)
            lineTo(9.7f * sx, 13.9f * sy)
            lineTo(9.0f * sx, 11.8f * sy)
            lineTo(5.6f * sx, 11.8f * sy)
            lineTo(4.9f * sx, 13.9f * sy)
            close()
        }
        drawPath(letterA, color = surface)
        // Counter of the A remains the foreground card color.
        val letterCounter = Path().apply {
            moveTo(6.1f * sx, 10.0f * sy)
            lineTo(7.3f * sx, 6.4f * sy)
            lineTo(8.5f * sx, 10.0f * sy)
            close()
        }
        drawPath(letterCounter, color = tint)
    }
}

private fun formatLearningSubtitleTime(positionMs: Long): String {
    val totalSeconds = (positionMs / 1_000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "${minutes}:${seconds.toString().padStart(2, '0')}"
}

/**
 * Scales a bitmap-subtitle image by bitmap/canvas width so its glyphs keep the size they
 * have on the video. Stretching every cropped bitmap to the full card width made short
 * lines huge and long lines small. Falls back to full width when the sizes are unknown.
 */
/**
 * Inverts the RGB channels of a PGS bitmap (alpha untouched), turning the
 * light-on-transparent subtitle art into dark text for the light card.
 */
private val pgsInvertedColorFilter = ColorFilter.colorMatrix(
    ColorMatrix(
        floatArrayOf(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f,
        ),
    ),
)

private fun imageCueProportionalModifier(
    widthPx: Int,
    heightPx: Int,
    canvasWidthPx: Int,
): Modifier = if (canvasWidthPx > 0 && widthPx > 0 && heightPx > 0) {
    Modifier
        // True canvas-relative scale with no lower clamp, like the official player
        // compositing the bitmap onto the video: short lines stay narrow instead of
        // being inflated to a minimum width, so every cue's glyphs render at the
        // same size.
        .fillMaxWidth((widthPx.toFloat() / canvasWidthPx.toFloat()).coerceAtMost(1f))
        .aspectRatio(widthPx.toFloat() / heightPx.toFloat())
} else {
    Modifier.fillMaxWidth()
}
