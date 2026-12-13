package com.nuvio.app.features.player

import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.features.addons.httpRequestRaw
import kotlin.random.Random

/**
 * The user's personal subtitle relay: a tiny key-gated page (a Cloudflare
 * Worker + KV store) that holds subtitle files between the app and Muse.
 * The app uploads the current learning subtitle under a short code; Muse
 * picks it up by that code, translates it, and puts the result back under
 * the same code; the app then fetches it and imports it like a picked file.
 *
 * The relay address (the full bookmark URL, including its secret path key)
 * is entered by the user once and kept in [SubtitleRelayStore]; it is never
 * baked into the app, whose source is public.
 */
internal expect object SubtitleRelayStore {
    fun loadBaseUrl(): String?
    fun saveBaseUrl(url: String)
    fun loadLastCode(): String?
    fun saveLastCode(code: String)
}

private const val RelayCodeAlphabet = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"

internal fun generateRelayCode(): String =
    (1..6).map { RelayCodeAlphabet[Random.nextInt(RelayCodeAlphabet.length)] }
        .joinToString("")

internal fun normalizeRelayCode(raw: String): String =
    raw.trim().uppercase().filter { it.isLetterOrDigit() }

internal fun isValidRelayCode(code: String): Boolean =
    code.length in 4..8 && code.all { it in 'A'..'Z' || it in '0'..'9' }

private fun relayUrl(baseUrl: String, path: String): String =
    baseUrl.trim().trimEnd('/') + path

/** Percent-encodes a string as UTF-8 for use as a query parameter value. */
private fun percentEncodeUtf8(value: String): String {
    val hex = "0123456789ABCDEF"
    val out = StringBuilder()
    for (byte in value.encodeToByteArray()) {
        val b = byte.toInt() and 0xFF
        val ch = b.toChar()
        if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' ||
            ch == '-' || ch == '.' || ch == '_' || ch == '~'
        ) {
            out.append(ch)
        } else {
            out.append('%').append(hex[b shr 4]).append(hex[b and 0xF])
        }
    }
    return out.toString()
}

/** Decodes a percent-encoded UTF-8 string (the inverse of the above). */
private fun percentDecodeUtf8(value: String): String {
    val bytes = mutableListOf<Byte>()
    var i = 0
    while (i < value.length) {
        val ch = value[i]
        if (ch == '%' && i + 2 <= value.lastIndex) {
            val parsed = value.substring(i + 1, i + 3).toIntOrNull(16)
            if (parsed != null) {
                bytes.add(parsed.toByte())
                i += 3
                continue
            }
        }
        for (b in ch.toString().encodeToByteArray()) bytes.add(b)
        i++
    }
    return bytes.toByteArray().decodeToString()
}

internal suspend fun uploadSubtitleToRelay(
    baseUrl: String,
    code: String,
    fileName: String,
    srt: String,
): Boolean {
    val response = httpRequestRaw(
        method = "PUT",
        url = relayUrl(baseUrl, "/api/inbox/$code") + "?name=" + percentEncodeUtf8(fileName),
        headers = mapOf("Content-Type" to "text/plain; charset=utf-8"),
        body = srt,
    )
    return response.status in 200..299
}

internal sealed interface RelayFetchResult {
    data class Ready(val fileName: String, val bytes: ByteArray) : RelayFetchResult
    data object Pending : RelayFetchResult
    data class Failed(val status: Int) : RelayFetchResult
}

internal suspend fun fetchSubtitleFromRelay(
    baseUrl: String,
    code: String,
): RelayFetchResult {
    val response = httpRequestRaw(
        method = "GET",
        url = relayUrl(baseUrl, "/api/done/$code"),
        headers = emptyMap(),
        body = "",
    )
    return when (response.status) {
        200 -> RelayFetchResult.Ready(
            fileName = relayFileNameFromHeaders(response.headers) ?: "relay-$code.srt",
            bytes = response.bodyBytes,
        )
        404 -> RelayFetchResult.Pending
        else -> RelayFetchResult.Failed(response.status)
    }
}

private fun relayFileNameFromHeaders(headers: Map<String, String>): String? {
    val disposition = headers.entries
        .firstOrNull { it.key.equals("content-disposition", ignoreCase = true) }
        ?.value ?: return null
    val marker = "filename*=UTF-8''"
    val start = disposition.indexOf(marker, ignoreCase = true)
    if (start < 0) return null
    val encoded = disposition.substring(start + marker.length)
        .substringBefore(';')
        .trim()
        .trim('"')
    if (encoded.isBlank()) return null
    return runCatching { percentDecodeUtf8(encoded) }.getOrNull()
        ?.takeIf { it.isNotBlank() }
}


/** Default relay endpoint; auth is the Nuvio login token, no key to enter. */
internal const val DefaultRelayBaseUrl = "https://srt.nuvio.cc.cd"

internal fun relayAccessToken(): String? = AuthRepository.currentAccessToken()

internal data class RelayUploadResult(val status: Int, val reason: String? = null)

internal suspend fun uploadSubtitleToRelayWithToken(
    code: String,
    fileName: String,
    srt: String,
    episodeKey: String? = null,
): RelayUploadResult {
    val token = relayAccessToken() ?: return RelayUploadResult(401, "no_token_in_app")
    val response = httpRequestRaw(
        method = "PUT",
        url = DefaultRelayBaseUrl + "/api/inbox/${code}" +
            "?name=" + percentEncodeUtf8(fileName),
        headers = buildMap {
            put("Content-Type", "text/plain; charset=utf-8")
            put("Authorization", "Bearer ${token}")
            put("X-Supabase-Anon-Key", AuthRepository.supabasePublishableKey())
            // Lets the relay file the finished translation into the
            // account's long-term library under this episode.
            if (!episodeKey.isNullOrBlank()) {
                put("X-Episode-Key", percentEncodeUtf8(episodeKey))
            }
        },
        body = srt,
    )
    return RelayUploadResult(response.status, relayReasonFromBody(response.body))
}

/** Pulls the diagnostic "reason"/"detail" out of a Worker 401 JSON body. */
private fun relayReasonFromBody(body: String): String? {
    fun field(name: String): String? =
        Regex("\"" + name + "\"\\s*:\\s*\"([^\"]*)\"").find(body)?.groupValues?.get(1)
    val reason = field("reason") ?: return null
    val detail = field("detail")
    return if (detail.isNullOrBlank()) reason else "${reason}/${detail}"
}

internal suspend fun fetchSubtitleFromRelayWithToken(code: String): RelayFetchResult {
    val token = relayAccessToken() ?: return RelayFetchResult.Failed(401)
    val response = httpRequestRaw(
        method = "GET",
        url = DefaultRelayBaseUrl + "/api/done/${code}",
        headers = mapOf(
            "Authorization" to "Bearer ${token}",
            "X-Supabase-Anon-Key" to AuthRepository.supabasePublishableKey(),
        ),
        body = "",
    )
    return when (response.status) {
        200 -> RelayFetchResult.Ready(
            fileName = relayFileNameFromHeaders(response.headers) ?: "relay-${code}.srt",
            bytes = response.bodyBytes,
        )
        404 -> RelayFetchResult.Pending
        else -> RelayFetchResult.Failed(response.status)
    }
}

/**
 * Stable per-episode key for the cloud subtitle library: the series/movie
 * meta id plus season/episode, so the same episode hits the same entry no
 * matter which torrent or subtitle track was picked. Null when there is no
 * usable identity (nothing to file under).
 */
internal fun relayEpisodeKey(
    parentMetaId: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
    videoId: String?,
): String? {
    val base = parentMetaId.trim().ifBlank { videoId?.trim().orEmpty() }
    if (base.isBlank()) return null
    val raw = if (seasonNumber != null && episodeNumber != null) {
        "${base}:${seasonNumber}:${episodeNumber}"
    } else {
        base
    }
    return raw.replace(Regex("[^A-Za-z0-9._:\\-]"), "_").take(200)
}

private fun relayAuthHeaders(): Map<String, String>? {
    val token = relayAccessToken() ?: return null
    return mapOf(
        "Authorization" to "Bearer ${token}",
        "X-Supabase-Anon-Key" to AuthRepository.supabasePublishableKey(),
    )
}

/** Downloads this episode's saved translation from the cloud library. */
internal suspend fun fetchSubtitleFromRelayLibrary(episodeKey: String): RelayFetchResult {
    val headers = relayAuthHeaders() ?: return RelayFetchResult.Failed(401)
    val response = httpRequestRaw(
        method = "GET",
        url = DefaultRelayBaseUrl + "/api/library/" + percentEncodeUtf8(episodeKey),
        headers = headers,
        body = "",
    )
    return when (response.status) {
        200 -> RelayFetchResult.Ready(
            fileName = relayFileNameFromHeaders(response.headers) ?: "library.srt",
            bytes = response.bodyBytes,
        )
        404 -> RelayFetchResult.Pending
        else -> RelayFetchResult.Failed(response.status)
    }
}

/** Files a fetched translation into the cloud library under [episodeKey]. */
internal suspend fun saveSubtitleToRelayLibrary(
    episodeKey: String,
    fileName: String,
    bytes: ByteArray,
): Boolean {
    val headers = relayAuthHeaders() ?: return false
    val response = httpRequestRaw(
        method = "PUT",
        url = DefaultRelayBaseUrl + "/api/library/" + percentEncodeUtf8(episodeKey) +
            "?name=" + percentEncodeUtf8(fileName),
        headers = headers + ("Content-Type" to "application/octet-stream"),
        body = "",
        bodyBytes = bytes,
    )
    return response.status in 200..299
}
