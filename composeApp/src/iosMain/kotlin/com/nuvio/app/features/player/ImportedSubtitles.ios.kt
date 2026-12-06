package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

internal actual suspend fun loadImportedSubtitleRecords(
    videoKey: String,
): List<ImportedSubtitleRecord> = emptyList()

@Composable
internal actual fun rememberImportedSubtitlePickerLauncher(
    onResult: (Result<ImportedSubtitleRecord>) -> Unit,
): (String) -> Unit = remember {
    { onResult(Result.failure(UnsupportedOperationException("Subtitle import is not supported on this platform"))) }
}

internal actual suspend fun storeImportedSubtitleBytes(
    videoKey: String,
    fileName: String,
    bytes: ByteArray,
): ImportedSubtitleRecord =
    throw UnsupportedOperationException("Subtitle import is not supported on this platform")
