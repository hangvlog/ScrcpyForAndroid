package io.github.miuzarte.scrcpyforandroid.widgets

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.miuzarte.scrcpyforandroid.R
import io.github.miuzarte.scrcpyforandroid.ui.contextClick
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text

@Composable
internal fun UuFullscreenNavBar(
    onBackKey: () -> Unit,
    onHomeKey: () -> Unit,
    onRecentsKey: () -> Unit,
    onAllApps: () -> Unit,
    onExitFullscreen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xFF12161E)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.5.dp)
                .background(Color(0xFF283040)),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .height(54.dp)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            NavBarActionItem(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                label = stringResource(R.string.fs_nav_back),
                onClick = {
                    haptic.contextClick()
                    onBackKey()
                },
                modifier = Modifier.weight(1f),
            )
            NavBarActionItem(
                icon = Icons.Rounded.Home,
                label = stringResource(R.string.fs_nav_home),
                onClick = {
                    haptic.contextClick()
                    onHomeKey()
                },
                modifier = Modifier.weight(1f),
            )
            NavBarActionItem(
                icon = Icons.Rounded.CropSquare,
                label = stringResource(R.string.fs_nav_recents),
                onClick = {
                    haptic.contextClick()
                    onRecentsKey()
                },
                modifier = Modifier.weight(1f),
            )
            NavBarActionItem(
                icon = Icons.Rounded.Apps,
                label = stringResource(R.string.fs_nav_apps),
                onClick = {
                    haptic.contextClick()
                    onAllApps()
                },
                modifier = Modifier.weight(1f),
            )
            NavBarActionItem(
                icon = Icons.Rounded.Close,
                label = stringResource(R.string.fs_nav_exit),
                tint = Color(0xFF9CA3AF),
                onClick = {
                    haptic.contextClick()
                    onExitFullscreen()
                },
                modifier = Modifier.weight(0.85f),
            )
        }
    }
}

@Composable
private fun NavBarActionItem(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = Color(0xFFF3F4F6),
) {
    Column(
        modifier = modifier
            .fillMaxHeight()
            .padding(vertical = 3.dp, horizontal = 2.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(21.dp),
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = tint,
            maxLines = 1,
        )
    }
}
