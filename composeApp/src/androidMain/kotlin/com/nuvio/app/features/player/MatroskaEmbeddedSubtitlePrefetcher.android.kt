package com.nuvio.app.features.player

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Best-effort Matroska text subtitle prefetcher. Reads Tracks, Cues and the indexed Clusters
 * using bounded HTTP byte ranges; the media stream itself is never downloaded.
 */
internal object MatroskaEmbeddedSubtitlePrefetcher {
    private const val TAG = "MatroskaSubtitlePrefetch"
    private const val PROBE = 512 * 1024
    private const val TAIL = 16 * 1024 * 1024
    // Long films and high-bitrate video can have thousands of indexed clusters.
    // Keep generous safety budgets, but never silently treat a truncated scan as complete.
    private const val MAX_CLUSTER = 32 * 1024 * 1024
    private const val MAX_BYTES = 2L * 1024 * 1024 * 1024
    private const val MAX_REQUESTS = 40_100
    private const val EXTRACTION_TIMEOUT_MS = 900_000L
    private const val PRIORITY_BEFORE_MS = 5 * 1000L
    private const val PRIORITY_AFTER_MS = 60 * 1000L
    private const val PAIRING_LOOKBACK_MS = 5 * 1000L
    private const val PAIRING_LOOKAHEAD_MS = 2 * 1000L
    private const val PGS_CODEC_ID = "S_HDMV/PGS"
    private const val VOBSUB_CODEC_ID = "S_VOBSUB"
    private val client = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    data class LoadResult(
        val cues: List<LearningSubtitleCue>,
        val isComplete: Boolean,
    )

    suspend fun load(
        url: String,
        headers: Map<String, String>,
        selectedTrackNumber: Int?,
        targetTrackNumber: Int? = null,
        targetLanguage: String? = null,
        currentPositionMs: () -> Long,
        onPartialCues: (List<LearningSubtitleCue>, Boolean) -> Unit,
        // When set, a selected S_HDMV/PGS track is decoded into image cues whose PNG files are
        // written under this directory. Null keeps the historical text-only behaviour.
        pgsImageDirectory: File? = null,
        // Live capture's locked whole-track Traditional decision for the target
        // track, when it has one. Live capture starts earlier and sees the
        // player's track metadata, so its decision is authoritative: whenever
        // this returns non-null the prefetcher adopts it instead of voting on
        // its own samples. The two pipelines deciding independently could
        // disagree, and the extraction result replacing the live list then
        // flipped every translation between Simplified and Traditional.
        externalTraditionalDecision: (() -> Boolean?)? = null,
    ): LoadResult {
        val isHttp = url.startsWith("http://", true) || url.startsWith("https://", true)
        if (selectedTrackNumber == null || selectedTrackNumber <= 0 || !isHttp) {
            Log.w(TAG, "Skip extraction: invalid track or non-HTTP source")
            return LoadResult(emptyList(), false)
        }
        val startedAt = SystemClock.elapsedRealtime()
        Log.i(TAG, "Extraction started for track=" + selectedTrackNumber + ", targetTrack=" + targetTrackNumber)
        return withContext(Dispatchers.IO) {
            val result = withTimeoutOrNull(EXTRACTION_TIMEOUT_MS) {
                try {
                    val first = loadInternal(url, headers, selectedTrackNumber, targetTrackNumber, targetLanguage, currentPositionMs, onPartialCues, pgsImageDirectory, externalTraditionalDecision)
                    // Cold-start fallback: a first attempt right after install (or on a
                    // cold server connection) can fail a step outright and return nothing,
                    // while an immediate retry succeeds. Retry exactly once, and only on
                    // a total failure — a partial result keeps the historical behaviour.
                    if (first.cues.isEmpty() && !first.isComplete) {
                        Log.w(TAG, "Extraction returned no cues; retrying once")
                        val second = loadInternal(url, headers, selectedTrackNumber, targetTrackNumber, targetLanguage, currentPositionMs, onPartialCues, pgsImageDirectory, externalTraditionalDecision)
                        if (second.cues.isNotEmpty() || second.isComplete) second else first
                    } else {
                        first
                    }
                } catch (cancelled: CancellationException) {
                    Log.w(TAG, "Extraction cancelled")
                    throw cancelled
                } catch (error: Exception) {
                    Log.e(TAG, "Extraction exception: " + error.javaClass.simpleName + ": " + error.message, error)
                    LoadResult(emptyList(), false)
                }
            }
            if (result == null) {
                Log.e(TAG, "Extraction timed out")
            } else {
                Log.i(TAG, "Extraction finished: cues=" + result.cues.size + ", complete=" + result.isComplete + ", elapsedMs=" + (SystemClock.elapsedRealtime() - startedAt))
            }
            result ?: LoadResult(emptyList(), false)
        }
    }

    private suspend fun loadInternal(
        url: String,
        headers: Map<String, String>,
        selectedTrack: Int,
        targetTrack: Int?,
        targetLanguage: String?,
        currentPositionMs: () -> Long,
        onPartialCues: (List<LearningSubtitleCue>, Boolean) -> Unit,
        pgsImageDirectory: File? = null,
        externalTraditionalDecision: (() -> Boolean?)? = null,
    ): LoadResult {
        val budget = Budget()
        Log.d(TAG, "Step 1: requesting initial HTTP byte range")
        val initial = range(url, headers, 0L, PROBE, budget) ?: run {
            Log.w(TAG, "Failed at step 1: initial byte-range request returned no data")
            return LoadResult(emptyList(), false)
        }
        Log.d(TAG, "Initial range received; bytes=" + initial.size + ", totalLength=" + budget.totalLength)
        val segment = find(initial, ID_SEGMENT) ?: run {
            Log.w(TAG, "Failed at step 2: Matroska Segment not found")
            return LoadResult(emptyList(), false)
        }
        val segmentData = segment.data.toLong()
        val top = children(initial, segment.data, segment.end)
        Log.d(TAG, "Step 2: locating Matroska Tracks")
        val tracksElement = top.firstOrNull { it.id == ID_TRACKS }
            ?: seekElement(initial, top, ID_TRACKS, segmentData, url, headers, budget)
            ?: run {
                Log.w(TAG, "Failed at step 2: Tracks element not found")
                return LoadResult(emptyList(), false)
            }
        val tracksBytes = elementBytes(initial, tracksElement, url, headers, budget) ?: run {
            Log.w(TAG, "Failed at step 2: unable to read Tracks element")
            return LoadResult(emptyList(), false)
        }
        val trackNumbers = listOfNotNull(selectedTrack, targetTrack?.takeIf { it > 0 }).toSet()
        val trackInfos = parseTracks(tracksBytes, trackNumbers)
        Log.i(TAG, "Tracks parsed; requested=" + trackNumbers + ", matched=" + trackInfos.keys)
        val sourceTrackInfo = trackInfos[selectedTrack]
        // Additive PGS channel: a selected bitmap (S_HDMV/PGS) track has no text to extract, so
        // it runs through the dedicated image pipeline below instead of the text pipeline. The
        // text pipeline is only skipped when the selected track is PGS; every text selection
        // keeps the exact historical behaviour.
        val pgsTracks = if (sourceTrackInfo == null && pgsImageDirectory != null) {
            parsePgsTrackNumbers(tracksBytes, trackNumbers)
        } else {
            emptyMap()
        }
        val isPgsSource = selectedTrack in pgsTracks
        val pgsZlibCompressed = pgsTracks[selectedTrack] == true
        // Second image channel: a selected S_VOBSUB (DVD bitmap) track likewise has no
        // text; it joins the same image pipeline with its own decoder.
        val vobSubTracks = if (sourceTrackInfo == null && pgsImageDirectory != null) {
            parseVobSubTrackInfos(tracksBytes, trackNumbers)
        } else {
            emptyMap()
        }
        val isVobSubSource = selectedTrack in vobSubTracks
        val isImageSource = isPgsSource || isVobSubSource
        if (sourceTrackInfo == null && !isImageSource) {
            Log.w(TAG, "Failed at step 3: selected TrackNumber=" + selectedTrack + " is not a supported text track")
            return LoadResult(emptyList(), false)
        }
        if (isPgsSource) {
            Log.i(TAG, "Selected track=" + selectedTrack + " is a PGS bitmap track; using the image extraction channel")
        }
        if (isVobSubSource) {
            Log.i(TAG, "Selected track=" + selectedTrack + " is a VobSub bitmap track; using the image extraction channel")
        }
        val targetTrackInfo = targetTrack?.let(trackInfos::get)
        val scale = top.firstOrNull { it.id == ID_INFO }?.let {
            elementBytes(initial, it, url, headers, budget)?.let(::parseScale)
        } ?: DEFAULT_SCALE
        val cuesTop = top.firstOrNull { it.id == ID_CUES }
        val cuesElement = cuesTop ?: seekElement(initial, top, ID_CUES, segmentData, url, headers, budget)
        var cuesBytes = cuesElement?.let { elementBytes(initial, it, url, headers, budget) }
        if (cuesBytes == null) {
            val total = budget.totalLength ?: return LoadResult(emptyList(), false)
            val tailStart = (total - TAIL).coerceAtLeast(0L)
            val tail = range(url, headers, tailStart, minOf(TAIL.toLong(), total).toInt(), budget)
                ?: return LoadResult(emptyList(), false)
            val offset = findOffset(tail, ID_CUES) ?: return LoadResult(emptyList(), false)
            val e = readElement(tail, offset) ?: return LoadResult(emptyList(), false)
            if (e.end > tail.size) return LoadResult(emptyList(), false)
            cuesBytes = tail.copyOfRange(offset, e.end)
        }
        // Matroska Cues commonly index video/audio blocks rather than subtitle tracks.
        // Read every indexed Cluster, then filter actual subtitle blocks by TrackNumber
        // inside MatroskaSubtitleTextParser. Filtering CueTrack here can yield zero cues.
        // Keep the full scan, but always pick clusters around the live playback position first.
        // Re-evaluate the playback window between clusters so a seek immediately changes priority.
        val pendingPositions = parseCuePositions(cuesBytes)
            .distinctBy { it.second }
            .sortedBy { it.first }
            .toMutableList()
        Log.i(TAG, "Cues parsed; indexedClusters=" + pendingPositions.size)
        if (pendingPositions.isEmpty()) {
            Log.w(TAG, "Failed at step 4: Cues contain no usable Cluster positions")
            return LoadResult(emptyList(), false)
        }
        // PGS image channel state (unused unless isPgsSource): one decoder per extraction and
        // a deterministic per-source directory so repeat visits reuse the same PNG paths.
        val pgsDecoder = if (isPgsSource) PgsSubtitleDecoder() else null
        val vobSubDecoder = if (isVobSubSource) {
            VobSubSubtitleDecoder(VobSubIdx.parse(vobSubTracks[selectedTrack]?.idxText))
        } else {
            null
        }
        val pgsImageCues = mutableListOf<LearningSubtitleCue>()
        val pgsSessionDir = if (isImageSource && pgsImageDirectory != null) {
            File(pgsImageDirectory, pgsSessionKey(url, selectedTrack)).apply { mkdirs() }
        } else {
            null
        }
        // PGS step 2: when a text target track is configured alongside the bitmap source,
        // its cues are extracted from the same Clusters and paired onto the image cues with
        // the same one-to-one rules as the text pipeline (below). State stays inside the
        // PGS channel; image cues are identified by their PNG path.
        val pgsTargetCues = mutableListOf<LearningSubtitleCue>()
        val pgsConsumedTargetCues = mutableListOf<LearningSubtitleCue>()
        val pgsPairedImagePaths = mutableSetOf<String>()
        val pgsTranslations = mutableMapOf<String, String>()
        var pgsTargetTraditionalDecision: Boolean? = null
        // PGS step 2 (bitmap target): when the configured target track is itself PGS, it is
        // decoded with a second decoder and paired image-to-image by the same rules.
        val isPgsTarget = isImageSource && targetTrack != null &&
            targetTrack in pgsTracks && targetTrackInfo == null
        val isVobSubTarget = isImageSource && targetTrack != null &&
            targetTrack in vobSubTracks && targetTrackInfo == null
        val isImageTarget = isPgsTarget || isVobSubTarget
        val imageTargetZlibCompressed = when {
            isPgsTarget -> targetTrack?.let { pgsTracks[it] } == true
            isVobSubTarget -> vobSubTracks[targetTrack]?.zlibCompressed == true
            else -> false
        }
        val pgsTargetDecoder = if (isPgsTarget) PgsSubtitleDecoder() else null
        val vobSubTargetDecoder = if (isVobSubTarget) {
            VobSubSubtitleDecoder(VobSubIdx.parse(vobSubTracks[targetTrack]?.idxText))
        } else {
            null
        }
        val pgsTargetImageCues = mutableListOf<LearningSubtitleCue>()
        val pgsConsumedTargetImagePaths = mutableSetOf<String>()
        val pgsTranslationImages = mutableMapOf<String, LearningSubtitleCue>()
        val pgsTargetSessionDir = if (isImageTarget && pgsImageDirectory != null && targetTrack != null) {
            File(pgsImageDirectory, pgsSessionKey(url, targetTrack)).apply { mkdirs() }
        } else {
            null
        }
        val allSourceCues = mutableListOf<LearningSubtitleCue>()
        val allTargetCues = mutableListOf<LearningSubtitleCue>()
        // Keep both tracks across Cluster boundaries and publish as soon as a counterpart arrives.
        // A source cue and a target cue can each participate in at most one emitted pair.
        // Keep the actual intervals so slightly shifted duplicate Cluster reads remain recognized.
        val emittedSourceCues = mutableListOf<LearningSubtitleCue>()
        val consumedTargetCues = mutableListOf<LearningSubtitleCue>()
        // Whole-track Traditional decision for the target track, resolved from
        // accumulated cue texts (see OpenCcSubtitleTextConverter).
        var targetTraditionalDecision: Boolean? = null
        var complete = true
        while (pendingPositions.isNotEmpty()) {
            if (budget.requests >= MAX_REQUESTS || budget.bytes >= MAX_BYTES) {
                complete = false
                break
            }

            val playbackPosition = withContext(Dispatchers.Main.immediate) {
                currentPositionMs().coerceAtLeast(0L)
            }
            val windowStart = (playbackPosition - PRIORITY_BEFORE_MS).coerceAtLeast(0L)
            val windowEnd = playbackPosition + PRIORITY_AFTER_MS
            val priorityIndex = pendingPositions.indexOfFirst { (cueTime, _) ->
                val cueTimeMs = ticksToMs(cueTime, scale)
                cueTimeMs in windowStart..windowEnd
            }
            val isPlaybackPriorityCluster = priorityIndex >= 0
            val selectedIndex = if (isPlaybackPriorityCluster) priorityIndex else 0
            val (_, clusterPosition) = pendingPositions.removeAt(selectedIndex)

            val absolute = segmentData + clusterPosition
            val header = range(url, headers, absolute, 64, budget)
            if (header == null) {
                complete = false
                continue
            }
            val clusterHeader = readElement(header, 0)
            if (clusterHeader == null || clusterHeader.id != ID_CLUSTER ||
                clusterHeader.size <= 0 || clusterHeader.size > MAX_CLUSTER
            ) {
                complete = false
                continue
            }
            val totalSize = clusterHeader.headerSize + clusterHeader.size
            if (totalSize > budget.remainingBytes() || budget.requests >= MAX_REQUESTS) {
                complete = false
                break
            }
            val cluster = range(url, headers, absolute, totalSize, budget)
            if (cluster == null || cluster.size < totalSize) {
                complete = false
                continue
            }
            // PGS image channel: decode this Cluster's bitmap displays and publish them as
            // image cues. The text pipeline below is left untouched and is skipped only for a
            // PGS selection; a configured text target track is paired onto the image cues
            // inside this branch (step 2).
            if (isImageSource && (pgsDecoder != null || vobSubDecoder != null) && pgsSessionDir != null) {
                val imageBlocks = MatroskaPgsBlockReader.parseCluster(
                    cluster,
                    selectedTrack,
                    scale,
                    if (isPgsSource) pgsZlibCompressed else vobSubTracks[selectedTrack]?.zlibCompressed == true,
                )
                val decoded = when {
                    pgsDecoder != null -> imageBlocks.flatMap { block -> pgsDecoder.addBlock(block) }
                    vobSubDecoder != null -> imageBlocks.flatMap { block -> vobSubDecoder.addBlock(block) }
                    else -> emptyList()
                }
                val batch = writePgsImageCues(decoded, pgsSessionDir)
                if (batch.isNotEmpty()) {
                    pgsImageCues += batch
                    withContext(Dispatchers.Main.immediate) {
                        onPartialCues(batch, isPlaybackPriorityCluster)
                    }
                }
                // PGS step 2: pair a configured text target track onto the image cues,
                // mirroring the text pipeline's accumulation, whole-track Traditional
                // decision, settle window and one-to-one pairing.
                if (targetTrack != null && targetTrackInfo != null) {
                    val parsedTarget = MatroskaSubtitleTextParser.parseCluster(
                        cluster,
                        listOf(targetTrackInfo),
                        scale,
                    )
                    val newTargetCues = parsedTarget[targetTrack].orEmpty().map { cue ->
                        LearningSubtitleCue(
                            cue.startTimeMs,
                            cue.endTimeMs,
                            if (pgsTargetTraditionalDecision == true) {
                                OpenCcSubtitleTextConverter.toSimplified(cue.text)
                            } else {
                                cue.text
                            },
                        )
                    }
                    pgsTargetCues += newTargetCues
                    if (pgsTargetTraditionalDecision == null && pgsTargetCues.isNotEmpty()) {
                        val resolved = externalTraditionalDecision?.invoke()
                            ?: OpenCcSubtitleTextConverter.resolveTraditionalTrack(
                                samples = pgsTargetCues.take(80).map { it.text },
                                trackLanguage = targetTrackInfo.language,
                                trackLabel = targetTrackInfo.label,
                            )
                        if (resolved != null) {
                            pgsTargetTraditionalDecision = resolved
                            if (resolved) {
                                val convertedTargets = pgsTargetCues.map { cue ->
                                    cue.copy(text = OpenCcSubtitleTextConverter.toSimplified(cue.text))
                                }
                                pgsTargetCues.clear()
                                pgsTargetCues += convertedTargets
                                val convertedConsumed = pgsConsumedTargetCues.map { cue ->
                                    cue.copy(text = OpenCcSubtitleTextConverter.toSimplified(cue.text))
                                }
                                pgsConsumedTargetCues.clear()
                                pgsConsumedTargetCues += convertedConsumed
                            }
                        }
                    }
                    val availableImages = pgsImageCues.filterNot { it.imagePath in pgsPairedImagePaths }
                    val availableTargets = deduplicateOverlappingCues(pgsTargetCues).filterNot { target ->
                        pgsConsumedTargetCues.any { consumed -> sameSubtitleCue(consumed, target) }
                    }
                    val readyPairs = pairSubtitleCuesOneToOne(
                        availableImages,
                        availableTargets,
                        allowNearestFallback = false,
                    ).filter { pair ->
                        val settleStartMs = (minOf(pair.sourceCue.startTimeMs, pair.targetCue.startTimeMs) -
                            PAIRING_LOOKBACK_MS).coerceAtLeast(0L)
                        val settleEndMs = maxOf(pair.sourceCue.endTimeMs, pair.targetCue.endTimeMs) +
                            PAIRING_LOOKAHEAD_MS
                        pendingPositions.none { (cueTime, _) ->
                            val pendingTimeMs = ticksToMs(cueTime, scale)
                            pendingTimeMs in settleStartMs..settleEndMs
                        }
                    }
                    if (readyPairs.isNotEmpty()) {
                        val translated = readyPairs.map { pair ->
                            val path = pair.sourceCue.imagePath
                            if (path != null) {
                                pgsPairedImagePaths += path
                                pgsTranslations[path] = pair.targetCue.text.trim()
                            }
                            pgsConsumedTargetCues += pair.targetCue
                            pair.sourceCue.copy(translationText = pair.targetCue.text.trim())
                        }
                        withContext(Dispatchers.Main.immediate) {
                            onPartialCues(translated, isPlaybackPriorityCluster)
                        }
                    }
                }
                // PGS step 2 (bitmap target): decode the target bitmap track from the same
                // Cluster and pair image-to-image. Unlike the text pipeline, pairs are
                // published as soon as both bitmaps are decoded: both tracks live in the
                // same Clusters, so the counterpart is already here or arrives with the
                // next Cluster, and the settle window only made the Chinese trail minutes
                // behind the English (which is published immediately above).
                if (isImageTarget && (pgsTargetDecoder != null || vobSubTargetDecoder != null) && pgsTargetSessionDir != null && targetTrack != null) {
                    val targetBlocks = MatroskaPgsBlockReader.parseCluster(
                        cluster,
                        targetTrack,
                        scale,
                        imageTargetZlibCompressed,
                    )
                    val targetDecoded = when {
                        pgsTargetDecoder != null -> targetBlocks.flatMap { block -> pgsTargetDecoder.addBlock(block) }
                        vobSubTargetDecoder != null -> targetBlocks.flatMap { block -> vobSubTargetDecoder.addBlock(block) }
                        else -> emptyList()
                    }
                    val targetBatch = writePgsImageCues(targetDecoded, pgsTargetSessionDir)
                    if (targetBatch.isNotEmpty()) {
                        pgsTargetImageCues += targetBatch
                    }
                    val availableImages = pgsImageCues.filterNot { it.imagePath in pgsPairedImagePaths }
                    val availableTargets = deduplicateOverlappingCues(pgsTargetImageCues)
                        .filterNot { it.imagePath in pgsConsumedTargetImagePaths }
                    val readyPairs = pairSubtitleCuesOneToOne(
                        availableImages,
                        availableTargets,
                        allowNearestFallback = false,
                    )
                    if (readyPairs.isNotEmpty()) {
                        val translated = readyPairs.map { pair ->
                            val sourcePath = pair.sourceCue.imagePath
                            val targetPath = pair.targetCue.imagePath
                            if (sourcePath != null) {
                                pgsPairedImagePaths += sourcePath
                                pgsTranslationImages[sourcePath] = pair.targetCue
                            }
                            if (targetPath != null) {
                                pgsConsumedTargetImagePaths += targetPath
                            }
                            pair.sourceCue.withTranslationImage(pair.targetCue)
                        }
                        withContext(Dispatchers.Main.immediate) {
                            onPartialCues(translated, isPlaybackPriorityCluster)
                        }
                    }
                }
                continue
            }
            // One Cluster HTTP range serves both configured language tracks.
            val parsedTracks = MatroskaSubtitleTextParser.parseCluster(
                cluster,
                listOfNotNull(sourceTrackInfo, targetTrackInfo),
                scale,
            )
            val sourceCues = parsedTracks[selectedTrack].orEmpty()
                .map { LearningSubtitleCue(it.startTimeMs, it.endTimeMs, it.text) }
            val targetCues = targetTrack?.let { number ->
                parsedTracks[number].orEmpty().map { cue ->
                    LearningSubtitleCue(
                        cue.startTimeMs,
                        cue.endTimeMs,
                        // Raw until the whole-track decision locks; a locked
                        // Traditional decision converts at ingestion, and cues
                        // ingested earlier are converted retroactively below.
                        if (targetTraditionalDecision == true) {
                            OpenCcSubtitleTextConverter.toSimplified(cue.text)
                        } else {
                            cue.text
                        },
                    )
                }
            }.orEmpty()
            allSourceCues += sourceCues
            allTargetCues += targetCues
            if (targetTraditionalDecision == null && allTargetCues.isNotEmpty()) {
                val resolved = externalTraditionalDecision?.invoke()
                    ?: OpenCcSubtitleTextConverter.resolveTraditionalTrack(
                        samples = allTargetCues.take(80).map { it.text },
                        trackLanguage = targetTrackInfo?.language,
                        trackLabel = targetTrackInfo?.label,
                    )
                if (resolved != null) {
                    targetTraditionalDecision = resolved
                    if (resolved) {
                        val convertedTargets = allTargetCues.map { cue ->
                            cue.copy(text = OpenCcSubtitleTextConverter.toSimplified(cue.text))
                        }
                        allTargetCues.clear()
                        allTargetCues += convertedTargets
                        // Keep consumed-cue identity (text + interval) consistent.
                        val convertedConsumed = consumedTargetCues.map { cue ->
                            cue.copy(text = OpenCcSubtitleTextConverter.toSimplified(cue.text))
                        }
                        consumedTargetCues.clear()
                        consumedTargetCues += convertedConsumed
                    }
                }
            }

            // Source-only extraction has no target cues to pair, but the selected subtitle
            // still needs to populate the learning list incrementally.
            if (targetTrackInfo == null && sourceCues.isNotEmpty()) {
                val sourceBatch = deduplicateOverlappingCues(sourceCues)
                withContext(Dispatchers.Main.immediate) {
                    onPartialCues(sourceBatch, isPlaybackPriorityCluster)
                }
            }

            // Re-evaluate the accumulated tracks together. Pairing only the newly decoded
            // side allowed one target cue to be reused by several source cues.
            val availableSources = deduplicateOverlappingCues(allSourceCues).filterNot { source ->
                emittedSourceCues.any { emitted -> sameSubtitleCue(emitted, source) }
            }
            val availableTargets = deduplicateOverlappingCues(allTargetCues).filterNot { target ->
                consumedTargetCues.any { consumed -> sameSubtitleCue(consumed, target) }
            }
            val ready = pairSubtitleCuesOneToOne(
                availableSources,
                availableTargets,
                allowNearestFallback = false,
            ).filter { pair ->
                // Do not finalize a match while a nearby indexed Cluster is still unread.
                // This matters because playback-priority extraction intentionally jumps ahead.
                val settleStartMs = (minOf(pair.sourceCue.startTimeMs, pair.targetCue.startTimeMs) -
                    PAIRING_LOOKBACK_MS).coerceAtLeast(0L)
                val settleEndMs = maxOf(pair.sourceCue.endTimeMs, pair.targetCue.endTimeMs) +
                    PAIRING_LOOKAHEAD_MS
                pendingPositions.none { (cueTime, _) ->
                    val pendingTimeMs = ticksToMs(cueTime, scale)
                    pendingTimeMs in settleStartMs..settleEndMs
                }
            }.map { pair ->
                emittedSourceCues += pair.sourceCue
                consumedTargetCues += pair.targetCue
                pair.sourceCue.copy(translationText = pair.targetCue.text.trim())
            }
            if (ready.isNotEmpty()) {
                withContext(Dispatchers.Main.immediate) { onPartialCues(ready, isPlaybackPriorityCluster) }
            }
        }
        // PGS image channel result: flush the decoder's final display and return the image
        // cues. Overlapping Cluster indexes can feed the same display twice, so collapse by
        // start time (identical displays also share one PNG path).
        if (isImageSource && (pgsDecoder != null || vobSubDecoder != null) && pgsSessionDir != null) {
            // Only the PGS decoder is stateful across blocks and can hold a final
            // unflushed display; a VobSub packet is a complete display on its own.
            val tail = if (pgsDecoder != null) {
                writePgsImageCues(pgsDecoder.finish(), pgsSessionDir)
            } else {
                emptyList()
            }
            if (tail.isNotEmpty()) {
                pgsImageCues += tail
                withContext(Dispatchers.Main.immediate) { onPartialCues(tail, false) }
            }
            // PGS step 2 final pass: pair whatever is left (same as the text pipeline's
            // final pass, nearest fallback allowed) and attach the translations.
            if (targetTrack != null && targetTrackInfo != null && pgsTargetCues.isNotEmpty()) {
                if (pgsTargetTraditionalDecision == null) {
                    // Adopt live capture's locked decision first, like the
                    // text pipeline; per-cue guessing is the last resort.
                    val external = externalTraditionalDecision?.invoke()
                    if (external != null) {
                        pgsTargetTraditionalDecision = external
                        if (external) {
                            val convertedTargets = pgsTargetCues.map { cue ->
                                cue.copy(text = OpenCcSubtitleTextConverter.toSimplified(cue.text))
                            }
                            pgsTargetCues.clear()
                            pgsTargetCues += convertedTargets
                            val convertedConsumed = pgsConsumedTargetCues.map { cue ->
                                cue.copy(text = OpenCcSubtitleTextConverter.toSimplified(cue.text))
                            }
                            pgsConsumedTargetCues.clear()
                            pgsConsumedTargetCues += convertedConsumed
                        }
                    }
                }
                if (pgsTargetTraditionalDecision == null) {
                    val fallback = pgsTargetCues.map { cue ->
                        cue.copy(
                            text = OpenCcSubtitleTextConverter.toSimplifiedIfTraditional(
                                text = cue.text,
                                trackLanguage = targetTrackInfo.language,
                                trackLabel = targetTrackInfo.label,
                            ),
                        )
                    }
                    pgsTargetCues.clear()
                    pgsTargetCues += fallback
                }
                val remainingImages = pgsImageCues.filterNot { it.imagePath in pgsPairedImagePaths }
                val remainingTargets = deduplicateOverlappingCues(pgsTargetCues).filterNot { target ->
                    pgsConsumedTargetCues.any { consumed -> sameSubtitleCue(consumed, target) }
                }
                val finalPairs = pairSubtitleCuesOneToOne(remainingImages, remainingTargets)
                if (finalPairs.isNotEmpty()) {
                    val translated = finalPairs.map { pair ->
                        val path = pair.sourceCue.imagePath
                        if (path != null) {
                            pgsPairedImagePaths += path
                            pgsTranslations[path] = pair.targetCue.text.trim()
                        }
                        pgsConsumedTargetCues += pair.targetCue
                        pair.sourceCue.copy(translationText = pair.targetCue.text.trim())
                    }
                    withContext(Dispatchers.Main.immediate) { onPartialCues(translated, false) }
                }
            }
            // PGS step 2 (bitmap target) final pass: flush the target decoder and pair
            // whatever is left, nearest fallback allowed like the other final passes.
            if (isImageTarget && (pgsTargetDecoder != null || vobSubTargetDecoder != null) && pgsTargetSessionDir != null) {
                val targetTail = if (pgsTargetDecoder != null) {
                    writePgsImageCues(pgsTargetDecoder.finish(), pgsTargetSessionDir)
                } else {
                    emptyList()
                }
                if (targetTail.isNotEmpty()) {
                    pgsTargetImageCues += targetTail
                }
                val remainingImages = pgsImageCues.filterNot { it.imagePath in pgsPairedImagePaths }
                val remainingTargets = deduplicateOverlappingCues(pgsTargetImageCues)
                    .filterNot { it.imagePath in pgsConsumedTargetImagePaths }
                val finalPairs = pairSubtitleCuesOneToOne(remainingImages, remainingTargets)
                if (finalPairs.isNotEmpty()) {
                    val translated = finalPairs.map { pair ->
                        val sourcePath = pair.sourceCue.imagePath
                        val targetPath = pair.targetCue.imagePath
                        if (sourcePath != null) {
                            pgsPairedImagePaths += sourcePath
                            pgsTranslationImages[sourcePath] = pair.targetCue
                        }
                        if (targetPath != null) {
                            pgsConsumedTargetImagePaths += targetPath
                        }
                        pair.sourceCue.withTranslationImage(pair.targetCue)
                    }
                    withContext(Dispatchers.Main.immediate) { onPartialCues(translated, false) }
                }
            }
            val uniquePgsCues = pgsImageCues
                .distinctBy { it.startTimeMs }
                .sortedBy { it.startTimeMs }
                .map { cue ->
                    var result = cue
                    val translation = cue.imagePath?.let { pgsTranslations[it] }
                    if (translation != null && result.translationText == null) {
                        result = result.copy(translationText = translation)
                    }
                    val translationImage = cue.imagePath?.let { pgsTranslationImages[it] }
                    if (translationImage != null && result.translationImagePath == null) {
                        result = result.withTranslationImage(translationImage)
                    }
                    result
                }
            Log.i(TAG, "Image extraction finished: imageCues=" + uniquePgsCues.size + ", complete=" + complete)
            return LoadResult(cues = uniquePgsCues, isComplete = complete)
        }
        // The same cue can be exposed by neighboring/overlapping Cluster indexes with
        // slightly shifted timestamps. Collapse only same-text cues whose intervals overlap
        // and whose start times are close; repeated dialogue at a later time stays separate.
        if (targetTraditionalDecision == null && allTargetCues.isNotEmpty()) {
            // Last chance to adopt live capture's locked decision before
            // falling back to per-cue guesses below.
            val external = externalTraditionalDecision?.invoke()
            if (external != null) {
                targetTraditionalDecision = external
                if (external) {
                    val convertedTargets = allTargetCues.map { cue ->
                        cue.copy(text = OpenCcSubtitleTextConverter.toSimplified(cue.text))
                    }
                    allTargetCues.clear()
                    allTargetCues += convertedTargets
                    val convertedConsumed = consumedTargetCues.map { cue ->
                        cue.copy(text = OpenCcSubtitleTextConverter.toSimplified(cue.text))
                    }
                    consumedTargetCues.clear()
                    consumedTargetCues += convertedConsumed
                }
            }
        }
        if (targetTraditionalDecision == null && allTargetCues.isNotEmpty()) {
            val fallback = allTargetCues.map { cue ->
                cue.copy(
                    text = OpenCcSubtitleTextConverter.toSimplifiedIfTraditional(
                        text = cue.text,
                        trackLanguage = targetTrackInfo?.language,
                        trackLabel = targetTrackInfo?.label,
                    ),
                )
            }
            allTargetCues.clear()
            allTargetCues += fallback
        }
        val uniqueSourceCues = deduplicateOverlappingCues(allSourceCues)
        val uniqueTargetCues = deduplicateOverlappingCues(allTargetCues)
        // Same recipe as the manual merge: retime the target track onto
        // the source track's timeline with the official AutoSync retimer,
        // then pair in order. The previous whole-list overlap-greedy pass
        // could hand a target cue to a neighbouring source on
        // independently timed tracks and leave a run of sources unpaired
        // (their live-capture pairings are discarded at this point, so
        // the misses were visible as missing second lines).
        val alignedTargetCues = alignManualMergeTargetToSource(uniqueSourceCues, uniqueTargetCues)
        val pairedResult = pairLearningSubtitlesWithTarget(uniqueSourceCues, alignedTargetCues)
        return LoadResult(
            cues = pairedResult.sortedBy { it.startTimeMs },
            isComplete = complete,
        )
    }

    private fun deduplicateOverlappingCues(cues: List<LearningSubtitleCue>): List<LearningSubtitleCue> =
        mergeLearningSubtitleCueLists(cues)

    private fun sameSubtitleCue(first: LearningSubtitleCue, second: LearningSubtitleCue): Boolean =
        first.text == second.text &&
            minOf(first.endTimeMs, second.endTimeMs) > maxOf(first.startTimeMs, second.startTimeMs)

    private fun parseTracks(
        bytes: ByteArray,
        wanted: Set<Int>,
    ): Map<Int, MatroskaSubtitleTextParser.Track> {
        val root = readElement(bytes, 0) ?: return emptyMap()
        if (root.id != ID_TRACKS) return emptyMap()
        val result = linkedMapOf<Int, MatroskaSubtitleTextParser.Track>()
        for (entry in children(bytes, root.data, root.end).filter { it.id == ID_TRACK_ENTRY }) {
            var number = 0
            var type = 0L
            var codec = ""
            var codecPrivateText = ""
            var language: String? = null
            var label: String? = null
            for (child in children(bytes, entry.data, entry.end)) {
                when (child.id) {
                    ID_TRACK_NUMBER -> number = unsigned(bytes, child).toInt()
                    ID_TRACK_TYPE -> type = unsigned(bytes, child)
                    ID_CODEC_ID -> codec = utf8(bytes, child)
                    ID_CODEC_PRIVATE -> codecPrivateText = utf8(bytes, child)
                    ID_TRACK_LANGUAGE_IETF -> language = utf8(bytes, child)
                    ID_TRACK_LANGUAGE -> if (language.isNullOrBlank()) language = utf8(bytes, child)
                    ID_TRACK_NAME -> label = utf8(bytes, child)
                }
            }
            if (number in wanted && type == 0x11L && codec in setOf("S_TEXT/UTF8", "S_TEXT/ASS", "S_TEXT/SSA")) {
                val format = codecPrivateText.lineSequence().firstOrNull { it.trim().startsWith("Format:", true) }
                    ?.substringAfter(':')?.split(',')?.map(String::trim).orEmpty()
                result[number] = MatroskaSubtitleTextParser.Track(
                    number = number,
                    codecId = codec,
                    codecPrivate = codecPrivateText,
                    assFormat = format,
                    language = language,
                    label = label,
                )
            }
        }
        return result
    }

    /** Tracks among [wanted] whose codec is S_HDMV/PGS (bitmap subtitles), mapped to whether
     * the track declares Matroska zlib content compression. Kept separate from [parseTracks],
     * which intentionally only ever describes text tracks. */
    private fun parsePgsTrackNumbers(
        bytes: ByteArray,
        wanted: Set<Int>,
    ): Map<Int, Boolean> {
        val root = readElement(bytes, 0) ?: return emptyMap()
        if (root.id != ID_TRACKS) return emptyMap()
        val result = mutableMapOf<Int, Boolean>()
        for (entry in children(bytes, root.data, root.end).filter { it.id == ID_TRACK_ENTRY }) {
            var number = 0
            var type = 0L
            var codec = ""
            var zlibCompressed = false
            for (child in children(bytes, entry.data, entry.end)) {
                when (child.id) {
                    ID_TRACK_NUMBER -> number = unsigned(bytes, child).toInt()
                    ID_TRACK_TYPE -> type = unsigned(bytes, child)
                    ID_CODEC_ID -> codec = utf8(bytes, child)
                    ID_CONTENT_ENCODINGS -> zlibCompressed = hasZlibContentCompression(bytes, child)
                }
            }
            if (number in wanted && type == 0x11L && codec == PGS_CODEC_ID) {
                result[number] = zlibCompressed
            }
        }
        return result
    }

    /** Tracks among [wanted] whose codec is S_VOBSUB, with their CodecPrivate (.idx text,
     * which carries the palette and frame size) and zlib-compression flag. Kept separate
     * from [parseTracks] for the same reason as [parsePgsTrackNumbers]. */
    private fun parseVobSubTrackInfos(
        bytes: ByteArray,
        wanted: Set<Int>,
    ): Map<Int, VobSubTrackInfo> {
        val root = readElement(bytes, 0) ?: return emptyMap()
        if (root.id != ID_TRACKS) return emptyMap()
        val result = mutableMapOf<Int, VobSubTrackInfo>()
        for (entry in children(bytes, root.data, root.end).filter { it.id == ID_TRACK_ENTRY }) {
            var number = 0
            var type = 0L
            var codec = ""
            var codecPrivateText: String? = null
            var zlibCompressed = false
            for (child in children(bytes, entry.data, entry.end)) {
                when (child.id) {
                    ID_TRACK_NUMBER -> number = unsigned(bytes, child).toInt()
                    ID_TRACK_TYPE -> type = unsigned(bytes, child)
                    ID_CODEC_ID -> codec = utf8(bytes, child)
                    ID_CODEC_PRIVATE -> codecPrivateText = utf8(bytes, child)
                    ID_CONTENT_ENCODINGS -> zlibCompressed = hasZlibContentCompression(bytes, child)
                }
            }
            if (number in wanted && type == 0x11L && codec == VOBSUB_CODEC_ID) {
                result[number] = VobSubTrackInfo(codecPrivateText, zlibCompressed)
            }
        }
        return result
    }

    /** True when a ContentEncodings element declares compression (the default encoding type)
     * with algorithm 0 (zlib) applied to block data (scope bit 0, the default scope). The
     * algorithm element itself defaults to 0 when absent — muxers may write an empty
     * ContentCompression element that still means zlib. */
    private fun hasZlibContentCompression(bytes: ByteArray, encodings: Element): Boolean {
        for (encoding in children(bytes, encodings.data, encodings.end).filter { it.id == ID_CONTENT_ENCODING }) {
            var encodingType = 0L
            var scope = 1L
            var hasCompression = false
            var compAlgo = 0L
            for (part in children(bytes, encoding.data, encoding.end)) {
                when (part.id) {
                    ID_CONTENT_ENCODING_TYPE -> encodingType = unsigned(bytes, part)
                    ID_CONTENT_ENCODING_SCOPE -> scope = unsigned(bytes, part)
                    ID_CONTENT_COMPRESSION -> {
                        hasCompression = true
                        children(bytes, part.data, part.end)
                            .firstOrNull { it.id == ID_CONTENT_COMP_ALGO }
                            ?.let { compAlgo = unsigned(bytes, it) }
                    }
                }
            }
            if (hasCompression && encodingType == 0L && (scope and 1L) != 0L && compAlgo == 0L) return true
        }
        return false
    }

    /** Attaches a paired bitmap translation (PGS target track) to an image cue. */
    private fun LearningSubtitleCue.withTranslationImage(
        target: LearningSubtitleCue,
    ): LearningSubtitleCue = copy(
        translationImagePath = target.imagePath,
        translationImageWidthPx = target.imageWidthPx,
        translationImageHeightPx = target.imageHeightPx,
        translationImageCanvasWidthPx = target.imageCanvasWidthPx,
    )

    /** Writes decoded PGS bitmaps as PNG files and wraps them as image learning cues. */
    private fun writePgsImageCues(
        decoded: List<PgsDecodedCue>,
        directory: File,
    ): List<LearningSubtitleCue> {
        if (decoded.isEmpty()) return emptyList()
        return decoded.mapNotNull { cue ->
            val file = File(directory, "cue_" + cue.startTimeMs + ".png")
            val bitmapWidth = cue.bitmap.width
            val bitmapHeight = cue.bitmap.height
            val written = runCatching {
                FileOutputStream(file).use { output ->
                    cue.bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)
                }
            }.isSuccess && file.length() > 0L
            cue.bitmap.recycle()
            if (!written) {
                null
            } else {
                LearningSubtitleCue(
                    startTimeMs = cue.startTimeMs,
                    endTimeMs = cue.endTimeMs,
                    text = "",
                    imagePath = "file://" + file.absolutePath,
                    imageWidthPx = bitmapWidth,
                    imageHeightPx = bitmapHeight,
                    imageCanvasWidthPx = cue.canvasWidthPx,
                )
            }
        }
    }

    private fun pgsSessionKey(url: String, trackNumber: Int): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest((url + "|" + trackNumber).toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(24)
    }

    private fun parseCuePositions(bytes: ByteArray): List<Pair<Long, Long>> {
        val root = readElement(bytes, 0) ?: return emptyList()
        if (root.id != ID_CUES) return emptyList()
        val result = mutableListOf<Pair<Long, Long>>()
        children(bytes, root.data, root.end).filter { it.id == ID_CUE_POINT }.forEach { point ->
            val pointChildren = children(bytes, point.data, point.end)
            val time = pointChildren.firstOrNull { it.id == ID_CUE_TIME }?.let { unsigned(bytes, it) } ?: return@forEach
            // CueTrack often points to the video track, not the subtitle track. The actual
            // selected subtitle TrackNumber is filtered while decoding each Cluster's Blocks.
            pointChildren.filter { it.id == ID_CUE_TRACK_POSITIONS }.forEach { pos ->
                val p = children(bytes, pos.data, pos.end)
                val cluster = p.firstOrNull { it.id == ID_CUE_CLUSTER_POSITION }?.let { unsigned(bytes, it) }
                if (cluster != null) result += time to cluster
            }
        }
        return result
    }

    private suspend fun seekElement(
        bytes: ByteArray, top: List<Element>, wanted: Long, segmentData: Long,
        url: String, headers: Map<String, String>, budget: Budget,
    ): Element? {
        val seekHead = top.firstOrNull { it.id == ID_SEEK_HEAD } ?: return null
        val raw = elementBytes(bytes, seekHead, url, headers, budget) ?: return null
        val root = readElement(raw, 0) ?: return null
        for (seek in children(raw, root.data, root.end).filter { it.id == ID_SEEK }) {
            val parts = children(raw, seek.data, seek.end)
            val id = parts.firstOrNull { it.id == ID_SEEK_ID }?.let { binaryId(raw, it) }
            val position = parts.firstOrNull { it.id == ID_SEEK_POSITION }?.let { unsigned(raw, it) }
            if (id == wanted && position != null) {
                val absolute = segmentData + position
                val header = range(url, headers, absolute, 64, budget) ?: return null
                val element = readElement(header, 0) ?: return null
                if (element.id != wanted) return null
                return element.copy(
                    data = (absolute + element.data).toInt(),
                    end = (absolute + element.end).toInt(),
                )
            }
        }
        return null
    }

    private suspend fun elementBytes(
        initial: ByteArray, element: Element, url: String, headers: Map<String, String>, budget: Budget,
    ): ByteArray? {
        if (element.data >= 0 && element.end <= initial.size) return initial.copyOfRange(
            (element.data - element.headerSize).coerceAtLeast(0), element.end
        )
        val absolute = element.data.toLong() - element.headerSize
        val size = element.headerSize + element.size
        if (size <= 0 || size > 8 * 1024 * 1024) return null
        return range(url, headers, absolute, size, budget)
    }

    private suspend fun range(
        url: String, headers: Map<String, String>, start: Long, length: Int, budget: Budget,
    ): ByteArray? {
        if (length <= 0 || budget.requests >= MAX_REQUESTS || length.toLong() > budget.remainingBytes()) return null
        val request = Request.Builder().url(url)
            .header("Range", "bytes=$start-${start + length - 1}")
            .header("Accept-Encoding", "identity")
            .apply { headers.forEach { (k, v) ->
                if (!k.equals("Range", true) && !k.equals("Accept-Encoding", true)) header(k, v)
            } }.build()
        val call = client.newCall(request)
        budget.requests++
        val bytes = suspendCancellableCoroutine<ByteArray?> { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (budget.requests <= 12 && cont.isActive) Log.w(TAG, "HTTP range request failed: " + e.javaClass.simpleName + ": " + e.message)
                    if (cont.isActive) cont.resume(null)
                }
                override fun onResponse(call: Call, response: Response) {
                    val value = runCatching {
                        response.use {
                            if (it.code != 206 && !(it.code == 200 && start == 0L)) {
                                if (budget.requests <= 12 || start == 0L) {
                                    Log.w(TAG, "HTTP range rejected; status=" + it.code + ", requestedStart=" + start + ", contentRange=" + it.header("Content-Range") + ", acceptRanges=" + it.header("Accept-Ranges"))
                                }
                                return@use null
                            }
                            val body = it.body ?: return@use null
                            budget.totalLength = it.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                                ?: budget.totalLength
                            val stream = body.byteStream()
                            val out = ByteArray(length)
                            var offset = 0
                            while (offset < length) {
                                val n = stream.read(out, offset, length - offset)
                                if (n < 0) break
                                offset += n
                            }
                            if (offset == 0) null else out.copyOf(offset)
                        }
                    }.getOrNull()
                    if (cont.isActive) cont.resume(value)
                }
            })
        }
        if (bytes != null) budget.bytes += bytes.size
        return bytes
    }

    private fun ticksToMs(ticks: Long, scaleNs: Long): Long =
        runCatching { Math.multiplyExact(ticks, scaleNs) / 1_000_000L }.getOrDefault(Long.MAX_VALUE)

    private fun parseScale(bytes: ByteArray): Long {
        val root = readElement(bytes, 0) ?: return DEFAULT_SCALE
        return children(bytes, root.data, root.end).firstOrNull { it.id == ID_TIMESTAMP_SCALE }
            ?.let { unsigned(bytes, it) }?.takeIf { it > 0L } ?: DEFAULT_SCALE
    }

    private fun find(bytes: ByteArray, id: Long): Element? {
        val offset = findOffset(bytes, id) ?: return null
        return readElement(bytes, offset)
    }

    private fun findOffset(bytes: ByteArray, id: Long): Int? {
        val needle = idBytes(id)
        outer@ for (i in 0..bytes.size - needle.size) {
            for (j in needle.indices) if (bytes[i + j] != needle[j]) continue@outer
            return i
        }
        return null
    }

    private fun idBytes(id: Long): ByteArray {
        var len = 1
        while (len < 4 && id ushr (len * 8) != 0L) len++
        return ByteArray(len) { i -> (id ushr ((len - 1 - i) * 8)).toByte() }
    }

    private fun children(bytes: ByteArray, start: Int, end: Int): List<Element> {
        val out = mutableListOf<Element>()
        val safeEnd = end.coerceAtMost(bytes.size)
        var p = start
        var n = 0
        while (p < safeEnd && n++ < 300_000) {
            val e = readElement(bytes, p) ?: break
            if (e.end > safeEnd || e.end <= p) break
            out += e
            p = e.end
        }
        return out
    }

    private fun readElement(bytes: ByteArray, offset: Int, limit: Int = bytes.size): Element? {
        val safeLimit = limit.coerceAtMost(bytes.size)
        val id = vint(bytes, offset, safeLimit, false) ?: return null
        val size = vint(bytes, offset + id.second, safeLimit, true) ?: return null
        val data = offset + id.second + size.second
        if (size.first < 0) return null
        val unknownSize = size.first == (1L shl (7 * size.second)) - 1L
        val actualSize = if (unknownSize) (safeLimit - data).coerceAtLeast(0).toLong() else size.first
        if (actualSize > Int.MAX_VALUE || data.toLong() + actualSize > Int.MAX_VALUE) return null
        return Element(
            id.first, data, data + actualSize.toInt(), actualSize.toInt(),
            id.second + size.second,
        )
    }

    private fun vint(b: ByteArray, off: Int, limit: Int, strip: Boolean): Pair<Long, Int>? {
        if (off < 0 || off >= limit) return null
        val first = b[off].toInt() and 255
        if (first == 0) return null
        var mask = 128; var len = 1
        while ((first and mask) == 0) { mask = mask ushr 1; len++; if (len > 8) return null }
        if (off + len > limit) return null
        var v = (first and if (strip) mask - 1 else 255).toLong()
        for (i in 1 until len) v = (v shl 8) or (b[off + i].toLong() and 255)
        return v to len
    }

    private fun unsigned(b: ByteArray, e: Element): Long {
        if (e.size !in 1..8) return 0
        var v = 0L
        for (i in e.data until e.end) v = (v shl 8) or (b[i].toLong() and 255)
        return v
    }
    private fun binaryId(b: ByteArray, e: Element): Long {
        var v = 0L
        for (i in e.data until e.end) v = (v shl 8) or (b[i].toLong() and 255)
        return v
    }
    private fun utf8(b: ByteArray, e: Element) = b.decodeToString(e.data, e.end).trim('\u0000')
    private data class Element(val id: Long, val data: Int, val end: Int, val size: Int, val headerSize: Int)
    private data class Budget(var requests: Int = 0, var bytes: Long = 0, var totalLength: Long? = null) {
        fun remainingBytes() = (MAX_BYTES - bytes).coerceAtLeast(0L)
    }

    private const val DEFAULT_SCALE = 1_000_000L
    private const val ID_SEGMENT = 0x18538067L
    private const val ID_SEEK_HEAD = 0x114D9B74L
    private const val ID_SEEK = 0x4DBBL
    private const val ID_SEEK_ID = 0x53ABL
    private const val ID_SEEK_POSITION = 0x53ACL
    private const val ID_INFO = 0x1549A966L
    private const val ID_TIMESTAMP_SCALE = 0x2AD7B1L
    private const val ID_TRACKS = 0x1654AE6BL
    private const val ID_TRACK_ENTRY = 0xAEL
    private const val ID_TRACK_NUMBER = 0xD7L
    private const val ID_TRACK_TYPE = 0x83L
    private const val ID_CODEC_ID = 0x86L
    private const val ID_CODEC_PRIVATE = 0x63A2L
    private const val ID_TRACK_NAME = 0x536EL
    private const val ID_CONTENT_ENCODINGS = 0x6D80L
    private const val ID_CONTENT_ENCODING = 0x6240L
    private const val ID_CONTENT_ENCODING_SCOPE = 0x5032L
    private const val ID_CONTENT_ENCODING_TYPE = 0x5033L
    private const val ID_CONTENT_COMPRESSION = 0x5034L
    private const val ID_CONTENT_COMP_ALGO = 0x4254L
    private const val ID_TRACK_LANGUAGE = 0x22B59CL
    private const val ID_TRACK_LANGUAGE_IETF = 0x22B59DL
    private const val ID_CUES = 0x1C53BB6BL
    private const val ID_CUE_POINT = 0xBBL
    private const val ID_CUE_TIME = 0xB3L
    private const val ID_CUE_TRACK_POSITIONS = 0xB7L
    private const val ID_CUE_TRACK = 0xF7L
    private const val ID_CUE_CLUSTER_POSITION = 0xF1L
    private const val ID_CLUSTER = 0x1F43B675L
}
