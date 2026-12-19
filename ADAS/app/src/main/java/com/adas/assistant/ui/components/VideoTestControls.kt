package com.adas.assistant.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FolderSpecial
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adas.assistant.core.model.DashcamBitrateQuality
import com.adas.assistant.core.model.DashcamConfig
import com.adas.assistant.core.model.DashcamFps
import com.adas.assistant.core.model.DashcamLoopDuration
import com.adas.assistant.core.model.DashcamRecordMode
import com.adas.assistant.core.model.DashcamRecordingState
import com.adas.assistant.core.model.DashcamResolution
import com.adas.assistant.core.model.DashcamStorageLimit
import com.adas.assistant.core.model.DrivingSessionSummary
import com.adas.assistant.core.model.InputSourceMode
import com.adas.assistant.core.model.LaneThresholdProfile
import com.adas.assistant.core.model.SupervisorTelemetry
import com.adas.assistant.ui.theme.HudColors
import com.adas.assistant.ui.theme.LiquidGlassSurface
import dev.chrisbanes.haze.HazeState
import kotlin.math.roundToInt

@Composable
fun VideoTestControls(
    inputMode: InputSourceMode,
    selectedVideoName: String?,
    hasVideoSelected: Boolean,
    isVideoPlaying: Boolean,
    isLaneTrackingEnabled: Boolean,
    calibratedCenterX: Float = 0.50f,
    isTrafficSignEnabled: Boolean = true,
    activeSpeedLimitKmh: Int? = null,
    isSimulatedSpeedEnabled: Boolean,
    simulatedSpeedKmh: Int,
    isAudioAlertsEnabled: Boolean = true,
    isDebugOverlayEnabled: Boolean = false,
    isSupervisorEnabled: Boolean = true,
    supervisorTelemetry: SupervisorTelemetry = SupervisorTelemetry(),
    isLowLightMode: Boolean = false,
    ambientLuma: Int = 128,
    drivingSummary: DrivingSessionSummary = DrivingSessionSummary(),
    dashcamConfig: DashcamConfig = DashcamConfig(),
    dashcamRecordingState: DashcamRecordingState = DashcamRecordingState(),
    isVehicleModelLoaded: Boolean = true,
    nearestVehicleDistanceMeters: Float? = null,
    isOpenCvInitialized: Boolean = true,
    isLaneDeparting: Boolean = false,
    isTrafficSignDetectorReady: Boolean = true,
    isOverspeeding: Boolean = false,
    hazeState: HazeState,
    onModeSelected: (InputSourceMode) -> Unit = {},
    onOpenRecordedVideosClick: () -> Unit = {},
    onPickVideoClick: () -> Unit,
    onToggleVideoPlayPause: () -> Unit,
    onLaneTrackingToggle: (Boolean) -> Unit,
    onRecalibrateLaneCenterClick: () -> Unit = {},
    onTrafficSignToggle: (Boolean) -> Unit = {},
    onAudioAlertsToggle: (Boolean) -> Unit = {},
    onDebugOverlayToggle: (Boolean) -> Unit = {},
    onSupervisorToggle: (Boolean) -> Unit = {},
    onSimulatedSpeedToggle: (Boolean) -> Unit,
    onSimulatedSpeedChanged: (Int) -> Unit,
    onDashcamConfigChanged: (DashcamConfig) -> Unit = {},
    onDashcamAudioToggleRequested: (Boolean) -> Unit = {},
    onResetDrivingSummaryClick: () -> Unit = {},
    onTestAudioClick: () -> Unit,
    onCloseClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    LiquidGlassSurface(
        hazeState = hazeState,
        modifier = modifier.width(336.dp),
        shape = RoundedCornerShape(24.dp),
        blurRadius = 26.dp,
        tintColor = Color(0x360C1422),
        fallbackBackgroundColor = Color(0xB80A1220),
        borderTint = Color.White,
        borderStartAlpha = 0.48f,
        borderEndAlpha = 0.14f
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Ayarlar & Test Paneli",
                    color = Color(0xFFB7F6FF),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.4.sp
                )
                PanelGlassCircleButton(
                    onClick = onCloseClick,
                    size = 30.dp
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Paneli Kapat",
                        tint = Color.White,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }

            // Source Selection & Video Test Management (moved cleanly inside Settings & Test Panel)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.06f))
                    .border(0.75.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 11.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "GÖRÜNTÜ KAYNAĞI & KAYITLAR",
                    color = Color(0xFFB7F6FF),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val isLiveCamera = inputMode == InputSourceMode.LIVE_CAMERA
                    PanelGlassButton(
                        onClick = {
                            if (!isLiveCamera) onModeSelected(InputSourceMode.LIVE_CAMERA)
                        },
                        accentColor = HudColors.EmeraldOk,
                        isAccentFilled = isLiveCamera,
                        horizontalPadding = 8.dp,
                        modifier = Modifier.weight(0.92f)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Videocam,
                            contentDescription = null,
                            tint = if (isLiveCamera) Color(0xFFD8FFE9) else Color.White.copy(alpha = 0.82f),
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Canlı Kamera",
                            color = Color.White,
                            fontSize = 10.5.sp,
                            fontWeight = if (isLiveCamera) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false
                        )
                    }

                    PanelGlassButton(
                        onClick = onOpenRecordedVideosClick,
                        accentColor = HudColors.CyanAccent,
                        isAccentFilled = false,
                        horizontalPadding = 8.dp,
                        modifier = Modifier.weight(1.08f)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FolderSpecial,
                            contentDescription = null,
                            tint = Color(0xFFD6F9FF),
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Kaydedilen Videolar",
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PanelGlassButton(
                        onClick = onPickVideoClick,
                        accentColor = HudColors.CyanAccent,
                        isAccentFilled = inputMode == InputSourceMode.VIDEO_TEST,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.VideoLibrary,
                            contentDescription = null,
                            tint = Color(0xFFD6F9FF),
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = when {
                                inputMode != InputSourceMode.VIDEO_TEST -> "Video Seç & Test Başlat"
                                hasVideoSelected -> "Video Değiştir"
                                else -> ".mp4 Video Seç"
                            },
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }

                    if (inputMode == InputSourceMode.VIDEO_TEST && hasVideoSelected) {
                        PanelGlassCircleButton(
                            onClick = onToggleVideoPlayPause,
                            size = 38.dp
                        ) {
                            Icon(
                                imageVector = if (isVideoPlaying) {
                                    Icons.Rounded.Pause
                                } else {
                                    Icons.Rounded.PlayArrow
                                },
                                contentDescription = if (isVideoPlaying) "Duraklat" else "Oynat",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                if (inputMode == InputSourceMode.VIDEO_TEST && !selectedVideoName.isNullOrBlank()) {
                    Text(
                        text = "Dosya: $selectedVideoName",
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Şerit Takip Sistemi (LDW)",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = when {
                            !isLaneTrackingEnabled -> "Kapalı"
                            isDebugOverlayEnabled -> "Açık (Kalibre merkez: %${(calibratedCenterX * 100f).roundToInt()})"
                            else -> "Açık (Otomatik merkez kalibrasyonu aktif)"
                        },
                        color = Color.White.copy(alpha = 0.75f),
                        fontSize = 11.sp
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                PanelGlassSwitch(
                    checked = isLaneTrackingEnabled,
                    onCheckedChange = onLaneTrackingToggle,
                    checkedColor = HudColors.EmeraldOk
                )
            }

            if (isLaneTrackingEnabled) {
                PanelGlassButton(
                    onClick = onRecalibrateLaneCenterClick,
                    accentColor = HudColors.CyanAccent,
                    isAccentFilled = false,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = Color(0xFFB7F6FF),
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Şerit Merkezini Sıfırla",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Hız Tabelası Okuma (TSR)",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = when {
                            !isTrafficSignEnabled -> "Kapalı"
                            activeSpeedLimitKmh != null -> "Açık (Son tabela: $activeSpeedLimitKmh km/s)"
                            else -> "Açık (Arka plan ROI tabela OCR)"
                        },
                        color = Color.White.copy(alpha = 0.70f),
                        fontSize = 11.sp
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                PanelGlassSwitch(
                    checked = isTrafficSignEnabled,
                    onCheckedChange = onTrafficSignToggle,
                    checkedColor = HudColors.EmeraldOk
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Sesli Uyarılar",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (isAudioAlertsEnabled) {
                            "Açık (FCW • LDW • Hız Aşımı tonları)"
                        } else {
                            "Kapalı (Sessiz sürüş)"
                        },
                        color = Color.White.copy(alpha = 0.70f),
                        fontSize = 11.sp
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                PanelGlassSwitch(
                    checked = isAudioAlertsEnabled,
                    onCheckedChange = onAudioAlertsToggle,
                    checkedColor = HudColors.EmeraldOk
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Öz-Denetleyici (Auto-Heal)",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (isSupervisorEnabled) {
                            "Açık (Profil: ${supervisorTelemetry.activeLaneProfile.displayLabel})"
                        } else {
                            "Kapalı (Standart V2.5 algılama hattı)"
                        },
                        color = Color.White.copy(alpha = 0.70f),
                        fontSize = 11.sp
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                PanelGlassSwitch(
                    checked = isSupervisorEnabled,
                    onCheckedChange = onSupervisorToggle,
                    checkedColor = HudColors.EmeraldOk
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Geliştirici / Debug Kutuları",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (isDebugOverlayEnabled) {
                            "Açık (Sarı ADAY kutuları • Işık: $ambientLuma)"
                        } else {
                            "Kapalı (Temiz sunum ve sürüş görünümü)"
                        },
                        color = Color.White.copy(alpha = 0.70f),
                        fontSize = 11.sp
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                PanelGlassSwitch(
                    checked = isDebugOverlayEnabled,
                    onCheckedChange = onDebugOverlayToggle,
                    checkedColor = HudColors.AmberWarn
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Test Hızı Slider'ı",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (isSimulatedSpeedEnabled) {
                            "Aktif: $simulatedSpeedKmh km/s"
                        } else {
                            "Kapalı (Gerçek GPS aktif)"
                        },
                        color = Color.White.copy(alpha = 0.70f),
                        fontSize = 11.sp
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                PanelGlassSwitch(
                    checked = isSimulatedSpeedEnabled,
                    onCheckedChange = onSimulatedSpeedToggle,
                    checkedColor = HudColors.CyanAccent
                )
            }

            if (isSimulatedSpeedEnabled) {
                LiquidGlassSlider(
                    value = simulatedSpeedKmh.toFloat(),
                    onValueChange = { onSimulatedSpeedChanged(it.roundToInt()) },
                    valueRange = 0f..160f,
                    accentColor = HudColors.CyanAccent
                )
            }

            PanelGlassButton(
                onClick = onTestAudioClick,
                accentColor = Color.White,
                isAccentFilled = false,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Rounded.VolumeUp,
                    contentDescription = null,
                    tint = Color(0xFFB7F6FF),
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Bip + Türkçe Sesli Uyarı Testi",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false
                )
            }

            // Dashcam Recording Settings Card ("Araç Kamerası (Dashcam) Ayarları")
            DashcamSettingsGlassSection(
                config = dashcamConfig,
                recordingState = dashcamRecordingState,
                onConfigChanged = onDashcamConfigChanged,
                onAudioToggleRequested = onDashcamAudioToggleRequested
            )

            // Compact Liquid Glass Driving Session Summary ("Sürüş Özeti")
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.11f),
                                Color.Black.copy(alpha = 0.28f)
                            )
                        )
                    )
                    .border(0.75.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "SÜRÜŞ ÖZETİ",
                        color = Color(0xFFB7F6FF),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color.White.copy(alpha = 0.14f))
                            .border(0.75.dp, Color.White.copy(alpha = 0.34f), RoundedCornerShape(50))
                            .clickable(role = Role.Button, onClick = onResetDrivingSummaryClick)
                            .padding(horizontal = 9.dp, vertical = 3.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Özeti Sıfırla",
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                InlineStatusLine(
                    title = "Maksimum Hız",
                    badge = "${drivingSummary.maxSpeedKmh} km/s",
                    color = HudColors.CyanAccent
                )
                InlineStatusLine(
                    title = "Yakın Takip Uyarısı",
                    badge = "${drivingSummary.forwardCollisionAlertCount}",
                    color = if (drivingSummary.forwardCollisionAlertCount > 0) {
                        HudColors.AmberWarn
                    } else {
                        Color.White.copy(alpha = 0.80f)
                    }
                )
                InlineStatusLine(
                    title = "Şerit İhlali",
                    badge = "${drivingSummary.laneDepartureAlertCount}",
                    color = if (drivingSummary.laneDepartureAlertCount > 0) {
                        HudColors.CrimsonAlert
                    } else {
                        Color.White.copy(alpha = 0.80f)
                    }
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .height(0.75.dp)
                        .background(Color.White.copy(alpha = 0.16f))
                )

                Text(
                    text = "Öz-Denetleyici Durumu",
                    color = Color.White.copy(alpha = 0.76f),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.3.sp
                )

                val summaryProfileColor = when {
                    !isSupervisorEnabled -> Color.White.copy(alpha = 0.65f)
                    supervisorTelemetry.activeLaneProfile == LaneThresholdProfile.PARLAMA_ISLAK -> HudColors.AmberWarn
                    supervisorTelemetry.activeLaneProfile == LaneThresholdProfile.DUSUK_ISIK -> HudColors.CyanAccent
                    else -> HudColors.EmeraldOk
                }
                InlineStatusLine(
                    title = "Aktif Şerit Profili",
                    badge = supervisorTelemetry.activeLaneProfile.displayLabel,
                    color = summaryProfileColor
                )
                InlineStatusLine(
                    title = "Şerit Oto-Sıfırlama",
                    badge = "${supervisorTelemetry.laneAutoResetCount}",
                    color = if (supervisorTelemetry.laneAutoResetCount > 0) {
                        HudColors.CyanAccent
                    } else {
                        Color.White.copy(alpha = 0.80f)
                    }
                )
                InlineStatusLine(
                    title = "Tabela Kurtarma",
                    badge = "${supervisorTelemetry.signRecoveryCount}",
                    color = if (supervisorTelemetry.signRecoveryCount > 0) {
                        HudColors.EmeraldOk
                    } else {
                        Color.White.copy(alpha = 0.80f)
                    }
                )
                InlineStatusLine(
                    title = "Bastırılan Sahte Alarm",
                    badge = "${supervisorTelemetry.suppressedFalseAlarmCount}",
                    color = if (supervisorTelemetry.suppressedFalseAlarmCount > 0) {
                        HudColors.AmberWarn
                    } else {
                        Color.White.copy(alpha = 0.80f)
                    }
                )
            }
        }
    }
}

@Composable
private fun DashcamSettingsGlassSection(
    config: DashcamConfig,
    recordingState: DashcamRecordingState,
    onConfigChanged: (DashcamConfig) -> Unit,
    onAudioToggleRequested: (Boolean) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.09f),
                        Color.Black.copy(alpha = 0.28f)
                    )
                )
            )
            .border(0.75.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "ARAÇ KAMERASI (DASHCAM) AYARLARI",
                color = Color(0xFFB7F6FF),
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.7.sp
            )
            val boundProfile = recordingState.activeProfileText
            if (recordingState.isRecording) {
                Text(
                    text = if (!boundProfile.isNullOrBlank()) "KAYITTA • $boundProfile" else "KAYITTA",
                    color = Color(0xFFFF5E6E),
                    fontSize = 9.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    softWrap = false
                )
            } else if (!boundProfile.isNullOrBlank()) {
                Text(
                    text = "Aktif: $boundProfile",
                    color = HudColors.EmeraldOk,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        // 1. Resolution: 720p / 1080p / 4K (UHD)
        DashcamSettingLabel("Çözünürlük")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            DashcamResolution.entries.forEach { res ->
                DashcamOptionChip(
                    label = res.shortChipLabel,
                    selected = config.resolution == res,
                    onClick = {
                        if (config.resolution != res) {
                            onConfigChanged(config.copy(resolution = res))
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // 2. Frame Rate: 30 FPS / 60 FPS
        DashcamSettingLabel("Kare Hızı (FPS)")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            DashcamFps.entries.forEach { fpsOpt ->
                DashcamOptionChip(
                    label = fpsOpt.displayLabel,
                    selected = config.fps == fpsOpt,
                    onClick = {
                        if (config.fps != fpsOpt) {
                            onConfigChanged(config.copy(fps = fpsOpt))
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // 3. Video Quality (Bitrate): Ekonomik / Dengeli / Yüksek (truthfully reflects actual bound resolution/FPS)
        val effectiveResForBitrate = recordingState.boundResolution ?: config.resolution
        val effectiveFpsForBitrate = recordingState.boundFps ?: config.fps
        val activeMbps = config.bitrateQuality.resolveBitrateBps(
            effectiveResForBitrate,
            effectiveFpsForBitrate
        ) / 1_000_000
        DashcamSettingLabel("Görüntü Kalitesi (Bitrate • ~$activeMbps Mbps)")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            DashcamBitrateQuality.entries.forEach { quality ->
                DashcamOptionChip(
                    label = "${quality.displayLabel} (${quality.subLabel})",
                    selected = config.bitrateQuality == quality,
                    compactFont = true,
                    onClick = {
                        if (config.bitrateQuality != quality) {
                            onConfigChanged(config.copy(bitrateQuality = quality))
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // 4. Recording Mode: Manuel / Döngüsel (Loop)
        DashcamSettingLabel("Kayıt Modu")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            DashcamRecordMode.entries.forEach { mode ->
                DashcamOptionChip(
                    label = mode.displayLabel,
                    selected = config.recordMode == mode,
                    onClick = {
                        if (config.recordMode != mode) {
                            onConfigChanged(config.copy(recordMode = mode))
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // 5. Loop Clip Duration (visible only when Loop mode is selected): 1 dk / 3 dk / 5 dk
        if (config.recordMode == DashcamRecordMode.LOOP) {
            DashcamSettingLabel("Klip Süresi (Döngüsel)")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                DashcamLoopDuration.entries.forEach { dur ->
                    DashcamOptionChip(
                        label = dur.displayLabel,
                        selected = config.loopDuration == dur,
                        onClick = {
                            if (config.loopDuration != dur) {
                                onConfigChanged(config.copy(loopDuration = dur))
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // 6. Maximum Storage Quota: 500 MB / 1 GB / 2 GB / 4 GB / Sınırsız
        DashcamSettingLabel("Maksimum Depolama (Movies/ADAS_Dashcam)")
        val allStorageLimits = DashcamStorageLimit.entries
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            allStorageLimits.take(3).forEach { limit ->
                DashcamOptionChip(
                    label = limit.displayLabel,
                    selected = config.storageLimit == limit,
                    onClick = {
                        if (config.storageLimit != limit) {
                            onConfigChanged(config.copy(storageLimit = limit))
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            allStorageLimits.drop(3).forEach { limit ->
                DashcamOptionChip(
                    label = limit.displayLabel,
                    selected = config.storageLimit == limit,
                    onClick = {
                        if (config.storageLimit != limit) {
                            onConfigChanged(config.copy(storageLimit = limit))
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // 7. Video Speed/Date/Time Watermark Stamp Switch (default ON)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Videoda Hız, Tarih ve Saat Damgası",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = if (config.isStampEnabled) {
                        "Açık (Temiz yol videosu + alt köşe GPS damgası)"
                    } else {
                        "Kapalı (Salt temiz yol görüntüsü)"
                    },
                    color = Color.White.copy(alpha = 0.68f),
                    fontSize = 10.sp
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            PanelGlassSwitch(
                checked = config.isStampEnabled,
                onCheckedChange = { enabled ->
                    onConfigChanged(config.copy(isStampEnabled = enabled))
                },
                checkedColor = HudColors.CyanAccent
            )
        }

        // 8. Microphone Audio Recording Switch (default OFF; requests RECORD_AUDIO permission on enable)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Ses Kaydı (Mikrofon)",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = if (config.isAudioEnabled) {
                        "Açık (Araç içi ses kayda dahil)"
                    } else {
                        "Kapalı (Sessiz video kaydı)"
                    },
                    color = Color.White.copy(alpha = 0.68f),
                    fontSize = 10.sp
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            PanelGlassSwitch(
                checked = config.isAudioEnabled,
                onCheckedChange = onAudioToggleRequested,
                checkedColor = HudColors.EmeraldOk
            )
        }

        if (recordingState.isRecording) {
            Text(
                text = "Not: Kalite/damga değişiklikleri mevcut klip tamamlandığında uygulanır.",
                color = Color(0xFFFFD8A8),
                fontSize = 10.sp
            )
        }
    }
}

@Composable
private fun DashcamSettingLabel(title: String) {
    Text(
        text = title,
        color = Color.White.copy(alpha = 0.84f),
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium
    )
}

@Composable
private fun DashcamOptionChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compactFont: Boolean = false
) {
    val bgBrush = if (selected) {
        Brush.verticalGradient(
            colors = listOf(
                HudColors.CyanAccent.copy(alpha = 0.34f),
                HudColors.CyanAccent.copy(alpha = 0.16f)
            )
        )
    } else {
        Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.12f),
                Color.White.copy(alpha = 0.05f)
            )
        )
    }
    val borderColor = if (selected) {
        HudColors.CyanAccent.copy(alpha = 0.72f)
    } else {
        Color.White.copy(alpha = 0.20f)
    }

    Box(
        modifier = modifier
            .height(29.dp)
            .clip(RoundedCornerShape(50))
            .background(bgBrush)
            .border(0.85.dp, borderColor, RoundedCornerShape(50))
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else Color.White.copy(alpha = 0.82f),
            fontSize = if (compactFont) 9.5.sp else 10.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun InlineStatusLine(
    title: String,
    badge: String,
    color: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            color = Color.White.copy(alpha = 0.88f),
            fontSize = 11.sp
        )
        Text(
            text = badge,
            color = color,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun PanelGlassButton(
    onClick: () -> Unit,
    accentColor: Color,
    isAccentFilled: Boolean,
    modifier: Modifier = Modifier,
    horizontalPadding: androidx.compose.ui.unit.Dp = 14.dp,
    content: @Composable RowScope.() -> Unit
) {
    val bgBrush = if (isAccentFilled) {
        Brush.verticalGradient(
            colors = listOf(
                accentColor.copy(alpha = 0.34f),
                accentColor.copy(alpha = 0.16f)
            )
        )
    } else {
        Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.16f),
                Color.White.copy(alpha = 0.06f)
            )
        )
    }
    val borderBrush = Brush.linearGradient(
        colors = listOf(
            if (isAccentFilled) accentColor.copy(alpha = 0.65f) else Color.White.copy(alpha = 0.44f),
            if (isAccentFilled) accentColor.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.16f)
        )
    )

    Row(
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(50))
            .background(bgBrush)
            .border(1.dp, borderBrush, RoundedCornerShape(50))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = horizontalPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        content = content
    )
}

@Composable
private fun PanelGlassCircleButton(
    onClick: () -> Unit,
    size: androidx.compose.ui.unit.Dp,
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.20f),
                        Color.White.copy(alpha = 0.07f)
                    )
                )
            )
            .border(
                width = 1.dp,
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.50f),
                        Color.White.copy(alpha = 0.16f)
                    )
                ),
                shape = CircleShape
            )
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@Composable
private fun PanelGlassSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    checkedColor: Color
) {
    val trackTop by animateColorAsState(
        targetValue = if (checked) checkedColor.copy(alpha = 0.56f) else Color.White.copy(alpha = 0.18f),
        animationSpec = tween(durationMillis = 180),
        label = "panelSwitchTrackTop"
    )
    val trackBottom by animateColorAsState(
        targetValue = if (checked) checkedColor.copy(alpha = 0.34f) else Color.White.copy(alpha = 0.08f),
        animationSpec = tween(durationMillis = 180),
        label = "panelSwitchTrackBottom"
    )
    val borderColor by animateColorAsState(
        targetValue = if (checked) checkedColor.copy(alpha = 0.72f) else Color.White.copy(alpha = 0.32f),
        animationSpec = tween(durationMillis = 180),
        label = "panelSwitchBorder"
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 22.dp else 3.dp,
        animationSpec = tween(durationMillis = 180),
        label = "panelSwitchThumb"
    )
    val interactionSource = remember { MutableInteractionSource() }

    Box(
        modifier = Modifier
            .width(48.dp)
            .height(28.dp)
            .clip(RoundedCornerShape(50))
            .background(Brush.verticalGradient(listOf(trackTop, trackBottom)))
            .border(1.dp, borderColor, RoundedCornerShape(50))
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
                            Color.White.copy(alpha = 0.98f),
                            Color(0xFFDCEBF8).copy(alpha = 0.84f)
                        )
                    )
                )
                .border(0.75.dp, Color.White, CircleShape)
        )
    }
}

@Composable
private fun LiquidGlassSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val thumbWidthDp = 28.dp
    val thumbHeightDp = 20.dp
    val thumbWidthPx = with(density) { thumbWidthDp.toPx() }
    var trackWidthPx by remember { mutableFloatStateOf(0f) }

    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(1e-4f)
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    val usablePx = (trackWidthPx - thumbWidthPx).coerceAtLeast(0f)
    val thumbOffsetPx = fraction * usablePx
    val activeFillWidthDp = with(density) { (thumbOffsetPx + thumbWidthPx * 0.5f).toDp() }

    fun updateFromX(xPx: Float) {
        if (trackWidthPx <= 0f) return
        val usable = (trackWidthPx - thumbWidthPx).coerceAtLeast(1f)
        val nextFraction = ((xPx - thumbWidthPx / 2f) / usable).coerceIn(0f, 1f)
        currentOnValueChange(valueRange.start + nextFraction * span)
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(28.dp)
            .onSizeChanged { trackWidthPx = it.width.toFloat() }
            .pointerInput(valueRange) {
                detectTapGestures { offset -> updateFromX(offset.x) }
            }
            .pointerInput(valueRange) {
                detectHorizontalDragGestures(
                    onDragStart = { offset -> updateFromX(offset.x) },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        updateFromX(change.position.x)
                    }
                )
            },
        contentAlignment = Alignment.CenterStart
    ) {
        // Frosted glass slider track
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(50))
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.16f),
                            Color.White.copy(alpha = 0.06f)
                        )
                    )
                )
                .border(0.75.dp, Color.White.copy(alpha = 0.26f), RoundedCornerShape(50))
        )

        // Luminous active fill track
        Box(
            modifier = Modifier
                .width(activeFillWidthDp)
                .height(8.dp)
                .clip(RoundedCornerShape(50))
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(
                            accentColor.copy(alpha = 0.50f),
                            accentColor.copy(alpha = 0.88f)
                        )
                    )
                )
        )

        // Refractive translucent capsule thumb
        Box(
            modifier = Modifier
                .offset { IntOffset(thumbOffsetPx.roundToInt(), 0) }
                .width(thumbWidthDp)
                .height(thumbHeightDp)
                .clip(RoundedCornerShape(50))
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.96f),
                            Color(0xFFDCEBF8).copy(alpha = 0.72f)
                        )
                    )
                )
                .border(
                    width = 1.dp,
                    brush = Brush.linearGradient(
                        colors = listOf(
                            Color.White,
                            accentColor.copy(alpha = 0.55f)
                        )
                    ),
                    shape = RoundedCornerShape(50)
                )
        )
    }
}
