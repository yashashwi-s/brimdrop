package com.brimdrop.android.service

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.FileProvider
import com.brimdrop.android.bridge.CoreRepository
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Base64
import uniffi.brimdrop_ffi.FfiClipboardSyncOutcome

sealed class ClipboardSyncResult {
    data object Sent : ClipboardSyncResult()
    data object PendingOffline : ClipboardSyncResult()
    data object Unchanged : ClipboardSyncResult()
    data object Empty : ClipboardSyncResult()
    data object NoDevice : ClipboardSyncResult()
    data class Blocked(val reason: String) : ClipboardSyncResult()
    data class Failed(val message: String) : ClipboardSyncResult()
}

sealed class LocalClipboardCapture {
    data class Ready(
        val text: String,
        val updatedAtMs: Long,
        val label: String?,
    ) : LocalClipboardCapture()

    data class ReadyImage(
        val bytes: ByteArray,
        val mimeType: String,
        val updatedAtMs: Long,
        val label: String?,
    ) : LocalClipboardCapture()

    data object Empty : LocalClipboardCapture()
    data object EchoSuppressed : LocalClipboardCapture()
    data class Blocked(val reason: String) : LocalClipboardCapture()
}

/**
 * Coordinates Android system [ClipboardManager] text & image reads/writes with echo suppression,
 * [ClipboardPrivacyGuard] filtering, [FileProvider] image sharing, and persisted user preference.
 */
object ClipboardSyncHelper {
    private const val TAG = "BrimdropClipboard"
    private const val PREFS_NAME = "brimdrop_user_prefs"
    private const val KEY_AUTO_SYNC_CLIPBOARD = "auto_sync_clipboard"
    private const val ECHO_SUPPRESS_WINDOW_MS = 10_000L
    private const val CLIPBOARD_CACHE_SUBDIR = "clipboard"
    private const val MAX_CACHED_CLIPBOARD_FILES = 3
    private const val MAX_READ_IMAGE_BYTES = 20 * 1024 * 1024 // 20 MiB read guard
    private const val TARGET_IMAGE_COMPRESS_THRESHOLD_BYTES = 2_500_000 // 2.5 MiB
    private const val MAX_WIRE_IMAGE_BYTES = 3_500_000 // Comfortably below Rust's 4 MiB limit
    private const val MAX_IMAGE_EDGE_PX = 2048

    private val mainHandler = Handler(Looper.getMainLooper())
    private val echoLock = Any()
    private var lastAppliedRemoteSha256: String? = null
    private var lastAppliedRemoteElapsedMs: Long = 0L
    private var lastAppliedRemoteImageSha256: String? = null
    private var lastAppliedRemoteImageElapsedMs: Long = 0L

    fun isAutoSyncEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_SYNC_CLIPBOARD, true)

    fun setAutoSyncEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_SYNC_CLIPBOARD, enabled)
            .apply()
    }

    fun computeSha256Hex(text: String): String = computeSha256Hex(text.toByteArray(Charsets.UTF_8))

    fun computeSha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(bytes)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun decodeBase64Payload(payloadB64: String?): ByteArray? {
        val clean = payloadB64?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { Base64.getMimeDecoder().decode(clean) }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
    }

    fun fileExtensionForMime(mimeType: String?): String = when (mimeType?.lowercase()?.substringBefore(';')?.trim()) {
        "image/jpeg", "image/jpg" -> "jpg"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        else -> "png"
    }

    fun isImageMime(mimeType: String?): Boolean =
        mimeType?.trim()?.startsWith("image/", ignoreCase = true) == true

    /**
     * Converts raw core clipboard previews into human-readable labels so binary clips display
     * `"Photo"` instead of raw `"[image/png]"`.
     */
    fun formatDisplayPreview(mimeType: String?, preview: String?): String {
        val cleaned = preview?.replace('\n', ' ')?.trim().orEmpty()
        if (isImageMime(mimeType) || cleaned.startsWith("[image/", ignoreCase = true)) {
            return "Photo"
        }
        return cleaned
    }

    internal fun pruneClipboardCacheDir(
        dir: File,
        keepFile: File? = null,
        maxFiles: Int = MAX_CACHED_CLIPBOARD_FILES,
    ) {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        if (files.size <= maxFiles) return
        val sortedNewestFirst = files.sortedByDescending { it.lastModified() }
        var kept = 0
        for (file in sortedNewestFirst) {
            val isProtected = keepFile != null && file.absolutePath == keepFile.absolutePath
            if (isProtected || kept < maxFiles) {
                kept++
            } else {
                runCatching { file.delete() }
            }
        }
    }

    internal fun recordAppliedRemoteImageBytes(bytes: ByteArray): String {
        val digest = computeSha256Hex(bytes)
        synchronized(echoLock) {
            lastAppliedRemoteImageSha256 = digest
            lastAppliedRemoteImageElapsedMs = SystemClock.elapsedRealtime()
        }
        return digest
    }

    fun isRecentlyAppliedRemoteBytes(bytes: ByteArray): Boolean {
        val digest = computeSha256Hex(bytes)
        synchronized(echoLock) {
            val recent = lastAppliedRemoteImageSha256
            if (recent != null && recent == digest) {
                val elapsed = SystemClock.elapsedRealtime() - lastAppliedRemoteImageElapsedMs
                if (elapsed in 0L..ECHO_SUPPRESS_WINDOW_MS) {
                    return true
                }
            }
        }
        return false
    }

    /**
     * Writes an incoming Mac clipboard clip to Android's system [ClipboardManager].
     * Allowed in the background on Android 10+; records its digest so our local clip listener
     * never echoes it back.
     */
    fun applyRemoteClipboard(
        context: Context,
        text: String?,
        sha256Hex: String? = null,
    ): Boolean {
        if (!isAutoSyncEnabled(context)) return false
        if (text.isNullOrEmpty()) return false
        val digest = computeSha256Hex(text)
        synchronized(echoLock) {
            lastAppliedRemoteSha256 = digest
            lastAppliedRemoteElapsedMs = SystemClock.elapsedRealtime()
        }
        val appContext = context.applicationContext
        val writeAction = Runnable {
            try {
                val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("Brimdrop", text))
            } catch (se: SecurityException) {
                Log.w(TAG, "OEM background clipboard write restricted: ${se.message}")
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to write remote clipboard: ${t.message}")
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            writeAction.run()
        } else {
            mainHandler.post(writeAction)
        }
        return true
    }

    /**
     * Writes an incoming Mac clipboard image to Brimdrop's `cache/clipboard/` directory, exposes it
     * via [FileProvider], and sets it onto Android's system [ClipboardManager] via
     * [ClipData.newUri] so Gboard, WhatsApp, Instagram, Messages, and Notes paste the photo cleanly.
     */
    fun applyRemoteClipboardImage(
        context: Context,
        bytes: ByteArray,
        mimeType: String,
        sha256Hex: String? = null,
    ): Boolean {
        if (!isAutoSyncEnabled(context)) return false
        if (bytes.isEmpty()) return false
        val digest = recordAppliedRemoteImageBytes(bytes)
        val appContext = context.applicationContext
        val ext = fileExtensionForMime(mimeType)
        val clipboardDir = File(appContext.cacheDir, CLIPBOARD_CACHE_SUBDIR).apply { mkdirs() }
        val targetFile = File(clipboardDir, "clip_${digest.take(12)}.$ext")
        try {
            FileOutputStream(targetFile).use { output ->
                output.write(bytes)
                output.flush()
            }
            targetFile.setLastModified(System.currentTimeMillis())
            pruneClipboardCacheDir(clipboardDir, keepFile = targetFile, maxFiles = MAX_CACHED_CLIPBOARD_FILES)
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to stage remote clipboard image: ${t.message}")
            return false
        }

        val contentUri = runCatching {
            FileProvider.getUriForFile(
                appContext,
                "${appContext.packageName}.fileprovider",
                targetFile,
            )
        }.getOrNull() ?: return false

        val writeAction = Runnable {
            try {
                val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newUri(appContext.contentResolver, "Brimdrop image", contentUri))
            } catch (se: SecurityException) {
                Log.w(TAG, "OEM background image clipboard write restricted: ${se.message}")
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to write remote image clipboard: ${t.message}")
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            writeAction.run()
        } else {
            mainHandler.post(writeAction)
        }
        return true
    }

    fun isRecentlyAppliedRemote(text: String): Boolean {
        val digest = computeSha256Hex(text)
        synchronized(echoLock) {
            val recent = lastAppliedRemoteSha256
            if (recent != null && recent == digest) {
                val elapsed = SystemClock.elapsedRealtime() - lastAppliedRemoteElapsedMs
                if (elapsed in 0L..ECHO_SUPPRESS_WINDOW_MS) {
                    return true
                }
            }
        }
        return false
    }

    /**
     * Captures Android's primary clip immediately while the calling Activity window has focus,
     * supporting both copied images (`content://` image URIs) and plain text, with
     * [ClipboardPrivacyGuard.evaluateClip] filtering and remote echo suppression.
     */
    fun captureLocalClipboard(context: Context): LocalClipboardCapture {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return LocalClipboardCapture.Empty
        val clip = runCatching { cm.primaryClip }.getOrNull()
            ?: return LocalClipboardCapture.Empty
        if (clip.itemCount <= 0) return LocalClipboardCapture.Empty

        val updatedAtMs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            clip.description?.timestamp?.takeIf { it > 0L } ?: System.currentTimeMillis()
        } else {
            System.currentTimeMillis()
        }
        val label = clip.description?.label?.toString()

        // 1. Check for image URI first (e.g. Gboard screenshot, Chrome "Copy image", Photos copy).
        val firstItem = clip.getItemAt(0)
        val clipUri = firstItem?.uri
        if (clipUri != null) {
            val resolvedMime = resolveImageMimeType(context, clip, clipUri)
            if (resolvedMime != null) {
                val rawBytes = readUriBytesBounded(context, clipUri) ?: return LocalClipboardCapture.Empty
                if (rawBytes.isEmpty()) return LocalClipboardCapture.Empty
                if (isRecentlyAppliedRemoteBytes(rawBytes)) {
                    return LocalClipboardCapture.EchoSuppressed
                }
                val (wireBytes, wireMime) = prepareImageBytesForWire(rawBytes, resolvedMime)
                    ?: return LocalClipboardCapture.Empty
                return LocalClipboardCapture.ReadyImage(
                    bytes = wireBytes,
                    mimeType = wireMime,
                    updatedAtMs = updatedAtMs,
                    label = label,
                )
            }
        }

        // 2. Fallback to standard plain text clipboard with privacy guard.
        val decision = ClipboardPrivacyGuard.evaluateClip(clip)
        if (decision.shouldBlock) {
            return LocalClipboardCapture.Blocked(decision.reason ?: "sensitive")
        }

        val text = firstItem?.coerceToText(context)?.toString().orEmpty()
        if (text.isEmpty()) return LocalClipboardCapture.Empty

        if (isRecentlyAppliedRemote(text)) {
            return LocalClipboardCapture.EchoSuppressed
        }

        return LocalClipboardCapture.Ready(
            text = text,
            updatedAtMs = updatedAtMs,
            label = label,
        )
    }

    suspend fun pushCapturedClipboard(
        repository: CoreRepository,
        deviceId: String,
        captured: LocalClipboardCapture,
    ): ClipboardSyncResult {
        return when (captured) {
            LocalClipboardCapture.Empty -> ClipboardSyncResult.Empty
            LocalClipboardCapture.EchoSuppressed -> ClipboardSyncResult.Unchanged
            is LocalClipboardCapture.Blocked -> ClipboardSyncResult.Blocked(captured.reason)
            is LocalClipboardCapture.Ready -> {
                val result = repository.setLocalClipboard(
                    deviceId = deviceId,
                    text = captured.text,
                    updatedAtMs = captured.updatedAtMs,
                    clipLabel = captured.label,
                    isSensitiveExtra = false,
                )
                mapOutcome(result)
            }
            is LocalClipboardCapture.ReadyImage -> {
                val payloadB64 = Base64.getEncoder().encodeToString(captured.bytes)
                val result = repository.setLocalClipboardImage(
                    deviceId = deviceId,
                    mimeType = captured.mimeType,
                    payloadB64 = payloadB64,
                    updatedAtMs = captured.updatedAtMs,
                )
                mapOutcome(result)
            }
        }
    }

    /**
     * Reads Android's primary clip (must be called while a window has focus on Android 10+),
     * applies [ClipboardPrivacyGuard.evaluateClip], suppresses echoes, and pushes to [repository].
     */
    suspend fun readAndSyncLocalClipboard(
        context: Context,
        repository: CoreRepository,
        respectAutoSyncToggle: Boolean = false,
    ): ClipboardSyncResult {
        if (respectAutoSyncToggle && !isAutoSyncEnabled(context)) {
            return ClipboardSyncResult.Unchanged
        }
        val state = repository.uiState.value
        val deviceId = state.selectedDeviceId ?: state.connectionStatus.activeDeviceId
            ?: return ClipboardSyncResult.NoDevice

        val captured = captureLocalClipboard(context)
        return pushCapturedClipboard(repository, deviceId, captured)
    }

    private fun mapOutcome(result: Result<FfiClipboardSyncOutcome>): ClipboardSyncResult =
        result.fold(
            onSuccess = { outcome ->
                when (outcome) {
                    FfiClipboardSyncOutcome.SENT -> ClipboardSyncResult.Sent
                    FfiClipboardSyncOutcome.PENDING_OFFLINE -> ClipboardSyncResult.PendingOffline
                    FfiClipboardSyncOutcome.UNCHANGED -> ClipboardSyncResult.Unchanged
                }
            },
            onFailure = { err ->
                ClipboardSyncResult.Failed(err.message ?: "Couldn't sync clipboard")
            },
        )

    private fun resolveImageMimeType(context: Context, clip: ClipData, uri: Uri): String? {
        val resolverMime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        if (isImageMime(resolverMime)) return resolverMime
        val desc = clip.description ?: return null
        if (desc.hasMimeType("image/*")) {
            for (i in 0 until desc.mimeTypeCount) {
                val candidate = desc.getMimeType(i)
                if (isImageMime(candidate) && candidate != "image/*") return candidate
            }
            return "image/png"
        }
        return null
    }

    private fun readUriBytesBounded(context: Context, uri: Uri): ByteArray? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(32 * 1024)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
                if (total > MAX_READ_IMAGE_BYTES) return null
                out.write(buf, 0, read)
            }
            out.toByteArray()
        }
    }.getOrNull()

    private fun prepareImageBytesForWire(rawBytes: ByteArray, mimeType: String): Pair<ByteArray, String>? {
        val lowerMime = mimeType.lowercase().substringBefore(';').trim()
        val nativelySupported = lowerMime == "image/png" || lowerMime == "image/jpeg" || lowerMime == "image/jpg" || lowerMime == "image/webp"
        if (nativelySupported && rawBytes.size <= TARGET_IMAGE_COMPRESS_THRESHOLD_BYTES) {
            val normalizedMime = if (lowerMime == "image/jpg") "image/jpeg" else lowerMime
            return rawBytes to normalizedMime
        }

        // Downscale & JPEG-compress oversized or non-standard images to stay well under Rust's 4 MiB limit.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) {
            return if (rawBytes.size <= MAX_WIRE_IMAGE_BYTES) rawBytes to lowerMime else null
        }

        var sampleSize = 1
        val longest = maxOf(srcW, srcH)
        while ((longest / (sampleSize * 2)) >= MAX_IMAGE_EDGE_PX) {
            sampleSize *= 2
        }
        val decoded = BitmapFactory.decodeByteArray(
            rawBytes,
            0,
            rawBytes.size,
            BitmapFactory.Options().apply { inSampleSize = sampleSize },
        ) ?: return null

        val scaled = scaleBitmapIfNeeded(decoded, MAX_IMAGE_EDGE_PX)
        if (scaled !== decoded) decoded.recycle()

        return try {
            for (quality in intArrayOf(82, 68, 52)) {
                val baos = ByteArrayOutputStream()
                if (scaled.compress(Bitmap.CompressFormat.JPEG, quality, baos)) {
                    val compressed = baos.toByteArray()
                    if (compressed.size <= MAX_WIRE_IMAGE_BYTES) {
                        return compressed to "image/jpeg"
                    }
                }
            }
            null
        } finally {
            scaled.recycle()
        }
    }

    private fun scaleBitmapIfNeeded(bitmap: Bitmap, maxEdge: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val longest = maxOf(w, h)
        if (longest <= maxEdge) return bitmap
        val scale = maxEdge.toFloat() / longest.toFloat()
        val dstW = (w * scale).toInt().coerceAtLeast(1)
        val dstH = (h * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, dstW, dstH, true)
    }
}
