package io.github.miuzarte.scrcpyforandroid.widgets

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.miuzarte.scrcpyforandroid.services.LocalRemoteControlManager
import io.github.miuzarte.scrcpyforandroid.services.LocalRemoteControlUiState
import io.github.miuzarte.scrcpyforandroid.ui.contextClick
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text

@Composable
internal fun LocalRemoteControlCard(
    state: LocalRemoteControlUiState,
    parsedManualPort: Int?,
    palette: UuPalette,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val cardShape = RoundedCornerShape(16.dp)
    var showLog by remember { mutableStateOf(false) }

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
                        if (state.daemonOnline) palette.onlineGreen.copy(alpha = 0.14f)
                        else palette.accentBlue.copy(alpha = 0.14f),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (state.daemonOnline) Icons.Rounded.CloudDone else Icons.Rounded.CloudQueue,
                    contentDescription = null,
                    tint = if (state.daemonOnline) palette.onlineGreen else palette.accentBlue,
                    modifier = Modifier.size(24.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "ClawKit 远控受控端（默认自动在线）",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.primaryText,
                )
                val shortId = state.deviceId.take(8)
                val modeTag = if (state.shellModeActive) "shell" else "内置免配对"
                val statusLine = when {
                    state.daemonOnline ->
                        "已连上中转服务器（$modeTag）" +
                            if (shortId.isNotBlank()) " · ID $shortId…" else ""
                    state.daemonRunning ->
                        "正在自动连接中转服务器（$modeTag）…"
                    state.builtinAvailable ->
                        "已内置受控端（v${state.config.daemonVersion}）· 已暂停"
                    else ->
                        "免配对接入 ClawKit Control 云端中转"
                }
                Text(
                    text = statusLine,
                    fontSize = 12.sp,
                    color = if (state.daemonOnline) palette.onlineGreen else palette.secondaryText,
                )
            }
        }

        Text(
            text = "打开应用即自动连接云端服务器中转，无需无线调试配对、无需同 Wi-Fi，4G/5G 流量直接在线；支持云端传文件、执行命令与远程推 APK 拉起安装。",
            fontSize = 12.sp,
            lineHeight = 17.sp,
            color = palette.secondaryText,
        )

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
                label = if (state.daemonRunning) "重启远控" else "启动远控",
                primary = true,
                enabled = !state.busy,
                palette = palette,
                modifier = Modifier.weight(1f),
                onClick = {
                    haptic.contextClick()
                    LocalRemoteControlManager.startOrRestartBuiltin(context)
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
                        LocalRemoteControlManager.stopDaemon(context, parsedManualPort)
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
                    LocalRemoteControlManager.refreshStatus(context, parsedManualPort)
                },
            )
        }

        PluginActionButton(
            label = if (state.shellModeActive) "重新拉起无线调试 shell 模式" else "升级为无线调试 shell 模式（可选）",
            primary = false,
            enabled = !state.busy,
            palette = palette,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                haptic.contextClick()
                LocalRemoteControlManager.upgradeToShellMode(context, parsedManualPort)
            },
        )

        if (state.logTail.isNotBlank()) {
            PluginActionButton(
                label = if (showLog) "收起远控日志" else "查看远控日志",
                primary = false,
                enabled = true,
                palette = palette,
                modifier = Modifier.fillMaxWidth(),
                onClick = { showLog = !showLog },
            )
            if (showLog) {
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
