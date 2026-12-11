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

internal expect object WordSpeaker {
    fun speak(word: String)
}

internal data class WordDictionaryEntry(
    val word: String,
    val phonetic: String,
    val translation: String,
    val definition: String,
    val syllableSplit: String,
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
