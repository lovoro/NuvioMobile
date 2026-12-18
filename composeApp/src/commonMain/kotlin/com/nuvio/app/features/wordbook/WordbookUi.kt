package com.nuvio.app.features.wordbook

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nuvio.app.features.library.LibraryClock
import com.nuvio.app.features.player.WordSpeaker

private const val DAY_MS = 24L * 60L * 60L * 1000L

/**
 * Compact home entry: one slim row under the hero, above continue
 * watching. Colors follow the app theme (colorScheme), nothing hardcoded.
 */
@Composable
fun WordbookHomeCard(
    modifier: Modifier = Modifier,
    onOpen: () -> Unit,
    onReview: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val entries = remember { WordbookRepository.entries() }
    val dueCount = remember(entries) { WordbookRepository.dueEntries().size }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(64.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(colors.primaryContainer)
            .clickable { onOpen() }
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "生词本",
                style = MaterialTheme.typography.titleSmall,
                color = colors.onPrimaryContainer,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = if (dueCount > 0) {
                    "今日待复习 ${dueCount} 个 · 共 ${entries.size} 词"
                } else if (entries.isEmpty()) {
                    "看剧时点单词即可保存生词"
                } else {
                    "今日已复习完 · 共 ${entries.size} 词"
                },
                style = MaterialTheme.typography.bodySmall,
                color = colors.onPrimaryContainer.copy(alpha = 0.8f),
            )
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(colors.primary)
                .clickable { onReview() }
                .padding(horizontal = 18.dp, vertical = 8.dp),
        ) {
            Text(
                text = "复习",
                style = MaterialTheme.typography.labelLarge,
                color = colors.onPrimary,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

private enum class WordbookFilter { ALL, BY_SOURCE, MASTERED }

/**
 * Full-screen wordbook: list with filters plus a review mode.
 * Presented as a dialog so navigation stays untouched.
 */
@Composable
fun WordbookDialog(
    startInReview: Boolean = false,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var entries by remember { mutableStateOf(WordbookRepository.entries()) }
    var filter by remember { mutableStateOf(WordbookFilter.ALL) }
    var expandedWord by remember { mutableStateOf<String?>(null) }
    var reviewing by remember { mutableStateOf(startInReview) }
    var reviewQueue by remember {
        mutableStateOf(WordbookRepository.dueEntries())
    }
    var reviewIndex by remember { mutableStateOf(0) }
    var flipped by remember { mutableStateOf(false) }

    // Opening the wordbook pulls the cloud copy and merges it in.
    LaunchedEffect(Unit) {
        WordbookSync.syncNow()?.let { merged ->
            entries = merged
            if (!reviewing) reviewQueue = WordbookRepository.dueEntries()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = colors.background,
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (reviewing) "复习" else "生词本",
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.onBackground,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "关闭",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { onDismiss() }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
                Spacer(Modifier.height(12.dp))

                if (reviewing) {
                    val entry = reviewQueue.getOrNull(reviewIndex)
                    if (entry == null) {
                        Text(
                            text = if (reviewQueue.isEmpty()) {
                                "今日已复习完"
                            } else {
                                "本轮复习完成"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.onBackground,
                        )
                        Spacer(Modifier.height(16.dp))
                        WordbookPrimaryButton(text = "回到生词列表") {
                            reviewing = false
                        }
                    } else {
                        // Auto-pronounce each new review card.
                        LaunchedEffect(reviewIndex, entry.word) {
                            WordSpeaker.speak(entry.word)
                        }
                        Text(
                            text = "${reviewIndex + 1}/${reviewQueue.size}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(16.dp))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(colors.surfaceVariant)
                                .clickable { flipped = true }
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = entry.word,
                                style = MaterialTheme.typography.headlineMedium,
                                color = colors.onSurface,
                                fontWeight = FontWeight.Bold,
                            )
                            if (entry.phonetic.isNotBlank()) {
                                Text(
                                    text = "/${entry.phonetic}/",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = "🔊 发音",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.primary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable { WordSpeaker.speak(entry.word) }
                                    .padding(horizontal = 14.dp, vertical = 6.dp),
                            )
                            if (entry.sentenceEn.isNotBlank()) {
                                Spacer(Modifier.height(16.dp))
                                Text(
                                    text = blankOutWord(entry.sentenceEn, entry.word),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = colors.onSurface,
                                )
                            }
                            if (flipped) {
                                Spacer(Modifier.height(16.dp))
                                Text(
                                    text = entry.translation,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.onSurface,
                                    fontWeight = FontWeight.Bold,
                                )
                                if (entry.sentenceZh.isNotBlank()) {
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = entry.sentenceZh,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                                if (entry.source.isNotBlank()) {
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = listOf(entry.source, entry.timeLabel)
                                            .filter { it.isNotBlank() }
                                            .joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            } else {
                                Spacer(Modifier.height(16.dp))
                                Text(
                                    text = "点卡片翻面看释义",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            WordbookGradeButton("忘了", Modifier.weight(1f)) {
                                entries = WordbookRepository.grade(
                                    entry.word,
                                    WordbookGrade.FORGOT,
                                )
                                flipped = false
                                reviewIndex += 1
                            }
                            WordbookGradeButton("模糊", Modifier.weight(1f)) {
                                entries = WordbookRepository.grade(
                                    entry.word,
                                    WordbookGrade.FUZZY,
                                )
                                flipped = false
                                reviewIndex += 1
                            }
                            WordbookGradeButton("记得", Modifier.weight(1f)) {
                                entries = WordbookRepository.grade(
                                    entry.word,
                                    WordbookGrade.REMEMBERED,
                                )
                                flipped = false
                                reviewIndex += 1
                            }
                        }
                    }
                } else {
                    val dueCount = entries.count {
                        !it.mastered && it.dueAtMs <= LibraryClock.nowEpochMs()
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (dueCount > 0) {
                                "今日待复习 ${dueCount} 个 · 共 ${entries.size} 词"
                            } else {
                                "今日已复习完 · 共 ${entries.size} 词"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        if (dueCount > 0) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(colors.primary)
                                    .clickable {
                                        reviewQueue = WordbookRepository.dueEntries()
                                        reviewIndex = 0
                                        flipped = false
                                        reviewing = true
                                    }
                                    .padding(horizontal = 18.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    text = "开始复习",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.onPrimary,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        WordbookFilterChip("全部", filter == WordbookFilter.ALL) {
                            filter = WordbookFilter.ALL
                        }
                        WordbookFilterChip("按剧分组", filter == WordbookFilter.BY_SOURCE) {
                            filter = WordbookFilter.BY_SOURCE
                        }
                        WordbookFilterChip("已掌握", filter == WordbookFilter.MASTERED) {
                            filter = WordbookFilter.MASTERED
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    if (entries.isEmpty()) {
                        Text(
                            text = "还没有生词。看剧时点面板里的单词，保存到生词本。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            when (filter) {
                                WordbookFilter.ALL -> {
                                    items(entries.sortedByDescending { it.savedAtMs }) { entry ->
                                        WordbookEntryCard(
                                            entry = entry,
                                            expanded = expandedWord == entry.word,
                                            onToggle = {
                                                expandedWord =
                                                    if (expandedWord == entry.word) {
                                                        null
                                                    } else {
                                                        entry.word
                                                    }
                                            },
                                            onDelete = {
                                                entries = WordbookRepository.delete(entry.word)
                                            },
                                        )
                                    }
                                }
                                WordbookFilter.MASTERED -> {
                                    items(entries.filter { it.mastered }) { entry ->
                                        WordbookEntryCard(
                                            entry = entry,
                                            expanded = expandedWord == entry.word,
                                            onToggle = {
                                                expandedWord =
                                                    if (expandedWord == entry.word) {
                                                        null
                                                    } else {
                                                        entry.word
                                                    }
                                            },
                                            onDelete = {
                                                entries = WordbookRepository.delete(entry.word)
                                            },
                                        )
                                    }
                                }
                                WordbookFilter.BY_SOURCE -> {
                                    val grouped = entries.groupBy {
                                        it.source.ifBlank { "未知来源" }
                                    }
                                    grouped.forEach { (source, group) ->
                                        item(key = "source_${source}") {
                                            Text(
                                                text = "${source}（${group.size}）",
                                                style = MaterialTheme.typography.titleSmall,
                                                color = colors.onBackground,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(top = 6.dp),
                                            )
                                        }
                                        items(group) { entry ->
                                            WordbookEntryCard(
                                                entry = entry,
                                                expanded = expandedWord == entry.word,
                                                onToggle = {
                                                    expandedWord =
                                                        if (expandedWord == entry.word) {
                                                            null
                                                        } else {
                                                            entry.word
                                                        }
                                                },
                                                onDelete = {
                                                    entries =
                                                        WordbookRepository.delete(entry.word)
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WordbookEntryCard(
    entry: WordbookEntry,
    expanded: Boolean,
    onToggle: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.surfaceVariant)
            .clickable {
                // Auto-pronounce when expanding to view the word.
                if (!expanded) WordSpeaker.speak(entry.word)
                onToggle()
            }
            .padding(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = entry.word,
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = reviewStatusLabel(entry),
                style = MaterialTheme.typography.bodySmall,
                color = colors.primary,
            )
        }
        val subtitle = listOf(
            entry.phonetic.takeIf { it.isNotBlank() }?.let { "/${it}/" },
            entry.translation.takeIf { it.isNotBlank() },
        ).filterNotNull().joinToString(" · ")
        if (subtitle.isNotBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        if (entry.sentenceEn.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = entry.sentenceEn,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurface,
            )
        }
        val sourceLine = listOf(entry.source, entry.timeLabel)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
        if (sourceLine.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = sourceLine,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        if (expanded) {
            if (entry.definition.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = entry.definition,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurface,
                )
            }
            if (entry.sentenceZh.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = entry.sentenceZh,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "🔊 发音",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { WordSpeaker.speak(entry.word) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
                Text(
                    text = "删除",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.error,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { onDelete() }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun WordbookFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) colors.primary else colors.surfaceVariant)
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 7.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) colors.onPrimary else colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun WordbookGradeButton(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(colors.primaryContainer)
            .clickable { onClick() }
            .padding(vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            color = colors.onPrimaryContainer,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun WordbookPrimaryButton(
    text: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(colors.primary)
            .clickable { onClick() }
            .padding(horizontal = 22.dp, vertical = 12.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = colors.onPrimary,
            fontWeight = FontWeight.Bold,
        )
    }
}

private fun reviewStatusLabel(entry: WordbookEntry): String {
    if (entry.mastered) return "已掌握"
    val now = LibraryClock.nowEpochMs()
    if (entry.dueAtMs <= now) return "待复习"
    val days = ((entry.dueAtMs - now + DAY_MS - 1) / DAY_MS).coerceAtLeast(1)
    return "${days} 天后复习"
}

private fun blankOutWord(sentence: String, word: String): String {
    if (word.isBlank()) return sentence
    val index = sentence.lowercase().indexOf(word.lowercase())
    if (index < 0) return sentence
    return sentence.substring(0, index) +
        "______" +
        sentence.substring(index + word.length)
}
