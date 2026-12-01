package io.github.miuzarte.scrcpyforandroid.widgets

import android.content.Intent
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.miuzarte.scrcpyforandroid.scaffolds.SuperTextField
import io.github.miuzarte.scrcpyforandroid.services.LocalInputService
import io.github.miuzarte.scrcpyforandroid.services.LocalWeChatPluginConfig
import io.github.miuzarte.scrcpyforandroid.services.LocalWeChatPluginManager
import io.github.miuzarte.scrcpyforandroid.services.LocalWeChatPluginUiState
import io.github.miuzarte.scrcpyforandroid.ui.contextClick
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text

@Composable
internal fun PluginStatusBanner(text: String, color: Color, bg: Color) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Text(text = text, fontSize = 12.sp, lineHeight = 17.sp, color = color)
    }
}

@Composable
internal fun PluginActionButton(
    label: String,
    primary: Boolean,
    enabled: Boolean,
    palette: UuPalette,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val bg = when {
        !enabled -> palette.pillBg.copy(alpha = 0.5f)
        primary -> palette.accentBlue
        else -> palette.pillBg
    }
    val fg = when {
        !enabled -> palette.mutedText
        primary -> Color.White
        else -> palette.primaryText
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = fg,
        )
    }
}

@Composable
internal fun LocalWirelessGuideCard(
    busy: Boolean,
    manualPortText: String,
    onManualPortChange: (String) -> Unit,
    palette: UuPalette,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val cardShape = RoundedCornerShape(16.dp)

    var showPairPanel by remember { mutableStateOf(false) }
    var pairHost by remember { mutableStateOf("127.0.0.1") }
    var pairPort by remember { mutableStateOf("") }
    var pairCode by remember { mutableStateOf("") }
    var pairBusy by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(palette.card)
            .border(BorderStroke(0.5.dp, palette.cardBorder), cardShape)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "本机无线调试激活（仅首次和重启后需短暂连 Wi-Fi）",
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = palette.primaryText,
        )
        Text(
            text = "1. 打开「开发者选项」开启「无线调试」和「USB 调试（安全设置）」。\n" +
                "2. 首次点击「本机无线配对」输入 6 位配对码完成授权。\n" +
                "3. 启动后可关闭 Wi-Fi 切回 4G/5G 流量，发圈需无密码锁屏。",
            fontSize = 12.sp,
            lineHeight = 18.sp,
            color = palette.secondaryText,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PluginActionButton(
                label = "打开开发者选项",
                primary = false,
                enabled = true,
                palette = palette,
                modifier = Modifier.weight(1f),
                onClick = {
                    haptic.contextClick()
                    val intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(intent) }.onFailure {
                        context.startActivity(
                            Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                },
            )
            PluginActionButton(
                label = if (showPairPanel) "收起配对" else "本机无线配对",
                primary = false,
                enabled = !busy,
                palette = palette,
                modifier = Modifier.weight(1f),
                onClick = {
                    haptic.contextClick()
                    showPairPanel = !showPairPanel
                    if (showPairPanel) {
                        scope.launch {
                            pairBusy = true
                            val found = LocalWeChatPluginManager.discoverLocalPairingEndpoint()
                            if (found != null) {
                                pairHost = found.first
                                pairPort = found.second.toString()
                            }
                            pairBusy = false
                        }
                    }
                },
            )
        }

        AnimatedVisibility(visible = showPairPanel) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SuperTextField(
                        value = pairPort,
                        onValueChange = { pairPort = it.filter(Char::isDigit).take(5) },
                        label = "配对端口（5位）",
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                    SuperTextField(
                        value = pairCode,
                        onValueChange = { pairCode = it.filter(Char::isDigit).take(6) },
                        label = "6位配对码",
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PluginActionButton(
                        label = if (pairBusy) "搜索中…" else "自动发现端口",
                        primary = false,
                        enabled = !pairBusy,
                        palette = palette,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            scope.launch {
                                pairBusy = true
                                val found = LocalWeChatPluginManager.discoverLocalPairingEndpoint()
                                if (found != null) {
                                    pairHost = found.first
                                    pairPort = found.second.toString()
                                }
                                pairBusy = false
                            }
                        },
                    )
                    PluginActionButton(
                        label = "立即配对",
                        primary = true,
                        enabled = !pairBusy && pairPort.isNotBlank() && pairCode.length == 6,
                        palette = palette,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            val p = pairPort.toIntOrNull() ?: return@PluginActionButton
                            scope.launch {
                                pairBusy = true
                                val res = LocalWeChatPluginManager.pairLocalDevice(pairHost, p, pairCode)
                                pairBusy = false
                                if (res.isSuccess) {
                                    pairCode = ""
                                    showPairPanel = false
                                }
                            }
                        },
                    )
                }
            }
        }

        SuperTextField(
            value = manualPortText,
            onValueChange = { onManualPortChange(it.filter(Char::isDigit).take(5)) },
            label = "本机无线调试端口（留空自动发现）",
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun LocalCredentialsCard(
    state: LocalWeChatPluginUiState,
    palette: UuPalette,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val cardShape = RoundedCornerShape(16.dp)

    var showManualConfig by remember { mutableStateOf(false) }
    var editDevice by remember(state.config.device) { mutableStateOf(state.config.device) }
    var editCallback by remember(state.config.callbackUrl) { mutableStateOf(state.config.callbackUrl) }
    var editSecret by remember(state.config.secret) { mutableStateOf(state.config.secret) }
    var editUser by remember(state.config.androidUser) { mutableStateOf(state.config.androidUser.toString()) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(palette.card)
            .border(BorderStroke(0.5.dp, palette.cardBorder), cardShape)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "云端设备凭据",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.primaryText,
                )
                Text(
                    text = if (state.config.isConfigured) {
                        "已配置设备：${state.config.device}（User ${state.config.androidUser}）"
                    } else {
                        "尚未配置设备凭据，支持剪贴板一键导入 JSON"
                    },
                    fontSize = 12.sp,
                    color = palette.secondaryText,
                )
            }
            PluginActionButton(
                label = if (showManualConfig) "收起" else "手动编辑",
                primary = false,
                enabled = true,
                palette = palette,
                onClick = { showManualConfig = !showManualConfig },
            )
        }

        PluginActionButton(
            label = "从剪贴板一键导入凭据 JSON",
            primary = !state.config.isConfigured,
            enabled = !state.busy,
            palette = palette,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                haptic.contextClick()
                val clip = LocalInputService.getClipboardText(context).orEmpty()
                LocalWeChatPluginManager.importConfigFromJson(clip)
            },
        )

        AnimatedVisibility(visible = showManualConfig) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SuperTextField(
                    value = editDevice,
                    onValueChange = { editDevice = it },
                    label = "设备名 device（例如 k90）",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                SuperTextField(
                    value = editCallback,
                    onValueChange = { editCallback = it },
                    label = "回调地址 callback_url（留空自动生成）",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                SuperTextField(
                    value = editSecret,
                    onValueChange = { editSecret = it },
                    label = "设备密钥 secret（≥32位）",
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                SuperTextField(
                    value = editUser,
                    onValueChange = { editUser = it.filter(Char::isDigit).take(4) },
                    label = "Android 用户空间（主微信填 0）",
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                PluginActionButton(
                    label = "保存设备凭据",
                    primary = true,
                    enabled = editDevice.isNotBlank() && editSecret.trim().length >= 32,
                    palette = palette,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val next = LocalWeChatPluginConfig(
                            device = editDevice.trim(),
                            sourceId = "android-${editDevice.trim()}",
                            callbackUrl = editCallback.trim(),
                            secret = editSecret.trim(),
                            androidUser = editUser.toIntOrNull() ?: 0,
                            bundleUrl = state.config.bundleUrl,
                            bundleSha256 = state.config.bundleSha256,
                            bundleVersion = state.config.bundleVersion,
                            lastConnectPort = state.config.lastConnectPort,
                        )
                        LocalWeChatPluginManager.updateConfig(next, notice = "已保存设备 ${next.device} 配置")
                        showManualConfig = false
                    },
                )
            }
        }
    }
}
