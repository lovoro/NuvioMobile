package com.nuvio.app.features.wordbook

import platform.Foundation.NSUserDefaults

internal actual object WordbookStorage {
    private const val entriesKey = "nuvio_wordbook_entries_json"

    actual fun loadRaw(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(entriesKey)

    actual fun saveRaw(raw: String) {
        NSUserDefaults.standardUserDefaults.setObject(raw, forKey = entriesKey)
    }
}
