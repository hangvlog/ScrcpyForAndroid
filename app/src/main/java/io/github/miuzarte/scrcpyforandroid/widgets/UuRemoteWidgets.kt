package io.github.miuzarte.scrcpyforandroid.widgets

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.miuzarte.scrcpyforandroid.R
import io.github.miuzarte.scrcpyforandroid.storage.Storage
import io.github.miuzarte.scrcpyforandroid.ui.contextClick
import top.yukonga.miuix.kmp.basic.*

data class UuPalette(
    val isDark: Boolean,
    val background: Color,
    val card: Color,
    val cardBorder: Color,
    val pillBg: Color,
    val primaryText: Color,
    val secondaryText: Color,
    val mutedText: Color,
    val accentBlue: Color,
    val onlineGreen: Color,
    val connectingAmber: Color,
    val bottomBarBg: Color,
    val divider: Color,
)

@Composable
internal fun rememberUuPalette(): UuPalette {
    val asBundle by Storage.appSettings.bundleState.collectAsState()
    val systemDark = isSystemInDarkTheme()
    val dark = when (asBundle.themeBaseIndex) {
        1 -> false
        2 -> true
        else -> systemDark
    }
    return remember(dark) {
        if (dark) {
            UuPalette(
                isDark = true,
                background = Color(0xFF0E1117),
                card = Color(0xFF171C24),
                cardBorder = Color(0xFF252D3A),
                pillBg = Color(0xFF212836),
                primaryText = Color(0xFFF3F4F6),
                secondaryText = Color(0xFF9CA3AF),
                mutedText = Color(0xFF6B7280),
                accentBlue = Color(0xFF3B82F6),
                onlineGreen = Color(0xFF34D399),
                connectingAmber = Color(0xFFFBBF24),
                bottomBarBg = Color(0xFF141922),
                divider = Color(0xFF232B38),
            )
        } else {
            UuPalette(
                isDark = false,
                background = Color(0xFFF3F5F8),
                card = Color(0xFFFFFFFF),
                cardBorder = Color(0xFFE7EBF2),
                pillBg = Color(0xFFE6EAF1),
                primaryText = Color(0xFF111827),
                secondaryText = Color(0xFF4B5563),
                mutedText = Color(0xFF9CA3AF),
                accentBlue = Color(0xFF2563EB),
                onlineGreen = Color(0xFF22C55E),
                connectingAmber = Color(0xFFF59E0B),
                bottomBarBg = Color(0xFFFFFFFF),
                divider = Color(0xFFEAEEF4),
            )
        }
    }
}

internal fun cleanUuDeviceTitle(raw: String): String {
    val t = raw.trim()
    return when {
        t.endsWith(" (SSH)", ignoreCase = true) -> t.dropLast(6).trim()
        t.endsWith("(SSH)", ignoreCase = true) -> t.dropLast(5).trim()
        else -> t
    }.ifBlank { raw }
}

@Composable
internal fun UuDevicesTopBar(
    title: String,
    pillLabel: String,
    pillIcon: ImageVector,
    pillBusy: Boolean = false,
    onPillClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = rememberUuPalette()
    val haptic = LocalHapticFeedback.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            color = palette.primaryText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(palette.pillBg)
                .clickable(enabled = !pillBusy) {
                    haptic.contextClick()
                    onPillClick()
                }
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (pillBusy) {
                CircularProgressIndicator(progress = null, modifier = Modifier.size(15.dp))
            } else {
                Icon(
                    imageVector = pillIcon,
                    contentDescription = pillLabel,
                    tint = palette.primaryText,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = pillLabel,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = palette.primaryText,
            )
        }
    }
}

@Composable
internal fun UuSectionHeader(
    title: String,
    count: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = rememberUuPalette()
    val haptic = LocalHapticFeedback.current
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, label = "sectionChevron")

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable {
                haptic.contextClick()
                onToggle()
            }
            .padding(vertical = 6.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = "$title $count",
            fontSize = 14.sp,
            fontWeight = FontWeight.Normal,
            color = palette.secondaryText,
        )
        Icon(
            imageVector = Icons.Rounded.ExpandMore,
            contentDescription = null,
            tint = palette.mutedText,
            modifier = Modifier
                .size(18.dp)
                .rotate(rotation),
        )
    }
}

@Composable
internal fun UuDeviceHorizontalCard(
    title: String,
    subtitle: String,
    online: Boolean,
    connected: Boolean,
    connecting: Boolean,
    isUsb: Boolean,
    variantIndex: Int = 0,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onCancel: () -> Unit = {},
    onDisconnect: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val palette = rememberUuPalette()
    val haptic = LocalHapticFeedback.current
    val shape = RoundedCornerShape(16.dp)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(104.dp)
            .clip(shape)
            .background(palette.card)
            .border(BorderStroke(0.5.dp, palette.cardBorder), shape)
            .combinedClickable(
                onClick = {
                    haptic.contextClick()
                    onClick()
                },
                onLongClick = {
                    haptic.contextClick()
                    onLongClick()
                },
            ),
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            UuDevicePreviewThumb(
                online = online,
                connected = connected,
                connecting = connecting,
                variantIndex = variantIndex,
                modifier = Modifier
                    .width(136.dp)
                    .fillMaxHeight(),
            )

            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(start = 16.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = cleanUuDeviceTitle(title),
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (online || connected) palette.primaryText else palette.secondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    when {
                                        connected -> palette.onlineGreen
                                        online -> palette.accentBlue
                                        else -> palette.mutedText.copy(alpha = 0.7f)
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (isUsb) Icons.Rounded.Usb else Icons.Rounded.PhoneAndroid,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                        if (subtitle.isNotBlank()) {
                            Text(
                                text = subtitle,
                                fontSize = 12.sp,
                                color = if (connected) palette.onlineGreen else palette.mutedText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                when {
                    connecting -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            CircularProgressIndicator(progress = null, modifier = Modifier.size(18.dp))
                            Text(
                                text = stringResource(R.string.button_cancel),
                                fontSize = 13.sp,
                                color = palette.accentBlue,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable {
                                        haptic.contextClick()
                                        onCancel()
                                    }
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                            )
                        }
                    }

                    connected -> {
                        Text(
                            text = stringResource(R.string.button_disconnect),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.secondaryText,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(palette.pillBg)
                                .clickable {
                                    haptic.contextClick()
                                    onDisconnect()
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }

                    else -> {
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = palette.mutedText,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
        }
    }
}
