package com.adas.assistant.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adas.assistant.core.config.AppVersion
import com.adas.assistant.core.model.DashcamConfig
import com.adas.assistant.core.model.DashcamFps
import com.adas.assistant.core.model.DashcamRecordingState
import com.adas.assistant.core.model.DashcamResolution
import com.adas.assistant.core.model.GpsSignalState
import com.adas.assistant.core.model.InputSourceMode
import com.adas.assistant.ui.theme.HudCapsuleTextShadow
import com.adas.assistant.ui.theme.HudColors
import com.adas.assistant.ui.theme.LiquidGlassSurface
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun TopStatusBar(
    inputMode: InputSourceMode,
    gpsSignalState: GpsSignalState,
    analysisFps: Int,
    dashcamConfig: DashcamConfig = DashcamConfig(),
    dashcamRecordingState: DashcamRecordingState = DashcamRecordingState(),
    isRecQuickMenuOpen: Boolean = false,
    isAudioMuted: Boolean,
    isTestPanelExpanded: Boolean,
    isModuleStatusVisible: Boolean = false,
    hazeState: HazeState,
    onModeSelected: (InputSourceMode) -> Unit,
    onToggleDashcamRecord: () -> Unit = {},
    onToggleRecQuickMenu: () -> Unit = {},
    onRecButtonPositioned: (Int) -> Unit = {},
    onDashcamConfigChanged: (DashcamConfig) -> Unit = {},
    onDashcamRecordingLockedNotice: () -> Unit = {},
    onToggleMute: () -> Unit,
    onToggleModuleStatus: () -> Unit = {},
    onToggleTestPanel: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Left: Version badge + Brand / Source / FPS Liquid Glass pills
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            LiquidGlassSurface(
                hazeState = hazeState,
                shape = CircleShape,
                blurRadius = 18.dp,
                tintColor = Color(0x2800E5FF),
                fallbackBackgroundColor = Color(0xC4081420),
                borderTint = HudColors.CyanAccent,
                borderStartAlpha = 0.62f,
                borderEndAlpha = 0.22f
            ) {
                Text(
                    text = AppVersion.CURRENT_VERSION,
                    style = TextStyle(
                        color = Color(0xFFD2F9FF),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        shadow = HudCapsuleTextShadow
                    ),
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                )
            }

            LiquidGlassSurface(
                hazeState = hazeState,
                shape = CircleShape,
                blurRadius = 18.dp,
                tintColor = Color(0x20FFFFFF),
                fallbackBackgroundColor = Color(0xC209111E),
                borderStartAlpha = 0.48f,
                borderEndAlpha = 0.16f
            ) {
                val indicatorColor = if (inputMode == InputSourceMode.LIVE_CAMERA) {
                    HudColors.EmeraldOk
                } else {
                    HudColors.CyanAccent
                }
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(indicatorColor)
                    )
                    Text(
                        text = "ADAS HUD",
                        style = TextStyle(
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.5.sp,
                            shadow = HudCapsuleTextShadow
                        ),
                        maxLines = 1,
                        softWrap = false
                    )
                    Text(
                        text = "•",
                        style = TextStyle(
                            color = Color.White.copy(alpha = 0.65f),
                            fontSize = 11.sp,
                            shadow = HudCapsuleTextShadow
                        ),
                        maxLines = 1,
                        softWrap = false
                    )
                    Text(
                        text = if (inputMode == InputSourceMode.LIVE_CAMERA) "CANLI" else "VİDEO",
                        style = TextStyle(
                            color = indicatorColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            shadow = HudCapsuleTextShadow
                        ),
                        maxLines = 1,
                        softWrap = false
                    )
                    Text(
                        text = "• $analysisFps FPS",
                        style = TextStyle(
                            color = Color.White.copy(alpha = 0.92f),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                            shadow = HudCapsuleTextShadow
                        ),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        // Center: Speed / GPS Mode pill + Live Date & Time Liquid Glass pill
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            val (gpsText, gpsColor) = when (gpsSignalState) {
                GpsSignalState.ACTIVE -> "GPS AKTİF" to HudColors.EmeraldOk
                GpsSignalState.SIMULATED -> "SİMÜLASYON HIZ" to HudColors.CyanAccent
                GpsSignalState.SEARCHING -> "GPS ARANIYOR" to HudColors.AmberWarn
                GpsSignalState.PERMISSION_MISSING -> "GPS İZNİ GEREKLİ" to HudColors.CrimsonAlert
                GpsSignalState.UNAVAILABLE -> "GPS SİNYALİ YOK" to HudColors.CrimsonAlert
            }
            LiquidGlassSurface(
                hazeState = hazeState,
                shape = CircleShape,
                blurRadius = 18.dp,
                tintColor = gpsColor.copy(alpha = 0.18f),
                fallbackBackgroundColor = Color(0xC209111E),
                borderTint = gpsColor,
                borderStartAlpha = 0.56f,
                borderEndAlpha = 0.20f
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(gpsColor)
                    )
                    Text(
                        text = gpsText,
                        style = TextStyle(
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.3.sp,
                            shadow = HudCapsuleTextShadow
                        ),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            LiveDateTimeGlassPill(hazeState = hazeState)
        }

        // Right: Dashcam Circular REC Button (short-tap REC, long-press Quick Res/FPS Popover) + Action Capsule
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            DashcamRecordGlassButton(
                isLiveCameraMode = inputMode == InputSourceMode.LIVE_CAMERA,
                isQuickMenuOpen = isRecQuickMenuOpen,
                recordingState = dashcamRecordingState,
                hazeState = hazeState,
                onClick = onToggleDashcamRecord,
                onToggleQuickMenu = onToggleRecQuickMenu,
                onRecButtonPositioned = onRecButtonPositioned,
                onRecordingLockedNotice = onDashcamRecordingLockedNotice
            )

            LiquidGlassSurface(
                hazeState = hazeState,
                shape = CircleShape,
                blurRadius = 20.dp,
                tintColor = Color(0x20FFFFFF),
                fallbackBackgroundColor = Color(0xC409111E),
                borderStartAlpha = 0.50f,
                borderEndAlpha = 0.16f
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    GlassSegmentChip(
                        selected = inputMode == InputSourceMode.LIVE_CAMERA,
                        label = "Kamera",
                        icon = Icons.Rounded.Videocam,
                        contentDescription = "Canlı Kamera Moduna Geç",
                        accentColor = HudColors.CyanAccent,
                        onClick = {
                            if (inputMode != InputSourceMode.LIVE_CAMERA) {
                                onModeSelected(InputSourceMode.LIVE_CAMERA)
                            }
                        }
                    )

                    GlassCapsuleIconButton(
                        icon = if (isAudioMuted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                        contentDescription = if (isAudioMuted) "Sesi Aç" else "Sesi Kapat",
                        active = isAudioMuted,
                        activeColor = HudColors.CrimsonAlert,
                        defaultTint = Color.White,
                        onClick = onToggleMute
                    )

                    GlassCapsuleIconButton(
                        icon = Icons.Rounded.Info,
                        contentDescription = "Modül Durumu Göster / Gizle",
                        active = isModuleStatusVisible,
                        activeColor = HudColors.CyanAccent,
                        defaultTint = Color.White,
                        onClick = onToggleModuleStatus
                    )

                    GlassCapsuleIconButton(
                        icon = Icons.Rounded.Tune,
                        contentDescription = "Ayarlar ve Test Paneli",
                        active = isTestPanelExpanded,
                        activeColor = HudColors.CyanAccent,
                        defaultTint = Color.White,
                        onClick = onToggleTestPanel
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DashcamRecordGlassButton(
    isLiveCameraMode: Boolean,
    isQuickMenuOpen: Boolean,
    recordingState: DashcamRecordingState,
    hazeState: HazeState,
    onClick: () -> Unit,
    onToggleQuickMenu: () -> Unit,
    onRecButtonPositioned: (Int) -> Unit,
    onRecordingLockedNotice: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current

    val isRecording = recordingState.isRecording && isLiveCameraMode
    val infiniteTransition = rememberInfiniteTransition(label = "dashcamRecBreath")
    val dotBreathAlpha by infiniteTransition.animateFloat(
        initialValue = 0.42f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 820, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "recDotAlpha"
    )
    val borderPulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.56f,
        targetValue = 0.92f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 820, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "recBorderAlpha"
    )

    val recRed = Color(0xFFFF3B4E)
    val tintColor = if (isRecording) Color(0x4C6E1B2A) else Color(0x20FFFFFF)
    val fallbackBg = if (isRecording) Color(0xCC3C0D16) else Color(0xC409111E)
    val borderTint = if (isRecording) Color(0xFFFF5E6E) else Color.White
    val borderStart = if (isRecording) borderPulseAlpha else if (isQuickMenuOpen) 0.72f else 0.50f
    val borderEnd = if (isRecording) borderPulseAlpha * 0.45f else if (isQuickMenuOpen) 0.28f else 0.16f

    Box(
        modifier = modifier.onGloballyPositioned { coords ->
            val centerX = (coords.positionInRoot().x + coords.size.width / 2f).roundToInt()
            onRecButtonPositioned(centerX)
        }
    ) {
        LiquidGlassSurface(
            hazeState = hazeState,
            modifier = Modifier
                .graphicsLayer {
                    alpha = if (isLiveCameraMode) 1.0f else 0.42f
                }
                .clip(CircleShape)
                .combinedClickable(
                    role = Role.Button,
                    onClick = onClick,
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (!isLiveCameraMode) {
                            onClick()
                        } else {
                            if (isRecording && !isQuickMenuOpen) {
                                onRecordingLockedNotice()
                            }
                            onToggleQuickMenu()
                        }
                    }
                ),
            shape = CircleShape,
            blurRadius = 20.dp,
            tintColor = tintColor,
            fallbackBackgroundColor = fallbackBg,
            borderTint = borderTint,
            borderStartAlpha = borderStart,
            borderEndAlpha = borderEnd
        ) {
            if (isRecording) {
                Row(
                    modifier = Modifier
                        .height(36.dp)
                        .padding(horizontal = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .graphicsLayer { alpha = dotBreathAlpha }
                            .clip(CircleShape)
                            .background(recRed)
                    )
                    Text(
                        text = formatElapsedDuration(recordingState.elapsedSeconds),
                        style = TextStyle(
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum",
                            letterSpacing = 0.3.sp,
                            shadow = HudCapsuleTextShadow
                        ),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            } else {
                Box(
                    modifier = Modifier.size(36.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.08f))
                            .border(0.85.dp, Color.White.copy(alpha = 0.22f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(11.dp)
                                .clip(CircleShape)
                                .background(recRed)
                        )
                    }
                }
            }
        }
    }
}

val DASHCAM_QUICK_POPOVER_WIDTH = 204.dp

/**
 * Compact neutral smoked translucent Liquid Glass floating popover anchored right below the REC button.
 * Rendered in-window so it shares live Haze backdrop blur with top HUD capsules.
 * Contains strictly ONLY 2 rows:
 *   1. Çözünürlük: 720p | 1080p | 4K
 *   2. FPS: 30 FPS | 60 FPS
 */
@Composable
fun DashcamQuickProfilePopover(
    config: DashcamConfig,
    isRecordingLocked: Boolean,
    hazeState: HazeState,
    onSelectResolution: (DashcamResolution) -> Unit,
    onSelectFps: (DashcamFps) -> Unit,
    modifier: Modifier = Modifier
) {
    val popoverShape = RoundedCornerShape(20.dp)
    val consumeClickSource = remember { MutableInteractionSource() }

    Column(
        modifier = modifier
            .width(DASHCAM_QUICK_POPOVER_WIDTH)
            .clip(popoverShape)
            .hazeEffect(
                state = hazeState,
                style = HazeStyle(
                    backgroundColor = Color.Black.copy(alpha = 0.52f),
                    blurRadius = 22.dp,
                    noiseFactor = 0.03f,
                    tint = HazeTint(Color.White.copy(alpha = 0.05f))
                )
            )
            .background(Color.Black.copy(alpha = 0.50f))
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.14f),
                        Color.Transparent
                    )
                )
            )
            .border(
                width = 1.dp,
                color = Color.White.copy(alpha = 0.22f),
                shape = popoverShape
            )
            .clickable(
                interactionSource = consumeClickSource,
                indication = null,
                onClick = {}
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Row 1: Çözünürlük (720p | 1080p | 4K)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "Çözünürlük",
                style = TextStyle(
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.25.sp,
                    shadow = HudCapsuleTextShadow
                )
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer { alpha = if (isRecordingLocked) 0.52f else 1.0f },
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                DashcamResolution.entries.forEach { res ->
                    QuickPopoverPill(
                        label = res.quickPopoverLabel,
                        selected = config.resolution == res,
                        onClick = { onSelectResolution(res) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Row 2: FPS (30 FPS | 60 FPS)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "FPS",
                style = TextStyle(
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.25.sp,
                    shadow = HudCapsuleTextShadow
                )
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer { alpha = if (isRecordingLocked) 0.52f else 1.0f },
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                DashcamFps.entries.forEach { fpsOpt ->
                    QuickPopoverPill(
                        label = fpsOpt.displayLabel,
                        selected = config.fps == fpsOpt,
                        onClick = { onSelectFps(fpsOpt) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        if (isRecordingLocked) {
            Text(
                text = "Çözünürlük ve FPS değiştirmek için önce kaydı durdurun",
                style = TextStyle(
                    color = Color.White.copy(alpha = 0.74f),
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Normal,
                    lineHeight = 12.sp,
                    shadow = HudCapsuleTextShadow
                )
            )
        }
    }
}

@Composable
private fun QuickPopoverPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val pillShape = CircleShape
    val selectedBgBrush = Brush.verticalGradient(
        colors = listOf(
            HudColors.CyanAccent.copy(alpha = 0.35f),
            HudColors.CyanAccent.copy(alpha = 0.18f)
        )
    )
    val selectedSheenBrush = Brush.verticalGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.12f),
            Color.Transparent
        )
    )
    val borderColor = if (selected) {
        HudColors.CyanAccent.copy(alpha = 0.68f)
    } else {
        Color.White.copy(alpha = 0.16f)
    }

    Box(
        modifier = modifier
            .height(27.dp)
            .clip(pillShape)
            .then(
                if (selected) {
                    Modifier
                        .background(selectedBgBrush)
                        .background(selectedSheenBrush)
                } else {
                    Modifier.background(Color.White.copy(alpha = 0.08f))
                }
            )
            .border(0.85.dp, borderColor, pillShape)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = TextStyle(
                color = if (selected) Color.White else Color.White.copy(alpha = 0.84f),
                fontSize = 10.5.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                fontFeatureSettings = "tnum",
                shadow = HudCapsuleTextShadow
            ),
            maxLines = 1,
            softWrap = false
        )
    }
}

private fun formatElapsedDuration(totalSeconds: Int): String {
    val safe = totalSeconds.coerceAtLeast(0)
    val hours = safe / 3600
    val minutes = (safe % 3600) / 60
    val seconds = safe % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}

@Composable
private fun LiveDateTimeGlassPill(
    hazeState: HazeState,
    modifier: Modifier = Modifier
) {
    val formatter = remember {
        SimpleDateFormat("dd.MM.yyyy • HH:mm", Locale.getDefault())
    }
    var formattedDateTime by remember {
        mutableStateOf(formatter.format(Date()))
    }

    LaunchedEffect(formatter) {
        while (true) {
            val current = formatter.format(Date())
            if (current != formattedDateTime) {
                formattedDateTime = current
            }
            delay(1_000L)
        }
    }

    LiquidGlassSurface(
        hazeState = hazeState,
        modifier = modifier,
        shape = CircleShape,
        blurRadius = 18.dp,
        tintColor = Color(0x20FFFFFF),
        fallbackBackgroundColor = Color(0xC209111E),
        borderStartAlpha = 0.48f,
        borderEndAlpha = 0.16f
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Schedule,
                contentDescription = null,
                tint = Color(0xFFB7F6FF),
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = formattedDateTime,
                style = TextStyle(
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                    letterSpacing = 0.2.sp,
                    shadow = HudCapsuleTextShadow
                ),
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun GlassSegmentChip(
    selected: Boolean,
    label: String,
    icon: ImageVector,
    contentDescription: String,
    accentColor: Color,
    onClick: () -> Unit
) {
    val bgBrush = if (selected) {
        Brush.verticalGradient(
            colors = listOf(
                accentColor.copy(alpha = 0.36f),
                accentColor.copy(alpha = 0.19f)
            )
        )
    } else {
        Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.10f),
                Color.White.copy(alpha = 0.04f)
            )
        )
    }
    val borderColor = if (selected) accentColor.copy(alpha = 0.70f) else Color.White.copy(alpha = 0.24f)
    val contentColor = if (selected) Color.White else Color.White.copy(alpha = 0.88f)
    val iconColor = if (selected) accentColor else Color.White.copy(alpha = 0.85f)

    Row(
        modifier = Modifier
            .height(28.dp)
            .clip(RoundedCornerShape(50))
            .background(bgBrush)
            .border(0.85.dp, borderColor, RoundedCornerShape(50))
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = iconColor,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = label,
            style = TextStyle(
                color = contentColor,
                fontSize = 11.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                shadow = HudCapsuleTextShadow
            ),
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun GlassCapsuleIconButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    activeColor: Color,
    defaultTint: Color,
    onClick: () -> Unit
) {
    val bgColor = if (active) activeColor.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.10f)
    val borderColor = if (active) activeColor.copy(alpha = 0.68f) else Color.White.copy(alpha = 0.24f)
    val tint = if (active) activeColor else defaultTint.copy(alpha = 0.94f)

    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(bgColor)
            .border(0.85.dp, borderColor, CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(16.dp)
        )
    }
}
