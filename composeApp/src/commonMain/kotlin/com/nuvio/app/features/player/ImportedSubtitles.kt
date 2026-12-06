package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.player_imported_subtitle_source
import org.jetbrains.compose.resources.getString

/**
 * A subtitle file the user imported from device storage for one video.
 * Imported subtitles join the video's addon-subtitle list (official picker
 * and manual-merge picker alike) and load through the same paths as addon
 * subtitles; their url is a local file URI the platform text fetcher
 * resolves from disk instead of the network.
 */
internal data class ImportedSubtitleRecord(
    val id: String,
    val fileName: String,
    val language: String,
    val url: String,
)

internal expect suspend fun loadImportedSubtitleRecords(
    videoKey: String,
): List<ImportedSubtitleRecord>

/**
 * Stores subtitle bytes obtained from the network (the subtitle relay's
 * finished translation) exactly as if the user had picked that file in the
 * import picker: validated, written under the video's imported-subtitles
 * directory, indexed, and returned as a record.
 */
internal expect suspend fun storeImportedSubtitleBytes(
    videoKey: String,
    fileName: String,
    bytes: ByteArray,
): ImportedSubtitleRecord

/**
 * Remembers a launcher for the system file picker. Invoking the returned
 * function with the current video's key opens the picker; a picked file is
 * stored against that key and reported through [onResult].
 */
@Composable
internal expect fun rememberImportedSubtitlePickerLauncher(
    onResult: (Result<ImportedSubtitleRecord>) -> Unit,
): (String) -> Unit

internal suspend fun ImportedSubtitleRecord.toAddonSubtitle(): AddonSubtitle {
    val source = getString(Res.string.player_imported_subtitle_source)
    return AddonSubtitle(
        id = "imported:$id",
        url = url,
        language = language,
        display = "${getLanguageLabelForCode(language)} · $source",
        addonName = source,
        title = fileName,
    )
}
