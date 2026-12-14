package com.nuvio.app.features.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Toc
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nuvio.app.core.ui.AppIconResource
import com.nuvio.app.core.ui.NuvioBackButton
import com.nuvio.app.core.ui.appIconPainter
import com.nuvio.app.core.ui.nuvioTypeScale
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun PlayerToolbar(
    isLocked: Boolean,
    onLockToggle: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onPartyClick: (() -> Unit)? = null,
    partyActive: Boolean = false,
    onSwitchEngineClick: (() -> Unit)? = null,
    onLearningModeClick: (() -> Unit)? = null,
    learningTranslationService: String = "G",
) {
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.weight(1f))
        if (onSwitchEngineClick != null) {
            PlayerAction(
                description = stringResource(Res.string.cd_switch_player_engine),
                icon = Icons.Rounded.SwapHoriz,
                onClick = onSwitchEngineClick,
            )
        }
        if (onPartyClick != null) {
            PlayerAction(
                description = stringResource(Res.string.party_title),
                icon = Icons.Rounded.Groups,
                onClick = onPartyClick,
                tint = if (partyActive) MaterialTheme.colorScheme.primary else Color.White,
            )
        }
        PlayerAction(
            description = stringResource(
                if (isLocked) Res.string.compose_player_unlock_controls else Res.string.compose_player_lock_controls,
            ),
            icon = if (isLocked) Icons.Rounded.LockOpen else Icons.Rounded.Lock,
            onClick = onLockToggle,
        )
        NuvioBackButton(
            onClick = onBack,
            containerColor = Color.Transparent,
            contentColor = Color.White,
            buttonSize = 48.dp,
            iconSize = 24.dp,
            contentDescription = stringResource(Res.string.compose_player_close),
        )
        if (onLearningModeClick != null) {
            PlayerAction(
                description = "Language Learning",
                painter = appIconPainter(AppIconResource.LanguageLearning),
                onClick = onLearningModeClick,
                iconSize = 24.dp,
                tint = Color.White,
            )
        }
    }
}

@Composable
internal fun PlayerControlActions(
    playbackSnapshot: PlayerPlaybackSnapshot,
    displayedPositionMs: Long,
    showRemainingTime: Boolean,
    onRuntimeClick: () -> Unit,
    metrics: PlayerLayoutMetrics,
    resizeMode: PlayerResizeMode,
    onSubtitleClick: () -> Unit,
    onAudioClick: () -> Unit,
    onSourcesClick: (() -> Unit)?,
    onEpisodesClick: (() -> Unit)?,
    onChaptersClick: (() -> Unit)?,
    onNextEpisodeClick: (() -> Unit)?,
    onSpeedClick: () -> Unit,
    onResizeModeClick: () -> Unit,
    showResizeModeAction: Boolean = true,
    onVideoSettingsClick: (() -> Unit)?,
    onOpenInExternalPlayer: (() -> Unit)?,
    onStreamInfoClick: () -> Unit,
    onSubmitIntroClick: (() -> Unit)?,
    onInteraction: () -> Unit,
    showRuntime: Boolean = true,
    iconTint: Color = Color.White,
    expandAllActions: Boolean = false,
    onSubtitleAutomationSettingsClick: (() -> Unit)? = null,
    onDownloadSubtitleClick: (() -> Unit)? = null,
    onImportSubtitleClick: (() -> Unit)? = null,
    onRelayClick: (() -> Unit)? = null,
    onWordbookClick: (() -> Unit)? = null,
) {
    val actions = playerControlActions(
        playbackSnapshot = playbackSnapshot,
        resizeMode = resizeMode,
        onSubtitleClick = onSubtitleClick,
        onAudioClick = onAudioClick,
        onSourcesClick = onSourcesClick,
        onEpisodesClick = onEpisodesClick,
        onChaptersClick = onChaptersClick,
        onNextEpisodeClick = onNextEpisodeClick,
        onSpeedClick = onSpeedClick,
        onResizeModeClick = onResizeModeClick,
        showResizeModeAction = showResizeModeAction,
        onVideoSettingsClick = onVideoSettingsClick,
        onOpenInExternalPlayer = onOpenInExternalPlayer,
        onStreamInfoClick = onStreamInfoClick,
        onSubmitIntroClick = onSubmitIntroClick,
    )
    // Keep the action row anchored at its first action. All remaining actions
    // stay in the horizontal scroll area and can be reached by swiping.
    val scrollState = rememberScrollState()
    var importExportMenuOpen by remember { mutableStateOf(false) }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = PlayerTimelineContentInset),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f).horizontalScroll(scrollState),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                actions.forEach { action ->
                    PlayerAction(
                        description = action.description,
                        onClick = {
                            onInteraction()
                            action.onClick()
                        },
                        icon = action.icon,
                        painter = action.painter,
                        iconSize = action.iconSize,
                        tint = iconTint,
                    )
                }
                if (onWordbookClick != null) {
                    PlayerAction(
                        description = "生词本",
                        icon = Icons.Rounded.MenuBook,
                        onClick = {
                            onInteraction()
                            onWordbookClick()
                        },
                        iconSize = 22.dp,
                        tint = iconTint,
                    )
                }
                if (onSubtitleAutomationSettingsClick != null) {
                    PlayerAction(
                        description = "字幕设置",
                        icon = Icons.Rounded.Settings,
                        onClick = {
                            onInteraction()
                            onSubtitleAutomationSettingsClick()
                        },
                        iconSize = 22.dp,
                        tint = iconTint,
                    )
                }
                if (onDownloadSubtitleClick != null && onImportSubtitleClick != null) {
                    Box {
                        PlayerAction(
                            description = "导入/导出字幕",
                            icon = WideSwapVertIcon,
                            onClick = {
                                onInteraction()
                                importExportMenuOpen = true
                            },
                            iconSize = 16.dp,
                            iconWidth = 26.dp,
                            tint = iconTint,
                        )
                        DropdownMenu(
                            expanded = importExportMenuOpen,
                            onDismissRequest = { importExportMenuOpen = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.player_import_subtitle)) },
                                onClick = {
                                    importExportMenuOpen = false
                                    onInteraction()
                                    onImportSubtitleClick()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.player_export_subtitle)) },
                                onClick = {
                                    importExportMenuOpen = false
                                    onInteraction()
                                    onDownloadSubtitleClick()
                                },
                            )
                            if (onRelayClick != null) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(Res.string.player_relay_subtitle)) },
                                    onClick = {
                                        importExportMenuOpen = false
                                        onInteraction()
                                        onRelayClick()
                                    },
                                )
                            }
                        }
                    }
                } else if (onDownloadSubtitleClick != null) {
                    PlayerAction(
                        description = "下载字幕",
                        icon = Icons.Rounded.Download,
                        onClick = {
                            onInteraction()
                            onDownloadSubtitleClick()
                        },
                        iconSize = 22.dp,
                        tint = iconTint,
                    )
                }
            }
            if (showRuntime) {
                Box(
                    modifier = Modifier.height(48.dp).widthIn(min = 48.dp).clickable(
                        role = Role.Button,
                        onClickLabel = stringResource(
                            if (showRemainingTime) Res.string.compose_player_show_elapsed_time else Res.string.compose_player_show_remaining_time,
                        ),
                        onClick = {
                            onRuntimeClick()
                            onInteraction()
                        },
                    ),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Text(
                        text = formatPlaybackRuntime(displayedPositionMs, playbackSnapshot.durationMs, showRemainingTime),
                        style = MaterialTheme.nuvioTypeScale.bodyMd.copy(fontSize = (metrics.timeSize.value + 2).sp),
                        color = Color.White.copy(alpha = 0.9f),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Solid up/down arrows (import/export subtitles), user-approved design:
 * filled chunky arrows close together, viewport 30x20, shown 26x16dp.
 * Tint comes from the caller (system toolbar icon color).
 */
private val WideSwapVertIcon: ImageVector =
    ImageVector.Builder(
        name = "WideSwapVert",
        defaultWidth = 26.dp,
        defaultHeight = 16.dp,
        viewportWidth = 30f,
        viewportHeight = 20f,
    ).apply {
        path(fill = androidx.compose.ui.graphics.SolidColor(Color.Black)) {
            // Up arrow (left)
            moveTo(9.5f, 1.5f)
            lineTo(15f, 7.5f)
            lineTo(12.5f, 7.5f)
            lineTo(12.5f, 18.5f)
            lineTo(6.5f, 18.5f)
            lineTo(6.5f, 7.5f)
            lineTo(4f, 7.5f)
            close()
            // Down arrow (right)
            moveTo(20.5f, 18.5f)
            lineTo(15f, 12.5f)
            lineTo(17.5f, 12.5f)
            lineTo(17.5f, 1.5f)
            lineTo(23.5f, 1.5f)
            lineTo(23.5f, 12.5f)
            lineTo(26f, 12.5f)
            close()
        }
    }.build()

@Composable
internal fun PlayerAction(
    description: String,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    painter: Painter? = null,
    iconSize: Dp = 24.dp,
    iconWidth: Dp? = null,
    tint: Color = Color.White,
) {
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp)) {
        val iconModifier = if (iconWidth != null) {
            Modifier.width(iconWidth).height(iconSize)
        } else {
            Modifier.size(iconSize)
        }
        if (painter != null) {
            Icon(painter, description, tint = tint, modifier = iconModifier)
        } else if (icon != null) {
            Icon(icon, description, tint = tint, modifier = iconModifier)
        }
    }
}

@Composable
internal fun playerControlActions(
    playbackSnapshot: PlayerPlaybackSnapshot,
    resizeMode: PlayerResizeMode,
    onSubtitleClick: () -> Unit,
    onAudioClick: () -> Unit,
    onSourcesClick: (() -> Unit)?,
    onEpisodesClick: (() -> Unit)?,
    onChaptersClick: (() -> Unit)?,
    onNextEpisodeClick: (() -> Unit)?,
    onSpeedClick: () -> Unit,
    onResizeModeClick: () -> Unit,
    showResizeModeAction: Boolean = true,
    onVideoSettingsClick: (() -> Unit)?,
    onOpenInExternalPlayer: (() -> Unit)?,
    onStreamInfoClick: () -> Unit,
    onSubmitIntroClick: (() -> Unit)?,
): List<PlayerControlAction> =
    listOfNotNull(
        onNextEpisodeClick?.let {
            PlayerControlAction(
                stringResource(Res.string.player_next_episode), it,
                icon = Icons.Rounded.SkipNext, iconSize = 40.dp,
            )
        },
        PlayerControlAction(
            stringResource(Res.string.compose_player_subtitles), onSubtitleClick,
            painter = appIconPainter(AppIconResource.PlayerSubtitles),
        ),
        PlayerControlAction(
            stringResource(Res.string.compose_player_audio), onAudioClick,
            painter = appIconPainter(AppIconResource.PlayerAudioFilled),
        ),
        onChaptersClick?.let {
            PlayerControlAction(
                stringResource(Res.string.compose_player_chapters), it,
                icon = Icons.AutoMirrored.Rounded.Toc,
            )
        },
        onSourcesClick?.let {
            PlayerControlAction(
                stringResource(Res.string.compose_player_sources), it,
                painter = appIconPainter(AppIconResource.PlayerSource),
            )
        },
        onEpisodesClick?.let {
            PlayerControlAction(
                stringResource(Res.string.compose_player_episodes), it,
                painter = appIconPainter(AppIconResource.PlayerEpisodes),
            )
        },
        PlayerControlAction(
            "${stringResource(Res.string.compose_player_speed)} ${formatPlaybackSpeedLabel(playbackSnapshot.playbackSpeed)}",
            onSpeedClick, icon = Icons.Rounded.Speed,
        ),
        if (showResizeModeAction) PlayerControlAction(
            stringResource(resizeMode.labelRes), onResizeModeClick,
            painter = appIconPainter(AppIconResource.PlayerAspectRatio),
        ) else null,
        onOpenInExternalPlayer?.let {
            PlayerControlAction(
                stringResource(Res.string.streams_open_external_player), it,
                icon = Icons.AutoMirrored.Rounded.OpenInNew,
            )
        },
        PlayerControlAction(
            stringResource(Res.string.cd_stream_info), onStreamInfoClick,
            icon = Icons.Rounded.Info,
        ),
        onVideoSettingsClick?.let {
            PlayerControlAction(
                stringResource(Res.string.player_action_video_settings), it,
                icon = Icons.Rounded.Build,
            )
        },
        onSubmitIntroClick?.let {
            PlayerControlAction(
                stringResource(Res.string.submit_intro_action), it,
                icon = Icons.Rounded.Flag,
            )
        },
    )

internal data class PlayerControlAction(
    val description: String,
    val onClick: () -> Unit,
    val icon: ImageVector? = null,
    val painter: Painter? = null,
    val iconSize: Dp = 24.dp,
)
