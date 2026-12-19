package com.adas.assistant.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adas.assistant.core.model.AdasAlert
import com.adas.assistant.core.model.AlertSeverity
import com.adas.assistant.core.model.AlertType
import com.adas.assistant.ui.theme.HudCapsuleTextShadow
import com.adas.assistant.ui.theme.HudColors
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

@Composable
fun WarningBanner(
    alert: AdasAlert,
    hazeState: HazeState,
    modifier: Modifier = Modifier
) {
    if (alert.type == AlertType.NONE) {
        HudNoticeGlassCapsule(
            alert = alert,
            hazeState = hazeState,
            modifier = modifier
        )
        return
    }

    // Driving safety warnings (FCW, LDW, Overspeed): steady matte burgundy glass (#6E1B2A @ ~0.78f alpha)
    val steadyGlassFill = Color(0xC76E1B2A)
    val hazeFallback = Color(0xDC5A1522)
    val hazeTint = Color(0x8A6E1B2A)
    val borderColor = Color(0xFFF6C8D2)

    val infiniteTransition = rememberInfiniteTransition(label = "warningBorderBreath")
    val borderBreathAlpha by infiniteTransition.animateFloat(
        initialValue = 0.52f,
        targetValue = 0.82f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_350, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "borderAlpha"
    )

    val icon = if (alert.type == AlertType.OVERSPEED) {
        Icons.Rounded.Speed
    } else {
        Icons.Rounded.Warning
    }

    Box(
        modifier = modifier
            .clip(CircleShape)
            .hazeEffect(
                state = hazeState,
                style = HazeStyle(
                    backgroundColor = hazeFallback,
                    blurRadius = 22.dp,
                    noiseFactor = 0.03f,
                    tint = HazeTint(hazeTint)
                )
            )
            .background(steadyGlassFill)
            .background(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.08f),
                        Color.Transparent
                    )
                )
            )
            .border(
                width = 1.15.dp,
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color.White.copy(alpha = borderBreathAlpha * 0.85f),
                        borderColor.copy(alpha = borderBreathAlpha * 0.45f),
                        borderColor.copy(alpha = borderBreathAlpha * 0.72f)
                    )
                ),
                shape = CircleShape
            )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = alert.message,
                style = TextStyle(
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.4.sp,
                    shadow = HudCapsuleTextShadow
                )
            )
        }
    }
}

/**
 * Neutral smoked translucent Liquid Glass notification capsule matching the exact height,
 * proportions, and frosted surface of top HUD capsules ("ADAS HUD", "Tarih-Saat").
 */
@Composable
fun HudNoticeGlassCapsule(
    alert: AdasAlert,
    hazeState: HazeState,
    modifier: Modifier = Modifier
) {
    val isCompletionNotice = alert.message.contains("kaydedildi", ignoreCase = true) ||
        alert.message.contains("sıfırlandı", ignoreCase = true)
    val isWarningNotice = alert.severity == AlertSeverity.WARNING

    Box(
        modifier = modifier
            .clip(CircleShape)
            .hazeEffect(
                state = hazeState,
                style = HazeStyle(
                    backgroundColor = Color.Black.copy(alpha = 0.52f),
                    blurRadius = 20.dp,
                    noiseFactor = 0.03f,
                    tint = HazeTint(Color.White.copy(alpha = 0.05f))
                )
            )
            .background(Color.Black.copy(alpha = 0.50f))
            .background(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.14f),
                        Color.Transparent
                    )
                )
            )
            .border(
                width = 1.dp,
                color = Color.White.copy(alpha = 0.22f),
                shape = CircleShape
            )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            when {
                isCompletionNotice -> {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = HudColors.EmeraldOk,
                        modifier = Modifier.size(13.dp)
                    )
                }

                isWarningNotice -> {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(HudColors.AmberWarn)
                    )
                }

                else -> {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.86f))
                    )
                }
            }

            Text(
                text = alert.message,
                style = TextStyle(
                    color = Color.White,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.2.sp,
                    shadow = HudCapsuleTextShadow
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
