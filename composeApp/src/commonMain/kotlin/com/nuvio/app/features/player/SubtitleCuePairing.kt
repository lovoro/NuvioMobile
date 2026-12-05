package com.nuvio.app.features.player

internal data class SubtitleCuePair(
    val sourceCue: LearningSubtitleCue,
    val targetCue: LearningSubtitleCue,
)

/**
 * Matches two subtitle tracks one-to-one. A target cue is never copied onto multiple source
 * cues. Real interval overlaps take precedence; only targets with no overlap may use the
 * small timestamp-drift fallback.
 */
internal fun pairSubtitleCuesOneToOne(
    sourceCues: List<LearningSubtitleCue>,
    targetCues: List<LearningSubtitleCue>,
    nearestToleranceMs: Long = 1_500L,
    allowNearestFallback: Boolean = true,
): List<SubtitleCuePair> {
    if (sourceCues.isEmpty() || targetCues.isEmpty()) return emptyList()

    data class Candidate(
        val sourceIndex: Int,
        val targetIndex: Int,
        val overlapMs: Long,
        val gapMs: Long,
        val centerDistanceMs: Long,
    )

    val candidates = mutableListOf<Candidate>()
    targetCues.forEachIndexed { targetIndex, target ->
        val overlappingSources = sourceCues.mapIndexedNotNull { sourceIndex, source ->
            val overlap = minOf(source.endTimeMs, target.endTimeMs) -
                maxOf(source.startTimeMs, target.startTimeMs)
            if (overlap > 0L) sourceIndex to overlap else null
        }
        if (overlappingSources.isNotEmpty()) {
            overlappingSources.forEach { (sourceIndex, overlap) ->
                val source = sourceCues[sourceIndex]
                val sourceCenter = source.startTimeMs + (source.endTimeMs - source.startTimeMs) / 2L
                val targetCenter = target.startTimeMs + (target.endTimeMs - target.startTimeMs) / 2L
                candidates += Candidate(
                    sourceIndex = sourceIndex,
                    targetIndex = targetIndex,
                    overlapMs = overlap,
                    gapMs = 0L,
                    centerDistanceMs = kotlin.math.abs(sourceCenter - targetCenter),
                )
            }
        } else if (allowNearestFallback) {
            val nearest = sourceCues.mapIndexed { sourceIndex, source ->
                val gap = when {
                    target.endTimeMs <= source.startTimeMs -> source.startTimeMs - target.endTimeMs
                    target.startTimeMs >= source.endTimeMs -> target.startTimeMs - source.endTimeMs
                    else -> 0L
                }
                val sourceCenter = source.startTimeMs + (source.endTimeMs - source.startTimeMs) / 2L
                val targetCenter = target.startTimeMs + (target.endTimeMs - target.startTimeMs) / 2L
                Candidate(
                    sourceIndex = sourceIndex,
                    targetIndex = targetIndex,
                    overlapMs = 0L,
                    gapMs = gap,
                    centerDistanceMs = kotlin.math.abs(sourceCenter - targetCenter),
                )
            }.minWithOrNull(
                compareBy<Candidate> { it.gapMs }
                    .thenBy { it.centerDistanceMs }
                    .thenBy { it.sourceIndex },
            )
            // A zero-gap boundary means the cues merely touch; do not attach one
            // subtitle to the cue immediately before or after it.
            if (nearest != null && nearest.gapMs in 1L..nearestToleranceMs) candidates += nearest
        }
    }

    val orderedCandidates = candidates.sortedWith(
        compareByDescending<Candidate> { it.overlapMs > 0L }
            .thenByDescending { it.overlapMs }
            .thenBy { it.gapMs }
            .thenBy { it.centerDistanceMs }
            .thenBy { it.sourceIndex }
            .thenBy { it.targetIndex },
    )
    val usedSources = mutableSetOf<Int>()
    val usedTargets = mutableSetOf<Int>()
    val pairs = mutableListOf<SubtitleCuePair>()
    orderedCandidates.forEach { candidate ->
        if (candidate.sourceIndex !in usedSources && candidate.targetIndex !in usedTargets) {
            usedSources += candidate.sourceIndex
            usedTargets += candidate.targetIndex
            pairs += SubtitleCuePair(
                sourceCue = sourceCues[candidate.sourceIndex],
                targetCue = targetCues[candidate.targetIndex],
            )
        }
    }
    return pairs.sortedBy { it.sourceCue.startTimeMs }
}

/**
 * Splits a target cue's text into sentence segments: line breaks first, then
 * sentence-ending punctuation. Returns one segment when the text cannot be
 * split safely, so callers can require an exact segment count before using it.
 */
internal fun splitTargetCueSegments(rawText: String): List<String> {
    val byLine = rawText.split(Regex("\\r\\n|\\n|\\\\N"))
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    if (byLine.size >= 2) return byLine
    val single = byLine.singleOrNull() ?: rawText.trim()
    if (single.isEmpty()) return emptyList()
    val bySentence = single.split(Regex("(?<=[。！？；!?])"))
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    return if (bySentence.size >= 2) bySentence else listOf(single)
}

/**
 * Post-processes one-to-one pairs for target cues that span several source
 * cues (subtitle tracks often merge two dialogue lines into one target cue).
 * When such a target also substantially covers neighbouring source cues that
 * received no target of their own, and its text splits into exactly as many
 * sentence segments as the source cues it covers, the segments are
 * redistributed in time order instead of leaving the whole text on the first
 * source cue. Conservative by design: any ambiguity (segment count mismatch,
 * a covered source already owning another target) leaves the pairs untouched.
 */
internal fun redistributeSpanningTargetCues(
    pairs: List<SubtitleCuePair>,
    sourceCues: List<LearningSubtitleCue>,
    minOverlapMs: Long = 500L,
    minSourceCoverage: Double = 0.4,
): Map<LearningSubtitleCue, String> {
    val result = mutableMapOf<LearningSubtitleCue, String>()
    pairs.forEach { pair -> result[pair.sourceCue] = pair.targetCue.text.trim() }
    if (pairs.isEmpty() || sourceCues.isEmpty()) return result
    val orderedSources = sourceCues.sortedBy { it.startTimeMs }
    val claimed = pairs.mapTo(mutableSetOf()) { it.sourceCue }
    pairs.sortedBy { it.sourceCue.startTimeMs }.forEach { pair ->
        val target = pair.targetCue
        val covered = orderedSources.filter { source ->
            val overlap = minOf(source.endTimeMs, target.endTimeMs) -
                maxOf(source.startTimeMs, target.startTimeMs)
            val duration = source.endTimeMs - source.startTimeMs
            overlap >= minOverlapMs && duration > 0L &&
                overlap.toDouble() >= duration.toDouble() * minSourceCoverage
        }
        if (covered.size < 2 || pair.sourceCue !in covered) return@forEach
        // Never steal text from a source cue that already owns another target.
        if (covered.any { it != pair.sourceCue && it in claimed }) return@forEach
        val segments = splitTargetCueSegments(target.text)
        if (segments.size != covered.size) return@forEach
        covered.forEachIndexed { index, source ->
            result[source] = segments[index]
            claimed += source
        }
    }
    return result
}

/**
 * Matches two subtitle tracks one-to-one IN ORDER: sources are processed in
 * timeline order and each may only claim a target that comes after the
 * previously claimed one. Subtitle tracks are sequential, so the correct
 * pairing never crosses; a purely overlap-greedy matcher, by contrast, lets
 * a later source steal an earlier source's target whenever the two tracks
 * were timed independently (one track lagging by roughly one cue makes each
 * target overlap the NEXT source more than its own), which shifts a whole
 * run of lines by one cue. Walking in order makes that cascade impossible.
 * Within the walk, real overlaps win; the small timestamp-drift fallback
 * applies only when no unclaimed in-range target overlaps the source.
 */
internal fun pairSubtitleCuesInOrder(
    sourceCues: List<LearningSubtitleCue>,
    targetCues: List<LearningSubtitleCue>,
    nearestToleranceMs: Long = 1_500L,
): List<SubtitleCuePair> {
    if (sourceCues.isEmpty() || targetCues.isEmpty()) return emptyList()
    val orderedSources = sourceCues.sortedBy { it.startTimeMs }
    val orderedTargets = targetCues.sortedBy { it.startTimeMs }
    val pairs = mutableListOf<SubtitleCuePair>()
    var nextTarget = 0
    for (source in orderedSources) {
        // Targets ending well before this source starts can never match it
        // or any later source (sources are in start order), so retire them.
        while (nextTarget < orderedTargets.size &&
            orderedTargets[nextTarget].endTimeMs < source.startTimeMs - nearestToleranceMs
        ) {
            nextTarget++
        }
        var bestOverlapIndex = -1
        var bestOverlapMs = 0L
        var bestOverlapCenterDistanceMs = Long.MAX_VALUE
        var bestFallbackIndex = -1
        var bestFallbackGapMs = Long.MAX_VALUE
        var bestFallbackCenterDistanceMs = Long.MAX_VALUE
        var scan = nextTarget
        while (scan < orderedTargets.size &&
            orderedTargets[scan].startTimeMs <= source.endTimeMs + nearestToleranceMs
        ) {
            val target = orderedTargets[scan]
            val overlapMs = minOf(source.endTimeMs, target.endTimeMs) -
                maxOf(source.startTimeMs, target.startTimeMs)
            val sourceCenter = source.startTimeMs + (source.endTimeMs - source.startTimeMs) / 2L
            val targetCenter = target.startTimeMs + (target.endTimeMs - target.startTimeMs) / 2L
            val centerDistanceMs = kotlin.math.abs(sourceCenter - targetCenter)
            if (overlapMs > 0L) {
                if (overlapMs > bestOverlapMs ||
                    (overlapMs == bestOverlapMs && centerDistanceMs < bestOverlapCenterDistanceMs)
                ) {
                    bestOverlapIndex = scan
                    bestOverlapMs = overlapMs
                    bestOverlapCenterDistanceMs = centerDistanceMs
                }
            } else {
                val gapMs = when {
                    target.endTimeMs <= source.startTimeMs -> source.startTimeMs - target.endTimeMs
                    target.startTimeMs >= source.endTimeMs -> target.startTimeMs - source.endTimeMs
                    else -> 0L
                }
                // A zero gap means the cues merely touch; do not attach a
                // subtitle to the cue immediately before or after it.
                if (gapMs in 1L..nearestToleranceMs &&
                    (gapMs < bestFallbackGapMs ||
                        (gapMs == bestFallbackGapMs && centerDistanceMs < bestFallbackCenterDistanceMs))
                ) {
                    bestFallbackIndex = scan
                    bestFallbackGapMs = gapMs
                    bestFallbackCenterDistanceMs = centerDistanceMs
                }
            }
            scan++
        }
        val chosenIndex = if (bestOverlapIndex >= 0) bestOverlapIndex else bestFallbackIndex
        if (chosenIndex >= 0) {
            pairs += SubtitleCuePair(
                sourceCue = source,
                targetCue = orderedTargets[chosenIndex],
            )
            nextTarget = chosenIndex + 1
        }
    }
    return pairs
}

/**
 * Pairs a complete source cue list with a manually chosen target cue list
 * (the learning panel's manual merge). Unlike the live-capture pairing, this
 * REPLACES each source cue's translation: the manually chosen track is the
 * authority for the second line, so a source cue with no match in the target
 * ends up with no translation instead of keeping a stale one.
 *
 * Pairing uses the order-preserving matcher: the two tracks of one episode
 * are often timed independently (per-scene drift of a second or two, plus
 * different cue segmentation), and only an in-order walk keeps a local
 * drift from cascading into a whole run of lines shifted by one cue.
 * Cues that already carry a paired translation image keep it untouched
 * (image targets are not merged through this text path).
 */
internal fun pairLearningSubtitlesWithTarget(
    sourceCues: List<LearningSubtitleCue>,
    targetCues: List<LearningSubtitleCue>,
): List<LearningSubtitleCue> {
    if (sourceCues.isEmpty() || targetCues.isEmpty()) return sourceCues
    val orderedSources = sourceCues.sortedBy { it.startTimeMs }
    fun cueKey(cue: LearningSubtitleCue): String =
        "${cue.startTimeMs}|${cue.endTimeMs}|${cue.text}"
    val pairs = pairSubtitleCuesInOrder(orderedSources, targetCues)
    val translationBySourceKey = mutableMapOf<String, String>()
    redistributeSpanningTargetCues(pairs, orderedSources).forEach { (source, text) ->
        translationBySourceKey[cueKey(source)] = text
    }
    return sourceCues.map { source ->
        if (source.translationImagePath != null) {
            source
        } else {
            source.copy(
                translationText = translationBySourceKey[cueKey(source)]
                    ?.takeIf { it.isNotBlank() },
            )
        }
    }
}

