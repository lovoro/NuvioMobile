package com.nuvio.app.features.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Removes ASS/SSA override blocks and converts ASS line-break/spacing escapes
 * into plain text before subtitle content is stored or rendered.
 */
internal fun normalizeLearningSubtitleText(rawText: String): String {
    val output = StringBuilder(rawText.length)
    var index = 0
    while (index < rawText.length) {
        val current = rawText[index]
        if (current == '{' && index + 1 < rawText.length && rawText[index + 1] == '\\') {
            val closingBrace = rawText.indexOf('}', index + 2)
            if (closingBrace >= 0) {
                index = closingBrace + 1
                continue
            }
        }
        if (current == '\\' && index + 1 < rawText.length) {
            when (rawText[index + 1]) {
                'N', 'n' -> {
                    output.append('\n')
                    index += 2
                    continue
                }
                'h' -> {
                    output.append(' ')
                    index += 2
                    continue
                }
            }
        }
        // Drop replacement characters (undecodable bytes from legacy
        // encodings) and stray control characters.
        if (current != '\uFFFD' &&
            (current == '\n' || current == '\t' || !current.isISOControl())
        ) {
            output.append(current)
        }
        index += 1
    }
    return output.toString().trim()
}

data class LearningSubtitleCue(
    val startTimeMs: Long,
    val endTimeMs: Long,
    val text: String,
    val translationText: String? = null,
    // Bitmap-subtitle (PGS) cues carry no text; the decoded subtitle image is shown instead.
    // Holds a file:// URI of the PNG written by the Matroska PGS extraction channel.
    val imagePath: String? = null,
    // Pixel size of the decoded bitmap and the width of the video canvas it was composed
    // for. The panel scales the image by bitmap/canvas so every cue's glyphs render at the
    // same relative size they have on the video, instead of stretching each cropped bitmap
    // to the full card width. Zero when unknown (text cues).
    val imageWidthPx: Int = 0,
    val imageHeightPx: Int = 0,
    val imageCanvasWidthPx: Int = 0,
    // Paired bitmap translation (the target track is itself PGS): the translation cue's own
    // image, rendered under the source image with the same canvas-proportional scaling.
    val translationImagePath: String? = null,
    val translationImageWidthPx: Int = 0,
    val translationImageHeightPx: Int = 0,
    val translationImageCanvasWidthPx: Int = 0,
) {
    val displayText: String
        get() = listOfNotNull(
            normalizeLearningSubtitleText(text).takeIf(String::isNotBlank),
            translationText?.let(::normalizeLearningSubtitleText)?.takeIf(String::isNotBlank),
        ).joinToString("\n")
}

enum class LearningSubtitleStatus {
    NONE,
    LOADING,
    READY,
    PARTIAL,
    UNSUPPORTED,
    ERROR,
}

/**
 * Indexed cue merge. The former implementation scanned every accumulated cue for every
 * incoming cue (quadratic on large subtitle tracks). Sort once and compare only cues with the
 * same normalized text whose start times are within the existing 750 ms tolerance.
 */
internal fun mergeLearningSubtitleCueLists(
    vararg lists: List<LearningSubtitleCue>,
): List<LearningSubtitleCue> {
    val ordered = lists.asSequence().flatten()
        .map { cue -> cue.copy(
            text = normalizeLearningSubtitleText(cue.text),
            translationText = cue.translationText?.let(::normalizeLearningSubtitleText),
        ) }
        .filter { (it.text.isNotBlank() || it.imagePath != null) && it.endTimeMs > it.startTimeMs }
        .sortedBy { it.startTimeMs }
        .toList()
    if (ordered.isEmpty()) return emptyList()

    val merged = ArrayList<LearningSubtitleCue>(ordered.size)
    val byText = HashMap<String, MutableList<Int>>()
    val whitespace = Regex("\\s+")
    ordered.forEach { cue ->
        // Image cues have no text to deduplicate by; their unique image path is the identity,
        // so distinct bitmap cues never collapse into each other here.
        val normalizedText = cue.imagePath?.let { "img:$it" }
            ?: cue.text.trim().replace(whitespace, " ")
        val candidates = byText.getOrPut(normalizedText) { mutableListOf() }
        var duplicateIndex = -1
        for (candidatePosition in candidates.indices.reversed()) {
            val index = candidates[candidatePosition]
            val existing = merged[index]
            if (cue.startTimeMs - existing.startTimeMs > 750L) break
            if (minOf(existing.endTimeMs, cue.endTimeMs) >
                maxOf(existing.startTimeMs, cue.startTimeMs)
            ) {
                duplicateIndex = index
                break
            }
        }
        if (duplicateIndex < 0) {
            candidates += merged.size
            merged += cue
        } else {
            val previous = merged[duplicateIndex]
            merged[duplicateIndex] = previous.copy(
                startTimeMs = minOf(previous.startTimeMs, cue.startTimeMs),
                endTimeMs = maxOf(previous.endTimeMs, cue.endTimeMs),
                translationText = cue.translationText?.takeIf(String::isNotBlank) ?: previous.translationText,
                translationImagePath = cue.translationImagePath ?: previous.translationImagePath,
                translationImageWidthPx = if (cue.translationImagePath != null) {
                    cue.translationImageWidthPx
                } else {
                    previous.translationImageWidthPx
                },
                translationImageHeightPx = if (cue.translationImagePath != null) {
                    cue.translationImageHeightPx
                } else {
                    previous.translationImageHeightPx
                },
                translationImageCanvasWidthPx = if (cue.translationImagePath != null) {
                    cue.translationImageCanvasWidthPx
                } else {
                    previous.translationImageCanvasWidthPx
                },
            )
        }
    }
    return merged.sortedBy { it.startTimeMs }
}

data class TranslationDiagnosticEvent(val label: String, val elapsedMs: Long, val detail: String = "")

data class TranslationRawResponse(
    val batchNumber: Int,
    val totalBatches: Int,
    val cueCount: Int,
    val httpCode: Int,
    val headerWaitMs: Long,
    val bodyReadMs: Long,
    val totalRequestMs: Long,
    val requestUrl: String,
    val requestMethod: String,
    val requestHeaders: String,
    val requestBody: String,
    val body: String,
)

/**
 * A subtitle the user picked by hand in the learning panel to merge with the
 * currently selected learning subtitle. Embedded picks carry the player track
 * id (for Matroska sources its numeric track number lets the engine extract
 * the track's cues); external picks carry the subtitle file URL.
 */
sealed interface ManualMergeTargetRequest {
    data class Embedded(
        val trackId: String,
        val language: String?,
        val label: String,
    ) : ManualMergeTargetRequest

    data class External(
        val url: String,
        val language: String?,
        val label: String,
        val addonId: String? = null,
        val addonName: String? = null,
        val title: String? = null,
        val languageTagKey: String? = null,
        val aiTranslated: Boolean = false,
        val releaseGroup: String? = null,
    ) : ManualMergeTargetRequest
}

object PlayerLearningSubtitleState {
    // Whether the player UI is on screen (activity at least STARTED). The
    // learning pipeline is a visual feature: while the screen is locked or
    // the app backgrounded, its continuous work (per-frame highlight
    // position, embedded extraction) only competes with playback on a
    // throttled SoC, so those paths pause until the UI returns.
    private val uiVisibleState = MutableStateFlow(true)
    val uiVisible: StateFlow<Boolean> = uiVisibleState

    fun setUiVisible(visible: Boolean) {
        uiVisibleState.value = visible
        if (visible) flushDeferredPublishes()
    }

    // While the UI is hidden, publish funnels stash their inputs instead of
    // re-merging and re-normalizing the whole cue list on every captured cue
    // (hundreds of times per lock-screen session, competing with audio on a
    // throttled SoC). Capture bookkeeping itself keeps running, so no cues
    // are lost; the latest stashed state publishes once on return.
    private var deferredCombinedLive: List<LearningSubtitleCue>? = null
    private var deferredAppendCues: MutableList<LearningSubtitleCue>? = null
    private var deferredUpdateCues: List<LearningSubtitleCue>? = null

    private fun flushDeferredPublishes() {
        val update = deferredUpdateCues
        val appends = deferredAppendCues
        val combined = deferredCombinedLive
        deferredUpdateCues = null
        deferredAppendCues = null
        deferredCombinedLive = null
        if (update != null) {
            lockDiagFlush(update.size)
            update(update)
            return
        }
        if (!appends.isNullOrEmpty()) {
            lockDiagFlush(appends.size)
            appendPartialCues(appends)
        }
        if (combined != null) {
            lockDiagFlush(combined.size)
            publishCombined(combined)
        }
    }

    suspend fun awaitUiVisible() {
        uiVisibleState.first { it }
    }

    // Lock-screen stutter diagnostics (temporary, remove after diagnosis):
    // counters gathered while the UI is hidden, summarised into the panel on
    // return. Snapshot count vs locked duration exposes process freezing or
    // throttling by the system; minimum buffered-ahead exposes download
    // starvation; frame count verifies the highlight loop really stops.
    // Display hidden after lock-screen verification passed (2026-12-16);
    // collection code kept — flip to true to show the diagnostic line again.
    const val LOCK_DIAG_DISPLAY_ENABLED = false
    var lockDiagMessage by mutableStateOf<String?>(null)
        private set
    private val lockDiagLock = Any()
    private var lockDiagStart: TimeSource.Monotonic.ValueTimeMark? = null
    private var lockDiagSnapshotCount = 0
    private var lockDiagPublishCount = 0
    private var lockDiagFrameCount = 0
    private var lockDiagCaptureCount = 0
    private var lockDiagLastCapturePositionMs = -1L
    private var lockDiagFlushedCueCount = 0
    private var lockDiagMinBufferedAheadMs = Long.MAX_VALUE
    private var lockDiagMaxSnapshotGapMs = 0L
    private var lockDiagLastSnapshot: TimeSource.Monotonic.ValueTimeMark? = null
    private var lockDiagMemoryAtLock = ""

    fun lockDiagBegin(memory: String) {
        synchronized(lockDiagLock) {
            lockDiagStart = TimeSource.Monotonic.markNow()
            lockDiagSnapshotCount = 0
            lockDiagPublishCount = 0
            lockDiagFrameCount = 0
            lockDiagCaptureCount = 0
            lockDiagLastCapturePositionMs = -1L
            lockDiagFlushedCueCount = 0
            lockDiagMinBufferedAheadMs = Long.MAX_VALUE
            lockDiagMaxSnapshotGapMs = 0L
            lockDiagLastSnapshot = null
            lockDiagMemoryAtLock = memory
        }
    }

    fun lockDiagSnapshot(bufferedAheadMs: Long) {
        synchronized(lockDiagLock) {
            if (lockDiagStart == null) return
            lockDiagSnapshotCount++
            if (bufferedAheadMs < lockDiagMinBufferedAheadMs) {
                lockDiagMinBufferedAheadMs = bufferedAheadMs
            }
            val now = TimeSource.Monotonic.markNow()
            lockDiagLastSnapshot?.let { last ->
                val gapMs = (now - last).inWholeMilliseconds
                if (gapMs > lockDiagMaxSnapshotGapMs) lockDiagMaxSnapshotGapMs = gapMs
            }
            lockDiagLastSnapshot = now
        }
    }

    fun lockDiagPublish() {
        synchronized(lockDiagLock) {
            if (lockDiagStart != null) lockDiagPublishCount++
        }
    }

    fun lockDiagFrame() {
        synchronized(lockDiagLock) {
            if (lockDiagStart != null) lockDiagFrameCount++
        }
    }

    /** Live-capture callback (TextOutput) reached the learning state. */
    fun lockDiagCapture(positionMs: Long) {
        synchronized(lockDiagLock) {
            if (lockDiagStart != null) {
                lockDiagCaptureCount++
                lockDiagLastCapturePositionMs = positionMs
            }
        }
    }

    /** Cues released by the unlock flush (deferred appends + combined). */
    fun lockDiagFlush(cueCount: Int) {
        synchronized(lockDiagLock) {
            lockDiagFlushedCueCount += cueCount
        }
    }

    fun lockDiagEnd(memory: String) {
        synchronized(lockDiagLock) {
            val start = lockDiagStart ?: return
            lockDiagStart = null
            val lockedMs = start.elapsedNow().inWholeMilliseconds
            if (lockedMs < 5_000L) return
            val expectedSnapshots = lockedMs / 250L
            val minBufferSec = if (lockDiagMinBufferedAheadMs == Long.MAX_VALUE) {
                -1L
            } else {
                lockDiagMinBufferedAheadMs / 1_000L
            }
            val lastCaptureSec = if (lockDiagLastCapturePositionMs < 0L) {
                "无"
            } else {
                "${lockDiagLastCapturePositionMs / 1_000L}s"
            }
            lockDiagMessage = "锁屏诊断 时长${lockedMs / 1_000L}s " +
                "轮询$lockDiagSnapshotCount/$expectedSnapshots " +
                "最大间隔${lockDiagMaxSnapshotGapMs}ms 缓冲最低${minBufferSec}s " +
                "发布$lockDiagPublishCount 帧$lockDiagFrameCount " +
                "捕获$lockDiagCaptureCount 末条$lastCaptureSec 解锁放出${lockDiagFlushedCueCount}条 " +
                "内存$lockDiagMemoryAtLock→$memory 进程未重启"
        }
    }

    /** The process died while locked; only the on-disk marker survived. */
    fun lockDiagReportRestart(lockedMs: Long, memoryAtLock: String, memoryNow: String) {
        synchronized(lockDiagLock) {
            lockDiagStart = null
            if (lockedMs < 5_000L) return
            lockDiagMessage = "锁屏诊断 时长${lockedMs / 1_000L}s 进程已重启 " +
                "内存$memoryAtLock→$memoryNow"
        }
    }

    var showTranslationDiagnostics by mutableStateOf(false)
    var translationDiagnosticEvents by mutableStateOf<List<TranslationDiagnosticEvent>>(emptyList())
        private set
    var translationRawResponses by mutableStateOf<List<TranslationRawResponse>>(emptyList())
        private set
    private var currentRawResponseIndex by mutableStateOf(0)
    val currentTranslationRawResponse: TranslationRawResponse?
        get() = translationRawResponses.firstOrNull { it.batchNumber == currentRawResponseIndex + 1 }
    // Normal mode: parse responses, persist cache entries, and apply translated subtitles.
    val rawResponseInspectionMode: Boolean get() = false
    private var translationDiagnosticStart: TimeMark? = null

    fun startTranslationDiagnostics() {
        PlayerSettingsRepository.ensureLoaded()
        translationDiagnosticStart = TimeSource.Monotonic.markNow()
        translationDiagnosticEvents = emptyList()
        translationRawResponses = emptyList()
        currentRawResponseIndex = 0
        showTranslationDiagnostics = false
        recordTranslationDiagnostic("点击翻译")
    }

    fun recordTranslationDiagnostic(label: String, detail: String = "") {
        val start = translationDiagnosticStart ?: return
        if (label == "首条中文显示" && translationDiagnosticEvents.any { it.label == label }) return
        translationDiagnosticEvents = translationDiagnosticEvents +
            TranslationDiagnosticEvent(label, start.elapsedNow().inWholeMilliseconds, detail)
    }

    fun enqueueTranslationRawResponse(response: TranslationRawResponse) {
        translationRawResponses = (translationRawResponses.filterNot { it.batchNumber == response.batchNumber } + response)
            .sortedBy { it.batchNumber }
        if (PlayerSettingsRepository.uiState.value.showTranslationDiagnostics && currentTranslationRawResponse != null) {
            showTranslationDiagnostics = true
        }
    }

    fun showPreviousTranslationDiagnosticResponse() {
        currentRawResponseIndex = (currentRawResponseIndex - 1).coerceAtLeast(0)
        showTranslationDiagnostics = currentTranslationRawResponse != null
    }

    fun showNextTranslationDiagnosticResponse() {
        currentRawResponseIndex += 1
        showTranslationDiagnostics = currentTranslationRawResponse != null
    }

    fun buildTranslationDiagnosticsText(): String = buildString {
        appendLine("翻译耗时诊断")
        appendLine("================================")
        appendLine("诊断步骤：")
        translationDiagnosticEvents.forEachIndexed { index, event ->
            appendLine("${index + 1}. ${event.elapsedMs} ms | ${event.label}")
            if (event.detail.isNotBlank()) appendLine("   ${event.detail}")
        }
        appendLine()
        appendLine("接口请求与响应（共 ${translationRawResponses.size} 批）")
        translationRawResponses.sortedBy { it.batchNumber }.forEach { response ->
            appendLine()
            appendLine("---------- 第 ${response.batchNumber}/${response.totalBatches} 批 ----------")
            appendLine("URL: ${response.requestUrl}")
            appendLine("Method: ${response.requestMethod}")
            appendLine("HTTP: ${response.httpCode}")
            appendLine("字幕条数: ${response.cueCount}")
            appendLine("等待响应头: ${response.headerWaitMs} ms")
            appendLine("读取响应体: ${response.bodyReadMs} ms")
            appendLine("请求总计: ${response.totalRequestMs} ms")
            appendLine("请求头：")
            appendLine(response.requestHeaders)
            appendLine("请求体：")
            appendLine(response.requestBody)
            appendLine("接口原始响应：")
            appendLine(response.body)
        }
    }

    fun closeTranslationDiagnostics() {
        showTranslationDiagnostics = false
    }
    var cues by mutableStateOf<List<LearningSubtitleCue>>(emptyList())
        private set
    private var mutableStatus by mutableStateOf(LearningSubtitleStatus.NONE)
    val status: LearningSubtitleStatus get() = mutableStatus
    var loadingSubtitleName by mutableStateOf<String?>(null)
        private set
    var isLiveCapture by mutableStateOf(false)
        private set
    // Progressive embedded extraction (parser appends / Matroska prefetch)
    // publishes a PARTIAL timeline that legitimately lags the playhead --
    // e.g. extraction pauses while the screen is locked, so after a long
    // lock the last loaded cue can end minutes before the playback
    // position. The panel must keep counting and following in that state
    // (like live capture), instead of demanding the timeline already cover
    // the position. This marker is deliberately separate from
    // isLiveCapture: partial extraction must not trigger live-capture seek
    // waiting or cue closing. It is set by the partial publish funnels and
    // cleared whenever a complete list, a new selection, live capture, or
    // a clear takes over.
    var isPartialCapture by mutableStateOf(false)
        private set
    var isLoadingFromCache by mutableStateOf(false)
        private set

    fun updateCacheLoadingState(loading: Boolean) {
        isLoadingFromCache = loading
    }
    var isTranslating by mutableStateOf(false)
    var translationProgressPercent by mutableStateOf(0)
        private set
    private var manualTranslationEnabled by mutableStateOf(true)
    private var manualTranslationDisabledMessage by mutableStateOf<String?>(null)
    var translationMessage by mutableStateOf<String?>(null)
        private set
    var translationMessageGeneration by mutableStateOf(0L)
        private set

    private fun showTranslationMessage(message: String) {
        translationMessage = message
        translationMessageGeneration += 1L
    }

    fun dismissTranslationMessage(message: String, generation: Long) {
        if (translationMessage == message && translationMessageGeneration == generation) {
            translationMessage = null
        }
    }
    private var manualTranslationAction: (suspend (List<LearningSubtitleCue>, Long, suspend (List<LearningSubtitleCue>) -> Unit) -> List<LearningSubtitleCue>)? = null
    private var realtimeTranslationAction: (suspend (List<LearningSubtitleCue>, Long, suspend (List<LearningSubtitleCue>) -> Unit) -> List<LearningSubtitleCue>)? = null
    private val realtimeTranslationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var realtimeTranslationJob: Job? = null
    private val realtimeTranslationQueue = mutableListOf<LearningSubtitleCue>()
    private val realtimeTranslationQueuedKeys = HashSet<String>()
    private var realtimeTranslationGeneration = 0L
    private var translationGeneration = 0L
    val hasManualTranslationAction: Boolean get() = manualTranslationAction != null

    // Load-time restore of previously translated cues from the local cache.
    // The external-subtitle paths restore inside their publish callbacks, but
    // embedded selections publish through this state's own funnels (live
    // capture, extraction partials, full-list updates), so the engine installs
    // a restorer next to its manual translation action and every publish
    // offers its still-untranslated cues to it. The restorer is retired
    // whenever the translation action is replaced or cleared, so it can never
    // outlive the selection that installed it.
    private var translationCacheRestorer: (suspend (List<LearningSubtitleCue>) -> List<LearningSubtitleCue>)? = null
    private var translationCacheRestoreGeneration = 0L
    private val translationCacheRestoreAttemptedKeys = HashSet<String>()
    val hasTranslationCacheRestorer: Boolean get() = translationCacheRestorer != null

    fun setTranslationCacheRestorer(
        restorer: (suspend (List<LearningSubtitleCue>) -> List<LearningSubtitleCue>)?,
    ) {
        translationCacheRestorer = restorer
        translationCacheRestoreGeneration += 1L
        synchronized(translationCacheRestoreAttemptedKeys) { translationCacheRestoreAttemptedKeys.clear() }
    }

    private fun clearTranslationCacheRestorer() {
        translationCacheRestorer = null
        translationCacheRestoreGeneration += 1L
        synchronized(translationCacheRestoreAttemptedKeys) { translationCacheRestoreAttemptedKeys.clear() }
    }

    private fun translationCacheRestoreKey(cue: LearningSubtitleCue): String =
        "${cue.startTimeMs}|${cue.endTimeMs}|${cue.text}"

    private fun scheduleTranslationCacheRestore(publishedCues: List<LearningSubtitleCue>) {
        val restorer = translationCacheRestorer ?: return
        val candidates = synchronized(translationCacheRestoreAttemptedKeys) {
            publishedCues.filter { cue ->
                cue.text.isNotBlank() && cue.translationText.isNullOrBlank() &&
                    cue.translationImagePath == null &&
                    translationCacheRestoreAttemptedKeys.add(translationCacheRestoreKey(cue))
            }
        }
        if (candidates.isEmpty()) return
        val generation = translationCacheRestoreGeneration
        realtimeTranslationScope.launch {
            val restored = runCatching { restorer(candidates) }.getOrDefault(emptyList())
            val restoredWithText = restored.filter { !it.translationText.isNullOrBlank() }
            if (restoredWithText.isEmpty() || generation != translationCacheRestoreGeneration) return@launch
            withContext(Dispatchers.Main.immediate) {
                if (generation != translationCacheRestoreGeneration) return@withContext
                // A manual merge or a translation run may have filled some of
                // these cues while the cache was being read; only fill cues
                // that are still blank so the restore never overwrites a
                // fresher second line.
                val stillBlankKeys = cues.filter { it.translationText.isNullOrBlank() }
                    .mapTo(HashSet()) { translationCacheRestoreKey(it) }
                val applicable = restoredWithText.filter { translationCacheRestoreKey(it) in stillBlankKeys }
                if (applicable.isNotEmpty()) applyTranslations(applicable)
            }
        }
    }

    // Manual merge: the user picks any other subtitle (embedded track or
    // addon file) and its cues are paired into the panel as the second line,
    // replacing whatever the automatic bilingual pairing produced. The engine
    // installs the request action per selection, mirroring the manual
    // translation action; the parsed target cues live here so every publish
    // path (live capture, extraction, cache) is re-paired uniformly.
    var manualMergeTargetLabel by mutableStateOf<String?>(null)
        private set

    /** Whether the manual-merge subtitle picker overlay is open. */
    var manualMergePickerVisible by mutableStateOf(false)

    /**
     * Language key the merge picker opens on. The engine resolves it per
     * selection with the same rule the translation features use: the
     * subtitle addon's configured target language when the addon is
     * enabled and configured, otherwise the device's first preferred
     * language.
     */
    var manualMergeDefaultLanguageKey by mutableStateOf<String?>(null)

    /**
     * The picker option id (SubtitleSelectionOption.id) of the active manual
     * merge target, so the picker can highlight it exactly like the official
     * subtitle modal highlights the playing subtitle. Set when the engine
     * confirms a pick, from the id the picker stashed at tap time.
     */
    var manualMergeTargetOptionId by mutableStateOf<String?>(null)
        private set
    private var pendingManualMergeOptionId: String? = null
    private var manualMergeTargetCues: List<LearningSubtitleCue> = emptyList()
    private var manualMergeAction: ((ManualMergeTargetRequest?) -> Unit)? = null
    val hasManualMergeAction: Boolean get() = manualMergeAction != null

    fun setManualMergeAction(action: ((ManualMergeTargetRequest?) -> Unit)?) {
        manualMergeAction = action
    }

    /** Picker entry point: a null request clears the current manual merge. */
    fun requestManualMergeTarget(request: ManualMergeTargetRequest?, optionId: String? = null) {
        if (request != null && manualMergeAction == null) {
            showTranslationMessage("当前播放器暂不支持手动合并字幕")
            return
        }
        if (request != null) pendingManualMergeOptionId = optionId
        manualMergeAction?.invoke(request)
        if (request == null) clearManualMergeTarget()
    }

    /** Engine callback: the picked target's cues are ready (or grew). */
    fun setManualMergeTarget(targetCues: List<LearningSubtitleCue>, label: String) {
        manualMergeTargetCues = targetCues.sortedBy { it.startTimeMs }
        manualMergeTargetLabel = label
        manualMergeTargetOptionId = pendingManualMergeOptionId
        cues = applyManualMergePairing(cues)
        prefetchedCues = applyManualMergePairing(prefetchedCues)
        if (completedLiveCues.isNotEmpty()) {
            val pairedLive = applyManualMergePairing(completedLiveCues.toList())
            completedLiveCues.clear()
            completedLiveCues.addAll(pairedLive)
        }
        refreshTranslationProgress()
    }

    /** Snapshot of the active manual merge for engine-side maintenance. */
    fun manualMergeTargetSnapshot(): Pair<String, List<LearningSubtitleCue>>? {
        val label = manualMergeTargetLabel ?: return null
        val targets = manualMergeTargetCues
        if (targets.isEmpty()) return null
        return label to targets
    }

    /**
     * Engine callback for targets paired by the live-capture pipeline itself
     * (embedded tracks the extractor cannot address): no cue list is held
     * here, only the label, so the panel can mark the merge as active.
     */
    fun setManualMergeTargetLabelOnly(label: String) {
        manualMergeTargetLabel = label
        manualMergeTargetOptionId = pendingManualMergeOptionId
    }

    fun clearManualMergeTarget() {
        manualMergeTargetCues = emptyList()
        manualMergeTargetLabel = null
        manualMergeTargetOptionId = null
        pendingManualMergeOptionId = null
        clearTranslations()
    }

    /** Selection lifecycle: a new subtitle selection drops the manual target. */
    private fun resetManualMergeTarget() {
        manualMergeTargetCues = emptyList()
        manualMergeTargetLabel = null
        manualMergeTargetOptionId = null
        pendingManualMergeOptionId = null
    }

    /** Shows a short message under the learning panel controls. */
    fun showPanelMessage(message: String) = showTranslationMessage(message)

    private fun applyManualMergePairing(
        list: List<LearningSubtitleCue>,
    ): List<LearningSubtitleCue> {
        val targets = manualMergeTargetCues
        if (targets.isEmpty() || list.isEmpty()) return list
        return pairLearningSubtitlesWithTarget(list, targets)
    }
    private val completedLiveCues = mutableListOf<LearningSubtitleCue>()
    private val activeLiveCues = linkedMapOf<String, Long>()
    private var prefetchedCues: List<LearningSubtitleCue> = emptyList()
    private var completeExtractionLoaded = false

    private data class PartialCueEntry(var cue: LearningSubtitleCue, val normalizedText: String)
    private val partialCueEntries = mutableListOf<PartialCueEntry>()
    private val partialCueBuckets = HashMap<String, MutableList<PartialCueEntry>>()
    private var partialCueIndexInitialized = false

    private fun invalidatePartialCueIndex() {
        partialCueEntries.clear()
        partialCueBuckets.clear()
        partialCueIndexInitialized = false
    }

    private fun insertPartialCueEntry(entry: PartialCueEntry) {
        var low = 0
        var high = partialCueEntries.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (partialCueEntries[middle].cue.startTimeMs <= entry.cue.startTimeMs) {
                low = middle + 1
            } else {
                high = middle
            }
        }
        partialCueEntries.add(low, entry)

        val bucket = partialCueBuckets.getOrPut(entry.normalizedText) { mutableListOf() }
        var bucketLow = 0
        var bucketHigh = bucket.size
        while (bucketLow < bucketHigh) {
            val middle = (bucketLow + bucketHigh) ushr 1
            if (bucket[middle].cue.startTimeMs <= entry.cue.startTimeMs) {
                bucketLow = middle + 1
            } else {
                bucketHigh = middle
            }
        }
        bucket.add(bucketLow, entry)
    }

    private fun initializePartialCueIndex() {
        if (partialCueIndexInitialized) return
        partialCueEntries.clear()
        partialCueBuckets.clear()
        val initialCues = mergeLearningSubtitleCueLists(cues, prefetchedCues)
        val whitespace = Regex("\\s+")
        initialCues.forEach { cue ->
            val normalized = cue.text.trim().replace(whitespace, " ")
            val entry = PartialCueEntry(cue, normalized)
            partialCueEntries.add(entry)
            partialCueBuckets.getOrPut(normalized) { mutableListOf() }.add(entry)
        }
        partialCueIndexInitialized = true
    }

    private fun addPartialCueIncrementally(cue: LearningSubtitleCue, whitespace: Regex) {
        val normalized = cue.text.trim().replace(whitespace, " ")
        val bucket = partialCueBuckets.getOrPut(normalized) { mutableListOf() }
        var duplicate: PartialCueEntry? = null
        for (index in bucket.indices.reversed()) {
            val existing = bucket[index]
            if (cue.startTimeMs - existing.cue.startTimeMs > 750L) break
            if (minOf(existing.cue.endTimeMs, cue.endTimeMs) >
                maxOf(existing.cue.startTimeMs, cue.startTimeMs)
            ) {
                duplicate = existing
                break
            }
        }

        if (duplicate == null) {
            insertPartialCueEntry(PartialCueEntry(cue, normalized))
            return
        }

        val previous = duplicate.cue
        val updated = previous.copy(
            startTimeMs = minOf(previous.startTimeMs, cue.startTimeMs),
            endTimeMs = maxOf(previous.endTimeMs, cue.endTimeMs),
            translationText = cue.translationText?.takeIf(String::isNotBlank) ?: previous.translationText,
        )
        if (updated != previous) {
            partialCueEntries.remove(duplicate)
            bucket.remove(duplicate)
            duplicate.cue = updated
            insertPartialCueEntry(duplicate)
        }
    }

    private fun mergeCueLists(vararg lists: List<LearningSubtitleCue>): List<LearningSubtitleCue> =
        mergeLearningSubtitleCueLists(*lists)

    private fun refreshTranslationProgress() {
        var validCount = 0
        var completedCount = 0
        cues.forEach { cue ->
            if (cue.text.isNotBlank() && cue.endTimeMs > cue.startTimeMs) {
                validCount++
                if (!cue.translationText.isNullOrBlank()) completedCount++
            }
        }
        translationProgressPercent = if (validCount == 0) 0
        else ((completedCount * 100) / validCount).coerceIn(0, 100)
    }

    private fun publishCombined(live: List<LearningSubtitleCue>) {
        if (!uiVisibleState.value) {
            deferredCombinedLive = live
            return
        }
        lockDiagPublish()
        cues = applyManualMergePairing(mergeCueLists(live, prefetchedCues))
        refreshTranslationProgress()
        scheduleTranslationCacheRestore(cues)
    }

    /** Removes automatically merged/translated text while preserving the source subtitle timeline. */
    fun clearTranslations() {
        translationGeneration += 1L
        isTranslating = false
        cues = cues.map { it.copy(translationText = null) }
        prefetchedCues = prefetchedCues.map { it.copy(translationText = null) }
        completedLiveCues.indices.forEach { index ->
            completedLiveCues[index] = completedLiveCues[index].copy(translationText = null)
        }
        refreshTranslationProgress()
    }

    fun updateManualTranslationEnabled(enabled: Boolean, disabledMessage: String? = null) {
        manualTranslationEnabled = enabled
        manualTranslationDisabledMessage = if (enabled) null else disabledMessage
        if (!enabled) {
            isTranslating = false
            translationMessage = null
        }
    }

    private fun resetRealtimeTranslationQueue(clearAction: Boolean = false) {
        realtimeTranslationGeneration += 1L
        realtimeTranslationJob?.cancel()
        realtimeTranslationJob = null
        realtimeTranslationQueue.clear()
        realtimeTranslationQueuedKeys.clear()
        if (clearAction) realtimeTranslationAction = null
    }

    fun onRealtimeTranslationSettingChanged(enabled: Boolean) {
        if (!enabled) resetRealtimeTranslationQueue()
    }

    private fun enqueueRealtimeTranslations(newCues: List<LearningSubtitleCue>) {
        if (!PlayerSettingsRepository.uiState.value.realTimeSubtitleTranslationEnabled) return
        if (realtimeTranslationAction == null || newCues.isEmpty()) return
        newCues.forEach { cue ->
            if (cue.translationText.isNullOrBlank()) {
                val normalized = cue.text.trim().replace(Regex("\\s+"), " ")
                val key = "${cue.startTimeMs}|$normalized"
                if (normalized.isNotBlank() && realtimeTranslationQueuedKeys.add(key)) {
                    realtimeTranslationQueue += cue
                }
            }
        }
        if (realtimeTranslationQueue.isEmpty() || realtimeTranslationJob?.isActive == true) return
        val generation = realtimeTranslationGeneration
        realtimeTranslationJob = realtimeTranslationScope.launch {
            try {
                while (generation == realtimeTranslationGeneration &&
                    PlayerSettingsRepository.uiState.value.realTimeSubtitleTranslationEnabled &&
                    realtimeTranslationQueue.isNotEmpty()
                ) {
                    // Let adjacent cues accumulate, but never wait on the player's capture thread.
                    delay(1_200L)
                    if (generation != realtimeTranslationGeneration ||
                        !PlayerSettingsRepository.uiState.value.realTimeSubtitleTranslationEnabled
                    ) break
                    if (isTranslating) {
                        delay(300L)
                        continue
                    }
                    val action = realtimeTranslationAction ?: break
                    val batch = realtimeTranslationQueue.take(10)
                    realtimeTranslationQueue.subList(0, batch.size).clear()
                    if (batch.isEmpty()) continue
                    val translated = action(batch, batch.first().startTimeMs) { translatedBatch ->
                        withContext(Dispatchers.Main.immediate) {
                            if (generation == realtimeTranslationGeneration &&
                                PlayerSettingsRepository.uiState.value.realTimeSubtitleTranslationEnabled
                            ) applyTranslations(translatedBatch)
                        }
                    }
                    withContext(Dispatchers.Main.immediate) {
                        if (generation == realtimeTranslationGeneration &&
                            PlayerSettingsRepository.uiState.value.realTimeSubtitleTranslationEnabled
                        ) applyTranslations(translated)
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                println("NuvioSubtitleUI: realtime translation failed: ${error.message}")
            } finally {
                if (generation == realtimeTranslationGeneration) realtimeTranslationJob = null
            }
        }
    }

    fun setManualTranslationAction(action: (suspend (List<LearningSubtitleCue>, Long, suspend (List<LearningSubtitleCue>) -> Unit) -> List<LearningSubtitleCue>)?) {
        manualTranslationAction = action
        // The cache restorer belongs to the selection that installed the
        // current action; replacing or clearing the action retires it. The
        // embedded selection installs its restorer right after its action.
        clearTranslationCacheRestorer()
        if (action != null) realtimeTranslationAction = action
        translationGeneration += 1L
        isTranslating = false
        refreshTranslationProgress()
        translationMessage = null
    }

    suspend fun translateManually(currentPositionMs: Long) {
        if (isTranslating) return
        if (!manualTranslationEnabled) {
            showTranslationMessage(
                manualTranslationDisabledMessage
                    ?: "当前字幕语言与插件配置的源语言不一致，无需翻译。"
            )
            return
        }
        val action = manualTranslationAction
        if (action == null) {
            showTranslationMessage("当前字幕暂时无法翻译，请重新选择字幕后重试。")
            return
        }
        recordTranslationDiagnostic("检查翻译条件完成")
        val source = cues
        if (source.isEmpty()) {
            showTranslationMessage("字幕尚未加载完成，请稍后再试。")
            return
        }
        recordTranslationDiagnostic("获取字幕快照", "共 ${source.size} 条，已有译文 ${source.count { !it.translationText.isNullOrBlank() }} 条")
        val requestGeneration = translationGeneration
        val startedAtMs = System.currentTimeMillis()
        println("NuvioSubtitleUI: manual translation started generation=${requestGeneration} cues=${source.size} translated=${source.count { !it.translationText.isNullOrBlank() }} positionMs=${currentPositionMs}")
        isTranslating = true
        refreshTranslationProgress()
        translationMessage = null
        try {
            recordTranslationDiagnostic("开始执行翻译任务")
            val translated = action(source, currentPositionMs.coerceAtLeast(0L)) { batch ->
                recordTranslationDiagnostic("收到批次回调", "${batch.size} 条，译文 ${batch.count { !it.translationText.isNullOrBlank() }} 条")
                val callbackTranslated = batch.count { !it.translationText.isNullOrBlank() }
                println("NuvioSubtitleUI: batch callback received generation=${requestGeneration} currentGeneration=${translationGeneration} cues=${batch.size} translated=${callbackTranslated} range=${batch.minOfOrNull { it.startTimeMs }}..${batch.maxOfOrNull { it.startTimeMs }}")
                // The Android translator performs network work on Dispatchers.IO and invokes
                // this callback from that dispatcher. Compose state must be published on Main.
                withContext(Dispatchers.Main.immediate) {
                    if (requestGeneration == translationGeneration) {
                        applyTranslations(batch)
                        recordTranslationDiagnostic("批次回写完成", "当前已有 ${cues.count { !it.translationText.isNullOrBlank() }} 条译文")
                    } else {
                        println("NuvioSubtitleUI: batch callback ignored as stale generation=${requestGeneration} currentGeneration=${translationGeneration}")
                    }
                }
            }
            if (requestGeneration != translationGeneration) {
                println("NuvioSubtitleUI: final result ignored as stale generation=${requestGeneration} currentGeneration=${translationGeneration}")
                return
            }
            if (PlayerLearningSubtitleState.rawResponseInspectionMode) {                recordTranslationDiagnostic("原始响应检查结束", "已跳过 JSON 解析、缓存写入和字幕回写")
                translationMessage = null
                return
            }
            val finalTranslatedCount = translated.count { !it.translationText.isNullOrBlank() }
            println("NuvioSubtitleUI: translator returned cues=${translated.size} translated=${finalTranslatedCount} elapsedMs=${System.currentTimeMillis()-startedAtMs}")
            if (translated.none { !it.translationText.isNullOrBlank() }) error("没有获取到译文，请检查 Double Subtitles 插件是否启用及配置是否正确。")
            applyTranslations(translated)
            recordTranslationDiagnostic("最终结果回写完成", "译文 ${finalTranslatedCount} 条")
            translationMessage = null
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            if (requestGeneration == translationGeneration) {
                showTranslationMessage(error.message?.takeIf(String::isNotBlank) ?: "翻译失败，请稍后重试。")
                recordTranslationDiagnostic("翻译失败", error.message ?: "未知错误")
            }
        } finally {
            if (requestGeneration == translationGeneration) {
                isTranslating = false
                recordTranslationDiagnostic("翻译流程结束")
            }
        }
    }

    private fun applyTranslations(translatedCues: List<LearningSubtitleCue>) {
        val beforeCount = cues.size
        val beforeTranslated = cues.count { !it.translationText.isNullOrBlank() }
        val incomingTranslated = translatedCues.count { !it.translationText.isNullOrBlank() }
        invalidatePartialCueIndex()
        cues = mergeCueLists(cues, translatedCues)
        prefetchedCues = mergeCueLists(prefetchedCues, translatedCues)
        refreshTranslationProgress()
        val afterTranslated = cues.count { !it.translationText.isNullOrBlank() }
        println("NuvioSubtitleUI: applyTranslations incoming=${translatedCues.size} incomingTranslated=${incomingTranslated} cues=${beforeCount}->${cues.size} translated=${beforeTranslated}->${afterTranslated} progress=${translationProgressPercent}")
    }

    fun mergePrefetched(newCues: List<LearningSubtitleCue>) {
        if (!completeExtractionLoaded) isPartialCapture = true
        invalidatePartialCueIndex()
        prefetchedCues = mergeCueLists(prefetchedCues, newCues)
        publishCombined(cues)
        if (cues.isNotEmpty()) mutableStatus = LearningSubtitleStatus.PARTIAL
    }

    /** Starts an explicitly partial capture for embedded tracks whose samples arrive during playback. */
    fun beginLiveCapture(subtitleName: String? = null) {
        invalidatePartialCueIndex()
        resetRealtimeTranslationQueue()
        setManualTranslationAction(null)
        setManualMergeAction(null)
        resetManualMergeTarget()
        isLiveCapture = true
        isPartialCapture = false
        loadingSubtitleName = subtitleName?.takeIf { it.isNotBlank() }
        cues = emptyList()
        refreshTranslationProgress()
        prefetchedCues = emptyList()
        completedLiveCues.clear()
        activeLiveCues.clear()
        completeExtractionLoaded = false
        mutableStatus = LearningSubtitleStatus.LOADING
    }

    /**
     * Closes currently visible live cues at the pre-seek position so they cannot be stretched
     * across an interval that was skipped and never captured.
     */
    fun finishLiveCaptureAt(positionMs: Long) {
        if (!isLiveCapture || activeLiveCues.isEmpty()) return
        val endMs = positionMs.coerceAtLeast(0L)
        activeLiveCues.forEach { (text, startMs) ->
            completedLiveCues += LearningSubtitleCue(
                startTimeMs = startMs,
                endTimeMs = maxOf(endMs, startMs + 1L),
                text = text,
            )
        }
        activeLiveCues.clear()
        publishCombined(completedLiveCues)
    }

    /** Captures only cues actually emitted during playback; seeking can leave gaps. */
    fun captureLiveCueGroup(texts: List<String>, positionMs: Long) {
        if (completeExtractionLoaded) return
        val timeMs = positionMs.coerceAtLeast(0L)
        lockDiagCapture(timeMs)
        val visibleTexts = texts.map(::normalizeLearningSubtitleText).filter { it.isNotEmpty() }.distinct()
        val visibleSet = visibleTexts.toSet()
        activeLiveCues.toMap().forEach { (text, startMs) ->
            if (text !in visibleSet) {
                completedLiveCues += LearningSubtitleCue(startMs, timeMs.coerceAtLeast(startMs + 1L), text)
                activeLiveCues.remove(text)
            }
        }
        val newlyVisibleTexts = visibleTexts.filter { it !in activeLiveCues }
        newlyVisibleTexts.forEach { text -> activeLiveCues[text] = timeMs }
        // Realtime translation is network + merge work for a panel nobody can
        // see while locked; skip it and let cache restore fill in on return.
        if (uiVisibleState.value) {
            enqueueRealtimeTranslations(newlyVisibleTexts.map { text ->
                LearningSubtitleCue(timeMs, timeMs + 1_500L, text)
            })
        }
        val activeSnapshot = activeLiveCues.map { (text, startMs) ->
            LearningSubtitleCue(startMs, maxOf(timeMs + 1_500L, startMs + 1_500L), text)
        }
        publishCombined(completedLiveCues + activeSnapshot)
        if (cues.isNotEmpty()) {
            mutableStatus = LearningSubtitleStatus.PARTIAL
            loadingSubtitleName = null
        }
    }

    fun setStatus(newStatus: LearningSubtitleStatus) {
        invalidatePartialCueIndex()
        isLiveCapture = false
        isPartialCapture = false
        mutableStatus = newStatus
        if (newStatus != LearningSubtitleStatus.LOADING) loadingSubtitleName = null
        if (newStatus != LearningSubtitleStatus.READY) {
            cues = emptyList()
            refreshTranslationProgress()
        }
    }

    fun beginLoading(subtitleName: String? = null) {
        invalidatePartialCueIndex()
        resetRealtimeTranslationQueue(clearAction = true)
        resetManualMergeTarget()
        isLiveCapture = false
        isPartialCapture = false
        // Loading a new cue batch does not own the translation action lifecycle.
        // The player registers/replaces the action when a subtitle is selected; clearing it
        // here can leave a successfully loaded Sidecar subtitle with no manual action.
        translationGeneration += 1L
        isTranslating = false
        translationMessage = null
        subtitleName?.takeIf { it.isNotBlank() }?.let { loadingSubtitleName = it }
        cues = emptyList()
        refreshTranslationProgress()
        prefetchedCues = emptyList()
        completedLiveCues.clear()
        activeLiveCues.clear()
        completeExtractionLoaded = false
        mutableStatus = LearningSubtitleStatus.LOADING
    }

    fun markUnsupported() = setStatus(LearningSubtitleStatus.UNSUPPORTED)

    fun markError() = setStatus(LearningSubtitleStatus.ERROR)

    /**
     * Appends newly parsed timed cues without making the capture layer resend the full track
     * every 200 ms. Existing cues remain the canonical timeline entries.
     */
    fun appendPartialCues(newCues: List<LearningSubtitleCue>) {
        if (completeExtractionLoaded || newCues.isEmpty()) return
        isPartialCapture = true
        if (!uiVisibleState.value) {
            val pending = deferredAppendCues ?: mutableListOf<LearningSubtitleCue>()
                .also { deferredAppendCues = it }
            pending.addAll(newCues)
            return
        }
        lockDiagPublish()
        val validNewCues = newCues
            .map { cue -> cue.copy(
                text = normalizeLearningSubtitleText(cue.text),
                translationText = cue.translationText?.let(::normalizeLearningSubtitleText),
            ) }
            .filter { it.text.isNotBlank() && it.endTimeMs > it.startTimeMs }
            .sortedBy { it.startTimeMs }
        if (validNewCues.isEmpty()) return

        initializePartialCueIndex()
        val whitespace = Regex("\\s+")
        validNewCues.forEach { cue -> addPartialCueIncrementally(cue, whitespace) }

        // The index and duplicate matching are incremental; only the immutable Compose snapshot
        // is copied for publication. Existing entries are not re-merged or re-sorted.
        // The manual-merge pairing is applied here like on every other publish
        // path: this snapshot is rebuilt from the raw entries, so without it
        // the next live cue would wipe the merged second lines.
        cues = applyManualMergePairing(partialCueEntries.map { it.cue })
        refreshTranslationProgress()
        scheduleTranslationCacheRestore(cues)
        enqueueRealtimeTranslations(validNewCues)
        mutableStatus = LearningSubtitleStatus.PARTIAL
        loadingSubtitleName = null
    }

    /** Updates the visible list with cues discovered by embedded-track extraction. */
    fun updatePartial(newCues: List<LearningSubtitleCue>) {
        invalidatePartialCueIndex()
        if (completeExtractionLoaded) return
        isPartialCapture = true
        publishCombined(newCues
            .asSequence()
            .filter { it.text.isNotBlank() && it.endTimeMs > it.startTimeMs }
            .distinctBy { it.startTimeMs to it.text }
            .sortedBy { it.startTimeMs }
            .toList())
        mutableStatus = if (cues.isEmpty()) LearningSubtitleStatus.LOADING else LearningSubtitleStatus.PARTIAL
        if (cues.isNotEmpty()) loadingSubtitleName = null
    }

    fun update(newCues: List<LearningSubtitleCue>) {
        if (!uiVisibleState.value) {
            deferredUpdateCues = newCues
            return
        }
        lockDiagPublish()
        invalidatePartialCueIndex()
        isLiveCapture = false
        isPartialCapture = false
        completeExtractionLoaded = true
        val translatedPartialCues = prefetchedCues
        prefetchedCues = emptyList()
        completedLiveCues.clear()
        activeLiveCues.clear()
        cues = applyManualMergePairing(mergeCueLists(newCues, translatedPartialCues))
        refreshTranslationProgress()
        scheduleTranslationCacheRestore(cues)
        mutableStatus = if (cues.isEmpty()) LearningSubtitleStatus.UNSUPPORTED else LearningSubtitleStatus.READY
        loadingSubtitleName = null
    }

    fun clear() {
        deferredCombinedLive = null
        deferredAppendCues = null
        deferredUpdateCues = null
        invalidatePartialCueIndex()
        resetRealtimeTranslationQueue(clearAction = true)
        setManualTranslationAction(null)
        setManualMergeAction(null)
        resetManualMergeTarget()
        isLiveCapture = false
        isPartialCapture = false
        manualTranslationEnabled = true
        manualTranslationDisabledMessage = null
        translationMessage = null
        isTranslating = false
        completeExtractionLoaded = false
        prefetchedCues = emptyList()
        cues = emptyList()
        refreshTranslationProgress()
        completedLiveCues.clear()
        activeLiveCues.clear()
        loadingSubtitleName = null
        mutableStatus = LearningSubtitleStatus.NONE
    }
}

/**
 * Builds a prefix maximum of cue end times. Subtitle cues are ordered by start time, but their
 * end times are not necessarily ordered: overlapping cues can outlive cues that start later.
 * The prefix maximum lets the active-cue lookup stop as soon as no earlier cue can still be active.
 */
internal fun buildLearningSubtitlePrefixMaxEndMs(
    cues: List<LearningSubtitleCue>,
): List<Long> {
    if (cues.isEmpty()) return emptyList()
    val prefixMaxEndMs = ArrayList<Long>(cues.size)
    var maxEndMs = Long.MIN_VALUE
    cues.forEach { cue ->
        maxEndMs = maxOf(maxEndMs, cue.endTimeMs)
        prefixMaxEndMs.add(maxEndMs)
    }
    return prefixMaxEndMs
}

/**
 * The longest span a single cue may claim as currently playing in position
 * lookups. Captured tracks occasionally carry one cue whose end time stretches
 * across a long dialogue gap (a long-hanging source cue or a parser-stretched
 * end); unbounded, that cue wins every gap lookup and the follow position
 * keeps snapping back to it. The stored cue times are untouched — only the
 * "is it playing now" judgement is bounded.
 */
private const val LEARNING_SUBTITLE_MAX_ACTIVE_SPAN_MS = 20_000L

internal fun learningSubtitleEffectiveEndMs(cue: LearningSubtitleCue): Long =
    minOf(cue.endTimeMs, cue.startTimeMs + LEARNING_SUBTITLE_MAX_ACTIVE_SPAN_MS)


/**
 * Returns the most recently started cue active at [positionMs].
 *
 * [cues] must be sorted by startTimeMs and [prefixMaxEndMs] must be built for that same list.
 * Lookup is O(log n + k), where k is the number of overlapping candidates inspected.
 */
internal fun findLearningSubtitleIndex(
    cues: List<LearningSubtitleCue>,
    prefixMaxEndMs: List<Long>,
    positionMs: Long,
): Int {
    if (cues.isEmpty() || prefixMaxEndMs.size != cues.size) return -1

    var low = 0
    var high = cues.lastIndex
    var candidate = -1
    while (low <= high) {
        val middle = (low + high) ushr 1
        if (cues[middle].startTimeMs <= positionMs) {
            candidate = middle
            low = middle + 1
        } else {
            high = middle - 1
        }
    }
    if (candidate < 0) return -1

    for (index in candidate downTo 0) {
        if (prefixMaxEndMs[index] <= positionMs) break
        val cue = cues[index]
        if (learningSubtitleEffectiveEndMs(cue) > positionMs) return index
    }
    return -1
}

/** Convenience overload for callers that do not repeatedly query the same cue list. */
internal fun findLearningSubtitleIndex(
    cues: List<LearningSubtitleCue>,
    positionMs: Long,
): Int = findLearningSubtitleIndex(
    cues = cues,
    prefixMaxEndMs = buildLearningSubtitlePrefixMaxEndMs(cues),
    positionMs = positionMs,
)

/**
 * Identifies source-language lines in a multiline cue. Bilingual tracks commonly put the
 * original first and the translation below it. Lines using a different writing system remain
 * visible but are not word-highlighted; multiple original lines in the same script still are.
 */
internal fun learningSubtitleHighlightableLines(lines: List<String>): List<Boolean> {
    val scripts = lines.map(::learningSubtitleScript)
    val sourceScript = scripts.firstOrNull { it != LearningSubtitleScript.Unknown }
        ?: return lines.map { true }
    return scripts.map { it == sourceScript }
}

/** True when the line's dominant script is written right-to-left (Arabic, Hebrew). */
internal fun learningSubtitleLineIsRtl(line: String): Boolean =
    when (learningSubtitleScript(line)) {
        LearningSubtitleScript.Arabic, LearningSubtitleScript.Hebrew -> true
        else -> false
    }

private enum class LearningSubtitleScript {
    Latin, Cyrillic, Arabic, Hebrew, Korean, Devanagari, Thai, Other, Unknown,
}

private fun learningSubtitleScript(line: String): LearningSubtitleScript {
    var hasHangul = false
    val counts = mutableMapOf<LearningSubtitleScript, Int>()
    line.forEach { char ->
        val code = char.code
        val script = when {
            // Han and kana scripts do not provide reliable whitespace word boundaries.
            // Keep those lines visible but exclude them from estimated word highlighting.
            code in 0x3040..0x30FF || code in 0x31F0..0x31FF -> LearningSubtitleScript.Unknown
            code in 0xAC00..0xD7AF || code in 0x1100..0x11FF || code in 0x3130..0x318F -> {
                hasHangul = true
                LearningSubtitleScript.Korean
            }
            code in 0x3400..0x4DBF || code in 0x4E00..0x9FFF || code in 0xF900..0xFAFF -> LearningSubtitleScript.Unknown
            code in 0x0041..0x024F || code in 0x1E00..0x1EFF -> LearningSubtitleScript.Latin
            code in 0x0400..0x052F || code in 0x2DE0..0x2DFF || code in 0xA640..0xA69F -> LearningSubtitleScript.Cyrillic
            code in 0x0600..0x06FF || code in 0x0750..0x077F || code in 0x08A0..0x08FF ||
                code in 0xFB50..0xFDFF || code in 0xFE70..0xFEFF -> LearningSubtitleScript.Arabic
            code in 0x0590..0x05FF -> LearningSubtitleScript.Hebrew
            code in 0x0900..0x097F -> LearningSubtitleScript.Devanagari
            code in 0x0E00..0x0E7F -> LearningSubtitleScript.Thai
            char.isLetter() -> LearningSubtitleScript.Other
            else -> null
        }
        if (script != null) counts[script] = (counts[script] ?: 0) + 1
    }
    if (hasHangul) return LearningSubtitleScript.Korean
    return counts.maxByOrNull { it.value }?.key ?: LearningSubtitleScript.Unknown
}

/**
 * Estimates the active whitespace-delimited word from a cue's overall timing.
 *
 * Most subtitle formats only provide sentence-level timestamps. For Latin words we use a
 * lightweight syllable estimate rather than raw character count, then add a small pause weight
 * for punctuation. Other whitespace-delimited writing systems retain a character-based fallback.
 * This remains an estimate, not source-provided word timing.
 */
private fun estimatedLearningWordWeight(token: String): Float {
    val letters = token.lowercase().filter { it.isLetter() }
    if (letters.isEmpty()) return 1f

    val script = learningSubtitleScript(letters)
    if (script != LearningSubtitleScript.Latin) return letters.length.coerceAtLeast(1).toFloat()

    val vowelGroups = Regex("[aeiouy]+").findAll(letters).count()
    var syllables = vowelGroups.coerceAtLeast(1)
    // A final silent "e" usually does not form a syllable, except common consonant + "le" endings.
    if (letters.length > 2 && letters.endsWith("e") && !letters.endsWith("le") && syllables > 1) {
        syllables--
    }
    if (letters.endsWith("le") && letters.length > 2 &&
        letters[letters.lastIndex - 2] !in "aeiouy"
    ) {
        syllables++
    }
    if (letters.endsWith("ed") && letters.length > 3 &&
        letters[letters.lastIndex - 2] !in "td"
    ) {
        syllables = (syllables - 1).coerceAtLeast(1)
    }

    val punctuationWeight = when {
        token.endsWith("...") || token.endsWith("…") -> 0.65f
        token.endsWith(".") || token.endsWith("!") || token.endsWith("?") -> 0.45f
        token.endsWith(",") || token.endsWith(";") || token.endsWith(":") -> 0.2f
        else -> 0f
    }
    return syllables.toFloat() + punctuationWeight
}

private data class LearningSubtitleWord(
    val highlightRange: IntRange,
    val weightToken: String,
    val pauseAfterWeight: Float = 0f,
)

/**
 * Recognizes the shape of common SDH annotations without maintaining a vocabulary list.
 * Multi-word annotations are conventionally lowercase (for example "speaking softly");
 * a capitalized single word (for example "Chuckles") is also accepted. Language tags
 * start lowercase and name a capitalized language (for example "in Sindarin",
 * "speaking Elvish"). A normal sentence such as "[I don't know]" is therefore not
 * mistaken for an annotation.
 */
private fun isSubtitleAnnotation(match: String): Boolean {
    val content = match.drop(1).dropLast(1).trim()
    if (content.isEmpty() || content.any { it.isDigit() || it in ".,!?;:" }) return false
    val words = Regex("[\\p{L}]+(?:['’\\-][\\p{L}]+)*").findAll(content).map { it.value }.toList()
    if (words.isEmpty() || words.size > 8) return false
    val lettersOnly = content.filter { it.isLetter() }
    if (lettersOnly == lettersOnly.lowercase() || words.size == 1) return true
    // Language-tag shape: first word lowercase, the rest capitalized or
    // lowercase, no contractions ("in Sindarin", "whispering in Spanish").
    return words.first() == words.first().lowercase() &&
        words.none { '\'' in it || '’' in it } &&
        words.drop(1).all { word ->
            word == word.lowercase() ||
                (word.first().isUpperCase() && word.drop(1) == word.drop(1).lowercase())
        }
}

/** Finds lexical words rather than treating every non-whitespace token as a word. */
private fun learningSubtitleWords(text: String): List<LearningSubtitleWord> {
    val result = mutableListOf<LearningSubtitleWord>()
    // Only remove bracketed SDH-style annotations when the same cue also contains
    // spoken text. A cue consisting solely of "[chuckles]" remains highlightable.
    val annotationMatches = Regex("""\[[^\]\r\n]+\]|\([^\)\r\n]+\)|（[^）\r\n]+）""").findAll(text)
        .filter { isSubtitleAnnotation(it.value) }
        .toList()
    val textOutsideAnnotations = buildString {
        var cursor = 0
        annotationMatches.forEach { match ->
            append(text.substring(cursor, match.range.first))
            append(' ')
            cursor = match.range.last + 1
        }
        append(text.substring(cursor))
    }
    val hasWordsOutsideAnnotations = annotationMatches.isNotEmpty() &&
        Regex("[\\p{L}\\p{N}]+").containsMatchIn(textOutsideAnnotations)
    val excludedAnnotationRanges = buildList {
        if (hasWordsOutsideAnnotations) addAll(annotationMatches.map { it.range })
        // Recognize a titled speaker name in square brackets at the start of a cue,
        // optionally preceded by the dialogue dash (for example "-[Dr. Garvin]").
        // Require spoken text after the label so a label-only cue remains untouched.
        Regex("""^[ \t]*-?[ \t]*(\[(?i:dr|doctor|prof|professor|mr|mrs|ms|miss|mx|rev)\.?[ \t]+[\p{Lu}][\p{L}'’\-]*(?:[ \t]+[\p{Lu}][\p{L}'’\-]*)*\])[ \t]+(?=\p{L})""")
            .find(text)
            ?.groups
            ?.get(1)
            ?.range
            ?.let(::add)
        // Also recognize an uppercase speaker label followed by a colon.
        // Keep the original text and its character offsets unchanged.
        Regex("""^[ \\t]*[A-Z][A-Z0-9.]*(?:[ \\t]+[A-Z][A-Z0-9.]*){0,3}:[ \\t]*""")
            .find(text)
            ?.range
            ?.let(::add)
        // Titlecase speaker labels are the anime-subtitle convention
        // ("Swordsman: ...", "Master Jinshi: ..."). One to three
        // capitalized words and a colon at the cue start, with spoken
        // text after, are excluded from highlighting and tap lookup;
        // display and translation keep the label.
        // A cue can carry two speakers ("- Tanjiro: Now?\n- Urokodaki:
        // Terrible!"), so match at every line start, not only the first.
        Regex("""(?m)^[ \t]*-?[ \t]*[\p{Lu}][\p{L}'’\-]*(?:[ \t]+[\p{Lu}][\p{L}'’\-]*){0,2}:\s+(?=\p{L})""")
            .findAll(text)
            .forEach { add(it.range) }
    }
    val tokenMatches = Regex("\\S+").findAll(text).toList()
    tokenMatches.forEachIndexed { tokenIndex, tokenMatch ->
        val token = tokenMatch.value
        val tokenStart = tokenMatch.range.first
        var index = 0
        while (index < token.length) {
            // Skip subtitle styling markup (ASS override blocks, HTML tags and entities).
            if (token[index] == '{') {
                val close = token.indexOf('}', index + 1)
                if (close > index && token.substring(index + 1, close).startsWith("\\")) {
                    index = close + 1
                    continue
                }
            }
            if (token[index] == '<') {
                val close = token.indexOf('>', index + 1)
                if (close > index) {
                    val tag = token.substring(index + 1, close)
                    if (tag.firstOrNull()?.let { it.isLetter() || it == '/' || it == '!' } == true) {
                        index = close + 1
                        continue
                    }
                }
            }
            if (token[index] == '&') {
                val semicolon = token.indexOf(';', index + 1)
                if (semicolon > index + 1 &&
                    token.substring(index + 1, semicolon).all { it.isLetterOrDigit() || it == '#' }
                ) {
                    index = semicolon + 1
                    continue
                }
            }

            // Skip common UTF-8 decoding artifacts without discarding adjacent real words.
            val artifactLength = when {
                token.startsWith("â™ª", index) -> 3
                token.startsWith("â€™", index) || token.startsWith("â€œ", index) -> 3
                token.startsWith("â€", index) || token.startsWith("ï¿½", index) -> 3
                token.startsWith("Ã", index) || token.startsWith("Â", index) -> 2
                token[index] == '\uFFFD' -> 1
                else -> 0
            }
            if (artifactLength > 0) {
                index = (index + artifactLength).coerceAtMost(token.length)
                continue
            }
            val absoluteIndex = tokenStart + index
            if (excludedAnnotationRanges.any { absoluteIndex in it }) {
                index++
                continue
            }
            if (!token[index].isLetterOrDigit()) {
                index++
                continue
            }

            val wordStart = index
            var wordEnd = index + 1
            while (wordEnd < token.length) {
                val char = token[wordEnd]
                when {
                    char.isLetterOrDigit() || char.isSubtitleCombiningMark() -> wordEnd++
                    (char == '\'' || char == '’' || char == '-' || char == '‐' || char == '‑') &&
                        wordEnd + 1 < token.length &&
                        token[wordEnd - 1].isLetterOrDigit() &&
                        token[wordEnd + 1].isLetterOrDigit() -> wordEnd++
                    else -> break
                }
            }
            val word = token.substring(wordStart, wordEnd)
            // Pure numbers (15, 2024) contain no letters, so the script gate
            // classifies them as Unknown and would drop them — but they are
            // spoken words and must take part in highlighting like any other.
            val isNumberWord = word.any { it.isDigit() } &&
                word.all {
                    it.isDigit() || it == '\'' || it == '’' || it == '-' || it == '‐' || it == '‑'
                }
            if (learningSubtitleScript(word) != LearningSubtitleScript.Unknown || isNumberWord) {
                // A percent sign directly after a number belongs to the same
                // spoken token ("15%" reads as one unit), so box it together.
                val highlightEnd =
                    if (isNumberWord && token.getOrNull(wordEnd) == '%') wordEnd + 1 else wordEnd
                result += LearningSubtitleWord(
                    highlightRange = (tokenStart + wordStart)..(tokenStart + highlightEnd - 1),
                    weightToken = token.substring(wordStart),
                    // Line breaks are not all equivalent: a completed sentence usually
                    // has a longer spoken pause than a comma or a visual wrap without punctuation.
                    pauseAfterWeight = if (tokenIndex < tokenMatches.lastIndex) {
                        estimatedLearningLineBreakPause(
                            text = text,
                            currentWordEnd = tokenMatch.range.last,
                            nextWordStart = tokenMatches[tokenIndex + 1].range.first,
                        )
                    } else 0f,
                )
            }
            index = wordEnd
        }
    }
    return result
}

/**
 * Estimates the pause represented by a subtitle line break.
 *
 * Sentence-ending punctuation indicates a stronger phrase boundary than a comma;
 * an unpunctuated break is treated as a lighter visual/phrase break. Repeated newlines
 * add a little extra pause without allowing malformed subtitle spacing to dominate timing.
 */
private fun estimatedLearningLineBreakPause(
    text: String,
    currentWordEnd: Int,
    nextWordStart: Int,
): Float {
    val separator = text.substring(currentWordEnd + 1, nextWordStart)
    val lineBreakCount = separator.count { it == '\n' }
    if (lineBreakCount == 0) return 0f

    val lineStart = text.lastIndexOf('\n', currentWordEnd).let { it + 1 }
    val lineEnding = text.substring(lineStart, currentWordEnd + 1).trimEnd().lastOrNull()
    val phrasePause = when (lineEnding) {
        '.', '!', '?', '…' -> 2.2f
        ',', ';', ':' -> 1.2f
        '—', '–', '-' -> 1.0f
        else -> 0.7f
    }
    val extraBlankLinePause = (lineBreakCount - 1).coerceAtMost(2) * 0.75f
    return phrasePause + extraBlankLinePause
}

private fun Char.isSubtitleCombiningMark(): Boolean =
    code in 0x0300..0x036F || code in 0x1AB0..0x1AFF ||
        code in 0x1DC0..0x1DFF || code in 0x20D0..0x20FF || code in 0xFE20..0xFE2F

internal fun findLearningSubtitleWordRange(
    text: String,
    startTimeMs: Long,
    endTimeMs: Long,
    positionMs: Long,
): IntRange? {
    if (endTimeMs <= startTimeMs || positionMs < startTimeMs || positionMs >= endTimeMs) return null
    // Scripts without whitespace (for example Japanese or Chinese) do not expose reliable
    // word boundaries here, so we deliberately avoid inventing them.
    val words = learningSubtitleWords(text)
    if (words.isEmpty()) return null

    val weights = words.map {
        estimatedLearningWordWeight(it.weightToken) + it.pauseAfterWeight
    }
    val totalWeight = weights.sum()
    if (totalWeight <= 0f) return null

    // Playback position updates are discrete (and may arrive 100–250 ms apart).
    // Purely proportional weights can give short words such a tiny time slice that
    // the player jumps over them entirely. Reserve a small minimum slice for every
    // word, then distribute the remaining cue duration by pronunciation/pause weight.
    val cueDurationMs = (endTimeMs - startTimeMs).toFloat()
    val minimumWordDurationMs = minOf(120f, cueDurationMs / words.size)
    val distributableDurationMs =
        (cueDurationMs - minimumWordDurationMs * words.size).coerceAtLeast(0f)
    val elapsedMs = (positionMs - startTimeMs).toFloat().coerceAtLeast(0f)
    var consumedDurationMs = 0f
    words.forEachIndexed { index, word ->
        val wordDurationMs = minimumWordDurationMs +
            distributableDurationMs * (weights[index] / totalWeight)
        val nextDurationMs = consumedDurationMs + wordDurationMs
        if (elapsedMs < nextDurationMs) return word.highlightRange
        consumedDurationMs = nextDurationMs
    }
    return words.last().highlightRange
}


/** Returns the last captured cue whose start time is not after the playback position. */
internal fun findLatestLearningSubtitleIndexAtOrBefore(
    cues: List<LearningSubtitleCue>,
    positionMs: Long,
): Int {
    if (cues.isEmpty()) return -1
    var low = 0
    var high = cues.size
    while (low < high) {
        val middle = (low + high) ushr 1
        if (cues[middle].startTimeMs <= positionMs) {
            low = middle + 1
        } else {
            high = middle
        }
    }
    return low - 1
}

/**
 * Returns a useful list target for [positionMs], even when no subtitle cue is active.
 * During gaps, the closest neighboring cue is selected (preferring the upcoming cue on ties).
 */
internal fun findLearningSubtitleScrollIndex(
    cues: List<LearningSubtitleCue>,
    positionMs: Long,
): Int = findLearningSubtitleScrollIndex(
    cues = cues,
    prefixMaxEndMs = buildLearningSubtitlePrefixMaxEndMs(cues),
    positionMs = positionMs,
)

/**
 * Same lookup reusing a caller-built [prefixMaxEndMs] for [cues], so per-frame
 * callers do not rebuild the prefix list on every position update.
 */
internal fun findLearningSubtitleScrollIndex(
    cues: List<LearningSubtitleCue>,
    prefixMaxEndMs: List<Long>,
    positionMs: Long,
): Int {
    if (cues.isEmpty()) return -1
    val activeIndex = findLearningSubtitleIndex(cues, prefixMaxEndMs, positionMs)
    if (activeIndex >= 0) return activeIndex

    var low = 0
    var high = cues.size
    while (low < high) {
        val middle = (low + high) ushr 1
        if (cues[middle].startTimeMs <= positionMs) low = middle + 1 else high = middle
    }
    val nextIndex = low
    if (nextIndex == 0) return 0
    if (nextIndex >= cues.size) return cues.lastIndex

    val previous = cues[nextIndex - 1]
    val next = cues[nextIndex]
    val distanceFromPrevious = (positionMs - learningSubtitleEffectiveEndMs(previous)).coerceAtLeast(0L)
    val distanceToNext = (next.startTimeMs - positionMs).coerceAtLeast(0L)
    return if (distanceToNext <= distanceFromPrevious) nextIndex else nextIndex - 1
}


/**
 * Keeps the actual video aspect ratio for Language Learning layout.
 * Some sources (for example ultra-wide cinema and portrait clips) are wider/narrower
 * than the old 1.0..2.4 range. Clamping them to 2.4 made the video viewport disagree
 * with the PlayerView's own measured video bounds.
 */
/**
 * Live Capture navigation: active cue first, otherwise next captured cue; fall back
 * to the last cue before playback only when no upcoming cue has been captured.
 */
internal fun findLiveCaptureLearningSubtitleScrollIndex(
    cues: List<LearningSubtitleCue>,
    prefixMaxEndMs: List<Long>,
    positionMs: Long,
): Int {
    if (cues.isEmpty()) return -1
    val activeIndex = findLearningSubtitleIndex(cues, prefixMaxEndMs, positionMs)
    if (activeIndex >= 0) return activeIndex
    var low = 0
    var high = cues.size
    while (low < high) {
        val middle = (low + high) ushr 1
        if (cues[middle].startTimeMs <= positionMs) low = middle + 1 else high = middle
    }
    return if (low < cues.size) low else cues.lastIndex
}

internal fun resolveLearningVideoAspectRatio(width: Int, height: Int): Float {
    if (width <= 0 || height <= 0) return 16f / 9f
    return (width.toFloat() / height.toFloat()).coerceIn(0.5f, 3.0f)
}