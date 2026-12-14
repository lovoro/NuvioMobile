package com.nuvio.app.features.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.player_relay_ai_instructions
import nuvio.composeapp.generated.resources.player_relay_copy_instructions
import nuvio.composeapp.generated.resources.player_relay_status_copied
import nuvio.composeapp.generated.resources.player_relay_close
import nuvio.composeapp.generated.resources.player_relay_code_label
import nuvio.composeapp.generated.resources.player_relay_fetch
import nuvio.composeapp.generated.resources.player_relay_status_fetch_failed
import nuvio.composeapp.generated.resources.player_relay_status_bad_code
import nuvio.composeapp.generated.resources.player_relay_status_fetching
import nuvio.composeapp.generated.resources.player_relay_status_login_required
import nuvio.composeapp.generated.resources.player_relay_status_no_cues
import nuvio.composeapp.generated.resources.player_relay_status_pending
import nuvio.composeapp.generated.resources.player_relay_status_upload_failed
import nuvio.composeapp.generated.resources.player_relay_status_uploaded
import nuvio.composeapp.generated.resources.player_relay_status_uploading
import nuvio.composeapp.generated.resources.player_relay_subtitle
import nuvio.composeapp.generated.resources.player_relay_upload
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/**
 * The subtitle relay dialog, reached from the import/export menu's third
 * entry. Upload sends the panel's current subtitle to the relay under a
 * fresh code (copied to the clipboard, ready to paste to Muse in chat);
 * fetch pulls the finished translation for a code and hands it to
 * [onFetched], which imports and selects it like a picked file.
 */
@Composable
internal fun SubtitleRelayDialog(
    uploadFileName: String,
    videoKey: String,
    episodeKey: String?,
    onDismiss: () -> Unit,
    onFetched: (ImportedSubtitleRecord) -> Unit,
    onBeforeUpload: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var code by remember { mutableStateOf(SubtitleRelayStore.loadLastCode().orEmpty()) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = { if (!busy) onDismiss() }) {
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    stringResource(Res.string.player_relay_subtitle),
                    style = MaterialTheme.typography.titleLarge,
                )
                Button(
                    enabled = !busy,
                    onClick = {
                        if (relayAccessToken() == null) {
                            scope.launch {
                                status = getString(Res.string.player_relay_status_login_required)
                            }
                            return@Button
                        }
                        val srt = buildLearningSubtitleSrt(PlayerLearningSubtitleState.cues)
                        if (srt.isBlank()) {
                            scope.launch { status = getString(Res.string.player_relay_status_no_cues) }
                            return@Button
                        }
                        // Remember the source track being translated as the
                        // series preference before the finished import
                        // replaces it on screen.
                        onBeforeUpload()
                        busy = true
                        scope.launch {
                            status = getString(Res.string.player_relay_status_uploading)
                            val newCode = generateRelayCode()
                            val uploadResult = runCatching {
                                uploadSubtitleToRelayWithToken(newCode, uploadFileName, srt, episodeKey)
                            }.getOrDefault(RelayUploadResult(0))
                            if (uploadResult.status in 200..299) {
                                SubtitleRelayStore.saveLastCode(newCode)
                                code = newCode
                                clipboard.setText(
                                    AnnotatedString(relayAiInstructions(DefaultRelayBaseUrl, newCode)),
                                )
                                status = getString(Res.string.player_relay_status_uploaded, newCode)
                            } else {
                                status = getString(Res.string.player_relay_status_upload_failed) +
                                    " (HTTP ${uploadResult.status}" +
                                    (uploadResult.reason?.let { ", ${it}" } ?: "") + ")"
                            }
                            busy = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(Res.string.player_relay_upload))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it },
                        label = { Text(stringResource(Res.string.player_relay_code_label)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            val copyCode = normalizeRelayCode(code)
                            if (!isValidRelayCode(copyCode)) {
                                scope.launch {
                                    status = getString(Res.string.player_relay_status_bad_code)
                                }
                                return@TextButton
                            }
                            scope.launch {
                                clipboard.setText(
                                    AnnotatedString(relayAiInstructions(DefaultRelayBaseUrl, copyCode)),
                                )
                                status = getString(Res.string.player_relay_status_copied)
                            }
                        },
                    ) {
                        Text(stringResource(Res.string.player_relay_copy_instructions), maxLines = 1)
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Start,
                ) {
                    Button(
                        enabled = !busy,
                        onClick = {
                            val fetchCode = normalizeRelayCode(code)
                            if (relayAccessToken() == null) {
                                scope.launch {
                                    status = getString(
                                        Res.string.player_relay_status_login_required,
                                    )
                                }
                                return@Button
                            }
                            if (!isValidRelayCode(fetchCode)) {
                                scope.launch { status = getString(Res.string.player_relay_status_bad_code) }
                                return@Button
                            }
                            busy = true
                            scope.launch {
                                status = getString(Res.string.player_relay_status_fetching)
                                    SubtitleRelayStore.saveLastCode(fetchCode)
                                when (val result = runCatching {
                                    fetchSubtitleFromRelayWithToken(fetchCode)
                                }.getOrNull()) {
                                    is RelayFetchResult.Ready -> {
                                        // Also file it in the cloud library so a
                                        // reinstall restores it automatically.
                                        if (!episodeKey.isNullOrBlank()) {
                                            runCatching {
                                                saveSubtitleToRelayLibrary(
                                                    episodeKey,
                                                    result.fileName,
                                                    result.bytes,
                                                )
                                            }
                                        }
                                        val record = runCatching {
                                            storeImportedSubtitleBytes(
                                                videoKey,
                                                result.fileName,
                                                result.bytes,
                                            )
                                        }
                                        busy = false
                                        record.fold(
                                            onSuccess = { onFetched(it) },
                                            onFailure = {
                                                status = getString(
                                                    Res.string.player_relay_status_fetch_failed,
                                                )
                                            },
                                        )
                                    }
                                    RelayFetchResult.Pending -> {
                                        status = getString(Res.string.player_relay_status_pending)
                                        busy = false
                                    }
                                    else -> {
                                        status = getString(Res.string.player_relay_status_fetch_failed)
                                        busy = false
                                    }
                                }
                            }
                        },
                    ) {
                        Text(stringResource(Res.string.player_relay_fetch))
                    }
                }
                status?.let { message ->
                    Text(
                        message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(enabled = !busy, onClick = onDismiss) {
                        Text(stringResource(Res.string.player_relay_close))
                    }
                }
            }
        }
    }
}

/**
 * The ready-to-paste instruction text for any AI chat: it carries the
 * relay read URL for [code] under [baseUrl] plus the standing bilingual
 * translation requirements, so the user sends one paste and nothing else.
 */
private suspend fun relayAiInstructions(baseUrl: String, code: String): String =
    getString(
        Res.string.player_relay_ai_instructions,
        baseUrl.trim().trimEnd('/') + "/api/inbox/" + code,
        code,
    )
