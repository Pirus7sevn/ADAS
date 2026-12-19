package com.adas.assistant.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adas.assistant.core.model.GpsSignalState
import com.adas.assistant.core.model.SpeedTelemetry
import dev.chrisbanes.haze.HazeState
import kotlin.math.roundToInt

/**
 * Box-free floating high-contrast glass speedometer numerals (V1.7):
 * - Zero rectangular/square background card or haze surface on any GPU / SurfaceView camera mode.
 * - Multi-layer dark outer halo + luminous white/glass gradient glyph fill + crisp specular rim
 *   for effortless single-glance legibility in direct sunlight and highway tunnels.
 */
@Composable
@Suppress("UNUSED_PARAMETER")
fun SpeedometerGauge(
    telemetry: SpeedTelemetry,
    hazeState: HazeState,
    modifier: Modifier = Modifier
) {
    val (topGlyphColor, bottomGlyphColor, rimColor) = when {
        telemetry.speedKmh >= 135 -> Triple(
            Color(0xFFFFFFFF),
            Color(0xFFFFB8C6),
            Color(0xFFFFDCE3)
        )
        telemetry.speedKmh >= 95 -> Triple(
            Color(0xFFFFFFFF),
            Color(0xFFFFE5A8),
            Color(0xFFFFF1CC)
        )
        else -> Triple(
            Color(0xFFFFFFFF),
            Color(0xFFD8EEFF),
            Color(0xFFFFFFFF)
        )
    }

    val sourceLabel = when (telemetry.signalState) {
        GpsSignalState.SIMULATED -> "TEST SLİDER"
        GpsSignalState.ACTIVE -> {
            val acc = telemetry.accuracyMeters?.roundToInt()
            if (acc != null) "GPS • ±${acc}m" else "GPS AKTİF"
        }
        GpsSignalState.SEARCHING -> "GPS ARANIYOR"
        GpsSignalState.PERMISSION_MISSING -> "GPS İZİN YOK"
        GpsSignalState.UNAVAILABLE -> "GPS YOK"
    }

    val strongSubLabelShadow = Shadow(
        color = Color.Black.copy(alpha = 0.85f),
        offset = Offset(0f, 1.8f),
        blurRadius = 7f
    )

    Column(
        modifier = modifier.padding(start = 2.dp, bottom = 2.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp)
    ) {
        Row(
            verticalAlignment = Alignment.Bottom
        ) {
            FloatingHighContrastGlassDigits(
                speedText = telemetry.speedKmh.toString(),
                topGlyphColor = topGlyphColor,
                bottomGlyphColor = bottomGlyphColor,
                rimColor = rimColor
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "km/s",
                style = TextStyle(
                    color = Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.2.sp,
                    shadow = strongSubLabelShadow
                ),
                modifier = Modifier.padding(bottom = 12.dp)
            )
        }

        Text(
            text = sourceLabel,
            style = TextStyle(
                color = if (telemetry.signalState == GpsSignalState.SIMULATED) {
                    Color(0xFFD8F7FF)
                } else {
                    Color.White.copy(alpha = 0.90f)
                },
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.9.sp,
                shadow = strongSubLabelShadow
            ),
            modifier = Modifier.padding(start = 4.dp)
        )
    }
}

@Composable
private fun FloatingHighContrastGlassDigits(
    speedText: String,
    topGlyphColor: Color,
    bottomGlyphColor: Color,
    rimColor: Color
) {
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current

    val digitStyle = remember {
        TextStyle(
            fontSize = 64.sp,
            fontWeight = FontWeight.ExtraBold,
            fontFeatureSettings = "tnum",
            letterSpacing = (-1.5).sp,
            lineHeight = 64.sp
        )
    }

    val measuredText = remember(speedText, textMeasurer, digitStyle) {
        textMeasurer.measure(
            text = speedText,
            style = digitStyle
        )
    }

    val padDp = 5.dp
    val padPx = with(density) { padDp.toPx() }
    val boxWidth = with(density) { measuredText.size.width.toDp() } + padDp * 2
    val boxHeight = with(density) { measuredText.size.height.toDp() } + padDp * 2

    Canvas(
        modifier = Modifier.size(width = boxWidth, height = boxHeight)
    ) {
        val topLeft = Offset(padPx, padPx)

        // 1. Soft dark ambient drop halo for separation against glaring white pavement/sky
        drawText(
            textLayoutResult = measuredText,
            color = Color.Black.copy(alpha = 0.45f),
            topLeft = Offset(padPx, padPx + 2.2.dp.toPx()),
            shadow = Shadow(
                color = Color.Black.copy(alpha = 0.85f),
                offset = Offset(0f, 3f),
                blurRadius = 14f
            )
        )

        // 2. Crisp dark outer contour stroke so numerals never wash out in direct sun glare
        drawText(
            textLayoutResult = measuredText,
            color = Color.Black.copy(alpha = 0.68f),
            topLeft = topLeft,
            drawStyle = Stroke(
                width = 4.2.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )

        // 3. Luminous white / icy-glass vertical gradient fill
        drawText(
            textLayoutResult = measuredText,
            brush = Brush.verticalGradient(
                colors = listOf(
                    topGlyphColor,
                    topGlyphColor.copy(alpha = 0.96f),
                    bottomGlyphColor.copy(alpha = 0.92f)
                )
            ),
            topLeft = topLeft
        )

        // 4. Fine bright specular glass rim
        drawText(
            textLayoutResult = measuredText,
            brush = Brush.linearGradient(
                colors = listOf(
                    rimColor,
                    rimColor.copy(alpha = 0.45f),
                    rimColor.copy(alpha = 0.82f)
                )
            ),
            topLeft = topLeft,
            drawStyle = Stroke(
                width = 1.0.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )
    }
}
