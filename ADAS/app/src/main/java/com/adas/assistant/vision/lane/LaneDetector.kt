package com.adas.assistant.vision.lane

import android.graphics.Bitmap
import com.adas.assistant.core.model.LaneState
import com.adas.assistant.core.model.LaneThresholdProfile
import com.adas.assistant.core.model.NormalizedRect
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * High-FPS OpenCV + Kotlin lane detector running on a downscaled 320x180 ROI ([62% .. 88%] height):
 * 1. Masks detected vehicle bodies (preserving bottom 8% tire-road zone and zero side padding).
 * 2. Scans left and right trapezoidal halves independently per row with adaptive MAD contrast
 *    thresholds to detect symmetric double-edge bright-over-asphalt ridges (wet/dashed right lines
 *    included) while rejecting one-sided curb/shadow edges and wide glare runs.
 * 3. Feeds extracted centroid [RidgePoint]s into [LaneGeometryAnalyzer] for RANSAC + IRLS fitting,
 *    innermost ego-lane lock, time-based EMA/hold, debounced LDW, and ahead-vehicle cutoff memory.
 */
class LaneDetector(
    private val geometryAnalyzer: LaneGeometryAnalyzer = LaneGeometryAnalyzer()
) {
    var isInitialized: Boolean = false
        private set

    var statusMessage: String? = null
        private set

    @Volatile
    var thresholdProfile: LaneThresholdProfile = LaneThresholdProfile.STANDART
        private set

    @Volatile
    var lastRoiMeanLuma: Int = 128
        private set

    private var srcRgbaMat: Mat? = null
    private var resizedMat: Mat? = null
    private var roiRgbMat: Mat? = null
    private var grayMat: Mat? = null
    private var redChannelMat: Mat? = null
    private var blueChannelMat: Mat? = null
    private var yellowBoostMat: Mat? = null
    private var enhancedGrayMat: Mat? = null
    private var blurMat: Mat? = null
    private var horizonRgbMat: Mat? = null

    private val horizonRgbBytes = ByteArray(HORIZON_PROBE_WIDTH * HORIZON_PROBE_HEIGHT * 3)
    private val roiRgbBytes = ByteArray(PROC_WIDTH * ROI_HEIGHT * 3)
    private val enhancedBytes = ByteArray(PROC_WIDTH * ROI_HEIGHT)
    private val vehicleMask = ByteArray(PROC_WIDTH * ROI_HEIGHT)
    private val rowPrefix = IntArray(PROC_WIDTH + 1)
    private val rowStrength = IntArray(PROC_WIDTH)
    private val ridgePoints = ArrayList<RidgePoint>(1024)
    private var smoothedHorizonRatio: Float = DEFAULT_HORIZON_TOP_RATIO

    init {
        initializeOpenCv()
    }

    private fun initializeOpenCv() {
        try {
            val loaded = OpenCVLoader.initLocal()
            isInitialized = loaded
            statusMessage = if (loaded) null else "OpenCV başlatılamadı"
            if (loaded) {
                allocateScratchMats()
            }
        } catch (t: Throwable) {
            isInitialized = false
            statusMessage = "OpenCV yükleme hatası: ${t.localizedMessage ?: "Bilinmeyen"}"
        }
    }

    private fun allocateScratchMats() {
        srcRgbaMat = Mat()
        resizedMat = Mat()
        roiRgbMat = Mat()
        grayMat = Mat()
        redChannelMat = Mat()
        blueChannelMat = Mat()
        yellowBoostMat = Mat()
        enhancedGrayMat = Mat()
        blurMat = Mat()
        horizonRgbMat = Mat()
    }

    fun detectLanes(
        bitmap: Bitmap,
        vehicleBoxes: List<NormalizedRect> = emptyList(),
        timestampMs: Long = System.currentTimeMillis()
    ): LaneState {
        if (!isInitialized || bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return LaneState()
        }

        val src = srcRgbaMat ?: return LaneState()
        val resized = resizedMat ?: return LaneState()
        val roiRgb = roiRgbMat ?: return LaneState()
        val gray = grayMat ?: return LaneState()
        val redCh = redChannelMat ?: return LaneState()
        val blueCh = blueChannelMat ?: return LaneState()
        val yellowBoost = yellowBoostMat ?: return LaneState()
        val enhanced = enhancedGrayMat ?: return LaneState()
        val blur = blurMat ?: return LaneState()
        val horizonRgb = horizonRgbMat ?: return LaneState()

        val argbBitmap = if (bitmap.config == Bitmap.Config.ARGB_8888) {
            bitmap
        } else {
            try {
                bitmap.copy(Bitmap.Config.ARGB_8888, false)
            } catch (_: Throwable) {
                null
            } ?: return LaneState()
        }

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

            val dynamicHorizonRatio = estimateDynamicHorizonRatio(resized, horizonRgb, vehicleBoxes)

            val roiRect = Rect(0, ROI_TOP_Y, PROC_WIDTH, ROI_HEIGHT)
            val roiSubmat = resized.submat(roiRect)

            try {
                Imgproc.cvtColor(roiSubmat, roiRgb, Imgproc.COLOR_RGBA2RGB)
                Imgproc.cvtColor(roiRgb, gray, Imgproc.COLOR_RGB2GRAY)

                Core.extractChannel(roiRgb, redCh, 0)
                Core.extractChannel(roiRgb, blueCh, 2)
                Core.subtract(redCh, blueCh, yellowBoost)
                Core.addWeighted(gray, 1.0, yellowBoost, 0.45, 0.0, enhanced)

                Imgproc.GaussianBlur(enhanced, blur, Size(3.0, 3.0), 0.0)

                roiRgb.get(0, 0, roiRgbBytes)
                blur.get(0, 0, enhancedBytes)

                buildVehicleMask(vehicleBoxes)
                extractRidgePoints(dynamicHorizonRatio)

                geometryAnalyzer.update(
                    points = ridgePoints,
                    vehicleBoxes = vehicleBoxes,
                    frameWidth = PROC_WIDTH.toFloat(),
                    frameHeight = PROC_HEIGHT.toFloat(),
                    timestampMs = timestampMs,
                    dynamicHorizonRatio = dynamicHorizonRatio
                )
            } finally {
                roiSubmat.release()
            }
        } finally {
            if (argbBitmap !== bitmap && !argbBitmap.isRecycled) {
                argbBitmap.recycle()
            }
        }
    }

    /**
     * Marks strictly the upper 92% interior of detected vehicle boxes in [vehicleMask]
     * without outward horizontal padding so adjacent painted lane markings remain visible.
     */
    private fun buildVehicleMask(vehicleBoxes: List<NormalizedRect>) {
        vehicleMask.fill(0)
        if (vehicleBoxes.isEmpty()) return

        for (i in 0 until vehicleBoxes.size) {
            val box = vehicleBoxes[i]
            val left = floor((box.left * PROC_WIDTH).toDouble()).toInt().coerceIn(0, PROC_WIDTH)
            val right = ceil((box.right * PROC_WIDTH).toDouble()).toInt().coerceIn(0, PROC_WIDTH)
            if (right <= left) continue

            val trimmedBottom = box.bottom - box.height * VEHICLE_BOTTOM_KEEP_RATIO
            val topFull = (box.top * PROC_HEIGHT).roundToInt() - ROI_TOP_Y
            val bottomFull = (trimmedBottom * PROC_HEIGHT).roundToInt() - ROI_TOP_Y
            if (bottomFull <= 0 || topFull >= ROI_HEIGHT) continue

            val top = topFull.coerceIn(0, ROI_HEIGHT - 1)
            val bottom = bottomFull.coerceIn(0, ROI_HEIGHT)
            if (bottom <= top) continue

            for (row in top until bottom) {
                val rowOff = row * PROC_WIDTH
                for (col in left until right) {
                    vehicleMask[rowOff + col] = 1
                }
            }
        }
    }

    /**
     * Dynamically locates where bright overcast/blue sky ends when the camera points slightly upward,
     * pushing the lane scan ceiling safely below the sky-road horizon.
     */
    private fun estimateDynamicHorizonRatio(
        resizedRgba: Mat,
        horizonRgb: Mat,
        vehicleBoxes: List<NormalizedRect>
    ): Float {
        val probeRect = Rect(
            HORIZON_PROBE_LEFT_X,
            HORIZON_PROBE_TOP_Y,
            HORIZON_PROBE_WIDTH,
            HORIZON_PROBE_HEIGHT
        )
        val probeSub = resizedRgba.submat(probeRect)
        val rawTargetRatio = try {
            Imgproc.cvtColor(probeSub, horizonRgb, Imgproc.COLOR_RGBA2RGB)
            horizonRgb.get(0, 0, horizonRgbBytes)

            var upperSkySum = 0f
            var upperRows = 0
            var lowestSkyFullY = -1
            var nonSkyStreak = 0

            for (py in 0 until HORIZON_PROBE_HEIGHT) {
                val fullY = HORIZON_PROBE_TOP_Y + py
                val fullYNorm = fullY.toFloat() / PROC_HEIGHT.toFloat()
                val rowByteOff = py * HORIZON_PROBE_WIDTH * 3

                var validCols = 0
                var skyCols = 0
                var lumaSum = 0

                for (px in 0 until HORIZON_PROBE_WIDTH step 2) {
                    val fullXNorm = (HORIZON_PROBE_LEFT_X + px).toFloat() / PROC_WIDTH.toFloat()
                    var insideVehicle = false
                    for (vi in 0 until vehicleBoxes.size) {
                        val b = vehicleBoxes[vi]
                        if (fullXNorm in b.left..b.right && fullYNorm in b.top..b.bottom) {
                            insideVehicle = true
                            break
                        }
                    }
                    if (insideVehicle) continue

                    val idx = rowByteOff + px * 3
                    val r = horizonRgbBytes[idx].toInt() and 0xFF
                    val g = horizonRgbBytes[idx + 1].toInt() and 0xFF
                    val b = horizonRgbBytes[idx + 2].toInt() and 0xFF

                    validCols++
                    val luma = (r + g + b) / 3
                    lumaSum += luma
                    if (isSkyLikeRgb(r, g, b, luma)) {
                        skyCols++
                    }
                }

                if (validCols < 16) continue
                val skyRatio = skyCols.toFloat() / validCols.toFloat()
                val meanLuma = lumaSum / validCols

                if (fullY <= 92) {
                    upperSkySum += skyRatio
                    upperRows++
                }

                val isSkyRow = skyRatio >= 0.28f || (skyRatio >= 0.18f && meanLuma >= 170)
                if (isSkyRow && nonSkyStreak <= 3) {
                    lowestSkyFullY = fullY
                    nonSkyStreak = 0
                } else if (lowestSkyFullY >= 0) {
                    nonSkyStreak++
                }
            }

            val avgUpperSky = if (upperRows > 0) upperSkySum / upperRows.toFloat() else 0f
            if (avgUpperSky >= 0.20f && lowestSkyFullY >= 104) {
                ((lowestSkyFullY + 5).toFloat() / PROC_HEIGHT.toFloat())
                    .coerceIn(DEFAULT_HORIZON_TOP_RATIO, MAX_DYNAMIC_HORIZON_RATIO)
            } else {
                DEFAULT_HORIZON_TOP_RATIO
            }
        } finally {
            probeSub.release()
        }

        val alpha = if (rawTargetRatio > smoothedHorizonRatio) 0.60f else 0.20f
        smoothedHorizonRatio = (smoothedHorizonRatio + (rawTargetRatio - smoothedHorizonRatio) * alpha)
            .coerceIn(DEFAULT_HORIZON_TOP_RATIO, MAX_DYNAMIC_HORIZON_RATIO)
        return smoothedHorizonRatio
    }

    private fun extractRidgePoints(dynamicHorizonRatio: Float) {
        ridgePoints.clear()
        val profile = thresholdProfile
        // Reject dark cabin interior (steering wheel / dashboard in vertical or low-mounted videos)
        if (isLowerRoiDarkCabinInterior(profile)) return

        val minSideLeft = when (profile) {
            LaneThresholdProfile.STANDART -> MIN_SIDE_DIFF_LEFT
            LaneThresholdProfile.PARLAMA_ISLAK -> 18
            LaneThresholdProfile.DUSUK_ISIK -> 10
        }
        val minSideRight = when (profile) {
            LaneThresholdProfile.STANDART -> MIN_SIDE_DIFF_RIGHT
            LaneThresholdProfile.PARLAMA_ISLAK -> 16
            LaneThresholdProfile.DUSUK_ISIK -> 9
        }

        val denomRows = (ROI_HEIGHT - 1).coerceAtLeast(1).toFloat()
        val startRow = ((dynamicHorizonRatio * PROC_HEIGHT).roundToInt() - ROI_TOP_Y)
            .coerceIn(0, ROI_HEIGHT)

        for (y in startRow until ROI_HEIGHT) {
            val rowOff = y * PROC_WIDTH
            val rowT = y.toFloat() / denomRows

            val xMin = (PROC_WIDTH * (0.28f - 0.23f * rowT)).roundToInt().coerceIn(0, PROC_WIDTH - 1)
            val xMax = (PROC_WIDTH * (0.72f + 0.23f * rowT)).roundToInt().coerceIn(xMin + 1, PROC_WIDTH)

            val inner = (3f + 3f * rowT).roundToInt()
            val outer = inner + 4
            val maxRun = when (profile) {
                LaneThresholdProfile.PARLAMA_ISLAK -> max(2, (3f + 4f * rowT).roundToInt())
                else -> (4f + 5f * rowT).roundToInt()
            }

            rowPrefix[0] = 0
            for (col in 0 until PROC_WIDTH) {
                rowPrefix[col + 1] = rowPrefix[col] + (enhancedBytes[rowOff + col].toInt() and 0xFF)
            }

            val leftEnd = min(HALF_WIDTH, xMax)
            if (xMin < leftEnd) {
                scanHalfRow(
                    rowOff = rowOff,
                    y = y,
                    startX = xMin,
                    endX = leftEnd,
                    inner = inner,
                    outer = outer,
                    maxRun = maxRun,
                    minSideDiff = minSideLeft,
                    profile = profile
                )
            }

            val rightStart = max(HALF_WIDTH, xMin)
            if (rightStart < xMax) {
                scanHalfRow(
                    rowOff = rowOff,
                    y = y,
                    startX = rightStart,
                    endX = xMax,
                    inner = inner,
                    outer = outer,
                    maxRun = maxRun,
                    minSideDiff = minSideRight,
                    profile = profile
                )
            }
        }
    }

    private fun scanHalfRow(
        rowOff: Int,
        y: Int,
        startX: Int,
        endX: Int,
        inner: Int,
        outer: Int,
        maxRun: Int,
        minSideDiff: Int,
        profile: LaneThresholdProfile
    ) {
        var unmaskedSum = 0
        var unmaskedCount = 0
        var skyLikeCount = 0
        for (col in startX until endX) {
            if (vehicleMask[rowOff + col] == 0.toByte()) {
                unmaskedSum += enhancedBytes[rowOff + col].toInt() and 0xFF
                unmaskedCount++
                val rgbIdx = (rowOff + col) * 3
                val r = roiRgbBytes[rgbIdx].toInt() and 0xFF
                val g = roiRgbBytes[rgbIdx + 1].toInt() and 0xFF
                val b = roiRgbBytes[rgbIdx + 2].toInt() and 0xFF
                if (isSkyLikeRgb(r, g, b, (r + g + b) / 3)) {
                    skyLikeCount++
                }
            }
        }
        if (unmaskedCount < MIN_UNMASKED_HALF_ROW_PX) return
        // Never extract lane ridges from a sky-contaminated row wedge
        if (skyLikeCount * 4 >= unmaskedCount) return

        val mean = unmaskedSum.toFloat() / unmaskedCount.toFloat()
        val minHalfRowMean = when (profile) {
            LaneThresholdProfile.DUSUK_ISIK -> 22f
            else -> MIN_HALF_ROW_MEAN_LUMA
        }
        // Reject dark interior / deep shadow bands where no lit road surface exists
        if (mean < minHalfRowMean) return

        var madSum = 0f
        for (col in startX until endX) {
            if (vehicleMask[rowOff + col] == 0.toByte()) {
                val v = (enhancedBytes[rowOff + col].toInt() and 0xFF).toFloat()
                madSum += abs(v - mean)
            }
        }
        val mad = madSum / unmaskedCount.toFloat()
        val maxSideDiffForProfile = when (profile) {
            LaneThresholdProfile.PARLAMA_ISLAK -> 30
            else -> MAX_SIDE_DIFF
        }
        val thrSide = (8f + 0.95f * mad).roundToInt().coerceIn(minSideDiff, maxSideDiffForProfile)
        val thrTotal = (2.25f * thrSide).roundToInt()

        val minStripePeak = when (profile) {
            LaneThresholdProfile.STANDART -> MIN_STRIPE_PEAK_LUMA
            LaneThresholdProfile.PARLAMA_ISLAK -> 82f
            LaneThresholdProfile.DUSUK_ISIK -> 48f
        }
        val minRelContrast = when (profile) {
            LaneThresholdProfile.STANDART -> MIN_RELATIVE_CONTRAST_RATIO
            LaneThresholdProfile.PARLAMA_ISLAK -> 0.23f
            LaneThresholdProfile.DUSUK_ISIK -> 0.14f
        }

        val flankCount = outer - inner + 1
        val flankCountF = flankCount.toFloat()

        for (x in startX until endX) {
            rowStrength[x] = 0
            val leftOuter = x - outer
            val leftInner = x - inner
            val rightInner = x + inner
            val rightOuter = x + outer
            if (leftOuter < 0 || rightOuter >= PROC_WIDTH) continue

            if (vehicleMask[rowOff + x] != 0.toByte()) continue
            if (hasVehicleMaskInRange(rowOff, leftOuter, leftInner)) continue
            if (hasVehicleMaskInRange(rowOff, rightInner, rightOuter)) continue

            val leftSum = rowPrefix[leftInner + 1] - rowPrefix[leftOuter]
            val rightSum = rowPrefix[rightOuter + 1] - rowPrefix[rightInner]
            val centerVal = (enhancedBytes[rowOff + x].toInt() and 0xFF).toFloat()

            val leftFlankMean = leftSum.toFloat() / flankCountF
            val rightFlankMean = rightSum.toFloat() / flankCountF
            val flankAvg = 0.5f * (leftFlankMean + rightFlankMean)
            val leftDiff = centerVal - leftFlankMean
            val rightDiff = centerVal - rightFlankMean
            val minDiff = min(leftDiff, rightDiff)
            val maxDiff = max(leftDiff, rightDiff)
            val minRequiredStripePeak = max(
                minStripePeak,
                flankAvg + max(thrSide.toFloat(), flankAvg * minRelContrast)
            )

            if (centerVal >= minRequiredStripePeak &&
                leftDiff >= thrSide &&
                rightDiff >= thrSide &&
                (leftDiff + rightDiff) >= thrTotal &&
                minDiff >= 0.38f * maxDiff &&
                abs(leftFlankMean - rightFlankMean) <= MAX_FLANK_LUMA_ASYMMETRY &&
                isBrightWhiteOrYellowPaintPixel(rowOff, x, profile)
            ) {
                val leftAsphaltInnerX = (x - inner - 1).coerceIn(0, PROC_WIDTH - 1)
                val leftAsphaltOuterX = (x - outer).coerceIn(0, PROC_WIDTH - 1)
                val rightAsphaltInnerX = (x + inner + 1).coerceIn(0, PROC_WIDTH - 1)
                val rightAsphaltOuterX = (x + outer).coerceIn(0, PROC_WIDTH - 1)
                if (isNeutralAsphaltPixel(rowOff, leftAsphaltInnerX, profile) &&
                    isNeutralAsphaltPixel(rowOff, leftAsphaltOuterX, profile) &&
                    isNeutralAsphaltPixel(rowOff, rightAsphaltInnerX, profile) &&
                    isNeutralAsphaltPixel(rowOff, rightAsphaltOuterX, profile)
                ) {
                    rowStrength[x] = ((leftDiff + rightDiff) * 0.5f).roundToInt().coerceAtLeast(1)
                }
            }
        }

        // Group active pixels into centroid points; discard wide glare/crosswalk runs
        var runStart = -1
        for (col in startX..endX) {
            val active = col < endX && rowStrength[col] > 0
            if (active && runStart < 0) {
                runStart = col
            } else if (!active && runStart >= 0) {
                val runLen = col - runStart
                if (runLen in 1..maxRun) {
                    var sumStrength = 0L
                    var sumWeightedX = 0.0
                    for (rx in runStart until col) {
                        val s = rowStrength[rx]
                        sumStrength += s
                        sumWeightedX += rx.toDouble() * s.toDouble()
                    }
                    if (sumStrength > 0L) {
                        val centroidX = (sumWeightedX / sumStrength.toDouble()).toFloat()
                        val avgStrength = sumStrength.toFloat() / runLen.toFloat()
                        val weight = (avgStrength / thrSide.toFloat()).coerceIn(0.5f, 3.0f)
                        ridgePoints.add(
                            RidgePoint(
                                x = centroidX,
                                y = (ROI_TOP_Y + y).toFloat(),
                                weight = weight
                            )
                        )
                    }
                }
                runStart = -1
            }
        }
    }

    /**
     * Detects when the lower half of the ROI is occupied by a dark steering wheel / instrument
     * panel / cabin interior (common in vertical videos) rather than an illuminated road surface.
     */
    private fun isLowerRoiDarkCabinInterior(profile: LaneThresholdProfile): Boolean {
        val startY = ROI_HEIGHT / 2
        val leftX = (PROC_WIDTH * 0.18f).roundToInt()
        val rightX = (PROC_WIDTH * 0.82f).roundToInt()
        var lumaSum = 0L
        var count = 0
        for (y in startY until ROI_HEIGHT) {
            val rowOff = y * PROC_WIDTH
            for (x in leftX until rightX step 2) {
                if (vehicleMask[rowOff + x] != 0.toByte()) continue
                val idx = (rowOff + x) * 3
                val r = roiRgbBytes[idx].toInt() and 0xFF
                val g = roiRgbBytes[idx + 1].toInt() and 0xFF
                val b = roiRgbBytes[idx + 2].toInt() and 0xFF
                lumaSum += (r + g + b) / 3
                count++
            }
        }
        if (count < 24) return false
        val avgLowerLuma = lumaSum.toFloat() / count.toFloat()
        lastRoiMeanLuma = avgLowerLuma.roundToInt().coerceIn(0, 255)
        val minLowerMean = when (profile) {
            LaneThresholdProfile.DUSUK_ISIK -> 24f
            else -> MIN_LOWER_ROI_ROAD_MEAN_LUMA
        }
        return avgLowerLuma < minLowerMean
    }

    private fun isBrightWhiteOrYellowPaintPixel(
        rowOff: Int,
        x: Int,
        profile: LaneThresholdProfile
    ): Boolean {
        val idx = (rowOff + x) * 3
        val r = roiRgbBytes[idx].toInt() and 0xFF
        val g = roiRgbBytes[idx + 1].toInt() and 0xFF
        val b = roiRgbBytes[idx + 2].toInt() and 0xFF
        val maxRg = max(r, g)
        val minMaxRg = when (profile) {
            LaneThresholdProfile.STANDART -> 64
            LaneThresholdProfile.PARLAMA_ISLAK -> 78
            LaneThresholdProfile.DUSUK_ISIK -> 48
        }
        val minWhiteBlue = when (profile) {
            LaneThresholdProfile.STANDART -> 54
            LaneThresholdProfile.PARLAMA_ISLAK -> 68
            LaneThresholdProfile.DUSUK_ISIK -> 40
        }
        if (maxRg < minMaxRg) return false
        val chroma = max(r, max(g, b)) - min(r, min(g, b))
        val isNeutralWhitePaint = chroma <= 42 && b >= minWhiteBlue
        val isWarmYellowPaint = r >= (minMaxRg + 8) && g >= (minMaxRg - 2) && (min(r, g) - b) >= 12
        return isNeutralWhitePaint || isWarmYellowPaint
    }

    private fun hasVehicleMaskInRange(rowOff: Int, fromX: Int, toXInclusive: Int): Boolean {
        for (col in fromX..toXInclusive) {
            if (vehicleMask[rowOff + col] != 0.toByte()) return true
        }
        return false
    }

    private fun isSkyLikeRgb(r: Int, g: Int, b: Int, luma: Int): Boolean {
        val chroma = max(r, max(g, b)) - min(r, min(g, b))
        val isBrightOvercastSky = luma >= 170 && chroma <= 38 && b >= r - 10
        val isBlueSky = b >= 118 && (b - r) >= 16 && b >= g - 10 && luma >= 96
        val isBlownSkyGlare = luma >= 204 && b >= 184
        return isBrightOvercastSky || isBlueSky || isBlownSkyGlare
    }

    private fun isNeutralAsphaltPixel(
        rowOff: Int,
        x: Int,
        profile: LaneThresholdProfile
    ): Boolean {
        val idx = (rowOff + x) * 3
        val r = roiRgbBytes[idx].toInt() and 0xFF
        val g = roiRgbBytes[idx + 1].toInt() and 0xFF
        val b = roiRgbBytes[idx + 2].toInt() and 0xFF

        val luma = (r + g + b) / 3
        val chroma = max(r, max(g, b)) - min(r, min(g, b))
        if (isSkyLikeRgb(r, g, b, luma)) return false
        val minAsphaltLuma = when (profile) {
            LaneThresholdProfile.DUSUK_ISIK -> 18
            else -> ASPHALT_MIN_LUMA
        }
        val maxAsphaltLuma = when (profile) {
            LaneThresholdProfile.PARLAMA_ISLAK -> 182
            else -> ASPHALT_MAX_LUMA
        }
        return luma in minAsphaltLuma..maxAsphaltLuma && chroma <= ASPHALT_MAX_CHROMA
    }

    fun setThresholdProfile(profile: LaneThresholdProfile) {
        thresholdProfile = profile
    }

    fun resetState() {
        resetTracking()
    }

    fun resetTracking() {
        smoothedHorizonRatio = DEFAULT_HORIZON_TOP_RATIO
        geometryAnalyzer.reset()
    }

    fun recalibrateCenter() {
        geometryAnalyzer.recalibrateCenter()
    }

    fun restoreCalibratedCenter(centerX: Float, hasSavedCalibration: Boolean) {
        geometryAnalyzer.restoreCalibratedCenter(centerX, hasSavedCalibration)
    }

    fun close() {
        srcRgbaMat?.release()
        resizedMat?.release()
        roiRgbMat?.release()
        grayMat?.release()
        redChannelMat?.release()
        blueChannelMat?.release()
        yellowBoostMat?.release()
        enhancedGrayMat?.release()
        blurMat?.release()
        horizonRgbMat?.release()
        srcRgbaMat = null
        resizedMat = null
        roiRgbMat = null
        grayMat = null
        redChannelMat = null
        blueChannelMat = null
        yellowBoostMat = null
        enhancedGrayMat = null
        blurMat = null
        horizonRgbMat = null
    }

    companion object {
        private const val PROC_WIDTH = 320
        private const val HALF_WIDTH = PROC_WIDTH / 2
        private const val PROC_HEIGHT = 180
        private const val ROI_TOP_Y = 112     // ~62% of 180px height (default horizon floor)
        private const val ROI_BOTTOM_Y = 158  // ~88% of 180px height (above dashboard/hood)
        private const val ROI_HEIGHT = ROI_BOTTOM_Y - ROI_TOP_Y

        private const val HORIZON_PROBE_LEFT_X = 64   // 20%..80% central width
        private const val HORIZON_PROBE_WIDTH = 192
        private const val HORIZON_PROBE_TOP_Y = 54    // 30%..83% vertical sky-to-road transition probe
        private const val HORIZON_PROBE_HEIGHT = 96
        private const val DEFAULT_HORIZON_TOP_RATIO = 0.62f
        private const val MAX_DYNAMIC_HORIZON_RATIO = 0.79f

        private const val VEHICLE_BOTTOM_KEEP_RATIO = 0.08f
        private const val MIN_UNMASKED_HALF_ROW_PX = 8
        private const val MIN_LOWER_ROI_ROAD_MEAN_LUMA = 35f
        private const val MIN_HALF_ROW_MEAN_LUMA = 32f
        private const val MIN_STRIPE_PEAK_LUMA = 66f
        private const val MIN_RELATIVE_CONTRAST_RATIO = 0.18f
        private const val MIN_SIDE_DIFF_LEFT = 14
        private const val MIN_SIDE_DIFF_RIGHT = 12
        private const val MAX_SIDE_DIFF = 26
        private const val MAX_FLANK_LUMA_ASYMMETRY = 28f

        private const val ASPHALT_MIN_LUMA = 28
        private const val ASPHALT_MAX_LUMA = 166
        private const val ASPHALT_MAX_CHROMA = 42
    }
}
