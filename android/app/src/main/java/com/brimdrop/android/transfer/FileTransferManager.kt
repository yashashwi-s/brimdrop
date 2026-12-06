package com.brimdrop.android.transfer

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import com.brimdrop.android.bridge.CoreRepository
import com.brimdrop.android.service.BrimdropForegroundService
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.util.ArrayDeque
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.brimdrop_ffi.BatchTransferReceipt
import uniffi.brimdrop_ffi.FfiException
import uniffi.brimdrop_ffi.FfiFolderFileEntry
import uniffi.brimdrop_ffi.TransferReceipt

/**
 * Holds already-opened file handles or pre-staged files acquired BEFORE a transient share Activity
 * finishes, ensuring Android never revokes `FLAG_GRANT_READ_URI_PERMISSION` mid-transfer.
 */
data class PreparedSingleShare(
    val displayName: String,
    val knownSize: Long,
    val pfd: ParcelFileDescriptor?,
    val stagedFile: File?,
    val stagingDir: File?,
) : Closeable {
    override fun close() {
        runCatching { pfd?.close() }
        stagingDir?.deleteRecursively()
    }
}

data class PreparedMultiShare(
    val displayLabel: String,
    val totalBytes: Long,
    val entries: List<FfiFolderFileEntry>,
    val openedPfds: List<ParcelFileDescriptor>,
    val stagingDir: File?,
) : Closeable {
    override fun close() {
        openedPfds.forEach { pfd -> runCatching { pfd.close() } }
        stagingDir?.deleteRecursively()
    }
}

/**
 * Handles SAF / Android Photo Picker single-file, multi-file, folder-tree, and up-to-200-photo
 * batch transfers:
 * - Zero-copy [CoreRepository.sendFileFd] & [CoreRepository.sendFolderEntries] fast paths via
 *   `ContentResolver.openFileDescriptor` (cuts transfer flash I/O by 50% and eliminates staging latency).
 * - FD budget cap ([MAX_OPEN_FOLDER_FDS] = 64) with automatic 1 MiB buffered fallback staging for
 *   overflow or non-seekable virtual provider URIs, closing all FDs & cleaning temp files in `finally`.
 * - Elevates [BrimdropForegroundService] with `dataSync` only while active.
 */
class FileTransferManager(
    private val context: Context,
    private val repository: CoreRepository,
) {
    companion object {
        private const val TAG = "BrimdropTransfer"
        const val MAX_PHOTO_BATCH_SIZE = 200
        const val MAX_FOLDER_FILES = 500
        const val MAX_FOLDER_DEPTH = 16
        private const val MAX_OPEN_FOLDER_FDS = 64
        private const val COPY_BUFFER_BYTES = 1024 * 1024 // 1 MiB

        private val IGNORED_FOLDER_FILES = setOf(".DS_Store", "Thumbs.db", "desktop.ini")

        internal fun sanitizeTreeSegment(raw: String, fallback: String): String {
            val cleaned = raw
                .replace('/', '_')
                .replace('\\', '_')
                .replace(':', '_')
                .replace("\u0000", "")
                .trim()
                .take(100)
            return if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") fallback else cleaned
        }

        internal fun disambiguateRelativePath(
            relPath: String,
            usedPaths: MutableSet<String>,
        ): String {
            if (usedPaths.add(relPath)) return relPath
            val slashIdx = relPath.lastIndexOf('/')
            val dir = if (slashIdx >= 0) relPath.substring(0, slashIdx + 1) else ""
            val leaf = if (slashIdx >= 0) relPath.substring(slashIdx + 1) else relPath
            val dotIdx = leaf.lastIndexOf('.')
            val base = if (dotIdx > 0) leaf.substring(0, dotIdx) else leaf
            val ext = if (dotIdx > 0) leaf.substring(dotIdx) else ""
            var counter = 1
            while (counter < 10_000) {
                val candidate = "$dir$base ($counter)$ext"
                if (usedPaths.add(candidate)) return candidate
                counter++
            }
            val unique = "$dir${base}_${UUID.randomUUID().toString().take(6)}$ext"
            usedPaths.add(unique)
            return unique
        }
    }

    private data class DiscoveredTreeFile(
        val relativePath: String,
        val uri: Uri,
        val sizeBytes: Long,
    )

    fun inspectUri(uri: Uri): Pair<String, Long> {
        val (name, size) = queryDisplayNameAndSize(uri)
        return (name?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "file") to size
    }

    /**
     * Opens a single shared URI (preferring a zero-copy `ParcelFileDescriptor`, falling back to
     * immediate cache staging for virtual/non-seekable providers) BEFORE the calling Share Activity
     * finishes so Android cannot revoke URI read permission mid-transfer.
     */
    suspend fun prepareSingleShare(uri: Uri): Result<PreparedSingleShare> = withContext(Dispatchers.IO) {
        val (rawName, rawSize) = queryDisplayNameAndSize(uri)
        val displayName = rawName?.takeIf { it.isNotBlank() } ?: "file"
        val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
        if (pfd != null) {
            return@withContext Result.success(
                PreparedSingleShare(
                    displayName = displayName,
                    knownSize = rawSize,
                    pfd = pfd,
                    stagedFile = null,
                    stagingDir = null,
                ),
            )
        }
        val stagingDir = createStagingDir("share_single")
        try {
            val staged = stageUriToFile(uri = uri, targetDir = stagingDir, index = 0)
            Result.success(
                PreparedSingleShare(
                    displayName = displayName,
                    knownSize = staged.length().coerceAtLeast(rawSize),
                    pfd = null,
                    stagedFile = staged,
                    stagingDir = stagingDir,
                ),
            )
        } catch (t: Throwable) {
            stagingDir.deleteRecursively()
            Result.failure(t)
        }
    }

    /**
     * Transmits an already-prepared [PreparedSingleShare] handle and always closes FDs / cleans up
     * any staged files in `finally`. Safe to run on `BrimdropApplication.appScope` after Activity finish.
     */
    suspend fun sendPreparedSingleShare(
        deviceId: String,
        prepared: PreparedSingleShare,
    ): Result<TransferReceipt> = withContext(Dispatchers.IO) {
        BrimdropForegroundService.notifyTransferActive(context, prepared.displayName)
        try {
            when {
                prepared.pfd != null -> {
                    val fdRes = repository.sendFileFd(deviceId, prepared.pfd.fd, prepared.displayName)
                    if (fdRes.isSuccess || !shouldFallbackFromFdError(fdRes.exceptionOrNull())) {
                        fdRes
                    } else {
                        // Stream from the still-open ParcelFileDescriptor into a staged temp file
                        // without needing the revoked ContentResolver URI!
                        val fallbackDir = createStagingDir("share_fd_fallback")
                        try {
                            val staged = File(fallbackDir, sanitizeFileName(prepared.displayName, 0))
                            ParcelFileDescriptor.AutoCloseInputStream(prepared.pfd).use { input ->
                                FileOutputStream(staged).use { output ->
                                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                                    while (true) {
                                        val read = input.read(buffer)
                                        if (read <= 0) break
                                        output.write(buffer, 0, read)
                                    }
                                    output.flush()
                                }
                            }
                            repository.sendFile(deviceId, staged.absolutePath)
                        } finally {
                            fallbackDir.deleteRecursively()
                        }
                    }
                }
                prepared.stagedFile != null -> {
                    repository.sendFile(deviceId, prepared.stagedFile.absolutePath)
                }
                else -> Result.failure(IllegalStateException("No readable source for '${prepared.displayName}'."))
            }
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            prepared.close()
            BrimdropForegroundService.notifyTransferFinished(context)
        }
    }

    /**
     * Acquires up to [MAX_OPEN_FOLDER_FDS] zero-copy FDs and stages any overflow / virtual URIs
     * BEFORE a calling Share Activity closes.
     */
    suspend fun prepareMultipleShare(uris: List<Uri>): Result<PreparedMultiShare> = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Select at least one file to send."))
        }
        val capped = uris.take(MAX_PHOTO_BATCH_SIZE)
        val openedPfds = mutableListOf<ParcelFileDescriptor>()
        val entries = mutableListOf<FfiFolderFileEntry>()
        val usedNames = HashSet<String>()
        var stagingDir: File? = null
        var totalBytes = 0L

        try {
            capped.forEachIndexed { idx, uri ->
                val (rawName, size) = queryDisplayNameAndSize(uri)
                val safeLeaf = sanitizeTreeSegment(rawName ?: "item_${idx + 1}.bin", "item_${idx + 1}.bin")
                val uniqueRel = disambiguateRelativePath(safeLeaf, usedNames)
                totalBytes += size.coerceAtLeast(0L)

                val pfd = if (openedPfds.size < MAX_OPEN_FOLDER_FDS) {
                    openRegularFileDescriptor(uri)
                } else {
                    null
                }
                if (pfd != null) {
                    openedPfds.add(pfd)
                    entries.add(
                        FfiFolderFileEntry(
                            relativePath = uniqueRel,
                            filePath = null,
                            fd = pfd.fd,
                        ),
                    )
                } else {
                    val dir = stagingDir ?: createStagingDir("share_multi").also { stagingDir = it }
                    val staged = stageUriToFile(uri = uri, targetDir = dir, index = idx)
                    if (size <= 0L) totalBytes += staged.length()
                    entries.add(
                        FfiFolderFileEntry(
                            relativePath = uniqueRel,
                            filePath = staged.absolutePath,
                            fd = null,
                        ),
                    )
                }
            }
            if (entries.isEmpty()) {
                openedPfds.forEach { runCatching { it.close() } }
                stagingDir?.deleteRecursively()
                return@withContext Result.failure(IllegalArgumentException("No readable files were selected."))
            }
            Result.success(
                PreparedMultiShare(
                    displayLabel = if (entries.size == 1) entries.first().relativePath else "${entries.size} files",
                    totalBytes = totalBytes,
                    entries = entries,
                    openedPfds = openedPfds,
                    stagingDir = stagingDir,
                ),
            )
        } catch (t: Throwable) {
            openedPfds.forEach { runCatching { it.close() } }
            stagingDir?.deleteRecursively()
            Result.failure(t)
        }
    }

    suspend fun sendPreparedMultiShare(
        deviceId: String,
        prepared: PreparedMultiShare,
    ): Result<BatchTransferReceipt> = withContext(Dispatchers.IO) {
        BrimdropForegroundService.notifyTransferActive(context, prepared.displayLabel)
        try {
            repository.sendFolderEntries(
                deviceId = deviceId,
                folderName = "",
                entries = prepared.entries,
                displayLabel = prepared.displayLabel,
            )
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            prepared.close()
            BrimdropForegroundService.notifyTransferFinished(context)
        }
    }

    suspend fun sendSingleUri(deviceId: String, uri: Uri): Result<TransferReceipt> =
        withContext(Dispatchers.IO) {
            val (rawName, rawSize) = queryDisplayNameAndSize(uri)
            val displayName = rawName ?: "file"
            var stagingDir: File? = null
            val stagingId = "stage-${UUID.randomUUID().toString().take(8)}"
            BrimdropForegroundService.notifyTransferActive(context, displayName)
            try {
                // Fast path (P-A5): zero-copy Unix FD send directly from SAF ParcelFileDescriptor.
                val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
                if (pfd != null) {
                    val fdResult = pfd.use { descriptor ->
                        repository.sendFileFd(deviceId, descriptor.fd, displayName)
                    }
                    if (fdResult.isSuccess || !shouldFallbackFromFdError(fdResult.exceptionOrNull())) {
                        return@withContext fdResult
                    }
                    Log.i(TAG, "sendFileFd fell back to buffered staging for '$displayName': ${fdResult.exceptionOrNull()?.message}")
                }

                // Fallback path for virtual/non-seekable content URIs.
                stagingDir = createStagingDir("single")
                if (rawSize > 0L) {
                    repository.updateStagingProgress(stagingId, displayName, 0L, rawSize)
                }
                val stagedFile = stageUriToFile(
                    uri = uri,
                    targetDir = stagingDir,
                    index = 0,
                    stagingId = stagingId,
                    totalSize = rawSize,
                )
                // Clear local staging placeholder BEFORE core sendFile creates its own prep row (A10).
                repository.clearStagingProgress(stagingId)
                repository.sendFile(deviceId, stagedFile.absolutePath)
            } catch (t: Throwable) {
                repository.clearStagingProgress(stagingId)
                Result.failure(t)
            } finally {
                repository.clearStagingProgress(stagingId)
                stagingDir?.deleteRecursively()
                BrimdropForegroundService.notifyTransferFinished(context)
            }
        }

    private fun openRegularFileDescriptor(uri: Uri): ParcelFileDescriptor? {
        val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
            ?: return null
        // Guard against virtual/cloud SAF pipe FDs (statSize < 0) so they fall back cleanly to staging.
        if (pfd.statSize < 0L) {
            runCatching { pfd.close() }
            return null
        }
        return pfd
    }

    suspend fun sendMultipleUris(
        deviceId: String,
        uris: List<Uri>,
    ): Result<BatchTransferReceipt> = withContext(Dispatchers.IO) {
        val prepared = prepareMultipleShare(uris).getOrElse { return@withContext Result.failure(it) }
        sendPreparedMultiShare(deviceId, prepared)
    }

    /**
     * Walks a SAF [treeUri] recursively via [DocumentsContract.buildChildDocumentsUriUsingTree],
     * opening up to [MAX_OPEN_FOLDER_FDS] zero-copy FDs (staging any overflow or virtual provider
     * entries cleanly) and sends them via [CoreRepository.sendFolderEntries] with full subfolder
     * preservation. Always closes every [ParcelFileDescriptor] and deletes temp files in `finally`.
     */
    suspend fun sendFolderTreeUri(
        deviceId: String,
        treeUri: Uri,
    ): Result<BatchTransferReceipt> = withContext(Dispatchers.IO) {
        val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return@withContext Result.failure(IllegalArgumentException("Unable to read selected folder."))
        val folderName = queryTreeRootDisplayName(treeUri, rootDocId)
        val discovered = discoverTreeFiles(treeUri, rootDocId)
        if (discovered.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Selected folder '$folderName' is empty."))
        }

        val openedPfds = mutableListOf<ParcelFileDescriptor>()
        val entries = ArrayList<FfiFolderFileEntry>(discovered.size)
        var stagingDir: File? = null
        val stagingId = "folder-stage-${UUID.randomUUID().toString().take(8)}"

        BrimdropForegroundService.notifyTransferActive(
            context,
            "$folderName/ (${discovered.size} ${if (discovered.size == 1) "file" else "files"})",
        )
        try {
            discovered.forEachIndexed { idx, item ->
                val pfd = if (openedPfds.size < MAX_OPEN_FOLDER_FDS) {
                    openRegularFileDescriptor(item.uri)
                } else {
                    null
                }
                if (pfd != null) {
                    openedPfds.add(pfd)
                    entries.add(
                        FfiFolderFileEntry(
                            relativePath = item.relativePath,
                            filePath = null,
                            fd = pfd.fd,
                        ),
                    )
                } else {
                    val dir = stagingDir ?: createStagingDir("folder").also { stagingDir = it }
                    val staged = stageUriToFile(
                        uri = item.uri,
                        targetDir = dir,
                        index = idx,
                        stagingId = stagingId,
                        totalSize = item.sizeBytes,
                    )
                    entries.add(
                        FfiFolderFileEntry(
                            relativePath = item.relativePath,
                            filePath = staged.absolutePath,
                            fd = null,
                        ),
                    )
                }
            }
            repository.clearStagingProgress(stagingId)
            repository.sendFolderEntries(
                deviceId = deviceId,
                folderName = folderName,
                entries = entries,
            )
        } catch (t: Throwable) {
            repository.clearStagingProgress(stagingId)
            Result.failure(t)
        } finally {
            repository.clearStagingProgress(stagingId)
            openedPfds.forEach { pfd -> runCatching { pfd.close() } }
            stagingDir?.deleteRecursively()
            BrimdropForegroundService.notifyTransferFinished(context)
        }
    }

    private fun queryTreeRootDisplayName(treeUri: Uri, rootDocId: String): String {
        val rootUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
        val queried = runCatching {
            context.contentResolver.query(
                rootUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
        val fallback = rootDocId.substringAfterLast('/').substringAfterLast(':').ifBlank { "Folder" }
        return sanitizeTreeSegment(queried ?: fallback, "Folder")
    }

    private fun discoverTreeFiles(
        treeUri: Uri,
        rootDocId: String,
    ): List<DiscoveredTreeFile> {
        data class QueueDir(val docId: String, val relPrefix: String, val depth: Int)

        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        val queue = ArrayDeque<QueueDir>()
        queue.addLast(QueueDir(docId = rootDocId, relPrefix = "", depth = 0))
        val discovered = mutableListOf<DiscoveredTreeFile>()
        val usedPaths = HashSet<String>()

        while (queue.isNotEmpty() && discovered.size < MAX_FOLDER_FILES) {
            val current = queue.removeFirst()
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, current.docId)
            runCatching {
                context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)

                    while (cursor.moveToNext() && discovered.size < MAX_FOLDER_FILES) {
                        val childId = if (idIdx >= 0) cursor.getString(idIdx) else null
                        val rawName = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                        val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) else null
                        val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                        if (childId.isNullOrBlank() || rawName.isNullOrBlank()) continue
                        if (rawName in IGNORED_FOLDER_FILES) continue

                        val safeName = sanitizeTreeSegment(rawName, "item_${discovered.size + 1}")
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (current.depth + 1 < MAX_FOLDER_DEPTH) {
                                queue.addLast(
                                    QueueDir(
                                        docId = childId,
                                        relPrefix = "${current.relPrefix}$safeName/",
                                        depth = current.depth + 1,
                                    ),
                                )
                            }
                        } else {
                            // Rust's send_folder_entries prepends folderName automatically.
                            val uniqueRel = disambiguateRelativePath("${current.relPrefix}$safeName", usedPaths)
                            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                            discovered.add(
                                DiscoveredTreeFile(
                                    relativePath = uniqueRel,
                                    uri = docUri,
                                    sizeBytes = size.coerceAtLeast(0L),
                                ),
                            )
                        }
                    }
                }
            }.onFailure { err ->
                Log.w(TAG, "Failed to query folder children for '${current.relPrefix}': ${err.message}")
            }
        }
        return discovered
    }

    private fun shouldFallbackFromFdError(err: Throwable?): Boolean {
        if (err == null) return false
        if (err is FfiException.NotConnected ||
            err is FfiException.PermissionDenied ||
            err is FfiException.SessionException
        ) {
            return false
        }
        val msg = err.message.orEmpty()
        if (msg.contains("declined", ignoreCase = true) ||
            msg.contains("cancel", ignoreCase = true) ||
            msg.contains("not connected", ignoreCase = true) ||
            msg.contains("no response", ignoreCase = true) ||
            msg.contains("timed out", ignoreCase = true)
        ) {
            return false
        }
        return true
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

    private fun stageUriToFile(
        uri: Uri,
        targetDir: File,
        index: Int,
        stagingId: String? = null,
        totalSize: Long = 0L,
    ): File {
        val (queriedName, queriedSize) = queryDisplayNameAndSize(uri)
        val rawName = queriedName ?: "item_${index + 1}.bin"
        val effectiveTotal = if (totalSize > 0L) totalSize else queriedSize
        val safeName = sanitizeFileName(rawName, index)
        val outFile = File(targetDir, safeName)

        val inputStream = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Unable to open selected content URI: $uri")
        inputStream.use { input ->
            FileOutputStream(outFile).use { output ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                var copied = 0L
                var lastReportMs = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                    copied += read
                    if (stagingId != null) {
                        val nowMs = System.currentTimeMillis()
                        if (nowMs - lastReportMs >= 250L) {
                            lastReportMs = nowMs
                            repository.updateStagingProgress(
                                id = stagingId,
                                fileName = rawName,
                                bytesCopied = copied,
                                totalBytes = effectiveTotal.coerceAtLeast(copied),
                            )
                        }
                    }
                }
                output.flush()
                if (stagingId != null) {
                    repository.updateStagingProgress(
                        id = stagingId,
                        fileName = rawName,
                        bytesCopied = copied,
                        totalBytes = effectiveTotal.coerceAtLeast(copied),
                    )
                }
            }
        }
        return outFile
    }

    private fun queryDisplayNameAndSize(uri: Uri): Pair<String?, Long> {
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                    val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                    name to size
                } else {
                    null to 0L
                }
            } ?: (null to 0L)
        } catch (_: Exception) {
            null to 0L
        }
    }

    private fun sanitizeFileName(name: String, index: Int): String {
        val cleaned = name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(96)
        return "${"%03d".format(index)}_${cleaned.ifBlank { "file.bin" }}"
    }
}
