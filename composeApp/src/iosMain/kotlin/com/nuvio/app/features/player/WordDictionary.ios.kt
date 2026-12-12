package com.nuvio.app.features.player

internal actual object WordDictionaryStorage {
    actual fun loadLines(): List<String> = emptyList()
}

internal actual object WordSpeaker {
    actual fun speak(word: String, british: Boolean) = Unit

    actual fun speakSegments(segments: List<String>, british: Boolean) = Unit
}

internal actual object AnkiWordSaver {
    actual suspend fun save(
        word: String,
        phonetic: String,
        translation: String,
        definition: String,
        sentenceEn: String,
        sentenceZh: String,
        source: String,
        british: Boolean,
    ): String = "此平台不支持保存到 Anki"
}
