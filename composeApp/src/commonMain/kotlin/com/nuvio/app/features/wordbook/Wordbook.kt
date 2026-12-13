package com.nuvio.app.features.wordbook

import com.nuvio.app.features.library.LibraryClock
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Built-in wordbook: words saved from the learning panel live in the app
 * itself (AnkiDroid stays as a secondary copy). One entry per word;
 * re-saving a word refreshes its example sentence and source instead of
 * creating a duplicate.
 */
@Serializable
data class WordbookEntry(
    val word: String,
    val phonetic: String = "",
    val translation: String = "",
    val definition: String = "",
    val sentenceEn: String = "",
    val sentenceZh: String = "",
    val source: String = "",
    val timeLabel: String = "",
    val savedAtMs: Long = 0L,
    val dueAtMs: Long = 0L,
    val intervalDays: Int = 0,
    val reviewCount: Int = 0,
    val mastered: Boolean = false,
    /** Last local change; cloud sync merge keeps the newer copy. */
    val updatedAtMs: Long = 0L,
    /** Tombstone so deletions propagate through cloud sync. */
    val deleted: Boolean = false,
)

enum class WordbookGrade {
    FORGOT,
    FUZZY,
    REMEMBERED,
}

internal expect object WordbookStorage {
    fun loadRaw(): String?
    fun saveRaw(raw: String)
}

object WordbookRepository {
    private const val DAY_MS = 24L * 60L * 60L * 1000L
    private val json = Json { ignoreUnknownKeys = true }

    /** All stored entries including deletion tombstones (for sync). */
    fun allEntries(): List<WordbookEntry> {
        val raw = WordbookStorage.loadRaw() ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<WordbookEntry>>(raw)
        }.getOrDefault(emptyList())
    }

    fun entries(): List<WordbookEntry> = allEntries().filterNot { it.deleted }

    private fun persist(entries: List<WordbookEntry>) {
        WordbookStorage.saveRaw(json.encodeToString(entries))
    }

    /** Saves or refreshes [entry]; returns the full list after the save. */
    fun save(entry: WordbookEntry): List<WordbookEntry> {
        val now = LibraryClock.nowEpochMs()
        val current = allEntries().toMutableList()
        val index = current.indexOfFirst { it.word.equals(entry.word, ignoreCase = true) }
        if (index >= 0) {
            val old = current[index]
            current[index] = old.copy(
                phonetic = entry.phonetic.ifBlank { old.phonetic },
                translation = entry.translation.ifBlank { old.translation },
                definition = entry.definition.ifBlank { old.definition },
                sentenceEn = entry.sentenceEn.ifBlank { old.sentenceEn },
                sentenceZh = entry.sentenceZh.ifBlank { old.sentenceZh },
                source = entry.source.ifBlank { old.source },
                timeLabel = entry.timeLabel.ifBlank { old.timeLabel },
                updatedAtMs = now,
                deleted = false,
            )
        } else {
            current.add(
                entry.copy(
                    savedAtMs = now,
                    dueAtMs = now + DAY_MS,
                    intervalDays = 0,
                    reviewCount = 0,
                    mastered = false,
                    updatedAtMs = now,
                    deleted = false,
                ),
            )
        }
        persist(current)
        WordbookSync.schedule()
        return current.filterNot { it.deleted }
    }

    fun delete(word: String): List<WordbookEntry> {
        val now = LibraryClock.nowEpochMs()
        val current = allEntries().map { entry ->
            if (entry.word.equals(word, ignoreCase = true)) {
                entry.copy(deleted = true, updatedAtMs = now)
            } else {
                entry
            }
        }
        persist(current)
        WordbookSync.schedule()
        return current.filterNot { it.deleted }
    }

    /**
     * Spaced repetition: forgot = tomorrow, fuzzy = 2 days,
     * remembered = interval x2 (first success 3 days).
     * Interval reaching 30 days marks the word mastered.
     */
    fun grade(word: String, grade: WordbookGrade): List<WordbookEntry> {
        val now = LibraryClock.nowEpochMs()
        val current = allEntries().map { entry ->
            if (!entry.word.equals(word, ignoreCase = true)) {
                entry
            } else {
                val interval = when (grade) {
                    WordbookGrade.FORGOT -> 1
                    WordbookGrade.FUZZY -> 2
                    WordbookGrade.REMEMBERED ->
                        if (entry.intervalDays <= 0) 3 else entry.intervalDays * 2
                }
                entry.copy(
                    intervalDays = interval,
                    dueAtMs = now + interval * DAY_MS,
                    reviewCount = entry.reviewCount + 1,
                    mastered = interval >= 30,
                    updatedAtMs = now,
                )
            }
        }
        persist(current)
        WordbookSync.schedule()
        return current.filterNot { it.deleted }
    }

    /** Replaces local storage with a merged sync result. */
    fun replaceAll(entries: List<WordbookEntry>) {
        persist(entries)
    }

    fun dueEntries(nowMs: Long = LibraryClock.nowEpochMs()): List<WordbookEntry> =
        entries().filter { !it.mastered && it.dueAtMs <= nowMs }
            .sortedBy { it.dueAtMs }
}
