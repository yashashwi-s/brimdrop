package com.brimdrop.android.transfer

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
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
    private const val PREFS_NAME = "brimdrop_user_prefs"
    private const val KEY_CUSTOM_SAVE_TREE_URI = "custom_save_tree_uri"
    private const val KEY_CUSTOM_SAVE_LABEL = "custom_save_tree_label"

    fun hasCustomSaveFolder(context: Context): Boolean =
        !context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CUSTOM_SAVE_TREE_URI, null)
            .isNullOrBlank()

    fun getCustomSaveFolderLabel(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_CUSTOM_SAVE_LABEL, null)
        return saved?.takeIf { it.isNotBlank() } ?: "Downloads/Brimdrop"
    }

    fun setCustomSaveFolder(context: Context, treeUri: Uri): String {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { context.contentResolver.takePersistableUriPermission(treeUri, flags) }
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
        val label = docId
            ?.substringAfter(':', docId)
            ?.trim('/')
            ?.ifBlank { "Selected folder" }
            ?: "Selected folder"
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CUSTOM_SAVE_TREE_URI, treeUri.toString())
            .putString(KEY_CUSTOM_SAVE_LABEL, label)
            .apply()
        return label
    }

    fun clearCustomSaveFolder(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.getString(KEY_CUSTOM_SAVE_TREE_URI, null)?.let { raw ->
            runCatching {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                context.contentResolver.releasePersistableUriPermission(Uri.parse(raw), flags)
            }
        }
        prefs.edit()
            .remove(KEY_CUSTOM_SAVE_TREE_URI)
            .remove(KEY_CUSTOM_SAVE_LABEL)
            .apply()
    }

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

        // Respect user-chosen SAF save folder if configured.
        val customUri = exportViaCustomTree(context, sourceFile, safeName, mimeType)
        if (customUri != null) {
            runCatching { sourceFile.delete() }
            return ExportedReceivedFile(
                uriString = customUri.toString(),
                fallbackPath = null,
                displayName = safeName,
                mimeType = mimeType,
            )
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

    private fun exportViaCustomTree(
        context: Context,
        sourceFile: File,
        displayName: String,
        mimeType: String,
    ): Uri? {
        val rawTree = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CUSTOM_SAVE_TREE_URI, null)
            ?.takeIf { it.isNotBlank() }
            ?: return null
        return try {
            val treeUri = Uri.parse(rawTree)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(
                treeUri,
                DocumentsContract.getTreeDocumentId(treeUri),
            )
            val createdUri = DocumentsContract.createDocument(
                context.contentResolver,
                parentDocUri,
                mimeType,
                displayName,
            ) ?: return null
            val outStream = context.contentResolver.openOutputStream(createdUri)
                ?: throw IllegalStateException("openOutputStream returned null for custom tree")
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
            createdUri
        } catch (t: Throwable) {
            Log.w(TAG, "Custom folder export failed for '$displayName', falling back to Downloads/Brimdrop: ${t.message}")
            null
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
