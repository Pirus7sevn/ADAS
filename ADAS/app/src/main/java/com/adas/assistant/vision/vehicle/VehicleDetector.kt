package com.adas.assistant.vision.vehicle

import android.content.Context
import android.graphics.Bitmap
import com.adas.assistant.core.model.DetectedVehicle
import com.adas.assistant.core.model.NormalizedRect
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import java.io.IOException
import kotlin.math.max
import kotlin.math.min

class VehicleDetector(
    context: Context,
    private val distanceEstimator: DistanceEstimator = DistanceEstimator(),
    private val preferGpuDelegate: Boolean = false
) {
    private val appContext = context.applicationContext
    private val detectorLock = Any()

    @Volatile
    private var detector: ObjectDetector? = null

    @Volatile
    private var activeDelegate: Delegate = Delegate.CPU

    @Volatile
    private var activeAssetPath: String? = null

    @Volatile
    private var smoothedSceneLuma: Float = 128f

    @Volatile
    var isLowLightAdapted: Boolean = false
        private set

    @Volatile
    var lastAmbientLuma: Int = 128
        private set

    var isModelAvailable: Boolean = false
        private set

    var statusMessage: String? = null
        private set

    init {
        initializeDetector()
    }

    private fun initializeDetector() {
        val assetPath = resolveAvailableAssetPath()
        activeAssetPath = assetPath
        if (assetPath == null) {
            isModelAvailable = false
            statusMessage = "Model eksik: app/src/main/assets/models/efficientdet_lite0.tflite"
            return
        }

        if (preferGpuDelegate) {
            val gpuDetector = createWithDelegate(assetPath, Delegate.GPU)
            if (gpuDetector != null) {
                detector = gpuDetector
                activeDelegate = Delegate.GPU
                isModelAvailable = true
                statusMessage = null
                return
            }
        }

        val cpuDetector = createWithDelegate(assetPath, Delegate.CPU)
        if (cpuDetector != null) {
            detector = cpuDetector
            activeDelegate = Delegate.CPU
            isModelAvailable = true
            statusMessage = null
        } else {
            isModelAvailable = false
            statusMessage = "Model yüklenemedi: CPU delegate başlatılamadı"
        }
    }

    private fun createWithDelegate(assetPath: String, delegate: Delegate): ObjectDetector? {
        return try {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath(assetPath)
                .setDelegate(delegate)
                .build()

            val options = ObjectDetector.ObjectDetectorOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.IMAGE)
                .setMaxResults(MAX_RAW_DETECTIONS)
                .setScoreThreshold(MODEL_BASE_SCORE_THRESHOLD)
                .build()

            ObjectDetector.createFromOptions(appContext, options)
        } catch (_: Throwable) {
            null
        }
    }

    fun detectVehicles(bitmap: Bitmap): List<DetectedVehicle> {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return emptyList()

        val argbBitmap = if (bitmap.config == Bitmap.Config.ARGB_8888) {
            bitmap
        } else {
            try {
                bitmap.copy(Bitmap.Config.ARGB_8888, false)
            } catch (_: Throwable) {
                null
            } ?: return emptyList()
        }

        return try {
            val measuredLuma = measureSceneLuminance(argbBitmap)
            smoothedSceneLuma = smoothedSceneLuma * 0.75f + measuredLuma * 0.25f
            val lowLightNow = evaluateLowLightState(isLowLightAdapted, smoothedSceneLuma)
            isLowLightAdapted = lowLightNow
            lastAmbientLuma = smoothedSceneLuma.toInt().coerceIn(0, 255)

            val result = synchronized(detectorLock) {
                val activeDetector = detector ?: return@synchronized null
                try {
                    val mpImage = BitmapImageBuilder(argbBitmap).build()
                    activeDetector.detect(mpImage)
                } catch (_: Throwable) {
                    if (activeDelegate != Delegate.CPU) {
                        fallbackToCpuLocked()
                        val cpuDetector = detector ?: return@synchronized null
                        try {
                            val retryImage = BitmapImageBuilder(argbBitmap).build()
                            cpuDetector.detect(retryImage)
                        } catch (_: Throwable) {
                            null
                        }
                    } else {
                        null
                    }
                }
            } ?: return emptyList()

            val imgWidth = argbBitmap.width.toFloat()
            val imgHeight = argbBitmap.height.toFloat()

            val rawCandidates = result.detections()
                .mapNotNull { detection ->
                    val topCategory = detection.categories().firstOrNull() ?: return@mapNotNull null
                    val rawLabel = topCategory.categoryName().lowercase().trim()
                    if (rawLabel !in VEHICLE_LABELS) return@mapNotNull null

                    val box = detection.boundingBox()
                    val boxHeightPx = (box.bottom - box.top).coerceAtLeast(0f)
                    if (boxHeightPx <= 1f || box.width() <= 1f) return@mapNotNull null

                    val normalized = NormalizedRect(
                        left = (box.left / imgWidth).coerceIn(0f, 1f),
                        top = (box.top / imgHeight).coerceIn(0f, 1f),
                        right = (box.right / imgWidth).coerceIn(0f, 1f),
                        bottom = (box.bottom / imgHeight).coerceIn(0f, 1f)
                    )
                    if (!isPlausibleVehicleBox(normalized)) return@mapNotNull null

                    val centerX = (normalized.left + normalized.right) * 0.5f
                    val isEgoCorridor = centerX in EGO_CORRIDOR_MIN_X..EGO_CORRIDOR_MAX_X
                    val minRequiredScore = resolveClassScoreThreshold(
                        rawLabel = rawLabel,
                        isEgoCorridor = isEgoCorridor,
                        isLowLight = lowLightNow
                    )
                    if (topCategory.score() < minRequiredScore) return@mapNotNull null

                    val distanceMeters = distanceEstimator.estimateDistanceMeters(
                        vehicleLabel = rawLabel,
                        boxHeightPx = boxHeightPx,
                        imageHeightPx = argbBitmap.height
                    )

                    DetectedVehicle(
                        label = rawLabel,
                        displayLabel = toTurkishLabel(rawLabel),
                        confidence = topCategory.score(),
                        normalizedBox = normalized,
                        distanceMeters = distanceMeters,
                        zone = distanceEstimator.classifyZone(distanceMeters)
                    )
                }

            applyClassAgnosticNms(rawCandidates, CLASS_AGNOSTIC_NMS_IOU_THRESHOLD)
                .sortedBy { it.distanceMeters }
        } finally {
            if (argbBitmap !== bitmap && !argbBitmap.isRecycled) {
                argbBitmap.recycle()
            }
        }
    }

    /**
     * Samples a lightweight 16x10 grid across the driving scene (y: 22%..86%, x: 10%..90%)
     * in <0.02 ms with zero heap allocations to detect tunnel / night driving conditions.
     */
    private fun measureSceneLuminance(bitmap: Bitmap): Float {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 8 || h < 8) return 128f

        var lumaSum = 0L
        var count = 0
        val cols = 16
        val rows = 10
        for (ry in 0 until rows) {
            val py = ((0.22f + (0.64f * ry) / (rows - 1)) * (h - 1)).toInt().coerceIn(0, h - 1)
            for (cx in 0 until cols) {
                val px = ((0.10f + (0.80f * cx) / (cols - 1)) * (w - 1)).toInt().coerceIn(0, w - 1)
                val argb = bitmap.getPixel(px, py)
                val r = (argb shr 16) and 0xFF
                val g = (argb shr 8) and 0xFF
                val b = argb and 0xFF
                lumaSum += (77 * r + 150 * g + 29 * b) shr 8
                count++
            }
        }
        return if (count > 0) lumaSum.toFloat() / count.toFloat() else 128f
    }

    private fun fallbackToCpuLocked() {
        try {
            detector?.close()
        } catch (_: Throwable) {
            // Ignore close failure on broken delegate
        }
        detector = null
        val path = activeAssetPath ?: return
        val cpuDetector = createWithDelegate(path, Delegate.CPU)
        if (cpuDetector != null) {
            detector = cpuDetector
            activeDelegate = Delegate.CPU
        } else {
            isModelAvailable = false
            statusMessage = "Model CPU yedek modunda başlatılamadı"
        }
    }

    private fun resolveAvailableAssetPath(): String? {
        for (candidate in MODEL_ASSET_CANDIDATES) {
            try {
                appContext.assets.open(candidate).use {
                    return candidate
                }
            } catch (_: IOException) {
                // Check next candidate path
            }
        }
        return null
    }

    fun close() {
        synchronized(detectorLock) {
            try {
                detector?.close()
            } catch (_: Throwable) {
                // Ignore cleanup exception
            }
            detector = null
        }
    }

    companion object {
        private const val MODEL_BASE_SCORE_THRESHOLD = 0.32f
        const val NORMAL_EGO_CAR_SCORE_THRESHOLD = 0.40f
        const val NORMAL_SIDE_CAR_SCORE_THRESHOLD = 0.45f
        const val LOW_LIGHT_EGO_CAR_SCORE_THRESHOLD = 0.33f
        const val LOW_LIGHT_SIDE_CAR_SCORE_THRESHOLD = 0.36f
        private const val TRUCK_BUS_MIN_SCORE_THRESHOLD = 0.52f
        private const val LOW_LIGHT_EGO_TRUCK_BUS_SCORE_THRESHOLD = 0.48f
        const val LOW_LIGHT_ENTER_LUMA = 72f
        const val LOW_LIGHT_EXIT_LUMA = 84f
        private const val EGO_CORRIDOR_MIN_X = 0.36f
        private const val EGO_CORRIDOR_MAX_X = 0.64f
        private const val MAX_RAW_DETECTIONS = 16
        const val CLASS_AGNOSTIC_NMS_IOU_THRESHOLD = 0.30f
        const val NESTED_CONTAINMENT_THRESHOLD = 0.55f
        private const val MIN_VEHICLE_GROUND_BOTTOM_Y = 0.48f
        private const val MAX_DUAL_EDGE_FAKE_WIDTH = 0.75f
        private const val LEFT_EDGE_TOUCH_MAX_X = 0.08f
        private const val RIGHT_EDGE_TOUCH_MIN_X = 0.92f

        private val VEHICLE_LABELS = setOf("car", "truck", "bus", "motorcycle")
        private val MODEL_ASSET_CANDIDATES = listOf(
            "models/efficientdet_lite0.tflite",
            "efficientdet_lite0.tflite"
        )

        fun evaluateLowLightState(currentlyLowLight: Boolean, smoothedLuma: Float): Boolean {
            return when {
                !currentlyLowLight && smoothedLuma < LOW_LIGHT_ENTER_LUMA -> true
                currentlyLowLight && smoothedLuma > LOW_LIGHT_EXIT_LUMA -> false
                else -> currentlyLowLight
            }
        }

        fun resolveClassScoreThreshold(
            rawLabel: String,
            isEgoCorridor: Boolean,
            isLowLight: Boolean
        ): Float {
            return when (rawLabel.lowercase()) {
                "truck", "bus" -> {
                    if (isLowLight && isEgoCorridor) {
                        LOW_LIGHT_EGO_TRUCK_BUS_SCORE_THRESHOLD
                    } else {
                        TRUCK_BUS_MIN_SCORE_THRESHOLD
                    }
                }
                "motorcycle" -> {
                    if (isLowLight) {
                        if (isEgoCorridor) 0.34f else 0.38f
                    } else {
                        if (isEgoCorridor) NORMAL_EGO_CAR_SCORE_THRESHOLD else NORMAL_SIDE_CAR_SCORE_THRESHOLD
                    }
                }
                else -> {
                    if (isLowLight) {
                        if (isEgoCorridor) LOW_LIGHT_EGO_CAR_SCORE_THRESHOLD else LOW_LIGHT_SIDE_CAR_SCORE_THRESHOLD
                    } else {
                        if (isEgoCorridor) NORMAL_EGO_CAR_SCORE_THRESHOLD else NORMAL_SIDE_CAR_SCORE_THRESHOLD
                    }
                }
            }
        }

        fun toTurkishLabel(label: String): String {
            return when (label.lowercase()) {
                "car" -> "ARABA"
                "truck" -> "KAMYON"
                "bus" -> "OTOBÜS"
                "motorcycle" -> "MOTOSİKLET"
                else -> label.uppercase()
            }
        }

        /**
         * Rejects floating non-road objects (bottom < 0.48) and full-windshield / hood false-positive
         * boxes that touch BOTH left (<0.08) and right (>0.92) frame edges with >75% width, while
         * keeping large real semi-trucks/TIRs entering from one side of the frame.
         */
        fun isPlausibleVehicleBox(box: NormalizedRect): Boolean {
            if (box.width <= 0.01f || box.height <= 0.01f) return false
            if (box.bottom < MIN_VEHICLE_GROUND_BOTTOM_Y) return false
            val touchesBothEdges = box.left < LEFT_EDGE_TOUCH_MAX_X &&
                box.right > RIGHT_EDGE_TOUCH_MIN_X
            if (touchesBothEdges && box.width > MAX_DUAL_EDGE_FAKE_WIDTH) return false
            return true
        }

        /**
         * Suppresses overlapping multi-class detections (e.g. CAR + TRUCK + BUS on one sedan),
         * retaining strictly the single highest-confidence box whenever IoU > [iouThreshold]
         * or one box is > 55% contained inside another.
         */
        fun applyClassAgnosticNms(
            candidates: List<DetectedVehicle>,
            iouThreshold: Float = CLASS_AGNOSTIC_NMS_IOU_THRESHOLD
        ): List<DetectedVehicle> {
            val plausible = candidates.filter { isPlausibleVehicleBox(it.normalizedBox) }
            if (plausible.size <= 1) return plausible
            val sorted = plausible.sortedByDescending { it.confidence }
            val kept = ArrayList<DetectedVehicle>(sorted.size)

            for (cand in sorted) {
                var suppressed = false
                for (existing in kept) {
                    val iou = computeIoU(cand.normalizedBox, existing.normalizedBox)
                    if (iou > iouThreshold ||
                        computeMinAreaContainment(cand.normalizedBox, existing.normalizedBox) > NESTED_CONTAINMENT_THRESHOLD
                    ) {
                        suppressed = true
                        break
                    }
                }
                if (!suppressed) {
                    kept.add(cand)
                }
            }
            return kept
        }

        internal fun computeIoU(a: NormalizedRect, b: NormalizedRect): Float {
            val interArea = intersectionArea(a, b)
            if (interArea <= 0f) return 0f
            val unionArea = a.width * a.height + b.width * b.height - interArea
            return if (unionArea > 0f) interArea / unionArea else 0f
        }

        internal fun computeMinAreaContainment(a: NormalizedRect, b: NormalizedRect): Float {
            val interArea = intersectionArea(a, b)
            if (interArea <= 0f) return 0f
            val minArea = min(a.width * a.height, b.width * b.height)
            return if (minArea > 0f) interArea / minArea else 0f
        }

        private fun intersectionArea(a: NormalizedRect, b: NormalizedRect): Float {
            val interLeft = max(a.left, b.left)
            val interTop = max(a.top, b.top)
            val interRight = min(a.right, b.right)
            val interBottom = min(a.bottom, b.bottom)
            return (interRight - interLeft).coerceAtLeast(0f) *
                (interBottom - interTop).coerceAtLeast(0f)
        }
    }
}
