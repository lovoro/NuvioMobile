package com.nuvio.app.features.player

/**
 * Offline word dictionary for tap-a-word lookup in the learning panel.
 *
 * Data is bundled with the app (no network, no AI): ECDICT (MIT) provides
 * phonetic, Chinese and English definitions for the 60k most frequent words;
 * the public-domain Moby Hyphenator list provides syllable splits. The data
 * ships as four TSV asset parts because of file-size limits in the tooling
 * used to commit it. Newer words missing from the 2002 Moby list fall back
 * to lemma lookup and, for the split display, to the plain word.
 */
internal expect object WordDictionaryStorage {
    fun loadLines(): List<String>
}

/**
 * Anki save entry is currently disabled (2026-12-14): saving a word only
 * goes to the built-in wordbook. The AnkiWordSaver implementation is kept;
 * flip this to true to restore the Anki copy and its status message.
 */
internal const val ANKI_SAVE_ENABLED = false

/**
 * Saves a tapped word into AnkiDroid (deck "Nuvio 生词") with the whole
 * sentence, its translation, the source title/episode and TTS audio.
 * Returns a user-facing result message.
 */
internal expect object AnkiWordSaver {
    suspend fun save(
        word: String,
        phonetic: String,
        translation: String,
        definition: String,
        sentenceEn: String,
        sentenceZh: String,
        source: String,
        british: Boolean,
    ): String
}

internal expect object WordSpeaker {
    fun speak(word: String, british: Boolean = false)

    /** Speaks each syllable fragment in sequence (segmented playback). */
    fun speakSegments(segments: List<String>, british: Boolean = false)
}

/**
 * One syllable of a dictionary word. [stress] codes follow the CMU
 * Pronouncing Dictionary merged into the data at build time:
 * 1 = primary stress, 2 = secondary stress, 0 = reduced (schwa) weak,
 * 3 = unstressed with a full vowel.
 */
/**
 * Converts a syllable's IPA into a respelling the system TTS pronounces
 * correctly. Raw letter fragments ("ri") are not words, so the TTS guesses
 * and often lands on a wrong sound; respellings from the IPA ("rih") are
 * read as intended.
 */
internal fun respellIpaForTts(ipa: String): String {
    val replacements = listOf(
        "tʃ" to "ch",
        "dʒ" to "j",
        "aɪ" to "ai",
        "aʊ" to "ow",
        "ɔɪ" to "oy",
        "eɪ" to "ay",
        "oʊ" to "oh",
        "ɪr" to "eer",
        "ɛr" to "air",
        "ɑr" to "ar",
        "ɔr" to "or",
        "ʊr" to "oor",
        "ɜr" to "er",
        "ʃ" to "sh",
        "ʒ" to "zh",
        "ŋ" to "ng",
        "θ" to "th",
        "ð" to "th",
        "ɪ" to "ih",
        "ɛ" to "eh",
        "æ" to "a",
        "ɑ" to "ah",
        "ɔ" to "aw",
        "ʊ" to "oo",
        "ə" to "uh",
        "ɐ" to "uh",
        "ʌ" to "uh",
        "ɜ" to "er",
        "ɝ" to "er",
        "ɚ" to "er",
        "i" to "ee",
        "e" to "eh",
        "o" to "oh",
        "a" to "ah",
        "u" to "oo",
        "j" to "y",
        "ɹ" to "r",
        "ɾ" to "t",
        "ː" to "",
        "ˈ" to "",
        "ˌ" to "",
        "ʔ" to "",
    )
    // Single left-to-right pass with longest match first: sequential
    // replace() calls would re-process their own output ("ih" -> "eeh").
    val out = StringBuilder()
    var index = 0
    while (index < ipa.length) {
        val match = replacements.firstOrNull { (from, _) ->
            ipa.startsWith(from, index)
        }
        if (match != null) {
            out.append(match.second)
            index += match.first.length
        } else {
            val ch = ipa[index]
            if (ch.isLetter()) out.append(ch)
            index += 1
        }
    }
    return out.toString().ifBlank { ipa }
}

internal data class WordSyllable(
    val text: String,
    val ipa: String,
    val stress: Int,
)

internal data class WordDictionaryEntry(
    val word: String,
    val phonetic: String,
    val translation: String,
    val definition: String,
    val syllableSplit: String,
    val syllables: List<WordSyllable> = emptyList(),
    /** British IPA from ipa-dict (MIT); empty when the word is not covered. */
    val ukPhonetic: String = "",
)

internal object WordDictionary {
    private var entries: Map<String, WordDictionaryEntry>? = null
    private var lemmaForms: Map<String, String> = emptyMap()

    private fun ensureLoaded() {
        if (entries != null) return
        val loaded = HashMap<String, WordDictionaryEntry>()
        val lemmas = HashMap<String, String>()
        runCatching {
            WordDictionaryStorage.loadLines().forEach { line ->
                val parts = line.split('\t')
                if (parts.size < 6) return@forEach
                val word = parts[0]
                loaded[word] = WordDictionaryEntry(
                    word = word,
                    phonetic = parts[1],
                    translation = parts[2].replace("\\n", "\n"),
                    definition = parts[3].replace("\\n", "\n"),
                    syllableSplit = parts[5],
                    syllables = parseSyllables(parts[5], parts.getOrNull(6).orEmpty()),
                    ukPhonetic = parts.getOrNull(7).orEmpty(),
                )
                // ECDICT exchange field: p:past/d:done/i:ing/3:third/s:plural/
                // r:comparative/t:superlative forms point back to this lemma.
                parts[4].split('/').forEach { form ->
                    val separator = form.indexOf(':')
                    if (separator > 0) {
                        val kind = form.substring(0, separator)
                        val value = form.substring(separator + 1).lowercase()
                        if (kind in setOf("p", "d", "i", "3", "s", "r", "t") && value.isNotEmpty()) {
                            if (value !in lemmas) lemmas[value] = word
                        }
                    }
                }
            }
        }
        entries = loaded
        lemmaForms = lemmas
    }

    /**
     * Combines the Moby orthographic split ("pe·des·tri·an") with the
     * per-syllable IPA/stress column ("pə,0|des,1|tri,3|ən,0") merged from
     * the CMU Pronouncing Dictionary. Empty when either side is missing or
     * the syllable counts disagree.
     */
    private fun parseSyllables(split: String, ipaColumn: String): List<WordSyllable> {
        if (split.isBlank() || ipaColumn.isBlank()) return emptyList()
        val texts = split.split('·')
        val infos = ipaColumn.split('|')
        if (texts.size != infos.size || texts.size < 2) return emptyList()
        return texts.zip(infos).map { (text, info) ->
            val separator = info.lastIndexOf(',')
            if (separator <= 0) return emptyList()
            WordSyllable(
                text = text,
                ipa = info.substring(0, separator),
                stress = info.substring(separator + 1).toIntOrNull() ?: return emptyList(),
            )
        }
    }

    /** Normalizes a tapped subtitle token into a dictionary headword candidate. */
    fun normalizeToken(token: String): String =
        token.trim()
            .trim { !it.isLetter() && it != '\'' && it != '-' }
            .trim('-')
            .lowercase()
            .removeSuffix("'s")
            .removeSuffix("’s")
            .trim('\'')

    fun lookup(token: String): WordDictionaryEntry? {
        ensureLoaded()
        val map = entries ?: return null
        val word = normalizeToken(token)
        if (word.isEmpty()) return null
        map[word]?.let { return it }
        lemmaForms[word]?.let { lemma -> map[lemma]?.let { return it } }
        // Suffix fallbacks for forms the exchange field does not cover.
        val candidates = buildList {
            if (word.endsWith("ies") && word.length > 3) add(word.dropLast(3) + "y")
            if (word.endsWith("ing") && word.length > 4) {
                add(word.dropLast(3))
                add(word.dropLast(3) + "e")
            }
            if (word.endsWith("ed") && word.length > 3) {
                add(word.dropLast(2))
                add(word.dropLast(1))
            }
            if (word.endsWith("es") && word.length > 3) add(word.dropLast(2))
            if (word.endsWith("s") && word.length > 2) add(word.dropLast(1))
            if (word.endsWith("ly") && word.length > 3) add(word.dropLast(2))
        }
        for (candidate in candidates) {
            map[candidate]?.let { return it }
            lemmaForms[candidate]?.let { lemma -> map[lemma]?.let { return it } }
        }
        return null
    }
}
