package com.nuvio.app.features.player

import android.content.Context
import android.util.Log
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.addonTransportBaseUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.Locale
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Sends selected embedded subtitle batches through the installed Double Subtitles addon. */
internal object DoubleSubtitlesLocalTranslator {
    private const val TAG = "NuvioDoubleSubs"
    private const val ADDON_ID = "community.doublesubtitles"
    // Keep client batches aligned with the addon's Google batch envelope.
    private const val MAX_BATCH_CUES = 128
    private const val MAX_BATCH_CHARS = 5_000
    private const val MAX_CONCURRENT_BATCHES = 3
    private const val MAX_RATE_LIMIT_RETRIES = 5
    private val TRANSIENT_RETRY_DELAYS_MS = longArrayOf(1_000L, 3_000L, 7_000L)
    private const val PRIORITY_CUE_COUNT = 50
    private const val PRIORITY_CUES_BEFORE = 10
    private const val PRIORITY_CUES_AFTER = 40
    private const val CACHE_DIRECTORY = "embedded_learning_subtitles"
    // How long the merge/translation paths wait for addon manifests to settle
    // before concluding the addon is unavailable. A blocked host blackholes
    // connections (60s per attempt x 3 retries), so an unbounded wait would
    // stall the bilingual merge for ~3 minutes after entering an episode;
    // 15s is plenty for a reachable manifest (a few KB) while keeping the
    // device-language fallback prompt. A later selection re-reads the pair
    // once the manifest has loaded.
    private const val ADDON_STATE_WAIT_TIMEOUT_MS = 15_000L
    private const val MAX_MEMORY_CACHE_TRACKS = 6
    private val memoryCache = object : java.util.LinkedHashMap<String, Map<String, CachedSubtitle>>(8, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, Map<String, CachedSubtitle>>?,
        ): Boolean = size > MAX_MEMORY_CACHE_TRACKS
    }
    // Timing-fallback text index per cache bucket, keyed like memoryCache and
    // validated by bucket instance identity (writeCache replaces the bucket
    // instance, which naturally invalidates the memoised index). Restore is
    // offered every publish batch during playback; rebuilding the index per
    // call would burn CPU on a throttled lock-screen SoC for a few new cues.
    private val fallbackIndexCache =
        mutableMapOf<String, Pair<Map<String, CachedSubtitle>, Map<String, List<Pair<String, CachedSubtitle>>>>>()
    private class TranslationHttpException(val statusCode: Int, message: String) : Exception(message)

    private data class CachedSubtitle(
        val startTimeMs: Long,
        val endTimeMs: Long,
        val originalText: String,
        val translatedText: String,
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .build()

    /** Reads both language codes from /configure/{source}/{target}/manifest.json. */
    suspend fun configuredLanguagePair(context: Context): Pair<String, String>? = withContext(Dispatchers.IO) {
        AddonRepository.initialize()
        val state = withTimeoutOrNull(ADDON_STATE_WAIT_TIMEOUT_MS) {
            AddonRepository.uiState.first { current ->
                current.addons.any { it.manifest?.id == ADDON_ID } || current.addons.none { it.isRefreshing }
            }
        } ?: return@withContext null
        val addon = state.addons.firstOrNull { it.enabled && it.manifest?.id == ADDON_ID }
            ?: return@withContext null
        val segments = runCatching {
            URI(addon.manifestUrl.substringBefore("?")).path.orEmpty().split('/').filter(String::isNotBlank)
        }.getOrDefault(emptyList())
        val index = segments.indexOfLast { it.equals("configure", true) }
        val source = segments.getOrNull(index + 1)?.takeIf { normalizeLanguageCode(it) != null }
        val target = segments.getOrNull(index + 2)?.takeIf { normalizeLanguageCode(it) != null }
        if (source == null || target == null) null else source to target
    }

    suspend fun configuredTargetLanguage(context: Context): String? =
        configuredLanguagePair(context)?.second

    /**
     * Resolves the (source, target) language pair used for embedded bilingual
     * merging. The merge itself is local time-based pairing of two embedded
     * tracks, so it must not depend on the audio track or on the addon server:
     * - Addon pair available and the selected subtitle matches its source ->
     *   the configured pair (translation stays available).
     * - Addon pair available but the selected subtitle is another language
     *   (e.g. Korean/Japanese) -> merge with the configured target;
     *   translation stays blocked by the source mismatch.
     * - No addon pair readable -> fall back to the selected subtitle language
     *   as the source and the device's first preferred language as the target,
     *   as long as they differ. The audio track is deliberately not consulted:
     *   its language metadata is often missing ("und") in torrent files.
     * Returns null when there is nothing sensible to merge into (unknown
     * source language, or source and target are the same language).
     */
    fun resolveEffectiveMergeLanguagePair(
        configuredPair: Pair<String, String>?,
        sourceMatchesConfigured: Boolean,
        subtitleLanguage: String,
        deviceLanguage: String?,
    ): Pair<String, String>? {
        val normalizedSource = normalizeLanguageCode(subtitleLanguage) ?: return null
        val candidate = if (configuredPair != null) {
            if (sourceMatchesConfigured) {
                configuredPair
            } else {
                subtitleLanguage to configuredPair.second
            }
        } else {
            val device = deviceLanguage ?: return null
            subtitleLanguage to device
        }
        // Same language in any variant (zh vs zh-CN vs zh-TW, en-US vs en-GB)
        // means the content is already in the user's language: nothing to
        // merge into. The comparison is on the primary language, because
        // subtitle metadata often reports plain "zh" while the device reports
        // "zh-CN" — exact code equality would miss that.
        if (languageMatchesPreference(candidate.first, candidate.second)) {
            Log.i(TAG, "Selected subtitle (${candidate.first}) is already in the target language (${candidate.second}); no bilingual merge needed")
            return null
        }
        if (configuredPair == null) {
            Log.i(TAG, "Double Subtitles language config unavailable; merging $subtitleLanguage with device language $deviceLanguage")
        } else if (!sourceMatchesConfigured) {
            Log.i(TAG, "Selected subtitle ($subtitleLanguage) is not the addon's configured source; merging with configured target ${configuredPair.second}")
        }
        return candidate
    }

    /**
     * Returns a preference rank for a Chinese subtitle track. Lower is better:
     * configured script/region, unspecified Chinese, then the opposite script.
     * Language metadata and human-readable labels are both considered because
     * many containers expose only "zh" in Format.language.
     */
    fun targetChineseTrackRank(
        configuredTarget: String,
        trackLanguage: String?,
        trackLabel: String?,
    ): Int? {
        val configured = chineseScript(configuredTarget)
        val language = trackLanguage.orEmpty()
        val label = trackLabel.orEmpty()
        if (normalizeLanguageCode(language) != "zh" &&
            normalizeLanguageCode(label) != "zh" &&
            !containsChineseScriptHint(language) &&
            !containsChineseScriptHint(label)
        ) return null

        val detected = chineseScript("$language $label")
        val region = chineseRegion("$language $label")
        val configuredRegion = chineseRegion(configuredTarget)
        return when {
            detected == configured && configured != ChineseScript.UNKNOWN &&
                configuredRegion != null && region == configuredRegion -> 0
            detected == configured && configured != ChineseScript.UNKNOWN -> 1
            detected == ChineseScript.UNKNOWN -> 2
            else -> 3
        }
    }

    private enum class ChineseScript { SIMPLIFIED, TRADITIONAL, UNKNOWN }

    private fun chineseScript(value: String): ChineseScript {
        val normalized = value.trim().replace('_', '-').lowercase()
        val label = normalized
        return when {
            Regex("""(^|[^a-z])(hant|tw|hk|mo|traditional|繁體|繁体|台灣|台湾|香港|澳門|澳门)([^a-z]|$)""")
                .containsMatchIn(label) -> ChineseScript.TRADITIONAL
            Regex("""(^|[^a-z])(hans|cn|sg|simplified|简体|简化|中国|新加坡)([^a-z]|$)""")
                .containsMatchIn(label) -> ChineseScript.SIMPLIFIED
            else -> ChineseScript.UNKNOWN
        }
    }

    private fun chineseRegion(value: String): String? {
        val normalized = value.trim().replace('_', '-').lowercase()
        return when {
            Regex("""(^|[^a-z])(zh-)?tw([^a-z]|$)|台灣|台湾""").containsMatchIn(normalized) -> "TW"
            Regex("""(^|[^a-z])(zh-)?hk([^a-z]|$)|香港""").containsMatchIn(normalized) -> "HK"
            Regex("""(^|[^a-z])(zh-)?mo([^a-z]|$)|澳門|澳门""").containsMatchIn(normalized) -> "MO"
            Regex("""(^|[^a-z])(zh-)?cn([^a-z]|$)|中国""").containsMatchIn(normalized) -> "CN"
            Regex("""(^|[^a-z])(zh-)?sg([^a-z]|$)|新加坡""").containsMatchIn(normalized) -> "SG"
            else -> null
        }
    }

    private fun containsChineseScriptHint(value: String): Boolean =
        chineseScript(value) != ChineseScript.UNKNOWN ||
            Regex("""(^|[^a-z])zh([^a-z]|$)|中文|chinese""", RegexOption.IGNORE_CASE)
                .containsMatchIn(value)


    suspend fun isSourceLanguageAllowed(context: Context, sourceLanguage: String): Boolean =
        withContext(Dispatchers.IO) {
            val normalizedLanguage = normalizeLanguageCode(sourceLanguage) ?: return@withContext false
            AddonRepository.initialize()
            val state = AddonRepository.uiState.first { current ->
                current.addons.any { it.manifest?.id == ADDON_ID } ||
                    current.addons.none { it.isRefreshing }
            }
            val addon = state.addons.firstOrNull { it.enabled && it.manifest?.id == ADDON_ID }
                ?: return@withContext false
            matchesConfiguredSourceLanguage(addon.manifestUrl, sourceLanguage)
        }

    /** Returns the reason shown when manual translation is unavailable. */
    suspend fun manualTranslationBlockMessage(context: Context, sourceLanguage: String): String? =
        withContext(Dispatchers.IO) {
            val pair = configuredLanguagePair(context)
                ?: return@withContext "未检测到有效插件，请检查插件配置。"
            val sourceCode = normalizeLanguageCode(sourceLanguage)
            if (sourceCode != null && sourceCode == normalizeLanguageCode(pair.first)) {
                null
            } else {
                "当前字幕语言与插件配置的源语言不一致，无需翻译。"
            }
        }

    suspend fun translate(
        context: Context,
        trackCacheKey: String,
        cues: List<LearningSubtitleCue>,
        priorityPositionMs: Long? = null,
        onBatchTranslated: suspend (List<LearningSubtitleCue>) -> Unit = {},
        requiredSourceLanguage: String? = null,
    ): List<LearningSubtitleCue> = withContext(Dispatchers.IO) {
        if (cues.isEmpty()) return@withContext cues
        PlayerLearningSubtitleState.recordTranslationDiagnostic("进入翻译器", "${cues.size} 条字幕")
        // Ensure the persisted addon list and its manifests have had a chance to load
        // before deciding that the user has not installed/enabled Double Subtitles.
        AddonRepository.initialize()
        PlayerLearningSubtitleState.recordTranslationDiagnostic("开始检查插件配置")
        val addonsState = AddonRepository.uiState.first { state ->
            state.addons.any { it.manifest?.id == ADDON_ID } ||
                state.addons.none { it.isRefreshing }
        }
        val addon = addonsState.addons.firstOrNull { managed ->
            managed.enabled && managed.manifest?.id == ADDON_ID
        }
        if (addon == null) {
            val installed = addonsState.addons.any { it.manifest?.id == ADDON_ID }
            Log.w(TAG, "Translation skipped: Double Subtitles addon ${if (installed) "is disabled" else "is not installed or its manifest failed to load"}")
            return@withContext cues
        }
        if (requiredSourceLanguage != null &&
            !matchesConfiguredSourceLanguage(addon.manifestUrl, requiredSourceLanguage)
        ) {
            Log.i(TAG, "Translation skipped: selected subtitle language does not match the addon's configured first language")
            return@withContext cues
        }
        PlayerLearningSubtitleState.recordTranslationDiagnostic("插件配置就绪")
        val manifestUrl = addon.manifestUrl
        Log.i(TAG, "Double Subtitles addon is enabled; starting embedded translation batch (${cues.size} cues)")
        val cleanManifestUrl = manifestUrl.substringBefore("?")
        if (!cleanManifestUrl.startsWith("http://", true) && !cleanManifestUrl.startsWith("https://", true)) return@withContext cues
        val baseUrl = addonTransportBaseUrl(cleanManifestUrl)
        if (baseUrl.isBlank()) return@withContext cues
        val query = manifestUrl.substringAfter("?", "")
        val endpoint = "$baseUrl/api/v1/translate" + if (query.isBlank()) "" else "?$query"
        // Open cache buckets once, but calculate cue IDs only when each phase is prepared.
        val cacheStartedAt = android.os.SystemClock.elapsedRealtime()
        val configId = sha256(endpoint)
        val cacheFile = cacheFile(context, trackCacheKey)
        val legacyTrackFile = legacyCacheFile(context, trackCacheKey, endpoint)
        val legacyEndpointFile = legacyEndpointCacheFile(context, endpoint)
        val mainTranslations = if (cacheFile.isFile) readCachedBucket(cacheFile, configId) else emptyMap()
        val legacyTrackTranslations = if (legacyTrackFile.isFile) readCachedBucket(legacyTrackFile, configId) else emptyMap()
        val legacyEndpointTranslations = if (legacyEndpointFile.isFile) readCachedBucket(legacyEndpointFile, configId) else emptyMap()
        val translations = mainTranslations.toMutableMap().apply {
            legacyTrackTranslations.forEach { (id, value) -> putIfAbsent(id, value) }
        }
        if (legacyTrackTranslations.isNotEmpty()) {
            writeCache(cacheFile, translations, configId)
            if (readCache(cacheFile, configId).keys.containsAll(legacyTrackTranslations.keys)) legacyTrackFile.delete()
        }
        val resultMutex = Mutex()
        val cueIdByCue = java.util.concurrent.ConcurrentHashMap<LearningSubtitleCue, String>()
        Log.i(TAG, "Translation cache opened: mainExists=${cacheFile.isFile} mainBytes=${if (cacheFile.isFile) cacheFile.length() else 0L} legacyTrackExists=${legacyTrackFile.isFile} legacyEndpointExists=${legacyEndpointFile.isFile} mainEntries=${mainTranslations.size} legacyTrackEntries=${legacyTrackTranslations.size} elapsedMs=${android.os.SystemClock.elapsedRealtime() - cacheStartedAt}")
        PlayerLearningSubtitleState.recordTranslationDiagnostic("读取翻译缓存完成", "主缓存 ${mainTranslations.size} 条，旧缓存 ${legacyTrackTranslations.size} 条")

        suspend fun prepareCuePhase(source: List<LearningSubtitleCue>, phase: String): List<LearningSubtitleCue> {
            val startedAt = android.os.SystemClock.elapsedRealtime()
            val missing = mutableListOf<LearningSubtitleCue>()
            val restored = mutableListOf<LearningSubtitleCue>()
            var legacyMatches = 0
            var upgraded = false
            source.forEach { cue ->
                if (cue.text.isBlank()) return@forEach
                val id = cueIdentity(cue)
                cueIdByCue[cue] = id
                val cached = resultMutex.withLock {
                    val value = translations[id] ?: legacyEndpointTranslations[id]?.also {
                        translations[id] = it
                        legacyMatches++
                    }
                    if (value != null && value.originalText.isBlank()) {
                        translations[id] = value.copy(startTimeMs = cue.startTimeMs, endTimeMs = cue.endTimeMs, originalText = cue.text)
                        upgraded = true
                    }
                    value
                }
                if (!cue.translationText.isNullOrBlank()) return@forEach
                if (!cached?.translatedText.isNullOrBlank()) restored += cue.copy(translationText = cached!!.translatedText)
                else missing += cue
            }
            if (legacyMatches > 0 || upgraded) {
                resultMutex.withLock { writeCache(cacheFile, translations.toMap(), configId) }
            }
            if (restored.isNotEmpty()) onBatchTranslated(restored)
            Log.i(TAG, "Translation phase prepared: phase=$phase input=${source.size} missing=${missing.size} cacheHits=${restored.size} legacyMatches=$legacyMatches elapsedMs=${android.os.SystemClock.elapsedRealtime() - startedAt}")
            PlayerLearningSubtitleState.recordTranslationDiagnostic(
                if (phase == "priority") "附近字幕准备完成" else "后台字幕准备完成",
                "待翻译 ${missing.size} 条，缓存命中 ${restored.size} 条"
            )
            return missing
        }

        val positionMs = priorityPositionMs
        val isExternalTrack = trackCacheKey.startsWith("external|", ignoreCase = true)
        val usePriorityWindow = positionMs != null
        val priorityCues: List<LearningSubtitleCue>
        val backgroundCues: List<LearningSubtitleCue>
        if (usePriorityWindow) {
            val eligible = cues.filter { it.text.isNotBlank() && it.translationText.isNullOrBlank() }
            // The priority window looks forward: the 10 nearest cues at or
            // before the playback position (including the one playing) plus
            // the next 40 after it. Near either end of the track the other
            // side fills the window back up to PRIORITY_CUE_COUNT.
            val position = positionMs!!
            val before = eligible.filter { it.startTimeMs <= position }
            val after = eligible.filter { it.startTimeMs > position }
            val selected = (
                before.takeLast(PRIORITY_CUES_BEFORE) + after.take(PRIORITY_CUES_AFTER)
                ).toMutableSet()
            if (selected.size < PRIORITY_CUE_COUNT) {
                selected += after.drop(PRIORITY_CUES_AFTER).take(PRIORITY_CUE_COUNT - selected.size)
            }
            if (selected.size < PRIORITY_CUE_COUNT) {
                selected += before.dropLast(PRIORITY_CUES_BEFORE).reversed()
                    .take(PRIORITY_CUE_COUNT - selected.size)
            }
            priorityCues = cues.filter { it in selected }.sortedBy { it.startTimeMs }
            // Background order is forward-first: cues at/after the priority
            // window (what the viewer is about to watch) translate before the
            // cues earlier in the track (already watched or skipped past).
            val windowStartMs = priorityCues.firstOrNull()?.startTimeMs
            backgroundCues = if (windowStartMs == null) {
                cues.filter { it !in selected }
            } else {
                val remaining = cues.filter { it !in selected }
                remaining.filter { it.startTimeMs >= windowStartMs } +
                    remaining.filter { it.startTimeMs < windowStartMs }
            }
        } else {
            priorityCues = cues
            backgroundCues = emptyList()
        }
        PlayerLearningSubtitleState.recordTranslationDiagnostic(
            "优先字幕范围确定",
            if (usePriorityWindow) "附近优先 ${priorityCues.size} 条，后台剩余 ${backgroundCues.size} 条" else "全轨处理 ${priorityCues.size} 条"
        )
        val priorityMissing = prepareCuePhase(priorityCues, "priority")
        fun buildChunks(source: List<LearningSubtitleCue>): List<List<LearningSubtitleCue>> {
            val result = mutableListOf<List<LearningSubtitleCue>>()
            var current = mutableListOf<LearningSubtitleCue>()
            var currentChars = 0
            source.forEach { cue ->
                val length = cue.text.length
                if (length > MAX_BATCH_CHARS) {
                    if (current.isNotEmpty()) {
                        result += current
                        current = mutableListOf()
                        currentChars = 0
                    }
                    result += listOf(cue)
                    Log.w(TAG, "Sending oversized embedded subtitle cue in its own request: chars=$length")
                } else {
                    if (current.isNotEmpty() &&
                        (current.size >= MAX_BATCH_CUES || currentChars + length > MAX_BATCH_CHARS)
                    ) {
                        result += current
                        current = mutableListOf()
                        currentChars = 0
                    }
                    current += cue
                    currentChars += length
                }
            }
            if (current.isNotEmpty()) result += current
            return result
        }

        // All tracks prioritize the cues nearest the playback position first;
        // the rest of the track follows in order as the background phase.
        val phaseOneBatches = buildChunks(priorityMissing)
        val scheduleScope = when {
            usePriorityWindow -> "nearby-50-first"
            isExternalTrack -> "full-track-external"
            else -> "full-track"
        }
        PlayerLearningSubtitleState.recordTranslationDiagnostic(
            "批次准备完成",
            "附近待翻译 ${priorityMissing.size} 条，首批队列 ${phaseOneBatches.sumOf { it.size }} 条"
        )
        Log.i(TAG, "Translation schedule: scope=$scheduleScope priorityCues=${priorityCues.size} priorityMissing=${priorityMissing.size} backgroundCues=${backgroundCues.size} priorityBatches=${phaseOneBatches.size}")

        suspend fun processBatch(
            chunk: List<LearningSubtitleCue>,
            phase: String,
            chunkIndex: Int,
            totalChunks: Int,
        ) {
            val phaseLabel = if (phase == "priority") "附近优先" else "后台翻译"
            var pendingChunk = chunk
            var transientRetries = 0
            var rateLimitRetries = 0
            while (pendingChunk.isNotEmpty()) {
                // Reuse identities computed during cache inspection. Response matching is O(1).
                val chunkEntries = pendingChunk.map { cue ->
                    cue to (cueIdByCue[cue] ?: cueIdentity(cue))
                }
                val sourceCuesById = chunkEntries.associate { (cue, id) -> id to cue }
                val chunkIds = chunkEntries.map { it.second }
                val batchStartedAt = System.nanoTime()
                try {
                    val requestCues = JSONArray()
                    chunkEntries.forEach { (cue, id) ->
                        requestCues.put(JSONObject().put("id", id)
                            .put("start", cue.startTimeMs).put("end", cue.endTimeMs).put("text", cue.text))
                    }
                    val batchId = sha256("$trackCacheKey|$phase|$chunkIndex|" + chunkIds.joinToString("|")).take(32)
                    val requestJson = JSONObject().put("batchId", batchId).put("subtitles", requestCues).toString()
                    val requestBody = requestJson.toRequestBody("application/json; charset=utf-8".toMediaType())
                    val request = Request.Builder().url(endpoint).header("Accept", "application/x-ndjson")
                        .post(requestBody).build()
                    val requestUrl = request.url.toString()
                    val requestHeaders = request.headers.toMultimap().entries.joinToString("\n") { (name, values) ->
                        "$name: ${values.joinToString(", ")}"
                    }
                    PlayerLearningSubtitleState.recordTranslationDiagnostic("$phaseLabel：第 ${chunkIndex + 1}/${totalChunks} 批发送请求", "${pendingChunk.size} 条")
                    Log.i(TAG, "Translation request started: phase=$phase index=${chunkIndex + 1}/$totalChunks batchId=$batchId cues=${pendingChunk.size} chars=${pendingChunk.sumOf { it.text.length }}")
                    val batchTranslations = linkedMapOf<String, CachedSubtitle>()
                    var translatedInResponse = 0
                    var responseItemCount = 0
                    var streamedDelivery = false
                    val requestStartedAtNanos = System.nanoTime()
                    client.newCall(request).execute().use { response ->
                        val responseHeadersAtNanos = System.nanoTime()
                        val headerWaitMs = (responseHeadersAtNanos - requestStartedAtNanos) / 1_000_000
                        PlayerLearningSubtitleState.recordTranslationDiagnostic(
                            "$phaseLabel：第 ${chunkIndex + 1}/${totalChunks} 批收到 HTTP 响应头",
                            "HTTP ${response.code}，等待 ${headerWaitMs} ms"
                        )
                        val responseBody = response.body
                        // Newer addons answer the NDJSON request with one
                        // {"id","text"} line per cue, flushed as each cue is
                        // translated. Anything else (older addon, gateway
                        // fallback) keeps the whole-body JSON path below.
                        val isNdjsonStream = response.isSuccessful &&
                            !PlayerLearningSubtitleState.rawResponseInspectionMode &&
                            responseBody?.contentType()?.toString()
                                ?.contains("application/x-ndjson", ignoreCase = true) == true
                        var streamFailure: String? = null
                        val responseText: String
                        if (isNdjsonStream) {
                            streamedDelivery = true
                            val raw = StringBuilder()
                            val source = responseBody!!.source()
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val line = source.readUtf8Line() ?: break
                                if (raw.isNotEmpty()) raw.append('\n')
                                raw.append(line)
                                if (line.isBlank()) continue
                                val item = runCatching { JSONObject(line) }.getOrNull() ?: continue
                                when {
                                    item.has("error") -> {
                                        streamFailure = item.optString("error")
                                            .ifBlank { "Translation stream failed" }
                                        break
                                    }
                                    item.optBoolean("done", false) -> Unit
                                    else -> {
                                        val id = item.optString("id")
                                        val translatedText = item.optString("text").trim()
                                        val sourceCue = sourceCuesById[id]
                                        if (sourceCue != null && translatedText.isNotBlank() &&
                                            batchTranslations.put(
                                                id,
                                                CachedSubtitle(sourceCue.startTimeMs, sourceCue.endTimeMs, sourceCue.text, translatedText),
                                            ) == null
                                        ) {
                                            translatedInResponse++
                                            responseItemCount++
                                            val delivered = resultMutex.withLock {
                                                translations[id] = CachedSubtitle(
                                                    sourceCue.startTimeMs, sourceCue.endTimeMs, sourceCue.text, translatedText,
                                                )
                                                writeCache(cacheFile, translations.toMap(), configId)
                                                sourceCue.copy(translationText = translatedText)
                                            }
                                            onBatchTranslated(listOf(delivered))
                                        }
                                    }
                                }
                            }
                            responseText = raw.toString()
                        } else {
                            responseText = responseBody?.string().orEmpty()
                        }
                        val bodyReadFinishedAtNanos = System.nanoTime()
                        val bodyReadMs = (bodyReadFinishedAtNanos - responseHeadersAtNanos) / 1_000_000
                        val totalRequestMs = (bodyReadFinishedAtNanos - requestStartedAtNanos) / 1_000_000
                        PlayerLearningSubtitleState.recordTranslationDiagnostic(
                            "$phaseLabel：第 ${chunkIndex + 1}/${totalChunks} 批读取响应体完成",
                            "${responseText.length} 字符，读取 ${bodyReadMs} ms，总请求 ${totalRequestMs} ms"
                        )
                        PlayerLearningSubtitleState.enqueueTranslationRawResponse(
                            TranslationRawResponse(
                                batchNumber = chunkIndex + 1, totalBatches = totalChunks, cueCount = pendingChunk.size,
                                httpCode = response.code, headerWaitMs = headerWaitMs, bodyReadMs = bodyReadMs,
                                totalRequestMs = totalRequestMs, requestUrl = requestUrl, requestMethod = request.method,
                                requestHeaders = requestHeaders, requestBody = requestJson, body = responseText,
                            )
                        )
                        Log.i(TAG, "Translation raw response captured: phase=$phase index=${chunkIndex + 1}/$totalChunks batchId=$batchId http=${response.code} headerWaitMs=$headerWaitMs bodyReadMs=$bodyReadMs totalMs=$totalRequestMs bodyChars=${responseText.length}")
                        if (PlayerLearningSubtitleState.rawResponseInspectionMode) {
                            PlayerLearningSubtitleState.recordTranslationDiagnostic(
                                "$phaseLabel：第 ${chunkIndex + 1}/${totalChunks} 批跳过响应解析",
                                "已保留接口原始响应，未解析 JSON、未写缓存、未回写字幕"
                            )
                            return
                        }
                        if (!response.isSuccessful) {
                            throw TranslationHttpException(response.code, "Double Subtitles returned HTTP ${response.code}: $responseText")
                        }
                        if (isNdjsonStream) {
                            streamFailure?.let { failure -> error(failure) }
                            if (translatedInResponse == 0) error("Translation API returned success but no usable translated cues")
                        } else {
                            val payload = JSONObject(responseText)
                            if (!payload.optBoolean("success", false)) {
                                error(payload.optString("error").ifBlank { "Translation request failed" })
                            }
                            val result = payload.optJSONArray("translations") ?: JSONArray()
                            responseItemCount = result.length()
                            for (index in 0 until result.length()) {
                                val item = result.optJSONObject(index) ?: continue
                                val id = item.optString("id")
                                val translatedText = item.optString("text").trim()
                                val sourceCue = sourceCuesById[id]
                                if (sourceCue != null && translatedText.isNotBlank()) {
                                    val previous = batchTranslations.put(id, CachedSubtitle(sourceCue.startTimeMs, sourceCue.endTimeMs, sourceCue.text, translatedText))
                                    if (previous == null) translatedInResponse++
                                }
                            }
                            if (translatedInResponse == 0) error("Translation API returned success but no usable translated cues")
                        }
                    }
                    PlayerLearningSubtitleState.recordTranslationDiagnostic("$phaseLabel：第 ${chunkIndex + 1}/${totalChunks} 批解析响应完成", "匹配译文 $translatedInResponse/${pendingChunk.size} 条")
                    Log.i(TAG, "Translation response parsed: phase=$phase index=${chunkIndex + 1}/$totalChunks batchId=$batchId responseItems=$responseItemCount matched=$translatedInResponse requested=${pendingChunk.size} missing=${pendingChunk.size-translatedInResponse}")
                    val translatedBatch = resultMutex.withLock {
                        translations.putAll(batchTranslations)
                        writeCache(cacheFile, translations.toMap(), configId)
                        chunkEntries.mapNotNull { (cue, id) ->
                            batchTranslations[id]?.translatedText?.takeIf(String::isNotBlank)?.let { cue.copy(translationText = it) }
                        }
                    }
                    if (streamedDelivery) {
                        PlayerLearningSubtitleState.recordTranslationDiagnostic("$phaseLabel：第 ${chunkIndex + 1}/${totalChunks} 批流式回写完成", "逐条回写 $translatedInResponse 条")
                        Log.i(TAG, "Translation stream delivered per cue: phase=$phase index=${chunkIndex + 1}/$totalChunks batchId=$batchId delivered=$translatedInResponse")
                    } else if (translatedBatch.isNotEmpty()) {
                        Log.i(TAG, "Translation callback dispatching: phase=$phase index=${chunkIndex + 1}/$totalChunks batchId=$batchId translated=${translatedBatch.size}")
                        onBatchTranslated(translatedBatch)
                        PlayerLearningSubtitleState.recordTranslationDiagnostic("$phaseLabel：第 ${chunkIndex + 1}/${totalChunks} 批回调完成")
                        Log.i(TAG, "Translation callback completed: phase=$phase index=${chunkIndex + 1}/$totalChunks batchId=$batchId")
                    } else {
                        Log.w(TAG, "Translation callback skipped: empty translated batch phase=$phase index=${chunkIndex + 1}/$totalChunks batchId=$batchId")
                    }
                    val missingCues = chunkEntries.filter { (_, id) -> id !in batchTranslations }.map { it.first }
                    if (missingCues.isEmpty()) {
                        val elapsedMs = (System.nanoTime() - batchStartedAt) / 1_000_000
                        Log.i(TAG, "Translated embedded batch: phase=$phase index=${chunkIndex + 1}/$totalChunks cues=${chunk.size} translated=$translatedInResponse elapsedMs=$elapsedMs")
                        if (rateLimitRetries > 0) Log.i(TAG, "Translation rate limit recovered for batch")
                        return
                    }
                    if (transientRetries >= TRANSIENT_RETRY_DELAYS_MS.size) {
                        Log.w(TAG, "Translation batch partially completed after retries: phase=$phase index=${chunkIndex + 1}/$totalChunks translated=${chunk.size - missingCues.size} remaining=${missingCues.size}")
                        return
                    }
                    val delayMs = TRANSIENT_RETRY_DELAYS_MS[transientRetries++]
                    Log.w(TAG, "Translation batch returned partial results: phase=$phase index=${chunkIndex + 1}/$totalChunks translated=${chunk.size - missingCues.size} remaining=${missingCues.size} retryInMs=$delayMs")
                    kotlinx.coroutines.delay(delayMs)
                    pendingChunk = missingCues
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    val elapsedMs = (System.nanoTime() - batchStartedAt) / 1_000_000
                    val statusCode = (error as? TranslationHttpException)?.statusCode
                    if (statusCode == 429) {
                        if (rateLimitRetries >= MAX_RATE_LIMIT_RETRIES) {
                            Log.w(TAG, "Translation rate-limit retries exhausted: phase=$phase index=${chunkIndex + 1}/$totalChunks elapsedMs=$elapsedMs")
                            return
                        }
                        val delayMs = (3_000L shl rateLimitRetries.coerceAtMost(4)).coerceAtMost(60_000L)
                        rateLimitRetries++
                        Log.w(TAG, "Translation rate limited: phase=$phase index=${chunkIndex + 1}/$totalChunks http=429 retry=$rateLimitRetries/$MAX_RATE_LIMIT_RETRIES retryInMs=$delayMs elapsedMs=$elapsedMs")
                        kotlinx.coroutines.delay(delayMs)
                        continue
                    }
                    val retryable = statusCode == 408 || (statusCode != null && statusCode in 500..599) || error is java.io.IOException
                    if (retryable && transientRetries < TRANSIENT_RETRY_DELAYS_MS.size) {
                        val delayMs = TRANSIENT_RETRY_DELAYS_MS[transientRetries++]
                        Log.w(TAG, "Translation batch transient failure: phase=$phase index=${chunkIndex + 1}/$totalChunks http=${statusCode ?: "network"} retry=$transientRetries/${TRANSIENT_RETRY_DELAYS_MS.size} retryInMs=$delayMs elapsedMs=$elapsedMs error=${error.message}")
                        kotlinx.coroutines.delay(delayMs)
                        continue
                    }
                    Log.e(TAG, "Embedded subtitle batch failed: phase=$phase index=${chunkIndex + 1}/$totalChunks cues=${pendingChunk.size} elapsedMs=$elapsedMs retries=$transientRetries rateLimitRetries=$rateLimitRetries error=${error.message}", error)
                    return
                }
            }
        }
        // Prepare the rest of the track while Google is processing the nearby priority batches.
        suspend fun processBatchPhase(batches: List<List<LearningSubtitleCue>>, phase: String) {
            batches.withIndex().toList().chunked(MAX_CONCURRENT_BATCHES).forEach { wave ->
                coroutineScope {
                    wave.map { indexed ->
                        async(Dispatchers.IO) {
                            processBatch(indexed.value, phase, indexed.index, batches.size)
                        }
                    }.awaitAll()
                }
            }
        }
        coroutineScope {
            Log.i(TAG, "Translation parallel dispatch: scope=$scheduleScope maxConcurrent=$MAX_CONCURRENT_BATCHES priorityBatches=${phaseOneBatches.size}")
            val backgroundPreparation = if (backgroundCues.isNotEmpty()) {
                async(Dispatchers.Default) { prepareCuePhase(backgroundCues, "background") }
            } else null
            processBatchPhase(phaseOneBatches, "priority")
            val backgroundMissing = backgroundPreparation?.await().orEmpty()
            val backgroundBatches = buildChunks(backgroundMissing)
            PlayerLearningSubtitleState.recordTranslationDiagnostic(
                "后台翻译队列就绪",
                "剩余待翻译 ${backgroundMissing.size} 条，共 ${backgroundBatches.size} 批"
            )
            Log.i(TAG, "Background translation queue ready: missing=${backgroundMissing.size} batches=${backgroundBatches.size}")
            processBatchPhase(backgroundBatches, "background")
        }
        cues.map { cue ->
            val translated = cueIdByCue[cue]?.let { id ->
                synchronized(translations) { translations[id]?.translatedText }
            } ?: cue.translationText
            cue.copy(translationText = translated?.takeIf(String::isNotBlank))
        }
    }

    /** Restores only previously translated subtitle pairs; never persists raw subtitle cues. */
    suspend fun restoreCachedTranslations(
        context: Context,
        trackCacheKey: String,
        cues: List<LearningSubtitleCue>,
        requiredSourceLanguage: String? = null,
    ): List<LearningSubtitleCue> = withContext(Dispatchers.IO) {
        if (cues.isEmpty() || cues.none { it.translationText.isNullOrBlank() }) {
            return@withContext cues
        }
        AddonRepository.initialize()
        val addonsState = withTimeoutOrNull(ADDON_STATE_WAIT_TIMEOUT_MS) {
            AddonRepository.uiState.first { state ->
                state.addons.any { it.manifest?.id == ADDON_ID } ||
                    state.addons.none { it.isRefreshing }
            }
        } ?: return@withContext cues
        val addon = addonsState.addons.firstOrNull { managed ->
            managed.enabled && managed.manifest?.id == ADDON_ID
        } ?: run {
            Log.w(TAG, "Cache restore stopped: addon missing or disabled; trackKeyHash=${sha256(trackCacheKey)} cues=${cues.size}")
            return@withContext cues
        }
        if (requiredSourceLanguage != null &&
            !matchesConfiguredSourceLanguage(addon.manifestUrl, requiredSourceLanguage)
        ) {
            Log.w(TAG, "Cache restore stopped: source-language mismatch; selected=${requiredSourceLanguage} trackKeyHash=${sha256(trackCacheKey)}")
            return@withContext cues
        }
        val manifestUrl = addon.manifestUrl
        val cleanManifestUrl = manifestUrl.substringBefore("?")
        if (!cleanManifestUrl.startsWith("http://", true) &&
            !cleanManifestUrl.startsWith("https://", true)
        ) {
            Log.w(TAG, "Cache restore stopped: invalid addon manifest URL")
            return@withContext cues
        }
        val baseUrl = addonTransportBaseUrl(cleanManifestUrl)
        if (baseUrl.isBlank()) {
            Log.w(TAG, "Cache restore stopped: addon transport base URL is blank")
            return@withContext cues
        }
        val query = manifestUrl.substringAfter("?", "")
        val endpoint = "$baseUrl/api/v1/translate" + if (query.isBlank()) "" else "?$query"
        val configId = sha256(endpoint)
        val cacheFile = cacheFile(context, trackCacheKey)
        val legacyTrackFile = legacyCacheFile(context, trackCacheKey, endpoint)
        val legacyEndpointFile = legacyEndpointCacheFile(context, endpoint)
        // Keep cue identities for this restore pass; never recompute SHA-256 while matching.
        val cueIds = cues.map { cueIdentity(it) }
        val currentCueIds = cueIds.toHashSet()
        val legacyTranslations = (readCachedBucket(legacyTrackFile, configId) +
            readCachedBucket(legacyEndpointFile, configId))
            .filterKeys { it in currentCueIds }
        val mainBucket = readCachedBucket(cacheFile, configId)
        val legacyAdded = legacyTranslations.any { (id, _) -> id !in mainBucket }
        // Reuse the memoised bucket as-is when legacy entries add nothing, so
        // the fallback index memo can key on its instance identity instead of
        // rebuilding over a fresh copy on every publish batch.
        val cache: Map<String, CachedSubtitle> = if (!legacyAdded) {
            mainBucket
        } else {
            mainBucket.toMutableMap().apply {
                legacyTranslations.forEach { (id, value) -> putIfAbsent(id, value) }
            }
        }
        val matchedCueCount = currentCueIds.count { it in cache }
        Log.i(TAG, "Cache restore match: cacheEntries=${cache.size} legacyMatches=${legacyTranslations.size} matchedCueIds=$matchedCueCount unmatchedCueIds=${(currentCueIds.size - matchedCueCount)}")
        if (cache.isEmpty()) {
            Log.w(TAG, "Cache restore miss: no entries for current config/track; trackKeyHash=${sha256(trackCacheKey)} configId=${configId.take(12)}")
            return@withContext cues
        }
        if (legacyAdded) {
            writeCache(cacheFile, cache, configId)
        }
        if (legacyTranslations.isNotEmpty() && legacyTrackFile.isFile) {
            legacyTrackFile.delete()
        }

        var upgradedLegacyEntries = false
        // Timing-tolerance matches probe a text index (memoised per bucket in
        // fallbackIndexFor). The windows are wide because live-capture timings
        // are estimates: a cue captured from the text output carries the moment
        // it was seen (and a placeholder end while active), which shifts by
        // seconds between sessions, while parser/extraction timings are exact.
        // Matching stays safe at this width because the text must match first,
        // the nearest start wins, and each cache entry is consumed once.
        val fallbackIndex = fallbackIndexFor(cacheFile, configId, cache)
        val usedCacheIds = mutableSetOf<String>()
        var timingFallbackMatches = 0
        val restored = cues.mapIndexed { index, cue ->
            if (!cue.translationText.isNullOrBlank()) return@mapIndexed cue
            val exactId = cueIds[index]
            val exact = cache[exactId]?.let { exactId to it }
            val matched = exact ?: fallbackIndex[restoreTextKey(cue.text)]
                ?.let { entries ->
                    var low = 0
                    var high = entries.size
                    val earliestStart = cue.startTimeMs - 4_000L
                    while (low < high) {
                        val middle = (low + high) ushr 1
                        if (entries[middle].second.startTimeMs < earliestStart) low = middle + 1
                        else high = middle
                    }
                    var best: Pair<String, CachedSubtitle>? = null
                    var bestScore = Long.MAX_VALUE
                    var index = low
                    while (index < entries.size) {
                        val entry = entries[index++]
                        val value = entry.second
                        if (value.startTimeMs > cue.startTimeMs + 4_000L) break
                        if (entry.first in usedCacheIds ||
                            kotlin.math.abs(value.endTimeMs - cue.endTimeMs) > 8_000L
                        ) continue
                        val score = kotlin.math.abs(value.startTimeMs - cue.startTimeMs) * 2L +
                            kotlin.math.abs(value.endTimeMs - cue.endTimeMs)
                        if (score < bestScore) {
                            best = entry
                            bestScore = score
                        }
                    }
                    best?.also { timingFallbackMatches++ }
                }
            val cached = matched?.second ?: return@mapIndexed cue
            usedCacheIds += matched.first
            if (cached.originalText.isBlank()) upgradedLegacyEntries = true
            cue.copy(translationText = cached.translatedText)
        }
        if (timingFallbackMatches > 0) {
            Log.i(TAG, "Cache restore timing fallback: matched=$timingFallbackMatches toleranceStartMs=4000 toleranceEndMs=8000")
        }
        if (upgradedLegacyEntries) {
            val upgraded = cache.toMutableMap()
            cues.forEachIndexed { index, cue ->
                val id = cueIds[index]
                val cached = upgraded[id] ?: return@forEachIndexed
                if (cached.originalText.isBlank()) {
                    upgraded[id] = cached.copy(
                        startTimeMs = cue.startTimeMs,
                        endTimeMs = cue.endTimeMs,
                        originalText = cue.text,
                    )
                }
            }
            writeCache(cacheFile, upgraded, configId)
        }
        val restoredCount = restored.count { !it.translationText.isNullOrBlank() }
        val alreadyTranslated = cues.count { !it.translationText.isNullOrBlank() }
        Log.i(TAG, "Cache restore result: restored=$restoredCount alreadyTranslated=$alreadyTranslated total=${cues.size} cacheEntries=${cache.size}")
        if (restoredCount == 0 && matchedCueCount == 0) {
            Log.w(TAG, "Cache file exists but no cueIdentity matched; inspect subtitle timing/text identity. trackKeyHash=${sha256(trackCacheKey)}")
        }
        restored
    }

    private fun cacheFile(context: Context, trackCacheKey: String): File {
        val directory = File(context.filesDir, CACHE_DIRECTORY)
        if (!directory.exists()) directory.mkdirs()
        val id = trackCacheKey.takeIf { it.matches(Regex("[0-9a-fA-F]{64}")) } ?: sha256(trackCacheKey)
        return File(directory, "$id.json")
    }

    private fun legacyCacheFile(context: Context, trackCacheKey: String, endpoint: String): File {
        val directory = File(context.filesDir, CACHE_DIRECTORY)
        if (!directory.exists()) directory.mkdirs()
        return File(directory, "translation_${sha256("$trackCacheKey|$endpoint")}.json")
    }

    private fun legacyEndpointCacheFile(context: Context, endpoint: String): File {
        val directory = File(context.filesDir, CACHE_DIRECTORY)
        if (!directory.exists()) directory.mkdirs()
        return File(directory, "translation_endpoint_${sha256(endpoint)}.json")
    }

    private fun readCache(file: File, configId: String): Map<String, CachedSubtitle> = runCatching {
        if (!file.isFile) return@runCatching emptyMap()
        val json = JSONObject(file.readText(Charsets.UTF_8))
        val buckets = json.optJSONObject("translations")
        if (buckets != null && !buckets.has(configId)) return@runCatching emptyMap()
        val entries = buckets?.optJSONObject(configId)?.optJSONObject("cues")
            ?: json.optJSONObject("cues")
        if (entries != null) {
            buildMap {
                val keys = entries.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val item = entries.optJSONObject(key) ?: continue
                    val translated = item.optString("translatedText").takeIf(String::isNotBlank) ?: continue
                    put(key, CachedSubtitle(
                        startTimeMs = item.optLong("startTimeMs"),
                        endTimeMs = item.optLong("endTimeMs"),
                        originalText = item.optString("originalText"),
                        translatedText = translated,
                    ))
                }
            }
        } else {
            buildMap {
                val keys = json.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    json.optString(key).takeIf(String::isNotBlank)?.let { translated ->
                        put(key, CachedSubtitle(0L, 0L, "", translated))
                    }
                }
            }
        }
    }.getOrDefault(emptyMap())

    /**
     * Reuses a recently loaded track/config bucket across playback entry and translation calls.
     * The cache is deliberately bounded by track count so large subtitle tracks cannot grow
     * process memory without limit.
     */
    private fun readCachedBucket(file: File, configId: String): Map<String, CachedSubtitle> {
        val scopeKey = "${file.absolutePath}|$configId"
        synchronized(file.absolutePath.intern()) {
            synchronized(memoryCache) {
                memoryCache[scopeKey]?.let { return it }
            }
            val loaded = readCache(file, configId)
            synchronized(memoryCache) {
                memoryCache[scopeKey] = loaded
            }
            return loaded
        }
    }

    /**
     * Timing-fallback text index for a cache bucket, memoised by bucket
     * instance identity. Each text bucket is sorted by start time, so a cue
     * probes only the nearby timing window instead of scanning every cached
     * subtitle. Restore runs per publish batch during playback, so the index
     * must not be rebuilt per call; writeCache replacing the bucket instance
     * is what invalidates the memo.
     */
    private fun fallbackIndexFor(
        file: File,
        configId: String,
        cache: Map<String, CachedSubtitle>,
    ): Map<String, List<Pair<String, CachedSubtitle>>> {
        val scopeKey = "${file.absolutePath}|$configId"
        synchronized(fallbackIndexCache) {
            fallbackIndexCache[scopeKey]?.let { (bucket, index) ->
                if (bucket === cache) return index
            }
        }
        val index = cache.entries.asSequence()
            .filter { it.value.originalText.isNotBlank() }
            .groupBy({ restoreTextKey(it.value.originalText) }, { it.key to it.value })
            .mapValues { (_, entries) -> entries.sortedBy { it.second.startTimeMs } }
        synchronized(fallbackIndexCache) {
            if (fallbackIndexCache.size >= MAX_MEMORY_CACHE_TRACKS) fallbackIndexCache.clear()
            fallbackIndexCache[scopeKey] = cache to index
        }
        return index
    }

    private fun writeCache(file: File, values: Map<String, CachedSubtitle>, configId: String) {
        runCatching {
            synchronized(file.absolutePath.intern()) {
                val root = if (file.isFile) runCatching {
                    JSONObject(file.readText(Charsets.UTF_8))
                }.getOrDefault(JSONObject()) else JSONObject()
                val buckets = root.optJSONObject("translations") ?: JSONObject()
                val merged = readCache(file, configId).toMutableMap().apply { putAll(values) }
                val entries = JSONObject()
                merged.forEach { (key, value) ->
                    entries.put(key, JSONObject()
                        .put("startTimeMs", value.startTimeMs)
                        .put("endTimeMs", value.endTimeMs)
                        .put("originalText", value.originalText)
                        .put("translatedText", value.translatedText))
                }
                buckets.put(configId, JSONObject().put("cues", entries))
                val json = JSONObject()
                    .put("version", 3)
                    .put("translations", buckets)
                val temporary = File(file.parentFile, file.name + ".tmp")
                temporary.writeText(json.toString(), Charsets.UTF_8)
                // File.renameTo maps to an atomic same-directory rename on Android/Linux.
                // Do not delete the previous cache first: a failed rename must not destroy it.
                if (!temporary.renameTo(file)) error("Unable to atomically replace translation cache")
                val scopeKey = "${file.absolutePath}|$configId"
                synchronized(memoryCache) {
                    memoryCache[scopeKey] = merged.toMap()
                }
            }
        }.onFailure { Log.w(TAG, "Unable to persist subtitle translation cache: ${file.name}", it) }
    }

    /**
     * Double Subtitles encodes its source/target language pair in the configured manifest path,
     * for example /configure/en/zh-CN/manifest.json. Embedded tracks are translated only when
     * their declared language matches that configured source language.
     */
    private fun matchesConfiguredSourceLanguage(
        manifestUrl: String,
        subtitleLanguage: String,
    ): Boolean {
        val pathSegments = runCatching {
            URI(manifestUrl).path.orEmpty().split('/').filter(String::isNotBlank)
        }.getOrDefault(emptyList())
        val configureIndex = pathSegments.indexOfLast { it.equals("configure", ignoreCase = true) }
        val configuredSource = pathSegments.getOrNull(configureIndex + 1)
        val configuredTarget = pathSegments.getOrNull(configureIndex + 2)
        val configuredCode = configuredSource?.let(::normalizeLanguageCode)
        val subtitleCode = normalizeLanguageCode(subtitleLanguage)
        val matches = configuredCode != null && subtitleCode != null && configuredCode == subtitleCode

        return matches
    }

    /** Normalizes ISO-639 tags and human-readable language names from subtitle providers. */
    private fun normalizeLanguageCode(value: String): String? {
        val tag = value.trim().replace('_', '-')
        if (tag.isBlank()) return null
        val primary = tag.substringBefore('-').lowercase()
        if (primary.isBlank() || primary == "und") return null
        if (primary.length == 2) return primary
        if (primary.length == 3) {
            return Locale.getAvailableLocales()
                .firstOrNull { locale ->
                    runCatching { locale.isO3Language.equals(primary, ignoreCase = true) }
                        .getOrDefault(false)
                }
                ?.language
                ?.lowercase()
                ?: primary
        }

        // Subtitle providers may expose "English" instead of ISO tags such as "en" or "eng".
        // Locale.forLanguageTag("English") returns the literal language "english", which will
        // never match the add-on's configured ISO source code. Resolve display names explicitly.
        val displayName = tag.substringBefore('(').trim()
        Locale.getAvailableLocales()
            .firstOrNull { locale ->
                locale.language.isNotBlank() &&
                    locale.getDisplayLanguage(Locale.ENGLISH).equals(displayName, ignoreCase = true)
            }
            ?.language
            ?.lowercase()
            ?.let { return it }

        return Locale.forLanguageTag(tag).language
            .takeIf { it.isNotBlank() && it != "und" }
            ?.lowercase()
    }

    private fun cueIdentity(cue: LearningSubtitleCue): String = sha256("${cue.startTimeMs}|${cue.endTimeMs}|${cue.text}")

    /** Key for the cache-restore timing fallback: whitespace-insensitive text identity. */
    private fun restoreTextKey(text: String): String = text.trim().replace(Regex("\\s+"), " ")
    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { byte -> "%02x".format(byte) }
}

