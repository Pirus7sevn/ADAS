package com.adas.assistant.supervisor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
import com.adas.assistant.core.model.NormalizedRect
import com.adas.assistant.vision.sign.SignTextToken
import com.adas.assistant.vision.sign.SpeedSignTracker
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToInt

data class TsrRecoveryResult(
    val speedKmh: Int,
    val passNumber: Int,
    val candidateBox: NormalizedRect,
    val ringCircularityScore: Float,
    val allowInstantConfirm: Boolean,
    val timestampMs: Long,
    val debugToastMessage: String
)

data class SpeedContextSanityVerdict(
    val allowSingleFrameConfirm: Boolean,
    val gatedHighwayLowSpeedAnomaly: Boolean
)

/**
 * Asynchronous, non-blocking multi-pass TSR OCR recovery agent:
 * - Enforces a strict concurrency cap of MAX 1 active recovery job so camera/HUD FPS never drops.
 * - Pass 1 runs on the fast primary TSR path (inner crop + 3x bilinear upscale).
 * - When Pass 1 fails on a red-ring ADAY candidate:
 *   - Pass 2 (Backlit / Shadow Recovery): Grayscale + dynamic contrast stretch + local integral
 *     adaptive binarization (crisp black digits on white background) -> ML Kit Text Recognition.
 *   - Pass 3 (LED / Dark Sign Recovery): Color inversion + high contrast stretch + light 3x3
 *     unsharp sharpening -> ML Kit Text Recognition.
 * - Short-circuits immediately on the first pass returning a valid speed limit (20..130),
 *   skips remaining passes, and recycles all temporary Bitmaps inside `finally`.
 * - Enforces Speed Context Sanity Check at >= 95 km/h for anomalous 20 / 30 reads.
 */
class TsrRecoveryAgent {

    private val recoveryExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "AdasTsrRecoveryThread").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }
    private val recoveryDispatcher = recoveryExecutor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + recoveryDispatcher)

    private val isJobRunning = AtomicBoolean(false)
    private val isClosed = AtomicBoolean(false)
    private val recoveryCount = AtomicInteger(0)

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var textRecognizer: TextRecognizer? = null

    @Volatile
    private var recognizerInitAttempted: Boolean = false

    private fun obtainRecognizer(): TextRecognizer? {
        val existing = textRecognizer
        if (existing != null) return existing
        if (recognizerInitAttempted || isClosed.get()) return null
        synchronized(this) {
            val again = textRecognizer
            if (again != null) return again
            if (recognizerInitAttempted || isClosed.get()) return null
            recognizerInitAttempted = true
            return try {
                TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).also {
                    textRecognizer = it
                }
            } catch (t: Throwable) {
                safeLogWarn("TSR kurtarma OCR istemcisi başlatılamadı", t)
                null
            }
        }
    }

    // Worker-confined reusable pixel scratch arrays (accessed strictly inside single-thread recoveryDispatcher)
    private val upscalePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dstInnerRect = Rect(
        QUIET_MARGIN_PX,
        QUIET_MARGIN_PX,
        RECOVERY_SIZE_PX - QUIET_MARGIN_PX,
        RECOVERY_SIZE_PX - QUIET_MARGIN_PX
    )
    private val argbBuffer = IntArray(RECOVERY_SIZE_PX * RECOVERY_SIZE_PX)
    private val coreLuma = IntArray(INNER_SIZE_PX * INNER_SIZE_PX)
    private val coreStretched = IntArray(INNER_SIZE_PX * INNER_SIZE_PX)
    private val coreBinary = IntArray(INNER_SIZE_PX * INNER_SIZE_PX)
    private val cornerRedMask = BooleanArray(INNER_SIZE_PX * INNER_SIZE_PX)
    private val integralLuma = IntArray((INNER_SIZE_PX + 1) * (INNER_SIZE_PX + 1))
    private val histogram = IntArray(256)

    fun canScheduleRecovery(): Boolean {
        return !isClosed.get() && !isJobRunning.get()
    }

    fun currentRecoveryCount(): Int = recoveryCount.get()

    fun resetSessionCounters() {
        recoveryCount.set(0)
    }

    fun cancelActiveRecovery() {
        activeJob?.cancel()
        activeJob = null
    }

    /**
     * Evaluates speed-context plausibility:
     * At highway speeds (>= 95 km/h), anomalous low speed reads (20 or 30, typically rear truck
     * speed decals) cannot confirm on a single frame unless the red-ring circularity confidence is
     * exceptionally high; otherwise 2 consecutive consistent reads are required.
     */
    fun evaluateSpeedContextSanity(
        detectedSpeedKmh: Int,
        currentSpeedKmh: Int,
        ringCircularityScore: Float,
        rawHighConfidence: Boolean
    ): SpeedContextSanityVerdict {
        val isHighwayLowLimitAnomaly = currentSpeedKmh >= HIGHWAY_SANITY_SPEED_KMH &&
            (detectedSpeedKmh == 20 || detectedSpeedKmh == 30)
        if (!isHighwayLowLimitAnomaly) {
            return SpeedContextSanityVerdict(
                allowSingleFrameConfirm = rawHighConfidence,
                gatedHighwayLowSpeedAnomaly = false
            )
        }

        val hasVeryHighRingCircularity = ringCircularityScore >= VERY_HIGH_RING_CIRCULARITY_SCORE
        return SpeedContextSanityVerdict(
            allowSingleFrameConfirm = rawHighConfidence && hasVeryHighRingCircularity,
            gatedHighwayLowSpeedAnomaly = rawHighConfidence && !hasVeryHighRingCircularity
        )
    }

    /**
     * Takes ownership of [candidateCropBitmap] and guarantees it is recycled even if rejected or cancelled.
     */
    fun submitCandidateForRecovery(
        candidateCropBitmap: Bitmap,
        candidateBox: NormalizedRect,
        ringCircularityScore: Float,
        currentSpeedProvider: () -> Int,
        timestampMs: Long,
        onRecovered: (TsrRecoveryResult) -> Unit
    ): Boolean {
        if (candidateCropBitmap.isRecycled ||
            candidateCropBitmap.width < 4 ||
            candidateCropBitmap.height < 4
        ) {
            recycleSafely(candidateCropBitmap)
            return false
        }

        if (isClosed.get() || !isJobRunning.compareAndSet(false, true)) {
            recycleSafely(candidateCropBitmap)
            return false
        }

        val job = scope.launch {
            var pass2Bitmap: Bitmap? = null
            var pass3Bitmap: Bitmap? = null
            try {
                val recognizer = obtainRecognizer()
                if (recognizer == null || !isActive || candidateCropBitmap.isRecycled) return@launch

                // Pass 2: Backlit / Shadow Recovery (Grayscale + dynamic contrast stretch + adaptive binarization)
                val p2Bmp = buildPass2BacklitBinarizedBitmap(candidateCropBitmap)
                pass2Bitmap = p2Bmp
                if (p2Bmp != null && isActive) {
                    val pass2Speed = recognizeValidSpeed(recognizer, p2Bmp)
                    recycleSafely(p2Bmp)
                    pass2Bitmap = null

                    if (pass2Speed != null && isActive) {
                        val currentSpeed = currentSpeedProvider()
                        val rawConf = ringCircularityScore >= RECOVERED_DEFAULT_CONF_CIRCULARITY
                        val sanity = evaluateSpeedContextSanity(
                            detectedSpeedKmh = pass2Speed,
                            currentSpeedKmh = currentSpeed,
                            ringCircularityScore = ringCircularityScore,
                            rawHighConfidence = rawConf
                        )
                        recoveryCount.incrementAndGet()
                        onRecovered(
                            TsrRecoveryResult(
                                speedKmh = pass2Speed,
                                passNumber = 2,
                                candidateBox = candidateBox,
                                ringCircularityScore = ringCircularityScore,
                                allowInstantConfirm = sanity.allowSingleFrameConfirm,
                                timestampMs = System.currentTimeMillis().coerceAtLeast(timestampMs),
                                debugToastMessage = DEBUG_TOAST_PASS_2
                            )
                        )
                        // Short-circuit immediately: skip Pass 3
                        return@launch
                    }
                }

                if (!isActive || candidateCropBitmap.isRecycled) return@launch

                // Pass 3: LED / Dark Sign Recovery (Color inversion + high contrast + light sharpening)
                val p3Bmp = buildPass3InvertedLedBitmap(candidateCropBitmap)
                pass3Bitmap = p3Bmp
                if (p3Bmp != null && isActive) {
                    val pass3Speed = recognizeValidSpeed(recognizer, p3Bmp)
                    recycleSafely(p3Bmp)
                    pass3Bitmap = null

                    if (pass3Speed != null && isActive) {
                        val currentSpeed = currentSpeedProvider()
                        val rawConf = ringCircularityScore >= RECOVERED_DEFAULT_CONF_CIRCULARITY
                        val sanity = evaluateSpeedContextSanity(
                            detectedSpeedKmh = pass3Speed,
                            currentSpeedKmh = currentSpeed,
                            ringCircularityScore = ringCircularityScore,
                            rawHighConfidence = rawConf
                        )
                        recoveryCount.incrementAndGet()
                        onRecovered(
                            TsrRecoveryResult(
                                speedKmh = pass3Speed,
                                passNumber = 3,
                                candidateBox = candidateBox,
                                ringCircularityScore = ringCircularityScore,
                                allowInstantConfirm = sanity.allowSingleFrameConfirm,
                                timestampMs = System.currentTimeMillis().coerceAtLeast(timestampMs),
                                debugToastMessage = DEBUG_TOAST_PASS_3
                            )
                        )
                    }
                }
            } catch (t: Throwable) {
                safeLogDebug("TSR kurtarma geçişi atlandı: ${t.localizedMessage}")
            } finally {
                recycleSafely(pass2Bitmap)
                recycleSafely(pass3Bitmap)
                recycleSafely(candidateCropBitmap)
                isJobRunning.set(false)
            }
        }
        activeJob = job
        return true
    }

    private fun buildPass2BacklitBinarizedBitmap(sourcePatch: Bitmap): Bitmap? {
        val target = try {
            Bitmap.createBitmap(RECOVERY_SIZE_PX, RECOVERY_SIZE_PX, Bitmap.Config.ARGB_8888)
        } catch (_: Throwable) {
            return null
        }

        val srcRect = Rect(0, 0, sourcePatch.width, sourcePatch.height)
        val canvas = Canvas(target)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(sourcePatch, srcRect, dstInnerRect, upscalePaint)

        target.getPixels(argbBuffer, 0, RECOVERY_SIZE_PX, 0, 0, RECOVERY_SIZE_PX, RECOVERY_SIZE_PX)
        val validSamples = extractGrayscaleAndScrubRedCorners()
        if (validSamples <= 16) {
            recycleSafely(target)
            return null
        }

        val low = percentile(histogram, validSamples, 0.05f)
        val high = percentile(histogram, validSamples, 0.92f)
        val span = (high - low).coerceAtLeast(12)

        val totalCore = INNER_SIZE_PX * INNER_SIZE_PX
        for (i in 0 until totalCore) {
            if (cornerRedMask[i]) {
                coreStretched[i] = 255
            } else {
                coreStretched[i] = (((coreLuma[i] - low) * 255) / span).coerceIn(0, 255)
            }
        }

        buildIntegralImage(coreStretched)
        val adaptiveRadius = 12
        val contrastMargin = max(10, span / 7)

        for (cy in 0 until INNER_SIZE_PX) {
            val rowOff = cy * INNER_SIZE_PX
            for (cx in 0 until INNER_SIZE_PX) {
                val idx = rowOff + cx
                if (cornerRedMask[idx]) {
                    coreBinary[idx] = 255
                } else {
                    val localMean = boxMeanFromIntegral(cx, cy, adaptiveRadius)
                    val pxVal = coreStretched[idx]
                    val isDarkStroke = pxVal <= (localMean - contrastMargin) && pxVal < 182
                    coreBinary[idx] = if (isDarkStroke) 0 else 255
                }
            }
        }

        // Light 3x3 isolated speckle removal while preserving crisp digit strokes
        for (cy in 0 until INNER_SIZE_PX) {
            val outRowOff = (QUIET_MARGIN_PX + cy) * RECOVERY_SIZE_PX
            val inRowOff = cy * INNER_SIZE_PX
            for (cx in 0 until INNER_SIZE_PX) {
                var inkVal = coreBinary[inRowOff + cx]
                if (cy in 1 until (INNER_SIZE_PX - 1) && cx in 1 until (INNER_SIZE_PX - 1)) {
                    var darkNeighbors = 0
                    for (dy in -1..1) {
                        val nRow = (cy + dy) * INNER_SIZE_PX
                        for (dx in -1..1) {
                            if (coreBinary[nRow + cx + dx] == 0) darkNeighbors++
                        }
                    }
                    if (inkVal == 0 && darkNeighbors <= 2) {
                        inkVal = 255
                    } else if (inkVal == 255 && darkNeighbors >= 7) {
                        inkVal = 0
                    }
                }
                argbBuffer[outRowOff + QUIET_MARGIN_PX + cx] =
                    (0xFF shl 24) or (inkVal shl 16) or (inkVal shl 8) or inkVal
            }
        }

        target.setPixels(argbBuffer, 0, RECOVERY_SIZE_PX, 0, 0, RECOVERY_SIZE_PX, RECOVERY_SIZE_PX)
        return target
    }

    private fun buildPass3InvertedLedBitmap(sourcePatch: Bitmap): Bitmap? {
        val target = try {
            Bitmap.createBitmap(RECOVERY_SIZE_PX, RECOVERY_SIZE_PX, Bitmap.Config.ARGB_8888)
        } catch (_: Throwable) {
            return null
        }

        val srcRect = Rect(0, 0, sourcePatch.width, sourcePatch.height)
        val canvas = Canvas(target)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(sourcePatch, srcRect, dstInnerRect, upscalePaint)

        target.getPixels(argbBuffer, 0, RECOVERY_SIZE_PX, 0, 0, RECOVERY_SIZE_PX, RECOVERY_SIZE_PX)
        val validSamples = extractGrayscaleAndScrubRedCorners()
        if (validSamples <= 16) {
            recycleSafely(target)
            return null
        }

        // Unconditional color inversion for dark/LED matrix signs + histogram rebuild
        histogram.fill(0)
        val totalCore = INNER_SIZE_PX * INNER_SIZE_PX
        for (i in 0 until totalCore) {
            val inv = if (cornerRedMask[i]) 255 else (255 - coreLuma[i]).coerceIn(0, 255)
            coreLuma[i] = inv
            if (!cornerRedMask[i]) {
                histogram[inv]++
            }
        }

        val low = percentile(histogram, validSamples, 0.08f)
        val high = percentile(histogram, validSamples, 0.90f)
        val span = (high - low).coerceAtLeast(14)

        for (i in 0 until totalCore) {
            if (cornerRedMask[i]) {
                coreStretched[i] = 255
            } else {
                val lin = (((coreLuma[i] - low) * 255) / span).coerceIn(0, 255)
                // High-contrast S-curve push toward crisp dark ink & clean bright background
                coreStretched[i] = when {
                    lin <= 85 -> (lin * 2) / 3
                    lin >= 178 -> 255
                    else -> lin
                }
            }
        }

        buildIntegralImage(coreStretched)

        // Light 3x3 unsharp-mask sharpening
        for (cy in 0 until INNER_SIZE_PX) {
            val outRowOff = (QUIET_MARGIN_PX + cy) * RECOVERY_SIZE_PX
            val inRowOff = cy * INNER_SIZE_PX
            for (cx in 0 until INNER_SIZE_PX) {
                val idx = inRowOff + cx
                val grayOut = if (cornerRedMask[idx]) {
                    255
                } else {
                    val center = coreStretched[idx]
                    val local3 = boxMeanFromIntegral(cx, cy, 1)
                    (center + ((center - local3) * 3) / 4).coerceIn(0, 255)
                }
                argbBuffer[outRowOff + QUIET_MARGIN_PX + cx] =
                    (0xFF shl 24) or (grayOut shl 16) or (grayOut shl 8) or grayOut
            }
        }

        target.setPixels(argbBuffer, 0, RECOVERY_SIZE_PX, 0, 0, RECOVERY_SIZE_PX, RECOVERY_SIZE_PX)
        return target
    }

    private fun extractGrayscaleAndScrubRedCorners(): Int {
        histogram.fill(0)
        val edgeGuard = (INNER_SIZE_PX * 0.15f).roundToInt()
        var validCount = 0
        var idx = 0
        for (cy in 0 until INNER_SIZE_PX) {
            val rowOff = (QUIET_MARGIN_PX + cy) * RECOVERY_SIZE_PX
            val nearTB = cy < edgeGuard || cy >= (INNER_SIZE_PX - edgeGuard)
            for (cx in 0 until INNER_SIZE_PX) {
                val argb = argbBuffer[rowOff + QUIET_MARGIN_PX + cx]
                val r = (argb shr 16) and 0xFF
                val g = (argb shr 8) and 0xFF
                val b = argb and 0xFF
                val luma = ((77 * r + 150 * g + 29 * b) shr 8).coerceIn(0, 255)
                val nearEdge = nearTB || cx < edgeGuard || cx >= (INNER_SIZE_PX - edgeGuard)
                val isRedRemnant = nearEdge && (r - max(g, b)) >= 18

                cornerRedMask[idx] = isRedRemnant
                coreLuma[idx] = luma
                if (!isRedRemnant) {
                    histogram[luma]++
                    validCount++
                }
                idx++
            }
        }
        return validCount
    }

    private fun buildIntegralImage(source: IntArray) {
        val stride = INNER_SIZE_PX + 1
        integralLuma.fill(0)
        for (cy in 0 until INNER_SIZE_PX) {
            var rowSum = 0
            val srcOff = cy * INNER_SIZE_PX
            val dstOff = (cy + 1) * stride
            val prevOff = cy * stride
            for (cx in 0 until INNER_SIZE_PX) {
                rowSum += source[srcOff + cx]
                integralLuma[dstOff + cx + 1] = integralLuma[prevOff + cx + 1] + rowSum
            }
        }
    }

    private fun boxMeanFromIntegral(cx: Int, cy: Int, radius: Int): Int {
        val stride = INNER_SIZE_PX + 1
        val x0 = (cx - radius).coerceAtLeast(0)
        val y0 = (cy - radius).coerceAtLeast(0)
        val x1 = (cx + radius + 1).coerceAtMost(INNER_SIZE_PX)
        val y1 = (cy + radius + 1).coerceAtMost(INNER_SIZE_PX)
        val count = (x1 - x0) * (y1 - y0)
        if (count <= 0) return 255
        val sum = integralLuma[y1 * stride + x1] -
            integralLuma[y0 * stride + x1] -
            integralLuma[y1 * stride + x0] +
            integralLuma[y0 * stride + x0]
        return sum / count
    }

    private fun percentile(hist: IntArray, total: Int, fraction: Float): Int {
        val target = (total * fraction).roundToInt().coerceIn(1, total)
        var acc = 0
        for (v in 0..255) {
            acc += hist[v]
            if (acc >= target) return v
        }
        return 255
    }

    private suspend fun recognizeValidSpeed(recognizer: TextRecognizer, bitmap: Bitmap): Int? {
        if (bitmap.isRecycled) return null
        val inputImage = try {
            InputImage.fromBitmap(bitmap, 0)
        } catch (_: Throwable) {
            return null
        }

        val visionText = withTimeoutOrNull(RECOVERY_PASS_TIMEOUT_MS) {
            awaitTaskOrNull(recognizer.process(inputImage))
        } ?: return null

        val tokens = ArrayList<SignTextToken>(4)
        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                val box = line.boundingBox
                val cxNorm = if (box != null) {
                    (box.exactCenterX() / RECOVERY_SIZE_PX.toFloat()).coerceIn(0f, 1f)
                } else {
                    0.5f
                }
                val cyNorm = if (box != null) {
                    (box.exactCenterY() / RECOVERY_SIZE_PX.toFloat()).coerceIn(0f, 1f)
                } else {
                    0.5f
                }
                tokens.add(
                    SignTextToken(
                        text = line.text,
                        centerXNorm = cxNorm,
                        centerYNorm = cyNorm
                    )
                )
            }
        }
        val speed = SpeedSignTracker.parseSpeedLimitFromTokens(tokens)
        return if (speed != null && speed in SpeedSignTracker.VALID_SPEED_LIMITS) speed else null
    }

    private suspend fun awaitTaskOrNull(task: Task<Text>): Text? {
        return suspendCancellableCoroutine { cont ->
            task.addOnSuccessListener { result ->
                if (cont.isActive) cont.resume(result)
            }
            task.addOnFailureListener {
                if (cont.isActive) cont.resume(null)
            }
            task.addOnCanceledListener {
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    private fun recycleSafely(bitmap: Bitmap?) {
        if (bitmap != null && !bitmap.isRecycled) {
            try {
                bitmap.recycle()
            } catch (_: Throwable) {
                // Ignore recycle race
            }
        }
    }

    private fun safeLogDebug(msg: String) {
        try {
            Log.d(TAG, msg)
        } catch (_: Throwable) {
            // Safe in pure JVM unit tests
        }
    }

    private fun safeLogWarn(msg: String, t: Throwable) {
        try {
            Log.w(TAG, msg, t)
        } catch (_: Throwable) {
            // Safe in pure JVM unit tests
        }
    }

    fun close() {
        if (!isClosed.compareAndSet(false, true)) return
        activeJob?.cancel()
        scope.cancel()
        recoveryExecutor.execute {
            try {
                textRecognizer?.close()
            } catch (_: Throwable) {
                // Ignore shutdown exception
            } finally {
                textRecognizer = null
            }
        }
        recoveryExecutor.shutdown()
    }

    companion object {
        private const val TAG = "TsrRecoveryAgent"

        const val DEBUG_TOAST_PASS_2 = "✓ Tabela 2. geçişte kurtarıldı"
        const val DEBUG_TOAST_PASS_3 = "✓ Tabela 3. geçişte kurtarıldı"

        private const val RECOVERY_SIZE_PX = 168
        private const val QUIET_MARGIN_PX = 16
        private const val INNER_SIZE_PX = RECOVERY_SIZE_PX - QUIET_MARGIN_PX * 2 // 136x136 (>= 3x upscale)
        private const val RECOVERY_PASS_TIMEOUT_MS = 320L

        private const val HIGHWAY_SANITY_SPEED_KMH = 95
        private const val VERY_HIGH_RING_CIRCULARITY_SCORE = 0.87f
        private const val RECOVERED_DEFAULT_CONF_CIRCULARITY = 0.56f
    }
}
