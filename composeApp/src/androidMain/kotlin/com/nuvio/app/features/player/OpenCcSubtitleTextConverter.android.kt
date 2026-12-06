package com.nuvio.app.features.player

import android.content.Context
import com.github.houbb.opencc4j.util.ZhConverterUtil

/**
 * Simplified-Chinese normalization for learning subtitles: every Chinese
 * subtitle text is converted without judging per track whether it is
 * Traditional (subject to the user-level script gate below). Simplified
 * text passes through unchanged (its
 * characters are not conversion keys), so converting everything removes
 * the whole-track decision entirely — and with it the cases where two
 * pipelines decided differently and the displayed script flipped between
 * Simplified and Traditional mid-episode.
 *
 * Conversion is content-guarded: text without Han characters is returned
 * untouched, and text containing Japanese kana is left alone so a
 * Japanese track that also uses kanji is never rewritten.
 */
internal object OpenCcSubtitleTextConverter {

    /**
     * The script gate: conversion to Simplified only happens while the
     * user's own target is Simplified. A user whose configured target (or
     * device language) is Traditional — Taiwan/Hong Kong users learning
     * with Traditional subtitles — keeps every subtitle exactly as
     * authored. Refreshed at every learning selection via
     * [updateSimplifiedConversionEnabled]; defaults to on.
     */
    @Volatile
    var simplifiedConversionEnabled: Boolean = true
        private set

    /**
     * Applies the script gate from the configured target language (the
     * translation addon's, when available), falling back to the device
     * language preferences. The first Chinese language in that chain
     * decides: Traditional disables conversion, anything else enables it.
     */
    fun updateSimplifiedConversionEnabled(configuredTargetLanguage: String?) {
        val candidates = listOfNotNull(configuredTargetLanguage) +
            DeviceLanguagePreferences.preferredLanguageCodes()
        val chinese = candidates.firstOrNull(::isChineseLanguageCode)
        simplifiedConversionEnabled = chinese == null || !isTraditionalChineseCode(chinese)
    }

    /** Resolves the addon's configured target language, then applies the script gate. */
    suspend fun refreshSimplifiedConversionEnabled(context: Context) {
        updateSimplifiedConversionEnabled(
            DoubleSubtitlesLocalTranslator.configuredTargetLanguage(context),
        )
    }

    private fun isChineseLanguageCode(code: String): Boolean {
        val base = code.trim().lowercase().replace('_', '-').substringBefore('-')
        return base in setOf("zh", "zho", "chi", "zht", "zhs", "zhe", "cmn", "yue")
    }

    private fun isTraditionalChineseCode(code: String): Boolean {
        val normalized = code.trim().lowercase().replace('_', '-')
        return normalized == "zht" || normalized.contains("hant") ||
            normalized.endsWith("-tw") || normalized.endsWith("-hk") || normalized.endsWith("-mo")
    }

    /** Unconditional Traditional -> Simplified conversion; safe on already-Simplified text. */
    fun toSimplified(text: String): String {
        if (text.isBlank()) return text
        return runCatching { ZhConverterUtil.toSimple(text) }.getOrElse { text }
    }

    /**
     * Converts the Chinese in [text] to Simplified, leaving other scripts
     * (English, Arabic, ...) and Japanese kana text untouched.
     */
    fun convertChineseText(text: String): String {
        if (!simplifiedConversionEnabled) return text
        if (text.isBlank() || !containsHan(text) || containsKana(text)) return text
        return toSimplified(text)
    }

    /**
     * Normalizes a source subtitle cue for the learning panel: Chinese is
     * converted to Simplified, and a bilingual cue that puts a Chinese
     * line above the English line is reordered so the English (source)
     * line comes first and the Chinese line below it — the layout the
     * panel uses everywhere else (source line on top, translation below).
     */
    fun normalizeSourceCueText(text: String): String =
        reorderBilingualCueLines(convertChineseText(text))

    private fun reorderBilingualCueLines(text: String): String {
        if (!text.contains('\n')) return text
        val latinLines = mutableListOf<String>()
        val hanLines = mutableListOf<String>()
        val otherLines = mutableListOf<String>()
        var firstHanIndex = -1
        var firstLatinIndex = -1
        text.split('\n').forEachIndexed { index, line ->
            when {
                containsHan(line) -> {
                    hanLines += line
                    if (firstHanIndex < 0) firstHanIndex = index
                }
                line.any { it in 'A'..'Z' || it in 'a'..'z' } -> {
                    latinLines += line
                    if (firstLatinIndex < 0) firstLatinIndex = index
                }
                else -> otherLines += line
            }
        }
        // Only a genuinely bilingual cue with Chinese above English moves.
        if (hanLines.isEmpty() || latinLines.isEmpty()) return text
        if (firstLatinIndex in 0 until firstHanIndex) return text
        return (latinLines + hanLines + otherLines).joinToString("\n")
    }

    private fun containsHan(text: String): Boolean =
        text.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }

    private fun containsKana(text: String): Boolean =
        text.any { it.code in 0x3040..0x30FF || it.code in 0x31F0..0x31FF }
}
