package com.nuvio.app.features.player

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.lang.ref.WeakReference
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Saves tapped words into AnkiDroid through its FlashCardsContract content
 * provider (the same calls the official AddContentApi library makes; the
 * library itself only ships via JitPack, so the provider is used directly).
 * Cards land in the "Nuvio 生词" deck under a dedicated note type whose
 * front shows the word, phonetic, audio and the English sentence, and
 * whose back shows the meaning, the Chinese sentence and the source.
 */
internal actual object AnkiWordSaver {
    private const val ANKI_PACKAGE = "com.ichi2.anki"
    private var authority: String = "com.ichi2.anki.flashcards"

    /** The provider authority is "<applicationId>.flashcards"; discover it
     *  from the installed package instead of assuming the release id. */
    private fun resolveAuthority(context: Context): String {
        val providers = runCatching {
            context.packageManager.queryContentProviders(ANKI_PACKAGE, 0, 0)
        }.getOrNull().orEmpty()
        val found = providers.firstOrNull { it.authority?.endsWith(".flashcards") == true }
            ?.authority
        if (found != null) authority = found
        return authority
    }
    private const val PERMISSION = "com.ichi2.anki.permission.READ_WRITE_DATABASE"
    private const val DECK_NAME = "Nuvio 生词"
    private const val MODEL_NAME = "Nuvio 生词"
    private const val FIELD_SEPARATOR = "\u001F"

    private var appContext: Context? = null
    private var activityRef: WeakReference<Activity>? = null

    fun initialize(activity: Activity) {
        appContext = activity.applicationContext
        activityRef = WeakReference(activity)
    }

    actual suspend fun save(
        word: String,
        phonetic: String,
        translation: String,
        definition: String,
        sentenceEn: String,
        sentenceZh: String,
        source: String,
        british: Boolean,
    ): String {
        val context = appContext ?: return "保存失败：应用未就绪"
        val installed = runCatching {
            context.packageManager.getPackageInfo(ANKI_PACKAGE, 0)
        }.isSuccess
        if (!installed) return "未安装 AnkiDroid，请先安装再保存"
        if (ContextCompat.checkSelfPermission(context, PERMISSION) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            val activity = activityRef?.get()
            if (activity != null) {
                ActivityCompat.requestPermissions(activity, arrayOf(PERMISSION), 4711)
                return "请先允许访问 AnkiDroid，允许后再点保存"
            }
            return "没有 AnkiDroid 访问权限，请在系统设置里允许"
        }
        return withContext(Dispatchers.IO) {
            runCatching {
                saveInternal(
                    context, word, phonetic, translation, definition,
                    sentenceEn, sentenceZh, source, british,
                )
            }.getOrElse { error ->
                when (error) {
                    is SecurityException -> "没有 AnkiDroid 访问权限，请允许后再试"
                    else -> {
                        val resolved = runCatching {
                            context.packageManager.resolveContentProvider(authority, 0)
                        }.getOrNull()
                        "保存失败：${error.message ?: error.javaClass.simpleName}" +
                            "（接口 $authority，系统解析：${resolved?.packageName ?: "找不到"}）"
                    }
                }
            }
        }
    }

    private suspend fun saveInternal(
        context: Context,
        word: String,
        phonetic: String,
        translation: String,
        definition: String,
        sentenceEn: String,
        sentenceZh: String,
        source: String,
        british: Boolean,
    ): String {
        val resolver = context.contentResolver
        // Probe: the decks endpoint throws Unknown URL on AnkiDroid 2.25.3
        // even though the provider resolves. Fall back to the default deck
        // (id 1) so saving still works; the result message says so.
        val deckId = runCatching { findOrCreateDeck(context) }.getOrNull()
        val effectiveDeckId = deckId ?: 1L
        val modelId = findOrCreateModel(context, effectiveDeckId)
            ?: return "保存失败：无法创建卡片模板"

        val wordAudio = synthesizeAndAddMedia(context, word, "nuvio_${word}", british)
        val sentenceAudio = sentenceEn.takeIf { it.isNotBlank() }?.let {
            synthesizeAndAddMedia(context, it, "nuvio_${word}_sentence", british)
        }

        val fields = arrayOf(
            word,
            phonetic,
            wordAudio.orEmpty(),
            sentenceEn,
            sentenceAudio.orEmpty(),
            translation,
            definition,
            sentenceZh,
            source,
        )
        val values = ContentValues().apply {
            put("mid", modelId)
            put("flds", fields.joinToString(FIELD_SEPARATOR))
            put("tags", "nuvio")
        }
        val noteUri = resolver.insert(
            Uri.parse("content://${resolveAuthority(context)}/notes"),
            values,
        ) ?: return "保存失败：AnkiDroid 未接受"
        // Move the generated card(s) into our deck.
        val cardsUri = Uri.withAppendedPath(noteUri, "cards")
        resolver.query(cardsUri, null, null, null, null)?.use { cursor ->
            val ordIndex = cursor.getColumnIndex("ord")
            while (cursor.moveToNext()) {
                val ord = cursor.getString(ordIndex)
                val cardUri = Uri.withAppendedPath(cardsUri, ord)
                resolver.update(
                    cardUri,
                    ContentValues().apply { put("deck_id", effectiveDeckId) },
                    null,
                    null,
                )
            }
        }
        val deckNote = if (deckId == null) "（牌组接口不通，存入默认牌组）" else "「$DECK_NAME」"
        return if (wordAudio == null) {
            "已保存到 Anki$deckNote（发音生成失败，卡片无音频）"
        } else {
            "已保存到 Anki$deckNote"
        }
    }

    private fun findOrCreateDeck(context: Context): Long? {
        // Query first: inserting an existing deck name throws
        // "Deck name already exists" on AnkiDroid 2.25.3, which used to
        // send every save after the first into the default deck.
        val decksUri = Uri.parse("content://${resolveAuthority(context)}/decks/")
        fun queryExisting(): Long? = runCatching {
            context.contentResolver.query(decksUri, arrayOf("_id", "name"), null, null, null)
                ?.use { cursor ->
                    while (cursor.moveToNext()) {
                        if (cursor.getString(1) == DECK_NAME) return@use cursor.getLong(0)
                    }
                    null
                }
        }.getOrNull()
        queryExisting()?.let { return it }
        val uri = runCatching {
            context.contentResolver.insert(
                decksUri,
                ContentValues().apply { put("deck_name", DECK_NAME) },
            )
        }.getOrNull() ?: return queryExisting()
        return uri.lastPathSegment?.toLongOrNull() ?: queryExisting()
    }

    private fun findOrCreateModel(context: Context, deckId: Long): Long? {
        val resolver = context.contentResolver
        val modelsUri = Uri.parse("content://${resolveAuthority(context)}/models")
        resolver.query(modelsUri, arrayOf("_id", "name"), null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                if (cursor.getString(1) == MODEL_NAME) return cursor.getLong(0)
            }
        }
        val fieldNames = arrayOf(
            "Word", "Phonetic", "Audio", "Sentence", "SentenceAudio",
            "Meaning", "Definition", "SentenceZh", "Source",
        )
        val values = ContentValues().apply {
            put("name", MODEL_NAME)
            put("field_names", fieldNames.joinToString(FIELD_SEPARATOR))
            put("num_cards", 1)
            put(
                "css",
                ".card{font-family:sans-serif;font-size:20px;text-align:center;color:#222}" +
                    ".word{font-size:34px;font-weight:bold}" +
                    ".phonetic{color:#666;font-size:18px}" +
                    ".sentence{margin-top:14px;font-size:19px;line-height:1.5}" +
                    ".meaning{font-size:24px;font-weight:bold}" +
                    ".zh{margin-top:10px;color:#444}" +
                    ".source{margin-top:16px;color:#888;font-size:15px}",
            )
            put("deck_id", deckId)
            put("sort_field_index", 0)
        }
        val modelUri = resolver.insert(modelsUri, values) ?: return null
        val templateUri = Uri.withAppendedPath(
            Uri.withAppendedPath(modelUri, "templates"),
            "0",
        )
        val templateValues = ContentValues().apply {
            put("card_template_name", "生词")
            put(
                "question_format",
                "<div class=\"word\">{{Word}}</div>" +
                    "{{#Phonetic}}<div class=\"phonetic\">/{{Phonetic}}/</div>{{/Phonetic}}" +
                    "<div>{{Audio}}</div>" +
                    "{{#Sentence}}<div class=\"sentence\">{{Sentence}}</div>{{/Sentence}}" +
                    "<div>{{SentenceAudio}}</div>",
            )
            put(
                "answer_format",
                "{{FrontSide}}<hr id=\"answer\">" +
                    "<div class=\"meaning\">{{Meaning}}</div>" +
                    "{{#Definition}}<div class=\"zh\">{{Definition}}</div>{{/Definition}}" +
                    "{{#SentenceZh}}<div class=\"zh\">{{SentenceZh}}</div>{{/SentenceZh}}" +
                    "{{#Source}}<div class=\"source\">{{Source}}</div>{{/Source}}",
            )
        }
        resolver.update(templateUri, templateValues, null, null)
        return modelUri.lastPathSegment?.toLongOrNull()
    }

    /** Renders [text] to a wav via TTS and adds it to Anki's media; returns [sound:...]. */
    private suspend fun synthesizeAndAddMedia(
        context: Context,
        text: String,
        preferredName: String,
        british: Boolean,
    ): String? {
        val dir = File(context.cacheDir, "anki").apply { mkdirs() }
        val file = File(dir, "${preferredName.replace(Regex("[^A-Za-z0-9_-]"), "_")}.wav")
        if (!synthesizeToFile(context, text, file, british)) return null
        val uri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull() ?: return null
        context.grantUriPermission(ANKI_PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return try {
            val values = ContentValues().apply {
                put("file_uri", uri.toString())
                put("preferred_name", preferredName.replace(" ", "_") + ".wav")
            }
            val returnUri = context.contentResolver.insert(
                Uri.parse("content://${resolveAuthority(context)}/media"),
                values,
            ) ?: return null
            val name = File(returnUri.path ?: return null).name
            "[sound:$name]"
        } catch (e: Exception) {
            null
        } finally {
            runCatching {
                context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    private suspend fun synthesizeToFile(
        context: Context,
        text: String,
        file: File,
        british: Boolean,
    ): Boolean {
        val engine = withTimeoutOrNull(8_000) {
            suspendCancellableCoroutine<TextToSpeech?> { continuation ->
                var tts: TextToSpeech? = null
                tts = TextToSpeech(context) { status ->
                    if (continuation.isActive) {
                        continuation.resume(if (status == TextToSpeech.SUCCESS) tts else null)
                    }
                }
                continuation.invokeOnCancellation { tts?.shutdown() }
            }
        } ?: return false
        return try {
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
                    val result = engine.synthesizeToFile(
                        text,
                        Bundle(),
                        file,
                        "nuvio-anki",
                    )
                    if (result != TextToSpeech.SUCCESS && continuation.isActive) {
                        continuation.resume(false)
                    }
                }
            } ?: false
            done && file.exists() && file.length() > 0
        } finally {
            engine.shutdown()
        }
    }
}

