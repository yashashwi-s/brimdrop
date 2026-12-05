package com.brimdrop.android.transfer

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

data class ExportedReceivedFile(
    val uriString: String?,
    val fallbackPath: String?,
    val displayName: String,
    val mimeType: String,
)

/**
 * Exports verified received files from Brimdrop's app-private core directory into the user-visible
 * `Downloads/Brimdrop` folder via `MediaStore.Downloads` (API 29+) or public Downloads (API 26–28),
 * and creates safe `Intent.ACTION_VIEW` intents so notifications and Activity rows open files directly.
 */
object ReceivedFileExporter {
    private const val TAG = "BrimdropReceivedExport"
    private const val COPY_BUFFER_BYTES = 256 * 1024

    fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        if (ext.isNotEmpty()) {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
        }
        return "application/octet-stream"
    }

    fun exportToDownloads(
        context: Context,
        sourcePath: String?,
        displayName: String,
    ): ExportedReceivedFile? {
        val safeName = displayName.substringAfterLast('/').substringAfterLast('\\').ifBlank { "received_file" }
        val mimeType = guessMimeType(safeName)
        if (sourcePath.isNullOrBlank()) {
            return null
        }
        val sourceFile = File(sourcePath)
        if (!sourceFile.exists() || !sourceFile.isFile) {
            return null
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val exportedUri = exportViaMediaStore(context, sourceFile, safeName, mimeType)
            if (exportedUri != null) {
                runCatching { sourceFile.delete() }
                return ExportedReceivedFile(
                    uriString = exportedUri.toString(),
                    fallbackPath = null,
                    displayName = safeName,
                    mimeType = mimeType,
                )
            }
        } else {
            val exportedFile = exportViaLegacyDownloads(sourceFile, safeName)
            if (exportedFile != null) {
                runCatching { sourceFile.delete() }
                return ExportedReceivedFile(
                    uriString = null,
                    fallbackPath = exportedFile.absolutePath,
                    displayName = safeName,
                    mimeType = mimeType,
                )
            }
        }

        return ExportedReceivedFile(
            uriString = null,
            fallbackPath = sourceFile.absolutePath,
            displayName = safeName,
            mimeType = mimeType,
        )
    }

    fun buildOpenIntent(
        context: Context,
        uriString: String?,
        fallbackPath: String?,
        fileName: String,
    ): Intent? {
        val mime = guessMimeType(fileName)
        val targetUri: Uri? = when {
            !uriString.isNullOrBlank() -> runCatching { Uri.parse(uriString) }.getOrNull()
            !fallbackPath.isNullOrBlank() -> {
                val file = File(fallbackPath)
                if (file.exists()) {
                    runCatching {
                        FileProvider.getUriForFile(
                            context,
                            "${context.packageName}.fileprovider",
                            file,
                        )
                    }.getOrNull()
                } else {
                    null
                }
            }
            else -> null
        }
        if (targetUri == null) return null
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(targetUri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun openReceivedFile(
        context: Context,
        uriString: String?,
        fallbackPath: String?,
        fileName: String,
    ): Boolean {
        val intent = buildOpenIntent(context, uriString, fallbackPath, fileName) ?: return false
        return try {
            context.startActivity(intent)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to open received file '$fileName': ${t.message}")
            false
        }
    }

    private fun exportViaMediaStore(
        context: Context,
        sourceFile: File,
        displayName: String,
        mimeType: String,
    ): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, displayName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Brimdrop")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = runCatching {
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        }.getOrNull() ?: return null

        return try {
            val outStream = resolver.openOutputStream(uri)
                ?: throw IllegalStateException("openOutputStream returned null")
            FileInputStream(sourceFile).use { input ->
                outStream.use { output ->
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }
            val doneValues = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            resolver.update(uri, doneValues, null, null)
            uri
        } catch (t: Throwable) {
            Log.w(TAG, "MediaStore export failed for '$displayName': ${t.message}")
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun exportViaLegacyDownloads(sourceFile: File, displayName: String): File? {
        return try {
            val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val targetDir = File(downloads, "Brimdrop")
            if (!targetDir.exists() && !targetDir.mkdirs()) return null
            var candidate = File(targetDir, displayName)
            if (candidate.exists()) {
                val base = displayName.substringBeforeLast('.', displayName)
                val ext = displayName.substringAfterLast('.', "")
                var idx = 1
                while (candidate.exists() && idx < 1000) {
                    val numbered = if (ext.isNotEmpty() && base != displayName) "$base ($idx).$ext" else "$base ($idx)"
                    candidate = File(targetDir, numbered)
                    idx++
                }
            }
            FileInputStream(sourceFile).use { input ->
                FileOutputStream(candidate).use { output ->
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }
            candidate
        } catch (t: Throwable) {
            Log.w(TAG, "Legacy Downloads export failed for '$displayName': ${t.message}")
            null
        }
    }
}
