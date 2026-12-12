package com.nuvio.app.features.player

data class PersistedPlayerTrackPreference(
    val subtitleType: String? = null,
    val subtitleLanguage: String? = null,
    val subtitleName: String? = null,
    val subtitleTrackId: String? = null,
    val addonSubtitleId: String? = null,
    val addonSubtitleUrl: String? = null,
    val addonSubtitleAddonName: String? = null,
    val addonSubtitleAddonId: String? = null,
    val addonSubtitleLabel: String? = null,
    val addonSubtitleTitle: String? = null,
    val addonSubtitleLanguageTag: String? = null,
    val addonSubtitleAiTranslated: Boolean? = null,
    val audioLanguage: String? = null,
    val audioName: String? = null,
    val audioTrackId: String? = null,
    val subtitleIsForced: Boolean? = null,
    // Manual-merge combo remembered per series: the second subtitle the
    // user merged into the learning panel, restored on the next episode.
    val mergeType: String? = null,
    val mergeLanguage: String? = null,
    val mergeLabel: String? = null,
    val mergeTrackId: String? = null,
    val mergeAddonId: String? = null,
    val mergeAddonName: String? = null,
    val mergeTitle: String? = null,
    val mergeLanguageTag: String? = null,
    val mergeAiTranslated: Boolean? = null,
    val addonSubtitleReleaseGroup: String? = null,
    val mergeReleaseGroup: String? = null,
)

object PersistedSubtitleSelectionType {
    const val INTERNAL = "INTERNAL"
    const val ADDON = "ADDON"
    const val DISABLED = "DISABLED"
}

object PersistedManualMergeType {
    const val EMBEDDED = "EMBEDDED"
    const val EXTERNAL = "EXTERNAL"
}

internal expect object PlayerTrackPreferenceStorage {
    fun load(contentId: String): PersistedPlayerTrackPreference?
    fun save(contentId: String, preference: PersistedPlayerTrackPreference)
    fun loadSubtitleDelayMs(videoId: String): Int?
    fun saveSubtitleDelayMs(videoId: String, delayMs: Int)
    fun loadAudioDelayMs(audioOutputKey: String): Int?
    fun saveAudioDelayMs(audioOutputKey: String, delayMs: Int)
}
