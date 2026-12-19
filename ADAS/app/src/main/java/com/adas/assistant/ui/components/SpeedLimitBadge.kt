package com.adas.assistant.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adas.assistant.core.model.SpeedLimitState
import com.adas.assistant.ui.theme.HudCapsuleTextShadow
import com.adas.assistant.ui.theme.LiquidGlassSurface
import dev.chrisbanes.haze.HazeState

@Composable
fun SpeedLimitBadge(
    speedLimitState: SpeedLimitState,
    isSpeeding: Boolean,
    hazeState: HazeState,
    modifier: Modifier = Modifier
) {
    val limitKmh = speedLimitState.activeLimitKmh ?: return
    val isOverspeed = isSpeeding

    // Synchronous zero-latency colors & badge state so top banner and bottom badge match to the millisecond
    val glassTint = if (isOverspeed) Color(0xA454141E) else Color(0x28FFFFFF)
    val fallbackBg = if (isOverspeed) Color(0xCA3F0D15) else Color(0x8E101826)
    val outerBorderTint = if (isOverspeed) Color(0xFFF5BE82) else Color.White

    val ringTopColor = if (isOverspeed) Color(0xFFFF7A6B) else Color(0xEEFF4B60)
    val ringBottomColor = if (isOverspeed) Color(0xFFD93848) else Color(0xBAC81E38)

    LiquidGlassSurface(
        hazeState = hazeState,
        modifier = modifier.graphicsLayer {
            alpha = if (isOverspeed) 1.0f else speedLimitState.confidenceAlpha.coerceIn(0.55f, 1.0f)
        },
        shape = CircleShape,
        blurRadius = 20.dp,
        tintColor = glassTint,
        fallbackBackgroundColor = fallbackBg,
        borderTint = outerBorderTint,
        borderStartAlpha = if (isOverspeed) 0.56f else 0.48f,
        borderEndAlpha = if (isOverspeed) 0.20f else 0.16f
    ) {
        Row(
            modifier = Modifier.padding(5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.14f),
                                Color.White.copy(alpha = 0.04f)
                            )
                        )
                    )
                    .border(
                        width = 2.6.dp,
                        brush = Brush.verticalGradient(
                            colors = listOf(ringTopColor, ringBottomColor)
                        ),
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = limitKmh.toString(),
                    style = TextStyle(
                        color = Color.White,
                        fontSize = if (limitKmh >= 100) 15.sp else 18.sp,
                        fontWeight = FontWeight.ExtraBold,
                        fontFeatureSettings = "tnum",
                        letterSpacing = (-0.4).sp,
                        shadow = HudCapsuleTextShadow
                    ),
                    maxLines = 1,
                    softWrap = false
                )
            }

            if (isOverspeed) {
                Column(
                    modifier = Modifier.padding(end = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(0.dp)
                ) {
                    Text(
                        text = "HIZ",
                        color = Color(0xFFFFD39E),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp,
                        lineHeight = 10.sp,
                        maxLines = 1,
                        softWrap = false
                    )
                    Text(
                        text = "AŞIMI",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.4.sp,
                        lineHeight = 13.sp,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}
