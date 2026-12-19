package com.adas.assistant.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adas.assistant.core.model.DistanceZone
import com.adas.assistant.core.model.LaneThresholdProfile
import com.adas.assistant.core.model.SupervisorTelemetry
import com.adas.assistant.ui.theme.HudCapsuleTextShadow
import com.adas.assistant.ui.theme.HudColors
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import java.util.Locale

@Composable
fun ModuleStatusCard(
    isVehicleModelLoaded: Boolean,
    nearestVehicleDistanceMeters: Float?,
    nearestVehicleZone: DistanceZone? = null,
    isLowLightMode: Boolean = false,
    isLaneTrackingEnabled: Boolean,
    isOpenCvInitialized: Boolean,
    isLaneDeparting: Boolean,
    isTrafficSignEnabled: Boolean = true,
    isTrafficSignDetectorReady: Boolean = true,
    activeSpeedLimitKmh: Int? = null,
    isOverspeeding: Boolean = false,
    isSupervisorEnabled: Boolean = true,
    supervisorTelemetry: SupervisorTelemetry = SupervisorTelemetry(),
    hazeState: HazeState,
    modifier: Modifier = Modifier
) {
    val module2Badge = when {
        !isVehicleModelLoaded -> "MODEL EKSİK"
        nearestVehicleDistanceMeters != null && isLowLightMode ->
            String.format(Locale.US, "%.1fm • GECE", nearestVehicleDistanceMeters)
        nearestVehicleDistanceMeters != null ->
            String.format(Locale.US, "%.1fm", nearestVehicleDistanceMeters)
        isLowLightMode -> "AKTİF • TÜNEL"
        else -> "AKTİF"
    }
    val module2Color = when {
        !isVehicleModelLoaded -> HudColors.AmberWarn
        nearestVehicleZone == DistanceZone.DANGER -> HudColors.CrimsonAlert
        nearestVehicleZone == DistanceZone.CAUTION -> HudColors.YellowCaution
        nearestVehicleDistanceMeters != null && nearestVehicleDistanceMeters < 12f -> HudColors.CrimsonAlert
        else -> HudColors.EmeraldOk
    }

    val module3Badge = when {
        !isLaneTrackingEnabled -> "KAPALI"
        !isOpenCvInitialized -> "OPENCV HATA"
        isLaneDeparting -> "İHLAL!"
        else -> "AKTİF"
    }
    val module3Color = when {
        !isLaneTrackingEnabled -> Color.White.copy(alpha = 0.65f)
        !isOpenCvInitialized -> HudColors.AmberWarn
        isLaneDeparting -> HudColors.CrimsonAlert
        else -> HudColors.EmeraldOk
    }

    val module4Badge = when {
        !isTrafficSignEnabled -> "KAPALI"
        !isTrafficSignDetectorReady -> "DEVRE DIŞI"
        isOverspeeding && activeSpeedLimitKmh != null -> "${activeSpeedLimitKmh} AŞIM!"
        activeSpeedLimitKmh != null -> "$activeSpeedLimitKmh km/s"
        else -> "AKTİF"
    }
    val module4Color = when {
        !isTrafficSignEnabled -> Color.White.copy(alpha = 0.65f)
        !isTrafficSignDetectorReady -> HudColors.AmberWarn
        isOverspeeding && activeSpeedLimitKmh != null -> HudColors.AmberWarn
        activeSpeedLimitKmh != null -> HudColors.CyanAccent
        else -> HudColors.EmeraldOk
    }

    val profileColor = when {
        !isSupervisorEnabled -> Color.White.copy(alpha = 0.65f)
        supervisorTelemetry.activeLaneProfile == LaneThresholdProfile.PARLAMA_ISLAK -> HudColors.AmberWarn
        supervisorTelemetry.activeLaneProfile == LaneThresholdProfile.DUSUK_ISIK -> HudColors.CyanAccent
        else -> HudColors.EmeraldOk
    }

    val cardShape = RoundedCornerShape(22.dp)

    Box(
        modifier = modifier
            .width(258.dp)
            .clip(cardShape)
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
            .border(1.dp, Color.White.copy(alpha = 0.22f), cardShape)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 15.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(
                text = "MODÜL DURUMU",
                style = TextStyle(
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp,
                    shadow = HudCapsuleTextShadow
                )
            )
            ModuleStatusRow("1. Kamera & GPS Hız", "AKTİF", HudColors.EmeraldOk)
            ModuleStatusRow("2. Araç & Mesafe", module2Badge, module2Color)
            ModuleStatusRow("3. Şerit Takip", module3Badge, module3Color)
            ModuleStatusRow("4. Hız Tabelası OCR", module4Badge, module4Color)

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp)
                    .height(0.75.dp)
                    .background(Color.White.copy(alpha = 0.16f))
            )

            Text(
                text = "Öz-Denetleyici Durumu",
                style = TextStyle(
                    color = Color.White.copy(alpha = 0.74f),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.3.sp,
                    shadow = HudCapsuleTextShadow
                )
            )
            ModuleStatusRow(
                title = "Aktif Şerit Profili",
                badge = supervisorTelemetry.activeLaneProfile.displayLabel,
                color = profileColor
            )
            ModuleStatusRow(
                title = "Şerit Oto-Sıfırlama",
                badge = "${supervisorTelemetry.laneAutoResetCount}",
                color = if (supervisorTelemetry.laneAutoResetCount > 0) {
                    HudColors.CyanAccent
                } else {
                    Color.White.copy(alpha = 0.82f)
                }
            )
            ModuleStatusRow(
                title = "Tabela Kurtarma",
                badge = "${supervisorTelemetry.signRecoveryCount}",
                color = if (supervisorTelemetry.signRecoveryCount > 0) {
                    HudColors.EmeraldOk
                } else {
                    Color.White.copy(alpha = 0.82f)
                }
            )
            ModuleStatusRow(
                title = "Bastırılan Sahte Alarm",
                badge = "${supervisorTelemetry.suppressedFalseAlarmCount}",
                color = if (supervisorTelemetry.suppressedFalseAlarmCount > 0) {
                    HudColors.AmberWarn
                } else {
                    Color.White.copy(alpha = 0.82f)
                }
            )
        }
    }
}

@Composable
private fun ModuleStatusRow(
    title: String,
    badge: String,
    color: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            text = title,
            color = Color.White.copy(alpha = 0.92f),
            fontSize = 11.sp,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = badge,
            color = color,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold
        )
    }
}
