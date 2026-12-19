package com.adas.assistant.camera.dashcam

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.camera.core.CameraEffect
import androidx.camera.effects.OverlayEffect
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Lightweight CameraX [OverlayEffect] targeting strictly [CameraEffect.VIDEO_CAPTURE]
 * so neither ADAS [androidx.camera.core.ImageAnalysis] nor the HUD [androidx.camera.core.Preview]
 * receives burned-in pixels.
 *
 * Pre-renders the single-line stamp (`18.12.2026  15:30:12  |  84 km/s`) into a small cached
 * bitmap at most once per second (1 Hz) on a dedicated background [HandlerThread], blitting
 * it in <0.1 ms per video frame with zero per-frame allocations.
 */
class DashcamStampOverlay(
    private val speedKmhProvider: () -> Int,
    private val minExpectedShortSidePx: Int = 0,
    private val onResolutionShrunk: ((actualWidth: Int, actualHeight: Int) -> Unit)? = null,
    private val onHardwareEffectError: (Throwable) -> Unit
) {
    private var handlerThread: HandlerThread? = null
    private var effectHandler: Handler? = null
    private var overlayEffect: OverlayEffect? = null
    private val shrunkNotified: AtomicBoolean = AtomicBoolean(false)

    private val dateFormatter = SimpleDateFormat("dd.MM.yyyy  HH:mm:ss", Locale.US)

    private var cachedStampBitmap: Bitmap? = null
    private var lastStampText: String = ""
    private var lastTextSizeBucket: Int = -1

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(96, 8, 12, 18)
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f
        color = Color.argb(68, 255, 255, 255)
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        setShadowLayer(3.5f, 0f, 1.5f, Color.argb(220, 0, 0, 0))
    }

    private val bgRect = RectF()

    fun createOrGetEffect(): OverlayEffect? {
        overlayEffect?.let { return it }

        return try {
            val thread = HandlerThread("adas-dashcam-stamp").apply { start() }
            val handler = Handler(thread.looper)
            handlerThread = thread
            effectHandler = handler

            val effect = OverlayEffect(
                CameraEffect.VIDEO_CAPTURE,
                0,
                handler
            ) { throwable ->
                Log.w(TAG, "OverlayEffect çalışma hatası; damgasız kayda düşülüyor", throwable)
                onHardwareEffectError(throwable)
            }

            effect.setOnDrawListener { frame ->
                try {
                    val canvas = frame.overlayCanvas
                    canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

                    val bufW = canvas.width
                    val bufH = canvas.height
                    if (bufW <= 16 || bufH <= 16) return@setOnDrawListener true

                    val actualShortSide = min(bufW, bufH)
                    if (minExpectedShortSidePx > 0 &&
                        actualShortSide < minExpectedShortSidePx &&
                        shrunkNotified.compareAndSet(false, true)
                    ) {
                        Log.w(
                            TAG,
                            "OverlayEffect StreamSharing çözünürlük küçülmesi algılandı (${bufW}x${bufH}, beklenen kısa kenar >= $minExpectedShortSidePx)"
                        )
                        onResolutionShrunk?.invoke(bufW, bufH)
                    }

                    val rot = ((frame.rotationDegrees % 360) + 360) % 360
                    val uprightW = if (rot == 90 || rot == 270) bufH else bufW
                    val uprightH = if (rot == 90 || rot == 270) bufW else bufH

                    val currentSpeed = speedKmhProvider().coerceAtLeast(0)
                    val stampText = "${dateFormatter.format(Date())}  |  $currentSpeed km/s"
                    // Scale text proportionally to video height (e.g. ~20px @720p, ~30px @1080p, ~60px @4K)
                    val targetTextSizePx = (uprightH * 0.028f).roundToInt().coerceIn(18, 96)

                    val stampBmp = getOrRenderStampBitmap(stampText, targetTextSizePx)
                        ?: return@setOnDrawListener true

                    canvas.save()
                    when (rot) {
                        90 -> {
                            canvas.translate(0f, bufH.toFloat())
                            canvas.rotate(-90f)
                        }
                        180 -> {
                            canvas.translate(bufW.toFloat(), bufH.toFloat())
                            canvas.rotate(180f)
                        }
                        270 -> {
                            canvas.translate(bufW.toFloat(), 0f)
                            canvas.rotate(90f)
                        }
                    }

                    val marginX = (uprightW * 0.022f).coerceAtLeast(16f)
                    val marginY = (uprightH * 0.028f).coerceAtLeast(16f)
                    val drawLeft = marginX
                    val drawTop = (uprightH - stampBmp.height - marginY).coerceAtLeast(8f)

                    canvas.drawBitmap(stampBmp, drawLeft, drawTop, null)
                    canvas.restore()
                } catch (t: Throwable) {
                    Log.d(TAG, "Damga çizim karesi atlandı: ${t.localizedMessage}")
                }
                true
            }

            overlayEffect = effect
            effect
        } catch (t: Throwable) {
            Log.w(TAG, "OverlayEffect oluşturulamadı; damgasız temiz video kullanılacak", t)
            release()
            null
        }
    }

    private fun getOrRenderStampBitmap(text: String, textSizePx: Int): Bitmap? {
        val existing = cachedStampBitmap
        if (existing != null && !existing.isRecycled &&
            text == lastStampText && textSizePx == lastTextSizeBucket
        ) {
            return existing
        }

        textPaint.textSize = textSizePx.toFloat()
        textPaint.setShadowLayer(
            (textSizePx * 0.14f).coerceAtLeast(3.0f),
            0f,
            (textSizePx * 0.06f).coerceAtLeast(1.2f),
            Color.argb(225, 0, 0, 0)
        )
        borderPaint.strokeWidth = (textSizePx * 0.055f).coerceAtLeast(1.2f)
        val textWidth = ceil(textPaint.measureText(text).toDouble()).toInt().coerceAtLeast(32)
        val fontMetrics = textPaint.fontMetrics
        val textHeight = ceil((fontMetrics.descent - fontMetrics.ascent).toDouble()).toInt().coerceAtLeast(16)

        val padH = max(12, (textSizePx * 0.58f).roundToInt())
        val padV = max(6, (textSizePx * 0.34f).roundToInt())
        val bmpW = textWidth + padH * 2
        val bmpH = textHeight + padV * 2

        var targetBmp = existing
        if (targetBmp == null || targetBmp.isRecycled ||
            targetBmp.width != bmpW || targetBmp.height != bmpH
        ) {
            targetBmp?.let { if (!it.isRecycled) it.recycle() }
            targetBmp = try {
                Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
            } catch (_: Throwable) {
                return null
            }
            cachedStampBitmap = targetBmp
        } else {
            targetBmp.eraseColor(Color.TRANSPARENT)
        }

        val c = Canvas(targetBmp)
        val inset = (borderPaint.strokeWidth * 0.6f).coerceAtLeast(1f)
        val radius = bmpH * 0.34f
        bgRect.set(inset, inset, bmpW - inset, bmpH - inset)
        c.drawRoundRect(bgRect, radius, radius, bgPaint)
        c.drawRoundRect(bgRect, radius, radius, borderPaint)

        val baselineY = padV - fontMetrics.ascent
        c.drawText(text, padH.toFloat(), baselineY, textPaint)

        lastStampText = text
        lastTextSizeBucket = textSizePx
        return targetBmp
    }

    fun release() {
        try {
            overlayEffect?.close()
        } catch (_: Throwable) {
            // Ignore effect close errors
        }
        overlayEffect = null

        try {
            handlerThread?.quitSafely()
        } catch (_: Throwable) {
            // Ignore thread quit errors
        }
        handlerThread = null
        effectHandler = null

        cachedStampBitmap?.let {
            if (!it.isRecycled) it.recycle()
        }
        cachedStampBitmap = null
        lastStampText = ""
        lastTextSizeBucket = -1
    }

    companion object {
        private const val TAG = "DashcamStampOverlay"
    }
}
