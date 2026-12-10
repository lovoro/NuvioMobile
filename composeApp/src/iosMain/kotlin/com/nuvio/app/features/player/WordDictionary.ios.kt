package com.nuvio.app.features.player

internal actual object WordDictionaryStorage {
    actual fun loadLines(): List<String> = emptyList()
}

internal actual object WordSpeaker {
    actual fun speak(word: String) = Unit
}
