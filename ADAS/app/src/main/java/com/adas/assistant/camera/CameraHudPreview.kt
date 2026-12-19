package com.adas.assistant.camera

import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.doOnLayout
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.adas.assistant.camera.dashcam.DashcamRecorderController
import com.adas.assistant.core.model.DashcamConfig
import java.util.concurrent.Executors

@Composable
fun CameraHudPreview(
    onFpsUpdated: (Int) -> Unit,
    onCameraError: (String) -> Unit,
    modifier: Modifier = Modifier,
    frameConsumer: FrameConsumer? = null,
    dashcamController: DashcamRecorderController? = null,
    dashcamConfig: DashcamConfig = DashcamConfig(),
    isRecordingActive: Boolean = false
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val currentOnFpsUpdated by rememberUpdatedState(onFpsUpdated)
    val currentOnCameraError by rememberUpdatedState(onCameraError)
    val latestDashcamConfig by rememberUpdatedState(dashcamConfig)

    val previewView = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }

    // Freeze hardware pipeline key while actively recording so tweaking settings mid-recording
    // never interrupts or corrupts the active MP4 file; applies cleanly once recording stops.
    val desiredPipelineKey = Triple(
        dashcamConfig.resolution,
        dashcamConfig.fps to dashcamConfig.bitrateQuality,
        dashcamConfig.isStampEnabled
    )
    var activePipelineKey by remember { mutableStateOf(desiredPipelineKey) }
    if (!isRecordingActive && activePipelineKey != desiredPipelineKey) {
        activePipelineKey = desiredPipelineKey
    }

    var fallbackRebindNonce by remember { mutableIntStateOf(0) }

    val analysisExecutor = remember {
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "adas-camera-analysis").apply { isDaemon = true }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            dashcamController?.onCameraSurfaceDetached()
            analysisExecutor.shutdown()
        }
    }

    DisposableEffect(
        lifecycleOwner,
        previewView,
        frameConsumer,
        dashcamController,
        activePipelineKey,
        fallbackRebindNonce
    ) {
        var isDisposed = false
        var boundProvider: ProcessCameraProvider? = null
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)

        cameraProviderFuture.addListener(
            {
                if (isDisposed) return@addListener
                previewView.doOnLayout {
                    if (isDisposed) return@doOnLayout
                    try {
                        val cameraProvider = cameraProviderFuture.get()
                        boundProvider = cameraProvider

                        // Keep Preview strictly 16:9 WITHOUT a 720p ResolutionStrategy cap so
                        // CameraX StreamSharing never intersects VideoCapture down to 1280x720.
                        val previewResolutionSelector = ResolutionSelector.Builder()
                            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                            .build()

                        // Cap ImageAnalysis at <= 1280x720 (16:9) so simultaneous 1080p/4K VideoCapture
                        // shares the exact 16:9 sensor crop without forcing 4K RGBA copies on ADAS threads.
                        val analysisResolutionSelector = ResolutionSelector.Builder()
                            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                            .setResolutionStrategy(
                                ResolutionStrategy(
                                    Size(1280, 720),
                                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                                )
                            )
                            .build()

                        val preview = Preview.Builder()
                            .setResolutionSelector(previewResolutionSelector)
                            .build()
                            .also { it.surfaceProvider = previewView.surfaceProvider }

                        val imageAnalysis = ImageAnalysis.Builder()
                            .setResolutionSelector(analysisResolutionSelector)
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                            .build()
                            .also { analysis ->
                                analysis.setAnalyzer(
                                    analysisExecutor,
                                    AdasFrameAnalyzer(
                                        onFpsUpdated = { currentOnFpsUpdated(it) },
                                        frameConsumer = frameConsumer
                                    )
                                )
                            }

                        val viewPort = previewView.viewPort
                        if (dashcamController != null) {
                            dashcamController.bindCameraPipelineWithFallback(
                                cameraProvider = cameraProvider,
                                lifecycleOwner = lifecycleOwner,
                                cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA,
                                preview = preview,
                                imageAnalysis = imageAnalysis,
                                viewPort = viewPort,
                                config = latestDashcamConfig,
                                onRequestRebind = {
                                    if (!isDisposed) {
                                        fallbackRebindNonce++
                                    }
                                }
                            )
                        } else {
                            cameraProvider.unbindAll()
                            if (viewPort != null) {
                                val useCaseGroup = UseCaseGroup.Builder()
                                    .setViewPort(viewPort)
                                    .addUseCase(preview)
                                    .addUseCase(imageAnalysis)
                                    .build()
                                cameraProvider.bindToLifecycle(
                                    lifecycleOwner,
                                    CameraSelector.DEFAULT_BACK_CAMERA,
                                    useCaseGroup
                                )
                            } else {
                                cameraProvider.bindToLifecycle(
                                    lifecycleOwner,
                                    CameraSelector.DEFAULT_BACK_CAMERA,
                                    preview,
                                    imageAnalysis
                                )
                            }
                        }
                    } catch (ex: Exception) {
                        currentOnCameraError(ex.localizedMessage ?: "Kamera başlatılamadı.")
                    }
                }
            },
            ContextCompat.getMainExecutor(context)
        )

        onDispose {
            isDisposed = true
            if (dashcamController?.isRecordingActive != true) {
                try {
                    boundProvider?.unbindAll()
                } catch (_: Throwable) {
                    // Ignore unbind errors during teardown
                }
            }
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = modifier
    )
}
