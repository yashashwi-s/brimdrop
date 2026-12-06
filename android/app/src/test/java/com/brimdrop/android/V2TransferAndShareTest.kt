package com.brimdrop.android

import android.content.ContextWrapper
import android.content.Intent
import com.brimdrop.android.bridge.CoreRepository
import com.brimdrop.android.bridge.DemoBrimdropEngineClient
import com.brimdrop.android.bridge.TransferPhase
import com.brimdrop.android.service.ClipboardSyncHelper
import com.brimdrop.android.service.ClipboardSyncResult
import com.brimdrop.android.service.LocalClipboardCapture
import com.brimdrop.android.transfer.FileTransferManager
import com.brimdrop.android.transfer.ReceivedFileExporter
import com.brimdrop.android.ui.screens.formatCompactClipboardSubtitle
import java.io.File
import java.util.Base64
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.brimdrop_ffi.ClipboardHistoryRecord
import uniffi.brimdrop_ffi.FfiClipboardState
import uniffi.brimdrop_ffi.FfiClipboardSyncOutcome
import uniffi.brimdrop_ffi.FfiEventKind
import uniffi.brimdrop_ffi.FfiFolderFileEntry

@OptIn(ExperimentalCoroutinesApi::class)
class V2TransferAndShareTest {

    @Test
    fun sanitizeRelativeSubdirsPreservesValidTreesAndRejectsTraversal() {
        assertEquals(emptyList<String>(), ReceivedFileExporter.sanitizeRelativeSubdirs(null))
        assertEquals(emptyList<String>(), ReceivedFileExporter.sanitizeRelativeSubdirs(""))
        assertEquals(emptyList<String>(), ReceivedFileExporter.sanitizeRelativeSubdirs("invoice.pdf"))
        assertEquals(
            listOf("TripAlbum", "Day1"),
            ReceivedFileExporter.sanitizeRelativeSubdirs("TripAlbum/Day1/IMG_001.jpg"),
        )
        assertEquals(
            listOf("Work", "Q3", "Slides"),
            ReceivedFileExporter.sanitizeRelativeSubdirs("Work\\Q3\\Slides\\deck.pdf"),
        )
        assertEquals(
            listOf("Trip", "Sub"),
            ReceivedFileExporter.sanitizeRelativeSubdirs("./Trip//Sub/photo.jpg"),
        )

        // Fail-closed on traversal, drive prefixes, control characters, and overlong segments
        assertEquals(emptyList<String>(), ReceivedFileExporter.sanitizeRelativeSubdirs("../secret/file.txt"))
        assertEquals(emptyList<String>(), ReceivedFileExporter.sanitizeRelativeSubdirs("Trip/../evil/file.txt"))
        assertEquals(emptyList<String>(), ReceivedFileExporter.sanitizeRelativeSubdirs("C:/Users/file.txt"))
        assertEquals(emptyList<String>(), ReceivedFileExporter.sanitizeRelativeSubdirs("Trip/\u0000bad/file.txt"))
        val overlong = "${"a".repeat(101)}/file.txt"
        assertEquals(emptyList<String>(), ReceivedFileExporter.sanitizeRelativeSubdirs(overlong))

        // Caps depth cleanly at 12 directory levels
        val deepPath = (1..16).joinToString("/") { "d$it" } + "/leaf.bin"
        val sanitizedDeep = ReceivedFileExporter.sanitizeRelativeSubdirs(deepPath)
        assertEquals(12, sanitizedDeep.size)
        assertEquals("d1", sanitizedDeep.first())
        assertEquals("d12", sanitizedDeep.last())
    }

    @Test
    fun waitingForAcceptPhaseAndBatchCompletedCoalesceCleanlyIntoHistory() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val demo = DemoBrimdropEngineClient()
        val repo = CoreRepository(
            nativeFactory = { demo },
            demoClient = demo,
            ioDispatcher = dispatcher,
            initialDemoMode = true,
        )
        assertTrue(repo.initialize().isSuccess)
        repo.pollEvents()

        // 1. Preparing phase
        demo.enqueueTestEvent(
            kind = FfiEventKind.TRANSFER_PROGRESS,
            title = "TripAlbum",
            body = "Preparing folder…",
            payloadJson = """{"transfer_id":"prep-1","prep_id":"prep-1","file_name":"TripAlbum","direction":"outbound","phase":"preparing","bytes_transferred":0,"total_bytes":5000000}""",
        )
        repo.pollEvents()
        assertEquals(1, repo.uiState.value.activeTransfers.size)
        assertEquals(TransferPhase.PREPARING, repo.uiState.value.activeTransfers.first().phase)

        // 2. waiting_for_accept phase replaces preparing placeholder via prep_id
        demo.enqueueTestEvent(
            kind = FfiEventKind.TRANSFER_PROGRESS,
            title = "TripAlbum",
            body = "Waiting for MacBook Pro to accept…",
            payloadJson = """{"transfer_id":"batch-abc","batch_id":"batch-abc","prep_id":"prep-1","file_name":"TripAlbum","direction":"outbound","phase":"waiting_for_accept","bytes_transferred":0,"total_bytes":5000000,"throughput_mbps":0.0}""",
        )
        repo.pollEvents()
        assertEquals(1, repo.uiState.value.activeTransfers.size)
        val waiting = repo.uiState.value.activeTransfers.first()
        assertEquals("batch-abc", waiting.id)
        assertEquals(TransferPhase.WAITING_FOR_ACCEPT, waiting.phase)
        assertTrue(waiting.isWaitingForAccept)
        assertEquals("Waiting for MacBook Pro to accept…", waiting.statusBody)

        // 3. Transferring phase
        demo.enqueueTestEvent(
            kind = FfiEventKind.TRANSFER_PROGRESS,
            title = "TripAlbum",
            payloadJson = """{"transfer_id":"batch-abc","batch_id":"batch-abc","prep_id":"prep-1","file_name":"TripAlbum","direction":"outbound","phase":"transferring","bytes_transferred":2500000,"total_bytes":5000000,"throughput_mbps":42.5}""",
        )
        repo.pollEvents()
        val transferring = repo.uiState.value.activeTransfers.first()
        assertEquals(TransferPhase.TRANSFERRING, transferring.phase)
        assertEquals(50, transferring.percent)
        assertEquals(42.5, transferring.throughputMbps, 0.01)

        // 4. BATCH_COMPLETED removes active progress and adds history item
        demo.enqueueTestEvent(
            kind = FfiEventKind.BATCH_COMPLETED,
            title = "TripAlbum",
            body = "3/3 files, 5000000 bytes",
            payloadJson = """{"transfer_id":"batch-abc","batch_id":"batch-abc","prep_id":"prep-1","file_name":"TripAlbum","total_files":3,"delivered_files":3,"corrupt_files":0,"total_bytes":5000000,"direction":"outbound"}""",
        )
        repo.pollEvents()
        assertTrue("Active transfers must clear after BATCH_COMPLETED", repo.uiState.value.activeTransfers.isEmpty())
        val history = repo.uiState.value.transferHistory.firstOrNull { it.id == "batch-abc" }
        assertNotNull(history)
        assertTrue(history!!.isBatch)
        assertEquals(3, history.deliveredFiles)
        assertEquals(5_000_000L, history.totalBytes)
    }

    @Test
    fun sendFolderEntriesSupportsHybridFdAndDiskPathsAndRejectsUnsafePaths() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val demo = DemoBrimdropEngineClient()
        val repo = CoreRepository(
            nativeFactory = { demo },
            demoClient = demo,
            ioDispatcher = dispatcher,
            initialDemoMode = true,
        )
        assertTrue(repo.initialize().isSuccess)
        val devId = DemoBrimdropEngineClient.DEMO_MAC_DEVICE_ID

        // Unsafe path traversal must be rejected
        val badRes = repo.sendFolderEntries(
            deviceId = devId,
            folderName = "Trip",
            entries = listOf(FfiFolderFileEntry(relativePath = "../escape.txt", filePath = null, fd = 12)),
        )
        assertTrue(badRes.isFailure)

        val tempFile = File.createTempFile("brimdrop_folder_", ".txt")
        try {
            tempFile.writeText("nested folder payload")
            val okRes = repo.sendFolderEntries(
                deviceId = devId,
                folderName = "TripAlbum",
                entries = listOf(
                    FfiFolderFileEntry(relativePath = "Day1/IMG_01.jpg", filePath = null, fd = 42),
                    FfiFolderFileEntry(relativePath = "notes.txt", filePath = tempFile.absolutePath, fd = null),
                ),
            )
            assertTrue(okRes.isSuccess)
            val receipt = okRes.getOrThrow()
            assertEquals(2u, receipt.totalFiles)
            assertEquals(2u, receipt.deliveredFiles)
            assertEquals(0u, receipt.corruptFiles)

            val historyItem = repo.uiState.value.transferHistory.firstOrNull { it.id == receipt.batchId }
            assertNotNull(historyItem)
            assertEquals("TripAlbum/ (2 files)", historyItem?.label)
            assertTrue(historyItem?.isBatch == true)
            assertTrue(historyItem?.verified == true)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun deduplicatedFileSentAndRelativePathFileReceivedPopulateHistoryCorrectly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val demo = DemoBrimdropEngineClient()
        val repo = CoreRepository(
            nativeFactory = { demo },
            demoClient = demo,
            ioDispatcher = dispatcher,
            initialDemoMode = true,
        )
        assertTrue(repo.initialize().isSuccess)
        val devId = DemoBrimdropEngineClient.DEMO_MAC_DEVICE_ID
        repo.pollEvents()

        val tempFile = File.createTempFile("brimdrop_dedup_", ".bin")
        try {
            tempFile.writeBytes(ByteArray(2048) { 7 })
            val receipt = repo.sendFile(devId, tempFile.absolutePath).getOrThrow()
            // Simulate Rust emitting FILE_SENT with deduplicated=true for the same transfer_id
            demo.enqueueTestEvent(
                kind = FfiEventKind.FILE_SENT,
                title = receipt.fileName,
                payloadJson = """{"transfer_id":"${receipt.transferId}","file_name":"${receipt.fileName}","file_size":2048,"deduplicated":true,"direction":"outbound"}""",
            )
            repo.pollEvents()
            val sentItem = repo.uiState.value.transferHistory.firstOrNull { it.id == receipt.transferId }
            assertNotNull(sentItem)
            assertTrue("Expected deduplicated=true on FILE_SENT history item", sentItem!!.deduplicated)
        } finally {
            tempFile.delete()
        }

        // Inbound FILE_RECEIVED carrying relative_path & deduplicated=false
        demo.enqueueTestEvent(
            kind = FfiEventKind.FILE_RECEIVED,
            title = "slides.pdf",
            body = "/tmp/slides.pdf",
            payloadJson = """{"transfer_id":"rx-folder-1","file_name":"slides.pdf","file_size":65536,"sha256_hex":"abcdef0123456789","verified":true,"saved_path":"/tmp/slides.pdf","relative_path":"Project/Deck/slides.pdf","batch_id":"b-99"}""",
        )
        repo.pollEvents()
        val received = repo.uiState.value.transferHistory.firstOrNull { it.id == "rx-folder-1" }
        assertNotNull(received)
        assertTrue(received!!.isInbound)
        assertFalse(received.deduplicated)
        assertEquals("Project/Deck/slides.pdf", received.relativePath)
    }

    @Test
    fun treeSegmentSanitizationAndRelativePathDisambiguationPreventCollisions() {
        assertEquals("safe_name.txt", FileTransferManager.sanitizeTreeSegment("safe_name.txt", "fallback"))
        assertEquals("fallback", FileTransferManager.sanitizeTreeSegment("..", "fallback"))
        assertEquals("fallback", FileTransferManager.sanitizeTreeSegment(".", "fallback"))
        assertEquals("a_b_c", FileTransferManager.sanitizeTreeSegment("a/b\\c", "fallback"))

        val used = HashSet<String>()
        assertEquals("sub/doc.pdf", FileTransferManager.disambiguateRelativePath("sub/doc.pdf", used))
        assertEquals("sub/doc (1).pdf", FileTransferManager.disambiguateRelativePath("sub/doc.pdf", used))
        assertEquals("sub/doc (2).pdf", FileTransferManager.disambiguateRelativePath("sub/doc.pdf", used))
    }

    @Test
    fun sharePayloadResolutionHandlesTextSingleAndMultiStreams() {
        val fakeUri1 = "content://media/external/images/1"
        val fakeUri2 = "content://media/external/images/2"

        // Text-only share -> SharePayload.Text
        val textPayload = ShareReceiveActivity.resolveSharePayload<String>(
            action = Intent.ACTION_SEND,
            streamUri = null,
            streamUris = null,
            extraText = "https://brimdrop.app",
        )
        assertTrue(textPayload is SharePayload.Text)
        assertEquals("https://brimdrop.app", (textPayload as SharePayload.Text).text)

        // Single stream wins over extraText (e.g. sharing a photo with a caption)
        val singlePayload = ShareReceiveActivity.resolveSharePayload(
            action = Intent.ACTION_SEND,
            streamUri = fakeUri1,
            streamUris = null,
            extraText = "Vacation caption",
        )
        assertTrue(singlePayload is SharePayload.SingleFile)
        assertEquals(fakeUri1, (singlePayload as SharePayload.SingleFile).uri)

        // ACTION_SEND_MULTIPLE with 1 item simplifies to SingleFile
        val oneOfMulti = ShareReceiveActivity.resolveSharePayload(
            action = Intent.ACTION_SEND_MULTIPLE,
            streamUri = null,
            streamUris = listOf(fakeUri1),
            extraText = null,
        )
        assertTrue(oneOfMulti is SharePayload.SingleFile)
        assertEquals(fakeUri1, (oneOfMulti as SharePayload.SingleFile).uri)

        // ACTION_SEND_MULTIPLE with 2+ items caps at MAX_PHOTO_BATCH_SIZE
        val manyUris = List(250) { "$fakeUri2/$it" }
        val multiPayload = ShareReceiveActivity.resolveSharePayload(
            action = Intent.ACTION_SEND_MULTIPLE,
            streamUri = null,
            streamUris = manyUris,
            extraText = null,
        )
        assertTrue(multiPayload is SharePayload.MultipleFiles)
        assertEquals(
            FileTransferManager.MAX_PHOTO_BATCH_SIZE,
            (multiPayload as SharePayload.MultipleFiles).uris.size,
        )

        // Unrelated action returns null
        assertNull(
            ShareReceiveActivity.resolveSharePayload<String>(
                action = Intent.ACTION_VIEW,
                streamUri = null,
                streamUris = null,
                extraText = "ignored",
            ),
        )
    }

    @Test
    fun incomingBinaryClipboardDecodesImageFromHistoryWithoutWritingLiteralMimeText() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val demo = DemoBrimdropEngineClient()
        var appliedText: String? = null
        var appliedImageBytes: ByteArray? = null
        var appliedImageMime: String? = null
        var appliedImageSha: String? = null

        val fakeContext = ContextWrapper(null)
        val repo = CoreRepository(
            nativeFactory = { demo },
            demoClient = demo,
            ioDispatcher = dispatcher,
            initialDemoMode = true,
            appContext = null,
            remoteTextClipboardApplier = { _, text, _ ->
                appliedText = text
                true
            },
            remoteImageClipboardApplier = { _, bytes, mime, sha ->
                appliedImageBytes = bytes
                appliedImageMime = mime
                appliedImageSha = sha
                true
            },
        )
        assertTrue(repo.initialize().isSuccess)
        repo.pollEvents()

        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4)
        val sha = ClipboardSyncHelper.computeSha256Hex(pngBytes)
        val b64 = Base64.getEncoder().encodeToString(pngBytes)

        demo.seedRemoteClipboardHistoryForTest(
            record = ClipboardHistoryRecord(
                id = "clip-img-1",
                mimeType = "image/png",
                text = null,
                payloadB64 = b64,
                sha256Hex = sha,
                timestampUnix = 1_800_000_000UL,
            ),
        )
        // Mirror exact Rust CoreEvent: body is "[image/png]" while payloadJson has has_binary=true!
        demo.enqueueTestEvent(
            kind = FfiEventKind.CLIPBOARD_RECEIVED,
            title = "Clipboard updated",
            body = "[image/png]",
            payloadJson = """{"id":"clip-img-1","mime_type":"image/png","sha256_hex":"$sha","has_binary":true,"updated_at_ms":1800000000000}""",
        )
        val drained = repo.pollEvents()
        repo.handleIncomingMacActionEvents(fakeContext, drained)

        assertNull("Binary clip must NEVER write literal '[image/png]' to text clipboard", appliedText)
        assertNotNull("Expected decoded image bytes to be applied", appliedImageBytes)
        assertArrayEquals(pngBytes, appliedImageBytes)
        assertEquals("image/png", appliedImageMime)
        assertEquals(sha, appliedImageSha)
        assertEquals("Photo", repo.uiState.value.lastClipboardText)
    }

    @Test
    fun outgoingImageClipboardRoundTripPreviewFormattingAndCachePruning() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val demo = DemoBrimdropEngineClient()
        val repo = CoreRepository(
            nativeFactory = { demo },
            demoClient = demo,
            ioDispatcher = dispatcher,
            initialDemoMode = true,
        )
        assertTrue(repo.initialize().isSuccess)
        val devId = DemoBrimdropEngineClient.DEMO_MAC_DEVICE_ID

        val jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 9, 8, 7, 6)
        val pushRes = ClipboardSyncHelper.pushCapturedClipboard(
            repository = repo,
            deviceId = devId,
            captured = LocalClipboardCapture.ReadyImage(
                bytes = jpegBytes,
                mimeType = "image/jpeg",
                updatedAtMs = System.currentTimeMillis(),
                label = "Photo",
            ),
        )
        assertEquals(ClipboardSyncResult.Sent, pushRes)

        val history = repo.clipboardHistory(devId)
        assertEquals(1, history.size)
        assertEquals("image/jpeg", history.last().mimeType)
        assertArrayEquals(jpegBytes, ClipboardSyncHelper.decodeBase64Payload(history.last().payloadB64))

        // Duplicate image push returns UNCHANGED
        val dupOutcome = repo.setLocalClipboardImage(
            deviceId = devId,
            mimeType = "image/jpeg",
            payloadB64 = Base64.getEncoder().encodeToString(jpegBytes),
        ).getOrThrow()
        assertEquals(FfiClipboardSyncOutcome.UNCHANGED, dupOutcome)

        // Photo preview formatting never exposes raw "[image/png]"
        assertEquals("Photo", ClipboardSyncHelper.formatDisplayPreview("image/png", "[image/png]"))
        assertEquals("Photo", ClipboardSyncHelper.formatDisplayPreview("text/plain", "[image/jpeg]"))
        assertEquals("hello world", ClipboardSyncHelper.formatDisplayPreview("text/plain", "hello\nworld"))

        val imageClipState = FfiClipboardState(
            mimeType = "image/png",
            preview = "[image/png]",
            sha256Hex = "abc",
            updatedAtMs = System.currentTimeMillis(),
            originIsLocal = false,
            peerInSync = true,
            lastSyncedAtMs = System.currentTimeMillis(),
        )
        assertEquals(
            "Photo · just now",
            formatCompactClipboardSubtitle(autoSyncEnabled = true, state = imageClipState, isConnected = true),
        )

        // File extensions & echo suppression
        assertEquals("jpg", ClipboardSyncHelper.fileExtensionForMime("image/jpeg"))
        assertEquals("webp", ClipboardSyncHelper.fileExtensionForMime("image/webp"))
        assertEquals("png", ClipboardSyncHelper.fileExtensionForMime("image/png"))
        ClipboardSyncHelper.recordAppliedRemoteImageBytes(jpegBytes)
        assertTrue(ClipboardSyncHelper.isRecentlyAppliedRemoteBytes(jpegBytes))
        assertFalse(ClipboardSyncHelper.isRecentlyAppliedRemoteBytes(byteArrayOf(1, 2, 3)))

        // Cache pruning keeps only latest 3 files
        val tmpDir = File(System.getProperty("java.io.tmpdir"), "brimdrop_clip_prune_${System.nanoTime()}").apply {
            mkdirs()
        }
        try {
            val files = (1..5).map { idx ->
                File(tmpDir, "clip_$idx.png").apply {
                    writeBytes(byteArrayOf(idx.toByte()))
                    setLastModified(1_000L * idx)
                }
            }
            ClipboardSyncHelper.pruneClipboardCacheDir(tmpDir, keepFile = files.last(), maxFiles = 3)
            val remaining = tmpDir.listFiles()?.map { it.name }?.sorted().orEmpty()
            assertEquals(listOf("clip_3.png", "clip_4.png", "clip_5.png"), remaining)
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
