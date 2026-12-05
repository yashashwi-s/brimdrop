package com.brimdrop.android

import com.brimdrop.android.service.ClipboardPrivacyGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardPrivacyGuardTest {
    @Test
    fun blocksAndroid13SensitiveClipboardExtra() {
        val decision = ClipboardPrivacyGuard.evaluate(
            text = "MySuperSecretPassword!99",
            clipLabel = "Bitwarden",
            isSensitiveExtra = true,
        )
        assertTrue(decision.shouldBlock)
        assertEquals("android_extra_is_sensitive", decision.reason)
    }

    @Test
    fun blocksPasswordManagerClipLabels() {
        val decision = ClipboardPrivacyGuard.evaluate(
            text = "random-token-xyz",
            clipLabel = "1Password Password",
            isSensitiveExtra = false,
        )
        assertTrue(decision.shouldBlock)
        assertEquals("password_manager_label", decision.reason)
    }

    @Test
    fun blocksOtpVerificationCodesInClipboard() {
        val decision = ClipboardPrivacyGuard.evaluate(
            text = "Your verification code is 492817. Do not share this code.",
            clipLabel = "Copied text",
            isSensitiveExtra = false,
        )
        assertTrue(decision.shouldBlock)
        assertEquals("otp_clipboard_guard", decision.reason)
    }

    @Test
    fun allowsNormalUrlsNotesAndOrderNumbers() {
        val urlDecision = ClipboardPrivacyGuard.evaluate(
            text = "https://brimdrop.app/benchmarks",
            clipLabel = "Chrome",
            isSensitiveExtra = false,
        )
        assertFalse(urlDecision.shouldBlock)

        val zipDecision = ClipboardPrivacyGuard.evaluate(
            text = "Ship package to zip code 94107",
            clipLabel = "Notes",
            isSensitiveExtra = false,
        )
        assertFalse(zipDecision.shouldBlock)
    }
}
