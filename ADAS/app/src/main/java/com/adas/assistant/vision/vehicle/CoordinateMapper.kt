package com.adas.assistant.vision.vehicle

import com.adas.assistant.core.model.NormalizedPoint
import com.adas.assistant.core.model.NormalizedRect
import com.adas.assistant.core.model.PreviewScaleMode
import kotlin.math.max
import kotlin.math.min

data class MappedPoint(
    val x: Float,
    val y: Float
)

data class MappedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
}

/**
 * Maps normalized CV coordinates [0..1] to on-screen Canvas pixel coordinates,
 * respecting either explicit measured video bounds (letterboxed TextureView) or CameraX FILL_CENTER.
 */
object CoordinateMapper {

    fun computeContentRect(
        sourceAspectRatio: Float,
        canvasWidth: Float,
        canvasHeight: Float,
        scaleMode: PreviewScaleMode,
        explicitNormalizedViewport: NormalizedRect? = null
    ): MappedRect {
        if (canvasWidth <= 0f || canvasHeight <= 0f) {
            return MappedRect(0f, 0f, 0f, 0f)
        }

        if (explicitNormalizedViewport != null &&
            explicitNormalizedViewport.width > 0.05f &&
            explicitNormalizedViewport.height > 0.05f
        ) {
            val canvasAspect = canvasWidth / canvasHeight
            val isUnsettledFullViewport = scaleMode == PreviewScaleMode.FIT_CENTER &&
                explicitNormalizedViewport.width > 0.992f &&
                explicitNormalizedViewport.height > 0.992f &&
                sourceAspectRatio > 0.05f &&
                kotlin.math.abs(sourceAspectRatio - canvasAspect) > 0.025f

            if (!isUnsettledFullViewport) {
                return MappedRect(
                    left = explicitNormalizedViewport.left * canvasWidth,
                    top = explicitNormalizedViewport.top * canvasHeight,
                    right = explicitNormalizedViewport.right * canvasWidth,
                    bottom = explicitNormalizedViewport.bottom * canvasHeight
                )
            }
        }

        if (sourceAspectRatio <= 0f) {
            return MappedRect(0f, 0f, canvasWidth, canvasHeight)
        }

        val srcW = sourceAspectRatio
        val srcH = 1f
        val scale = when (scaleMode) {
            PreviewScaleMode.FILL_CENTER -> max(canvasWidth / srcW, canvasHeight / srcH)
            PreviewScaleMode.FIT_CENTER -> min(canvasWidth / srcW, canvasHeight / srcH)
        }

        val contentWidth = srcW * scale
        val contentHeight = srcH * scale
        val offsetX = (canvasWidth - contentWidth) / 2f
        val offsetY = (canvasHeight - contentHeight) / 2f

        return MappedRect(
            left = offsetX,
            top = offsetY,
            right = offsetX + contentWidth,
            bottom = offsetY + contentHeight
        )
    }

    fun mapNormalizedPoint(
        normalized: NormalizedPoint,
        contentRect: MappedRect
    ): MappedPoint {
        return MappedPoint(
            x = contentRect.left + normalized.x * contentRect.width,
            y = contentRect.top + normalized.y * contentRect.height
        )
    }

    fun mapNormalizedRect(
        normalized: NormalizedRect,
        contentRect: MappedRect
    ): MappedRect {
        return MappedRect(
            left = contentRect.left + normalized.left * contentRect.width,
            top = contentRect.top + normalized.top * contentRect.height,
            right = contentRect.left + normalized.right * contentRect.width,
            bottom = contentRect.top + normalized.bottom * contentRect.height
        )
    }

    fun mapNormalizedRect(
        normalized: NormalizedRect,
        sourceAspectRatio: Float,
        canvasWidth: Float,
        canvasHeight: Float,
        scaleMode: PreviewScaleMode,
        explicitNormalizedViewport: NormalizedRect? = null
    ): MappedRect {
        val contentRect = computeContentRect(
            sourceAspectRatio = sourceAspectRatio,
            canvasWidth = canvasWidth,
            canvasHeight = canvasHeight,
            scaleMode = scaleMode,
            explicitNormalizedViewport = explicitNormalizedViewport
        )
        return mapNormalizedRect(normalized, contentRect)
    }
}
