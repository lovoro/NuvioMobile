package com.nuvio.app.features.player

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

@Composable
internal actual fun rememberPlayerSubtitleSrtExporter(): (fileName: String, content: String) -> Unit {
    val context = LocalContext.current
    val pendingContent = remember { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/x-subrip"),
    ) { uri ->
        val content = pendingContent.value
        pendingContent.value = null
        if (uri != null && content != null) {
            runCatching {
                val output = context.contentResolver.openOutputStream(uri)
                    ?: error("无法创建字幕文件")
                output.use { it.write(content.toByteArray(Charsets.UTF_8)) }
            }
        }
    }
    return remember(context, launcher) {
        { fileName, content ->
            pendingContent.value = content
            launcher.launch(fileName)
        }
    }
}
