package com.adas.assistant.vision.sign

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
import com.adas.assistant.core.model.DetectedSignCandidate
import com.adas.assistant.core.model.NormalizedRect
import com.adas.assistant.core.model.SpeedLimitState
import com.adas.assistant.supervisor.AdasSupervisor
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfInt
import org.opencv.core.MatOfPoint
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * High-speed background Traffic Sign Recognition (TSR) detector (V1.8):
 * 1. Operates strictly in raw video/camera Bitmap coordinates, emitting immediate ~2ms pre-OCR
 *    candidate boxes ([onImmediateCandidates]) so HUD debug frames never lag behind moving signs.
 * 2. Excludes 100% of detected vehicle bounding boxes (+1.5% margin) so car/truck brake lights
 *    and high-mount stop lamps never trigger false ADAY boxes.
 * 3. Lowers minimum physical sign size (6px on 520x192) to catch small/matte roadside 60 & 90 signs,
 *    crops 12% inside the red border, upscales >= 3x into 168x168, scrubs corner red-ring remnants,
 *    and applies unsharp-mask sharpening + local adaptive contrast thresholding before ML Kit OCR.
 */
class SpeedSignDetector(
    private val tracker: SpeedSignTracker = SpeedSignTracker()
) {
    var isReady: Boolean = false
        private set

    var statusMessage: String? = null
        private set

    private var textRecognizer: TextRecognizer? = null

    private var srcRgbaMat: Mat? = null
    private var resizedRgbaMat: Mat? = null
    private var rgbMat: Mat? = null
    private var hsvMat: Mat? = null
    private var rChannelMat: Mat? = null
    private var gChannelMat: Mat? = null
    private var bChannelMat: Mat? = null
    private var maxGbMat: Mat? = null
    private var redExcessMat: Mat? = null
    private var redDomMaskMat: Mat? = null
    private var redLowMat: Mat? = null
    private var redHighMat: Mat? = null
    private var redMaskMat: Mat? = null
    private var vChannelMat: Mat? = null
    private var hierarchyMat: Mat? = null
    private var morphKernel: Mat? = null
    private var hullIndicesMat: MatOfInt? = null
    private var hullPointsMat: MatOfPoint? = null

    private val redMaskBytes = ByteArray(PROC_WIDTH * PROC_HEIGHT)
    private val vChannelBytes = ByteArray(PROC_WIDTH * PROC_HEIGHT)
    private val redExcessBytes = ByteArray(PROC_WIDTH * PROC_HEIGHT)

    private class OcrSlot {
        val bitmap: Bitmap = Bitmap.createBitmap(OCR_CROP_SIZE, OCR_CROP_SIZE, Bitmap.Config.ARGB_8888)
        val canvas: Canvas = Canvas(bitmap)
        val srcCoreRect: Rect = Rect()
        val ocrPixels: IntArray = IntArray(OCR_CROP_SIZE * OCR_CROP_SIZE)
        val coreLumaBuffer: IntArray = IntArray(OCR_INNER_SIZE * OCR_INNER_SIZE)
        val coreRedCornerFlag: BooleanArray = BooleanArray(OCR_INNER_SIZE * OCR_INNER_SIZE)
        val integralLuma: IntArray = IntArray((OCR_INNER_SIZE + 1) * (OCR_INNER_SIZE + 1))
        val lumaHistogram: IntArray = IntArray(256)

        fun release() {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    private var ocrSlots: Array<OcrSlot>? = null
    private val ocrPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dstCoreRect = Rect(
        OCR_QUIET_MARGIN_PX,
        OCR_QUIET_MARGIN_PX,
        OCR_CROP_SIZE - OCR_QUIET_MARGIN_PX,
        OCR_CROP_SIZE - OCR_QUIET_MARGIN_PX
    )

    init {
        initialize()
    }

    private fun initialize() {
        try {
            val openCvOk = OpenCVLoader.initLocal()
            if (!openCvOk) {
                isReady = false
                statusMessage = "TSR OpenCV başlatılamadı"
                return
            }

            textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            allocateBuffers()
            isReady = true
            statusMessage = null
        } catch (t: Throwable) {
            Log.w(TAG, "TSR başlatma hatası; güvenli şekilde devre dışı bırakıldı", t)
            isReady = false
            statusMessage = "TSR kullanılamıyor: ${t.localizedMessage ?: "Başlatma hatası"}"
        }
    }

    private fun allocateBuffers() {
        srcRgbaMat = Mat()
        resizedRgbaMat = Mat()
        rgbMat = Mat()
        hsvMat = Mat()
        rChannelMat = Mat()
        gChannelMat = Mat()
        bChannelMat = Mat()
        maxGbMat = Mat()
        redExcessMat = Mat()
        redDomMaskMat = Mat()
        redLowMat = Mat()
        redHighMat = Mat()
        redMaskMat = Mat()
        vChannelMat = Mat()
        hierarchyMat = Mat()
        morphKernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(3.0, 3.0))
        hullIndicesMat = MatOfInt()
        hullPointsMat = MatOfPoint()
        ocrSlots = Array(MAX_OCR_CANDIDATES_PER_SCAN) { OcrSlot() }
    }

    fun currentState(timestampMs: Long = System.currentTimeMillis()): SpeedLimitState {
        return tracker.currentState(timestampMs)
    }

    fun resetTracking() {
        tracker.reset()
    }

    fun applyAsyncRecoveredSpeed(
        speedKmh: Int,
        candidateBox: NormalizedRect,
        allowInstantConfirm: Boolean,
        timestampMs: Long
    ): SpeedLimitState {
        val recoveredCandidate = DetectedSignCandidate(
            normalizedBox = candidateBox,
            recognizedSpeedKmh = speedKmh,
            timestampMs = timestampMs
        )
        return tracker.onFrameEvaluated(
            detectedSpeedKmh = speedKmh,
            timestampMs = timestampMs,
            isHighConfidence = allowInstantConfirm,
            debugCandidates = listOf(recoveredCandidate)
        )
    }

    fun detectSpeedLimit(
        upperBitmap: Bitmap,
        fullFrameHeight: Int,
        vehicleBoxes: List<NormalizedRect> = emptyList(),
        timestampMs: Long = System.currentTimeMillis(),
        supervisor: AdasSupervisor? = null,
        onImmediateCandidates: ((SpeedLimitState) -> Unit)? = null,
        onAsyncRecoveredState: ((SpeedLimitState) -> Unit)? = null
    ): SpeedLimitState {
        if (!isReady || upperBitmap.isRecycled || upperBitmap.width < 32 || upperBitmap.height < 32) {
            return tracker.currentState(timestampMs)
        }

        val recognizer = textRecognizer ?: return tracker.currentState(timestampMs)
        val src = srcRgbaMat ?: return tracker.currentState(timestampMs)
        val resized = resizedRgbaMat ?: return tracker.currentState(timestampMs)
        val rgb = rgbMat ?: return tracker.currentState(timestampMs)
        val hsv = hsvMat ?: return tracker.currentState(timestampMs)
        val rCh = rChannelMat ?: return tracker.currentState(timestampMs)
        val gCh = gChannelMat ?: return tracker.currentState(timestampMs)
        val bCh = bChannelMat ?: return tracker.currentState(timestampMs)
        val maxGb = maxGbMat ?: return tracker.currentState(timestampMs)
        val redExcess = redExcessMat ?: return tracker.currentState(timestampMs)
        val redDomMask = redDomMaskMat ?: return tracker.currentState(timestampMs)
        val redLow = redLowMat ?: return tracker.currentState(timestampMs)
        val redHigh = redHighMat ?: return tracker.currentState(timestampMs)
        val redMask = redMaskMat ?: return tracker.currentState(timestampMs)
        val vCh = vChannelMat ?: return tracker.currentState(timestampMs)
        val hierarchy = hierarchyMat ?: return tracker.currentState(timestampMs)
        val kernel = morphKernel ?: return tracker.currentState(timestampMs)
        val hullIdx = hullIndicesMat ?: return tracker.currentState(timestampMs)
        val hullPts = hullPointsMat ?: return tracker.currentState(timestampMs)
        val slots = ocrSlots ?: return tracker.currentState(timestampMs)

        val safeFullHeight = max(fullFrameHeight, upperBitmap.height).toFloat()
        val stripRatio = (upperBitmap.height.toFloat() / safeFullHeight).coerceIn(0.25f, 1.0f)

        val argbBitmap = if (upperBitmap.config == Bitmap.Config.ARGB_8888) {
            upperBitmap
        } else {
            try {
                upperBitmap.copy(Bitmap.Config.ARGB_8888, false)
            } catch (_: Throwable) {
                null
            } ?: return tracker.currentState(timestampMs)
        }

        val contours = ArrayList<MatOfPoint>()
        return try {
            Utils.bitmapToMat(argbBitmap, src)
            Imgproc.resize(
                src,
                resized,
                Size(PROC_WIDTH.toDouble(), PROC_HEIGHT.toDouble()),
                0.0,
                0.0,
                Imgproc.INTER_AREA
            )

            Imgproc.cvtColor(resized, rgb, Imgproc.COLOR_RGBA2RGB)
            Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV)

            // True red sign filter: excludes orange traffic cones (H 14..22) while keeping matte/LED red rings
            Core.inRange(hsv, Scalar(0.0, 36.0, 34.0), Scalar(13.5, 255.0, 255.0), redLow)
            Core.inRange(hsv, Scalar(162.0, 36.0, 34.0), Scalar(180.0, 255.0, 255.0), redHigh)
            Core.bitwise_or(redLow, redHigh, redMask)

            // Explicit RGB red-dominance check (R - max(G, B) >= 12)
            Core.extractChannel(rgb, rCh, 0)
            Core.extractChannel(rgb, gCh, 1)
            Core.extractChannel(rgb, bCh, 2)
            Core.max(gCh, bCh, maxGb)
            Core.subtract(rCh, maxGb, redExcess)
            Imgproc.threshold(redExcess, redDomMask, 11.0, 255.0, Imgproc.THRESH_BINARY)
            Core.bitwise_and(redMask, redDomMask, redMask)

            applyWideRoadsideAndGantryRoiMask(redMask, stripRatio, vehicleBoxes)
            Imgproc.morphologyEx(redMask, redMask, Imgproc.MORPH_CLOSE, kernel)

            Imgproc.findContours(
                redMask,
                contours,
                hierarchy,
                Imgproc.RETR_EXTERNAL,
                Imgproc.CHAIN_APPROX_SIMPLE
            )

            if (contours.isEmpty()) {
                val cleared = tracker.onFastCandidatesLocated(emptyList(), timestampMs)
                onImmediateCandidates?.invoke(cleared)
                return tracker.onFrameEvaluated(
                    detectedSpeedKmh = null,
                    timestampMs = timestampMs,
                    isHighConfidence = false,
                    debugCandidates = emptyList()
                )
            }

            Core.extractChannel(hsv, vCh, 2)
            redMask.get(0, 0, redMaskBytes)
            vCh.get(0, 0, vChannelBytes)
            redExcess.get(0, 0, redExcessBytes)

            val candidates = findCircularRedRingCandidates(contours, hullIdx, hullPts, stripRatio)
            if (candidates.isEmpty()) {
                val cleared = tracker.onFastCandidatesLocated(emptyList(), timestampMs)
                onImmediateCandidates?.invoke(cleared)
                return tracker.onFrameEvaluated(
                    detectedSpeedKmh = null,
                    timestampMs = timestampMs,
                    isHighConfidence = false,
                    debugCandidates = emptyList()
                )
            }

            val evalLimit = min(MAX_OCR_CANDIDATES_PER_SCAN, candidates.size)
            val preOcrDebugList = ArrayList<DetectedSignCandidate>(evalLimit)
            for (i in 0 until evalLimit) {
                val cand = candidates[i]
                preOcrDebugList.add(
                    DetectedSignCandidate(
                        normalizedBox = NormalizedRect(
                            left = cand.leftNorm.coerceIn(0f, 1f),
                            top = (cand.topNorm * stripRatio).coerceIn(0f, 1f),
                            right = cand.rightNorm.coerceIn(0f, 1f),
                            bottom = (cand.bottomNorm * stripRatio).coerceIn(0f, 1f)
                        ),
                        recognizedSpeedKmh = null,
                        timestampMs = timestampMs
                    )
                )
            }

            // Emit fresh ~2ms candidate box coordinates BEFORE running async ML Kit OCR
            // so the HUD ADAY / ✓ frame never lags behind moving roadside signs!
            val immediateState = tracker.onFastCandidatesLocated(preOcrDebugList, timestampMs)
            onImmediateCandidates?.invoke(immediateState)

            // Launch parallel ML Kit OCR tasks across the top-2 highest-scoring red-ring candidates
            // so a secondary candidate (e.g. left-side "60" sign) is never starved behind candidate #0.
            val ocrTasks = arrayOfNulls<Task<Text>>(evalLimit)
            val activeTasks = ArrayList<Task<Text>>(evalLimit)
            for (i in 0 until evalLimit) {
                val prepared = prepareInnerCoreBitmap(
                    sourceStrip = argbBitmap,
                    candidate = candidates[i],
                    insetRatio = PRIMARY_INNER_INSET_RATIO,
                    slot = slots[i]
                )
                if (prepared) {
                    val task = recognizer.process(InputImage.fromBitmap(slots[i].bitmap, 0))
                    ocrTasks[i] = task
                    activeTasks.add(task)
                }
            }

            if (activeTasks.isNotEmpty()) {
                try {
                    Tasks.await(
                        Tasks.whenAllComplete(activeTasks),
                        OCR_TIMEOUT_MS,
                        TimeUnit.MILLISECONDS
                    )
                } catch (t: Throwable) {
                    Log.d(TAG, "Paralel ROI OCR zaman aşımı/atlandı: ${t.localizedMessage}")
                }
            }

            val recognizedPerSlot = IntArray(evalLimit)
            val hasRecognized = BooleanArray(evalLimit)
            for (i in 0 until evalLimit) {
                val task = ocrTasks[i]
                if (task != null && task.isSuccessful) {
                    val parsed = parseVisionText(task.result)
                    if (parsed != null) {
                        recognizedPerSlot[i] = parsed
                        hasRecognized[i] = true
                    }
                }
            }

            val supervisorActive = supervisor != null && supervisor.isEnabled

            // Secondary tighter inset fallback on top candidate only when supervisor async multi-pass is OFF
            if (!supervisorActive && !hasRecognized.any { it } && evalLimit > 0 && candidates[0].ringRatio >= 0.50f) {
                val fallbackSpeed = runSingleSlotOcrSync(
                    sourceStrip = argbBitmap,
                    candidate = candidates[0],
                    insetRatio = SECONDARY_INNER_INSET_RATIO,
                    slot = slots[0],
                    recognizer = recognizer
                )
                if (fallbackSpeed != null) {
                    recognizedPerSlot[0] = fallbackSpeed
                    hasRecognized[0] = true
                }
            }

            // When Pass 1 failed and Self-Healing Supervisor is enabled, hand off a small inner candidate
            // patch asynchronously (max 1 concurrent recovery job) without blocking signExecutor or camera FPS.
            if (supervisor != null && supervisorActive && !hasRecognized.any { it } && evalLimit > 0) {
                if (supervisor.canScheduleTsrRecovery()) {
                    val topCand = candidates[0]
                    val topBox = preOcrDebugList[0].normalizedBox
                    val recoveryCrop = cropCandidatePatchForRecovery(
                        sourceStrip = argbBitmap,
                        candidate = topCand,
                        insetRatio = RECOVERY_INNER_INSET_RATIO
                    )
                    if (recoveryCrop != null) {
                        supervisor.submitTsrCandidateRecovery(
                            candidateCropBitmap = recoveryCrop,
                            candidateBox = topBox,
                            ringCircularityScore = topCand.circularityConfidence,
                            timestampMs = timestampMs,
                            onRecoveredSign = { recoveryResult ->
                                val recoveredState = applyAsyncRecoveredSpeed(
                                    speedKmh = recoveryResult.speedKmh,
                                    candidateBox = recoveryResult.candidateBox,
                                    allowInstantConfirm = recoveryResult.allowInstantConfirm,
                                    timestampMs = recoveryResult.timestampMs
                                )
                                onAsyncRecoveredState?.invoke(recoveredState)
                            }
                        )
                    }
                }
            }

            val postOcrDebugList = ArrayList<DetectedSignCandidate>(evalLimit)
            var winningSpeed: Int? = null
            var winningHighConfidence = false

            for (i in 0 until evalLimit) {
                val cand = candidates[i]
                val fullBox = preOcrDebugList[i].normalizedBox
                val recognized = if (hasRecognized[i]) recognizedPerSlot[i] else null

                if (recognized != null) {
                    val srcPixelW = (cand.rightNorm - cand.leftNorm) * argbBitmap.width
                    val srcPixelH = (cand.bottomNorm - cand.topNorm) * argbBitmap.height
                    val rawHighConf = cand.ringRatio >= HIGH_CONF_RING_RATIO &&
                        min(srcPixelW, srcPixelH) >= HIGH_CONF_MIN_SRC_PX
                    val isThisHighConf = if (supervisor != null) {
                        supervisor.evaluatePass1SignSanity(
                            detectedSpeedKmh = recognized,
                            ringCircularityScore = cand.circularityConfidence,
                            rawHighConfidence = rawHighConf
                        )
                    } else {
                        rawHighConf
                    }
                    if (winningSpeed == null || (isThisHighConf && !winningHighConfidence)) {
                        winningSpeed = recognized
                        winningHighConfidence = isThisHighConf
                    }
                }

                postOcrDebugList.add(
                    DetectedSignCandidate(
                        normalizedBox = fullBox,
                        recognizedSpeedKmh = recognized,
                        timestampMs = timestampMs
                    )
                )
            }

            tracker.onFrameEvaluated(
                detectedSpeedKmh = winningSpeed,
                timestampMs = timestampMs,
                isHighConfidence = winningHighConfidence,
                debugCandidates = postOcrDebugList
            )
        } catch (t: Throwable) {
            Log.w(TAG, "TSR kare analizi hatası atlandı", t)
            tracker.currentState(timestampMs)
        } finally {
            for (i in 0 until contours.size) {
                contours[i].release()
            }
            if (argbBitmap !== upperBitmap && !argbBitmap.isRecycled) {
                argbBitmap.recycle()
            }
        }
    }

    /**
     * Excludes extreme borders, lower asphalt, and 100% of detected vehicle bounding boxes
     * (including upper third-brake-light zones and side taillights) so brake lamps never become ADAY.
     */
    private fun applyWideRoadsideAndGantryRoiMask(
        mask: Mat,
        stripRatio: Float,
        vehicleBoxes: List<NormalizedRect>
    ) {
        val topExcludePx = ((MIN_FULL_Y_RATIO / stripRatio) * PROC_HEIGHT)
            .roundToInt()
            .coerceIn(1, PROC_HEIGHT / 5)
        Imgproc.rectangle(
            mask,
            Point(0.0, 0.0),
            Point(PROC_WIDTH.toDouble(), topExcludePx.toDouble()),
            Scalar(0.0),
            -1
        )

        val bottomStartPx = ((MAX_FULL_Y_RATIO / stripRatio) * PROC_HEIGHT)
            .roundToInt()
            .coerceIn(0, PROC_HEIGHT)
        if (bottomStartPx < PROC_HEIGHT) {
            Imgproc.rectangle(
                mask,
                Point(0.0, bottomStartPx.toDouble()),
                Point(PROC_WIDTH.toDouble(), PROC_HEIGHT.toDouble()),
                Scalar(0.0),
                -1
            )
        }

        val sideMarginPx = (PROC_WIDTH * 0.012f).roundToInt().coerceAtLeast(1)
        Imgproc.rectangle(
            mask,
            Point(0.0, 0.0),
            Point(sideMarginPx.toDouble(), PROC_HEIGHT.toDouble()),
            Scalar(0.0),
            -1
        )
        Imgproc.rectangle(
            mask,
            Point((PROC_WIDTH - sideMarginPx).toDouble(), 0.0),
            Point(PROC_WIDTH.toDouble(), PROC_HEIGHT.toDouble()),
            Scalar(0.0),
            -1
        )

        // Mask the FULL bounding box (+ slight safety pad) of every plausible detected vehicle
        // so red brake lights and high-mount stop lamps never trigger false ADAY candidates.
        for (i in 0 until vehicleBoxes.size) {
            val box = vehicleBoxes[i]
            if (!com.adas.assistant.vision.vehicle.VehicleDetector.isPlausibleVehicleBox(box)) continue
            val left = ((box.left - VEHICLE_STOP_LAMP_PAD_X) * PROC_WIDTH)
                .roundToInt()
                .coerceIn(0, PROC_WIDTH - 1)
            val right = ((box.right + VEHICLE_STOP_LAMP_PAD_X) * PROC_WIDTH)
                .roundToInt()
                .coerceIn(left, PROC_WIDTH)
            val top = (((box.top - VEHICLE_STOP_LAMP_PAD_TOP) / stripRatio) * PROC_HEIGHT)
                .roundToInt()
                .coerceIn(0, PROC_HEIGHT - 1)
            val bottom = (((box.bottom + VEHICLE_STOP_LAMP_PAD_BOTTOM) / stripRatio) * PROC_HEIGHT)
                .roundToInt()
                .coerceIn(0, PROC_HEIGHT)
            if (right > left && bottom > top) {
                Imgproc.rectangle(
                    mask,
                    Point(left.toDouble(), top.toDouble()),
                    Point(right.toDouble(), bottom.toDouble()),
                    Scalar(0.0),
                    -1
                )
            }
        }
    }

    private fun findCircularRedRingCandidates(
        contours: List<MatOfPoint>,
        hullIndices: MatOfInt,
        hullPointsMat: MatOfPoint,
        stripRatio: Float
    ): List<SignCandidate> {
        val results = ArrayList<SignCandidate>(4)
        val hullPointList = ArrayList<Point>(32)

        for (i in 0 until contours.size) {
            val contour = contours[i]
            val rect = Imgproc.boundingRect(contour)
            if (rect.width !in MIN_SIGN_SIZE_PX..MAX_SIGN_SIZE_PX ||
                rect.height !in MIN_SIGN_SIZE_PX..MAX_SIGN_SIZE_PX
            ) {
                continue
            }

            // Hard vertical asphalt cutoff: exclude low road construction cones (full-frame y > 0.56)
            val fullBottomNorm = ((rect.y + rect.height).toFloat() / PROC_HEIGHT.toFloat()) * stripRatio
            if (fullBottomNorm > MAX_FULL_Y_RATIO + 0.005f) continue

            val aspect = rect.width.toFloat() / rect.height.toFloat()
            if (aspect !in 0.70f..1.35f) continue

            val pts = contour.toArray()
            if (pts.size < 4) continue

            Imgproc.convexHull(contour, hullIndices, false)
            val idxArr = hullIndices.toArray()
            if (idxArr.size < 4) continue

            hullPointList.clear()
            for (k in idxArr.indices) {
                val ptIdx = idxArr[k]
                if (ptIdx in pts.indices) {
                    hullPointList.add(pts[ptIdx])
                }
            }
            if (hullPointList.size < 4) continue
            hullPointsMat.fromList(hullPointList)

            val hullArea = Imgproc.contourArea(hullPointsMat)
            if (hullArea < MIN_HULL_AREA) continue

            val rectArea = (rect.width * rect.height).toDouble()
            val hullExtent = hullArea / rectArea
            if (hullExtent !in 0.44..0.95) continue

            val cx = rect.x + rect.width * 0.5f
            val cy = rect.y + rect.height * 0.5f
            val rx = rect.width * 0.5f
            val ry = rect.height * 0.5f

            // 1. All 4 cardinal perimeter sides (Top, Bottom, Left, Right) MUST contain red ring pixels.
            // Eliminates vertical red-white striped road cones (white middle breaks left/right sides).
            val bandW = max(1, (rect.width * 0.25f).roundToInt())
            val bandH = max(1, (rect.height * 0.25f).roundToInt())
            val midMarginX = (rect.width * 0.20f).roundToInt()
            val midMarginY = (rect.height * 0.20f).roundToInt()
            val hasTopSideRed = hasRedInBox(
                rect.x + midMarginX,
                rect.y,
                rect.x + rect.width - 1 - midMarginX,
                rect.y + bandH - 1
            )
            val hasBottomSideRed = hasRedInBox(
                rect.x + midMarginX,
                rect.y + rect.height - bandH,
                rect.x + rect.width - 1 - midMarginX,
                rect.y + rect.height - 1
            )
            val hasLeftSideRed = hasRedInBox(
                rect.x,
                rect.y + midMarginY,
                rect.x + bandW - 1,
                rect.y + rect.height - 1 - midMarginY
            )
            val hasRightSideRed = hasRedInBox(
                rect.x + rect.width - bandW,
                rect.y + midMarginY,
                rect.x + rect.width - 1,
                rect.y + rect.height - 1 - midMarginY
            )
            if (!hasTopSideRed || !hasBottomSideRed || !hasLeftSideRed || !hasRightSideRed) {
                continue
            }

            // 2. Angular ring sampling + 4-quadrant ring presence + ring red-excess measurement
            var ringRedHits = 0
            var rightArcHits = 0
            var bottomArcHits = 0
            var leftArcHits = 0
            var topArcHits = 0
            var ringRedExcessSum = 0
            var ringRedExcessSamples = 0

            for (step in 0 until RING_SAMPLE_POINTS) {
                val angle = (2.0 * Math.PI * step) / RING_SAMPLE_POINTS
                val cosA = cos(angle).toFloat()
                val sinA = sin(angle).toFloat()
                val sx1 = (cx + cosA * rx * 0.88f).roundToInt().coerceIn(0, PROC_WIDTH - 1)
                val sy1 = (cy + sinA * ry * 0.88f).roundToInt().coerceIn(0, PROC_HEIGHT - 1)
                val sx2 = (cx + cosA * rx * 0.72f).roundToInt().coerceIn(0, PROC_WIDTH - 1)
                val sy2 = (cy + sinA * ry * 0.72f).roundToInt().coerceIn(0, PROC_HEIGHT - 1)
                val hit1 = hasRedNeighbor(sx1, sy1)
                val hit2 = !hit1 && hasRedNeighbor(sx2, sy2)
                if (hit1 || hit2) {
                    ringRedHits++
                    when (step) {
                        15, 0, 1 -> rightArcHits++
                        3, 4, 5 -> bottomArcHits++
                        7, 8, 9 -> leftArcHits++
                        11, 12, 13 -> topArcHits++
                    }
                    val rxSample = if (hit1) sx1 else sx2
                    val rySample = if (hit1) sy1 else sy2
                    ringRedExcessSum += maxNeighborRedExcess(rxSample, rySample)
                    ringRedExcessSamples++
                }
            }
            if (rightArcHits == 0 || bottomArcHits == 0 || leftArcHits == 0 || topArcHits == 0) {
                continue
            }

            val isSmallDistantSign = rect.width <= 10 || rect.height <= 10
            val minRequiredRingRatio = if (isSmallDistantSign) MIN_RING_RED_RATIO_SMALL else MIN_RING_RED_RATIO
            val ringRatio = ringRedHits.toFloat() / RING_SAMPLE_POINTS.toFloat()
            if (ringRatio < minRequiredRingRatio) continue

            // 3. Anti-taper check: traffic cones narrow toward the top whereas circular signs stay symmetric
            if (rect.width >= 9 && rect.height >= 9) {
                val thirdH = max(2, rect.height / 3)
                val topSpan = horizontalRedSpanInRows(rect.x, rect.x + rect.width - 1, rect.y, rect.y + thirdH - 1)
                val bottomSpan = horizontalRedSpanInRows(
                    rect.x,
                    rect.x + rect.width - 1,
                    rect.y + rect.height - thirdH,
                    rect.y + rect.height - 1
                )
                if (topSpan <= 0 || bottomSpan <= 0 ||
                    topSpan < bottomSpan * 0.46f ||
                    bottomSpan < topSpan * 0.46f
                ) {
                    continue
                }
            }

            // 4. Center core MUST be distinct from the red ring (white physical background or dark LED background)
            val coreHalfW = max(1, (rect.width * 0.21f).roundToInt())
            val coreHalfH = max(1, (rect.height * 0.21f).roundToInt())
            val coreLeft = (cx.roundToInt() - coreHalfW).coerceIn(0, PROC_WIDTH - 1)
            val coreRight = (cx.roundToInt() + coreHalfW).coerceIn(coreLeft, PROC_WIDTH - 1)
            val coreTop = (cy.roundToInt() - coreHalfH).coerceIn(0, PROC_HEIGHT - 1)
            val coreBottom = (cy.roundToInt() + coreHalfH).coerceIn(coreTop, PROC_HEIGHT - 1)

            var corePixels = 0
            var coreRedPixels = 0
            var coreRedExcessSum = 0
            var sumV = 0
            var minV = 255
            var maxV = 0
            for (py in coreTop..coreBottom) {
                val rowOff = py * PROC_WIDTH
                for (px in coreLeft..coreRight) {
                    corePixels++
                    if (redMaskBytes[rowOff + px] != 0.toByte()) {
                        coreRedPixels++
                    }
                    coreRedExcessSum += redExcessBytes[rowOff + px].toInt() and 0xFF
                    val v = vChannelBytes[rowOff + px].toInt() and 0xFF
                    sumV += v
                    if (v < minV) minV = v
                    if (v > maxV) maxV = v
                }
            }
            if (corePixels <= 0) continue

            val maxAllowedCoreRed = if (isSmallDistantSign) MAX_CORE_RED_RATIO_SMALL else MAX_CORE_RED_RATIO
            val innerRedRatio = coreRedPixels.toFloat() / corePixels.toFloat()
            if (innerRedRatio > maxAllowedCoreRed) continue

            val ringMeanRedExcess = if (ringRedExcessSamples > 0) {
                ringRedExcessSum.toFloat() / ringRedExcessSamples.toFloat()
            } else {
                20f
            }
            val coreMeanRedExcess = coreRedExcessSum.toFloat() / corePixels.toFloat()
            if (!isSmallDistantSign && coreMeanRedExcess > max(8f, ringMeanRedExcess * 0.50f)) {
                continue
            }

            val meanV = sumV / corePixels
            val vContrast = maxV - minV
            val isPhysicalSign = meanV >= 42 && maxV >= 54 && (vContrast >= 8 || isSmallDistantSign)
            val isDarkLedSign = meanV < 130 && maxV >= 58 && (vContrast >= 16 || isSmallDistantSign)
            if (!isPhysicalSign && !isDarkLedSign) continue

            val aspectSymmetry = (1.0f - abs(1.0f - aspect) * 0.85f).coerceIn(0.55f, 1.0f)
            val circularityFactor = (1.0f - abs(0.785f - hullExtent.toFloat())).coerceIn(0.45f, 1.0f)
            val cleanCoreFactor = (1.0f - innerRedRatio).coerceIn(0.5f, 1.0f)
            val circularityConfidence = (
                ringRatio * 0.55f + (circularityFactor * aspectSymmetry * cleanCoreFactor) * 0.45f
                ).coerceIn(0f, 1f)
            val score = ringRatio * circularityFactor * aspectSymmetry * cleanCoreFactor *
                sqrt(rectArea).toFloat() * (28f + vContrast.toFloat())

            results.add(
                SignCandidate(
                    leftNorm = (rect.x.toFloat() / PROC_WIDTH.toFloat()).coerceIn(0f, 1f),
                    topNorm = (rect.y.toFloat() / PROC_HEIGHT.toFloat()).coerceIn(0f, 1f),
                    rightNorm = ((rect.x + rect.width).toFloat() / PROC_WIDTH.toFloat()).coerceIn(0f, 1f),
                    bottomNorm = ((rect.y + rect.height).toFloat() / PROC_HEIGHT.toFloat()).coerceIn(0f, 1f),
                    ringRatio = ringRatio,
                    circularityConfidence = circularityConfidence,
                    score = score
                )
            )
        }

        results.sortByDescending { it.score }
        return results
    }

    private fun hasRedInBox(x0Raw: Int, y0Raw: Int, x1Raw: Int, y1Raw: Int): Boolean {
        val x0 = x0Raw.coerceIn(0, PROC_WIDTH - 1)
        val x1 = x1Raw.coerceIn(x0, PROC_WIDTH - 1)
        val y0 = y0Raw.coerceIn(0, PROC_HEIGHT - 1)
        val y1 = y1Raw.coerceIn(y0, PROC_HEIGHT - 1)
        for (y in y0..y1) {
            val off = y * PROC_WIDTH
            for (x in x0..x1) {
                if (redMaskBytes[off + x] != 0.toByte()) return true
            }
        }
        return false
    }

    private fun horizontalRedSpanInRows(x0Raw: Int, x1Raw: Int, y0Raw: Int, y1Raw: Int): Int {
        val x0 = x0Raw.coerceIn(0, PROC_WIDTH - 1)
        val x1 = x1Raw.coerceIn(x0, PROC_WIDTH - 1)
        val y0 = y0Raw.coerceIn(0, PROC_HEIGHT - 1)
        val y1 = y1Raw.coerceIn(y0, PROC_HEIGHT - 1)
        var minX = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE
        for (y in y0..y1) {
            val off = y * PROC_WIDTH
            for (x in x0..x1) {
                if (redMaskBytes[off + x] != 0.toByte()) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                }
            }
        }
        return if (maxX >= minX) (maxX - minX + 1) else 0
    }

    private fun maxNeighborRedExcess(cx: Int, cy: Int): Int {
        val y0 = (cy - 1).coerceAtLeast(0)
        val y1 = (cy + 1).coerceAtMost(PROC_HEIGHT - 1)
        val x0 = (cx - 1).coerceAtLeast(0)
        val x1 = (cx + 1).coerceAtMost(PROC_WIDTH - 1)
        var best = 0
        for (y in y0..y1) {
            val off = y * PROC_WIDTH
            for (x in x0..x1) {
                val v = redExcessBytes[off + x].toInt() and 0xFF
                if (v > best) best = v
            }
        }
        return best
    }

    private fun hasRedNeighbor(cx: Int, cy: Int): Boolean {
        val y0 = (cy - 1).coerceAtLeast(0)
        val y1 = (cy + 1).coerceAtMost(PROC_HEIGHT - 1)
        val x0 = (cx - 1).coerceAtLeast(0)
        val x1 = (cx + 1).coerceAtMost(PROC_WIDTH - 1)
        for (y in y0..y1) {
            val off = y * PROC_WIDTH
            for (x in x0..x1) {
                if (redMaskBytes[off + x] != 0.toByte()) return true
            }
        }
        return false
    }

    /**
     * Crops 12% inside the red border directly in raw Bitmap coordinates, upscales >= 3x into
     * a dedicated 168x168 [OcrSlot], removes corner red-ring remnants, and applies unsharp
     * sharpening + integral-image local adaptive contrast before parallel ML Kit OCR.
     */
    private fun prepareInnerCoreBitmap(
        sourceStrip: Bitmap,
        candidate: SignCandidate,
        insetRatio: Float,
        slot: OcrSlot
    ): Boolean {
        val bmpW = sourceStrip.width
        val bmpH = sourceStrip.height

        val outerLeft = candidate.leftNorm * bmpW
        val outerTop = candidate.topNorm * bmpH
        val outerRight = candidate.rightNorm * bmpW
        val outerBottom = candidate.bottomNorm * bmpH
        val outerW = outerRight - outerLeft
        val outerH = outerBottom - outerTop
        if (outerW < 6f || outerH < 6f) return false

        val insetX = outerW * insetRatio
        val insetY = outerH * insetRatio

        val leftPx = (outerLeft + insetX).roundToInt().coerceIn(0, bmpW - 4)
        val topPx = (outerTop + insetY).roundToInt().coerceIn(0, bmpH - 4)
        val rightPx = (outerRight - insetX).roundToInt().coerceIn(leftPx + 4, bmpW)
        val bottomPx = (outerBottom - insetY).roundToInt().coerceIn(topPx + 4, bmpH)

        if (rightPx - leftPx < 4 || bottomPx - topPx < 4) return false

        slot.srcCoreRect.set(leftPx, topPx, rightPx, bottomPx)
        slot.canvas.drawColor(Color.WHITE)
        slot.canvas.drawBitmap(sourceStrip, slot.srcCoreRect, dstCoreRect, ocrPaint)

        enhanceSharpenAndAdaptiveContrast(slot)
        return true
    }

    private fun cropCandidatePatchForRecovery(
        sourceStrip: Bitmap,
        candidate: SignCandidate,
        insetRatio: Float
    ): Bitmap? {
        if (sourceStrip.isRecycled) return null
        val bmpW = sourceStrip.width
        val bmpH = sourceStrip.height
        val outerLeft = candidate.leftNorm * bmpW
        val outerTop = candidate.topNorm * bmpH
        val outerRight = candidate.rightNorm * bmpW
        val outerBottom = candidate.bottomNorm * bmpH
        val outerW = outerRight - outerLeft
        val outerH = outerBottom - outerTop
        if (outerW < 6f || outerH < 6f) return null

        val insetX = outerW * insetRatio
        val insetY = outerH * insetRatio
        val leftPx = (outerLeft + insetX).roundToInt().coerceIn(0, bmpW - 4)
        val topPx = (outerTop + insetY).roundToInt().coerceIn(0, bmpH - 4)
        val rightPx = (outerRight - insetX).roundToInt().coerceIn(leftPx + 4, bmpW)
        val bottomPx = (outerBottom - insetY).roundToInt().coerceIn(topPx + 4, bmpH)
        val cropW = rightPx - leftPx
        val cropH = bottomPx - topPx
        if (cropW < 4 || cropH < 4) return null

        return try {
            val out = Bitmap.createBitmap(cropW, cropH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            canvas.drawBitmap(
                sourceStrip,
                Rect(leftPx, topPx, rightPx, bottomPx),
                Rect(0, 0, cropW, cropH),
                null
            )
            out
        } catch (_: Throwable) {
            null
        }
    }

    private fun runSingleSlotOcrSync(
        sourceStrip: Bitmap,
        candidate: SignCandidate,
        insetRatio: Float,
        slot: OcrSlot,
        recognizer: TextRecognizer
    ): Int? {
        if (!prepareInnerCoreBitmap(sourceStrip, candidate, insetRatio, slot)) return null
        return try {
            val image = InputImage.fromBitmap(slot.bitmap, 0)
            val visionText = Tasks.await(recognizer.process(image), OCR_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            parseVisionText(visionText)
        } catch (t: Throwable) {
            Log.d(TAG, "Yedek ROI OCR okuma atlandı: ${t.localizedMessage}")
            null
        }
    }

    private fun parseVisionText(visionText: Text?): Int? {
        if (visionText == null) return null
        val tokens = ArrayList<SignTextToken>(4)
        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                val box = line.boundingBox
                val cxNorm = if (box != null) {
                    (box.exactCenterX() / OCR_CROP_SIZE.toFloat()).coerceIn(0f, 1f)
                } else {
                    0.5f
                }
                val cyNorm = if (box != null) {
                    (box.exactCenterY() / OCR_CROP_SIZE.toFloat()).coerceIn(0f, 1f)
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
        return SpeedSignTracker.parseSpeedLimitFromTokens(tokens)
    }

    private fun enhanceSharpenAndAdaptiveContrast(slot: OcrSlot) {
        val cropBmp = slot.bitmap
        val ocrPixels = slot.ocrPixels
        val lumaHistogram = slot.lumaHistogram
        val coreRedCornerFlag = slot.coreRedCornerFlag
        val coreLumaBuffer = slot.coreLumaBuffer
        val integralLuma = slot.integralLuma

        cropBmp.getPixels(ocrPixels, 0, OCR_CROP_SIZE, 0, 0, OCR_CROP_SIZE, OCR_CROP_SIZE)
        lumaHistogram.fill(0)

        val start = OCR_QUIET_MARGIN_PX
        val end = OCR_CROP_SIZE - OCR_QUIET_MARGIN_PX
        val coreSize = OCR_INNER_SIZE
        val outerRingMargin = (coreSize * 0.14f).roundToInt()

        var borderLumaSum = 0
        var borderCount = 0
        var idx = 0

        for (cy in 0 until coreSize) {
            val y = start + cy
            val rowOff = y * OCR_CROP_SIZE
            val isNearTopBottom = cy < outerRingMargin || cy >= coreSize - outerRingMargin
            val isThinPerimeter = cy < 3 || cy >= coreSize - 3

            for (cx in 0 until coreSize) {
                val x = start + cx
                val argb = ocrPixels[rowOff + x]
                val r = (argb shr 16) and 0xFF
                val g = (argb shr 8) and 0xFF
                val b = argb and 0xFF
                val luma = ((77 * r + 150 * g + 29 * b) shr 8).coerceIn(0, 255)

                val isNearEdge = isNearTopBottom || cx < outerRingMargin || cx >= coreSize - outerRingMargin
                val redExcess = r - max(g, b)
                val isRedCornerArc = isNearEdge && redExcess >= 20

                coreRedCornerFlag[idx] = isRedCornerArc
                coreLumaBuffer[idx] = luma
                if (!isRedCornerArc) {
                    lumaHistogram[luma]++
                    if (isThinPerimeter || cx < 3 || cx >= coreSize - 3) {
                        borderLumaSum += luma
                        borderCount++
                    }
                }
                idx++
            }
        }

        val validSamples = lumaHistogram.sum()
        if (validSamples <= 16) return

        val p08 = percentileFromHistogram(lumaHistogram, validSamples, 0.08f)
        val p50 = percentileFromHistogram(lumaHistogram, validSamples, 0.50f)
        val p92 = percentileFromHistogram(lumaHistogram, validSamples, 0.92f)
        val borderMean = if (borderCount > 0) borderLumaSum / borderCount else p50
        val midRange = (p08 + p92) / 2

        val isDarkLedBackground = borderMean < 115 && p50 < midRange && p50 < 122

        lumaHistogram.fill(0)
        val totalPixels = coreSize * coreSize
        for (i in 0 until totalPixels) {
            if (coreRedCornerFlag[i]) {
                coreLumaBuffer[i] = 245
            } else if (isDarkLedBackground) {
                coreLumaBuffer[i] = 255 - coreLumaBuffer[i]
            }
            lumaHistogram[coreLumaBuffer[i]]++
        }

        val low = percentileFromHistogram(lumaHistogram, totalPixels, 0.06f)
        val high = percentileFromHistogram(lumaHistogram, totalPixels, 0.82f)
        val span = (high - low).coerceAtLeast(14)

        // Build 2D integral image over coreLumaBuffer for O(1) unsharp mask + local adaptive contrast
        val stride = coreSize + 1
        integralLuma.fill(0)
        for (cy in 0 until coreSize) {
            var rowSum = 0
            val srcOff = cy * coreSize
            val dstOff = (cy + 1) * stride
            val prevOff = cy * stride
            for (cx in 0 until coreSize) {
                rowSum += coreLumaBuffer[srcOff + cx]
                integralLuma[dstOff + cx + 1] = integralLuma[prevOff + cx + 1] + rowSum
            }
        }

        fun boxMean(cx: Int, cy: Int, radius: Int): Int {
            val x0 = (cx - radius).coerceAtLeast(0)
            val y0 = (cy - radius).coerceAtLeast(0)
            val x1 = (cx + radius + 1).coerceAtMost(coreSize)
            val y1 = (cy + radius + 1).coerceAtMost(coreSize)
            val count = (x1 - x0) * (y1 - y0)
            if (count <= 0) return 255
            val sum = integralLuma[y1 * stride + x1] -
                integralLuma[y0 * stride + x1] -
                integralLuma[y1 * stride + x0] +
                integralLuma[y0 * stride + x0]
            return sum / count
        }

        val adaptiveBias = max(7, span / 6)

        for (cy in 0 until coreSize) {
            val outRowOff = (start + cy) * OCR_CROP_SIZE
            val inRowOff = cy * coreSize
            for (cx in 0 until coreSize) {
                val pIdx = inRowOff + cx
                if (coreRedCornerFlag[pIdx]) {
                    ocrPixels[outRowOff + start + cx] = (0xFF shl 24) or 0xFFFFFF
                    continue
                }

                val raw = coreLumaBuffer[pIdx]
                val neighbor3 = boxMean(cx, cy, 1)
                val sharpened = (raw + ((raw - neighbor3) * 3) / 4).coerceIn(0, 255)
                val localBg = boxMean(cx, cy, 11)

                val globalStretched = (((sharpened - low) * 255) / span).coerceIn(0, 255)
                val isLocallyDarkInk = sharpened <= (localBg - adaptiveBias)

                val crisp = when {
                    isLocallyDarkInk && globalStretched < 165 -> (globalStretched / 2).coerceIn(0, 48)
                    globalStretched >= 194 && !isLocallyDarkInk -> 255
                    globalStretched <= 52 -> (globalStretched * 2) / 3
                    else -> globalStretched
                }
                ocrPixels[outRowOff + start + cx] = (0xFF shl 24) or (crisp shl 16) or (crisp shl 8) or crisp
            }
        }

        cropBmp.setPixels(ocrPixels, 0, OCR_CROP_SIZE, 0, 0, OCR_CROP_SIZE, OCR_CROP_SIZE)
    }

    private fun percentileFromHistogram(hist: IntArray, total: Int, fraction: Float): Int {
        val target = (total * fraction).roundToInt().coerceIn(1, total)
        var cumulative = 0
        for (value in 0..255) {
            cumulative += hist[value]
            if (cumulative >= target) return value
        }
        return 255
    }

    fun close() {
        try {
            textRecognizer?.close()
        } catch (_: Throwable) {
            // Ignore shutdown errors
        }
        textRecognizer = null

        srcRgbaMat?.release()
        resizedRgbaMat?.release()
        rgbMat?.release()
        hsvMat?.release()
        rChannelMat?.release()
        gChannelMat?.release()
        bChannelMat?.release()
        maxGbMat?.release()
        redExcessMat?.release()
        redDomMaskMat?.release()
        redLowMat?.release()
        redHighMat?.release()
        redMaskMat?.release()
        vChannelMat?.release()
        hierarchyMat?.release()
        morphKernel?.release()
        hullIndicesMat?.release()
        hullPointsMat?.release()

        srcRgbaMat = null
        resizedRgbaMat = null
        rgbMat = null
        hsvMat = null
        rChannelMat = null
        gChannelMat = null
        bChannelMat = null
        maxGbMat = null
        redExcessMat = null
        redDomMaskMat = null
        redLowMat = null
        redHighMat = null
        redMaskMat = null
        vChannelMat = null
        hierarchyMat = null
        morphKernel = null
        hullIndicesMat = null
        hullPointsMat = null

        ocrSlots?.forEach { it.release() }
        ocrSlots = null
        isReady = false
    }

    private data class SignCandidate(
        val leftNorm: Float,
        val topNorm: Float,
        val rightNorm: Float,
        val bottomNorm: Float,
        val ringRatio: Float,
        val circularityConfidence: Float,
        val score: Float
    )

    companion object {
        private const val TAG = "SpeedSignDetector"

        private const val PROC_WIDTH = 520
        private const val PROC_HEIGHT = 192

        private const val OCR_CROP_SIZE = 168
        private const val OCR_QUIET_MARGIN_PX = 16
        private const val OCR_INNER_SIZE = OCR_CROP_SIZE - OCR_QUIET_MARGIN_PX * 2 // 136x136 (>= 3x upscale)
        private const val PRIMARY_INNER_INSET_RATIO = 0.12f
        private const val SECONDARY_INNER_INSET_RATIO = 0.16f
        private const val RECOVERY_INNER_INSET_RATIO = 0.135f

        private const val OCR_TIMEOUT_MS = 340L
        private const val MAX_OCR_CANDIDATES_PER_SCAN = 2

        private const val MIN_FULL_Y_RATIO = 0.02f
        private const val MAX_FULL_Y_RATIO = 0.56f

        private const val VEHICLE_STOP_LAMP_PAD_X = 0.015f
        private const val VEHICLE_STOP_LAMP_PAD_TOP = 0.010f
        private const val VEHICLE_STOP_LAMP_PAD_BOTTOM = 0.015f

        private const val MIN_SIGN_SIZE_PX = 6
        private const val MAX_SIGN_SIZE_PX = 178
        private const val MIN_HULL_AREA = 20.0
        private const val RING_SAMPLE_POINTS = 16
        private const val MIN_RING_RED_RATIO = 0.44f
        private const val MIN_RING_RED_RATIO_SMALL = 0.38f
        private const val MAX_CORE_RED_RATIO = 0.24f
        private const val MAX_CORE_RED_RATIO_SMALL = 0.34f

        private const val HIGH_CONF_RING_RATIO = 0.52f
        private const val HIGH_CONF_MIN_SRC_PX = 18f
    }
}
