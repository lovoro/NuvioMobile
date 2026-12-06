package com.nuvio.app.features.player

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

private const val MaxImportedSubtitleBytes = 10 * 1024 * 1024

private fun importedVideoDir(context: Context, videoKey: String): File =
    File(context.filesDir, "imported_subtitles").resolve(sha256Hex(videoKey))

private fun sha256Hex(value: String): String = sha256Hex(value.toByteArray(Charsets.UTF_8))

private fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }

private fun readIndex(dir: File): JSONArray {
    val indexFile = dir.resolve("index.json")
    if (!indexFile.isFile) return JSONArray()
    return runCatching { JSONArray(indexFile.readText(Charsets.UTF_8)) }
        .getOrDefault(JSONArray())
}

private fun writeIndex(dir: File, index: JSONArray) {
    dir.mkdirs()
    val temporary = dir.resolve("index.json.tmp")
    temporary.writeText(index.toString(), Charsets.UTF_8)
    check(temporary.renameTo(dir.resolve("index.json")))
}

internal actual suspend fun storeImportedSubtitleBytes(
    videoKey: String,
    fileName: String,
    bytes: ByteArray,
): ImportedSubtitleRecord {
    require(videoKey.isNotBlank()) { "Missing video key" }
    require(bytes.size <= MaxImportedSubtitleBytes) { "Subtitle file is too large" }
    val context = requireNotNull(PlayerSettingsStorage.applicationContext()) {
        "No application context for subtitle import"
    }
    return withContext(Dispatchers.IO) {
        storeImportedSubtitle(context, videoKey, fileName, bytes)
    }
}

internal actual suspend fun loadImportedSubtitleRecords(
    videoKey: String,
): List<ImportedSubtitleRecord> {
    if (videoKey.isBlank()) return emptyList()
    val context = PlayerSettingsStorage.applicationContext() ?: return emptyList()
    return withContext(Dispatchers.IO) {
        try {
            val dir = importedVideoDir(context, videoKey)
            val index = readIndex(dir)
            buildList {
                for (i in 0 until index.length()) {
                    val entry = index.optJSONObject(i) ?: continue
                    val storedName = entry.optString("storedName")
                    val file = dir.resolve(storedName)
                    if (storedName.isBlank() || !file.isFile) continue
                    add(
                        ImportedSubtitleRecord(
                            id = entry.optString("id"),
                            fileName = entry.optString("fileName"),
                            language = entry.optString("language").ifBlank { "en" },
                            url = file.toURI().toString(),
                        ),
                    )
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            emptyList()
        }
    }
}

@Composable
internal actual fun rememberImportedSubtitlePickerLauncher(
    onResult: (Result<ImportedSubtitleRecord>) -> Unit,
): (String) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestResult = rememberUpdatedState(onResult)
    val pendingVideoKey = remember { mutableStateOf("") }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        importSubtitleFile(context, pendingVideoKey.value, uri)
                    }
                }
                latestResult.value(result)
            }
        }
    }
    return remember {
        { videoKey: String ->
            pendingVideoKey.value = videoKey
            launcher.launch(arrayOf("*/*"))
        }
    }
}

private fun importSubtitleFile(
    context: Context,
    videoKey: String,
    uri: Uri,
): ImportedSubtitleRecord {
    require(videoKey.isNotBlank()) { "Missing video key" }
    val resolver = context.contentResolver
    val fileName = resolver.query(
        uri,
        arrayOf(OpenableColumns.DISPLAY_NAME),
        null,
        null,
        null,
    )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        ?.takeIf { it.isNotBlank() }
        ?: "subtitle.srt"
    val bytes = requireNotNull(resolver.openInputStream(uri)).use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(output.size() + count <= MaxImportedSubtitleBytes) {
                "Subtitle file is too large"
            }
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    }
    return storeImportedSubtitle(context, videoKey, fileName, bytes)
}

private fun storeImportedSubtitle(
    context: Context,
    videoKey: String,
    fileName: String,
    bytes: ByteArray,
): ImportedSubtitleRecord {
    val text = decodeSubtitleBytes(bytes)
    require(looksLikeSubtitle(text)) { "Selected file is not a subtitle" }

    val id = sha256Hex(bytes).take(16)
    val extension = fileName.substringAfterLast('.', "")
        .lowercase()
        .takeIf { it in setOf("srt", "vtt", "ass", "ssa", "sub", "txt") }
        ?: "srt"
    val storedName = "$id.$extension"
    val dir = importedVideoDir(context, videoKey)
    dir.mkdirs()
    val storedFile = dir.resolve(storedName)
    if (!storedFile.isFile) storedFile.writeBytes(bytes)

    val record = ImportedSubtitleRecord(
        id = id,
        fileName = fileName,
        language = detectImportedSubtitleLanguage(fileName, text),
        url = storedFile.toURI().toString(),
    )
    val index = readIndex(dir)
    val alreadyIndexed = (0 until index.length()).any { i ->
        index.optJSONObject(i)?.optString("id") == id
    }
    if (!alreadyIndexed) {
        index.put(
            JSONObject()
                .put("id", record.id)
                .put("fileName", record.fileName)
                .put("language", record.language)
                .put("storedName", storedName),
        )
        writeIndex(dir, index)
    }
    return record
}

private fun looksLikeSubtitle(text: String): Boolean {
    val head = text.take(200_000)
    return head.contains("-->") ||
        head.contains("[Events]") ||
        head.startsWith("WEBVTT") ||
        head.contains("Dialogue:")
}

private fun detectImportedSubtitleLanguage(fileName: String, text: String): String {
    val name = fileName.lowercase()
    val parts = name.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet()
    fun has(vararg tokens: String): Boolean = tokens.any { it in parts }
    return when {
        name.contains("zh-tw") || name.contains("zh-hk") || has("zht", "cht") -> "zh-TW"
        name.contains("zh-cn") || has("zhs", "chs") -> "zh"
        has("zh", "chi", "zho", "cn", "chinese") || fileName.contains("中文") ||
            fileName.contains("繁") || fileName.contains("简") -> "zh"
        has("en", "eng", "english") -> "en"
        has("ja", "jpn", "japanese") -> "ja"
        has("ko", "kor", "korean") -> "ko"
        has("es", "spa", "spanish") -> "es"
        has("pt", "por", "portuguese") -> "pt"
        has("fr", "fra", "french") -> "fr"
        has("de", "ger", "deu", "german") -> "de"
        has("ru", "rus", "russian") -> "ru"
        else -> {
            val sample = text.take(4_000)
            when {
                sample.any { it in '\u3040'..'\u30FF' } -> "ja"
                sample.any { it in '\u4E00'..'\u9FFF' } -> "zh"
                sample.any { it in '\uAC00'..'\uD7A3' } -> "ko"
                sample.any { it in '\u0400'..'\u04FF' } -> "ru"
                sample.any { it in '\u0600'..'\u06FF' } -> "ar"
                sample.any { it in '\u0590'..'\u05FF' } -> "he"
                else -> "en"
            }
        }
    }
}

/**
 * Decodes subtitle bytes tolerating the encodings subtitle files actually
 * ship in: UTF-16 with a BOM, UTF-8, and GBK for legacy Chinese files.
 */
internal fun decodeSubtitleBytes(bytes: ByteArray): String {
    if (bytes.size >= 2) {
        val bom0 = bytes[0].toInt() and 0xFF
        val bom1 = bytes[1].toInt() and 0xFF
        if (bom0 == 0xFF && bom1 == 0xFE || bom0 == 0xFE && bom1 == 0xFF) {
            return String(bytes, Charsets.UTF_16).trimStart('\uFEFF')
        }
    }
    val utf8 = runCatching {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    }.getOrNull()
    if (utf8 != null) return utf8.trimStart('\uFEFF')
    return runCatching { String(bytes, java.nio.charset.Charset.forName("GBK")) }
        .getOrDefault(String(bytes, Charsets.UTF_8))
        .trimStart('\uFEFF')
}

/** Reads a local subtitle (file://, content://, or a bare path) as text. */
internal fun readLocalSubtitleText(url: String): String {
    val context = requireNotNull(PlayerSettingsStorage.applicationContext()) {
        "No application context for local subtitle read"
    }
    val scheme = url.substringBefore(':', missingDelimiterValue = "").lowercase()
    val bytes = when {
        scheme == "content" ->
            requireNotNull(
                context.contentResolver.openInputStream(Uri.parse(url)),
            ) { "Cannot open $url" }.use { it.readBytes() }
        scheme == "file" -> {
            // File.toURI() produces "file:/path" (single slash), so match on
            // the scheme rather than a "file://" prefix.
            val file = runCatching { File(URI(url)) }
                .getOrElse {
                    File(url.removePrefix("file://").removePrefix("file:"))
                }
            file.readBytes()
        }
        url.startsWith("/") -> File(url).readBytes()
        else -> error("Unsupported local subtitle URL: $url")
    }
    require(bytes.size <= MaxImportedSubtitleBytes) { "Subtitle file is too large" }
    return decodeSubtitleBytes(bytes)
}
