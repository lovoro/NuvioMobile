package com.nuvio.app.features.player

import com.nuvio.app.features.autosync.AutoSyncTimelineRetimer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Aligns a manually picked merge target's timeline to the panel's current
 * source cues before the pairer runs ("align first, pair second").
 *
 * The alignment reuses the official AutoSync retimer — the same engine the
 * app uses to sync external subtitles against a reference track: it first
 * tries one constant delay, and when the drift is not uniform it discovers
 * an affine transform and retimes cue groups against the reference. Here the
 * panel's source track is the reference and the picked merge target is the
 * track being aligned, mirroring how AutoSync treats embedded tracks as the
 * trusted timeline.
 *
 * The retimed copy exists only inside the manual merge; no subtitle file,
 * the playing subtitle and the AutoSync feature itself are untouched. Any
 * doubt falls back to the raw target: too few cues, a retime the retimer
 * itself does not call confident, a size mismatch, or an alignment whose
 * in-order pairing would overlap less than the unaligned target's.
 */
internal suspend fun alignManualMergeTargetToSource(
    sourceCues: List<LearningSubtitleCue>,
    targetCues: List<LearningSubtitleCue>,
): List<LearningSubtitleCue> {
    if (sourceCues.size < MIN_MANUAL_MERGE_ALIGNMENT_CUES ||
        targetCues.size < MIN_MANUAL_MERGE_ALIGNMENT_CUES
    ) {
        return targetCues
    }
    val orderedTargets = targetCues.sortedBy { it.startTimeMs }
    return withContext(Dispatchers.Default) {
        runCatching {
            val result = AutoSyncTimelineRetimer.retime(
                reference = sourceCues.map { cue ->
                    SubtitleSyncCue(cue.startTimeMs, cue.endTimeMs, cue.text)
                },
                target = orderedTargets.map { cue ->
                    SubtitleSyncCue(cue.startTimeMs, cue.endTimeMs, cue.text)
                },
                coarseScale = 1.0,
                coarseInterceptMs = 0.0,
                discoverAlignment = true,
            )
            if (result == null || !result.confident || result.cues.size != orderedTargets.size) {
                return@runCatching targetCues
            }
            val retimed = orderedTargets.mapIndexed { index, cue ->
                val retimedCue = result.cues[index]
                cue.copy(
                    startTimeMs = retimedCue.startTimeMs,
                    endTimeMs = retimedCue.endTimeMs,
                )
            }.sortedBy { it.startTimeMs }
            val rawScore = manualMergePairingOverlapScore(sourceCues, targetCues)
            val retimedScore = manualMergePairingOverlapScore(sourceCues, retimed)
            if (retimedScore >= rawScore) retimed else targetCues
        }.getOrDefault(targetCues)
    }
}

/** Total overlap the order-preserving merge pairer achieves, in milliseconds. */
private fun manualMergePairingOverlapScore(
    sourceCues: List<LearningSubtitleCue>,
    targetCues: List<LearningSubtitleCue>,
): Long {
    return pairSubtitleCuesInOrder(sourceCues, targetCues).sumOf { pair ->
        maxOf(
            0L,
            minOf(pair.sourceCue.endTimeMs, pair.targetCue.endTimeMs) -
                maxOf(pair.sourceCue.startTimeMs, pair.targetCue.startTimeMs),
        )
    }
}

private const val MIN_MANUAL_MERGE_ALIGNMENT_CUES = 8
