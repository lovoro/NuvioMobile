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

internal fun learningSubtitleSrtFileName(
    title: String,
    seasonNumber: Int? = null,
    episodeNumber: Int? = null,
    language: String? = null,
): String {
    val safeTitle = title
        .replace(Regex("""[\\/:*?"<>|]"""), "_")
        .trim()
        .take(100)
        .ifBlank { "subtitles" }
    // Series exports carry their season/episode ("Bluey S1-E3.srt") so
    // episodes of the same show do not overwrite each other; movies keep
    // the plain title.
    val episodeSuffix = if (seasonNumber != null && episodeNumber != null) {
        " S$seasonNumber-E$episodeNumber"
    } else {
        ""
    }
    return "$safeTitle$episodeSuffix${learningSubtitleLanguageSuffix(language)}.srt"
}

/**
 * The exported file is named after the source subtitle's language
 * ("-EN", "-CN", …) so exports of the same episode in different
 * languages do not overwrite each other. Chinese uses CN by convention
 * for these file names; every other language uses its uppercased
 * two-letter code. An unknown language adds no suffix.
 */
internal fun learningSubtitleLanguageSuffix(language: String?): String {
    val key = subtitleLanguageKey(language)
    if (key == SubtitleUnknownLanguageKey) return ""
    val code = when (key) {
        "zh" -> "CN"
        else -> key.substringBefore('-').uppercase()
    }
    return if (code.isBlank()) "" else "-$code"
}
