package com.adas.assistant.dashcam

import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import android.util.LruCache
import android.util.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class DashcamVideoItem(
    val id: Long,
    val contentUri: Uri,
    val displayName: String,
    val dateAddedMillis: Long,
    val durationMs: Long,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val frameRate: Int = 0
) {
    val resolutionBadge: String?
        get() {
            if (width <= 0 || height <= 0) return null
            val shortSide = min(width, height)
            val longSide = max(width, height)
            return when {
                shortSide >= 2160 || longSide >= 3840 -> "4K"
                shortSide >= 1080 || longSide >= 1920 -> "1080p"
                shortSide >= 720 || longSide >= 1280 -> "720p"
                shortSide > 0 -> "${shortSide}p"
                else -> null
            }
        }

    val badgeWithOptionalFps: String?
        get() {
            val res = resolutionBadge ?: return null
            return if (frameRate >= 50) "$res • 60" else if (frameRate in 24..49) "$res • 30" else res
        }
}

sealed interface DeleteVideoResult {
    data object Deleted : DeleteVideoResult
    data class RequiresUserConfirmation(val intentSender: IntentSender) : DeleteVideoResult
    data class Failed(val message: String) : DeleteVideoResult
}

/**
 * Queries, verifies true video metadata (resolution/FPS via [MediaMetadataRetriever] fallback & cache),
 * caches thumbnails in a bounded [LruCache], and safely deletes ONLY Dashcam videos recorded by this app
 * (`Movies/ADAS_Dashcam` / `ADAS_*.mp4`) via Android [MediaStore].
 */
class DashcamMediaRepository(context: Context) {

    private val appContext: Context = context.applicationContext

    private data class CachedVideoMetadata(
        val width: Int,
        val height: Int,
        val durationMs: Long,
        val frameRate: Int
    )

    private val metadataCache: LruCache<String, CachedVideoMetadata> = LruCache(256)

    private val thumbnailCache: LruCache<String, Bitmap> = run {
        val maxHeapKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt().coerceAtLeast(16 * 1024)
        val cacheLimitKb = (maxHeapKb / 16).coerceIn(6 * 1024, 24 * 1024)
        object : LruCache<String, Bitmap>(cacheLimitKb) {
            override fun sizeOf(key: String, value: Bitmap): Int {
                return (value.allocationByteCount / 1024).coerceAtLeast(1)
            }
        }
    }

    suspend fun loadRecordedVideos(): List<DashcamVideoItem> = withContext(Dispatchers.IO) {
        val resolver = appContext.contentResolver
        val items = ArrayList<DashcamVideoItem>()

        val projection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.DATE_ADDED,
                MediaStore.Video.Media.DATE_MODIFIED,
                MediaStore.Video.Media.DURATION,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.WIDTH,
                MediaStore.Video.Media.HEIGHT,
                MediaStore.Video.Media.RELATIVE_PATH,
                MediaStore.Video.Media.IS_PENDING
            )
        } else {
            @Suppress("DEPRECATION")
            arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.DATE_ADDED,
                MediaStore.Video.Media.DATE_MODIFIED,
                MediaStore.Video.Media.DURATION,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.WIDTH,
                MediaStore.Video.Media.HEIGHT,
                MediaStore.Video.Media.DATA
            )
        }

        val (selection, selectionArgs) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "((${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?) OR (${MediaStore.Video.Media.DISPLAY_NAME} LIKE ?)) " +
                "AND ${MediaStore.Video.Media.IS_PENDING} = 0" to
                arrayOf("%$FOLDER_MATCH_TOKEN%", "$FILE_PREFIX_TOKEN%")
        } else {
            @Suppress("DEPRECATION")
            "(${MediaStore.Video.Media.DATA} LIKE ?) OR (${MediaStore.Video.Media.DISPLAY_NAME} LIKE ?)" to
                arrayOf("%$FOLDER_MATCH_TOKEN%", "$FILE_PREFIX_TOKEN%")
        }

        val sortOrder = "${MediaStore.Video.Media.DATE_ADDED} DESC, ${MediaStore.Video.Media._ID} DESC"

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
                val dateAddedCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                val dateModCol = cursor.getColumnIndex(MediaStore.Video.Media.DATE_MODIFIED)
                val durationCol = cursor.getColumnIndex(MediaStore.Video.Media.DURATION)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val widthCol = cursor.getColumnIndex(MediaStore.Video.Media.WIDTH)
                val heightCol = cursor.getColumnIndex(MediaStore.Video.Media.HEIGHT)
                val pathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
                } else {
                    @Suppress("DEPRECATION")
                    cursor.getColumnIndex(MediaStore.Video.Media.DATA)
                }
                val pendingCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Video.Media.IS_PENDING)
                } else {
                    -1
                }

                var uncachedProbeBudget = MAX_UNCACHED_RETRIEVER_PROBES_PER_LOAD

                while (cursor.moveToNext()) {
                    if (pendingCol >= 0 && cursor.getInt(pendingCol) != 0) continue

                    val id = cursor.getLong(idCol)
                    val displayName = cursor.getString(nameCol)?.trim().orEmpty()
                    if (displayName.isEmpty()) continue

                    val folderPath = if (pathCol >= 0) cursor.getString(pathCol).orEmpty() else ""
                    val matchesFolder = folderPath.contains(FOLDER_MATCH_TOKEN, ignoreCase = true)
                    val matchesPrefix = displayName.startsWith(FILE_PREFIX_TOKEN, ignoreCase = true)
                    if (!matchesFolder && !matchesPrefix) continue

                    val sizeBytes = cursor.getLong(sizeCol).coerceAtLeast(0L)
                    val rawDateAddedSec = cursor.getLong(dateAddedCol)
                    val rawDateModSec = if (dateModCol >= 0) cursor.getLong(dateModCol) else 0L
                    val dateAddedMillis = when {
                        rawDateAddedSec > 0L -> rawDateAddedSec * 1_000L
                        rawDateModSec > 0L -> rawDateModSec * 1_000L
                        else -> parseDateFromDisplayName(displayName) ?: System.currentTimeMillis()
                    }
                    val cursorDurationMs = if (durationCol >= 0) {
                        cursor.getLong(durationCol).coerceAtLeast(0L)
                    } else {
                        0L
                    }
                    val cursorWidth = if (widthCol >= 0) cursor.getInt(widthCol).coerceAtLeast(0) else 0
                    val cursorHeight = if (heightCol >= 0) cursor.getInt(heightCol).coerceAtLeast(0) else 0

                    val contentUri = ContentUris.withAppendedId(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                        id
                    )

                    val metaCacheKey = "${id}_$sizeBytes"
                    var verifiedMeta = metadataCache.get(metaCacheKey)

                    // Always probe via MediaMetadataRetriever when MediaStore dimensions/duration are 0/missing,
                    // or within per-load budget for uncached clips so true width/height & FPS are verified.
                    val needsMandatoryDimensionProbe = cursorWidth <= 0 || cursorHeight <= 0 || cursorDurationMs <= 0L
                    if (verifiedMeta == null && (needsMandatoryDimensionProbe || uncachedProbeBudget > 0)) {
                        if (!needsMandatoryDimensionProbe) {
                            uncachedProbeBudget--
                        }
                        verifiedMeta = extractVideoMetadataWithRetriever(
                            uri = contentUri,
                            fallbackWidth = cursorWidth,
                            fallbackHeight = cursorHeight,
                            fallbackDurationMs = cursorDurationMs
                        )
                        if (verifiedMeta != null) {
                            metadataCache.put(metaCacheKey, verifiedMeta)
                        }
                    }

                    val finalWidth = verifiedMeta?.width?.takeIf { it > 0 } ?: cursorWidth
                    val finalHeight = verifiedMeta?.height?.takeIf { it > 0 } ?: cursorHeight
                    val finalDurationMs = verifiedMeta?.durationMs?.takeIf { it > 0L } ?: cursorDurationMs
                    val finalFps = verifiedMeta?.frameRate ?: 0

                    items.add(
                        DashcamVideoItem(
                            id = id,
                            contentUri = contentUri,
                            displayName = displayName,
                            dateAddedMillis = dateAddedMillis,
                            durationMs = finalDurationMs,
                            sizeBytes = sizeBytes,
                            width = finalWidth,
                            height = finalHeight,
                            frameRate = finalFps
                        )
                    )
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Dashcam kayıt listesi sorgulanamadı: ${t.localizedMessage}")
        }

        items
    }

    private fun extractVideoMetadataWithRetriever(
        uri: Uri,
        fallbackWidth: Int,
        fallbackHeight: Int,
        fallbackDurationMs: Long
    ): CachedVideoMetadata? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(appContext, uri)
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull()
                ?.takeIf { it > 0 }
                ?: fallbackWidth
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull()
                ?.takeIf { it > 0 }
                ?: fallbackHeight
            val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
                ?: fallbackDurationMs

            val captureFps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                ?.toFloatOrNull()
                ?.roundToInt()
                ?.takeIf { it in 10..240 }

            val frameCountFps = if (captureFps == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && dur > 250L) {
                val totalFrames = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
                    ?.toLongOrNull()
                    ?.takeIf { it > 0L }
                if (totalFrames != null) {
                    ((totalFrames.toDouble() * 1_000.0) / dur.toDouble())
                        .roundToInt()
                        .takeIf { it in 10..240 }
                } else {
                    null
                }
            } else {
                null
            }

            CachedVideoMetadata(
                width = w,
                height = h,
                durationMs = dur,
                frameRate = captureFps ?: frameCountFps ?: 0
            )
        } catch (_: Throwable) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Throwable) {
                // Ignore retriever release errors
            }
        }
    }

    fun getCachedThumbnail(uri: Uri): Bitmap? {
        val cached = thumbnailCache.get(uri.toString())
        return if (cached != null && !cached.isRecycled) cached else null
    }

    suspend fun loadThumbnail(uri: Uri): Bitmap? {
        val cacheKey = uri.toString()
        val existing = getCachedThumbnail(uri)
        if (existing != null) return existing

        return withContext(Dispatchers.IO) {
            val rechecked = getCachedThumbnail(uri)
            if (rechecked != null) return@withContext rechecked

            var loaded: Bitmap? = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    loaded = appContext.contentResolver.loadThumbnail(
                        uri,
                        Size(THUMBNAIL_WIDTH_PX, THUMBNAIL_HEIGHT_PX),
                        null
                    )
                } catch (_: Throwable) {
                    loaded = null
                }
            }

            if (loaded == null) {
                loaded = decodeThumbnailWithRetriever(uri)
            }

            val normalized = loaded?.let { scaleDownIfOversized(it) }
            if (normalized != null && !normalized.isRecycled) {
                thumbnailCache.put(cacheKey, normalized)
            }
            normalized
        }
    }

    suspend fun deleteRecording(uri: Uri): DeleteVideoResult = withContext(Dispatchers.IO) {
        val resolver = appContext.contentResolver
        try {
            val deletedRows = resolver.delete(uri, null, null)
            if (deletedRows > 0 || !doesMediaEntryExist(uri)) {
                evictThumbnail(uri)
                DeleteVideoResult.Deleted
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val pendingIntent = MediaStore.createDeleteRequest(resolver, listOf(uri))
                DeleteVideoResult.RequiresUserConfirmation(pendingIntent.intentSender)
            } else {
                DeleteVideoResult.Failed("Video silinemedi")
            }
        } catch (secEx: SecurityException) {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                    try {
                        val pendingIntent = MediaStore.createDeleteRequest(resolver, listOf(uri))
                        DeleteVideoResult.RequiresUserConfirmation(pendingIntent.intentSender)
                    } catch (inner: Throwable) {
                        Log.w(TAG, "createDeleteRequest başlatılamadı", inner)
                        DeleteVideoResult.Failed("Silme izni alınamadı")
                    }
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && secEx is RecoverableSecurityException -> {
                    DeleteVideoResult.RequiresUserConfirmation(
                        secEx.userAction.actionIntent.intentSender
                    )
                }
                else -> {
                    Log.w(TAG, "Video silme güvenlik hatası", secEx)
                    DeleteVideoResult.Failed("Video silme izni reddedildi")
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Video silinirken hata oluştu", t)
            DeleteVideoResult.Failed("Video silinemedi")
        }
    }

    fun evictThumbnail(uri: Uri) {
        thumbnailCache.remove(uri.toString())
    }

    fun clearCache() {
        thumbnailCache.evictAll()
        metadataCache.evictAll()
    }

    private fun doesMediaEntryExist(uri: Uri): Boolean {
        return try {
            appContext.contentResolver.query(
                uri,
                arrayOf(MediaStore.Video.Media._ID),
                null,
                null,
                null
            )?.use { cursor -> cursor.moveToFirst() } ?: false
        } catch (_: Throwable) {
            false
        }
    }

    private fun decodeThumbnailWithRetriever(uri: Uri): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(appContext, uri)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    THUMB_SAMPLE_TIME_US,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    THUMBNAIL_WIDTH_PX,
                    THUMBNAIL_HEIGHT_PX
                ) ?: retriever.getFrameAtTime(THUMB_SAMPLE_TIME_US)
            } else {
                retriever.getFrameAtTime(THUMB_SAMPLE_TIME_US)
            }
        } catch (_: Throwable) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Throwable) {
                // Ignore release errors
            }
        }
    }

    private fun scaleDownIfOversized(source: Bitmap): Bitmap {
        val srcW = source.width
        val srcH = source.height
        if (srcW <= 0 || srcH <= 0) return source
        if (srcW <= THUMBNAIL_WIDTH_PX && srcH <= THUMBNAIL_HEIGHT_PX) {
            return source
        }
        val scale = min(
            THUMBNAIL_WIDTH_PX.toFloat() / srcW.toFloat(),
            THUMBNAIL_HEIGHT_PX.toFloat() / srcH.toFloat()
        ).coerceIn(0.05f, 1.0f)
        val dstW = (srcW * scale).roundToInt().coerceAtLeast(16)
        val dstH = (srcH * scale).roundToInt().coerceAtLeast(16)
        return try {
            val scaled = Bitmap.createScaledBitmap(source, dstW, dstH, true)
            if (scaled !== source && !source.isRecycled) {
                source.recycle()
            }
            scaled
        } catch (_: Throwable) {
            source
        }
    }

    private fun parseDateFromDisplayName(displayName: String): Long? {
        val match = FILENAME_TIMESTAMP_REGEX.find(displayName) ?: return null
        val stamp = match.groupValues.getOrNull(1) ?: return null
        return try {
            SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse(stamp)?.time
        } catch (_: Throwable) {
            null
        }
    }

    companion object {
        private const val TAG = "DashcamMediaRepository"
        private const val FOLDER_MATCH_TOKEN = "ADAS_Dashcam"
        private const val FILE_PREFIX_TOKEN = "ADAS_"
        private const val THUMBNAIL_WIDTH_PX = 480
        private const val THUMBNAIL_HEIGHT_PX = 270
        private const val THUMB_SAMPLE_TIME_US = 300_000L
        private const val MAX_UNCACHED_RETRIEVER_PROBES_PER_LOAD = 24
        private val FILENAME_TIMESTAMP_REGEX = Regex("ADAS_(\\d{8}_\\d{6})")

        fun formatStorageSize(bytes: Long): String {
            val safeBytes = bytes.coerceAtLeast(0L)
            val mb = safeBytes.toDouble() / (1024.0 * 1024.0)
            return when {
                safeBytes == 0L -> "0 MB"
                mb >= 1024.0 -> String.format(Locale.US, "%.2f GB", mb / 1024.0)
                mb >= 10.0 -> String.format(Locale.US, "%.0f MB", mb)
                else -> String.format(Locale.US, "%.1f MB", mb)
            }
        }

        fun formatDurationClock(durationMs: Long): String {
            val totalSeconds = ((durationMs.coerceAtLeast(0L) + 500L) / 1_000L).toInt()
            val hours = totalSeconds / 3600
            val minutes = (totalSeconds % 3600) / 60
            val seconds = totalSeconds % 60
            return if (hours > 0) {
                String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
            } else {
                String.format(Locale.US, "%02d:%02d", minutes, seconds)
            }
        }

        fun formatRecordingDateTime(epochMillis: Long): String {
            val formatter = SimpleDateFormat("dd.MM.yyyy • HH:mm", Locale.getDefault())
            return formatter.format(Date(epochMillis))
        }
    }
}
