package com.adas.assistant.camera

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy

class AdasFrameAnalyzer(
    private val onFpsUpdated: (Int) -> Unit,
    private val frameConsumer: FrameConsumer? = null
) : ImageAnalysis.Analyzer {

    private val fpsCounter = FpsCounter(onFpsMeasured = onFpsUpdated)
    private var lastAnalyzedImageTimestampNs: Long = -1L

    override fun analyze(imageProxy: ImageProxy) {
        val nowMs = System.currentTimeMillis()
        try {
            val imgTimestampNs = imageProxy.imageInfo.timestamp
            if (imgTimestampNs == lastAnalyzedImageTimestampNs) return

            val consumer = frameConsumer ?: return
            if (!consumer.canAcceptFrame(nowMs)) return

            lastAnalyzedImageTimestampNs = imgTimestampNs
            val rawBitmap = imageProxy.toBitmap()
            val uprightBitmap = cropAndRotateBitmap(
                source = rawBitmap,
                cropRect = imageProxy.cropRect,
                rotationDegrees = imageProxy.imageInfo.rotationDegrees
            )
            consumer.onFrame(uprightBitmap, nowMs, ownsBitmap = true)
            fpsCounter.tick(nowMs)
        } finally {
            imageProxy.close()
        }
    }

    private fun cropAndRotateBitmap(
        source: Bitmap,
        cropRect: Rect,
        rotationDegrees: Int
    ): Bitmap {
        val left = cropRect.left.coerceIn(0, (source.width - 1).coerceAtLeast(0))
        val top = cropRect.top.coerceIn(0, (source.height - 1).coerceAtLeast(0))
        val width = cropRect.width().coerceIn(1, (source.width - left).coerceAtLeast(1))
        val height = cropRect.height().coerceIn(1, (source.height - top).coerceAtLeast(1))

        val needsCrop = left != 0 || top != 0 || width != source.width || height != source.height
        val needsRotate = rotationDegrees != 0
        if (!needsCrop && !needsRotate) {
            return source
        }

        val matrix = if (needsRotate) {
            Matrix().apply { postRotate(rotationDegrees.toFloat()) }
        } else {
            null
        }
        val transformed = Bitmap.createBitmap(source, left, top, width, height, matrix, true)
        if (transformed !== source) {
            source.recycle()
        }
        return transformed
    }
}
