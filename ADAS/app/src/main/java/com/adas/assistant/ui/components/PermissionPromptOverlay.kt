package com.adas.assistant.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adas.assistant.ui.theme.HudColors
import com.adas.assistant.ui.theme.LiquidGlassSurface
import dev.chrisbanes.haze.HazeState

@Composable
fun PermissionPromptOverlay(
    hazeState: HazeState,
    onGrantPermissionsClick: () -> Unit,
    onSwitchToVideoModeClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        LiquidGlassSurface(
            hazeState = hazeState,
            modifier = Modifier.widthIn(max = 460.dp),
            shape = RoundedCornerShape(26.dp),
            blurRadius = 26.dp,
            tintColor = Color(0x360C1422),
            fallbackBackgroundColor = Color(0xB80A1220),
            borderStartAlpha = 0.46f,
            borderEndAlpha = 0.14f
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Videocam,
                        contentDescription = null,
                        tint = HudColors.CyanAccent,
                        modifier = Modifier.size(24.dp)
                    )
                    Text(
                        text = "Kamera ve Konum İzni Gerekli",
                        color = Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Text(
                    text = "Canlı yol görüntüsü ve GPS üzerinden anlık hız (km/s) gösterimi için Kamera ve Hassas Konum izinlerini onaylayın. İsterseniz doğrudan Video Test Modu ile galerideki .mp4 dashcam kayıtlarını da açabilirsiniz.",
                    color = Color.White.copy(alpha = 0.78f),
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .height(38.dp)
                            .clip(RoundedCornerShape(50))
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        HudColors.CyanAccent.copy(alpha = 0.36f),
                                        HudColors.CyanAccent.copy(alpha = 0.18f)
                                    )
                                )
                            )
                            .border(1.dp, HudColors.CyanAccent.copy(alpha = 0.65f), RoundedCornerShape(50))
                            .clickable(role = Role.Button, onClick = onGrantPermissionsClick)
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "İzinleri Ver",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }

                    Spacer(modifier = Modifier.width(2.dp))

                    Row(
                        modifier = Modifier
                            .height(38.dp)
                            .clip(RoundedCornerShape(50))
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.White.copy(alpha = 0.16f),
                                        Color.White.copy(alpha = 0.06f)
                                    )
                                )
                            )
                            .border(1.dp, Color.White.copy(alpha = 0.34f), RoundedCornerShape(50))
                            .clickable(role = Role.Button, onClick = onSwitchToVideoModeClick)
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Video Test Moduna Geç",
                            color = Color.White,
                            fontWeight = FontWeight.Medium,
                            fontSize = 13.sp
                        )
                    }
                }
            }
        }
    }
}
