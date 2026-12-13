package com.nuvio.app.features.player

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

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
            if (speakQueued(engine, segments, british)) return
            // Engine died silently (e.g. after another TTS client shut
            // down): drop it and rebuild below instead of staying mute.
            runCatching { engine.shutdown() }
            tts = null
            ready = false
        }
        pendingSegments = segments to british
        if (tts == null) {
            tts = TextToSpeech(context) { status ->
                ready = status == TextToSpeech.SUCCESS
                if (ready) {
                    pendingSegments?.let { (pending, pendingBritish) ->
                        tts?.let { speakQueued(it, pending, pendingBritish) }
                    }
                    pendingSegments = null
                } else {
                    // Allow the next tap to retry with a fresh engine.
                    tts = null
                }
            }
        }
    }

    /** Renders [text] to [file] on the shared engine (Anki audio). */
    suspend fun synthesizeToFile(text: String, file: File, british: Boolean): Boolean {
        val context = appContext ?: return false
        val engine = withTimeoutOrNull(8_000) {
            suspendCancellableCoroutine<TextToSpeech?> { continuation ->
                val existing = tts
                if (existing != null && ready) {
                    continuation.resume(existing)
                } else {
                    var created: TextToSpeech? = null
                    created = TextToSpeech(context) { status ->
                        if (status == TextToSpeech.SUCCESS) {
                            tts = created
                            ready = true
                            if (continuation.isActive) continuation.resume(created)
                        } else if (continuation.isActive) {
                            continuation.resume(null)
                        }
                    }
                }
            }
        } ?: return false
        engine.language = if (british) Locale.UK else Locale.US
        val done = withTimeoutOrNull(15_000) {
            suspendCancellableCoroutine<Boolean> { continuation ->
                engine.setOnUtteranceProgressListener(
                    object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) = Unit
                        override fun onDone(utteranceId: String?) {
                            if (continuation.isActive) continuation.resume(true)
                        }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            if (continuation.isActive) continuation.resume(false)
                        }
                        override fun onError(utteranceId: String?, errorCode: Int) {
                            if (continuation.isActive) continuation.resume(false)
                        }
                    },
                )
                val result = engine.synthesizeToFile(text, Bundle(), file, "nuvio-anki")
                if (result != TextToSpeech.SUCCESS && continuation.isActive) {
                    continuation.resume(false)
                }
            }
        } ?: false
        return done && file.exists() && file.length() > 0
    }

    private fun speakQueued(
        engine: TextToSpeech,
        segments: List<String>,
        british: Boolean,
    ): Boolean {
        // Accent follows the card's UK/US toggle; engines without a UK
        // voice fall back to their default.
        engine.language = if (british) Locale.UK else Locale.US
        var queued = true
        segments.forEachIndexed { index, segment ->
            val result = engine.speak(
                segment,
                if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD,
                null,
                "word-$index",
            )
            if (result != TextToSpeech.SUCCESS) queued = false
            if (index < segments.lastIndex) {
                engine.playSilentUtterance(180L, TextToSpeech.QUEUE_ADD, "pause-$index")
            }
        }
        return queued
    }
}

