package io.github.miuzarte.scrcpyforandroid.widgets

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.miuzarte.scrcpyforandroid.R
import io.github.miuzarte.scrcpyforandroid.constants.UiSpacing
import io.github.miuzarte.scrcpyforandroid.nativecore.ClawKitSsoSession
import io.github.miuzarte.scrcpyforandroid.scaffolds.SuperTextField
import io.github.miuzarte.scrcpyforandroid.ui.contextClick
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme

data class ClawKitSsoUiState(
    val session: ClawKitSsoSession = ClawKitSsoSession(),
    val busy: Boolean = false,
    val waitingBrowser: Boolean = false,
    val statusText: String = "",
)

@Composable
internal fun ClawKitSsoCard(
    state: ClawKitSsoUiState,
    enabled: Boolean,
    onBrowserSsoLogin: (serverBase: String) -> Unit,
    onPasswordLogin: (serverBase: String, username: String, password: String) -> Unit,
    onSyncNow: () -> Unit,
    onCancel: () -> Unit,
    onLogout: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    var showPasswordForm by remember { mutableStateOf(false) }
    var serverBase by remember(state.session.serverBase) { mutableStateOf(state.session.serverBase) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

    Card {
        Column(
            modifier = Modifier.padding(UiSpacing.Large),
            verticalArrangement = Arrangement.spacedBy(UiSpacing.ContentVertical),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(UiSpacing.Medium),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(
                            color = if (state.session.isSignedIn) Color(0xFF44C74F) else colorScheme.outline,
                            shape = CircleShape,
                        ),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (state.session.isSignedIn) {
                            stringResource(
                                R.string.sso_signed_in_title,
                                state.session.displayName.ifBlank { "Admin" },
                            )
                        } else {
                            stringResource(R.string.sso_card_title)
                        },
                        fontWeight = FontWeight.SemiBold,
                        color = colorScheme.onSurface,
                    )
                    Text(
                        text = when {
                            state.statusText.isNotBlank() -> state.statusText
                            state.session.isSignedIn && state.session.lastSyncSummary.isNotBlank() ->
                                state.session.lastSyncSummary
                            state.session.isSignedIn -> state.session.serverBase
                            else -> stringResource(R.string.sso_card_summary)
                        },
                        fontSize = 13.sp,
                        color = colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            if (state.busy) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(UiSpacing.ContentHorizontal),
                ) {
                    CircularProgressIndicator(progress = null)
                    Text(
                        text = state.statusText.ifBlank { stringResource(R.string.sso_syncing_hint) },
                        fontSize = 13.sp,
                        color = colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        text = stringResource(R.string.button_cancel),
                        onClick = {
                            haptic.contextClick()
                            onCancel()
                        },
                    )
                }
            } else if (state.session.isSignedIn) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(UiSpacing.ContentHorizontal),
                ) {
                    TextButton(
                        text = stringResource(R.string.sso_sync_now_button),
                        onClick = {
                            haptic.contextClick()
                            onSyncNow()
                        },
                        enabled = enabled,
                        modifier = Modifier.weight(1.3f),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                    )
                    TextButton(
                        text = stringResource(R.string.sso_logout_button),
                        onClick = {
                            haptic.contextClick()
                            onLogout()
                        },
                        enabled = enabled,
                        modifier = Modifier.weight(1f),
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(UiSpacing.ContentHorizontal),
                ) {
                    TextButton(
                        text = stringResource(R.string.sso_browser_login_button),
                        onClick = {
                            haptic.contextClick()
                            onBrowserSsoLogin(serverBase)
                        },
                        enabled = enabled,
                        modifier = Modifier.weight(1.3f),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                    )
                    TextButton(
                        text = stringResource(R.string.sso_password_toggle_button),
                        onClick = {
                            haptic.contextClick()
                            showPasswordForm = !showPasswordForm
                        },
                        enabled = enabled,
                        modifier = Modifier.weight(1f),
                    )
                }

                AnimatedVisibility(showPasswordForm) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(UiSpacing.ContentVertical),
                    ) {
                        SuperTextField(
                            value = serverBase,
                            onValueChange = { serverBase = it },
                            label = stringResource(R.string.sso_server_label),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        SuperTextField(
                            value = username,
                            onValueChange = { username = it },
                            label = stringResource(R.string.sso_username_label),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        SuperTextField(
                            value = password,
                            onValueChange = { password = it },
                            label = stringResource(R.string.sso_password_label),
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        TextButton(
                            text = stringResource(R.string.sso_password_submit_button),
                            onClick = {
                                haptic.contextClick()
                                val pwd = password
                                password = ""
                                onPasswordLogin(serverBase, username, pwd)
                            },
                            enabled = enabled && username.isNotBlank() && password.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                        )
                    }
                }
            }
        }
    }
}
