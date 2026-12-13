package com.nuvio.app.features.player

internal val PlayerScreenRuntime.subtitleStyle: SubtitleStyleState
    get() = playerSettingsUiState.subtitleStyle

internal val PlayerScreenRuntime.isAssSubtitleStyleActive: Boolean
    get() {
        if (playerController?.rendersAssNatively != true) return false
        if (useCustomSubtitles) return selectedAddonSubtitle?.formatBadge == SubtitleFormatBadge.ASS
        return subtitleTracks.firstOrNull { it.index == selectedSubtitleIndex }?.formatBadge == SubtitleFormatBadge.ASS
    }

internal val PlayerScreenRuntime.activeSubtitleStyle: SubtitleStyleState
    get() = if (isAssSubtitleStyleActive) playerSettingsUiState.assSubtitleStyle else subtitleStyle

internal val PlayerScreenRuntime.activeAddonSubtitleType: String
    get() = contentType ?: parentMetaType

internal val PlayerScreenRuntime.addonSubtitleFetchKey: String?
    get() = buildAddonSubtitleFetchKey(
        addons = addonsUiState.addons,
        type = activeAddonSubtitleType,
        videoId = activeVideoId,
    )

/** Addon subtitles plus the subtitles the user imported for this video. */
internal val PlayerScreenRuntime.allAddonSubtitles: List<AddonSubtitle>
    get() = if (importedAddonSubtitles.isEmpty()) {
        addonSubtitles
    } else {
        addonSubtitles + importedAddonSubtitles
    }

internal val PlayerScreenRuntime.visibleAddonSubtitles: List<AddonSubtitle>
    get() {
        val filtered = filterAddonSubtitlesForSettings(
            subtitles = allAddonSubtitles,
            settings = playerSettingsUiState,
        )
        val selectedId = selectedAddonSubtitleId ?: return filtered
        if (filtered.any { it.matchesSelection(selectedId) }) return filtered
        val selectedSub = allAddonSubtitles.findSelectedAddon(selectedId) ?: return filtered
        return listOf(selectedSub) + filtered
    }

internal val PlayerScreenRuntime.selectedAddonSubtitle: AddonSubtitle?
    get() {
        val selectedId = selectedAddonSubtitleId ?: return null
        return allAddonSubtitles.findSelectedAddon(selectedId)
            ?: visibleAddonSubtitles.findSelectedAddon(selectedId)
    }

/**
 * Learning loads only ever start from a subtitle selection, so toggling
 * learning mode back on would leave the panel empty until the viewer
 * re-taps a track. Re-apply the current selection's learning registration
 * (the same calls the subtitle picker makes) when the mode is re-enabled.
 * Server tracks are skipped: re-selecting one would restart the stream.
 */
internal fun PlayerScreenRuntime.reloadLearningSelectionAfterModeEnabled() {
    if (serverSubtitleTracks.isNotEmpty()) return
    val addon = selectedAddonSubtitle
    if (useCustomSubtitles && addon != null) {
        PlayerLearningSubtitleState.beginLoading(addon.display)
        attachSelectedAddonSubtitleWithAutoSync(addon.url)
    } else if (selectedSubtitleIndex >= 0) {
        playerController?.selectSubtitleTrack(selectedSubtitleIndex)
    }
}

internal fun PlayerScreenRuntime.updateTrackPreference(
    update: (PersistedPlayerTrackPreference) -> PersistedPlayerTrackPreference,
) {
    if (parentMetaId.isBlank()) return
    val current = PlayerTrackPreferenceStorage.load(parentMetaId) ?: PersistedPlayerTrackPreference()
    PlayerTrackPreferenceStorage.save(parentMetaId, update(current))
}

internal fun PlayerScreenRuntime.persistAudioPreference(track: AudioTrack?) {
    isUserExplicitAudioSelection = true
    preferredAudioSelectionApplied = true
    updateTrackPreference { current ->
        current.copy(
            audioLanguage = track?.language,
            audioName = track?.label,
            audioTrackId = track?.id,
        )
    }
}

internal fun PlayerScreenRuntime.persistInternalSubtitlePreference(track: SubtitleTrack?) {
    updateTrackPreference { current ->
        current.copy(
            subtitleType = if (track == null) {
                PersistedSubtitleSelectionType.DISABLED
            } else {
                PersistedSubtitleSelectionType.INTERNAL
            },
            subtitleLanguage = track?.language,
            subtitleName = track?.label,
            subtitleTrackId = track?.id,
            subtitleIsForced = track?.isForced,
            addonSubtitleId = null,
            addonSubtitleUrl = null,
            addonSubtitleAddonName = null,
            addonSubtitleAddonId = null,
            addonSubtitleLabel = null,
            addonSubtitleTitle = null,
            addonSubtitleLanguageTag = null,
            addonSubtitleAiTranslated = null,
            addonSubtitleReleaseGroup = null,
        )
    }
}

/**
 * Selects an addon subtitle exactly as if the user had tapped it in the
 * subtitle picker: marks it current, persists the preference, and attaches
 * it (through the AutoSync entry point). Used by the subtitle import flow so
 * a freshly imported subtitle loads immediately instead of waiting for a
 * manual pick.
 */
internal fun PlayerScreenRuntime.selectAddonSubtitle(addon: AddonSubtitle) {
    isUserExplicitSubtitleSelection = true
    selectedAddonSubtitleId = addon.selectionKey
    selectedSubtitleIndex = -1
    useCustomSubtitles = true
    preferredSubtitleSelectionApplied = true
    persistAddonSubtitlePreference(addon)
    if (playerSettingsUiState.learningDataActive) {
        PlayerLearningSubtitleState.beginLoading(addon.display)
    }
    attachSelectedAddonSubtitleWithAutoSync(addon.url)
    if (hasBurnedInServerSubtitle) clearServerSubtitleTrack()
}

/**
 * Applies a freshly stored imported subtitle (from the file picker or the
 * relay): lists it with the video's imported subtitles and selects it, the
 * same end state as the import picker's success path.
 */
/**
 * True for subtitles imported into this video (file picker, relay
 * translation, cloud-library restore). They belong to one episode only, so
 * they must never become the series preference: the next episode would
 * then match against the imported (Chinese/bilingual) identity instead of
 * the original source track the translation came from.
 */
internal val AddonSubtitle.isImportedSubtitleEntry: Boolean
    get() = id.startsWith("imported:") || url.isLocalSubtitleUri()

/**
 * Saves the currently selected source subtitle (the English track being
 * translated) as the series preference, so the next episode restores by
 * its identity (release group, subtitle id, addon) even after the
 * translated import takes over the display. No-op when the current
 * selection is itself an imported subtitle or nothing is selected.
 */
internal fun PlayerScreenRuntime.persistCurrentSourceSubtitlePreference() {
    val addon = selectedAddonSubtitle
    if (useCustomSubtitles && addon != null) {
        if (!addon.isImportedSubtitleEntry) persistAddonSubtitlePreference(addon)
        return
    }
    val track = subtitleTracks.firstOrNull { it.index == selectedSubtitleIndex }
    if (track != null) persistInternalSubtitlePreference(track)
}

internal suspend fun PlayerScreenRuntime.applyImportedSubtitleRecord(
    record: ImportedSubtitleRecord,
) {
    // Keep the original source track as the series preference before the
    // imported translation replaces it on screen.
    persistCurrentSourceSubtitlePreference()
    val entry = record.toAddonSubtitle()
    importedAddonSubtitles =
        (importedAddonSubtitles + entry).distinctBy { it.id }
    selectAddonSubtitle(entry)
}

internal fun PlayerScreenRuntime.persistAddonSubtitlePreference(subtitle: AddonSubtitle) {
    // Imported subtitles are per-episode; persisting one would overwrite
    // the series source-track preference (see isImportedSubtitleEntry).
    if (subtitle.isImportedSubtitleEntry) return
    updateTrackPreference { current ->
        current.copy(
            subtitleType = PersistedSubtitleSelectionType.ADDON,
            subtitleLanguage = subtitle.language,
            subtitleName = subtitle.display,
            subtitleTrackId = null,
            addonSubtitleId = subtitle.id,
            addonSubtitleUrl = subtitle.url,
            addonSubtitleAddonName = subtitle.addonName,
            addonSubtitleAddonId = subtitle.addonId,
            addonSubtitleLabel = subtitle.label,
            addonSubtitleTitle = subtitle.title,
            addonSubtitleLanguageTag = subtitle.languageTag?.storageKey(),
            addonSubtitleAiTranslated = subtitle.aiTranslated,
            addonSubtitleReleaseGroup = subtitle.releaseGroup,
            subtitleIsForced = null,
        )
    }
}

/**
 * Remembers (or clears, when [request] is null) the manual-merge combo for
 * this series, so the next episode restores the same pairing.
 */
internal fun PlayerScreenRuntime.persistManualMergePreference(
    request: ManualMergeTargetRequest?,
) {
    manualMergeRestoreApplied = true
    updateTrackPreference { current ->
        when (request) {
            null -> current.copy(
                mergeType = null,
                mergeLanguage = null,
                mergeLabel = null,
                mergeTrackId = null,
                mergeAddonId = null,
                mergeAddonName = null,
                mergeTitle = null,
                mergeLanguageTag = null,
                mergeAiTranslated = null,
                mergeReleaseGroup = null,
            )
            is ManualMergeTargetRequest.Embedded -> current.copy(
                mergeType = PersistedManualMergeType.EMBEDDED,
                mergeLanguage = request.language,
                mergeLabel = request.label,
                mergeTrackId = request.trackId,
                mergeAddonId = null,
                mergeAddonName = null,
                mergeTitle = null,
                mergeLanguageTag = null,
                mergeAiTranslated = null,
                mergeReleaseGroup = null,
            )
            is ManualMergeTargetRequest.External -> current.copy(
                mergeType = PersistedManualMergeType.EXTERNAL,
                mergeLanguage = request.language,
                mergeLabel = request.label,
                mergeTrackId = null,
                mergeAddonId = request.addonId,
                mergeAddonName = request.addonName,
                mergeTitle = request.title,
                mergeLanguageTag = request.languageTagKey,
                mergeAiTranslated = request.aiTranslated,
                mergeReleaseGroup = request.releaseGroup,
            )
        }
    }
}

/**
 * Re-applies the remembered manual-merge combo once the source subtitle is
 * selected and the target lists are available. Embedded targets match by
 * language/label; external targets use the same ranked matching as the
 * remembered addon subtitle. Gives up quietly when no target matches.
 */
internal fun PlayerScreenRuntime.restorePersistedManualMergeIfNeeded() {
    if (manualMergeRestoreApplied) return
    if (!playerSettingsUiState.learningDataActive) return
    val preference = PlayerTrackPreferenceStorage.load(parentMetaId)
    val mergeType = preference?.mergeType
    if (preference == null || mergeType.isNullOrBlank()) {
        manualMergeRestoreApplied = true
        return
    }
    // Wait for the source subtitle selection to settle first.
    if (selectedSubtitleIndex < 0 && selectedAddonSubtitleId.isNullOrBlank()) return
    if (PlayerLearningSubtitleState.manualMergeTargetLabel != null) {
        manualMergeRestoreApplied = true
        return
    }
    when (mergeType) {
        PersistedManualMergeType.EMBEDDED -> {
            if (!hasScannedTextTracksOnce) return
            val candidates = subtitleTracks.filter { it.index != selectedSubtitleIndex }
            val index = findPersistedSubtitleTrackIndex(
                candidates,
                PersistedPlayerTrackPreference(
                    subtitleLanguage = preference.mergeLanguage,
                    subtitleName = preference.mergeLabel,
                    subtitleTrackId = preference.mergeTrackId,
                ),
            )
            manualMergeRestoreApplied = true
            val track = candidates.firstOrNull { it.index == index } ?: return
            PlayerLearningSubtitleState.requestManualMergeTarget(
                ManualMergeTargetRequest.Embedded(
                    trackId = track.id,
                    language = track.language,
                    label = track.label,
                ),
                SubtitleSelectionOption.BuiltIn(track).id,
            )
        }
        PersistedManualMergeType.EXTERNAL -> {
            val fetchKey = addonSubtitleFetchKey.takeUnless {
                activeSourceUrl.startsWith("file:") && externalSubtitles.isNotEmpty()
            }
            val effectiveFetchKey = buildEffectiveAddonSubtitleFetchKey(
                fetchKey = fetchKey,
                isP2p = p2pResolvedSourceUrl != null,
            )
            if (effectiveFetchKey != null && autoFetchedAddonSubtitlesForKey != effectiveFetchKey) {
                return
            }
            if (isLoadingAddonSubtitles) return
            manualMergeRestoreApplied = true
            val subtitle = findPersistedAddonSubtitle(
                allAddonSubtitles,
                PersistedPlayerTrackPreference(
                    subtitleLanguage = preference.mergeLanguage,
                    subtitleName = preference.mergeLabel,
                    addonSubtitleAddonId = preference.mergeAddonId,
                    addonSubtitleAddonName = preference.mergeAddonName,
                    addonSubtitleTitle = preference.mergeTitle,
                    addonSubtitleLanguageTag = preference.mergeLanguageTag,
                    addonSubtitleAiTranslated = preference.mergeAiTranslated,
                    addonSubtitleReleaseGroup = preference.mergeReleaseGroup,
                ),
            ) ?: return
            if (subtitle.selectionKey == selectedAddonSubtitleId) return
            PlayerLearningSubtitleState.requestManualMergeTarget(
                ManualMergeTargetRequest.External(
                    url = subtitle.url,
                    language = subtitle.language,
                    label = subtitle.title?.takeIf { it.isNotBlank() } ?: subtitle.display,
                    addonId = subtitle.addonId,
                    addonName = subtitle.addonName,
                    title = subtitle.title,
                    languageTagKey = subtitle.languageTag?.storageKey(),
                    aiTranslated = subtitle.aiTranslated,
                    releaseGroup = subtitle.releaseGroup,
                ),
                SubtitleSelectionOption.Addon(subtitle).id,
            )
        }
        else -> manualMergeRestoreApplied = true
    }
}

internal fun PlayerScreenRuntime.restorePersistedTrackPreferenceIfNeeded(): Boolean {
    if (trackPreferenceRestoreApplied) return true
    // A pending carry-over describes the selection playing right now; it wins over the stored
    // preference (same ordering as NuvioTV).
    if (pendingEngineSwitchTrackPreference?.sourceIdentity == activePlaybackIdentity) return true
    val preference = PlayerTrackPreferenceStorage.load(parentMetaId)
    if (preference == null) {
        trackPreferenceRestoreApplied = true
        return true
    }

    restorePersistedAudioPreference(preference)

    // A subtitle selection the user already made this session (for example
    // importing a subtitle, which auto-selects it) always wins over the
    // preference stored by a previous session; the stored one must not
    // stomp it when this restore happens to run late, after the tracks
    // become available. (The audio preference above still applies.)
    if (isUserExplicitSubtitleSelection) {
        trackPreferenceRestoreApplied = true
        return true
    }

    when (preference.subtitleType) {
        PersistedSubtitleSelectionType.DISABLED -> {
            playerController?.selectSubtitleTrack(-1)
            selectedSubtitleIndex = -1
            selectedAddonSubtitleId = null
            useCustomSubtitles = false
            preferredSubtitleSelectionApplied = true
            isUserExplicitSubtitleSelection = true
        }
        PersistedSubtitleSelectionType.INTERNAL -> {
            if (subtitleTracks.isNotEmpty()) {
                val restoredSubtitleIndex = findPersistedSubtitleTrackIndex(subtitleTracks, preference)
                if (restoredSubtitleIndex >= 0) {
                    if (useCustomSubtitles) {
                        playerController?.clearExternalSubtitleAndSelect(restoredSubtitleIndex)
                    } else {
                        playerController?.selectSubtitleTrack(restoredSubtitleIndex)
                    }
                    selectedSubtitleIndex = restoredSubtitleIndex
                    selectedAddonSubtitleId = null
                    useCustomSubtitles = false
                    preferredSubtitleSelectionApplied = true
                    isUserExplicitSubtitleSelection = true
                }
            }
        }
        PersistedSubtitleSelectionType.ADDON -> {
            if (!isUserExplicitSubtitleSelection) {
                // A persisted imported subtitle can only be matched once this
                // video's imported records have been loaded from disk.
                val persistedUrl = preference.addonSubtitleUrl
                if (!persistedUrl.isNullOrBlank() && persistedUrl.isLocalSubtitleUri()) {
                    val videoKey = activeVideoId?.takeIf { it.isNotBlank() } ?: activeSourceUrl
                    if (importedSubtitlesLoadedVideoKey != videoKey) return false
                    // Legacy preference written by an imported subtitle of
                    // another episode: its identity (Chinese/bilingual,
                    // local file) must not steer this episode's matching.
                    // Skip restore and let auto-selection run; the next
                    // manual source pick re-saves a clean preference.
                    if (importedAddonSubtitles.none { it.url == persistedUrl }) {
                        trackPreferenceRestoreApplied = true
                        return true
                    }
                }
                val fetchKey = addonSubtitleFetchKey.takeUnless {
                    activeSourceUrl.startsWith("file:") && externalSubtitles.isNotEmpty()
                }
                val effectiveFetchKey = buildEffectiveAddonSubtitleFetchKey(
                    fetchKey = fetchKey,
                    isP2p = p2pResolvedSourceUrl != null,
                )
                if (effectiveFetchKey != null && autoFetchedAddonSubtitlesForKey != effectiveFetchKey) return false

                val subtitle = findPersistedAddonSubtitle(allAddonSubtitles, preference)
                val canRestoreWhileLoading = subtitle != null && (
                    subtitle.url == preference.addonSubtitleUrl ||
                        preference.addonSubtitleAddonName.isNullOrBlank() ||
                        subtitle.addonName.equals(preference.addonSubtitleAddonName, ignoreCase = true)
                    )
                if (isLoadingAddonSubtitles && !canRestoreWhileLoading) return false
                if (subtitle != null) {
                    selectedAddonSubtitleId = subtitle.selectionKey
                    selectedSubtitleIndex = -1
                    useCustomSubtitles = true
                    if (playerSettingsUiState.learningDataActive) {
                        PlayerLearningSubtitleState.beginLoading(subtitle.display)
                    }
                    if (!maybeAutoSyncRestoredSubtitleAtStart(subtitle.url)) { // AutoSync hook
                        playerController?.setSubtitleUri(subtitle.url)
                    }
                    preferredSubtitleSelectionApplied = true
                    isUserExplicitSubtitleSelection = true
                }
            }
        }
    }

    trackPreferenceRestoreApplied = audioTracks.isNotEmpty() ||
        (preference.audioTrackId.isNullOrBlank() && preference.audioLanguage.isNullOrBlank() &&
            preference.audioName.isNullOrBlank())
    return true
}

internal fun PlayerScreenRuntime.refreshTracks() {
    val ctrl = playerController ?: return
    val previousAudioIndex = selectedAudioIndex
    audioTracks = ctrl.getAudioTracks()
    subtitleTracks = ctrl.getSubtitleTracks()
    val selectedAudio = audioTracks.firstOrNull { it.isSelected }
    if (selectedAudio != null) selectedAudioIndex = selectedAudio.index
    val selectedSub = subtitleTracks.firstOrNull { it.isSelected }
    if (selectedSub != null && !useCustomSubtitles) selectedSubtitleIndex = selectedSub.index
    if (!playbackSnapshot.isLoading) {
        hasScannedTextTracksOnce = true
    }

    if (selectedAudioIndex != previousAudioIndex && !isUserExplicitSubtitleSelection) {
        preferredSubtitleSelectionApplied = false
    }

    val subtitlePreferenceReady = restorePersistedTrackPreferenceIfNeeded()
    restorePersistedManualMergeIfNeeded()

    val preferredAudioTargets = preferredAudioLanguageTargets

    applyPreferredAudioTrack(preferredAudioTargets)

    if (subtitlePreferenceReady && (preferredAudioSelectionApplied || audioTracks.isEmpty())) {
        tryAutoSelectPreferredSubtitleFromAvailableTracks(preferredAudioTargets)
    }

    // The engine may have just switched: restore the selection captured before the switch.
    applyPendingEngineSwitchTrackPreference()
}

private fun PlayerScreenRuntime.tryAutoSelectPreferredSubtitleFromAvailableTracks(
    preferredAudioTargets: List<String>,
) {
    if (isUserExplicitSubtitleSelection) return

    val preferredSubtitleLanguage = normalizeLanguageCode(
        playerSettingsUiState.preferredSubtitleLanguage,
    )
    val preferredSubtitleTargets = if (
        preferredSubtitleLanguage == SubtitleLanguageOption.NONE ||
        preferredSubtitleLanguage == SubtitleLanguageOption.FORCED
    ) {
        emptyList()
    } else {
        resolvePreferredSubtitleLanguageTargets(
            preferredSubtitleLanguage = playerSettingsUiState.preferredSubtitleLanguage,
            secondaryPreferredSubtitleLanguage = playerSettingsUiState.secondaryPreferredSubtitleLanguage,
            deviceLanguages = DeviceLanguagePreferences.preferredLanguageCodes(),
        )
    }
    val primaryTarget = preferredSubtitleTargets.firstOrNull()

    if (preferredSubtitleSelectionApplied) {
        val currentSelectedLang = when {
            selectedAddonSubtitle != null -> selectedAddonSubtitle?.language
            selectedSubtitleIndex >= 0 -> subtitleTracks.firstOrNull { it.index == selectedSubtitleIndex }?.language
            else -> null
        }
        val isPrimarySatisfied = primaryTarget != null && currentSelectedLang != null &&
            SubtitleLanguageMatching.matchesLanguageCode(currentSelectedLang, primaryTarget)
        val hasBetterAddonMatch = !isPrimarySatisfied && primaryTarget != null &&
            addonSubtitles.any { SubtitleLanguageMatching.matchesLanguageCode(it.language, primaryTarget) }
        if (!hasBetterAddonMatch) return
    }

    val selectedAudioTrack = audioTracks.firstOrNull { track -> track.index == selectedAudioIndex }
        ?: audioTracks.firstOrNull { it.isSelected }
    val selectionPlan = resolveSubtitleAutoSelectionPlan(
        selectedAudioTrack = selectedAudioTrack,
        preferredAudioTargets = preferredAudioTargets,
        preferredSubtitleTargets = preferredSubtitleTargets,
        useForcedSubtitles = subtitleStyle.useForcedSubtitles,
    )
    if (selectionPlan == null) {
        disableAutomaticSubtitleSelection()
        return
    }
    if (selectionPlan.targets.isEmpty()) {
        disableAutomaticSubtitleSelection()
        preferredSubtitleSelectionApplied = true
        return
    }

    val internalIndex = findPreferredSubtitleTrackIndex(
        tracks = subtitleTracks,
        targets = selectionPlan.targets,
        mode = selectionPlan.mode,
        selectedAudioTrack = selectedAudioTrack,
    )
    if (internalIndex >= 0 && hasScannedTextTracksOnce) {
        val matchedTrack = subtitleTracks[internalIndex]
        val trackVariant = SubtitleLanguageMatching.detectTrackLanguageVariant(
            language = matchedTrack.language,
            name = matchedTrack.label,
            trackId = matchedTrack.id,
        )
        val matchedTargetPosition = selectionPlan.targets.indexOfFirst { target ->
            val normalizedTarget = SubtitleLanguageMatching.normalizeLanguageCode(target)
            trackVariant == normalizedTarget ||
                SubtitleLanguageMatching.matchesLanguageCode(trackVariant, target)
        }
        if (matchedTargetPosition > 0 && isLoadingAddonSubtitles) {
            return
        }
        if (matchedTargetPosition > 0 && !isLoadingAddonSubtitles) {
            val primaryAddonMatch = addonSubtitles.firstOrNull { subtitle ->
                SubtitleLanguageMatching.matchesLanguageCode(subtitle.language, selectionPlan.targets.first())
            }
            if (primaryAddonMatch != null) {
                preferredSubtitleSelectionApplied = true
                selectedAddonSubtitleId = primaryAddonMatch.selectionKey
                selectedSubtitleIndex = -1
                useCustomSubtitles = true
                if (playerSettingsUiState.learningDataActive) {
                    PlayerLearningSubtitleState.beginLoading(primaryAddonMatch.display)
                }
                if (!maybeAutoSyncPreferredSubtitleAtStart(primaryAddonMatch)) { // AutoSync hook
                    playerController?.setSubtitleUri(primaryAddonMatch.url)
                }
                return
            }
        }
        preferredSubtitleSelectionApplied = true
        if (selectedSubtitleIndex != internalIndex || selectedAddonSubtitleId != null) {
            if (useCustomSubtitles) {
                playerController?.clearExternalSubtitleAndSelect(internalIndex)
            } else {
                playerController?.selectSubtitleTrack(internalIndex)
            }
            selectedSubtitleIndex = internalIndex
            selectedAddonSubtitleId = null
            useCustomSubtitles = false
        }
        return
    }

    if (selectionPlan.mode == SubtitleAutoSelectionMode.FORCED_ONLY) {
        val requiredForcedTarget = selectionPlan.targets.firstOrNull() ?: return
        if (!hasScannedTextTracksOnce) return
        if (isLoadingAddonSubtitles) {
            val currentTrack = subtitleTracks.firstOrNull { it.index == selectedSubtitleIndex }
            if (currentTrack != null && !currentTrack.isForced) {
                disableAutomaticSubtitleSelection()
            }
            return
        }
        val forcedAddonMatch = if (selectedAudioTrack != null) {
            addonSubtitles.firstOrNull { subtitle ->
                addonSubtitleIsForced(subtitle) &&
                    addonSubtitleMatchesLanguage(subtitle, requiredForcedTarget) &&
                    addonSubtitleMatchesSelectedAudioLanguage(subtitle, selectedAudioTrack)
            }
        } else {
            null
        }
        preferredSubtitleSelectionApplied = true
        if (forcedAddonMatch != null) {
            selectedAddonSubtitleId = forcedAddonMatch.selectionKey
            selectedSubtitleIndex = -1
            useCustomSubtitles = true
            if (playerSettingsUiState.learningDataActive) {
                PlayerLearningSubtitleState.beginLoading(forcedAddonMatch.display)
            }
            playerController?.setSubtitleUri(forcedAddonMatch.url)
        } else {
            disableAutomaticSubtitleSelection()
        }
        return
    }

    val selectedAddon = selectedAddonSubtitle
    val selectedAddonMatchesTarget = selectedAddon != null &&
        (!subtitleStyle.useForcedSubtitles || !addonSubtitleIsForced(selectedAddon)) &&
        selectionPlan.targets.any { target ->
            SubtitleLanguageMatching.matchesLanguageCode(selectedAddon.language, target)
        }
    if (selectedAddonMatchesTarget && selectedAddon != null) {
        val selectedMatchesPrimary = SubtitleLanguageMatching.matchesLanguageCode(
            selectedAddon.language,
            selectionPlan.targets.first(),
        )
        if (selectedMatchesPrimary) {
            preferredSubtitleSelectionApplied = true
            maybeAutoSyncPreferredSubtitleAtStart(selectedAddon) // AutoSync hook
            return
        }
    }

    if (!hasScannedTextTracksOnce) return
    if (playbackSnapshot.isLoading) return

    val addonMatch = selectionPlan.targets.firstNotNullOfOrNull { target ->
        addonSubtitles.firstOrNull { subtitle ->
            (!subtitleStyle.useForcedSubtitles || !addonSubtitleIsForced(subtitle)) &&
                SubtitleLanguageMatching.matchesLanguageCode(subtitle.language, target)
        }
    }
    if (addonMatch != null) {
        preferredSubtitleSelectionApplied = true
        selectedAddonSubtitleId = addonMatch.selectionKey
        selectedSubtitleIndex = -1
        useCustomSubtitles = true
        if (playerSettingsUiState.learningDataActive) {
            PlayerLearningSubtitleState.beginLoading(addonMatch.display)
        }
        if (!maybeAutoSyncPreferredSubtitleAtStart(addonMatch)) { // AutoSync hook
            playerController?.setSubtitleUri(addonMatch.url)
        }
    } else if (!preferredSubtitleSelectionApplied) {
        disableAutomaticSubtitleSelection()
        // Slower add-ons may still return a match, so only finish once loading is done.
        preferredSubtitleSelectionApplied = !isLoadingAddonSubtitles
    }
}

private fun PlayerScreenRuntime.disableAutomaticSubtitleSelection() {
    if (selectedSubtitleIndex != -1 || subtitleTracks.any { it.isSelected }) {
        playerController?.selectSubtitleTrack(-1)
    }
    selectedSubtitleIndex = -1
    selectedAddonSubtitleId = null
    useCustomSubtitles = false
}
