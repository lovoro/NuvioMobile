package com.nuvio.app.features.wordbook

import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.features.addons.httpRequestRaw
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Cloud sync for the built-in wordbook against wordbook.nuvio.cc.cd.
 * Auth is the Nuvio (Supabase) login token; the server isolates rows by
 * user id. Local storage stays the source of truth offline: sync merges
 * by word, newer updatedAtMs wins, deletions travel as tombstones.
 * Failures are silent; the next save/open retries.
 */
object WordbookSync {
    private const val BASE_URL = "https://wordbook.nuvio.cc.cd"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class WordsPayload(val entries: List<WordbookEntry> = emptyList())

    /** Fire-and-forget sync after a local change. */
    fun schedule() {
        scope.launch { syncNow() }
    }

    /** Pull, merge, push. Returns merged visible entries, or null offline/signed out. */
    suspend fun syncNow(): List<WordbookEntry>? {
        val token = AuthRepository.currentAccessToken() ?: return null
        return runCatching {
            val headers = mapOf(
                "Authorization" to "Bearer ${token}",
                "X-Supabase-Anon-Key" to AuthRepository.supabasePublishableKey(),
            )
            val getResponse = httpRequestRaw(
                method = "GET",
                url = "${BASE_URL}/api/words",
                headers = headers,
                body = "",
            )
            if (getResponse.status !in 200..299) return@runCatching null
            val remote = json.decodeFromString<WordsPayload>(
                getResponse.bodyBytes.decodeToString(),
            ).entries
            val merged = merge(WordbookRepository.allEntries(), remote)
            WordbookRepository.replaceAll(merged)
            val putResponse = httpRequestRaw(
                method = "PUT",
                url = "${BASE_URL}/api/words",
                headers = headers + ("Content-Type" to "application/json"),
                body = json.encodeToString(WordsPayload(merged)),
            )
            if (putResponse.status in 200..299) {
                val serverMerged = json.decodeFromString<WordsPayload>(
                    putResponse.bodyBytes.decodeToString(),
                ).entries
                val finalMerged = merge(merged, serverMerged)
                WordbookRepository.replaceAll(finalMerged)
                finalMerged.filterNot { it.deleted }
            } else {
                merged.filterNot { it.deleted }
            }
        }.getOrNull()
    }

    private fun merge(
        local: List<WordbookEntry>,
        remote: List<WordbookEntry>,
    ): List<WordbookEntry> {
        val byWord = LinkedHashMap<String, WordbookEntry>()
        for (entry in local + remote) {
            val key = entry.word.lowercase()
            val existing = byWord[key]
            if (existing == null || entry.updatedAtMs >= existing.updatedAtMs) {
                byWord[key] = entry
            }
        }
        return byWord.values.toList()
    }
}
