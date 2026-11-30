package io.github.miuzarte.scrcpyforandroid.widgets

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.sp
import io.github.miuzarte.scrcpyforandroid.R
import io.github.miuzarte.scrcpyforandroid.constants.UiSpacing
import io.github.miuzarte.scrcpyforandroid.models.SshTunnelConfig
import io.github.miuzarte.scrcpyforandroid.models.SshTunnelImportPayload
import io.github.miuzarte.scrcpyforandroid.nativecore.SshTunnelCredentialStore
import io.github.miuzarte.scrcpyforandroid.nativecore.SshTunnelCredentials
import io.github.miuzarte.scrcpyforandroid.pages.readTextFromUri
import io.github.miuzarte.scrcpyforandroid.scaffolds.SuperTextField
import io.github.miuzarte.scrcpyforandroid.services.AppRuntime
import io.github.miuzarte.scrcpyforandroid.services.LocalInputService
import io.github.miuzarte.scrcpyforandroid.ui.contextClick
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.preference.CheckboxLocation
import top.yukonga.miuix.kmp.preference.CheckboxPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme

@Composable
internal fun SshTunnelEditorSection(
    deviceId: String,
    config: SshTunnelConfig,
    onConfigChange: (SshTunnelConfig) -> Unit,
    onApplyImportedMeta: ((name: String, startScrcpy: Boolean, fullscreen: Boolean) -> Unit)? = null,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    var hasPrivateKey by remember(deviceId) {
        mutableStateOf(SshTunnelCredentialStore.hasPrivateKey(deviceId))
    }
    var hasWakeToken by remember(deviceId) {
        mutableStateOf(SshTunnelCredentialStore.hasWakeToken(deviceId))
    }

    var sshPortText by remember(deviceId, config.sshPort) {
        mutableStateOf(config.sshPort.toString())
    }
    var remotePortText by remember(deviceId, config.remoteBindPort) {
        mutableStateOf(config.remoteBindPort.toString())
    }
    var wakeWaitText by remember(deviceId, config.wakeWaitSeconds) {
        mutableStateOf(config.wakeWaitSeconds.toString())
    }

    val keyFilePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null || deviceId.isBlank()) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                val text = readTextFromUri(context, uri).trim()
                require(text.contains("PRIVATE KEY")) { "File does not look like an SSH private key" }
                SshTunnelCredentialStore.savePrivateKey(deviceId, text)
                hasPrivateKey = SshTunnelCredentialStore.hasPrivateKey(deviceId)
            }.onSuccess {
                AppRuntime.snackbar(R.string.ssh_private_key_saved)
            }.onFailure { e ->
                AppRuntime.snackbar(
                    R.string.ssh_import_failed,
                    e.message ?: e.javaClass.simpleName,
                )
            }
        }
    }

    CheckboxPreference(
        title = stringResource(R.string.ssh_tunnel_enable),
        summary = stringResource(R.string.ssh_tunnel_enable_summary),
        checkboxLocation = CheckboxLocation.End,
        checked = config.enabled,
        onCheckedChange = { enabled ->
            onConfigChange(config.copy(enabled = enabled))
        },
    )

    AnimatedVisibility(config.enabled) {
        Column(
            verticalArrangement = Arrangement.spacedBy(UiSpacing.ContentVertical),
        ) {
            TextButton(
                text = stringResource(R.string.ssh_import_clipboard_json),
                onClick = {
                    haptic.contextClick()
                    val clip = LocalInputService.getClipboardText(context).orEmpty()
                    runCatching {
                        val payload = SshTunnelImportPayload.parse(clip)
                        val parsedCfg = payload.toTunnelConfig()
                        if (deviceId.isNotBlank()) {
                            SshTunnelCredentialStore.saveAll(
                                deviceId,
                                SshTunnelCredentials(
                                    privateKeyPem = payload.privateKey,
                                    passphrase = payload.passphrase,
                                    wakeToken = payload.wakeToken,
                                ),
                            )
                            hasPrivateKey = SshTunnelCredentialStore.hasPrivateKey(deviceId)
                            hasWakeToken = SshTunnelCredentialStore.hasWakeToken(deviceId)
                        }
                        onConfigChange(parsedCfg)
                        onApplyImportedMeta?.invoke(
                            payload.name,
                            payload.startScrcpyOnConnect,
                            payload.openFullscreenOnStart,
                        )
                    }.onSuccess {
                        AppRuntime.snackbar(R.string.ssh_import_success)
                    }.onFailure { e ->
                        AppRuntime.snackbar(
                            R.string.ssh_import_failed,
                            e.message ?: e.javaClass.simpleName,
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(UiSpacing.ContentHorizontal),
            ) {
                SuperTextField(
                    value = config.sshHost,
                    onValueChange = { onConfigChange(config.copy(sshHost = it)) },
                    label = stringResource(R.string.ssh_host_label),
                    singleLine = true,
                    modifier = Modifier.weight(2f),
                )
                SuperTextField(
                    value = sshPortText,
                    onValueChange = { raw ->
                        val digits = raw.filter(Char::isDigit).take(5)
                        sshPortText = digits
                        digits.toIntOrNull()?.let { p ->
                            if (p in 1..65535) onConfigChange(config.copy(sshPort = p))
                        }
                    },
                    label = stringResource(R.string.ssh_port_label),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
            }

            SuperTextField(
                value = config.sshUser,
                onValueChange = { onConfigChange(config.copy(sshUser = it)) },
                label = stringResource(R.string.ssh_user_label),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            SuperTextField(
                value = config.hostKeyFingerprint,
                onValueChange = { onConfigChange(config.copy(hostKeyFingerprint = it)) },
                onFocusLost = {
                    onConfigChange(
                        config.copy(
                            hostKeyFingerprint = SshTunnelConfig.normalizeHostKeyFingerprint(
                                config.hostKeyFingerprint,
                            ),
                        ),
                    )
                },
                label = stringResource(R.string.ssh_host_fingerprint_label),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(UiSpacing.ContentHorizontal),
            ) {
                SuperTextField(
                    value = config.remoteBindHost,
                    onValueChange = { onConfigChange(config.copy(remoteBindHost = it)) },
                    label = stringResource(R.string.ssh_remote_host_label),
                    singleLine = true,
                    modifier = Modifier.weight(2f),
                )
                SuperTextField(
                    value = remotePortText,
                    onValueChange = { raw ->
                        val digits = raw.filter(Char::isDigit).take(5)
                        remotePortText = digits
                        digits.toIntOrNull()?.let { p ->
                            if (p in 1..65535) onConfigChange(config.copy(remoteBindPort = p))
                        }
                    },
                    label = stringResource(R.string.ssh_remote_port_label),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
            }

            Text(
                text = stringResource(
                    if (hasPrivateKey) R.string.ssh_private_key_status_saved
                    else R.string.ssh_private_key_status_missing,
                ),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = if (hasPrivateKey) colorScheme.primary else colorScheme.onSurfaceVariantSummary,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(UiSpacing.ContentHorizontal),
            ) {
                TextButton(
                    text = stringResource(R.string.ssh_key_paste),
                    onClick = {
                        haptic.contextClick()
                        val clip = LocalInputService.getClipboardText(context).orEmpty().trim()
                        if (deviceId.isBlank() || !clip.contains("PRIVATE KEY")) {
                            AppRuntime.snackbar(R.string.ssh_private_key_invalid)
                        } else {
                            SshTunnelCredentialStore.savePrivateKey(deviceId, clip)
                            hasPrivateKey = SshTunnelCredentialStore.hasPrivateKey(deviceId)
                            AppRuntime.snackbar(R.string.ssh_private_key_saved)
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = stringResource(R.string.ssh_key_pick_file),
                    onClick = {
                        haptic.contextClick()
                        keyFilePicker.launch(arrayOf("*/*"))
                    },
                    modifier = Modifier.weight(1f),
                )
                if (hasPrivateKey) {
                    TextButton(
                        text = stringResource(R.string.ssh_key_clear),
                        onClick = {
                            haptic.contextClick()
                            SshTunnelCredentialStore.savePrivateKey(deviceId, "", "")
                            hasPrivateKey = false
                            AppRuntime.snackbar(R.string.ssh_private_key_cleared)
                        },
                        modifier = Modifier.weight(0.8f),
                    )
                }
            }

            SuperTextField(
                value = config.wakeUrl,
                onValueChange = { onConfigChange(config.copy(wakeUrl = it)) },
                label = stringResource(R.string.ssh_wake_url_label),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            SuperTextField(
                value = config.stopUrl,
                onValueChange = { onConfigChange(config.copy(stopUrl = it)) },
                label = stringResource(R.string.ssh_stop_url_label),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(UiSpacing.ContentHorizontal),
            ) {
                SuperTextField(
                    value = wakeWaitText,
                    onValueChange = { raw ->
                        val digits = raw.filter(Char::isDigit).take(2)
                        wakeWaitText = digits
                        digits.toIntOrNull()?.let { s ->
                            if (s in 3..60) onConfigChange(config.copy(wakeWaitSeconds = s))
                        }
                    },
                    label = stringResource(R.string.ssh_wake_wait_label),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = stringResource(
                        if (hasWakeToken) R.string.ssh_wake_token_replace
                        else R.string.ssh_wake_token_paste,
                    ),
                    onClick = {
                        haptic.contextClick()
                        val clip = LocalInputService.getClipboardText(context).orEmpty().trim()
                        if (deviceId.isBlank() || clip.isBlank()) {
                            AppRuntime.snackbar(R.string.ssh_wake_token_empty)
                        } else {
                            SshTunnelCredentialStore.saveWakeToken(deviceId, clip)
                            hasWakeToken = SshTunnelCredentialStore.hasWakeToken(deviceId)
                            AppRuntime.snackbar(R.string.ssh_wake_token_saved)
                        }
                    },
                    modifier = Modifier.weight(1.4f),
                )
            }

            if (config.stopUrl.isNotBlank()) {
                CheckboxPreference(
                    title = stringResource(R.string.ssh_auto_stop_on_disconnect),
                    checkboxLocation = CheckboxLocation.End,
                    checked = config.autoStopOnDisconnect,
                    onCheckedChange = { onConfigChange(config.copy(autoStopOnDisconnect = it)) },
                )
            }
        }
    }
}

@Composable
internal fun SshTunnelQuickImportCard(
    enabled: Boolean,
    onCreateEmpty: () -> Unit,
    onImportFromClipboard: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    Card {
        Column(
            modifier = Modifier.padding(UiSpacing.Large),
            verticalArrangement = Arrangement.spacedBy(UiSpacing.ContentVertical),
        ) {
            Text(
                text = stringResource(R.string.ssh_quick_card_title),
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.ssh_quick_card_summary),
                fontSize = 13.sp,
                color = colorScheme.onSurfaceVariantSummary,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(UiSpacing.ContentHorizontal),
            ) {
                TextButton(
                    text = stringResource(R.string.ssh_quick_import_button),
                    onClick = {
                        haptic.contextClick()
                        onImportFromClipboard()
                    },
                    enabled = enabled,
                    modifier = Modifier.weight(1.2f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
                TextButton(
                    text = stringResource(R.string.ssh_quick_new_button),
                    onClick = {
                        haptic.contextClick()
                        onCreateEmpty()
                    },
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
