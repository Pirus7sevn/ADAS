package com.adas.assistant.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

val HudCapsuleTextShadow = Shadow(
    color = Color.Black.copy(alpha = 0.72f),
    offset = Offset(0f, 1.3f),
    blurRadius = 4.5f
)

/**
 * Shared iOS Liquid Glass styling primitives built over Haze hardware backdrop blur,
 * enhanced with a 0.48-alpha dark contrast underlay so white text stays legible against glaring sky.
 */
fun Modifier.liquidGlass(
    hazeState: HazeState,
    shape: Shape = RoundedCornerShape(50),
    blurRadius: Dp = 20.dp,
    tintColor: Color = Color(0x36FFFFFF),
    fallbackBackgroundColor: Color = Color(0xC208101C),
    darkScrimAlpha: Float = 0.48f,
    borderStartAlpha: Float = 0.48f,
    borderEndAlpha: Float = 0.16f,
    borderTint: Color = Color.White,
    noiseFactor: Float = 0.04f
): Modifier = this
    .clip(shape)
    .hazeEffect(
        state = hazeState,
        style = HazeStyle(
            backgroundColor = fallbackBackgroundColor,
            blurRadius = blurRadius,
            noiseFactor = noiseFactor,
            tint = HazeTint(tintColor)
        )
    )
    .background(Color.Black.copy(alpha = darkScrimAlpha))
    .background(
        brush = Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.14f),
                Color.White.copy(alpha = 0.03f),
                Color.White.copy(alpha = 0.08f)
            )
        )
    )
    .border(
        width = 1.dp,
        brush = Brush.linearGradient(
            colors = listOf(
                borderTint.copy(alpha = borderStartAlpha),
                borderTint.copy(alpha = borderEndAlpha),
                borderTint.copy(alpha = (borderStartAlpha * 0.65f))
            )
        ),
        shape = shape
    )

@Composable
fun LiquidGlassSurface(
    hazeState: HazeState,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(50),
    blurRadius: Dp = 20.dp,
    tintColor: Color = Color(0x2E0F172A),
    fallbackBackgroundColor: Color = Color(0x9A0B1320),
    borderTint: Color = Color.White,
    borderStartAlpha: Float = 0.42f,
    borderEndAlpha: Float = 0.12f,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier.liquidGlass(
            hazeState = hazeState,
            shape = shape,
            blurRadius = blurRadius,
            tintColor = tintColor,
            fallbackBackgroundColor = fallbackBackgroundColor,
            borderTint = borderTint,
            borderStartAlpha = borderStartAlpha,
            borderEndAlpha = borderEndAlpha
        ),
        content = content
    )
}

@Composable
fun LiquidGlassButton(
    hazeState: HazeState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accentColor: Color = HudColors.CyanAccent,
    isAccentFilled: Boolean = false,
    shape: Shape = RoundedCornerShape(50),
    content: @Composable RowScope.() -> Unit
) {
    val tint = if (isAccentFilled) accentColor.copy(alpha = 0.28f) else Color(0x28FFFFFF)
    val fallbackBg = if (isAccentFilled) Color(0xAA0C2836) else Color(0x94101928)
    val borderColor = if (isAccentFilled) accentColor else Color.White

    Box(
        modifier = modifier
            .height(38.dp)
            .liquidGlass(
                hazeState = hazeState,
                shape = shape,
                blurRadius = 18.dp,
                tintColor = tint,
                fallbackBackgroundColor = fallbackBg,
                borderTint = borderColor,
                borderStartAlpha = 0.52f,
                borderEndAlpha = 0.18f
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                content = content
            )
        }
    }
}

@Composable
fun LiquidGlassIconButton(
    hazeState: HazeState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 34.dp,
    tintColor: Color = Color(0x26FFFFFF),
    borderTint: Color = Color.White,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .size(size)
            .liquidGlass(
                hazeState = hazeState,
                shape = CircleShape,
                blurRadius = 16.dp,
                tintColor = tintColor,
                fallbackBackgroundColor = Color(0x92101928),
                borderTint = borderTint,
                borderStartAlpha = 0.48f,
                borderEndAlpha = 0.16f
            )
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
        content = content
    )
}

@Composable
fun LiquidGlassChip(
    hazeState: HazeState,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selectedAccent: Color = HudColors.CyanAccent,
    content: @Composable RowScope.() -> Unit
) {
    val tint = if (selected) selectedAccent.copy(alpha = 0.26f) else Color(0x18FFFFFF)
    val fallback = if (selected) Color(0xAA102A38) else Color(0x6E0E1726)
    val border = if (selected) selectedAccent else Color.White
    val contentColor = if (selected) selectedAccent else Color.White.copy(alpha = 0.85f)

    Box(
        modifier = modifier
            .height(30.dp)
            .liquidGlass(
                hazeState = hazeState,
                shape = RoundedCornerShape(50),
                blurRadius = 14.dp,
                tintColor = tint,
                fallbackBackgroundColor = fallback,
                borderTint = border,
                borderStartAlpha = if (selected) 0.65f else 0.30f,
                borderEndAlpha = if (selected) 0.25f else 0.10f
            )
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                content = content
            )
        }
    }
}

@Composable
fun LiquidGlassSwitch(
    hazeState: HazeState,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    checkedColor: Color = HudColors.EmeraldOk
) {
    val trackTint by animateColorAsState(
        targetValue = if (checked) checkedColor.copy(alpha = 0.42f) else Color(0x28FFFFFF),
        animationSpec = tween(durationMillis = 180),
        label = "glassSwitchTint"
    )
    val fallbackBg by animateColorAsState(
        targetValue = if (checked) checkedColor.copy(alpha = 0.55f) else Color(0x881A2434),
        animationSpec = tween(durationMillis = 180),
        label = "glassSwitchFallback"
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 22.dp else 2.dp,
        animationSpec = tween(durationMillis = 180),
        label = "glassSwitchThumb"
    )
    val interactionSource = remember { MutableInteractionSource() }

    Box(
        modifier = modifier
            .width(48.dp)
            .height(28.dp)
            .liquidGlass(
                hazeState = hazeState,
                shape = RoundedCornerShape(50),
                blurRadius = 14.dp,
                tintColor = trackTint,
                fallbackBackgroundColor = fallbackBg,
                borderTint = if (checked) checkedColor else Color.White,
                borderStartAlpha = 0.58f,
                borderEndAlpha = 0.20f
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Switch
            ) { onCheckedChange(!checked) },
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(22.dp)
                .clip(CircleShape)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.96f),
                            Color(0xFFE2ECF8).copy(alpha = 0.88f)
                        )
                    )
                )
                .border(0.75.dp, Color.White, CircleShape)
        )
    }
}
