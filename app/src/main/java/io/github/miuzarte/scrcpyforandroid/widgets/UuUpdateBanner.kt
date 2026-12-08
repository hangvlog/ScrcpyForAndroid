package io.github.miuzarte.scrcpyforandroid.widgets

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.miuzarte.scrcpyforandroid.BuildConfig
import io.github.miuzarte.scrcpyforandroid.R
import io.github.miuzarte.scrcpyforandroid.services.AppRuntime
import io.github.miuzarte.scrcpyforandroid.services.AppUpdateChecker
import io.github.miuzarte.scrcpyforandroid.services.AppUpdateInstaller
import io.github.miuzarte.scrcpyforandroid.ui.contextClick
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Text

@Composable
internal fun UuUpdateCard(
    hideWhenUpToDate: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = rememberUuPalette()
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val checkState by AppUpdateChecker.state.collectAsState()
    val installState by AppUpdateInstaller.state.collectAsState()

    val readyRelease = (checkState as? AppUpdateChecker.State.Ready)?.release
    val hasUpdate = readyRelease?.hasUpdate == true
    val installActive = installState !is AppUpdateInstaller.State.Idle

    if (hideWhenUpToDate && !hasUpdate && !installActive) {
        return
    }

    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(palette.card)
            .border(BorderStroke(0.5.dp, palette.cardBorder), shape)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (hasUpdate) palette.accentBlue else palette.onlineGreen),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = when {
                        hasUpdate && readyRelease != null ->
                            stringResource(R.string.update_available_title, readyRelease.latestVersion)
                        checkState is AppUpdateChecker.State.Checking ->
                            stringResource(R.string.update_checking_title)
                        else ->
                            stringResource(R.string.update_version_title, BuildConfig.VERSION_NAME)
                    },
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = when (val st = installState) {
                    is AppUpdateInstaller.State.Downloading -> {
                        val mbRead = st.bytesRead / (1024f * 1024f)
                        val mbTotal = st.totalBytes / (1024f * 1024f)
                        val pct = (st.progress * 100f).toInt()
                        if (st.totalBytes > 0L) {
                            stringResource(R.string.update_downloading_progress, pct, mbRead, mbTotal)
                        } else {
                            stringResource(R.string.update_downloading_unknown, mbRead)
                        }
                    }

                    is AppUpdateInstaller.State.Verifying -> stringResource(R.string.update_verifying_sha256)
                    is AppUpdateInstaller.State.ReadyToInstall ->
                        if (st.needsPermission) stringResource(R.string.update_tap_after_permission)
                        else stringResource(R.string.update_ready_install)

                    is AppUpdateInstaller.State.Error -> st.message
                    AppUpdateInstaller.State.Idle -> when {
                        hasUpdate && !readyRelease?.notes.isNullOrEmpty() ->
                            readyRelease!!.notes.first()
                        hasUpdate ->
                            stringResource(R.string.update_ready_subtitle)
                        checkState is AppUpdateChecker.State.Error ->
                            stringResource(R.string.update_check_failed_short)
                        checkState is AppUpdateChecker.State.Ready ->
                            stringResource(R.string.update_already_latest)
                        else ->
                            stringResource(R.string.update_tap_to_check)
                    }
                }
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = palette.secondaryText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            when (val st = installState) {
                is AppUpdateInstaller.State.Downloading -> {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.pillBg)
                            .clickable {
                                haptic.contextClick()
                                AppUpdateInstaller.cancel()
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.button_cancel),
                            fontSize = 13.sp,
                            color = palette.secondaryText,
                        )
                    }
                }

                is AppUpdateInstaller.State.Verifying -> {
                    CircularProgressIndicator(progress = null, modifier = Modifier.size(18.dp))
                }

                is AppUpdateInstaller.State.ReadyToInstall -> {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (readyRelease?.mandatory != true) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(palette.pillBg)
                                    .clickable {
                                        haptic.contextClick()
                                        AppUpdateInstaller.dismiss()
                                    }
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.button_cancel),
                                    fontSize = 13.sp,
                                    color = palette.secondaryText,
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.accentBlue)
                                .clickable {
                                    haptic.contextClick()
                                    AppUpdateInstaller.triggerInstall(context, st.apkFile, st.version, st.expectedSha256)
                                }
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.update_install_now_button),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color.White,
                            )
                        }
                    }
                }

                is AppUpdateInstaller.State.Error -> {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.pillBg)
                                .clickable {
                                    haptic.contextClick()
                                    AppUpdateInstaller.dismiss()
                                }
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.button_cancel),
                                fontSize = 13.sp,
                                color = palette.secondaryText,
                            )
                        }
                        if (hasUpdate && readyRelease != null) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(palette.accentBlue)
                                    .clickable {
                                        haptic.contextClick()
                                        AppUpdateInstaller.startDownloadAndInstall(context, readyRelease)
                                    }
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.update_retry_button),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color.White,
                                )
                            }
                        }
                    }
                }

                else -> {
                    if (checkState is AppUpdateChecker.State.Checking) {
                        CircularProgressIndicator(progress = null, modifier = Modifier.size(18.dp))
                    } else if (hasUpdate && readyRelease != null) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.accentBlue)
                                .clickable {
                                    haptic.contextClick()
                                    AppUpdateInstaller.startDownloadAndInstall(context, readyRelease)
                                }
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.update_now_button),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color.White,
                            )
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.pillBg)
                                .clickable {
                                    haptic.contextClick()
                                    scope.launch {
                                        val res = AppUpdateChecker.checkNow(BuildConfig.VERSION_NAME)
                                        if (res is AppUpdateChecker.State.Ready && !res.release.hasUpdate) {
                                            AppRuntime.snackbar(R.string.update_already_latest)
                                        }
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.update_check_button),
                                fontSize = 13.sp,
                                color = palette.primaryText,
                            )
                        }
                    }
                }
            }
        }

        if (installState is AppUpdateInstaller.State.Downloading) {
            val dl = installState as AppUpdateInstaller.State.Downloading
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(50))
                    .background(palette.pillBg),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(dl.progress.coerceAtLeast(0.03f))
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(50))
                        .background(palette.accentBlue),
                )
            }
        }
    }
}
