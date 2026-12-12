package com.nuvio.app.features.player

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.withDuplicateSafeLazyKeys
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_player_languages
import nuvio.composeapp.generated.resources.compose_player_none
import nuvio.composeapp.generated.resources.compose_player_subtitles
import org.jetbrains.compose.resources.stringResource

/**
 * The learning panel's manual-merge subtitle picker. A layout clone of the
 * official SubtitleModal — same transparent overlay scaffold, language rail
 * and option rows — without the style/delay/auto-sync rail: the left rail
 * picks a language, the right rail lists that language's subtitles, and
 * tapping one merges it into the learning panel as the second line instead
 * of switching the playing subtitle. The "none" language entry cancels the
 * current merge as soon as it is tapped, exactly like the official modal's
 * Off entry deselects the playing subtitle.
 *
 * [subtitleTracks] and [addonSubtitles] arrive already filtered by the host
 * (the currently playing subtitle and image tracks are not merge targets).
 */
@Composable
internal fun ManualMergeSubtitlePicker(
    visible: Boolean,
    subtitleTracks: List<SubtitleTrack>,
    addonSubtitles: List<AddonSubtitle>,
    preferredSubtitleLanguage: String,
    secondaryPreferredSubtitleLanguage: String?,
    activeOptionId: String?,
    initialLanguageKey: String?,
    onMergeTargetPicked: (ManualMergeTargetRequest, String) -> Unit,
    onCancelMerge: () -> Unit,
    onDismiss: () -> Unit,
) {
    val languageItems = remember(
        subtitleTracks,
        addonSubtitles,
        preferredSubtitleLanguage,
        secondaryPreferredSubtitleLanguage,
    ) {
        buildSubtitleLanguageItems(
            subtitleTracks = subtitleTracks,
            addonSubtitles = addonSubtitles,
            preferredLanguage = preferredSubtitleLanguage,
            secondaryPreferredLanguage = secondaryPreferredSubtitleLanguage,
            showOnlyPreferredLanguages = false,
            selectedLanguageKey = initialLanguageKey ?: SubtitleOffLanguageKey,
        )
    }
    var activeLanguageKey by remember(visible) {
        mutableStateOf(
            initialLanguageKey?.takeIf { key -> languageItems.any { it.key == key } }
                ?: languageItems.firstOrNull { it.key != SubtitleOffLanguageKey }?.key
                ?: SubtitleOffLanguageKey,
        )
    }
    LaunchedEffect(languageItems) {
        if (languageItems.none { it.key == activeLanguageKey }) {
            activeLanguageKey = initialLanguageKey?.takeIf { key -> languageItems.any { it.key == key } }
                ?: languageItems.firstOrNull { it.key != SubtitleOffLanguageKey }?.key
                ?: SubtitleOffLanguageKey
        }
    }
    val options = remember(activeLanguageKey, subtitleTracks, addonSubtitles) {
        buildSubtitleSelectionOptions(activeLanguageKey, subtitleTracks, addonSubtitles)
    }
    val keyedOptions = remember(options) { options.withDuplicateSafeLazyKeys { it.id } }
    // Merge requests are built during composition, not in the click handler:
    // the addon label falls back to the localized language name, which is
    // only available in a composable scope. The option lists are per-language
    // and small, so rebuilding this map on recomposition is cheap.
    val requestsByOptionId = options.associate { option ->
        val request = when (option) {
            is SubtitleSelectionOption.BuiltIn -> ManualMergeTargetRequest.Embedded(
                trackId = option.track.id,
                language = option.track.language,
                label = localizedTrackDisplayName(
                    option.track.label,
                    option.track.language,
                    option.track.index,
                ),
            )
            is SubtitleSelectionOption.Addon -> ManualMergeTargetRequest.External(
                url = option.subtitle.url,
                language = option.subtitle.language,
                label = option.subtitle.title?.takeIf { it.isNotBlank() }
                    ?: languageLabelForCode(option.subtitle.language),
                addonId = option.subtitle.addonId,
                addonName = option.subtitle.addonName,
                title = option.subtitle.title,
                languageTagKey = option.subtitle.languageTag?.storageKey(),
                aiTranslated = option.subtitle.aiTranslated,
                releaseGroup = option.subtitle.releaseGroup,
            )
        }
        option.id to request
    }
    val languageListState = rememberLazyListState()
    val optionsListState = rememberLazyListState()

    LaunchedEffect(visible) {
        if (!visible) return@LaunchedEffect
        val languageIndex = languageItems.indexOfFirst { it.key == activeLanguageKey }
        if (languageIndex >= 0) {
            languageListState.scrollToItem(languageIndex)
        }
        val optionId = activeOptionId ?: return@LaunchedEffect
        val optionIndex = options.indexOfFirst { it.id == optionId }
        if (optionIndex >= 0) {
            optionsListState.scrollToItem(optionIndex)
        }
    }

    PlayerOverlayScaffold(
        visible = visible,
        onDismiss = onDismiss,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 36.dp, bottom = 76.dp),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val compactWidth = maxWidth < 600.dp
            val languageRailWidth = if (compactWidth) (maxWidth - 10.dp).coerceAtLeast(120.dp) * 0.38f else 200.dp
            val optionsRailWidth = if (compactWidth) (maxWidth - 10.dp).coerceAtLeast(120.dp) * 0.62f else 300.dp

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .align(Alignment.TopStart),
                verticalArrangement = Arrangement.Top,
            ) {
                Text(
                    text = "选择合并字幕",
                    color = Color.White,
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.padding(bottom = 12.dp),
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    SubtitleRail(
                        title = stringResource(Res.string.compose_player_languages),
                        width = languageRailWidth,
                    ) {
                        LazyColumn(
                            state = languageListState,
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            contentPadding = PaddingValues(vertical = 8.dp),
                        ) {
                            items(languageItems, key = { it.key }) { item ->
                                SubtitleLanguageRow(
                                    item = item,
                                    selected = item.key == activeLanguageKey,
                                    onClick = {
                                        activeLanguageKey = item.key
                                        if (item.key == SubtitleOffLanguageKey && activeOptionId != null) {
                                            onCancelMerge()
                                        }
                                    },
                                )
                            }
                        }
                    }

                    SubtitleRail(
                        title = stringResource(Res.string.compose_player_subtitles),
                        width = optionsRailWidth,
                    ) {
                        when {
                            options.isEmpty() -> {
                                SubtitleRailEmptyState(
                                    text = stringResource(Res.string.compose_player_none),
                                )
                            }

                            else -> {
                                LazyColumn(
                                    state = optionsListState,
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                    contentPadding = PaddingValues(vertical = 8.dp),
                                ) {
                                    items(keyedOptions, key = { it.lazyKey }) { keyedOption ->
                                        val option = keyedOption.value
                                        SubtitleOptionRow(
                                            option = option,
                                            selected = option.id == activeOptionId,
                                            onClick = {
                                                requestsByOptionId[option.id]?.let { request ->
                                                    onMergeTargetPicked(request, option.id)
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
        }
    }
}
