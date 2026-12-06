package com.nuvio.app.features.player

import android.content.Context

internal actual object SubtitleRelayStore {
    private const val PreferencesName = "subtitle_relay"
    private const val BaseUrlKey = "base_url"
    private const val LastCodeKey = "last_code"

    private fun preferences() = PlayerSettingsStorage.applicationContext()
        ?.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)

    actual fun loadBaseUrl(): String? =
        preferences()?.getString(BaseUrlKey, null)?.takeIf { it.isNotBlank() }

    actual fun saveBaseUrl(url: String) {
        preferences()?.edit()?.putString(BaseUrlKey, url)?.apply()
    }

    actual fun loadLastCode(): String? =
        preferences()?.getString(LastCodeKey, null)?.takeIf { it.isNotBlank() }

    actual fun saveLastCode(code: String) {
        preferences()?.edit()?.putString(LastCodeKey, code)?.apply()
    }
}
