package com.adas.assistant.camera

import android.graphics.Bitmap

/**
 * Unified frame callback consumed by CV modules regardless of whether
 * frames originate from live CameraX or a gallery .mp4 dashcam video.
 */
interface FrameConsumer {
    fun canAcceptFrame(timestampMs: Long): Boolean = true
    fun onFrame(bitmap: Bitmap, timestampMs: Long, ownsBitmap: Boolean = true)
}

class FpsCounter(
    private val windowMs: Long = 1_000L,
    private val onFpsMeasured: (Int) -> Unit
) {
    private var frameCount = 0
    private var windowStartMs = System.currentTimeMillis()

    fun tick(nowMs: Long = System.currentTimeMillis()) {
        frameCount++
        val elapsed = nowMs - windowStartMs
        if (elapsed >= windowMs) {
            val fps = ((frameCount * 1_000f) / elapsed).toInt().coerceAtLeast(0)
            onFpsMeasured(fps)
            frameCount = 0
            windowStartMs = nowMs
        }
    }

    fun reset() {
        frameCount = 0
        windowStartMs = System.currentTimeMillis()
    }
}
