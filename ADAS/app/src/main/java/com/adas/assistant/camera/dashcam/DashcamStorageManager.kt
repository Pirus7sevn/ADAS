package com.adas.assistant.camera.dashcam

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.camera.video.MediaStoreOutputOptions
import com.adas.assistant.core.model.DashcamConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min

data class StoredDashcamClip(
    val mediaId: Long,
    val displayName: String,
    val relativeOrFolderPath: String,
    val sizeBytes: Long,
    val dateAddedSec: Long
)

/**
 * Manages MediaStore video outputs in `Movies/ADAS_Dashcam` (`ADAS_yyyyMMdd_HHmmss.mp4`)
 * and enforces user-configured storage quotas strictly within that owned subfolder.
 */
object DashcamStorageManager {

    private const val TAG = "DashcamStorageManager"
    const val DASHCAM_FOLDER_NAME = "ADAS_Dashcam"
    const val DASHCAM_RELATIVE_PATH = "Movies/$DASHCAM_FOLDER_NAME"
    private const val DASHCAM_RELATIVE_PATH_WITH_SLASH = "$DASHCAM_RELATIVE_PATH/"
    private val OWNED_FILE_REGEX = Regex("^ADAS_\\d{8}_\\d{6}(?:_\\d+)?\\.mp4$", RegexOption.IGNORE_CASE)

    @Volatile
    private var lastGeneratedName: String = ""

    @Volatile
    private var duplicateSecondCounter: Int = 1

    fun buildFileName(date: Date = Date()): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(date)
        val base = "ADAS_$stamp"
        synchronized(this) {
            return if (base == lastGeneratedName) {
                duplicateSecondCounter++
                "${base}_$duplicateSecondCounter.mp4"
            } else {
                lastGeneratedName = base
                duplicateSecondCounter = 1
                "$base.mp4"
            }
        }
    }

    fun createMediaStoreOutputOptions(
        context: Context,
        date: Date = Date()
    ): Pair<MediaStoreOutputOptions, String> {
        val fileName = buildFileName(date)
        val contentValues = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, DASHCAM_RELATIVE_PATH)
            } else {
                val moviesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
                val targetDir = File(moviesDir, DASHCAM_FOLDER_NAME)
                if (!targetDir.exists()) {
                    targetDir.mkdirs()
                }
                @Suppress("DEPRECATION")
                put(MediaStore.Video.Media.DATA, File(targetDir, fileName).absolutePath)
            }
        }

        val options = MediaStoreOutputOptions.Builder(
            context.contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        )
            .setContentValues(contentValues)
            .build()

        return options to fileName
    }

    /**
     * Estimates head-room to reserve before starting a new clip so total folder usage stays
     * within the configured quota.
     */
    fun estimateReserveBytes(config: DashcamConfig): Long {
        val bitrateBps = config.bitrateQuality.resolveBitrateBps(config.resolution, config.fps).toLong()
        val expectedSeconds = when (config.recordMode) {
            com.adas.assistant.core.model.DashcamRecordMode.LOOP -> (config.loopDuration.durationMs / 1_000L)
            com.adas.assistant.core.model.DashcamRecordMode.MANUAL -> 60L // Reserve ~1 min head-room
        }
        return ((bitrateBps / 8L) * expectedSeconds).coerceAtLeast(16L * 1024L * 1024L)
    }

    /**
     * Pure helper: selects the oldest clips strictly belonging to `Movies/ADAS_Dashcam` (`ADAS_*.mp4`)
     * that must be pruned so remaining size + [reserveBytes] fits inside [maxStorageBytes].
     */
    fun selectClipsToPrune(
        existingClips: List<StoredDashcamClip>,
        maxStorageBytes: Long?,
        reserveBytes: Long
    ): List<StoredDashcamClip> {
        if (maxStorageBytes == null || maxStorageBytes <= 0L || existingClips.isEmpty()) {
            return emptyList()
        }

        val ownedSortedOldestFirst = existingClips
            .filter { clip -> isStrictlyOwnedDashcamClip(clip.displayName, clip.relativeOrFolderPath) }
            .sortedWith(compareBy<StoredDashcamClip> { it.dateAddedSec }.thenBy { it.mediaId })

        if (ownedSortedOldestFirst.isEmpty()) return emptyList()

        // Cap reserve at 35% of maxStorageBytes so a 500 MB quota never wipes all recent history at once
        val effectiveReserve = min(reserveBytes.coerceAtLeast(0L), (maxStorageBytes * 35L) / 100L)
        val targetMaxRemaining = (maxStorageBytes - effectiveReserve).coerceAtLeast(0L)

        var currentTotal = ownedSortedOldestFirst.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        if (currentTotal <= targetMaxRemaining) return emptyList()

        val toDelete = ArrayList<StoredDashcamClip>()
        for (clip in ownedSortedOldestFirst) {
            if (currentTotal <= targetMaxRemaining) break
            toDelete.add(clip)
            currentTotal = (currentTotal - clip.sizeBytes.coerceAtLeast(0L)).coerceAtLeast(0L)
        }
        return toDelete
    }

    fun isStrictlyOwnedDashcamClip(displayName: String, relativeOrFolderPath: String): Boolean {
        if (!OWNED_FILE_REGEX.matches(displayName.trim())) return false
        val normalizedPath = relativeOrFolderPath.replace('\\', '/').trim()
        return normalizedPath.equals(DASHCAM_RELATIVE_PATH, ignoreCase = true) ||
            normalizedPath.equals(DASHCAM_RELATIVE_PATH_WITH_SLASH, ignoreCase = true) ||
            normalizedPath.contains("/$DASHCAM_RELATIVE_PATH/", ignoreCase = true) ||
            normalizedPath.endsWith("/$DASHCAM_RELATIVE_PATH", ignoreCase = true)
    }

    /**
     * Queries only `Movies/ADAS_Dashcam` in MediaStore and deletes the oldest owned clips
     * when total folder usage exceeds [config.storageLimit]. Safe to call on background IO threads.
     */
    fun enforceStorageQuota(context: Context, config: DashcamConfig): Int {
        val maxBytes = config.storageLimit.maxBytes ?: return 0
        val resolver = context.contentResolver
        val reserveBytes = estimateReserveBytes(config)

        val existing = queryOwnedDashcamClips(context)
        val victims = selectClipsToPrune(
            existingClips = existing,
            maxStorageBytes = maxBytes,
            reserveBytes = reserveBytes
        )
        if (victims.isEmpty()) return 0

        var deletedCount = 0
        for (victim in victims) {
            val uri = ContentUris.withAppendedId(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                victim.mediaId
            )
            try {
                val rows = resolver.delete(uri, null, null)
                if (rows > 0) {
                    deletedCount++
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Eski dashcam klibi silinemedi (${victim.displayName}): ${t.localizedMessage}")
            }
        }
        if (deletedCount > 0) {
            Log.i(TAG, "Dashcam depolama kotası uygulandı: $deletedCount eski klip temizlendi")
        }
        return deletedCount
    }

    private fun queryOwnedDashcamClips(context: Context): List<StoredDashcamClip> {
        val resolver = context.contentResolver
        val results = ArrayList<StoredDashcamClip>()

        val projection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.DATE_ADDED,
                MediaStore.Video.Media.RELATIVE_PATH
            )
        } else {
            @Suppress("DEPRECATION")
            arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.DATE_ADDED,
                MediaStore.Video.Media.DATA
            )
        }

        val (selection, selectionArgs) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "(${MediaStore.Video.Media.RELATIVE_PATH} = ? OR ${MediaStore.Video.Media.RELATIVE_PATH} = ?) AND " +
                "${MediaStore.Video.Media.DISPLAY_NAME} LIKE ?" to
                arrayOf(DASHCAM_RELATIVE_PATH_WITH_SLASH, DASHCAM_RELATIVE_PATH, "ADAS_%.mp4")
        } else {
            @Suppress("DEPRECATION")
            "${MediaStore.Video.Media.DATA} LIKE ? AND ${MediaStore.Video.Media.DISPLAY_NAME} LIKE ?" to
                arrayOf("%/$DASHCAM_RELATIVE_PATH/%", "ADAS_%.mp4")
        }

        val sortOrder = "${MediaStore.Video.Media.DATE_ADDED} ASC, ${MediaStore.Video.Media._ID} ASC"

        try {
            resolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                val pathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndexOrThrow(MediaStore.Video.Media.RELATIVE_PATH)
                } else {
                    @Suppress("DEPRECATION")
                    cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATA)
                }

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: continue
                    val size = cursor.getLong(sizeCol).coerceAtLeast(0L)
                    val dateAdded = cursor.getLong(dateCol)
                    val path = cursor.getString(pathCol) ?: ""
                    if (isStrictlyOwnedDashcamClip(name, path)) {
                        results.add(
                            StoredDashcamClip(
                                mediaId = id,
                                displayName = name,
                                relativeOrFolderPath = path,
                                sizeBytes = size,
                                dateAddedSec = dateAdded
                            )
                        )
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "MediaStore dashcam klasörü sorgulanamadı: ${t.localizedMessage}")
        }
        return results
    }
}
