package com.nuvio.app.features.wordbook

import android.content.Context
import android.content.SharedPreferences

internal actual object WordbookStorage {
    private const val preferencesName = "nuvio_wordbook"
    private const val entriesKey = "entries_json"

    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    actual fun loadRaw(): String? = preferences?.getString(entriesKey, null)

    actual fun saveRaw(raw: String) {
        preferences?.edit()?.putString(entriesKey, raw)?.apply()
    }
}
