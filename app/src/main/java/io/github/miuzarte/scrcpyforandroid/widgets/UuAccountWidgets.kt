package io.github.miuzarte.scrcpyforandroid.widgets

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Person
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.miuzarte.scrcpyforandroid.R
import io.github.miuzarte.scrcpyforandroid.constants.UiSpacing
import io.github.miuzarte.scrcpyforandroid.scaffolds.SuperTextField
import io.github.miuzarte.scrcpyforandroid.ui.contextClick
import top.yukonga.miuix.kmp.basic.*

@Composable
internal fun UuAccountAuthCard(
    state: ClawKitSsoUiState,
    enabled: Boolean,
    isHero: Boolean,
    onBrowserSsoLogin: (serverBase: String) -> Unit,
    onPasswordLogin: (serverBase: String, username: String, password: String) -> Unit,
    onSyncNow: () -> Unit,
    onCancel: () -> Unit,
    onLogout: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = rememberUuPalette()
    val haptic = LocalHapticFeedback.current
    var showPasswordForm by remember { mutableStateOf(false) }
    var serverBase by remember(state.session.serverBase) { mutableStateOf(state.session.serverBase) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val shape = RoundedCornerShape(16.dp)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(palette.card)
            .border(BorderStroke(0.5.dp, palette.cardBorder), shape)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(if (isHero) 46.dp else 44.dp)
                    .clip(CircleShape)
                    .background(
                        if (state.session.isSignedIn) palette.accentBlue
                        else palette.accentBlue.copy(alpha = 0.12f),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (state.session.isSignedIn) Icons.Rounded.Person else Icons.Rounded.Devices,
                    contentDescription = null,
                    tint = if (state.session.isSignedIn) Color.White else palette.accentBlue,
                    modifier = Modifier.size(24.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (state.session.isSignedIn) {
                        state.session.displayName.ifBlank { "ClawKit" }
                    } else {
                        stringResource(R.string.uu_login_title)
                    },
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.primaryText,
                )
                Text(
                    text = when {
                        state.statusText.isNotBlank() -> state.statusText
                        state.session.isSignedIn && state.session.lastSyncSummary.isNotBlank() ->
                            state.session.lastSyncSummary
                        state.session.isSignedIn -> state.session.serverBase
                        else -> stringResource(R.string.uu_login_subtitle)
                    },
                    fontSize = 13.sp,
                    color = palette.secondaryText,
                )
            }
        }

        if (state.busy) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(progress = null, modifier = Modifier.size(18.dp))
                Text(
                    text = state.statusText.ifBlank { stringResource(R.string.sso_syncing_hint) },
                    fontSize = 13.sp,
                    color = palette.secondaryText,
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
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1.3f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.accentBlue)
                        .clickable(enabled = enabled) {
                            haptic.contextClick()
                            onSyncNow()
                        }
                        .padding(vertical = 11.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.sso_sync_now_button),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.pillBg)
                        .clickable(enabled = enabled) {
                            haptic.contextClick()
                            onLogout()
                        }
                        .padding(vertical = 11.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.sso_logout_button),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.primaryText,
                    )
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.accentBlue)
                    .clickable(enabled = enabled) {
                        haptic.contextClick()
                        onBrowserSsoLogin(serverBase)
                    }
                    .padding(vertical = 13.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.sso_browser_login_button),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(enabled = enabled) {
                        haptic.contextClick()
                        showPasswordForm = !showPasswordForm
                    }
                    .padding(vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.sso_password_toggle_button),
                    fontSize = 13.sp,
                    color = palette.secondaryText,
                )
            }

            AnimatedVisibility(showPasswordForm) {
                Column(verticalArrangement = Arrangement.spacedBy(UiSpacing.ContentVertical)) {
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
                    val canSubmit = enabled && username.isNotBlank() && password.isNotBlank()
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (canSubmit) palette.accentBlue else palette.pillBg)
                            .clickable(enabled = canSubmit) {
                                haptic.contextClick()
                                val pwd = password
                                password = ""
                                onPasswordLogin(serverBase, username, pwd)
                            }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.sso_password_submit_button),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (canSubmit) Color.White else palette.mutedText,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun UuBottomNavBar(
    labels: List<String>,
    icons: List<ImageVector>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = rememberUuPalette()
    val haptic = LocalHapticFeedback.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(palette.bottomBarBg),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.5.dp)
                .background(palette.divider),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .height(58.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            labels.forEachIndexed { idx, label ->
                val selected = idx == selectedIndex
                val tint = if (selected) palette.accentBlue else palette.secondaryText
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable {
                            haptic.contextClick()
                            onSelect(idx)
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = icons[idx],
                        contentDescription = label,
                        tint = tint,
                        modifier = Modifier.size(23.dp),
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = label,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                        color = tint,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
