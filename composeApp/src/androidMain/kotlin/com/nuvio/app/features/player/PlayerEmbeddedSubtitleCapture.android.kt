package com.nuvio.app.features.player

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.text.Cue
import androidx.media3.common.util.Consumer
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Collects text cues as Media3 parses embedded subtitle samples during media extraction.
 *
 * Unlike TextOutput live capture, this receives the parser's timed cue samples rather than
 * reconstructing cue boundaries from the time at which a subtitle happened to be rendered.
 * Extraction still follows the media source's loading strategy, so a network stream may be
 * populated progressively as more media data is loaded.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object PlayerEmbeddedSubtitleCapture {
    private const val TAG = "NuvioEmbeddedSubs"
    private const val MAX_CUES_PER_TRACK = 20_000
    private const val NEIGHBORHOOD_MARGIN_MS = 10_000L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val snapshotIntervalMs = 200L
    @Volatile private var snapshotPending = false
    private val publishSelectedSnapshot = Runnable {
        snapshotPending = false
        val generation = selectionGeneration
        val key = selectedTrackKey ?: return@Runnable
        val entry = tracks[key] ?: return@Runnable
        val snapshot = synchronized(entry.lock) {
            val pending = entry.pendingCues.values.toList().also { entry.pendingCues.clear() }
            if (pending.isEmpty()) {
                pending
            } else {
                // Re-publish the surrounding neighbourhood together with the new
                // cues: pairing and spanning-cue splits are decided over
                // neighbouring cues, so a newly arrived cue can change the
                // translation of an already published neighbour (a merged target
                // cue gets split and its first source cue keeps only the first
                // sentence). Publishing only the new batch would leave the stale
                // full text on the earlier cue forever.
                val fromMs = pending.minOf { it.startTimeMs } - NEIGHBORHOOD_MARGIN_MS
                val toMs = pending.maxOf { it.endTimeMs } + NEIGHBORHOOD_MARGIN_MS
                val byKey = linkedMapOf<String, LearningSubtitleCue>()
                pending.forEach { cue ->
                    byKey["${cue.startTimeMs}|${cue.endTimeMs}|${cue.text}"] = cue
                }
                entry.cues.values.forEach { cue ->
                    if (cue.endTimeMs >= fromMs && cue.startTimeMs <= toMs) {
                        byKey.putIfAbsent("${cue.startTimeMs}|${cue.endTimeMs}|${cue.text}", cue)
                    }
                }
                byKey.values.toList()
            }
        }
        if (snapshot.isNotEmpty() && selectionGeneration == generation && selectedTrackKey == key) {
            val readyCues = displayableCues(snapshot)
            if (readyCues.isNotEmpty()) PlayerLearningSubtitleState.appendPartialCues(readyCues)
            val maxCueEndMs = snapshot.maxOfOrNull { it.endTimeMs } ?: return@Runnable
            val shouldLogCoverage = lastLoggedCueEndMs == Long.MIN_VALUE ||
                maxCueEndMs >= lastLoggedCueEndMs + 30_000L ||
                snapshot.size >= lastLoggedCueCount + 500
            if (shouldLogCoverage) {
                val playheadMs = playbackPositionMsProvider?.let { playbackPositionSnapshotMs.get() }
                val aheadMs = playheadMs?.let { maxCueEndMs - it }
                Log.i(
                    TAG,
                    "coverage cues=${snapshot.size} playheadMs=${playheadMs ?: -1L} " +
                        "maxCueEndMs=$maxCueEndMs aheadMs=${aheadMs ?: -1L}",
                )
                lastLoggedCueCount = snapshot.size
                lastLoggedCueEndMs = maxCueEndMs
            }
        }
    }
    private val tracks = ConcurrentHashMap<String, TrackCues>()
    private val parserEntryLogged = ConcurrentHashMap.newKeySet<String>()
    private val parserSampleLogged = ConcurrentHashMap.newKeySet<String>()
    private val cueCaptureLogged = ConcurrentHashMap.newKeySet<String>()
    private val timingDiagnosticCounts = ConcurrentHashMap<String, AtomicInteger>()
    // ExoPlayer is application-thread confined. Parser callbacks run on the loader thread,
    // so they must consume a periodically refreshed, thread-safe position snapshot.
    private val playbackPositionSnapshotMs = AtomicLong(0L)
    private val refreshPlaybackPositionSnapshot = object : Runnable {
        override fun run() {
            val provider = playbackPositionMsProvider ?: return
            runCatching { provider.invoke().coerceAtLeast(0L) }
                .onSuccess(playbackPositionSnapshotMs::set)
            if (playbackPositionMsProvider != null) {
                mainHandler.postDelayed(this, PLAYBACK_POSITION_REFRESH_INTERVAL_MS)
            }
        }
    }
    private val conversionDecisionLogged = ConcurrentHashMap.newKeySet<String>()
    private val activeLiveSourceCues = LinkedHashMap<String, LearningSubtitleCue>()
    @Volatile private var activeSourceIdentity: String = ""
    @Volatile private var selectionGeneration: Long = 0L
    @Volatile private var selectedTrackKey: String? = null
    @Volatile private var targetTrackKey: String? = null
    // Language family of a target track that has been judged Traditional in
    // this session. Later target tracks of the same family (the next episode
    // of a series, typically) start from that verdict instead of re-sampling
    // from zero, so their first cues convert immediately. Only a Traditional
    // verdict is carried: Simplified conversion applied to a genuinely
    // Simplified track is a no-op, while carrying a Simplified verdict could
    // wrongly suppress conversion for a whole Traditional track.
    @Volatile private var traditionalLockedLanguageFamily: String? = null
    @Volatile private var configuredTargetLanguage: String = ""
    @Volatile private var playbackPositionMsProvider: (() -> Long)? = null
    private const val PLAYBACK_POSITION_REFRESH_INTERVAL_MS = 100L
    private var lastLoggedCueCount = 0
    private var lastLoggedCueEndMs = Long.MIN_VALUE

    private data class TrackCues(
        val language: String?,
        val label: String?,
        val lock: Any = Any(),
        val cues: LinkedHashMap<String, LearningSubtitleCue> = linkedMapOf(),
        val pendingCues: LinkedHashMap<String, LearningSubtitleCue> = linkedMapOf(),
        var parserCapturedCueCount: Int = 0,
        // Keys written by TextOutput fallback, retired when timed parser capture takes over.
        val fallbackCueKeys: MutableSet<String> = linkedSetOf(),
        // Whole-track Traditional/Simplified decision for the target track:
        // sampled from raw cue texts, locked once enough evidence has arrived.
        var traditionalDecision: Boolean? = null,
        val scriptSampleTexts: MutableList<String> = mutableListOf(),
        var scriptSampleHanChars: Int = 0,
    )

    fun configureSource(sourceIdentity: String) {
        if (activeSourceIdentity == sourceIdentity) return
        activeSourceIdentity = sourceIdentity
        selectionGeneration += 1L
        selectedTrackKey = null
        targetTrackKey = null
        configuredTargetLanguage = ""
        playbackPositionMsProvider = null
        playbackPositionSnapshotMs.set(0L)
        mainHandler.removeCallbacks(refreshPlaybackPositionSnapshot)
        mainHandler.removeCallbacks(publishSelectedSnapshot)
        snapshotPending = false
        tracks.clear()
        parserEntryLogged.clear()
        parserSampleLogged.clear()
        cueCaptureLogged.clear()
        timingDiagnosticCounts.clear()
        conversionDecisionLogged.clear()
        activeLiveSourceCues.clear()
    }

    fun reset() {
        selectionGeneration += 1L
        selectedTrackKey = null
        targetTrackKey = null
        configuredTargetLanguage = ""
        playbackPositionMsProvider = null
        playbackPositionSnapshotMs.set(0L)
        mainHandler.removeCallbacks(refreshPlaybackPositionSnapshot)
        lastLoggedCueCount = 0
        lastLoggedCueEndMs = Long.MIN_VALUE
        mainHandler.removeCallbacks(publishSelectedSnapshot)
        snapshotPending = false
        tracks.clear()
        parserEntryLogged.clear()
        parserSampleLogged.clear()
        cueCaptureLogged.clear()
        conversionDecisionLogged.clear()
        activeLiveSourceCues.clear()
    }

    fun hasSelectedTrackCues(): Boolean {
        val key = selectedTrackKey ?: return false
        val entry = tracks[key] ?: return false
        // TextOutput fallback cues must not disable themselves. Only a cue parsed from the
        // selected embedded track proves that the timed parser path is actually working.
        return synchronized(entry.lock) { entry.parserCapturedCueCount > 0 }
    }

    fun selectTrack(format: Format?, playbackPositionMs: (() -> Long)? = null) {
        val previousKey = selectedTrackKey
        val previousTargetKey = targetTrackKey
        val generation = ++selectionGeneration
        mainHandler.removeCallbacks(publishSelectedSnapshot)
        snapshotPending = false
        val key = format?.let(::trackKey)
        if (key == null || previousKey != key) {
            listOfNotNull(previousKey, previousTargetKey).distinct().forEach { oldKey ->
                tracks[oldKey]?.let { previous ->
                    synchronized(previous.lock) {
                        previous.pendingCues.clear()
                        previous.cues.clear()
                    }
                }
            }
            targetTrackKey = null
            configuredTargetLanguage = ""
        }
        selectedTrackKey = key
        if (previousKey != key) activeLiveSourceCues.clear()
        if (key != null && format != null) {
            tracks.putIfAbsent(
                key,
                TrackCues(
                    language = format.language?.takeIf { it.isNotBlank() },
                    label = format.label?.toString()?.takeIf { it.isNotBlank() },
                ),
            )
        }
        playbackPositionMsProvider = if (key == null) null else playbackPositionMs
        mainHandler.removeCallbacks(refreshPlaybackPositionSnapshot)
        if (key == null || playbackPositionMs == null) {
            playbackPositionSnapshotMs.set(0L)
        } else {
            // selectTrack is called on the main thread; start and refresh the safe snapshot here.
            refreshPlaybackPositionSnapshot.run()
        }
        lastLoggedCueCount = 0
        lastLoggedCueEndMs = Long.MIN_VALUE
        if (key == null) return
        val snapshot = tracks[key]?.let { entry ->
            synchronized(entry.lock) {
                entry.pendingCues.clear()
                entry.cues.values.toList()
            }
        }.orEmpty()
        if (snapshot.isNotEmpty()) {
            mainHandler.post {
                if (selectionGeneration == generation && selectedTrackKey == key) {
                    val readyCues = displayableCues(snapshot)
                    if (readyCues.isNotEmpty()) PlayerLearningSubtitleState.updatePartial(readyCues)
                }
            }
        }
    }

    /** Starts target-track discovery without suppressing the already available source subtitles. */
    fun beginTargetTrackLookup(targetLanguage: String) {
        val previousKey = targetTrackKey
        targetTrackKey = null
        previousKey?.let { oldKey ->
            tracks[oldKey]?.let { old ->
                synchronized(old.lock) {
                    old.pendingCues.clear()
                    old.cues.clear()
                }
            }
        }
        configuredTargetLanguage = targetLanguage
    }

    /** Registers only the plugin-configured target track as a non-displayed capture source. */
    fun setTargetTrack(format: Format?, targetLanguage: String) {
        val key = format?.let(::trackKey)
        val previousKey = targetTrackKey
        if (previousKey != key) {
            previousKey?.let { oldKey ->
                tracks[oldKey]?.let { old ->
                    synchronized(old.lock) {
                        old.pendingCues.clear()
                        old.cues.clear()
                    }
                }
            }
        }
        targetTrackKey = key
        configuredTargetLanguage = if (key == null) "" else targetLanguage
        val sourceKey = selectedTrackKey
        val sourceTrackEntry = sourceKey?.let(tracks::get)
        Log.i(
            TAG,
            "target track registered: targetTrack=${format?.id ?: "none"} " +
                "targetMime=${format?.sampleMimeType ?: "none"} targetLanguage=${format?.language ?: "none"} " +
                "sourceTrack=${sourceKey?.substringAfterLast("|") ?: "none"} " +
                "sameAsSource=${key != null && key == sourceKey} " +
                "targetKeyReady=${key != null} sourceEntryReady=${sourceTrackEntry != null}",
        )
        if (key == selectedTrackKey) return

        val sourceEntry = sourceTrackEntry ?: return
        val sourceSnapshot = synchronized(sourceEntry.lock) {
            sourceEntry.cues.values.toList().also { cues ->
                cues.forEach { cue ->
                    sourceEntry.pendingCues["${cue.startTimeMs}|${cue.endTimeMs}|${cue.text}"] = cue
                }
            }
        }
        if (sourceSnapshot.isNotEmpty()) scheduleSnapshot()
    }

    /**
     * The whole-track Traditional decision live capture has locked for the
     * registered target track, if any. The Matroska prefetcher consults this
     * before voting on its own samples: live capture starts earlier and sees
     * the player's track metadata, so its decision is the shared one — the
     * two pipelines deciding independently could disagree, and the extraction
     * result replacing the live list then flipped displayed translations
     * between Simplified and Traditional.
     */
    fun lockedTargetTraditionalDecision(): Boolean? {
        val key = targetTrackKey ?: return null
        val entry = tracks[key] ?: return null
        return synchronized(entry.lock) { entry.traditionalDecision }
    }

    /** Coarse language family for the Traditional carry-over match. */
    private fun languageFamily(language: String?): String? {
        val normalized = language?.trim()?.lowercase()?.replace('_', '-') ?: return null
        if (normalized.isEmpty()) return null
        val base = normalized.substringBefore('-')
        return when (base) {
            "zh", "chi", "zho", "cmn", "yue", "chinese" -> "zh"
            else -> base
        }
    }

    /**
     * Source subtitles are always displayable. If a target track has actually been selected,
     * attach translations when matching cues are available; never hide the source while waiting.
     */
    private fun displayableCues(sourceCues: List<LearningSubtitleCue>): List<LearningSubtitleCue> =
        translationsFor(sourceCues, configuredTargetLanguage)

    /** Pairs source cues only with the one target track selected from the plugin configuration. */
    fun translationsFor(
        sourceCues: List<LearningSubtitleCue>,
        targetLanguage: String = configuredTargetLanguage,
    ): List<LearningSubtitleCue> {
        if (sourceCues.isEmpty() || targetLanguage.isBlank()) return sourceCues
        val targetKey = targetTrackKey ?: return sourceCues
        val targetEntry = tracks[targetKey] ?: return sourceCues
        val candidates = synchronized(targetEntry.lock) {
            targetEntry.cues.values.sortedBy { it.startTimeMs }
        }
        if (candidates.isEmpty()) return sourceCues

        // Pairing must be decided one-to-one over a neighborhood, not per cue in
        // isolation: the previous implementation let every source cue independently
        // claim its best-overlapping target, so one target cue (e.g. a name called
        // once) could be attached to two neighbouring source cues at once.
        // Reuse the strict one-to-one matcher (a target is handed out at most once)
        // over all captured source cues near this batch, so claims made for cues in
        // neighbouring batches stay consistent with this batch's decisions.
        val batchStartMs = sourceCues.minOf { it.startTimeMs }
        val batchEndMs = sourceCues.maxOf { it.endTimeMs }
        val poolStartMs = batchStartMs - NEIGHBORHOOD_MARGIN_MS
        val poolEndMs = batchEndMs + NEIGHBORHOOD_MARGIN_MS
        val sourceEntry = selectedTrackKey?.let(tracks::get)
        val capturedSources = sourceEntry?.let { entry ->
            synchronized(entry.lock) { entry.cues.values.toList() }
        }.orEmpty()
        val poolByKey = linkedMapOf<String, LearningSubtitleCue>()
        (capturedSources + sourceCues).forEach { cue ->
            if (cue.endTimeMs >= poolStartMs && cue.startTimeMs <= poolEndMs) {
                poolByKey["${cue.startTimeMs}|${cue.endTimeMs}|${cue.text}"] = cue
            }
        }
        val pool = poolByKey.values.sortedBy { it.startTimeMs }
        val nearbyTargets = candidates.filter { target ->
            target.endTimeMs >= poolStartMs - 1_500L && target.startTimeMs <= poolEndMs + 1_500L
        }
        if (pool.isEmpty() || nearbyTargets.isEmpty()) return sourceCues
        val pairs = pairSubtitleCuesOneToOne(pool, nearbyTargets)
        // A target cue spanning several source cues (two dialogue lines merged
        // into one target cue) is split at sentence boundaries so its later
        // sentences land on the later source cues instead of all piling onto
        // the first one.
        val translationBySourceKey = redistributeSpanningTargetCues(pairs, pool)
            .entries.associate { (source, text) ->
                "${source.startTimeMs}|${source.endTimeMs}|${source.text}" to text
            }
        return sourceCues.map { source ->
            if (!source.translationText.isNullOrBlank()) return@map source
            val translation = translationBySourceKey[
                "${source.startTimeMs}|${source.endTimeMs}|${source.text}"
            ].orEmpty()
            if (translation.isBlank()) source else source.copy(translationText = translation)
        }
    }

    private fun normalizeTrackLanguage(value: String): String? {
        val tag = value.trim().replace('_', '-').substringBefore('(').trim()
        if (tag.isBlank()) return null
        val primary = tag.substringBefore('-').lowercase()
        if (primary.length == 2) return primary
        if (primary.length == 3) return java.util.Locale.getAvailableLocales().firstOrNull {
            runCatching { it.isO3Language.equals(primary, true) }.getOrDefault(false)
        }?.language?.lowercase() ?: primary
        return java.util.Locale.getAvailableLocales().firstOrNull {
            it.language.isNotBlank() && it.getDisplayLanguage(java.util.Locale.ENGLISH).equals(tag, true)
        }?.language?.lowercase()
    }


    fun createParserFactory(
        playbackParserFactory: SubtitleParser.Factory = DefaultSubtitleParserFactory(),
        captureParserFactory: SubtitleParser.Factory = DefaultSubtitleParserFactory(),
    ): SubtitleParser.Factory {
        return object : SubtitleParser.Factory {
            override fun supportsFormat(format: Format): Boolean =
                playbackParserFactory.supportsFormat(format) ||
                    captureParserFactory.supportsFormat(format)

            override fun getCueReplacementBehavior(format: Format): Int =
                if (playbackParserFactory.supportsFormat(format)) {
                    playbackParserFactory.getCueReplacementBehavior(format)
                } else {
                    captureParserFactory.getCueReplacementBehavior(format)
                }

            override fun create(format: Format): SubtitleParser {
                val parserFactory = if (playbackParserFactory.supportsFormat(format)) {
                    playbackParserFactory
                } else {
                    captureParserFactory
                }
                return wrapParser(format = format, parser = parserFactory.create(format))
            }
        }
    }

    /** Registers track identity and forwards parsing unchanged; timestamps are captured downstream. */
    fun wrapParser(format: Format, parser: SubtitleParser): SubtitleParser {
        val key = trackKey(format)
        tracks.putIfAbsent(
            key,
            TrackCues(
                language = format.language?.takeIf { it.isNotBlank() },
                label = format.label?.toString()?.takeIf { it.isNotBlank() },
            ),
        )
        return object : SubtitleParser {
            override fun getCueReplacementBehavior(): Int = parser.cueReplacementBehavior

            override fun parse(
                data: ByteArray,
                offset: Int,
                length: Int,
                outputOptions: SubtitleParser.OutputOptions,
                output: Consumer<CuesWithTiming>,
            ) {
                val role = when {
                    selectedTrackKey == key -> "source"
                    targetTrackKey == key -> "target"
                    else -> "other"
                }
                if (parserSampleLogged.add(key)) {
                    Log.i(
                        TAG,
                        "subtitle parser sample received: track=${format.id} role=$role " +
                            "mime=${format.sampleMimeType} language=${format.language} label=${format.label}",
                    )
                }
                parser.parse(data, offset, length, outputOptions, output)
            }

            override fun reset() = parser.reset()
        }
    }

    /**
     * Feeds TextOutput-only source cues into the same timeline used by parser-captured target
     * cues. Their end time is inferred from visibility changes, then target-track arrival can
     * re-publish the same source interval with its matched translation.
     */
    fun captureLiveSourceCueGroup(texts: List<String>, positionMs: Long) {
        if (!PlayerSettingsRepository.uiState.value.englishLearningEnabled) return
        val key = selectedTrackKey ?: return
        val timeMs = positionMs.coerceAtLeast(0L)
        val visibleTexts = texts.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val entry = tracks[key] ?: return
        val changed = synchronized(entry.lock) {
            // Once timed parser cues arrive, do not mix estimated TextOutput times into this track.
            if (entry.parserCapturedCueCount > 0) return@synchronized false
            var updated = false
            val visibleSet = visibleTexts.toSet()
            activeLiveSourceCues.toMap().forEach { (text, activeCue) ->
                if (text !in visibleSet) {
                    val activeKey = "${activeCue.startTimeMs}|${activeCue.endTimeMs}|${activeCue.text}"
                    entry.cues.remove(activeKey)
                    entry.pendingCues.remove(activeKey)
                    entry.fallbackCueKeys.remove(activeKey)
                    val completed = activeCue.copy(endTimeMs = timeMs.coerceAtLeast(activeCue.startTimeMs + 1L))
                    val completedKey = "${completed.startTimeMs}|${completed.endTimeMs}|${completed.text}"
                    entry.cues[completedKey] = completed
                    entry.pendingCues[completedKey] = completed
                    entry.fallbackCueKeys.add(completedKey)
                    activeLiveSourceCues.remove(text)
                    updated = true
                }
            }
            visibleTexts.forEach { text ->
                val previous = activeLiveSourceCues[text]
                val startMs = previous?.startTimeMs ?: timeMs
                val next = LearningSubtitleCue(
                    startTimeMs = startMs,
                    endTimeMs = maxOf(timeMs + 1_500L, startMs + 1_500L),
                    text = text,
                )
                if (previous != next) {
                    if (previous != null) {
                        val previousKey = "${previous.startTimeMs}|${previous.endTimeMs}|${previous.text}"
                        entry.cues.remove(previousKey)
                        entry.pendingCues.remove(previousKey)
                        entry.fallbackCueKeys.remove(previousKey)
                    }
                    val nextKey = "${next.startTimeMs}|${next.endTimeMs}|${next.text}"
                    entry.cues[nextKey] = next
                    entry.pendingCues[nextKey] = next
                    entry.fallbackCueKeys.add(nextKey)
                    activeLiveSourceCues[text] = next
                    updated = true
                }
            }
            while (entry.cues.size > MAX_CUES_PER_TRACK) {
                val firstKey = entry.cues.keys.firstOrNull() ?: break
                entry.cues.remove(firstKey)
                entry.pendingCues.remove(firstKey)
            }
            updated
        }
        if (changed) {
            val snapshot = synchronized(entry.lock) { entry.cues.values.sortedBy { it.startTimeMs } }
            val ready = displayableCues(snapshot)
            if (ready.isNotEmpty()) PlayerLearningSubtitleState.updatePartial(ready)
        }
    }

    fun captureTranscodedSample(format: Format, parsed: CuesWithTiming) {
        capture(trackKey(format), parsed, format, timestampIsAbsolute = true)
    }

    private fun capture(
        key: String,
        parsed: CuesWithTiming,
        format: Format,
        timestampIsAbsolute: Boolean = false,
    ) {
        if (!PlayerSettingsRepository.uiState.value.englishLearningEnabled) return
        val isSourceTrack = selectedTrackKey == key
        val isTargetTrack = targetTrackKey == key
        if (!isSourceTrack && !isTargetTrack) return
        val parsedStartUs = parsed.startTimeUs
        val parsedEndUs = parsed.endTimeUs
        if (
            parsedStartUs == C.TIME_UNSET ||
            parsedEndUs == C.TIME_UNSET ||
            parsedEndUs <= parsedStartUs
        ) return

        // Transcoded cue samples already carry Media3's resolved absolute timestamps.
        // Never replace their sample time with the current playback head.
        val timestampBaseUs = if (timestampIsAbsolute) {
            0L
        } else if (format.subsampleOffsetUs == Format.OFFSET_SAMPLE_RELATIVE) {
            if (playbackPositionMsProvider == null) return
            playbackPositionSnapshotMs.get().coerceAtLeast(0L) * 1_000L
        } else {
            format.subsampleOffsetUs
        }
        val startUs = parsedStartUs + timestampBaseUs
        val endUs = parsedEndUs + timestampBaseUs
        if (endUs <= startUs) return

        // Parser timestamps and TextOutput presentation timestamps may use different time
        // bases. Log a small sample before converting parser times into learning cue times.
        val diagnosticCount = timingDiagnosticCounts
            .getOrPut(key) { AtomicInteger(0) }
            .incrementAndGet()
        if (diagnosticCount <= 8 || diagnosticCount % 500 == 0) {
            val playheadMs = if (playbackPositionMsProvider != null) playbackPositionSnapshotMs.get() else -1L
            Log.i(
                TAG,
                "cue timing role=${if (isTargetTrack) "target" else "source"} " +
                    "track=${format.id} sample=$diagnosticCount startUs=$startUs endUs=$endUs " +
                    "subsampleOffsetUs=${format.subsampleOffsetUs} " +
                    "playheadMs=$playheadMs startMs=${startUs / 1_000L} " +
                    "endMs=${endUs / 1_000L}",
            )
        }

        val texts = parsed.cues.mapNotNull(Cue::text)
            .map { it.toString().trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (texts.isEmpty()) return
        if (cueCaptureLogged.add(key)) {
            Log.i(
                TAG,
                "subtitle cues captured: role=${if (isTargetTrack) "target" else "source"} " +
                    "track=$key cueCount=${texts.size}",
            )
        }

        val startMs = startUs / 1_000L
        val endMs = endUs / 1_000L
        if (startMs < 0L || endMs <= startMs) return

        val entry = tracks.getOrPut(key) { TrackCues(language = null, label = null) }
        val capturedCues = texts.map { text ->
            LearningSubtitleCue(
                startTimeMs = startMs,
                endTimeMs = endMs,
                text = text,
            )
        }
        val cueAdded = synchronized(entry.lock) {
            val cuesToStore = if (isTargetTrack) {
                // Series carry-over: adopt this session's earlier Traditional
                // verdict for the same language family unless this track's own
                // metadata decides the script itself (an explicit Simplified
                // label still wins; a Traditional one converts anyway).
                if (entry.traditionalDecision == null &&
                    traditionalLockedLanguageFamily != null &&
                    traditionalLockedLanguageFamily == languageFamily(entry.language) &&
                    OpenCcSubtitleTextConverter.resolveTraditionalTrack(
                        samples = emptyList(),
                        trackLanguage = entry.language,
                        trackLabel = entry.label,
                    ) == null
                ) {
                    entry.traditionalDecision = true
                }
                // Judge the script once for the whole track instead of per cue:
                // per-cue detection missed Traditional cues containing no
                // Traditional-only character, leaving them unconverted.
                capturedCues.forEach { cue ->
                    entry.scriptSampleTexts += cue.text
                    entry.scriptSampleHanChars += cue.text.count { char ->
                        Character.UnicodeScript.of(char.code) == Character.UnicodeScript.HAN
                    }
                }
                if (entry.traditionalDecision == null &&
                    (entry.scriptSampleTexts.size >= 8 || entry.scriptSampleHanChars >= 120 ||
                        entry.scriptSampleTexts.size >= 40)
                ) {
                    entry.traditionalDecision = OpenCcSubtitleTextConverter.resolveTraditionalTrack(
                        samples = entry.scriptSampleTexts,
                        trackLanguage = entry.language,
                        trackLabel = entry.label,
                    )
                    if (entry.traditionalDecision == true) {
                        traditionalLockedLanguageFamily = languageFamily(entry.language)
                        // Convert cues stored before the decision was locked.
                        val rebuilt = LinkedHashMap<String, LearningSubtitleCue>()
                        entry.cues.values.forEach { stored ->
                            val converted = stored.copy(
                                text = OpenCcSubtitleTextConverter.toSimplified(stored.text),
                            )
                            rebuilt["${converted.startTimeMs}|${converted.endTimeMs}|${converted.text}"] = converted
                        }
                        entry.cues.clear()
                        entry.cues.putAll(rebuilt)
                    }
                    if (conversionDecisionLogged.add(key)) {
                        Log.i(
                            TAG,
                            "target subtitle script: language=${entry.language} label=${entry.label} " +
                                "traditionalDecision=${entry.traditionalDecision} " +
                                "samples=${entry.scriptSampleTexts.size}",
                        )
                    }
                }
                when (entry.traditionalDecision) {
                    true -> capturedCues.map { cue ->
                        cue.copy(text = OpenCcSubtitleTextConverter.toSimplified(cue.text))
                    }
                    false -> capturedCues
                    null -> capturedCues.map { cue ->
                        cue.copy(
                            text = OpenCcSubtitleTextConverter.toSimplifiedIfTraditional(
                                text = cue.text,
                                trackLanguage = entry.language,
                                trackLabel = entry.label,
                            ),
                        )
                    }
                }
            } else {
                capturedCues
            }
            val firstParserBatch = isSourceTrack && entry.parserCapturedCueCount == 0
            if (isSourceTrack) {
                entry.parserCapturedCueCount += capturedCues.size
            }
            var added = false
            cuesToStore.forEach { cue ->
                val cueKey = "${cue.startTimeMs}|${cue.endTimeMs}|${cue.text}"
                if (!entry.cues.containsKey(cueKey)) {
                    added = true
                    if (isSourceTrack) entry.pendingCues[cueKey] = cue
                }
                entry.cues[cueKey] = cue
            }
            if (firstParserBatch) activeLiveSourceCues.clear()
            if (isSourceTrack && entry.fallbackCueKeys.isNotEmpty()) {
                // Parser timing takes over gradually: retire an estimated
                // live-fallback record only once a parser-produced or
                // prefetched record covers its interval, and re-check on
                // every batch so later coverage retires what earlier batches
                // could not. Uncovered fallback records stay as placeholders:
                // a cue the viewer already saw must never vanish just
                // because parser coverage has not reached it yet.
                // Prefetched and parser-produced records are not touched.
                val authoritativeCues =
                    entry.cues.filterKeys { it !in entry.fallbackCueKeys }.values.toList()
                val retiredKeys = entry.fallbackCueKeys.filter { fallbackKey ->
                    val fallbackCue = entry.cues[fallbackKey] ?: return@filter true
                    val durationMs =
                        (fallbackCue.endTimeMs - fallbackCue.startTimeMs).coerceAtLeast(1L)
                    val thresholdMs = minOf(500L, durationMs * 2L / 5L)
                    authoritativeCues.any { other ->
                        minOf(fallbackCue.endTimeMs, other.endTimeMs) -
                            maxOf(fallbackCue.startTimeMs, other.startTimeMs) >= thresholdMs
                    }
                }
                retiredKeys.forEach { retiredKey ->
                    entry.cues.remove(retiredKey)
                    entry.pendingCues.remove(retiredKey)
                    entry.fallbackCueKeys.remove(retiredKey)
                }
            }
            while (entry.cues.size > MAX_CUES_PER_TRACK) {
                val firstKey = entry.cues.keys.firstOrNull() ?: break
                entry.cues.remove(firstKey)
                entry.pendingCues.remove(firstKey)
            }
            added
        }

        if (isTargetTrack) {
            // Target cues stay hidden. Re-publish only source cues in this time neighborhood
            // so a target sample arriving later can complete an already visible source cue.
            val sourceEntry = selectedTrackKey?.let(tracks::get)
            val affected = sourceEntry?.let { source ->
                synchronized(source.lock) {
                    source.cues.values.filter { sourceCue ->
                        sourceCue.endTimeMs >= startMs - 1_500L &&
                            sourceCue.startTimeMs <= endMs + 1_500L
                    }.also { matches ->
                        matches.forEach { cue ->
                            source.pendingCues["${cue.startTimeMs}|${cue.endTimeMs}|${cue.text}"] = cue
                        }
                    }
                }
            }.orEmpty()
            if (affected.isNotEmpty()) scheduleSnapshot()
        } else if (cueAdded) {
            scheduleSnapshot()
        }
    }

    private fun scheduleSnapshot() {
        if (selectedTrackKey == null || snapshotPending) return
        snapshotPending = true
        mainHandler.postDelayed(publishSelectedSnapshot, snapshotIntervalMs)
    }

    private fun trackKey(format: Format): String =
        activeSourceIdentity + "|" + (
            format.id?.takeIf { it.isNotBlank() }
                ?: listOf(
                    format.codecs?.takeIf { it.isNotBlank() } ?: format.sampleMimeType,
                    format.language,
                    format.label,
                ).joinToString("|")
        )
}

