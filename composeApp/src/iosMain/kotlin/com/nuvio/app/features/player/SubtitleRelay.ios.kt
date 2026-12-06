package com.nuvio.app.features.player

internal actual object SubtitleRelayStore {
    private var baseUrl: String? = null
    private var lastCode: String? = null

    actual fun loadBaseUrl(): String? = baseUrl

    actual fun saveBaseUrl(url: String) {
        baseUrl = url
    }

    actual fun loadLastCode(): String? = lastCode

    actual fun saveLastCode(code: String) {
        lastCode = code
    }
}
