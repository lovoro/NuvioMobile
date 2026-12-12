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
    private var pendingSegments: Pair<List<String>, Boolean>? = null

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    actual fun speak(word: String, british: Boolean) {
        speakSegments(listOf(word), british)
    }

    actual fun speakSegments(segments: List<String>, british: Boolean) {
        val context = appContext ?: return
        val engine = tts
        if (engine != null && ready) {
            speakQueued(engine, segments, british)
            return
        }
        pendingSegments = segments to british
        if (engine == null) {
            tts = TextToSpeech(context) { status ->
                ready = status == TextToSpeech.SUCCESS
                if (ready) {
                    pendingSegments?.let { (pending, pendingBritish) ->
                        tts?.let { speakQueued(it, pending, pendingBritish) }
                    }
                    pendingSegments = null
                }
            }
        }
    }

    private fun speakQueued(
        engine: TextToSpeech,
        segments: List<String>,
        british: Boolean,
    ) {
        // Accent follows the card's UK/US toggle; engines without a UK
        // voice fall back to their default.
        engine.language = if (british) Locale.UK else Locale.US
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
