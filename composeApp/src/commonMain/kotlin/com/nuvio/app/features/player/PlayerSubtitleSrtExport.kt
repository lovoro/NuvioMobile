package com.nuvio.app.features.player

import androidx.compose.runtime.Composable

@Composable
internal expect fun rememberPlayerSubtitleSrtExporter(): (fileName: String, content: String) -> Unit

internal fun buildLearningSubtitleSrt(cues: List<LearningSubtitleCue>): String {
    val validCues = cues
        .filter { it.endTimeMs > it.startTimeMs && it.displayText.isNotBlank() }
        .sortedBy { it.startTimeMs }
    if (validCues.isEmpty()) return ""

    return validCues.mapIndexed { index, cue ->
        buildString {
            append(index + 1)
            append('\n')
            append(formatSrtTimestamp(cue.startTimeMs))
            append(" --> ")
            append(formatSrtTimestamp(cue.endTimeMs))
            append('\n')
            append(cue.displayText)
        }
    }.joinToString("\n\n", postfix = "\n")
}

private fun formatSrtTimestamp(timeMs: Long): String {
    val safeTime = timeMs.coerceAtLeast(0L)
    val hours = safeTime / 3_600_000L
    val minutes = (safeTime % 3_600_000L) / 60_000L
    val seconds = (safeTime % 60_000L) / 1_000L
    val millis = safeTime % 1_000L
    return "${hours.toString().padStart(2, '0')}:" +
        "${minutes.toString().padStart(2, '0')}:" +
        "${seconds.toString().padStart(2, '0')}," +
        millis.toString().padStart(3, '0')
}

internal fun learningSubtitleSrtFileName(title: String): String {
    val safeTitle = title
        .replace(Regex("""[\\/:*?"<>|]"""), "_")
        .trim()
        .take(100)
        .ifBlank { "subtitles" }
    return "$safeTitle.srt"
}
