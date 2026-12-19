package com.adas.assistant.ui.recordings

import android.view.LayoutInflater
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.adas.assistant.R
import com.adas.assistant.dashcam.DashcamMediaRepository
import com.adas.assistant.dashcam.DashcamVideoItem
import com.adas.assistant.ui.theme.HudCapsuleTextShadow
import com.adas.assistant.ui.theme.HudColors
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@OptIn(UnstableApi::class)
@Composable
fun RecordedVideoPlayerOverlay(
    videoItem: DashcamVideoItem,
    isModalDialogOpen: Boolean,
    onClose: () -> Unit,
    onTestInAdasClick: (DashcamVideoItem) -> Unit,
    onShareClick: (DashcamVideoItem) -> Unit,
    onDeleteClick: (DashcamVideoItem) -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(enabled = !isModalDialogOpen) {
        onClose()
    }

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val playerHazeState = rememberHazeState()

    val exoPlayer = remember(videoItem.contentUri) {
        ExoPlayer.Builder(context).build().apply {
            repeatMode = Player.REPEAT_MODE_OFF
            volume = 1f
            setMediaItem(MediaItem.fromUri(videoItem.contentUri))
            prepare()
            playWhenReady = true
        }
    }

    var isPlaying by remember(videoItem.contentUri) { mutableStateOf(true) }
    var isPlaybackEnded by remember(videoItem.contentUri) { mutableStateOf(false) }
    var isMuted by remember(videoItem.contentUri) { mutableStateOf(false) }
    var durationMs by remember(videoItem.contentUri) {
        mutableLongStateOf(videoItem.durationMs.coerceAtLeast(0L))
    }
    var currentPositionMs by remember(videoItem.contentUri) { mutableLongStateOf(0L) }
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubFraction by remember { mutableFloatStateOf(0f) }

    var areControlsVisible by remember(videoItem.contentUri) { mutableStateOf(true) }
    var interactionNonce by remember { mutableIntStateOf(0) }

    fun registerInteraction() {
        areControlsVisible = true
        interactionNonce++
    }

    // Pause playback while delete confirmation dialog is open
    LaunchedEffect(isModalDialogOpen) {
        if (isModalDialogOpen && exoPlayer.isPlaying) {
            exoPlayer.pause()
        }
    }

    DisposableEffect(exoPlayer, lifecycleOwner) {
        val playerListener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (!playing) {
                    areControlsVisible = true
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val reportedDur = exoPlayer.duration
                if (reportedDur > 0L) {
                    durationMs = reportedDur
                }
                if (playbackState == Player.STATE_ENDED) {
                    isPlaybackEnded = true
                    isPlaying = false
                    currentPositionMs = durationMs
                    areControlsVisible = true
                } else if (playbackState == Player.STATE_READY) {
                    isPlaybackEnded = false
                }
            }
        }
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                exoPlayer.pause()
                isPlaying = false
            }
        }

        exoPlayer.addListener(playerListener)
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
            exoPlayer.removeListener(playerListener)
            try {
                exoPlayer.stop()
            } catch (_: Throwable) {
                // Ignore stop race during teardown
            }
            exoPlayer.release()
        }
    }

    // Poll smooth seek-bar progress while playing
    LaunchedEffect(exoPlayer, isPlaying, isScrubbing) {
        while (isActive) {
            val dur = exoPlayer.duration
            if (dur > 0L) {
                durationMs = dur
            }
            if (!isScrubbing) {
                currentPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            }
            delay(if (isPlaying) 80L else 220L)
        }
    }

    // Auto-hide Liquid Glass controls during active playback
    LaunchedEffect(areControlsVisible, isPlaying, isScrubbing, isModalDialogOpen, interactionNonce) {
        if (areControlsVisible && isPlaying && !isScrubbing && !isModalDialogOpen) {
            delay(CONTROLS_AUTO_HIDE_MS)
            areControlsVisible = false
        }
    }

    val tapToggleSource = remember { MutableInteractionSource() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // 1. Hardware-decoded video surface maintaining exact aspect ratio (resize_mode="fit")
        Box(
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(state = playerHazeState)
                .clickable(
                    interactionSource = tapToggleSource,
                    indication = null,
                    onClick = {
                        areControlsVisible = !areControlsVisible
                        if (areControlsVisible) {
                            interactionNonce++
                        }
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    val playerView = LayoutInflater.from(ctx).inflate(
                        R.layout.view_video_player,
                        null,
                        false
                    ) as PlayerView
                    playerView.player = exoPlayer
                    playerView
                },
                update = { playerView ->
                    if (playerView.player !== exoPlayer) {
                        playerView.player = exoPlayer
                    }
                }
            )
        }

        // 2. Auto-hiding Top & Bottom Neutral Smoked Liquid Glass Player Bars
        Box(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            // Top Bar: Back + Date/Filename + "ADAS'ta Test Et", "Paylaş", "Sil"
            AnimatedVisibility(
                visible = areControlsVisible,
                modifier = Modifier.align(Alignment.TopCenter),
                enter = fadeIn(tween(180, easing = FastOutSlowInEasing)) +
                    slideInVertically(tween(180, easing = FastOutSlowInEasing)) { -it / 2 },
                exit = fadeOut(tween(200, easing = FastOutSlowInEasing)) +
                    slideOutVertically(tween(200, easing = FastOutSlowInEasing)) { -it / 2 }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .smokedGlassBar(playerHazeState, RoundedCornerShape(20.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        PlayerActionPill(
                            icon = Icons.AutoMirrored.Rounded.ArrowBack,
                            label = "Geri",
                            onClick = onClose
                        )

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = DashcamMediaRepository.formatRecordingDateTime(videoItem.dateAddedMillis),
                                style = TextStyle(
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    shadow = HudCapsuleTextShadow
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = buildString {
                                    append(videoItem.displayName)
                                    videoItem.resolutionBadge?.let { append(" • $it") }
                                    append(" • ${DashcamMediaRepository.formatStorageSize(videoItem.sizeBytes)}")
                                },
                                style = TextStyle(
                                    color = Color.White.copy(alpha = 0.72f),
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    shadow = HudCapsuleTextShadow
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(10.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        PlayerActionPill(
                            icon = Icons.Rounded.Speed,
                            label = "ADAS'ta Test Et",
                            accentTint = HudColors.CyanAccent,
                            onClick = {
                                exoPlayer.pause()
                                onTestInAdasClick(videoItem)
                            }
                        )
                        PlayerActionPill(
                            icon = Icons.Rounded.Share,
                            label = "Paylaş",
                            onClick = {
                                registerInteraction()
                                onShareClick(videoItem)
                            }
                        )
                        PlayerActionPill(
                            icon = Icons.Rounded.DeleteOutline,
                            label = "Sil",
                            isDanger = true,
                            onClick = {
                                registerInteraction()
                                exoPlayer.pause()
                                onDeleteClick(videoItem)
                            }
                        )
                    }
                }
            }

            // Bottom Bar: Play/Pause + Interactive Seek Slider + Timestamp + Mute/Unmute
            AnimatedVisibility(
                visible = areControlsVisible,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = fadeIn(tween(180, easing = FastOutSlowInEasing)) +
                    slideInVertically(tween(180, easing = FastOutSlowInEasing)) { it / 2 },
                exit = fadeOut(tween(200, easing = FastOutSlowInEasing)) +
                    slideOutVertically(tween(200, easing = FastOutSlowInEasing)) { it / 2 }
            ) {
                val safeDuration = durationMs.coerceAtLeast(1L)
                val progressFraction = if (isScrubbing) {
                    scrubFraction
                } else {
                    (currentPositionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
                }
                val displayedPosMs = if (isScrubbing) {
                    (scrubFraction * safeDuration.toFloat()).roundToLong().coerceIn(0L, safeDuration)
                } else {
                    currentPositionMs.coerceIn(0L, safeDuration)
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .smokedGlassBar(playerHazeState, RoundedCornerShape(22.dp))
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    PlayerCircleIconButton(
                        icon = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (isPlaying) "Duraklat" else "Oynat",
                        accentTint = HudColors.CyanAccent,
                        onClick = {
                            registerInteraction()
                            if (exoPlayer.isPlaying) {
                                exoPlayer.pause()
                            } else {
                                if (isPlaybackEnded || exoPlayer.playbackState == Player.STATE_ENDED) {
                                    exoPlayer.seekTo(0L)
                                    isPlaybackEnded = false
                                }
                                exoPlayer.play()
                            }
                        }
                    )

                    PlayerGlassSeekSlider(
                        fraction = progressFraction,
                        onScrubStart = { fraction ->
                            isScrubbing = true
                            scrubFraction = fraction
                            registerInteraction()
                        },
                        onScrubChange = { fraction ->
                            scrubFraction = fraction
                            val targetMs = (fraction * safeDuration.toFloat())
                                .roundToLong()
                                .coerceIn(0L, safeDuration)
                            exoPlayer.seekTo(targetMs)
                            currentPositionMs = targetMs
                        },
                        onScrubEnd = {
                            val targetMs = (scrubFraction * safeDuration.toFloat())
                                .roundToLong()
                                .coerceIn(0L, safeDuration)
                            exoPlayer.seekTo(targetMs)
                            currentPositionMs = targetMs
                            isScrubbing = false
                            registerInteraction()
                        },
                        modifier = Modifier.weight(1f)
                    )

                    Text(
                        text = "${DashcamMediaRepository.formatDurationClock(displayedPosMs)} / " +
                            DashcamMediaRepository.formatDurationClock(durationMs),
                        style = TextStyle(
                            color = Color.White.copy(alpha = 0.92f),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                            shadow = HudCapsuleTextShadow
                        ),
                        maxLines = 1,
                        softWrap = false
                    )

                    PlayerCircleIconButton(
                        icon = if (isMuted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                        contentDescription = if (isMuted) "Sesi Aç" else "Sesi Kapat",
                        accentTint = if (isMuted) HudColors.CrimsonAlert else null,
                        onClick = {
                            registerInteraction()
                            isMuted = !isMuted
                            exoPlayer.volume = if (isMuted) 0f else 1f
                        }
                    )
                }
            }
        }
    }
}

private fun Modifier.smokedGlassBar(
    hazeState: HazeState,
    shape: RoundedCornerShape
): Modifier = this
    .clip(shape)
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
    .border(1.dp, Color.White.copy(alpha = 0.22f), shape)

@Composable
private fun PlayerActionPill(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    accentTint: Color? = null,
    isDanger: Boolean = false
) {
    val bgModifier = when {
        isDanger -> Modifier.background(Color(0x9E6E1B2A))
        accentTint != null -> Modifier.background(
            Brush.verticalGradient(
                colors = listOf(
                    accentTint.copy(alpha = 0.34f),
                    accentTint.copy(alpha = 0.16f)
                )
            )
        )
        else -> Modifier.background(Color.White.copy(alpha = 0.09f))
    }
    val borderColor = when {
        isDanger -> Color(0xFFFF8596).copy(alpha = 0.62f)
        accentTint != null -> accentTint.copy(alpha = 0.68f)
        else -> Color.White.copy(alpha = 0.20f)
    }
    val iconTint = when {
        isDanger -> Color(0xFFFFC8D0)
        accentTint != null -> accentTint
        else -> Color.White.copy(alpha = 0.92f)
    }

    Row(
        modifier = Modifier
            .height(32.dp)
            .clip(CircleShape)
            .then(bgModifier)
            .border(0.9.dp, borderColor, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = iconTint,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = label,
            style = TextStyle(
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                shadow = HudCapsuleTextShadow
            ),
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun PlayerCircleIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    accentTint: Color? = null
) {
    val bgColor = accentTint?.copy(alpha = 0.24f) ?: Color.White.copy(alpha = 0.10f)
    val borderColor = accentTint?.copy(alpha = 0.62f) ?: Color.White.copy(alpha = 0.24f)
    val tint = accentTint ?: Color.White

    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(bgColor)
            .border(0.9.dp, borderColor, CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun PlayerGlassSeekSlider(
    fraction: Float,
    onScrubStart: (Float) -> Unit,
    onScrubChange: (Float) -> Unit,
    onScrubEnd: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val thumbSizeDp = 18.dp
    val thumbSizePx = with(density) { thumbSizeDp.toPx() }
    var trackWidthPx by remember { mutableFloatStateOf(0f) }

    val currentOnScrubStart by rememberUpdatedState(onScrubStart)
    val currentOnScrubChange by rememberUpdatedState(onScrubChange)
    val currentOnScrubEnd by rememberUpdatedState(onScrubEnd)

    val clamped = fraction.coerceIn(0f, 1f)
    val usablePx = (trackWidthPx - thumbSizePx).coerceAtLeast(0f)
    val thumbOffsetPx = clamped * usablePx
    val fillWidthDp = with(density) { (thumbOffsetPx + thumbSizePx * 0.5f).toDp() }

    fun xToFraction(xPx: Float): Float {
        val usable = (trackWidthPx - thumbSizePx).coerceAtLeast(1f)
        return ((xPx - thumbSizePx * 0.5f) / usable).coerceIn(0f, 1f)
    }

    Box(
        modifier = modifier
            .height(28.dp)
            .onSizeChanged { trackWidthPx = it.width.toFloat() }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val next = xToFraction(offset.x)
                    currentOnScrubStart(next)
                    currentOnScrubChange(next)
                    currentOnScrubEnd()
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        currentOnScrubStart(xToFraction(offset.x))
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        currentOnScrubChange(xToFraction(change.position.x))
                    },
                    onDragEnd = { currentOnScrubEnd() },
                    onDragCancel = { currentOnScrubEnd() }
                )
            },
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.16f))
                .border(0.75.dp, Color.White.copy(alpha = 0.22f), CircleShape)
        )

        Box(
            modifier = Modifier
                .width(fillWidthDp)
                .height(6.dp)
                .clip(CircleShape)
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(
                            HudColors.CyanAccent.copy(alpha = 0.58f),
                            HudColors.CyanAccent.copy(alpha = 0.94f)
                        )
                    )
                )
        )

        Box(
            modifier = Modifier
                .offset { IntOffset(thumbOffsetPx.roundToInt(), 0) }
                .size(thumbSizeDp)
                .clip(CircleShape)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.White,
                            Color(0xFFDFF4FF)
                        )
                    )
                )
                .border(1.dp, HudColors.CyanAccent.copy(alpha = 0.72f), CircleShape)
        )
    }
}

private const val CONTROLS_AUTO_HIDE_MS = 3_200L
