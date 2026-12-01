package io.github.miuzarte.scrcpyforandroid.widgets

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.miuzarte.scrcpyforandroid.R
import top.yukonga.miuix.kmp.basic.Text

@Composable
internal fun UuDevicePreviewThumb(
    online: Boolean,
    connected: Boolean,
    connecting: Boolean,
    variantIndex: Int,
    modifier: Modifier = Modifier,
) {
    val badgeDot = when {
        connecting -> Color(0xFFFBBF24)
        connected -> Color(0xFF22C55E)
        online -> Color(0xFF34D399)
        else -> Color(0xFF9CA3AF)
    }
    val badgeText = when {
        connecting -> stringResource(R.string.uu_status_connecting)
        connected -> stringResource(R.string.uu_status_controlling)
        online -> stringResource(R.string.uu_status_online)
        else -> stringResource(R.string.uu_status_offline)
    }

    Box(modifier = modifier) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            if (online || connected || connecting) {
                val skyColors = if (variantIndex % 2 == 0) {
                    listOf(Color(0xFF132238), Color(0xFF254166), Color(0xFF5D7FA3))
                } else {
                    listOf(Color(0xFF1F2B47), Color(0xFF3B5C82), Color(0xFFD2A47E))
                }
                drawRect(brush = Brush.verticalGradient(skyColors))
                val backMountain = Path().apply {
                    moveTo(0f, h * 0.72f)
                    lineTo(w * 0.28f, h * 0.50f)
                    lineTo(w * 0.56f, h * 0.68f)
                    lineTo(w * 0.82f, h * 0.44f)
                    lineTo(w, h * 0.62f)
                    lineTo(w, h)
                    lineTo(0f, h)
                    close()
                }
                drawPath(backMountain, color = Color(0xFF162436).copy(alpha = 0.65f))
                val frontMountain = Path().apply {
                    moveTo(0f, h * 0.84f)
                    lineTo(w * 0.36f, h * 0.66f)
                    lineTo(w * 0.68f, h * 0.78f)
                    lineTo(w, h * 0.64f)
                    lineTo(w, h)
                    lineTo(0f, h)
                    close()
                }
                drawPath(frontMountain, color = Color(0xFF0D1724).copy(alpha = 0.88f))
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color.White.copy(alpha = 0.16f), Color.Transparent),
                        center = Offset(w * 0.75f, h * 0.28f),
                        radius = w * 0.45f,
                    ),
                    center = Offset(w * 0.75f, h * 0.28f),
                    radius = w * 0.45f,
                )
            } else {
                drawRect(brush = Brush.linearGradient(listOf(Color(0xFFEFF2F6), Color(0xFFE3E8EF))))
            }
        }

        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(8.dp)
                .clip(RoundedCornerShape(50))
                .background(Color(0x8A000000))
                .padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(badgeDot),
            )
            Text(
                text = badgeText,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = Color.White,
                maxLines = 1,
            )
        }
    }
}
