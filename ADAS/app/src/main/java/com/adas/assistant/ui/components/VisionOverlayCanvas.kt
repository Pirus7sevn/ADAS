package com.adas.assistant.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adas.assistant.core.model.DetectedSignCandidate
import com.adas.assistant.core.model.DetectedVehicle
import com.adas.assistant.core.model.DistanceZone
import com.adas.assistant.core.model.LaneLine
import com.adas.assistant.core.model.LaneState
import com.adas.assistant.core.model.NormalizedPoint
import com.adas.assistant.core.model.NormalizedRect
import com.adas.assistant.core.model.PreviewScaleMode
import com.adas.assistant.ui.theme.HudColors
import com.adas.assistant.vision.vehicle.CoordinateMapper
import com.adas.assistant.vision.vehicle.MappedRect
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private const val HARD_MIN_SKY_TOP_Y = 0.58f
private const val STRICT_ROI_TOP_Y = 0.62f
private const val STRICT_ROI_BOTTOM_Y = 0.88f
private const val MIN_DIRECTIONAL_SLOPE_X_PER_Y = 0.16f
private const val VEHICLE_BOTTOM_CLEARANCE = 0.006f
private const val MIN_VISIBLE_LANE_SPAN = 0.008f
private const val MIN_TOP_CORRIDOR_WIDTH_RATIO = 0.20f
private const val MIN_TOP_CORRIDOR_SCREEN_RATIO = 0.055f

@Composable
fun VisionOverlayCanvas(
    vehicles: List<DetectedVehicle>,
    laneState: LaneState,
    isLaneTrackingEnabled: Boolean,
    isDebugOverlayEnabled: Boolean = false,
    signCandidates: List<DetectedSignCandidate> = emptyList(),
    sourceAspectRatio: Float,
    scaleMode: PreviewScaleMode,
    videoViewportRect: NormalizedRect? = null,
    modifier: Modifier = Modifier
) {
    val textMeasurer = rememberTextMeasurer()

    Canvas(modifier = modifier.fillMaxSize()) {
        val contentRect = CoordinateMapper.computeContentRect(
            sourceAspectRatio = sourceAspectRatio,
            canvasWidth = size.width,
            canvasHeight = size.height,
            scaleMode = scaleMode,
            explicitNormalizedViewport = videoViewportRect
        )
        if (contentRect.width <= 1f || contentRect.height <= 1f) return@Canvas

        val clipLeft = contentRect.left.coerceIn(0f, size.width)
        val clipTop = contentRect.top.coerceIn(0f, size.height)
        val clipRight = contentRect.right.coerceIn(clipLeft, size.width)
        val clipBottom = contentRect.bottom.coerceIn(clipTop, size.height)

        val mappedVehicles = vehicles.mapNotNull { vehicle ->
            val mapped = CoordinateMapper.mapNormalizedRect(
                normalized = vehicle.normalizedBox,
                contentRect = contentRect
            )
            if (mapped.width <= 2f || mapped.height <= 2f) null else vehicle to mapped
        }

        clipRect(
            left = clipLeft,
            top = clipTop,
            right = clipRight,
            bottom = clipBottom
        ) {
            // Z-ORDER 1: Lane Corridor & Lane Lines (UNDER vehicle boxes, clipped OUT of every vehicle box)
            if (isLaneTrackingEnabled) {
                val hardMinTopY = max(HARD_MIN_SKY_TOP_Y, STRICT_ROI_TOP_Y)
                val aheadCutoffY = max(
                    computeAheadVehicleCutoffY(vehicles, laneState),
                    laneState.drawTopLimitY.coerceIn(
                        hardMinTopY,
                        STRICT_ROI_BOTTOM_Y - MIN_VISIBLE_LANE_SPAN
                    )
                )
                var effectiveTopFloor = max(hardMinTopY, aheadCutoffY)

                val rawLeft = laneState.leftLine
                val rawRight = laneState.rightLine
                if (rawLeft != null && rawRight != null) {
                    val antiConeTopY = computeAntiConeMinTopY(rawLeft, rawRight)
                    effectiveTopFloor = max(effectiveTopFloor, antiConeTopY)
                }

                val rawClippedLeft = rawLeft?.let { clipLineBelowTop(it, effectiveTopFloor, isLeft = true) }
                val rawClippedRight = rawRight?.let { clipLineBelowTop(it, effectiveTopFloor, isLeft = false) }
                val isSingleLaneVisual = (rawClippedLeft != null) xor (rawClippedRight != null)
                val minSingleVisualSpan = (STRICT_ROI_BOTTOM_Y - STRICT_ROI_TOP_Y) * 0.25f
                val clippedLeft = rawClippedLeft?.takeIf {
                    !isSingleLaneVisual || (it.bottom.y - it.top.y) >= minSingleVisualSpan
                }
                val clippedRight = rawClippedRight?.takeIf {
                    !isSingleLaneVisual || (it.bottom.y - it.top.y) >= minSingleVisualSpan
                }

                // Hard sky / dynamic-horizon clamp: no lane stroke cap or green fill pixel can cross above effectiveTopFloor
                val laneHardSkyPixelTop = max(
                    clipTop,
                    contentRect.top + effectiveTopFloor * contentRect.height
                ).coerceAtMost(clipBottom)

                // Subtract every active vehicle bounding box from the lane drawing clip path
                var laneSafeClipPath = Path().apply {
                    addRect(Rect(clipLeft, laneHardSkyPixelTop, clipRight, clipBottom))
                }
                for ((_, mappedBox) in mappedVehicles) {
                    val vehicleHole = Path().apply {
                        addRect(Rect(mappedBox.left, mappedBox.top, mappedBox.right, mappedBox.bottom))
                    }
                    laneSafeClipPath = Path.combine(
                        PathOperation.Difference,
                        laneSafeClipPath,
                        vehicleHole
                    )
                }

                clipPath(laneSafeClipPath) {
                    if (clippedLeft != null && clippedRight != null &&
                        isValidDualLaneVisual(clippedLeft, clippedRight)
                    ) {
                        val sharedTopY = max(clippedLeft.top.y, clippedRight.top.y)
                        val sharedBottomY = min(clippedLeft.bottom.y, clippedRight.bottom.y)
                        if (sharedBottomY - sharedTopY >= MIN_VISIBLE_LANE_SPAN) {
                            val ltNorm = NormalizedPoint(interpolateX(clippedLeft, sharedTopY), sharedTopY)
                            val lbNorm = NormalizedPoint(interpolateX(clippedLeft, sharedBottomY), sharedBottomY)
                            val rtNorm = NormalizedPoint(interpolateX(clippedRight, sharedTopY), sharedTopY)
                            val rbNorm = NormalizedPoint(interpolateX(clippedRight, sharedBottomY), sharedBottomY)

                            val lb = CoordinateMapper.mapNormalizedPoint(lbNorm, contentRect)
                            val lt = CoordinateMapper.mapNormalizedPoint(ltNorm, contentRect)
                            val rt = CoordinateMapper.mapNormalizedPoint(rtNorm, contentRect)
                            val rb = CoordinateMapper.mapNormalizedPoint(rbNorm, contentRect)

                            val corridorPath = Path().apply {
                                moveTo(lb.x, lb.y)
                                lineTo(lt.x, lt.y)
                                lineTo(rt.x, rt.y)
                                lineTo(rb.x, rb.y)
                                close()
                            }
                            val corridorFade = min(clippedLeft.confidenceAlpha, clippedRight.confidenceAlpha)
                            val corridorColor = if (laneState.isAnyDeparting) {
                                HudColors.CrimsonAlert.copy(alpha = 0.25f)
                            } else {
                                HudColors.EmeraldOk.copy(alpha = 0.20f * corridorFade)
                            }
                            drawPath(
                                path = corridorPath,
                                color = corridorColor
                            )
                        }
                    }

                    clippedLeft?.let { line ->
                        drawLaneSegment(line, contentRect)
                    }
                    clippedRight?.let { line ->
                        drawLaneSegment(line, contentRect)
                    }

                    if (isDebugOverlayEnabled && (clippedLeft != null || clippedRight != null)) {
                        val centerAxisX = laneState.calibratedCenterX.coerceIn(0.30f, 0.70f)
                        val axisBottom = CoordinateMapper.mapNormalizedPoint(
                            NormalizedPoint(centerAxisX, STRICT_ROI_BOTTOM_Y),
                            contentRect
                        )
                        val axisTop = CoordinateMapper.mapNormalizedPoint(
                            NormalizedPoint(centerAxisX, STRICT_ROI_BOTTOM_Y - 0.040f),
                            contentRect
                        )
                        val axisColor = if (laneState.isAnyDeparting) {
                            HudColors.CrimsonAlert
                        } else {
                            HudColors.CyanAccent.copy(alpha = 0.85f)
                        }
                        drawLine(
                            color = axisColor,
                            start = Offset(axisBottom.x, axisBottom.y),
                            end = Offset(axisTop.x, axisTop.y),
                            strokeWidth = 2.5.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    }
                }
            }

            // Z-ORDER 2: Vehicle Bounding Boxes & Non-Overlapping Distance Badges (always ON TOP)
            // Unified 2-color Liquid Glass palette:
            //   - Normal vehicles: translucent frosted glass white/silver-grey
            //   - Close-following danger in ego lane: matte burgundy/crimson
            val strokeWidthPx = 2.4.dp.toPx()
            val cornerRadiusPx = 6.dp.toPx()
            val labelPadH = 8.dp.toPx()
            val labelPadV = 4.dp.toPx()
            val labelGapPx = 4.dp.toPx()
            val placedLabelRects = mutableListOf<Rect>()
            // Bottom-left speedometer & speed-sign safe zone (x < 0.28 && y > 0.72):
            // prevents vehicle text pills from ever drawing over speedometer numerals or sign badge.
            val speedometerSafeZone = Rect(
                left = 0f,
                top = min(size.height * 0.72f, contentRect.top + contentRect.height * 0.72f),
                right = max(size.width * 0.28f, contentRect.left + contentRect.width * 0.28f),
                bottom = size.height
            )

            for ((vehicle, mapped) in mappedVehicles) {
                val isDangerEgoVehicle = vehicle.isInEgoCorridor && vehicle.zone == DistanceZone.DANGER
                val frameStrokeColor = if (isDangerEgoVehicle) {
                    Color(0xFFD94A5C) // Matte burgundy-red stroke
                } else {
                    Color(0xCCE6EEF8) // Translucent frosted glass white/grey stroke
                }
                val frameFillColor = if (isDangerEgoVehicle) {
                    Color(0x266E1B2A)
                } else {
                    Color(0x14FFFFFF)
                }
                val pillFillColor = if (isDangerEgoVehicle) {
                    Color(0xDE6E1B2A) // Matte burgundy glass badge
                } else {
                    Color(0xBD1A2330) // Frosted neutral dark-grey glass badge
                }
                val pillBorderColor = if (isDangerEgoVehicle) {
                    Color(0xA6F4BEC9)
                } else {
                    Color(0x70E6EEF8)
                }

                val topLeft = Offset(mapped.left, mapped.top)
                val boxSize = Size(mapped.width, mapped.height)

                drawRoundRect(
                    color = frameFillColor,
                    topLeft = topLeft,
                    size = boxSize,
                    cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx)
                )

                drawRoundRect(
                    color = frameStrokeColor,
                    topLeft = topLeft,
                    size = boxSize,
                    cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx),
                    style = Stroke(width = strokeWidthPx)
                )

                val distanceText = String.format(Locale.US, "%.1f m", vehicle.distanceMeters)
                val badgeText = "${vehicle.displayLabel} • $distanceText"
                val textStyle = TextStyle(
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
                val textLayout = textMeasurer.measure(
                    text = badgeText,
                    style = textStyle
                )

                val pillW = textLayout.size.width + labelPadH * 2f
                val pillH = textLayout.size.height + labelPadV * 2f
                val pillX = mapped.left.coerceIn(
                    clipLeft,
                    (clipRight - pillW).coerceAtLeast(clipLeft)
                )

                val placedRect = resolveNonOverlappingLabelRect(
                    pillX = pillX,
                    boxTop = mapped.top,
                    boxBottom = mapped.bottom,
                    pillW = pillW,
                    pillH = pillH,
                    gapPx = labelGapPx,
                    minTop = clipTop + labelGapPx,
                    maxBottom = clipBottom - labelGapPx,
                    placed = placedLabelRects,
                    forbiddenZone = speedometerSafeZone,
                    maxSafeZoneShiftUpPx = 46.dp.toPx()
                )
                if (placedRect != null) {
                    placedLabelRects.add(placedRect)

                    drawRoundRect(
                        color = pillFillColor,
                        topLeft = Offset(placedRect.left, placedRect.top),
                        size = Size(pillW, pillH),
                        cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx())
                    )
                    drawRoundRect(
                        color = pillBorderColor,
                        topLeft = Offset(placedRect.left, placedRect.top),
                        size = Size(pillW, pillH),
                        cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx()),
                        style = Stroke(width = 1.dp.toPx())
                    )

                    drawText(
                        textLayoutResult = textLayout,
                        topLeft = Offset(placedRect.left + labelPadH, placedRect.top + labelPadV)
                    )
                }
            }

            // Z-ORDER 3: TSR Visual Debug Frames (high-contrast amber + ADAY on ring candidate, emerald + speed on OCR match)
            if (signCandidates.isNotEmpty()) {
                val signCornerRadius = 6.dp.toPx()
                val candStrokePx = 2.4.dp.toPx()
                val matchStrokePx = 2.6.dp.toPx()
                val outerHaloPx = 4.0.dp.toPx()

                for (cand in signCandidates) {
                    val mappedSign = CoordinateMapper.mapNormalizedRect(
                        normalized = cand.normalizedBox,
                        contentRect = contentRect
                    )
                    if (mappedSign.width <= 3f || mappedSign.height <= 3f) continue

                    val isRead = cand.recognizedSpeedKmh != null
                    val frameColor = if (isRead) {
                        HudColors.EmeraldOk
                    } else {
                        Color(0xFFFFD54F)
                    }
                    val fillColor = if (isRead) {
                        HudColors.EmeraldOk.copy(alpha = 0.14f)
                    } else {
                        Color(0x1CFFD54F)
                    }

                    val signTopLeft = Offset(mappedSign.left, mappedSign.top)
                    val signSize = Size(mappedSign.width, mappedSign.height)

                    drawRoundRect(
                        color = fillColor,
                        topLeft = signTopLeft,
                        size = signSize,
                        cornerRadius = CornerRadius(signCornerRadius, signCornerRadius)
                    )
                    drawRoundRect(
                        color = Color.Black.copy(alpha = 0.60f),
                        topLeft = signTopLeft,
                        size = signSize,
                        cornerRadius = CornerRadius(signCornerRadius, signCornerRadius),
                        style = Stroke(width = outerHaloPx)
                    )
                    drawRoundRect(
                        color = frameColor,
                        topLeft = signTopLeft,
                        size = signSize,
                        cornerRadius = CornerRadius(signCornerRadius, signCornerRadius),
                        style = Stroke(width = if (isRead) matchStrokePx else candStrokePx)
                    )

                    val signText = if (cand.recognizedSpeedKmh != null) {
                        "✓ ${cand.recognizedSpeedKmh}"
                    } else {
                        "ADAY"
                    }
                    val signStyle = TextStyle(
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    val signLayout = textMeasurer.measure(
                        text = signText,
                        style = signStyle
                    )
                    val padH = 6.dp.toPx()
                    val padV = 2.5.dp.toPx()
                    val badgeW = signLayout.size.width + padH * 2f
                    val badgeH = signLayout.size.height + padV * 2f
                    val badgeX = (mappedSign.left + (mappedSign.width - badgeW) * 0.5f)
                        .coerceIn(clipLeft, (clipRight - badgeW).coerceAtLeast(clipLeft))

                    val placedSignBadge = resolveNonOverlappingLabelRect(
                        pillX = badgeX,
                        boxTop = mappedSign.top,
                        boxBottom = mappedSign.bottom,
                        pillW = badgeW,
                        pillH = badgeH,
                        gapPx = labelGapPx,
                        minTop = clipTop + labelGapPx,
                        maxBottom = clipBottom - labelGapPx,
                        placed = placedLabelRects
                    ) ?: Rect(
                        left = badgeX,
                        top = (mappedSign.top - badgeH - labelGapPx).coerceAtLeast(clipTop + labelGapPx),
                        right = badgeX + badgeW,
                        bottom = (mappedSign.top - badgeH - labelGapPx).coerceAtLeast(clipTop + labelGapPx) + badgeH
                    )
                    placedLabelRects.add(placedSignBadge)

                    val pillBg = if (isRead) Color(0xD9073B26) else Color(0xD93D2B05)
                    drawRoundRect(
                        color = pillBg,
                        topLeft = Offset(placedSignBadge.left, placedSignBadge.top),
                        size = Size(badgeW, badgeH),
                        cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx())
                    )
                    drawRoundRect(
                        color = frameColor.copy(alpha = 0.85f),
                        topLeft = Offset(placedSignBadge.left, placedSignBadge.top),
                        size = Size(badgeW, badgeH),
                        cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx()),
                        style = Stroke(width = 1.dp.toPx())
                    )
                    drawText(
                        textLayoutResult = signLayout,
                        topLeft = Offset(placedSignBadge.left + padH, placedSignBadge.top + padV)
                    )
                }
            }
        }
    }
}

private fun resolveNonOverlappingLabelRect(
    pillX: Float,
    boxTop: Float,
    boxBottom: Float,
    pillW: Float,
    pillH: Float,
    gapPx: Float,
    minTop: Float,
    maxBottom: Float,
    placed: List<Rect>,
    forbiddenZone: Rect? = null,
    maxSafeZoneShiftUpPx: Float = 0f
): Rect? {
    val defaultTop = (boxTop - pillH - gapPx).coerceAtLeast(minTop)
    val candidates = mutableListOf<Float>()
    candidates.add(defaultTop)
    candidates.add((defaultTop - (pillH + gapPx)).coerceAtLeast(minTop))
    candidates.add((defaultTop - 2f * (pillH + gapPx)).coerceAtLeast(minTop))
    if (forbiddenZone != null) {
        val shiftedAboveSafeZone = (forbiddenZone.top - pillH - gapPx).coerceAtLeast(minTop)
        if (boxTop - shiftedAboveSafeZone <= maxSafeZoneShiftUpPx + pillH) {
            candidates.add(shiftedAboveSafeZone)
        }
    }
    candidates.add((boxTop + gapPx).coerceIn(minTop, (maxBottom - pillH).coerceAtLeast(minTop)))
    candidates.add((boxBottom - pillH - gapPx).coerceIn(minTop, (maxBottom - pillH).coerceAtLeast(minTop)))

    fun overlapsRect(a: Rect, b: Rect, pad: Float): Boolean {
        return a.left < b.right + pad &&
            a.right + pad > b.left &&
            a.top < b.bottom + pad &&
            a.bottom + pad > b.top
    }

    for (candidateY in candidates) {
        val rect = Rect(
            left = pillX,
            top = candidateY,
            right = pillX + pillW,
            bottom = candidateY + pillH
        )
        if (forbiddenZone != null && overlapsRect(rect, forbiddenZone, gapPx)) {
            continue
        }
        val hasOverlap = placed.any { existing ->
            overlapsRect(rect, existing, gapPx)
        }
        if (!hasOverlap) {
            return rect
        }
    }

    val fallbackRect = Rect(
        left = pillX,
        top = defaultTop,
        right = pillX + pillW,
        bottom = defaultTop + pillH
    )
    if (forbiddenZone != null && overlapsRect(fallbackRect, forbiddenZone, gapPx)) {
        // Vehicle is inside the bottom-left speedometer / sign badge safe zone (x < 0.28 && y > 0.72):
        // hide the text pill temporarily so it never covers the speedometer numerals.
        return null
    }
    return fallbackRect
}

private fun computeAntiConeMinTopY(left: LaneLine, right: LaneLine): Float {
    val bottomGap = right.bottom.x - left.bottom.x
    if (bottomGap <= 0.05f) return STRICT_ROI_TOP_Y

    val minTopGap = max(bottomGap * MIN_TOP_CORRIDOR_WIDTH_RATIO, MIN_TOP_CORRIDOR_SCREEN_RATIO)
    val topGap = right.top.x - left.top.x
    if (topGap >= minTopGap) return STRICT_ROI_TOP_Y

    val gapRange = bottomGap - topGap
    if (gapRange <= 0.005f) return STRICT_ROI_TOP_Y

    val t = ((minTopGap - topGap) / gapRange).coerceIn(0f, 1f)
    val commonTopY = max(left.top.y, right.top.y)
    val commonBottomY = min(left.bottom.y, right.bottom.y)
    return (commonTopY + t * (commonBottomY - commonTopY))
        .coerceIn(STRICT_ROI_TOP_Y, STRICT_ROI_BOTTOM_Y)
}

private fun computeAheadVehicleCutoffY(
    vehicles: List<DetectedVehicle>,
    laneState: LaneState
): Float {
    var cutoffY = STRICT_ROI_TOP_Y
    for (vehicle in vehicles) {
        if (!vehicle.isInEgoCorridor) continue
        val box = vehicle.normalizedBox
        if (box.bottom < STRICT_ROI_TOP_Y || box.bottom > STRICT_ROI_BOTTOM_Y) continue

        val leftCorridorBound = laneState.leftLine?.let { interpolateX(it, box.bottom) - 0.03f } ?: 0.35f
        val rightCorridorBound = laneState.rightLine?.let { interpolateX(it, box.bottom) + 0.03f } ?: 0.65f
        val overlapsEgoLane = box.right >= leftCorridorBound && box.left <= rightCorridorBound

        if (overlapsEgoLane) {
            cutoffY = max(cutoffY, box.bottom + VEHICLE_BOTTOM_CLEARANCE)
        }
    }
    return cutoffY.coerceAtMost(STRICT_ROI_BOTTOM_Y - MIN_VISIBLE_LANE_SPAN)
}

private fun clipLineBelowTop(
    line: LaneLine,
    minTopY: Float,
    isLeft: Boolean
): LaneLine? {
    val hardMinTopY = max(HARD_MIN_SKY_TOP_Y, STRICT_ROI_TOP_Y)
    val fullDy = line.bottom.y - line.top.y
    if (fullDy <= 0.005f) return null
    val fullDx = line.top.x - line.bottom.x
    val slopeXPerY = fullDx / fullDy
    // Enforce directional slope & reject vertical pole / reverse-tilted segments
    if (isLeft && slopeXPerY < MIN_DIRECTIONAL_SLOPE_X_PER_Y) return null
    if (!isLeft && slopeXPerY > -MIN_DIRECTIONAL_SLOPE_X_PER_Y) return null

    val clampedBottomY = line.bottom.y.coerceIn(hardMinTopY, STRICT_ROI_BOTTOM_Y)
    val clampedTopY = max(max(line.top.y, minTopY), hardMinTopY)
        .coerceIn(hardMinTopY, STRICT_ROI_BOTTOM_Y)
    if (clampedBottomY - clampedTopY < MIN_VISIBLE_LANE_SPAN) return null

    val newTopX = interpolateX(line, clampedTopY)
    val newBottomX = interpolateX(line, clampedBottomY)
    if (isLeft && newTopX <= newBottomX) return null
    if (!isLeft && newTopX >= newBottomX) return null

    return line.copy(
        top = NormalizedPoint(newTopX, clampedTopY),
        bottom = NormalizedPoint(newBottomX, clampedBottomY)
    )
}

private fun isValidDualLaneVisual(left: LaneLine, right: LaneLine): Boolean {
    val bottomWidth = right.bottom.x - left.bottom.x
    val topWidth = right.top.x - left.top.x
    val midBottomX = 0.5f * (left.bottom.x + right.bottom.x)
    return left.bottom.x in 0.035f..0.485f &&
        right.bottom.x in 0.515f..0.965f &&
        midBottomX in 0.34f..0.66f &&
        bottomWidth in 0.25f..0.85f &&
        topWidth >= bottomWidth * 0.195f &&
        topWidth <= bottomWidth + 0.05f
}

private fun interpolateX(line: LaneLine, targetY: Float): Float {
    val dy = line.bottom.y - line.top.y
    if (abs(dy) < 0.002f) return line.bottom.x
    val t = ((targetY - line.top.y) / dy).coerceIn(0f, 1f)
    return line.top.x + t * (line.bottom.x - line.top.x)
}

private fun DrawScope.drawLaneSegment(
    line: LaneLine,
    contentRect: MappedRect
) {
    val start = CoordinateMapper.mapNormalizedPoint(line.bottom, contentRect)
    val end = CoordinateMapper.mapNormalizedPoint(line.top, contentRect)
    val baseColor = if (line.isDeparting) HudColors.CrimsonAlert else HudColors.EmeraldOk
    val effectiveAlpha = if (line.isDeparting) 1.0f else line.confidenceAlpha
    val coreWidth = if (line.isDeparting) 7.dp.toPx() else 5.5.dp.toPx()

    drawLine(
        color = baseColor.copy(alpha = 0.24f * effectiveAlpha),
        start = Offset(start.x, start.y),
        end = Offset(end.x, end.y),
        strokeWidth = coreWidth + 5.dp.toPx(),
        cap = StrokeCap.Round
    )

    drawLine(
        color = baseColor.copy(alpha = effectiveAlpha),
        start = Offset(start.x, start.y),
        end = Offset(end.x, end.y),
        strokeWidth = coreWidth,
        cap = StrokeCap.Round
    )
}
