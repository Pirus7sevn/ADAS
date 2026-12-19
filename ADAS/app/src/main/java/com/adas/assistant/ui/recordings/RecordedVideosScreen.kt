package com.adas.assistant.ui.recordings

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import kotlin.math.roundToInt

private data class MenuAnchorBounds(
    val rightRootX: Int,
    val topRootY: Int,
    val bottomRootY: Int
)

@Composable
fun RecordedVideosScreen(
    videos: List<DashcamVideoItem>,
    isLoading: Boolean,
    hasMediaReadPermission: Boolean,
    activePlayerVideo: DashcamVideoItem?,
    pendingDeleteVideo: DashcamVideoItem?,
    mediaRepository: DashcamMediaRepository?,
    onBackClick: () -> Unit,
    onRefreshClick: () -> Unit,
    onRequestMediaPermissionClick: () -> Unit,
    onWatchVideoClick: (DashcamVideoItem) -> Unit,
    onClosePlayerClick: () -> Unit,
    onTestInAdasClick: (DashcamVideoItem) -> Unit,
    onRequestDeleteVideoClick: (DashcamVideoItem) -> Unit,
    onConfirmDeleteVideoClick: (DashcamVideoItem) -> Unit,
    onDismissDeleteDialogClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val galleryHazeState = rememberHazeState()

    var openMenuVideo by remember { mutableStateOf<DashcamVideoItem?>(null) }
    var openMenuAnchor by remember { mutableStateOf<MenuAnchorBounds?>(null) }
    var rootOriginX by remember { mutableIntStateOf(0) }
    var rootOriginY by remember { mutableIntStateOf(0) }
    var rootWidthPx by remember { mutableIntStateOf(0) }
    var rootHeightPx by remember { mutableIntStateOf(0) }

    // Close menu automatically if the video list refreshes and removes that item
    LaunchedEffect(videos) {
        val currentMenuTarget = openMenuVideo
        if (currentMenuTarget != null && videos.none { it.id == currentMenuTarget.id }) {
            openMenuVideo = null
        }
    }

    BackHandler {
        when {
            pendingDeleteVideo != null -> onDismissDeleteDialogClick()
            openMenuVideo != null -> openMenuVideo = null
            activePlayerVideo != null -> onClosePlayerClick()
            else -> onBackClick()
        }
    }

    val totalStorageBytes = remember(videos) {
        videos.sumOf { it.sizeBytes.coerceAtLeast(0L) }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF07080B))
            .onGloballyPositioned { coords ->
                val pos = coords.positionInRoot()
                rootOriginX = pos.x.roundToInt()
                rootOriginY = pos.y.roundToInt()
                rootWidthPx = coords.size.width
                rootHeightPx = coords.size.height
            }
    ) {
        // Subtle neutral charcoal depth backdrop (strictly zero dark-navy tones)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(state = galleryHazeState)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFF13151B),
                            Color(0xFF090A0D),
                            Color(0xFF050608)
                        )
                    )
                )
        )

        if (activePlayerVideo != null) {
            RecordedVideoPlayerOverlay(
                videoItem = activePlayerVideo,
                isModalDialogOpen = pendingDeleteVideo != null,
                onClose = onClosePlayerClick,
                onTestInAdasClick = onTestInAdasClick,
                onShareClick = { item -> shareRecordedVideo(context, item) },
                onDeleteClick = onRequestDeleteVideoClick,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Top Neutral Smoked Liquid Glass Header Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .neutralSmokedGlass(galleryHazeState, RoundedCornerShape(20.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        GalleryGlassPillButton(
                            icon = Icons.AutoMirrored.Rounded.ArrowBack,
                            label = "Geri",
                            onClick = {
                                openMenuVideo = null
                                onBackClick()
                            }
                        )

                        Text(
                            text = "Kaydedilen Videolar",
                            style = TextStyle(
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.3.sp,
                                shadow = HudCapsuleTextShadow
                            ),
                            maxLines = 1,
                            softWrap = false
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Video count & total storage badge (e.g. "4 video • 612 MB")
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.08f))
                                .border(0.85.dp, Color.White.copy(alpha = 0.18f), CircleShape)
                                .padding(horizontal = 11.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "${videos.size} video • ${DashcamMediaRepository.formatStorageSize(totalStorageBytes)}",
                                style = TextStyle(
                                    color = Color.White.copy(alpha = 0.90f),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum",
                                    shadow = HudCapsuleTextShadow
                                ),
                                maxLines = 1,
                                softWrap = false
                            )
                        }

                        if (!hasMediaReadPermission) {
                            GalleryGlassPillButton(
                                icon = Icons.Rounded.LockOpen,
                                label = "İzin Ver",
                                accentColor = HudColors.AmberWarn,
                                onClick = {
                                    openMenuVideo = null
                                    onRequestMediaPermissionClick()
                                }
                            )
                        }

                        GalleryCircleIconButton(
                            icon = Icons.Rounded.Refresh,
                            contentDescription = "Yenile",
                            onClick = {
                                openMenuVideo = null
                                onRefreshClick()
                            }
                        )
                    }
                }

                // Content Area: Loading / Empty State / Responsive 2-3 Column Grid
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    when {
                        isLoading && videos.isEmpty() -> {
                            Box(
                                modifier = Modifier
                                    .neutralSmokedGlass(galleryHazeState, RoundedCornerShape(22.dp))
                                    .padding(horizontal = 24.dp, vertical = 18.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    CircularProgressIndicator(
                                        color = HudColors.CyanAccent,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Text(
                                        text = "Kayıtlar yükleniyor...",
                                        style = TextStyle(
                                            color = Color.White,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            shadow = HudCapsuleTextShadow
                                        )
                                    )
                                }
                            }
                        }

                        videos.isEmpty() -> {
                            Column(
                                modifier = Modifier
                                    .neutralSmokedGlass(galleryHazeState, RoundedCornerShape(24.dp))
                                    .padding(horizontal = 32.dp, vertical = 26.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = 0.08f))
                                        .border(1.dp, Color.White.copy(alpha = 0.20f), CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.VideoLibrary,
                                        contentDescription = null,
                                        tint = Color.White.copy(alpha = 0.80f),
                                        modifier = Modifier.size(24.dp)
                                    )
                                }

                                Text(
                                    text = "Henüz kayıtlı video yok",
                                    style = TextStyle(
                                        color = Color.White,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold,
                                        shadow = HudCapsuleTextShadow
                                    ),
                                    textAlign = TextAlign.Center
                                )
                            }
                        }

                        else -> {
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(minSize = 246.dp),
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(bottom = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(
                                    items = videos,
                                    key = { it.id }
                                ) { item ->
                                    RecordedVideoGlassCard(
                                        item = item,
                                        isMenuActive = openMenuVideo?.id == item.id,
                                        mediaRepository = mediaRepository,
                                        hazeState = galleryHazeState,
                                        onWatchClick = {
                                            openMenuVideo = null
                                            onWatchVideoClick(item)
                                        },
                                        onMoreMenuClick = { anchor ->
                                            if (openMenuVideo?.id == item.id) {
                                                openMenuVideo = null
                                            } else {
                                                openMenuAnchor = anchor
                                                openMenuVideo = item
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // In-window Floating Neutral Smoked Liquid Glass 3-Dot Action Menu
        // (Zero Material gray/navy DropdownMenu surface; real backdrop blur + click-outside dismiss)
        val menuTarget = openMenuVideo
        val anchor = openMenuAnchor
        val showFloatingMenu = menuTarget != null && anchor != null && activePlayerVideo == null

        if (showFloatingMenu) {
            val outsideDismissInteraction = remember { MutableInteractionSource() }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = outsideDismissInteraction,
                        indication = null,
                        onClick = { openMenuVideo = null }
                    )
            )
        }

        var cachedMenuVideo by remember { mutableStateOf<DashcamVideoItem?>(null) }
        var cachedMenuAnchor by remember { mutableStateOf<MenuAnchorBounds?>(null) }
        if (menuTarget != null && anchor != null) {
            cachedMenuVideo = menuTarget
            cachedMenuAnchor = anchor
        }

        val effectiveAnchor = anchor ?: cachedMenuAnchor
        val menuWidthPx = with(density) { CARD_ACTION_MENU_WIDTH.roundToPx() }
        val estMenuHeightPx = with(density) { 172.dp.roundToPx() }
        val edgePadPx = with(density) { 12.dp.roundToPx() }
        val gapPx = with(density) { 6.dp.roundToPx() }

        val rawMenuX = if (effectiveAnchor != null) {
            effectiveAnchor.rightRootX - rootOriginX - menuWidthPx
        } else {
            0
        }
        val clampedMenuX = if (rootWidthPx > menuWidthPx + edgePadPx * 2) {
            rawMenuX.coerceIn(edgePadPx, rootWidthPx - menuWidthPx - edgePadPx)
        } else {
            rawMenuX.coerceAtLeast(0)
        }

        val rawBelowY = if (effectiveAnchor != null) {
            effectiveAnchor.bottomRootY - rootOriginY + gapPx
        } else {
            0
        }
        val opensUpward = effectiveAnchor != null &&
            rootHeightPx > estMenuHeightPx + edgePadPx * 2 &&
            (rawBelowY + estMenuHeightPx) > (rootHeightPx - edgePadPx)

        val clampedMenuY = if (effectiveAnchor != null) {
            val candidateY = if (opensUpward) {
                effectiveAnchor.topRootY - rootOriginY - estMenuHeightPx - gapPx
            } else {
                rawBelowY
            }
            if (rootHeightPx > estMenuHeightPx + edgePadPx * 2) {
                candidateY.coerceIn(edgePadPx, rootHeightPx - estMenuHeightPx - edgePadPx)
            } else {
                candidateY.coerceAtLeast(edgePadPx)
            }
        } else {
            0
        }

        AnimatedVisibility(
            visible = showFloatingMenu,
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset { IntOffset(x = clampedMenuX, y = clampedMenuY) },
            enter = fadeIn(
                animationSpec = tween(durationMillis = 150, easing = FastOutSlowInEasing)
            ) + scaleIn(
                animationSpec = tween(durationMillis = 150, easing = FastOutSlowInEasing),
                initialScale = 0.92f,
                transformOrigin = TransformOrigin(1f, if (opensUpward) 1f else 0f)
            ),
            exit = fadeOut(
                animationSpec = tween(durationMillis = 120, easing = FastOutSlowInEasing)
            ) + scaleOut(
                animationSpec = tween(durationMillis = 120, easing = FastOutSlowInEasing),
                targetScale = 0.92f,
                transformOrigin = TransformOrigin(1f, if (opensUpward) 1f else 0f)
            )
        ) {
            val itemForAction = menuTarget ?: cachedMenuVideo
            if (itemForAction != null) {
                VideoCardFloatingGlassMenu(
                    hazeState = galleryHazeState,
                    onWatchClick = {
                        openMenuVideo = null
                        onWatchVideoClick(itemForAction)
                    },
                    onTestInAdasClick = {
                        openMenuVideo = null
                        onTestInAdasClick(itemForAction)
                    },
                    onShareClick = {
                        openMenuVideo = null
                        shareRecordedVideo(context, itemForAction)
                    },
                    onDeleteClick = {
                        openMenuVideo = null
                        onRequestDeleteVideoClick(itemForAction)
                    }
                )
            }
        }

        // Delete Confirmation Liquid Glass Modal Dialog
        if (pendingDeleteVideo != null) {
            DeleteRecordingGlassDialog(
                item = pendingDeleteVideo,
                hazeState = galleryHazeState,
                onDismiss = onDismissDeleteDialogClick,
                onConfirmDelete = { onConfirmDeleteVideoClick(pendingDeleteVideo) }
            )
        }
    }
}

@Composable
private fun RecordedVideoGlassCard(
    item: DashcamVideoItem,
    isMenuActive: Boolean,
    mediaRepository: DashcamMediaRepository?,
    hazeState: HazeState,
    onWatchClick: () -> Unit,
    onMoreMenuClick: (MenuAnchorBounds) -> Unit
) {
    var thumbnail by remember(item.contentUri) {
        mutableStateOf<Bitmap?>(mediaRepository?.getCachedThumbnail(item.contentUri))
    }

    LaunchedEffect(item.contentUri, mediaRepository) {
        if (thumbnail == null && mediaRepository != null) {
            thumbnail = mediaRepository.loadThumbnail(item.contentUri)
        }
    }

    var moreButtonBounds by remember { mutableStateOf(MenuAnchorBounds(0, 0, 0)) }
    val cardShape = RoundedCornerShape(18.dp)
    val thumbShape = RoundedCornerShape(13.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .neutralSmokedGlass(hazeState, cardShape)
            .clickable(role = Role.Button, onClick = onWatchClick)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // 16:9 Rounded Thumbnail + Top-Left Resolution Badge + Top-Right 3-Dot (⋮) Menu + Duration Pill
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(thumbShape)
                .background(Color.White.copy(alpha = 0.06f))
                .border(0.85.dp, Color.White.copy(alpha = 0.16f), thumbShape),
            contentAlignment = Alignment.Center
        ) {
            val bmp = thumbnail
            if (bmp != null && !bmp.isRecycled) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = item.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Videocam,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.34f),
                    modifier = Modifier.size(32.dp)
                )
            }

            // Center translucent Play indicator
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.48f))
                    .border(1.dp, Color.White.copy(alpha = 0.32f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = "İzle",
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
            }

            // Top-left verified resolution (+ FPS if known) badge (4K / 1080p / 720p)
            val resBadge = item.badgeWithOptionalFps ?: item.resolutionBadge
            if (resBadge != null) {
                val is4k = item.resolutionBadge == "4K"
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(7.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.56f))
                        .border(0.85.dp, Color.White.copy(alpha = 0.24f), CircleShape)
                        .padding(horizontal = 8.dp, vertical = 3.5.dp)
                ) {
                    Text(
                        text = resBadge,
                        style = TextStyle(
                            color = if (is4k) Color(0xFFD2F9FF) else Color.White,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            fontFeatureSettings = "tnum",
                            shadow = HudCapsuleTextShadow
                        ),
                        maxLines = 1
                    )
                }
            }

            // Top-right 3-Dot (⋮) smoked Liquid Glass button (consumes click without triggering playback)
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(7.dp)
                    .size(33.dp)
                    .onGloballyPositioned { coords ->
                        val rootPos = coords.positionInRoot()
                        val left = rootPos.x.roundToInt()
                        val top = rootPos.y.roundToInt()
                        moreButtonBounds = MenuAnchorBounds(
                            rightRootX = left + coords.size.width,
                            topRootY = top,
                            bottomRootY = top + coords.size.height
                        )
                    }
                    .clip(CircleShape)
                    .background(
                        if (isMenuActive) {
                            Color.Black.copy(alpha = 0.72f)
                        } else {
                            Color.Black.copy(alpha = 0.54f)
                        }
                    )
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.White.copy(alpha = if (isMenuActive) 0.20f else 0.12f),
                                Color.Transparent
                            )
                        )
                    )
                    .border(
                        width = 0.9.dp,
                        color = Color.White.copy(alpha = if (isMenuActive) 0.42f else 0.24f),
                        shape = CircleShape
                    )
                    .clickable(
                        role = Role.Button,
                        onClick = { onMoreMenuClick(moreButtonBounds) }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "Video Seçenekleri",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }

            // Bottom-right duration pill (e.g. 01:24)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(7.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.60f))
                    .border(0.8.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = DashcamMediaRepository.formatDurationClock(item.durationMs),
                    style = TextStyle(
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFeatureSettings = "tnum",
                        shadow = HudCapsuleTextShadow
                    ),
                    maxLines = 1
                )
            }
        }

        // Clean compact footer: Date & Time + File Size
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = DashcamMediaRepository.formatRecordingDateTime(item.dateAddedMillis),
                style = TextStyle(
                    color = Color.White.copy(alpha = 0.94f),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                    shadow = HudCapsuleTextShadow
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = DashcamMediaRepository.formatStorageSize(item.sizeBytes),
                style = TextStyle(
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                    fontFeatureSettings = "tnum",
                    shadow = HudCapsuleTextShadow
                ),
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

private val CARD_ACTION_MENU_WIDTH = 186.dp

@Composable
private fun VideoCardFloatingGlassMenu(
    hazeState: HazeState,
    onWatchClick: () -> Unit,
    onTestInAdasClick: () -> Unit,
    onShareClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    val menuShape = RoundedCornerShape(16.dp)
    val consumeMenuTap = remember { MutableInteractionSource() }

    Column(
        modifier = Modifier
            .width(CARD_ACTION_MENU_WIDTH)
            .clip(menuShape)
            .hazeEffect(
                state = hazeState,
                style = HazeStyle(
                    backgroundColor = Color.Black.copy(alpha = 0.62f),
                    blurRadius = 22.dp,
                    noiseFactor = 0.03f,
                    tint = HazeTint(Color.White.copy(alpha = 0.05f))
                )
            )
            .background(Color.Black.copy(alpha = 0.62f))
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.14f),
                        Color.Transparent
                    )
                )
            )
            .border(1.dp, Color.White.copy(alpha = 0.22f), menuShape)
            .clickable(
                interactionSource = consumeMenuTap,
                indication = null,
                onClick = {}
            )
            .padding(vertical = 5.dp)
    ) {
        FloatingGlassMenuRow(
            icon = Icons.Rounded.PlayArrow,
            label = "İzle",
            onClick = onWatchClick
        )
        FloatingGlassMenuDivider()
        FloatingGlassMenuRow(
            icon = Icons.Rounded.Speed,
            label = "ADAS'ta Test Et",
            iconTint = Color(0xFFB7F6FF),
            onClick = onTestInAdasClick
        )
        FloatingGlassMenuDivider()
        FloatingGlassMenuRow(
            icon = Icons.Rounded.Share,
            label = "Paylaş",
            onClick = onShareClick
        )
        FloatingGlassMenuDivider()
        FloatingGlassMenuRow(
            icon = Icons.Rounded.DeleteOutline,
            label = "Sil",
            iconTint = Color(0xFFFF9CA9),
            textColor = Color(0xFFFFBAC3),
            onClick = onDeleteClick
        )
    }
}

@Composable
private fun FloatingGlassMenuRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    iconTint: Color = Color.White.copy(alpha = 0.92f),
    textColor: Color = Color.White
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = iconTint,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = label,
            style = TextStyle(
                color = textColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                shadow = HudCapsuleTextShadow
            ),
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun FloatingGlassMenuDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 11.dp)
            .height(0.6.dp)
            .background(Color.White.copy(alpha = 0.12f))
    )
}

@Composable
private fun DeleteRecordingGlassDialog(
    item: DashcamVideoItem,
    hazeState: HazeState,
    onDismiss: () -> Unit,
    onConfirmDelete: () -> Unit
) {
    val backdropInteraction = remember { MutableInteractionSource() }
    val cardInteraction = remember { MutableInteractionSource() }
    val dialogShape = RoundedCornerShape(22.dp)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.56f))
            .clickable(
                interactionSource = backdropInteraction,
                indication = null,
                onClick = onDismiss
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .width(340.dp)
                .neutralSmokedGlass(hazeState, dialogShape)
                .clickable(
                    interactionSource = cardInteraction,
                    indication = null,
                    onClick = {}
                )
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Videoyu Sil",
                style = TextStyle(
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    shadow = HudCapsuleTextShadow
                )
            )

            Text(
                text = "Bu kayıt cihazdan kalıcı olarak silinecek.",
                style = TextStyle(
                    color = Color.White.copy(alpha = 0.86f),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Normal,
                    lineHeight = 17.sp,
                    shadow = HudCapsuleTextShadow
                )
            )

            Text(
                text = item.displayName,
                style = TextStyle(
                    color = Color.White.copy(alpha = 0.58f),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // "İptal"
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.10f))
                        .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                        .clickable(role = Role.Button, onClick = onDismiss),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "İptal",
                        style = TextStyle(
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            shadow = HudCapsuleTextShadow
                        )
                    )
                }

                // "Sil" (burgundy/red glass accent)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                        .clip(CircleShape)
                        .background(Color(0xC76E1B2A))
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.White.copy(alpha = 0.12f),
                                    Color.Transparent
                                )
                            )
                        )
                        .border(1.dp, Color(0xFFF6C8D2).copy(alpha = 0.65f), CircleShape)
                        .clickable(role = Role.Button, onClick = onConfirmDelete),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Sil",
                        style = TextStyle(
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            shadow = HudCapsuleTextShadow
                        )
                    )
                }
            }
        }
    }
}

private fun Modifier.neutralSmokedGlass(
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
private fun GalleryGlassPillButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    accentColor: Color? = null
) {
    val bgModifier = if (accentColor != null) {
        Modifier.background(
            Brush.verticalGradient(
                colors = listOf(
                    accentColor.copy(alpha = 0.34f),
                    accentColor.copy(alpha = 0.16f)
                )
            )
        )
    } else {
        Modifier.background(Color.White.copy(alpha = 0.09f))
    }
    val borderColor = accentColor?.copy(alpha = 0.68f) ?: Color.White.copy(alpha = 0.22f)

    Row(
        modifier = Modifier
            .height(32.dp)
            .clip(CircleShape)
            .then(bgModifier)
            .border(0.9.dp, borderColor, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = accentColor ?: Color.White,
            modifier = Modifier.size(15.dp)
        )
        Text(
            text = label,
            style = TextStyle(
                color = Color.White,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                shadow = HudCapsuleTextShadow
            ),
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun GalleryCircleIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.09f))
            .border(0.9.dp, Color.White.copy(alpha = 0.22f), CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = Color.White,
            modifier = Modifier.size(16.dp)
        )
    }
}

fun shareRecordedVideo(context: Context, item: DashcamVideoItem) {
    try {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, item.contentUri)
            clipData = ClipData.newRawUri(item.displayName, item.contentUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(sendIntent, "Videoyu Paylaş").apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        context.startActivity(chooser)
    } catch (_: Throwable) {
        // Ignore if device has no share receiver
    }
}
