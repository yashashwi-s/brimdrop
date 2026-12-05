package com.wayspan.android

import com.wayspan.android.bridge.CoreRepository
import com.wayspan.android.bridge.DemoWayspanEngineClient
import java.io.File
import java.util.Base64
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DemoModeRepositoryTest {

    @Test
    fun demoModePairingSingleUseRevocationTransfersOtpDropAndSelftest() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val demo = DemoWayspanEngineClient()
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
        val uri = "wayspan://pair?v=1&node=$node&token=$token&exp=$exp&name=Studio%20Mac&lan=192.168.1.50:54321"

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
        val tempFile = File.createTempFile("wayspan_demo_", ".bin")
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
}
