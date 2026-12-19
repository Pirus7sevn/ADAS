package com.adas.assistant

import android.Manifest
import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.adas.assistant.core.permissions.PermissionUtils
import com.adas.assistant.ui.AdasViewModel
import com.adas.assistant.ui.HudScreen
import com.adas.assistant.ui.theme.AdasHudTheme

class MainActivity : ComponentActivity() {

    private val viewModel: AdasViewModel by viewModels {
        (application as AdasApplication).container.viewModelFactory()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        configureImmersiveDrivingMode()

        setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            val lifecycleOwner = LocalLifecycleOwner.current

            val permissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestMultiplePermissions()
            ) {
                syncPermissions()
            }

            val audioPermissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission()
            ) { granted ->
                viewModel.onAudioPermissionResult(granted)
            }

            var hasAutoRequestedMediaPermission by rememberSaveable { mutableStateOf(false) }
            val mediaVideoPermissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission()
            ) { granted ->
                viewModel.onMediaReadPermissionResult(granted)
            }

            val scopedDeleteLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.StartIntentSenderForResult()
            ) { result ->
                viewModel.onSystemDeleteRequestResult(result.resultCode == Activity.RESULT_OK)
            }

            LaunchedEffect(uiState.pendingDeleteIntentSender) {
                val sender = uiState.pendingDeleteIntentSender
                if (sender != null) {
                    viewModel.consumePendingDeleteIntentSender()
                    try {
                        scopedDeleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
                    } catch (_: Throwable) {
                        viewModel.onSystemDeleteRequestResult(false)
                    }
                }
            }

            val videoPickerLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.PickVisualMedia()
            ) { uri: Uri? ->
                if (uri != null) {
                    viewModel.onVideoSelected(uri, resolveDisplayName(uri))
                }
            }

            LaunchedEffect(Unit) {
                syncPermissions()
                if (!PermissionUtils.hasCameraPermission(this@MainActivity) ||
                    !PermissionUtils.hasLocationPermission(this@MainActivity)
                ) {
                    permissionLauncher.launch(PermissionUtils.requiredPermissions)
                }
            }

            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_START -> {
                            viewModel.onAppForegrounded()
                        }
                        Lifecycle.Event.ON_RESUME -> {
                            syncPermissions()
                            configureImmersiveDrivingMode()
                        }
                        Lifecycle.Event.ON_STOP -> {
                            viewModel.onAppBackgrounded()
                        }
                        else -> Unit
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose {
                    lifecycleOwner.lifecycle.removeObserver(observer)
                }
            }

            AdasHudTheme {
                HudScreen(
                    uiState = uiState,
                    frameConsumer = viewModel.frameConsumer,
                    dashcamController = viewModel.dashcamController,
                    dashcamMediaRepository = viewModel.dashcamMediaRepository,
                    onRequestPermissions = {
                        permissionLauncher.launch(PermissionUtils.requiredPermissions)
                    },
                    onModeSelected = viewModel::setInputMode,
                    onOpenRecordedVideosClick = {
                        val opened = viewModel.requestOpenRecordedVideos()
                        if (opened &&
                            !PermissionUtils.hasMediaVideoReadPermission(this@MainActivity) &&
                            !hasAutoRequestedMediaPermission
                        ) {
                            hasAutoRequestedMediaPermission = true
                            mediaVideoPermissionLauncher.launch(
                                PermissionUtils.mediaVideoReadPermission()
                            )
                        }
                    },
                    onCloseRecordedVideosClick = viewModel::closeRecordedVideos,
                    onRefreshRecordedVideosClick = viewModel::refreshRecordedVideos,
                    onRequestMediaReadPermissionClick = {
                        mediaVideoPermissionLauncher.launch(
                            PermissionUtils.mediaVideoReadPermission()
                        )
                    },
                    onWatchRecordedVideoClick = viewModel::openRecordedVideoInPlayer,
                    onCloseRecordedPlayerClick = viewModel::closeRecordedVideoPlayer,
                    onTestRecordedVideoInAdasClick = viewModel::testRecordedVideoInAdas,
                    onRequestDeleteRecordedVideoClick = viewModel::requestDeleteRecordedVideo,
                    onConfirmDeleteRecordedVideoClick = viewModel::confirmDeleteRecordedVideo,
                    onDismissDeleteRecordedVideoClick = viewModel::dismissDeleteRecordedVideoDialog,
                    onToggleDashcamRecord = viewModel::toggleDashcamRecording,
                    onDashcamConfigChanged = viewModel::updateDashcamConfig,
                    onDashcamRecordingLockedNotice = viewModel::notifyDashcamLockedDuringRecording,
                    onDashcamAudioToggleRequested = { enableAudio ->
                        if (!enableAudio) {
                            viewModel.setDashcamAudioRecordingEnabled(false)
                        } else if (PermissionUtils.hasAudioRecordPermission(this@MainActivity)) {
                            viewModel.setDashcamAudioRecordingEnabled(true)
                        } else {
                            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    onPickVideoClick = {
                        videoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                        )
                    },
                    onToggleVideoPlayPause = viewModel::toggleVideoPlayback,
                    onToggleLaneTracking = viewModel::toggleLaneTracking,
                    onSetLaneTrackingEnabled = viewModel::setLaneTrackingEnabled,
                    onRecalibrateLaneCenter = viewModel::recalibrateLaneCenter,
                    onSetTrafficSignEnabled = viewModel::setTrafficSignEnabled,
                    onSimulatedSpeedToggle = viewModel::setSimulatedSpeedEnabled,
                    onSimulatedSpeedChanged = viewModel::setSimulatedSpeedKmh,
                    onToggleAudioMute = viewModel::toggleAudioMute,
                    onSetAudioAlertsEnabled = viewModel::setAudioAlertsEnabled,
                    onSetDebugOverlayEnabled = viewModel::setDebugOverlayEnabled,
                    onSetSupervisorEnabled = viewModel::setSupervisorEnabled,
                    onResetDrivingSummary = viewModel::resetDrivingSummary,
                    onToggleModuleStatus = viewModel::toggleModuleStatusVisibility,
                    onToggleTestPanel = viewModel::toggleTestPanel,
                    onTestAudioClick = viewModel::triggerAudioSelfTest,
                    onClearAlert = viewModel::clearActiveAlert,
                    onClearSupervisorToast = viewModel::clearSupervisorDebugToast,
                    onFpsUpdated = viewModel::onFpsUpdated,
                    onVideoViewportChanged = viewModel::onVideoViewportChanged,
                    onCameraError = viewModel::onCameraError
                )
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            configureImmersiveDrivingMode()
        }
    }

    private fun syncPermissions() {
        viewModel.updatePermissions(
            hasCamera = PermissionUtils.hasCameraPermission(this),
            hasLocation = PermissionUtils.hasLocationPermission(this),
            hasAudioRecord = PermissionUtils.hasAudioRecordPermission(this),
            hasMediaRead = PermissionUtils.hasMediaVideoReadPermission(this)
        )
    }

    private fun configureImmersiveDrivingMode() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else null
                    } else {
                        null
                    }
                }
        } catch (_: Exception) {
            uri.lastPathSegment
        }
    }
}
