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
    private var pendingSegments: List<String>? = null

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    actual fun speak(word: String) {
        speakSegments(listOf(word))
    }

    actual fun speakSegments(segments: List<String>) {
        val context = appContext ?: return
        val engine = tts
        if (engine != null && ready) {
            speakQueued(engine, segments)
            return
        }
        pendingSegments = segments
        if (engine == null) {
            tts = TextToSpeech(context) { status ->
                ready = status == TextToSpeech.SUCCESS
                if (ready) {
                    tts?.language = Locale.US
                    pendingSegments?.let { pending ->
                        tts?.let { speakQueued(it, pending) }
                    }
                    pendingSegments = null
                }
            }
        }
    }

    private fun speakQueued(engine: TextToSpeech, segments: List<String>) {
        segments.forEachIndexed { index, segment ->
            engine.speak(
                segment,
                if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD,
                null,
                "word-$index",
            )
            if (index < segments.lastIndex) {
                engine.playSilentUtterance(180L, TextToSpeech.QUEUE_ADD, "pause-$index")
            }
        }
    }
}
