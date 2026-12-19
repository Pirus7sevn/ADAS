package com.adas.assistant.vision.sign

import com.adas.assistant.core.model.DetectedSignCandidate
import com.adas.assistant.core.model.SpeedLimitState
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot

data class SignTextToken(
    val text: String,
    val centerXNorm: Float = 0.5f,
    val centerYNorm: Float = 0.5f
)

data class SpeedSignConfig(
    val minConfirmations: Int = 2,
    val allowInstantHighConfidenceConfirm: Boolean = true,
    val confirmWindowMs: Long = 2_000L,
    val holdDurationMs: Long = 14_000L,
    val fadeTailMs: Long = 3_000L,
    val minFadeAlpha: Float = 0.60f,
    val debugCandidateHoldMs: Long = 170L,
    val emptyScanClearDebugMs: Long = 95L
)

/**
 * Pure-Kotlin traffic speed sign filter and temporal state tracker (V1.8):
 * - Accepts strictly standard speed limit signs: 20, 30, 40, 50, 60, 70, 80, 90, 100, 110, 120, 130.
 * - Supports zero-lag pre-OCR candidate box updates ([onFastCandidatesLocated]) so ADAY / ✓ boxes
 *   stay locked onto moving roadside signs in real time without lagging behind async ML Kit OCR.
 */
class SpeedSignTracker(
    private val config: SpeedSignConfig = SpeedSignConfig()
) {
    private var activeLimitKmh: Int? = null
    private var lastConfirmedAtMs: Long = -1L

    private var pendingLimitKmh: Int? = null
    private var pendingHits: Int = 0
    private var pendingFirstSeenMs: Long = -1L
    private var pendingLastSeenMs: Long = -1L

    private var latestDebugCandidates: List<DetectedSignCandidate> = emptyList()
    private var lastDebugCandidatesAtMs: Long = -1L

    /**
     * Immediately updates visual candidate coordinates (~2 ms after frame capture, before ML Kit OCR)
     * while preserving recently recognized speed labels on spatially matching boxes.
     */
    @Synchronized
    fun onFastCandidatesLocated(
        freshCandidates: List<DetectedSignCandidate>,
        timestampMs: Long
    ): SpeedLimitState {
        expireStaleState(timestampMs)

        if (freshCandidates.isNotEmpty()) {
            val prevList = latestDebugCandidates
            val prevRecent = lastDebugCandidatesAtMs >= 0L &&
                (timestampMs - lastDebugCandidatesAtMs) <= 280L

            val merged = if (prevRecent && prevList.any { it.recognizedSpeedKmh != null }) {
                freshCandidates.map { fresh ->
                    if (fresh.recognizedSpeedKmh != null) {
                        fresh
                    } else {
                        val carriedSpeed = findMatchingRecognizedSpeed(fresh, prevList)
                        if (carriedSpeed != null) {
                            fresh.copy(recognizedSpeedKmh = carriedSpeed)
                        } else {
                            fresh
                        }
                    }
                }
            } else {
                freshCandidates
            }
            latestDebugCandidates = merged
            lastDebugCandidatesAtMs = timestampMs
        } else if (lastDebugCandidatesAtMs >= 0L &&
            (timestampMs - lastDebugCandidatesAtMs) > config.emptyScanClearDebugMs
        ) {
            latestDebugCandidates = emptyList()
            lastDebugCandidatesAtMs = -1L
        }

        return buildState(timestampMs)
    }

    @Synchronized
    fun onFrameEvaluated(
        detectedSpeedKmh: Int?,
        timestampMs: Long,
        isHighConfidence: Boolean = false,
        debugCandidates: List<DetectedSignCandidate> = emptyList()
    ): SpeedLimitState {
        expireStaleState(timestampMs)

        if (debugCandidates.isNotEmpty()) {
            // Only overwrite debug positions if no newer fast-candidate frame has already arrived
            if (timestampMs >= lastDebugCandidatesAtMs) {
                latestDebugCandidates = debugCandidates
                lastDebugCandidatesAtMs = timestampMs
            } else if (detectedSpeedKmh != null) {
                // Attach newly recognized speed onto the newer fast-located box
                latestDebugCandidates = latestDebugCandidates.mapIndexed { idx, existing ->
                    if (idx == 0 && existing.recognizedSpeedKmh == null) {
                        existing.copy(recognizedSpeedKmh = detectedSpeedKmh)
                    } else {
                        existing
                    }
                }
            }
        } else if (lastDebugCandidatesAtMs >= 0L &&
            (timestampMs - lastDebugCandidatesAtMs) > config.emptyScanClearDebugMs
        ) {
            latestDebugCandidates = emptyList()
            lastDebugCandidatesAtMs = -1L
        }

        if (detectedSpeedKmh != null && detectedSpeedKmh in VALID_SPEED_LIMITS) {
            if (detectedSpeedKmh == activeLimitKmh) {
                lastConfirmedAtMs = timestampMs
                clearPending()
            } else if (config.allowInstantHighConfidenceConfirm && isHighConfidence) {
                activeLimitKmh = detectedSpeedKmh
                lastConfirmedAtMs = timestampMs
                clearPending()
            } else {
                val withinWindow = pendingLimitKmh == detectedSpeedKmh &&
                    pendingFirstSeenMs >= 0L &&
                    (timestampMs - pendingFirstSeenMs) <= config.confirmWindowMs

                if (withinWindow) {
                    pendingHits += 1
                    pendingLastSeenMs = timestampMs
                } else {
                    pendingLimitKmh = detectedSpeedKmh
                    pendingHits = 1
                    pendingFirstSeenMs = timestampMs
                    pendingLastSeenMs = timestampMs
                }

                if (pendingHits >= config.minConfirmations.coerceAtLeast(1)) {
                    activeLimitKmh = detectedSpeedKmh
                    lastConfirmedAtMs = timestampMs
                    clearPending()
                }
            }
        }

        return buildState(timestampMs)
    }

    @Synchronized
    fun currentState(timestampMs: Long): SpeedLimitState {
        expireStaleState(timestampMs)
        return buildState(timestampMs)
    }

    @Synchronized
    fun reset() {
        activeLimitKmh = null
        lastConfirmedAtMs = -1L
        latestDebugCandidates = emptyList()
        lastDebugCandidatesAtMs = -1L
        clearPending()
    }

    private fun findMatchingRecognizedSpeed(
        fresh: DetectedSignCandidate,
        previous: List<DetectedSignCandidate>
    ): Int? {
        val fCx = (fresh.normalizedBox.left + fresh.normalizedBox.right) * 0.5f
        val fCy = (fresh.normalizedBox.top + fresh.normalizedBox.bottom) * 0.5f
        var bestSpeed: Int? = null
        var bestDist = 0.11f
        for (prev in previous) {
            val speed = prev.recognizedSpeedKmh ?: continue
            val pCx = (prev.normalizedBox.left + prev.normalizedBox.right) * 0.5f
            val pCy = (prev.normalizedBox.top + prev.normalizedBox.bottom) * 0.5f
            val dist = hypot(fCx - pCx, fCy - pCy)
            if (dist < bestDist && abs(fresh.normalizedBox.width - prev.normalizedBox.width) < 0.08f) {
                bestDist = dist
                bestSpeed = speed
            }
        }
        return bestSpeed
    }

    private fun expireStaleState(timestampMs: Long) {
        if (activeLimitKmh != null && lastConfirmedAtMs >= 0L) {
            if ((timestampMs - lastConfirmedAtMs) > config.holdDurationMs) {
                activeLimitKmh = null
                lastConfirmedAtMs = -1L
            }
        }

        if (pendingLimitKmh != null && pendingLastSeenMs >= 0L) {
            if ((timestampMs - pendingLastSeenMs) > config.confirmWindowMs) {
                clearPending()
            }
        }

        if (latestDebugCandidates.isNotEmpty() && lastDebugCandidatesAtMs >= 0L) {
            if ((timestampMs - lastDebugCandidatesAtMs) > config.debugCandidateHoldMs) {
                latestDebugCandidates = emptyList()
                lastDebugCandidatesAtMs = -1L
            }
        }
    }

    private fun clearPending() {
        pendingLimitKmh = null
        pendingHits = 0
        pendingFirstSeenMs = -1L
        pendingLastSeenMs = -1L
    }

    private fun buildState(timestampMs: Long): SpeedLimitState {
        val visibleDebug = latestDebugCandidates
        val limit = activeLimitKmh ?: return SpeedLimitState(debugCandidates = visibleDebug)

        val elapsed = if (lastConfirmedAtMs >= 0L) {
            (timestampMs - lastConfirmedAtMs).coerceAtLeast(0L)
        } else {
            0L
        }
        val steadyWindow = (config.holdDurationMs - config.fadeTailMs).coerceAtLeast(0L)
        val alpha = if (elapsed <= steadyWindow || config.fadeTailMs <= 0L) {
            1.0f
        } else {
            val tailProgress = ((elapsed - steadyWindow).toFloat() / config.fadeTailMs.toFloat())
                .coerceIn(0f, 1f)
            (1.0f - tailProgress * (1.0f - config.minFadeAlpha))
                .coerceIn(config.minFadeAlpha, 1.0f)
        }

        return SpeedLimitState(
            activeLimitKmh = limit,
            lastDetectedAtMs = lastConfirmedAtMs.coerceAtLeast(0L),
            confidenceAlpha = alpha,
            debugCandidates = visibleDebug
        )
    }

    companion object {
        val VALID_SPEED_LIMITS: Set<Int> = setOf(
            20, 30, 40, 50, 60, 70, 80, 90, 100, 110, 120, 130
        )

        private val PURE_SPEED_DIGITS_REGEX = Regex("^[1-9]\\d{1,2}$")
        private val LICENSE_PLATE_REGEX = Regex("\\b\\d{2}\\s*[a-zçğıöşü]{1,3}\\s*\\d{2,4}\\b")
        private val DISTANCE_OR_HUD_NOISE_REGEX = Regex(
            "(\\bfps\\b|\\bv\\d+[.,]\\d+\\b|\\d+[.,]\\d+|\\b\\d+\\s*m\\b|\\b[deo][-\\s]?\\d{1,3}\\b)"
        )

        fun parseSpeedLimitText(rawText: String): Int? {
            if (rawText.isBlank()) return null
            val tokens = rawText
                .lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map { SignTextToken(text = it, centerXNorm = 0.5f, centerYNorm = 0.5f) }
            return parseSpeedLimitFromTokens(tokens)
        }

        fun parseSpeedLimitFromTokens(tokens: List<SignTextToken>): Int? {
            if (tokens.isEmpty()) return null

            val combinedLower = tokens.joinToString(separator = " ") { it.text }
                .lowercase(Locale.ROOT)
                .trim()
            if (combinedLower.isEmpty()) return null

            if (LICENSE_PLATE_REGEX.containsMatchIn(combinedLower) ||
                DISTANCE_OR_HUD_NOISE_REGEX.containsMatchIn(combinedLower)
            ) {
                return null
            }

            var bestSpeed: Int? = null
            var bestCenterDist = Float.POSITIVE_INFINITY

            for (token in tokens) {
                if (token.centerXNorm !in 0.05f..0.95f || token.centerYNorm !in 0.05f..0.95f) {
                    continue
                }

                val cleaned = token.text.trim()
                if (cleaned.isEmpty()) continue

                val lower = cleaned.lowercase(Locale.ROOT)
                if (lower == "km" || lower == "km/s" || lower == "km/h") {
                    continue
                }

                val normalized = normalizeTrailingZeroGlyphs(cleaned.replace(" ", ""))

                if (normalized.any { it.isLetter() || it == '.' || it == ',' || it == '-' || it == '/' || it == ':' }) {
                    return null
                }

                if (!PURE_SPEED_DIGITS_REGEX.matches(normalized)) {
                    continue
                }

                val parsed = normalized.toIntOrNull() ?: continue
                if (parsed !in VALID_SPEED_LIMITS) {
                    continue
                }

                val dist = hypot(token.centerXNorm - 0.5f, token.centerYNorm - 0.5f)
                if (dist < bestCenterDist) {
                    bestCenterDist = dist
                    bestSpeed = parsed
                }
            }

            return bestSpeed
        }

        private fun normalizeTrailingZeroGlyphs(compact: String): String {
            if (compact.length !in 2..3) return compact
            val first = compact[0]
            if (first !in '1'..'9') return compact
            val sb = StringBuilder(compact.length)
            sb.append(first)
            for (i in 1 until compact.length) {
                val ch = compact[i]
                sb.append(if (ch == 'O' || ch == 'o') '0' else ch)
            }
            return sb.toString()
        }
    }
}
