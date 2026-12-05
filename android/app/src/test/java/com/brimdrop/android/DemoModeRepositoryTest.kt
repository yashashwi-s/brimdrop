package com.brimdrop.android

import com.brimdrop.android.bridge.CoreRepository
import com.brimdrop.android.bridge.DemoBrimdropEngineClient
import java.io.File
import java.util.Base64
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.brimdrop_ffi.DeviceTelemetryRecord
import uniffi.brimdrop_ffi.FfiClipboardSyncOutcome
import uniffi.brimdrop_ffi.FfiConnectionState
import uniffi.brimdrop_ffi.FfiEventKind
import uniffi.brimdrop_ffi.FfiRouteKind
import uniffi.brimdrop_ffi.RecentMediaRecord

@OptIn(ExperimentalCoroutinesApi::class)
class DemoModeRepositoryTest {

    @Test
    fun demoModePairingSingleUseRevocationTransfersOtpDropAndSelftest() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val demo = DemoBrimdropEngineClient()
        val repo = CoreRepository(
            nativeFactory = { demo },
            demoClient = demo,
            ioDispatcher = dispatcher,
            initialDemoMode = false,
        )

        // Enable Demo Mode
        assertTrue(repo.setDemoMode(true).isSuccess)
        assertTrue(repo.uiState.value.isDemoMode)
        assertEquals(1, repo.uiState.value.pairedDevices.size)
        assertEquals(4, repo.uiState.value.routes.size)

        // Redeem a fresh pairing URI (must succeed once and fail on replay)
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { (it + 9).toByte() })
        val node = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"
        val exp = (System.currentTimeMillis() / 1000L) + 300L
        val uri = "brimdrop://pair?v=1&node=$node&token=$token&exp=$exp&name=Studio%20Mac&lan=192.168.1.50:54321"

        val firstPair = repo.redeemPairingUri(uri)
        assertTrue(firstPair.isSuccess)
        val newMacId = firstPair.getOrThrow().deviceId
        assertEquals(2, repo.uiState.value.pairedDevices.size)

        // Re-redeeming same one-time URI must fail!
        val replayPair = repo.redeemPairingUri(uri)
        assertTrue(replayPair.isFailure)

        // OTP notifications must be dropped and increment droppedOtpCount
        val otpResult = repo.forwardNotification(
            deviceId = newMacId,
            packageName = "com.google.android.apps.messaging",
            appName = "Messages",
            title = "Bank Verification",
            body = "Your verification code is 492817",
            isFlaggedSensitive = false,
        )
        assertTrue(otpResult.isSuccess)
        assertFalse(otpResult.getOrThrow())
        assertEquals(1, repo.uiState.value.droppedOtpCount)

        // Normal notification must succeed
        val normalResult = repo.forwardNotification(
            deviceId = newMacId,
            packageName = "com.slack",
            appName = "Slack",
            title = "Release Sync",
            body = "Ready to ship Android build",
            isFlaggedSensitive = false,
        )
        assertTrue(normalResult.isSuccess)
        assertTrue(normalResult.getOrThrow())

        // Single file and photo batch SHA-256 transfers
        val tempFile = File.createTempFile("brimdrop_demo_", ".bin")
        try {
            tempFile.writeBytes(ByteArray(4096) { (it % 251).toByte() })
            val fileReceipt = repo.sendFile(newMacId, tempFile.absolutePath).getOrThrow()
            assertTrue(fileReceipt.delivered)
            assertEquals(64, fileReceipt.sha256Hex.length)

            val batchReceipt = repo.sendPhotoBatch(
                newMacId,
                listOf(tempFile.absolutePath, tempFile.absolutePath),
            ).getOrThrow()
            assertEquals(2u, batchReceipt.totalFiles)
            assertEquals(2u, batchReceipt.deliveredFiles)
            assertEquals(0u, batchReceipt.corruptFiles)
            assertEquals(2, repo.uiState.value.transferHistory.size)
        } finally {
            tempFile.delete()
        }

        // Loopback self-test report
        val selftest = repo.runLocalLoopbackSelftest().getOrThrow()
        assertTrue(selftest.passed)
        assertTrue(selftest.sha256Verified)
        assertTrue(selftest.reconnectMs < 3000UL)

        // Revoking removes the newly paired Mac
        assertTrue(repo.revokeDevice(newMacId).isSuccess)
        assertEquals(1, repo.uiState.value.pairedDevices.size)
    }

    @Test
    fun demoEngineSupportsStartWithOptionsConnectTelemetryRecentMediaAndTrustedAutoAccept() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val demo = DemoBrimdropEngineClient()
        val repo = CoreRepository(
            nativeFactory = { demo },
            demoClient = demo,
            ioDispatcher = dispatcher,
            initialDemoMode = true,
        )

        assertTrue(repo.startEngine(relayUrls = listOf("https://relay.brimdrop.app"), localOnly = true).isSuccess)
        val devId = DemoBrimdropEngineClient.DEMO_MAC_DEVICE_ID

        val connectedRoute = repo.connectDevice(devId).getOrThrow()
        assertEquals(FfiRouteKind.LAN_DIRECT, connectedRoute.kind)
        assertEquals(FfiConnectionState.CONNECTED, repo.uiState.value.connectionStatus.state)
        assertTrue(repo.receivedFilesDir().endsWith("/Received"))

        // Trusted auto-accept toggle persists across queries
        assertTrue(demo.isTrustedAutoAccept(devId))
        assertTrue(repo.setTrustedAutoAccept(devId, false).isSuccess)
        assertFalse(demo.isTrustedAutoAccept(devId))
        assertFalse(repo.uiState.value.isTrustedAutoAccept)
        assertTrue(repo.setTrustedAutoAccept(devId, true).isSuccess)
        assertTrue(repo.uiState.value.isTrustedAutoAccept)

        // Live telemetry update & lookup
        val telemetry = DeviceTelemetryRecord(
            batteryPercent = 73u,
            isCharging = true,
            networkType = "5G",
            freeStorageMb = 24_500UL,
            updatedAtUnix = 1_800_000_000UL,
        )
        demo.updateDeviceTelemetry(devId, telemetry)
        val fetched = demo.getDeviceTelemetry(devId)
        assertNotNull(fetched)
        assertEquals(73u.toUByte(), fetched?.batteryPercent)
        assertEquals("5G", fetched?.networkType)
        assertTrue(fetched?.isCharging == true)

        // Recent media publishing caps cleanly at 12 items
        val sampleItems = (1..15).map { idx ->
            RecentMediaRecord(
                mediaId = "photo-$idx",
                fileName = "IMG_$idx.jpg",
                mimeType = "image/jpeg",
                sizeBytes = 256_000UL,
                capturedAtUnix = (1_800_000_000L + idx).toULong(),
                thumbnailB64 = "AAAA",
            )
        }
        assertEquals(15, repo.publishRecentMedia(devId, sampleItems).getOrThrow())
        assertEquals(12, demo.listRecentMedia(devId).size)
    }

    @Test
    fun exportDiagnosticsJsonContainsZeroPiiAfterUserActivity() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val demo = DemoBrimdropEngineClient()
        val repo = CoreRepository(
            nativeFactory = { demo },
            demoClient = demo,
            ioDispatcher = dispatcher,
            initialDemoMode = true,
        )
        repo.initialize()
        val devId = DemoBrimdropEngineClient.DEMO_MAC_DEVICE_ID

        val secretNotifTitle = "PRIVATE_DOCTOR_TITLE_9912"
        val secretNotifBody = "CONFIDENTIAL_LAB_RESULT_XYZ"
        val secretClipboard = "SUPER_SECRET_CLIPBOARD_TOKEN_7741"
        val secretFile = File.createTempFile("TAX_RETURN_SECRET_FILE_", ".pdf")

        try {
            secretFile.writeBytes(ByteArray(1024) { 42 })
            assertTrue(
                repo.forwardNotification(
                    deviceId = devId,
                    packageName = "com.slack",
                    appName = "Slack",
                    title = secretNotifTitle,
                    body = secretNotifBody,
                ).isSuccess,
            )
            assertTrue(repo.sendClipboard(devId, secretClipboard).isSuccess)
            assertTrue(repo.sendFile(devId, secretFile.absolutePath).isSuccess)

            val diagnostics = repo.exportDiagnosticsJson()
            assertTrue(diagnostics.contains("\"pii_free\":true"))
            assertTrue(diagnostics.contains("\"brimdrop/sync/1\""))
            assertFalse("Notification title leaked into diagnostics", diagnostics.contains(secretNotifTitle))
            assertFalse("Notification body leaked into diagnostics", diagnostics.contains(secretNotifBody))
            assertFalse("Clipboard text leaked into diagnostics", diagnostics.contains(secretClipboard))
            assertFalse("File name leaked into diagnostics", diagnostics.contains(secretFile.name))
            assertFalse("File path leaked into diagnostics", diagnostics.contains(secretFile.absolutePath))
            assertFalse("Raw LAN IP leaked into diagnostics", diagnostics.contains("192.168.1.42"))
        } finally {
            secretFile.delete()
        }
    }

    @Test
    fun singleEventDrainPreservesEventsUntilExplicitPollOrWait() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val demo = DemoBrimdropEngineClient()
        val repo = CoreRepository(
            nativeFactory = { demo },
            demoClient = demo,
            ioDispatcher = dispatcher,
            initialDemoMode = true,
        )
        // Initialize & connect must NOT drain queued events (A1)
        assertTrue(repo.initialize().isSuccess)
        val devId = DemoBrimdropEngineClient.DEMO_MAC_DEVICE_ID
        assertTrue(repo.connectDevice(devId).isSuccess)
        assertTrue(repo.setTrustedAutoAccept(devId, false).isSuccess)

        val drained = repo.waitForEvents(timeoutMs = 50L)
        assertTrue("Queued events must survive refreshLocked until waitForEvents/pollEvents", drained.isNotEmpty())
        assertTrue(drained.any { it.kind == FfiEventKind.ENGINE_STARTED || it.kind == FfiEventKind.ROUTE_UPDATED })

        // Subsequent poll when empty returns immediately without error
        assertTrue(repo.pollEvents().isEmpty())
    }

    @Test
    fun localClipboardSyncEchoSuppressionOfflinePendingAndIdleMode() = runTest {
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

        // First set -> SENT
        val first = repo.setLocalClipboard(devId, "hello brimdrop", updatedAtMs = 1_000L).getOrThrow()
        assertEquals(FfiClipboardSyncOutcome.SENT, first)
        assertNotNull(repo.uiState.value.clipboardState)
        assertEquals("hello brimdrop", repo.uiState.value.clipboardState?.preview)

        // Identical text -> UNCHANGED (no echo)
        val dup = repo.setLocalClipboard(devId, "hello brimdrop", updatedAtMs = 2_000L).getOrThrow()
        assertEquals(FfiClipboardSyncOutcome.UNCHANGED, dup)

        // Idle mode drops state to IDLE -> new clipboard returns PENDING_OFFLINE
        repo.enterIdleMode()
        assertEquals(FfiConnectionState.IDLE, repo.uiState.value.connectionStatus.state)
        val offline = repo.setLocalClipboard(devId, "copied while idle", updatedAtMs = 3_000L).getOrThrow()
        assertEquals(FfiClipboardSyncOutcome.PENDING_OFFLINE, offline)
        assertFalse(repo.uiState.value.clipboardState?.peerInSync ?: true)

        repo.exitIdleMode()
        assertTrue(repo.connectDevice(devId).isSuccess)
        assertEquals(FfiConnectionState.CONNECTED, repo.uiState.value.connectionStatus.state)

        // Notification with real sbn.key ID & zero-copy sendFileFd
        assertTrue(
            repo.forwardNotification(
                deviceId = devId,
                packageName = "com.slack",
                appName = "Slack",
                title = "Ping",
                body = "Build green",
                notificationId = "0|com.slack|42|null|10123",
            ).getOrThrow(),
        )
        val fdReceipt = repo.sendFileFd(devId, fd = 99, displayName = "report.pdf").getOrThrow()
        assertTrue(fdReceipt.delivered)
        assertEquals("report.pdf", fdReceipt.fileName)
        assertEquals(60L, com.brimdrop.android.service.ServiceWatchdogWorker.INTERVAL_MINUTES)
    }
}
