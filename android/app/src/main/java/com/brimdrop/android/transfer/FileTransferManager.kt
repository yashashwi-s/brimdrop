package com.brimdrop.android.transfer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.brimdrop.android.bridge.CoreRepository
import com.brimdrop.android.service.BrimdropForegroundService
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.brimdrop_ffi.BatchTransferReceipt
import uniffi.brimdrop_ffi.TransferReceipt

/**
 * Handles SAF / Android Photo Picker single-file and up-to-200-photo batch transfers:
 * streams content URIs into app-private cache, delegates SHA-256 chunked QUIC transfer to
 * [CoreRepository], elevates the foreground service with `dataSync` only while active, and
 * always removes temporary staged copies in `finally`.
 */
class FileTransferManager(
    private val context: Context,
    private val repository: CoreRepository,
) {
    companion object {
        const val MAX_PHOTO_BATCH_SIZE = 200
        private const val COPY_BUFFER_BYTES = 64 * 1024
    }

    suspend fun sendSingleUri(deviceId: String, uri: Uri): Result<TransferReceipt> =
        withContext(Dispatchers.IO) {
            val stagingDir = createStagingDir("single")
            BrimdropForegroundService.notifyTransferActive(context, "Single file")
            try {
                val stagedFile = stageUriToFile(uri, stagingDir, index = 0)
                repository.sendFile(deviceId, stagedFile.absolutePath)
            } catch (t: Throwable) {
                Result.failure(t)
            } finally {
                stagingDir.deleteRecursively()
                BrimdropForegroundService.notifyTransferFinished(context)
            }
        }

    suspend fun sendPhotoBatchUris(
        deviceId: String,
        uris: List<Uri>,
    ): Result<BatchTransferReceipt> = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Select at least one photo to send."))
        }
        val cappedUris = uris.take(MAX_PHOTO_BATCH_SIZE)
        val stagingDir = createStagingDir("batch")
        BrimdropForegroundService.notifyTransferActive(context, "${cappedUris.size} photos")
        try {
            val stagedPaths = cappedUris.mapIndexed { idx, uri ->
                stageUriToFile(uri, stagingDir, index = idx).absolutePath
            }
            repository.sendPhotoBatch(deviceId, stagedPaths)
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            stagingDir.deleteRecursively()
            BrimdropForegroundService.notifyTransferFinished(context)
        }
    }

    private fun createStagingDir(prefix: String): File {
        val root = File(context.cacheDir, "brimdrop_outbound")
        val dir = File(root, "${prefix}_${UUID.randomUUID().toString().take(8)}")
        dir.mkdirs()
        return dir
    }

    private fun stageUriToFile(uri: Uri, targetDir: File, index: Int): File {
        val rawName = queryDisplayName(uri) ?: "item_${index + 1}.bin"
        val safeName = sanitizeFileName(rawName, index)
        val outFile = File(targetDir, safeName)

        val inputStream = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Unable to open selected content URI: $uri")
        inputStream.use { input ->
            FileOutputStream(outFile).use { output ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                }
                output.flush()
            }
        }
        return outFile
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun sanitizeFileName(name: String, index: Int): String {
        val cleaned = name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(96)
        return "${"%03d".format(index)}_${cleaned.ifBlank { "file.bin" }}"
    }
}
