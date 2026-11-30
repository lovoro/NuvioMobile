package com.nuvio.app.features.player

import androidx.compose.runtime.Composable

@Composable
internal actual fun rememberPlayerSubtitleSrtExporter(): (fileName: String, content: String) -> Unit =
    { _, _ -> }
