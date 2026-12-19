package com.adas.assistant.core.audio

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.speech.tts.TextToSpeech
import com.adas.assistant.core.model.AdasAlert
import com.adas.assistant.core.model.AlertType
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Synthesizes 3 soft, modern, non-fatiguing ADAS warning tone patterns (~56% volume, short warm pulses)
 * without external audio assets, backed by state-change + escalation cooldowns and lifecycle cleanup:
 * - FCW (Forward Collision): Short soft double pulse (1st on entry, >= 5s steady hold, 2s only if <7m or closing >2.5m).
 * - LDW (Lane Departure): Soft short dual ack tone (2.6s cooldown).
 * - TSR (Overspeed): Gentle single soft pip (immediate on 1st exceedance, 6.0s repeat cap).
 */
class AlertSoundManager(context: Context) : TextToSpeech.OnInitListener {

    private val appContext = context.applicationContext
    private val audioLock = Any()

    private val cooldownTracker = AlertCooldownTracker.withDrivingDefaults()

    private var alertToneGenerator: ToneGenerator? = null
    private var softToneGenerator: ToneGenerator? = null
    private var scheduler: ScheduledExecutorService? = null
    private var pendingSecondPulse: ScheduledFuture<*>? = null

    private var tts: TextToSpeech? = null

    @Volatile
    private var isTtsReady = false

    @Volatile
    private var isAppInForeground = true

    @Volatile
    private var urgentFcwActiveUntilMs = 0L

    @Volatile
    private var activePriorityToneUntilMs = 0L

    init {
        ensureAudioReadyAsync()
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            isTtsReady = false
            return
        }
        synchronized(audioLock) {
            if (!isAppInForeground) return
            val engine = tts ?: return
            val turkish = Locale.forLanguageTag("tr-TR")
            val langResult = engine.setLanguage(turkish)
            isTtsReady = langResult != TextToSpeech.LANG_MISSING_DATA &&
                langResult != TextToSpeech.LANG_NOT_SUPPORTED
            if (isTtsReady) {
                engine.setSpeechRate(1.08f)
            }
        }
    }

    fun triggerAlert(alert: AdasAlert, isMuted: Boolean) {
        if (isMuted || !isAppInForeground || alert.type == AlertType.NONE) return

        val shouldPlay = when (alert.type) {
            AlertType.FORWARD_COLLISION -> {
                cooldownTracker.shouldTriggerFcwWithEscalation(alert.distanceMeters)
            }
            else -> cooldownTracker.shouldTrigger(alert.type)
        }
        if (!shouldPlay) return

        when (alert.type) {
            AlertType.FORWARD_COLLISION -> playModernFcwDoubleTone()
            AlertType.LANE_DEPARTURE_LEFT,
            AlertType.LANE_DEPARTURE_RIGHT -> playSoftLdwDualTone()
            AlertType.OVERSPEED -> playSoftOverspeedSingleBeep()
            AlertType.NONE -> Unit
        }
    }

    fun onCollisionDangerCleared() {
        cooldownTracker.onFcwDangerCleared()
    }

    fun resetOverspeedCooldown() {
        cooldownTracker.clearCooldown(AlertType.OVERSPEED)
    }

    fun testAudioAlert() {
        if (!isAppInForeground) return
        playSoftLdwDualTone()
        speakTurkish("ADAS sesli uyarı sistemi aktif.")
    }

    fun onAppForegrounded() {
        isAppInForeground = true
        ensureAudioReadyAsync()
    }

    fun onAppBackgrounded() {
        isAppInForeground = false
        releaseAudioResourcesInternal()
    }

    fun release() {
        isAppInForeground = false
        cooldownTracker.reset()
        releaseAudioResourcesInternal()
    }

    private fun ensureAudioReadyAsync() {
        synchronized(audioLock) {
            if (!isAppInForeground) return
            val exec = getOrCreateSchedulerLocked()
            exec.execute {
                synchronized(audioLock) {
                    if (!isAppInForeground) return@execute
                    ensureToneGeneratorsLocked()
                    if (tts == null) {
                        try {
                            tts = TextToSpeech(appContext, this)
                        } catch (_: Throwable) {
                            isTtsReady = false
                        }
                    }
                }
            }
        }
    }

    private fun playModernFcwDoubleTone() {
        val now = System.currentTimeMillis()
        urgentFcwActiveUntilMs = now + 210L
        activePriorityToneUntilMs = now + 210L

        synchronized(audioLock) {
            if (!isAppInForeground) return
            pendingSecondPulse?.cancel(false)
            val exec = getOrCreateSchedulerLocked()
            exec.execute {
                synchronized(audioLock) {
                    if (!isAppInForeground) return@execute
                    ensureToneGeneratorsLocked()
                    try {
                        softToneGenerator?.stopTone()
                        alertToneGenerator?.stopTone()
                        alertToneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 58)
                    } catch (_: RuntimeException) {
                        // Ignore transient audio hardware error
                    }
                }
            }
            pendingSecondPulse = try {
                exec.schedule(
                    {
                        synchronized(audioLock) {
                            if (!isAppInForeground) return@schedule
                            try {
                                alertToneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 62)
                            } catch (_: RuntimeException) {
                                // Ignore transient audio hardware error
                            }
                        }
                    },
                    118L,
                    TimeUnit.MILLISECONDS
                )
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun playSoftLdwDualTone() {
        val now = System.currentTimeMillis()
        if (now < urgentFcwActiveUntilMs) return
        activePriorityToneUntilMs = now + 230L

        synchronized(audioLock) {
            if (!isAppInForeground) return
            pendingSecondPulse?.cancel(false)
            val exec = getOrCreateSchedulerLocked()
            exec.execute {
                synchronized(audioLock) {
                    if (!isAppInForeground || System.currentTimeMillis() < urgentFcwActiveUntilMs) {
                        return@execute
                    }
                    ensureToneGeneratorsLocked()
                    try {
                        softToneGenerator?.stopTone()
                        alertToneGenerator?.stopTone()
                        alertToneGenerator?.startTone(ToneGenerator.TONE_PROP_ACK, 56)
                    } catch (_: RuntimeException) {
                        // Ignore transient audio hardware error
                    }
                }
            }
            pendingSecondPulse = try {
                exec.schedule(
                    {
                        synchronized(audioLock) {
                            if (!isAppInForeground || System.currentTimeMillis() < urgentFcwActiveUntilMs) {
                                return@schedule
                            }
                            try {
                                alertToneGenerator?.startTone(ToneGenerator.TONE_PROP_ACK, 56)
                            } catch (_: RuntimeException) {
                                // Ignore transient audio hardware error
                            }
                        }
                    },
                    142L,
                    TimeUnit.MILLISECONDS
                )
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun playSoftOverspeedSingleBeep() {
        val now = System.currentTimeMillis()
        if (now < activePriorityToneUntilMs) return

        synchronized(audioLock) {
            if (!isAppInForeground) return
            val exec = getOrCreateSchedulerLocked()
            exec.execute {
                synchronized(audioLock) {
                    if (!isAppInForeground || System.currentTimeMillis() < activePriorityToneUntilMs) {
                        return@execute
                    }
                    ensureToneGeneratorsLocked()
                    try {
                        softToneGenerator?.startTone(ToneGenerator.TONE_PROP_ACK, 72)
                    } catch (_: RuntimeException) {
                        // Ignore transient audio hardware error
                    }
                }
            }
        }
    }

    private fun speakTurkish(phrase: String) {
        if (!isAppInForeground || !isTtsReady || phrase.isBlank()) return
        synchronized(audioLock) {
            try {
                tts?.speak(
                    phrase,
                    TextToSpeech.QUEUE_FLUSH,
                    null,
                    "adas_alert_${System.currentTimeMillis()}"
                )
            } catch (_: Throwable) {
                // Ignore TTS engine failure
            }
        }
    }

    private fun ensureToneGeneratorsLocked() {
        if (alertToneGenerator == null) {
            alertToneGenerator = createToneGeneratorSafe(ALERT_TONE_VOLUME)
        }
        if (softToneGenerator == null) {
            softToneGenerator = createToneGeneratorSafe(SOFT_OVERSPEED_TONE_VOLUME)
        }
    }

    private fun createToneGeneratorSafe(volume: Int): ToneGenerator? {
        return try {
            ToneGenerator(AudioManager.STREAM_MUSIC, volume)
        } catch (_: RuntimeException) {
            try {
                ToneGenerator(AudioManager.STREAM_ALARM, volume)
            } catch (_: RuntimeException) {
                null
            }
        }
    }

    private fun getOrCreateSchedulerLocked(): ScheduledExecutorService {
        val current = scheduler
        if (current != null && !current.isShutdown) return current
        val created = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "adas-audio-tones").apply { isDaemon = true }
        }
        scheduler = created
        return created
    }

    private fun releaseAudioResourcesInternal() {
        synchronized(audioLock) {
            pendingSecondPulse?.cancel(false)
            pendingSecondPulse = null

            try {
                alertToneGenerator?.stopTone()
                alertToneGenerator?.release()
            } catch (_: Throwable) {
                // Ignore audio release error
            }
            alertToneGenerator = null

            try {
                softToneGenerator?.stopTone()
                softToneGenerator?.release()
            } catch (_: Throwable) {
                // Ignore audio release error
            }
            softToneGenerator = null

            try {
                tts?.stop()
                tts?.shutdown()
            } catch (_: Throwable) {
                // Ignore TTS shutdown error
            }
            tts = null
            isTtsReady = false

            try {
                scheduler?.shutdownNow()
            } catch (_: Throwable) {
                // Ignore executor shutdown error
            }
            scheduler = null
        }
    }

    companion object {
        // Soft, modern ~56% volume (never piercing) and gentle ~40% overspeed chime
        private const val ALERT_TONE_VOLUME = 56
        private const val SOFT_OVERSPEED_TONE_VOLUME = 40
    }
}
