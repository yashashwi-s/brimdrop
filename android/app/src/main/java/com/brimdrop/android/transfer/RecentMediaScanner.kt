package com.brimdrop.android.transfer

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
import android.util.Size
import androidx.core.content.ContextCompat
import com.brimdrop.android.bridge.CoreRepository
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.brimdrop_ffi.RecentMediaRecord
import uniffi.brimdrop_ffi.TransferReceipt

/**
 * Change-fingerprinted, event-driven Android [MediaStore] Recent Photos provider.
 *
 * - Never runs on a blind 60s timer: triggered only on `PEER_CONNECTED`, manual tap, or a
 *   10s-debounced [ContentObserver] registered strictly while connected and screen-on.
 * - Fingerprints `(id, dateModified)` before decoding any bitmap so unchanged galleries cost ~0 CPU.
 * - Uses `contentResolver.loadThumbnail` on API 29+ to reuse OS-cached thumbnails instead of
 *   double-decoding 48MP photos.
 */
class RecentMediaScanner(
    private val context: Context,
    private val repository: CoreRepository,
    private val fileTransferManager: FileTransferManager,
) {
    companion object {
        private const val TAG = "BrimdropRecentMedia"
        const val MAX_RECENT_PHOTOS = 12
        const val THUMBNAIL_MAX_PX = 160
        const val MAX_THUMBNAIL_BYTES = 32 * 1024
        private const val OBSERVER_DEBOUNCE_MS = 10_000L

        private val JSON_MEDIA_ID_REGEX = Regex(""""media_id"\s*:\s*"([^"]+)"""")

        fun clampPhotoLimit(requested: Int): Int = requested.coerceIn(1, MAX_RECENT_PHOTOS)

        /**
         * Computes a power-of-two [BitmapFactory.Options.inSampleSize] so decoded dimensions stay
         * near [reqMaxPx] while avoiding OOM allocations on 48MP+ camera photos.
         */
        fun computeInSampleSize(
            srcWidth: Int,
            srcHeight: Int,
            reqMaxPx: Int = THUMBNAIL_MAX_PX,
        ): Int {
            if (srcWidth <= 0 || srcHeight <= 0 || reqMaxPx <= 0) return 1
            var inSampleSize = 1
            val longest = maxOf(srcWidth, srcHeight)
            while ((longest / (inSampleSize * 2)) >= reqMaxPx) {
                inSampleSize *= 2
            }
            return inSampleSize.coerceAtLeast(1)
        }

        /**
         * Extracts `media_id` from a `MEDIA_PULL_REQUESTED` event's title or JSON payload.
         */
        fun extractMediaIdFromEvent(title: String?, payloadJson: String?): String? {
            val fromTitle = title?.trim()?.takeIf { it.isNotEmpty() }
            if (fromTitle != null) return fromTitle
            val json = payloadJson ?: return null
            return JSON_MEDIA_ID_REGEX.find(json)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
        }

        fun hasMediaReadPermission(context: Context): Boolean {
            val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.READ_MEDIA_IMAGES
            } else {
                Manifest.permission.READ_EXTERNAL_STORAGE
            }
            return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        }
    }

    private val uriByMediaId = ConcurrentHashMap<String, Uri>()
    private val lastPublishedFingerprintByDevice = ConcurrentHashMap<String, String>()
    private val observerLock = Any()
    private var mediaObserver: ContentObserver? = null
    private var debounceJob: Job? = null
    private var observedDeviceId: String? = null

    /**
     * Registers a 10s-debounced [ContentObserver] on `MediaStore.Images.Media.EXTERNAL_CONTENT_URI`.
     * Call ONLY while connected & screen-on; call [stopObserving] on disconnect or screen-off.
     */
    fun startObserving(deviceId: String, scope: CoroutineScope) {
        if (!hasMediaReadPermission(context)) return
        synchronized(observerLock) {
            if (mediaObserver != null && observedDeviceId == deviceId) return
            stopObservingLocked()
            observedDeviceId = deviceId
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    debounceJob?.cancel()
                    debounceJob = scope.launch(Dispatchers.IO) {
                        delay(OBSERVER_DEBOUNCE_MS)
                        scanAndPublish(deviceId)
                    }
                }
            }
            try {
                context.contentResolver.registerContentObserver(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    true,
                    observer,
                )
                mediaObserver = observer
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to register MediaStore observer: ${t.message}")
                observedDeviceId = null
            }
        }
    }

    fun stopObserving() {
        synchronized(observerLock) {
            stopObservingLocked()
        }
    }

    private fun stopObservingLocked() {
        debounceJob?.cancel()
        debounceJob = null
        mediaObserver?.let { obs ->
            runCatching { context.contentResolver.unregisterContentObserver(obs) }
        }
        mediaObserver = null
        observedDeviceId = null
    }

    /**
     * Fingerprints up to [limit] most recent photos and publishes thumbnails ONLY if changed
     * (or [force] is true). Returns `Result.success(0)` cleanly when unchanged or unpermitted.
     */
    suspend fun scanAndPublish(
        deviceId: String,
        limit: Int = MAX_RECENT_PHOTOS,
        force: Boolean = false,
    ): Result<Int> = withContext(Dispatchers.IO) {
        if (!hasMediaReadPermission(context)) {
            return@withContext Result.success(0)
        }
        val clamped = clampPhotoLimit(limit)
        val fingerprint = queryGalleryFingerprint(clamped)
        if (fingerprint.isNullOrEmpty()) {
            return@withContext Result.success(0)
        }
        if (!force && fingerprint == lastPublishedFingerprintByDevice[deviceId]) {
            return@withContext Result.success(0)
        }
        val items = scanRecentPhotos(clamped)
        if (items.isEmpty()) {
            return@withContext Result.success(0)
        }
        repository.publishRecentMedia(deviceId, items).onSuccess {
            lastPublishedFingerprintByDevice[deviceId] = fingerprint
        }
    }

    /**
     * Resolves a Mac-requested `mediaId` to its MediaStore content URI and transmits the full-res
     * original via [FileTransferManager.sendSingleUri].
     */
    suspend fun handleMediaPullRequest(
        deviceId: String,
        mediaId: String,
    ): Result<TransferReceipt> = withContext(Dispatchers.IO) {
        val uri = resolveMediaUri(mediaId)
            ?: return@withContext Result.failure(
                IllegalArgumentException("Recent photo '$mediaId' is no longer indexed or accessible."),
            )
        fileTransferManager.sendSingleUri(deviceId, uri)
    }

    internal fun resolveMediaUri(mediaId: String): Uri? {
        uriByMediaId[mediaId]?.let { return it }
        val numericId = mediaId.removePrefix("photo-").toLongOrNull() ?: return null
        return ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, numericId)
    }

    private fun queryGalleryFingerprint(limit: Int): String? {
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DATE_MODIFIED,
        )
        val sortOrder = "${MediaStore.Images.Media.DATE_MODIFIED} DESC"
        return try {
            val sb = StringBuilder()
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                sortOrder,
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val modCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_MODIFIED)
                var count = 0
                while (cursor.moveToNext() && count < limit) {
                    val id = cursor.getLong(idCol)
                    val mod = if (modCol >= 0) cursor.getLong(modCol) else 0L
                    if (count > 0) sb.append('|')
                    sb.append(id).append(':').append(mod)
                    count++
                }
            }
            sb.toString()
        } catch (_: SecurityException) {
            null
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to fingerprint MediaStore: ${t.message}")
            null
        }
    }

    private fun scanRecentPhotos(limit: Int): List<RecentMediaRecord> {
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.DATE_MODIFIED,
        )
        val sortOrder = "${MediaStore.Images.Media.DATE_MODIFIED} DESC"
        val results = mutableListOf<RecentMediaRecord>()

        try {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                sortOrder,
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndex(MediaStore.Images.Media.MIME_TYPE)
                val sizeCol = cursor.getColumnIndex(MediaStore.Images.Media.SIZE)
                val modCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_MODIFIED)

                while (cursor.moveToNext() && results.size < limit) {
                    val id = cursor.getLong(idCol)
                    val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                    val mediaId = "photo-$id"
                    val name = if (nameCol >= 0) cursor.getString(nameCol) ?: "IMG_$id.jpg" else "IMG_$id.jpg"
                    val mime = if (mimeCol >= 0) cursor.getString(mimeCol) ?: "image/jpeg" else "image/jpeg"
                    val size = if (sizeCol >= 0) cursor.getLong(sizeCol).coerceAtLeast(0L) else 0L
                    val modified = if (modCol >= 0) cursor.getLong(modCol).coerceAtLeast(0L) else 0L

                    val thumbB64 = encodeCompactThumbnailBase64(uri).orEmpty()
                    uriByMediaId[mediaId] = uri
                    results += RecentMediaRecord(
                        mediaId = mediaId,
                        fileName = name,
                        mimeType = mime,
                        sizeBytes = size.toULong(),
                        capturedAtUnix = modified.toULong(),
                        thumbnailB64 = thumbB64,
                    )
                }
            }
        } catch (se: SecurityException) {
            Log.i(TAG, "MediaStore read skipped (permission not granted)")
            return emptyList()
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to scan recent photos: ${t.message}")
            return emptyList()
        }
        return results
    }

    private fun encodeCompactThumbnailBase64(uri: Uri): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val osThumb = runCatching {
                context.contentResolver.loadThumbnail(uri, Size(THUMBNAIL_MAX_PX, THUMBNAIL_MAX_PX), null)
            }.getOrNull()
            if (osThumb != null) {
                val scaled = scaleToMaxDimension(osThumb, THUMBNAIL_MAX_PX)
                if (scaled !== osThumb) osThumb.recycle()
                try {
                    val jpegBytes = compressWithinLimit(scaled, MAX_THUMBNAIL_BYTES)
                    if (jpegBytes != null) {
                        return Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
                    }
                } finally {
                    scaled.recycle()
                }
            }
        }
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, THUMBNAIL_MAX_PX)
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val sampled = context.contentResolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input, null, decodeOpts)
            } ?: return null

            val scaled = scaleToMaxDimension(sampled, THUMBNAIL_MAX_PX)
            if (scaled !== sampled) sampled.recycle()

            try {
                val jpegBytes = compressWithinLimit(scaled, MAX_THUMBNAIL_BYTES) ?: return null
                Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
            } finally {
                scaled.recycle()
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun scaleToMaxDimension(bitmap: Bitmap, maxPx: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= maxPx && h <= maxPx) return bitmap
        val ratio = maxPx.toFloat() / maxOf(w, h).toFloat()
        val targetW = (w * ratio).toInt().coerceAtLeast(1)
        val targetH = (h * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
    }

    private fun compressWithinLimit(bitmap: Bitmap, maxBytes: Int): ByteArray? {
        val qualities = intArrayOf(75, 55, 38, 25)
        for (quality in qualities) {
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
            val bytes = out.toByteArray()
            if (bytes.size <= maxBytes) return bytes
        }
        return null
    }
}
