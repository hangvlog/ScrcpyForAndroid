package io.github.miuzarte.scrcpyforandroid.pages

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.miuzarte.scrcpyforandroid.constants.UiSpacing
import io.github.miuzarte.scrcpyforandroid.services.LocalRemoteControlManager
import io.github.miuzarte.scrcpyforandroid.services.LocalWeChatPluginManager
import io.github.miuzarte.scrcpyforandroid.ui.contextClick
import io.github.miuzarte.scrcpyforandroid.widgets.LocalCredentialsCard
import io.github.miuzarte.scrcpyforandroid.widgets.LocalRemoteControlCard
import io.github.miuzarte.scrcpyforandroid.widgets.LocalWirelessGuideCard
import io.github.miuzarte.scrcpyforandroid.widgets.PluginActionButton
import io.github.miuzarte.scrcpyforandroid.widgets.PluginStatusBanner
import io.github.miuzarte.scrcpyforandroid.widgets.rememberUuPalette
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text

@Composable
internal fun LocalPluginScreen(
    bottomInnerPadding: Dp,
) {
    val palette = rememberUuPalette()
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current

    LaunchedEffect(Unit) {
        LocalRemoteControlManager.initialize(context)
        LocalWeChatPluginManager.initialize(context)
    }

    val rcState by LocalRemoteControlManager.state.collectAsState()
    val state by LocalWeChatPluginManager.state.collectAsState()
    val effectivePort = rcState.activeLocalPort.takeIf { it > 0 } ?: state.activeLocalPort
    var manualPortText by remember(effectivePort) {
        mutableStateOf(if (effectivePort > 0) effectivePort.toString() else "")
    }
    val cardShape = RoundedCornerShape(16.dp)
    val parsedManualPort = manualPortText.trim().toIntOrNull()?.takeIf { it in 1..65535 }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 4.dp,
            bottom = bottomInnerPadding + 16.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(UiSpacing.PageItem),
    ) {
        item {
            LocalRemoteControlCard(
                state = rcState,
                parsedManualPort = parsedManualPort,
                palette = palette,
            )
        }

        item {
            LocalWirelessGuideCard(
                busy = state.busy || rcState.busy,
                manualPortText = manualPortText,
                onManualPortChange = { manualPortText = it },
                palette = palette,
            )
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(palette.card)
                    .border(BorderStroke(0.5.dp, palette.cardBorder), cardShape)
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(
                                if (state.daemonRunning) palette.onlineGreen.copy(alpha = 0.14f)
                                else palette.accentBlue.copy(alpha = 0.14f),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Extension,
                            contentDescription = null,
                            tint = if (state.daemonRunning) palette.onlineGreen else palette.accentBlue,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "微信自动化插件（免 Root）",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.primaryText,
                        )
                        val statusLine = when {
                            state.daemonRunning -> "运行中 · PID ${state.daemonPid} · 设备 ${state.config.device}"
                            state.bundleDownloaded -> "插件包已下载（v${state.config.bundleVersion}）· 当前未启动"
                            else -> "未下载插件包（约 25.8 MB，含端侧 OCR）"
                        }
                        Text(
                            text = statusLine,
                            fontSize = 12.sp,
                            color = if (state.daemonRunning) palette.onlineGreen else palette.secondaryText,
                        )
                    }
                }

                if (state.busy && state.busyStep.isNotBlank()) {
                    Text(
                        text = state.downloadStatus.ifBlank { state.busyStep },
                        fontSize = 12.sp,
                        color = palette.accentBlue,
                    )
                    state.downloadProgress?.let { progress ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(palette.pillBg),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(progress.coerceIn(0f, 1f))
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(palette.accentBlue),
                            )
                        }
                    }
                }

                state.lastNotice?.let { msg ->
                    PluginStatusBanner(text = msg, color = palette.onlineGreen, bg = palette.onlineGreen.copy(alpha = 0.10f))
                }
                state.lastError?.let { msg ->
                    PluginStatusBanner(text = msg, color = Color(0xFFEF4444), bg = Color(0xFFEF4444).copy(alpha = 0.10f))
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PluginActionButton(
                        label = when {
                            state.daemonRunning -> "重启插件"
                            state.bundleDownloaded -> "一键部署并启动"
                            else -> "一键下载并启动"
                        },
                        primary = true,
                        enabled = !state.busy,
                        palette = palette,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            haptic.contextClick()
                            LocalWeChatPluginManager.deployAndStart(context, parsedManualPort)
                        },
                    )
                    if (state.daemonRunning) {
                        PluginActionButton(
                            label = "停止",
                            primary = false,
                            enabled = !state.busy,
                            palette = palette,
                            onClick = {
                                haptic.contextClick()
                                LocalWeChatPluginManager.stopDaemon(parsedManualPort)
                            },
                        )
                    } else if (!state.bundleDownloaded) {
                        PluginActionButton(
                            label = "仅下载",
                            primary = false,
                            enabled = !state.busy,
                            palette = palette,
                            onClick = {
                                haptic.contextClick()
                                LocalWeChatPluginManager.downloadBundleOnly(context)
                            },
                        )
                    }
                    PluginActionButton(
                        label = "刷新",
                        primary = false,
                        enabled = !state.busy,
                        palette = palette,
                        onClick = {
                            haptic.contextClick()
                            LocalWeChatPluginManager.refreshStatus(parsedManualPort)
                        },
                    )
                }
            }
        }

        item {
            LocalCredentialsCard(
                state = state,
                palette = palette,
            )
        }

        if (state.logTail.isNotBlank()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .background(palette.card)
                        .border(BorderStroke(0.5.dp, palette.cardBorder), cardShape)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "插件运行日志（最近 30 行）",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.primaryText,
                    )
                    Text(
                        text = state.logTail,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        fontFamily = FontFamily.Monospace,
                        color = palette.secondaryText,
                    )
                }
            }
        }
    }
}
