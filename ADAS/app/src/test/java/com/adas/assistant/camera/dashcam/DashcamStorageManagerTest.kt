package com.adas.assistant.camera.dashcam

import com.adas.assistant.core.model.DashcamBitrateQuality
import com.adas.assistant.core.model.DashcamConfig
import com.adas.assistant.core.model.DashcamFps
import com.adas.assistant.core.model.DashcamRecordMode
import com.adas.assistant.core.model.DashcamResolution
import com.adas.assistant.core.model.DashcamStorageLimit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class DashcamStorageManagerTest {

    @Test
    fun `default DashcamConfig matches requested defaults`() {
        val cfg = DashcamConfig()
        assertEquals(DashcamResolution.FHD_1080P, cfg.resolution)
        assertEquals(DashcamFps.FPS_30, cfg.fps)
        assertEquals(DashcamBitrateQuality.BALANCED, cfg.bitrateQuality)
        assertEquals(DashcamRecordMode.MANUAL, cfg.recordMode)
        assertTrue(cfg.isStampEnabled)
        assertFalse(cfg.isAudioEnabled)
    }

    @Test
    fun `4K UHD dynamic bitrates scale accurately for 30 FPS and 60 FPS and 8 GB quota is supported`() {
        // 4K 30 FPS: ~22 Mbps / ~35 Mbps / ~50 Mbps
        assertEquals(
            22_000_000,
            DashcamBitrateQuality.ECONOMY.resolveBitrateBps(DashcamResolution.UHD_4K, DashcamFps.FPS_30)
        )
        assertEquals(
            35_000_000,
            DashcamBitrateQuality.BALANCED.resolveBitrateBps(DashcamResolution.UHD_4K, DashcamFps.FPS_30)
        )
        assertEquals(
            50_000_000,
            DashcamBitrateQuality.HIGH.resolveBitrateBps(DashcamResolution.UHD_4K, DashcamFps.FPS_30)
        )

        // 4K 60 FPS: ~35 Mbps / ~55 Mbps / ~75 Mbps
        assertEquals(
            35_000_000,
            DashcamBitrateQuality.ECONOMY.resolveBitrateBps(DashcamResolution.UHD_4K, DashcamFps.FPS_60)
        )
        assertEquals(
            55_000_000,
            DashcamBitrateQuality.BALANCED.resolveBitrateBps(DashcamResolution.UHD_4K, DashcamFps.FPS_60)
        )
        assertEquals(
            75_000_000,
            DashcamBitrateQuality.HIGH.resolveBitrateBps(DashcamResolution.UHD_4K, DashcamFps.FPS_60)
        )

        assertEquals(8L * 1024L * 1024L * 1024L, DashcamStorageLimit.GB_8.maxBytes)
        assertEquals("4K", DashcamResolution.UHD_4K.quickPopoverLabel)
    }

    @Test
    fun `file naming follows ADAS_yyyyMMdd_HHmmss_mp4 and handles same-second rollover`() {
        val fixedDate = Date(1_766_071_812_000L)
        val first = DashcamStorageManager.buildFileName(fixedDate)
        val secondSameSec = DashcamStorageManager.buildFileName(fixedDate)

        assertTrue(first.startsWith("ADAS_") && first.endsWith(".mp4"))
        assertTrue(DashcamStorageManager.isStrictlyOwnedDashcamClip(first, "Movies/ADAS_Dashcam/"))
        assertTrue(DashcamStorageManager.isStrictlyOwnedDashcamClip(secondSameSec, "Movies/ADAS_Dashcam"))
        assertFalse(first == secondSameSec)
    }

    @Test
    fun `quota pruning deletes only oldest owned clips inside Movies_ADAS_Dashcam and never touches external videos`() {
        val mb = 1024L * 1024L
        val clips = listOf(
            // Non-ADAS user video in another folder -> must NEVER be pruned even if oldest
            StoredDashcamClip(
                mediaId = 1L,
                displayName = "ADAS_20261201_100000.mp4",
                relativeOrFolderPath = "Movies/Camera/",
                sizeBytes = 300L * mb,
                dateAddedSec = 100L
            ),
            // Non-ADAS filename inside ADAS_Dashcam -> must NEVER be pruned
            StoredDashcamClip(
                mediaId = 2L,
                displayName = "family_trip.mp4",
                relativeOrFolderPath = "Movies/ADAS_Dashcam/",
                sizeBytes = 300L * mb,
                dateAddedSec = 110L
            ),
            // Owned ADAS clips (oldest -> newest): 220 MB + 200 MB + 180 MB = 600 MB (> 500 MB limit)
            StoredDashcamClip(
                mediaId = 10L,
                displayName = "ADAS_20261218_120000.mp4",
                relativeOrFolderPath = "Movies/ADAS_Dashcam/",
                sizeBytes = 220L * mb,
                dateAddedSec = 1_000L
            ),
            StoredDashcamClip(
                mediaId = 11L,
                displayName = "ADAS_20261218_120300.mp4",
                relativeOrFolderPath = "Movies/ADAS_Dashcam/",
                sizeBytes = 200L * mb,
                dateAddedSec = 1_180L
            ),
            StoredDashcamClip(
                mediaId = 12L,
                displayName = "ADAS_20261218_120600.mp4",
                relativeOrFolderPath = "Movies/ADAS_Dashcam/",
                sizeBytes = 180L * mb,
                dateAddedSec = 1_360L
            )
        )

        val prunedFor500Mb = DashcamStorageManager.selectClipsToPrune(
            existingClips = clips,
            maxStorageBytes = DashcamStorageLimit.MB_500.maxBytes,
            reserveBytes = 80L * mb
        )

        // Must never include mediaId 1 or 2; must prune oldest owned clip(s) first (mediaId 10)
        assertTrue(prunedFor500Mb.none { it.mediaId == 1L || it.mediaId == 2L })
        assertEquals(10L, prunedFor500Mb.first().mediaId)

        // Unlimited quota never prunes anything
        val prunedForUnlimited = DashcamStorageManager.selectClipsToPrune(
            existingClips = clips,
            maxStorageBytes = DashcamStorageLimit.UNLIMITED.maxBytes,
            reserveBytes = 100L * mb
        )
        assertTrue(prunedForUnlimited.isEmpty())
    }
}
