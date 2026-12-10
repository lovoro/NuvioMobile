package com.nuvio.app.features.player

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

internal actual object WordDictionaryStorage {
    private var appContext: Context? = null

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    actual fun loadLines(): List<String> {
        val context = appContext ?: return emptyList()
        val lines = mutableListOf<String>()
        for (part in 0..3) {
            runCatching {
                context.assets.open("word_dictionary_$part.tsv").bufferedReader().useLines { sequence ->
                    lines.addAll(sequence)
                }
            }
        }
        return lines
    }
}

internal actual object WordSpeaker {
    private var appContext: Context? = null
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pendingWord: String? = null

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    actual fun speak(word: String) {
        val context = appContext ?: return
        val engine = tts
        if (engine != null && ready) {
            engine.speak(word, TextToSpeech.QUEUE_FLUSH, null, "word")
            return
        }
        pendingWord = word
        if (engine == null) {
            tts = TextToSpeech(context) { status ->
                ready = status == TextToSpeech.SUCCESS
                if (ready) {
                    tts?.language = Locale.US
                    pendingWord?.let { pending ->
                        tts?.speak(pending, TextToSpeech.QUEUE_FLUSH, null, "word")
                    }
                    pendingWord = null
                }
            }
        }
    }
}
