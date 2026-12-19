package com.adas.assistant.vision.lane

import com.adas.assistant.core.model.LaneLine
import com.adas.assistant.core.model.LaneState
import com.adas.assistant.core.model.NormalizedPoint
import com.adas.assistant.core.model.NormalizedRect
import java.util.Random
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

data class RidgePoint(
    val x: Float,
    val y: Float,
    val weight: Float
)

data class LaneConfig(
    val roiTopRatio: Float = 0.62f,
    val roiBottomRatio: Float = 0.88f,
    val horizonRefRatio: Float = 0.52f,
    val minVanishingXNorm: Float = 0.32f,
    val maxVanishingXNorm: Float = 0.68f,
    val leftPointMaxXNorm: Float = 0.54f,
    val rightPointMinXNorm: Float = 0.46f,
    val minLeftBottomXNorm: Float = 0.04f,
    val maxLeftBottomXNorm: Float = 0.48f,
    val minRightBottomXNorm: Float = 0.52f,
    val maxRightBottomXNorm: Float = 0.96f,
    val minBottomTopDeltaNorm: Float = 0.046f,
    val maxBottomTopDeltaNorm: Float = 0.36f,
    val maxSingleLaneDeltaNorm: Float = 0.28f,
    val minSingleLaneInlierRows: Int = 10,
    val minSingleLaneScore: Float = 7.5f,
    val minSingleLaneSpanRatio: Float = 0.28f,
    val minSingleLaneRenderedRatio: Float = 0.26f,
    val singleLaneTopMarginNorm: Float = 0.015f,
    val minTopCorridorWidthRatio: Float = 0.20f,
    val minDualWidthNorm: Float = 0.28f,
    val maxDualWidthNorm: Float = 0.75f,
    val minIntersectT: Float = 1.0f,
    val maxIntersectT: Float = 3.5f,
    val ransacIterations: Int = 70,
    val minPairRowGapPx: Float = 6f,
    val inlierTolBasePx: Float = 1.8f,
    val inlierTolExtraPx: Float = 2.2f,
    val minInlierRows: Int = 6,
    val minInlierSpanRatio: Float = 0.22f,
    val minInlierScore: Float = 4.0f,
    val innerScoreRatio: Float = 0.45f,
    val priorKeepScoreRatio: Float = 0.30f,
    val priorMatchBottomNorm: Float = 0.05f,
    val nmsBottomNorm: Float = 0.05f,
    val nmsTopNorm: Float = 0.04f,
    val maxCandidatesPerSide: Int = 4,
    val emaTauMs: Float = 90f,
    val holdMs: Long = 600L,
    val minFadeAlpha: Float = 0.35f,
    val jumpThresholdBottomNorm: Float = 0.10f,
    val jumpThresholdTopNorm: Float = 0.08f,
    val jumpConfirmMs: Long = 150L,
    val jumpMatchNorm: Float = 0.04f,
    val departureEvalYRatio: Float = 0.86f,
    val departureHalfBandNorm: Float = 0.044f,
    val departureDebounceMs: Long = 400L,
    val departureFreshWindowMs: Long = 150L,
    val minCalibratedCenterX: Float = 0.36f,
    val maxCalibratedCenterX: Float = 0.64f,
    val centerCalibrationBootstrapFrames: Int = 10,
    val centerCalibrationBootstrapAlpha: Float = 0.42f,
    val centerCalibrationSteadyTauMs: Float = 2_400f,
    val centerCalibrationMaxDriftFromCurrentNorm: Float = 0.065f,
    val vehicleCutoffHoldMs: Long = 800L,
    val vehicleCutoffReleaseMs: Long = 400L,
    val vehicleCutoffRecedeTauMs: Float = 150f,
    val vehicleBottomClearance: Float = 0.006f,
    val egoFallbackMinX: Float = 0.35f,
    val egoFallbackMaxX: Float = 0.65f,
    val randomSeed: Long = 1234L
)

private data class FittedLaneLine(
    val bottomXNorm: Float,
    val topXNorm: Float,
    val minDetectedYNorm: Float
)

private data class LaneCandidate(
    val line: FittedLaneLine,
    val score: Float,
    val inlierRows: Int,
    val spanPx: Float
)

private class SideState {
    var smoothed: FittedLaneLine? = null
    var lastSeenMs: Long = -1L
    var lastUpdateMs: Long = -1L
    var pendingLine: FittedLaneLine? = null
    var pendingSinceMs: Long = -1L
    var departStartMs: Long = -1L

    fun reset() {
        smoothed = null
        lastSeenMs = -1L
        lastUpdateMs = -1L
        pendingLine = null
        pendingSinceMs = -1L
        departStartMs = -1L
    }
}

private data class SmoothedOutcome(
    val line: FittedLaneLine?,
    val fadeAlpha: Float,
    val isFresh: Boolean
)

/**
 * Pure-Kotlin RANSAC lane line fitter with outlier-rejecting IRLS refinement,
 * ego-corridor hysteresis lock, dual-lane vanishing geometry validation,
 * time-based EMA + dashed-gap persistence hold, debounced LDW, and ahead-vehicle cutoff memory.
 */
class LaneGeometryAnalyzer(
    private val config: LaneConfig = LaneConfig()
) {
    private val random = Random(config.randomSeed)

    private val leftState = SideState()
    private val rightState = SideState()

    private var heldCutoffY: Float? = null
    private var cutoffSeenMs: Long = -1L
    private var cutoffUpdateMs: Long = -1L

    private var calibratedCenterX: Float = 0.50f
    private var calibrationSampleCount: Int = 0
    private var lastCenterCalibrationMs: Long = -1L
    private var hasPersistedCalibration: Boolean = false

    // Reusable per-frame buffers (zero allocations in RANSAC inner loop)
    private val leftPoints = ArrayList<RidgePoint>(256)
    private val rightPoints = ArrayList<RidgePoint>(256)
    private var rowSeenFlags = BooleanArray(64)

    private val maxHypotheses = config.ransacIterations.coerceAtLeast(0) + 1
    private val hypBottom = FloatArray(maxHypotheses)
    private val hypTop = FloatArray(maxHypotheses)
    private val hypScore = FloatArray(maxHypotheses)
    private val hypRows = IntArray(maxHypotheses)
    private val hypSpan = FloatArray(maxHypotheses)
    private val hypMinY = FloatArray(maxHypotheses)
    private val sortedIndices = ArrayList<Int>(maxHypotheses)

    private var evalScore: Float = 0f
    private var evalRows: Int = 0
    private var evalSpanPx: Float = 0f
    private var evalMinYPx: Float = 0f

    fun update(
        points: List<RidgePoint>,
        vehicleBoxes: List<NormalizedRect>,
        frameWidth: Float,
        frameHeight: Float,
        timestampMs: Long = System.currentTimeMillis(),
        dynamicHorizonRatio: Float = config.roiTopRatio
    ): LaneState {
        val effectiveHorizonRatio = max(config.roiTopRatio, dynamicHorizonRatio)
            .coerceIn(config.roiTopRatio, config.roiBottomRatio - 0.04f)
        if (frameWidth <= 0f || frameHeight <= 0f) {
            return LaneState(drawTopLimitY = effectiveHorizonRatio)
        }

        // Compute ahead-vehicle cutoff memory using previous frame's smoothed lanes
        // even if the current frame produces zero lane ridge points.
        val drawTopLimitY = max(
            updateVehicleCutoff(vehicleBoxes, timestampMs),
            effectiveHorizonRatio
        )

        val roiTopPx = frameHeight * config.roiTopRatio
        val effectiveHorizonPx = frameHeight * effectiveHorizonRatio
        val roiBottomPx = frameHeight * config.roiBottomRatio
        val roiSpanPx = (roiBottomPx - roiTopPx).coerceAtLeast(1f)
        val rowCount = ceil(roiSpanPx.toDouble()).toInt() + 1
        if (rowSeenFlags.size < rowCount) {
            rowSeenFlags = BooleanArray(rowCount)
        }

        leftPoints.clear()
        rightPoints.clear()
        val leftMaxX = config.leftPointMaxXNorm * frameWidth
        val rightMinX = config.rightPointMinXNorm * frameWidth
        for (i in 0 until points.size) {
            val p = points[i]
            if (p.y < effectiveHorizonPx - 0.5f) continue
            if (p.x < leftMaxX) leftPoints.add(p)
            if (p.x > rightMinX) rightPoints.add(p)
        }

        val leftPrior = activePrior(leftState, timestampMs)
        val rightPrior = activePrior(rightState, timestampMs)

        val leftCands = fitSide(leftPoints, isLeft = true, leftPrior, frameWidth, frameHeight, roiTopPx, roiBottomPx, roiSpanPx, rowCount)
        val rightCands = fitSide(rightPoints, isLeft = false, rightPrior, frameWidth, frameHeight, roiTopPx, roiBottomPx, roiSpanPx, rowCount)

        var chosenLeft = selectEgo(leftCands, isLeft = true, leftPrior)
        var chosenRight = selectEgo(rightCands, isLeft = false, rightPrior)

        if (chosenLeft != null && chosenRight != null && !isValidPair(chosenLeft.line, chosenRight.line)) {
            var bestPairScore = Float.NEGATIVE_INFINITY
            var bestL: LaneCandidate? = null
            var bestR: LaneCandidate? = null
            val leftLimit = min(3, leftCands.size)
            val rightLimit = min(3, rightCands.size)
            for (li in 0 until leftLimit) {
                val lc = leftCands[li]
                for (ri in 0 until rightLimit) {
                    val rc = rightCands[ri]
                    if (isValidPair(lc.line, rc.line)) {
                        val combined = lc.score + rc.score
                        if (combined > bestPairScore) {
                            bestPairScore = combined
                            bestL = lc
                            bestR = rc
                        }
                    }
                }
            }
            if (bestL != null && bestR != null) {
                chosenLeft = bestL
                chosenRight = bestR
            } else if (chosenLeft.score >= chosenRight.score) {
                chosenRight = null
            } else {
                chosenLeft = null
            }
        }

        // Single-lane strictness: when no partner lane confirms a dual road corridor,
        // reject shallow barrier lines, short <25% stubs, and weak parking-lot shadow edges.
        if (chosenLeft != null && chosenRight == null && rightState.smoothed == null) {
            if (!isValidSingleLaneCandidate(chosenLeft, isLeft = true, effectiveHorizonRatio, roiSpanPx)) {
                chosenLeft = null
            }
        } else if (chosenRight != null && chosenLeft == null && leftState.smoothed == null) {
            if (!isValidSingleLaneCandidate(chosenRight, isLeft = false, effectiveHorizonRatio, roiSpanPx)) {
                chosenRight = null
            }
        }

        var leftOutcome = smoothWithGateAndHold(leftState, chosenLeft?.line, timestampMs)
        var rightOutcome = smoothWithGateAndHold(rightState, chosenRight?.line, timestampMs)

        // If one side expired leaving a lone single lane whose slope is overly shallow (barrier), drop it
        if (leftOutcome.line != null && rightOutcome.line == null) {
            if (!isValidSingleLaneLine(leftOutcome.line, isLeft = true, effectiveHorizonRatio)) {
                leftState.reset()
                leftOutcome = SmoothedOutcome(line = null, fadeAlpha = 0f, isFresh = false)
            }
        } else if (rightOutcome.line != null && leftOutcome.line == null) {
            if (!isValidSingleLaneLine(rightOutcome.line, isLeft = false, effectiveHorizonRatio)) {
                rightState.reset()
                rightOutcome = SmoothedOutcome(line = null, fadeAlpha = 0f, isFresh = false)
            }
        }

        val finalLeft = leftOutcome.line
        val finalRight = rightOutcome.line
        if (finalLeft != null && finalRight != null) {
            val width = finalRight.bottomXNorm - finalLeft.bottomXNorm
            val midBottomX = 0.5f * (finalLeft.bottomXNorm + finalRight.bottomXNorm)
            val invalidHalfPlacement = finalLeft.bottomXNorm > config.maxLeftBottomXNorm ||
                finalRight.bottomXNorm < config.minRightBottomXNorm ||
                midBottomX !in 0.34f..0.66f
            if (finalLeft.bottomXNorm >= finalRight.bottomXNorm ||
                width !in config.minDualWidthNorm..config.maxDualWidthNorm ||
                invalidHalfPlacement
            ) {
                val dropRight = when {
                    leftOutcome.isFresh && !rightOutcome.isFresh -> true
                    !leftOutcome.isFresh && rightOutcome.isFresh -> false
                    else -> rightState.lastSeenMs <= leftState.lastSeenMs
                }
                if (dropRight) {
                    rightState.reset()
                    rightOutcome = SmoothedOutcome(line = null, fadeAlpha = 0f, isFresh = false)
                } else {
                    leftState.reset()
                    leftOutcome = SmoothedOutcome(line = null, fadeAlpha = 0f, isFresh = false)
                }
            }
        }

        updateCenterCalibration(leftOutcome, rightOutcome, timestampMs)

        val isLeftDeparting = evaluateDeparture(leftState, leftOutcome, isLeft = true, timestampMs)
        val isRightDeparting = evaluateDeparture(rightState, rightOutcome, isLeft = false, timestampMs)

        val outLeft = leftOutcome.line
        val outRight = rightOutcome.line
        val isDualActive = outLeft != null && outRight != null

        // Dual lane: prevent sharp top triangle by enforcing >= 20% of bottom width at topY
        val dualSharedTopY = if (outLeft != null && outRight != null) {
            computeDualAntiConeTopY(outLeft, outRight, drawTopLimitY)
        } else {
            drawTopLimitY
        }

        val minSingleRenderedSpanNorm =
            (config.roiBottomRatio - config.roiTopRatio) * config.minSingleLaneRenderedRatio
        val minRenderedSpan = if (isDualActive) 0.032f else minSingleRenderedSpanNorm

        val renderedLeft = outLeft?.let { line ->
            val topY = if (isDualActive) {
                dualSharedTopY
            } else {
                // Single lane: never extrapolate up into sky/barriers; stop just above highest detected ridge
                max(drawTopLimitY, line.minDetectedYNorm - config.singleLaneTopMarginNorm)
                    .coerceIn(effectiveHorizonRatio, config.roiBottomRatio)
            }
            if (config.roiBottomRatio - topY < minRenderedSpan) {
                null
            } else {
                LaneLine(
                    bottom = NormalizedPoint(line.bottomXNorm, config.roiBottomRatio),
                    top = NormalizedPoint(xAtNorm(line.bottomXNorm, line.topXNorm, topY), topY),
                    isDeparting = isLeftDeparting,
                    confidenceAlpha = leftOutcome.fadeAlpha
                )
            }
        }

        val renderedRight = outRight?.let { line ->
            val topY = if (isDualActive) {
                dualSharedTopY
            } else {
                max(drawTopLimitY, line.minDetectedYNorm - config.singleLaneTopMarginNorm)
                    .coerceIn(effectiveHorizonRatio, config.roiBottomRatio)
            }
            if (config.roiBottomRatio - topY < minRenderedSpan) {
                null
            } else {
                LaneLine(
                    bottom = NormalizedPoint(line.bottomXNorm, config.roiBottomRatio),
                    top = NormalizedPoint(xAtNorm(line.bottomXNorm, line.topXNorm, topY), topY),
                    isDeparting = isRightDeparting,
                    confidenceAlpha = rightOutcome.fadeAlpha
                )
            }
        }

        return LaneState(
            leftLine = renderedLeft,
            rightLine = renderedRight,
            isLeftDeparting = isLeftDeparting && renderedLeft != null,
            isRightDeparting = isRightDeparting && renderedRight != null,
            drawTopLimitY = drawTopLimitY,
            calibratedCenterX = calibratedCenterX
        )
    }

    fun reset() {
        leftState.reset()
        rightState.reset()
        heldCutoffY = null
        cutoffSeenMs = -1L
        cutoffUpdateMs = -1L
        lastCenterCalibrationMs = -1L
        if (!hasPersistedCalibration && calibrationSampleCount == 0) {
            calibratedCenterX = 0.50f
        }
    }

    fun restoreCalibratedCenter(centerX: Float, hasSavedCalibration: Boolean) {
        val clamped = centerX.coerceIn(config.minCalibratedCenterX, config.maxCalibratedCenterX)
        calibratedCenterX = clamped
        hasPersistedCalibration = hasSavedCalibration
        calibrationSampleCount = if (hasSavedCalibration) {
            config.centerCalibrationBootstrapFrames
        } else {
            0
        }
        lastCenterCalibrationMs = -1L
        leftState.departStartMs = -1L
        rightState.departStartMs = -1L
    }

    fun recalibrateCenter() {
        calibratedCenterX = 0.50f
        hasPersistedCalibration = false
        calibrationSampleCount = 0
        lastCenterCalibrationMs = -1L
        leftState.departStartMs = -1L
        rightState.departStartMs = -1L
    }

    private fun updateCenterCalibration(
        leftOutcome: SmoothedOutcome,
        rightOutcome: SmoothedOutcome,
        timestampMs: Long
    ) {
        val fl = leftOutcome.line ?: return
        val fr = rightOutcome.line ?: return
        if (!leftOutcome.isFresh || !rightOutcome.isFresh) return

        val leftEvalX = xAtNorm(fl.bottomXNorm, fl.topXNorm, config.departureEvalYRatio)
        val rightEvalX = xAtNorm(fr.bottomXNorm, fr.topXNorm, config.departureEvalYRatio)
        val laneWidth = rightEvalX - leftEvalX
        val midX = 0.5f * (leftEvalX + rightEvalX)

        if (laneWidth !in config.minDualWidthNorm..config.maxDualWidthNorm ||
            midX !in config.minCalibratedCenterX..config.maxCalibratedCenterX
        ) {
            return
        }

        if (calibrationSampleCount < config.centerCalibrationBootstrapFrames) {
            calibratedCenterX = if (calibrationSampleCount == 0) {
                midX
            } else {
                (calibratedCenterX + (midX - calibratedCenterX) * config.centerCalibrationBootstrapAlpha)
                    .coerceIn(config.minCalibratedCenterX, config.maxCalibratedCenterX)
            }
            calibrationSampleCount++
            lastCenterCalibrationMs = timestampMs
            return
        }

        val minMarginToLine = min(calibratedCenterX - leftEvalX, rightEvalX - calibratedCenterX)
        val drift = abs(midX - calibratedCenterX)
        if (leftState.departStartMs < 0L &&
            rightState.departStartMs < 0L &&
            minMarginToLine >= config.departureHalfBandNorm * 1.8f &&
            drift <= config.centerCalibrationMaxDriftFromCurrentNorm
        ) {
            val dt = if (lastCenterCalibrationMs >= 0L) {
                (timestampMs - lastCenterCalibrationMs).coerceIn(1L, 250L).toFloat()
            } else {
                20f
            }
            val alpha = 1.0f - exp(-dt / config.centerCalibrationSteadyTauMs)
            calibratedCenterX = (calibratedCenterX + (midX - calibratedCenterX) * alpha)
                .coerceIn(config.minCalibratedCenterX, config.maxCalibratedCenterX)
            lastCenterCalibrationMs = timestampMs
        }
    }

    private fun activePrior(state: SideState, timestampMs: Long): FittedLaneLine? {
        val prev = state.smoothed ?: return null
        if (state.lastSeenMs < 0L) return null
        val elapsed = timestampMs - state.lastSeenMs
        return if (elapsed in 0L..config.holdMs) prev else null
    }

    private fun updateVehicleCutoff(
        vehicleBoxes: List<NormalizedRect>,
        timestampMs: Long
    ): Float {
        val prevLeft = leftState.smoothed
        val prevRight = rightState.smoothed

        var rawCutoff: Float? = null
        for (i in 0 until vehicleBoxes.size) {
            val box = vehicleBoxes[i]
            if (box.bottom < config.roiTopRatio || box.bottom > config.roiBottomRatio + 0.04f) continue
            val cx = (box.left + box.right) * 0.5f
            val lb = prevLeft?.let { xAtNorm(it.bottomXNorm, it.topXNorm, box.bottom) - 0.03f }
                ?: config.egoFallbackMinX
            val rb = prevRight?.let { xAtNorm(it.bottomXNorm, it.topXNorm, box.bottom) + 0.03f }
                ?: config.egoFallbackMaxX
            if (cx in lb..rb) {
                val cand = box.bottom + config.vehicleBottomClearance
                rawCutoff = if (rawCutoff == null) cand else max(rawCutoff, cand)
            }
        }
        val clampedRaw = rawCutoff?.coerceAtMost(config.roiBottomRatio - 0.02f)

        val effectiveCutoff: Float? = if (clampedRaw != null) {
            val currentHeld = heldCutoffY
            val nextHeld = if (currentHeld == null || clampedRaw >= currentHeld) {
                clampedRaw
            } else {
                val dt = (timestampMs - cutoffUpdateMs).coerceIn(1L, 200L).toFloat()
                val alpha = 1f - exp(-dt / config.vehicleCutoffRecedeTauMs)
                currentHeld + (clampedRaw - currentHeld) * alpha
            }
            heldCutoffY = nextHeld
            cutoffSeenMs = timestampMs
            cutoffUpdateMs = timestampMs
            nextHeld
        } else {
            val currentHeld = heldCutoffY
            if (currentHeld == null || cutoffSeenMs < 0L) {
                null
            } else {
                val elapsed = (timestampMs - cutoffSeenMs).coerceAtLeast(0L)
                when {
                    elapsed <= config.vehicleCutoffHoldMs -> currentHeld
                    elapsed <= config.vehicleCutoffHoldMs + config.vehicleCutoffReleaseMs -> {
                        val t = (elapsed - config.vehicleCutoffHoldMs).toFloat() /
                            config.vehicleCutoffReleaseMs.toFloat().coerceAtLeast(1f)
                        currentHeld - (currentHeld - config.roiTopRatio) * t
                    }
                    else -> {
                        heldCutoffY = null
                        cutoffSeenMs = -1L
                        null
                    }
                }
            }
        }

        return (effectiveCutoff ?: config.roiTopRatio)
            .coerceIn(config.roiTopRatio, config.roiBottomRatio - 0.02f)
    }

    private fun fitSide(
        sidePoints: List<RidgePoint>,
        isLeft: Boolean,
        prior: FittedLaneLine?,
        frameWidth: Float,
        frameHeight: Float,
        roiTopPx: Float,
        roiBottomPx: Float,
        roiSpanPx: Float,
        rowCount: Int
    ): List<LaneCandidate> {
        val n = sidePoints.size
        if (n < config.minInlierRows) return emptyList()

        val minSpanPx = config.minInlierSpanRatio * roiSpanPx
        var hypCount = 0

        fun tryRecordHypothesis(bottomXNorm: Float, topXNorm: Float) {
            if (hypCount >= maxHypotheses) return
            if (!isPlausible(bottomXNorm, topXNorm, isLeft)) return
            evaluateHypothesis(
                sidePoints = sidePoints,
                bottomXNorm = bottomXNorm,
                topXNorm = topXNorm,
                frameWidth = frameWidth,
                roiTopPx = roiTopPx,
                roiSpanPx = roiSpanPx,
                rowCount = rowCount
            )
            if (evalRows >= config.minInlierRows &&
                evalSpanPx >= minSpanPx &&
                evalScore >= config.minInlierScore
            ) {
                hypBottom[hypCount] = bottomXNorm
                hypTop[hypCount] = topXNorm
                hypScore[hypCount] = evalScore
                hypRows[hypCount] = evalRows
                hypSpan[hypCount] = evalSpanPx
                hypMinY[hypCount] = evalMinYPx
                hypCount++
            }
        }

        if (prior != null) {
            tryRecordHypothesis(prior.bottomXNorm, prior.topXNorm)
        }

        for (iter in 0 until config.ransacIterations) {
            val p1 = sidePoints[random.nextInt(n)]
            var p2 = sidePoints[random.nextInt(n)]
            var retries = 0
            while (abs(p1.y - p2.y) < config.minPairRowGapPx && retries < 3) {
                p2 = sidePoints[random.nextInt(n)]
                retries++
            }
            val dy = p2.y - p1.y
            if (abs(dy) < config.minPairRowGapPx) continue

            val slope = (p2.x - p1.x) / dy
            val intercept = p1.x - slope * p1.y
            val bottomXNorm = (intercept + slope * roiBottomPx) / frameWidth
            val topXNorm = (intercept + slope * roiTopPx) / frameWidth

            tryRecordHypothesis(bottomXNorm, topXNorm)
        }

        if (hypCount == 0) return emptyList()

        sortedIndices.clear()
        for (i in 0 until hypCount) {
            sortedIndices.add(i)
        }
        sortedIndices.sortWith { a, b -> hypScore[b].compareTo(hypScore[a]) }

        // NMS + 2-iteration IRLS outlier-clean refinement
        val nmsKeepBottom = ArrayList<Float>(config.maxCandidatesPerSide)
        val nmsKeepTop = ArrayList<Float>(config.maxCandidatesPerSide)
        val refinedCandidates = ArrayList<LaneCandidate>(config.maxCandidatesPerSide)

        for (si in 0 until sortedIndices.size) {
            val idx = sortedIndices[si]
            val candBottom = hypBottom[idx]
            val candTop = hypTop[idx]

            var duplicate = false
            for (k in 0 until nmsKeepBottom.size) {
                if (abs(candBottom - nmsKeepBottom[k]) < config.nmsBottomNorm &&
                    abs(candTop - nmsKeepTop[k]) < config.nmsTopNorm
                ) {
                    duplicate = true
                    break
                }
            }
            if (duplicate) continue

            nmsKeepBottom.add(candBottom)
            nmsKeepTop.add(candTop)

            val refined = refineHypothesis(
                sidePoints = sidePoints,
                initBottomXNorm = candBottom,
                initTopXNorm = candTop,
                isLeft = isLeft,
                frameWidth = frameWidth,
                frameHeight = frameHeight,
                roiTopPx = roiTopPx,
                roiBottomPx = roiBottomPx,
                roiSpanPx = roiSpanPx,
                rowCount = rowCount,
                minSpanPx = minSpanPx
            )
            if (refined != null) {
                refinedCandidates.add(refined)
            }

            if (nmsKeepBottom.size >= config.maxCandidatesPerSide) break
        }

        refinedCandidates.sortByDescending { it.score }
        return refinedCandidates
    }

    private fun refineHypothesis(
        sidePoints: List<RidgePoint>,
        initBottomXNorm: Float,
        initTopXNorm: Float,
        isLeft: Boolean,
        frameWidth: Float,
        frameHeight: Float,
        roiTopPx: Float,
        roiBottomPx: Float,
        roiSpanPx: Float,
        rowCount: Int,
        minSpanPx: Float
    ): LaneCandidate? {
        var curBottom = initBottomXNorm
        var curTop = initTopXNorm
        val invSpan = 1f / roiSpanPx

        for (step in 0 until 2) {
            val topXPx = curTop * frameWidth
            val bottomXPx = curBottom * frameWidth

            var sumW = 0.0
            var sumWY = 0.0
            var sumWX = 0.0
            var sumWYY = 0.0
            var sumWXY = 0.0

            for (i in 0 until sidePoints.size) {
                val p = sidePoints[i]
                val tFromTop = (p.y - roiTopPx) * invSpan
                val rowT = tFromTop.coerceIn(0f, 1f)
                val tol = config.inlierTolBasePx + config.inlierTolExtraPx * rowT
                val predX = topXPx + (bottomXPx - topXPx) * tFromTop
                val r = abs(p.x - predX)
                if (r <= 1.5f * tol) {
                    val rRatio = r / tol
                    val w = p.weight.toDouble() / (1.0 + rRatio * rRatio)
                    val px = p.x.toDouble()
                    val py = p.y.toDouble()
                    sumW += w
                    sumWY += w * py
                    sumWX += w * px
                    sumWYY += w * py * py
                    sumWXY += w * px * py
                }
            }

            val den = sumW * sumWYY - sumWY * sumWY
            if (abs(den) < 1e-3 || sumW <= 0.0) break

            val slope = (sumW * sumWXY - sumWY * sumWX) / den
            val intercept = (sumWX - slope * sumWY) / sumW
            curBottom = ((intercept + slope * roiBottomPx) / frameWidth).toFloat()
            curTop = ((intercept + slope * roiTopPx) / frameWidth).toFloat()
        }

        if (!isPlausible(curBottom, curTop, isLeft)) {
            curBottom = initBottomXNorm
            curTop = initTopXNorm
        }

        evaluateHypothesis(
            sidePoints = sidePoints,
            bottomXNorm = curBottom,
            topXNorm = curTop,
            frameWidth = frameWidth,
            roiTopPx = roiTopPx,
            roiSpanPx = roiSpanPx,
            rowCount = rowCount
        )

        if (evalRows < config.minInlierRows ||
            evalSpanPx < minSpanPx ||
            evalScore < config.minInlierScore
        ) {
            return null
        }

        val minDetectedYNorm = (evalMinYPx / frameHeight.coerceAtLeast(1f))
            .coerceIn(config.roiTopRatio, config.roiBottomRatio)
        return LaneCandidate(
            line = FittedLaneLine(
                bottomXNorm = curBottom,
                topXNorm = curTop,
                minDetectedYNorm = minDetectedYNorm
            ),
            score = evalScore,
            inlierRows = evalRows,
            spanPx = evalSpanPx
        )
    }

    private fun evaluateHypothesis(
        sidePoints: List<RidgePoint>,
        bottomXNorm: Float,
        topXNorm: Float,
        frameWidth: Float,
        roiTopPx: Float,
        roiSpanPx: Float,
        rowCount: Int
    ) {
        rowSeenFlags.fill(false, 0, rowCount)
        var score = 0f
        var inlierRows = 0
        var minY = Float.POSITIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY

        val invSpan = 1f / roiSpanPx
        val topXPx = topXNorm * frameWidth
        val bottomXPx = bottomXNorm * frameWidth

        for (i in 0 until sidePoints.size) {
            val p = sidePoints[i]
            val tFromTop = (p.y - roiTopPx) * invSpan
            val rowT = tFromTop.coerceIn(0f, 1f)
            val tol = config.inlierTolBasePx + config.inlierTolExtraPx * rowT
            val predX = topXPx + (bottomXPx - topXPx) * tFromTop

            if (abs(p.x - predX) <= tol) {
                score += p.weight
                val rowIdx = (p.y - roiTopPx).toInt().coerceIn(0, rowCount - 1)
                if (!rowSeenFlags[rowIdx]) {
                    rowSeenFlags[rowIdx] = true
                    inlierRows++
                }
                if (p.y < minY) minY = p.y
                if (p.y > maxY) maxY = p.y
            }
        }

        evalScore = score
        evalRows = inlierRows
        evalSpanPx = if (inlierRows > 0) (maxY - minY) else 0f
        evalMinYPx = if (inlierRows > 0) minY else roiTopPx
    }

    private fun isPlausible(
        bottomXNorm: Float,
        topXNorm: Float,
        isLeft: Boolean
    ): Boolean {
        if (isLeft) {
            if (bottomXNorm !in config.minLeftBottomXNorm..config.maxLeftBottomXNorm) return false
            // Left lane must strictly tilt up-and-right and reject ~73-90 deg vertical sign poles
            if ((topXNorm - bottomXNorm) < config.minBottomTopDeltaNorm) return false
        } else {
            if (bottomXNorm !in config.minRightBottomXNorm..config.maxRightBottomXNorm) return false
            // Right lane must strictly tilt up-and-left and reject ~73-90 deg vertical sign poles
            if ((bottomXNorm - topXNorm) < config.minBottomTopDeltaNorm) return false
        }

        if (abs(topXNorm - bottomXNorm) > config.maxBottomTopDeltaNorm) return false
        if (topXNorm !in 0.02f..0.98f) return false

        val horizonX = xAtNorm(bottomXNorm, topXNorm, config.horizonRefRatio)
        return horizonX in config.minVanishingXNorm..config.maxVanishingXNorm
    }

    private fun selectEgo(
        cands: List<LaneCandidate>,
        isLeft: Boolean,
        prior: FittedLaneLine?
    ): LaneCandidate? {
        if (cands.isEmpty()) return null
        val bestScore = cands.maxOf { it.score }

        if (prior != null) {
            val minPriorScore = config.priorKeepScoreRatio * bestScore
            val priorMatch = cands
                .filter {
                    it.score >= minPriorScore &&
                        abs(it.line.bottomXNorm - prior.bottomXNorm) <= config.priorMatchBottomNorm
                }
                .maxByOrNull { it.score }
            if (priorMatch != null) return priorMatch
        }

        val minEligibleScore = config.innerScoreRatio * bestScore
        val eligible = cands.filter { it.score >= minEligibleScore }
        return if (isLeft) {
            eligible.maxByOrNull { it.line.bottomXNorm }
        } else {
            eligible.minByOrNull { it.line.bottomXNorm }
        }
    }

    private fun isValidPair(
        left: FittedLaneLine,
        right: FittedLaneLine
    ): Boolean {
        if (left.bottomXNorm !in config.minLeftBottomXNorm..config.maxLeftBottomXNorm) return false
        if (right.bottomXNorm !in config.minRightBottomXNorm..config.maxRightBottomXNorm) return false
        val width = right.bottomXNorm - left.bottomXNorm
        if (width !in config.minDualWidthNorm..config.maxDualWidthNorm) return false
        val midBottomX = 0.5f * (left.bottomXNorm + right.bottomXNorm)
        if (midBottomX !in 0.34f..0.66f) return false

        val den = (left.topXNorm - left.bottomXNorm) - (right.topXNorm - right.bottomXNorm)
        if (den <= 0.005f) return false

        val tStar = width / den
        if (tStar !in config.minIntersectT..config.maxIntersectT) return false

        val xIntersect = left.bottomXNorm + (left.topXNorm - left.bottomXNorm) * tStar
        return xIntersect in config.minVanishingXNorm..config.maxVanishingXNorm
    }

    private fun isValidSingleLaneCandidate(
        cand: LaneCandidate,
        isLeft: Boolean,
        effectiveHorizonRatio: Float,
        roiSpanPx: Float
    ): Boolean {
        if (cand.inlierRows < config.minSingleLaneInlierRows) return false
        if (cand.score < config.minSingleLaneScore) return false
        if (cand.spanPx < roiSpanPx * config.minSingleLaneSpanRatio) return false
        return isValidSingleLaneLine(cand.line, isLeft, effectiveHorizonRatio)
    }

    private fun isValidSingleLaneLine(
        line: FittedLaneLine,
        isLeft: Boolean,
        effectiveHorizonRatio: Float
    ): Boolean {
        if (abs(line.topXNorm - line.bottomXNorm) > config.maxSingleLaneDeltaNorm) return false
        if (isLeft && line.bottomXNorm < 0.08f) return false
        if (!isLeft && line.bottomXNorm > 0.92f) return false
        val topXAtHorizon = xAtNorm(line.bottomXNorm, line.topXNorm, effectiveHorizonRatio)
        return topXAtHorizon in 0.35f..0.65f
    }

    private fun computeDualAntiConeTopY(
        left: FittedLaneLine,
        right: FittedLaneLine,
        baseTopY: Float
    ): Float {
        val bottomGap = right.bottomXNorm - left.bottomXNorm
        if (bottomGap <= 0.05f) return baseTopY

        val minTopGap = max(bottomGap * config.minTopCorridorWidthRatio, 0.055f)
        val gapAtBaseTop = xAtNorm(right.bottomXNorm, right.topXNorm, baseTopY) -
            xAtNorm(left.bottomXNorm, left.topXNorm, baseTopY)
        if (gapAtBaseTop >= minTopGap) return baseTopY

        val gapRange = bottomGap - gapAtBaseTop
        if (gapRange <= 0.005f) return baseTopY

        val fracFromTopToBottom = ((minTopGap - gapAtBaseTop) / gapRange).coerceIn(0f, 1f)
        return (baseTopY + fracFromTopToBottom * (config.roiBottomRatio - baseTopY))
            .coerceIn(baseTopY, config.roiBottomRatio)
    }

    private fun smoothWithGateAndHold(
        state: SideState,
        measurement: FittedLaneLine?,
        timestampMs: Long
    ): SmoothedOutcome {
        var effectiveMeasurement = measurement
        var snapped = false

        val prev = state.smoothed
        if (effectiveMeasurement != null && prev != null &&
            state.lastSeenMs >= 0L && (timestampMs - state.lastSeenMs) in 0L..config.holdMs
        ) {
            val jumpBottom = abs(effectiveMeasurement.bottomXNorm - prev.bottomXNorm)
            val jumpTop = abs(effectiveMeasurement.topXNorm - prev.topXNorm)
            if (jumpBottom > config.jumpThresholdBottomNorm || jumpTop > config.jumpThresholdTopNorm) {
                val pending = state.pendingLine
                val matchesPending = pending != null &&
                    abs(effectiveMeasurement.bottomXNorm - pending.bottomXNorm) <= config.jumpMatchNorm &&
                    abs(effectiveMeasurement.topXNorm - pending.topXNorm) <= config.jumpMatchNorm
                if (!matchesPending) {
                    state.pendingLine = effectiveMeasurement
                    state.pendingSinceMs = timestampMs
                    effectiveMeasurement = null
                } else {
                    state.pendingLine = effectiveMeasurement
                    if (state.pendingSinceMs >= 0L &&
                        (timestampMs - state.pendingSinceMs) >= config.jumpConfirmMs
                    ) {
                        state.pendingLine = null
                        state.pendingSinceMs = -1L
                        snapped = true
                    } else {
                        effectiveMeasurement = null
                    }
                }
            } else {
                state.pendingLine = null
                state.pendingSinceMs = -1L
            }
        } else {
            state.pendingLine = null
            state.pendingSinceMs = -1L
        }

        if (effectiveMeasurement == null) {
            val held = state.smoothed
            if (held == null || state.lastSeenMs < 0L) {
                return SmoothedOutcome(line = null, fadeAlpha = 0f, isFresh = false)
            }
            val elapsed = (timestampMs - state.lastSeenMs).coerceAtLeast(0L)
            if (elapsed > config.holdMs) {
                state.smoothed = null
                state.lastSeenMs = -1L
                return SmoothedOutcome(line = null, fadeAlpha = 0f, isFresh = false)
            }
            val fadeAlpha = (1.0f - (elapsed.toFloat() / config.holdMs.toFloat().coerceAtLeast(1f)) *
                (1.0f - config.minFadeAlpha))
                .coerceIn(config.minFadeAlpha, 1.0f)
            return SmoothedOutcome(line = held, fadeAlpha = fadeAlpha, isFresh = false)
        }

        val nextLine = if (prev == null || snapped) {
            effectiveMeasurement
        } else {
            val dt = (timestampMs - state.lastUpdateMs).coerceIn(1L, 200L).toFloat()
            val alpha = 1.0f - exp(-dt / config.emaTauMs)
            FittedLaneLine(
                bottomXNorm = prev.bottomXNorm + (effectiveMeasurement.bottomXNorm - prev.bottomXNorm) * alpha,
                topXNorm = prev.topXNorm + (effectiveMeasurement.topXNorm - prev.topXNorm) * alpha,
                minDetectedYNorm = prev.minDetectedYNorm +
                    (effectiveMeasurement.minDetectedYNorm - prev.minDetectedYNorm) * alpha
            )
        }

        state.smoothed = nextLine
        state.lastSeenMs = timestampMs
        state.lastUpdateMs = timestampMs
        return SmoothedOutcome(line = nextLine, fadeAlpha = 1.0f, isFresh = true)
    }

    private fun evaluateDeparture(
        state: SideState,
        outcome: SmoothedOutcome,
        isLeft: Boolean,
        timestampMs: Long
    ): Boolean {
        val line = outcome.line
        val eligible = line != null && state.lastSeenMs >= 0L &&
            (outcome.isFresh || (timestampMs - state.lastSeenMs) <= config.departureFreshWindowMs)

        val rawDeparting = if (eligible && line != null) {
            val evalX = xAtNorm(line.bottomXNorm, line.topXNorm, config.departureEvalYRatio)
            val leftTriggerX = calibratedCenterX - config.departureHalfBandNorm
            val rightTriggerX = calibratedCenterX + config.departureHalfBandNorm
            if (isLeft) evalX >= leftTriggerX else evalX <= rightTriggerX
        } else {
            false
        }

        if (rawDeparting) {
            if (state.departStartMs < 0L) {
                state.departStartMs = timestampMs
            }
            return (timestampMs - state.departStartMs) >= config.departureDebounceMs
        } else {
            state.departStartMs = -1L
            return false
        }
    }

    private fun xAtNorm(bottomXNorm: Float, topXNorm: Float, yNorm: Float): Float {
        val span = (config.roiBottomRatio - config.roiTopRatio).coerceAtLeast(1e-4f)
        val t = (config.roiBottomRatio - yNorm) / span
        return bottomXNorm + (topXNorm - bottomXNorm) * t
    }
}
