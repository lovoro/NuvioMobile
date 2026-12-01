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
    minOverlapMs: Long = 250L,
    minSourceCoverage: Double = 0.3,
    maxAdjacencyGapMs: Long = 500L,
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
        if (covered.isEmpty() || pair.sourceCue !in covered) return@forEach
        // Never steal text from a source cue that already owns another target.
        if (covered.any { it != pair.sourceCue && it in claimed }) return@forEach
        val segments = splitTargetCueSegments(target.text)
        var effectiveCovered = covered
        if (segments.size == covered.size + 1) {
            // Adjacency rescue: the target carries one more segment than the
            // sources it measurably covers. If exactly one unpaired immediate
            // neighbour sits within the gap tolerance without overlapping the
            // target, it almost certainly owns the extra segment (e.g. a short
            // shouted name right before the covered cue). Ambiguity — zero or
            // two qualifying neighbours — leaves the split untouched.
            val firstIndex = orderedSources.indexOf(covered.first())
            val lastIndex = orderedSources.indexOf(covered.last())
            val neighbours = listOfNotNull(
                orderedSources.getOrNull(firstIndex - 1),
                orderedSources.getOrNull(lastIndex + 1),
            ).filter { neighbour ->
                neighbour !in claimed && run {
                    val gap = when {
                        neighbour.endTimeMs <= target.startTimeMs ->
                            target.startTimeMs - neighbour.endTimeMs
                        neighbour.startTimeMs >= target.endTimeMs ->
                            neighbour.startTimeMs - target.endTimeMs
                        else -> -1L
                    }
                    gap in 0..maxAdjacencyGapMs
                }
            }
            if (neighbours.size == 1) {
                effectiveCovered = (covered + neighbours.single()).sortedBy { it.startTimeMs }
            }
        }
        if (segments.size != effectiveCovered.size) return@forEach
        effectiveCovered.forEachIndexed { index, source ->
            result[source] = segments[index]
            claimed += source
        }
    }
    return result
}

/**
 * The mirror image of the spanning split: one source cue whose dialogue the
 * target track expresses as several separate cues. One-to-one pairing keeps
 * only the single best target and the rest would silently vanish (target cues
 * are never shown on their own), so a leftover target cue that lies almost
 * entirely inside one source cue's span is appended to that source's
 * translation, in time order. A leftover that materially overlaps a second
 * source cue is left alone — it belongs to the spanning/split case, not here.
 */
internal fun mergeLeftoverTargetCues(
    translations: Map<LearningSubtitleCue, String>,
    pairs: List<SubtitleCuePair>,
    sourceCues: List<LearningSubtitleCue>,
    targetCues: List<LearningSubtitleCue>,
    minInsideRatio: Double = 0.7,
    maxOutsideRatio: Double = 0.3,
    minOverlapMs: Long = 250L,
): Map<LearningSubtitleCue, String> {
    if (targetCues.isEmpty() || sourceCues.isEmpty()) return translations
    val consumedTargets = pairs.mapTo(mutableSetOf()) { it.targetCue }
    val result = translations.toMutableMap()
    val orderedSources = sourceCues.sortedBy { it.startTimeMs }
    targetCues.filter { it !in consumedTargets }
        .sortedBy { it.startTimeMs }
        .forEach { target ->
            val duration = target.endTimeMs - target.startTimeMs
            if (duration <= 0L) return@forEach
            val overlaps = orderedSources.map { source ->
                source to (minOf(source.endTimeMs, target.endTimeMs) -
                    maxOf(source.startTimeMs, target.startTimeMs))
            }
            val hosts = overlaps.filter { (_, overlap) ->
                overlap >= minOverlapMs &&
                    overlap.toDouble() >= duration.toDouble() * minInsideRatio
            }
            if (hosts.size != 1) return@forEach
            val host = hosts.single().first
            val outsideMax = overlaps.filter { it.first != host }
                .maxOfOrNull { it.second } ?: 0L
            if (outsideMax.toDouble() > duration.toDouble() * maxOutsideRatio) {
                return@forEach
            }
            val existing = result[host]
            result[host] = if (existing.isNullOrBlank()) {
                target.text.trim()
            } else {
                existing.trimEnd() + "\n" + target.text.trim()
            }
        }
    return result
}

