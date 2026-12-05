package com.brimdrop.android

import com.brimdrop.android.service.OtpFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OtpFilterTest {

    @Test
    fun dropsAndroidSensitiveFlagUnconditionally() {
        val result = OtpFilter.evaluate(
            packageName = "com.google.android.apps.messaging",
            title = "Messages",
            body = "Hello there",
            isFlaggedSensitive = true,
        )
        assertTrue(result.shouldDrop)
        assertEquals("android_flag_sensitive", result.reason)
    }

    @Test
    fun dropsAndroid15OsRedactedPlaceholder() {
        val result = OtpFilter.evaluate(
            packageName = "com.google.android.apps.messaging",
            title = "Bank Alert",
            body = "Sensitive notification content hidden",
            isFlaggedSensitive = false,
        )
        assertTrue(result.shouldDrop)
        assertEquals("os_redacted_sensitive", result.reason)
    }

    @Test
    fun dropsSmsAndBankOtpVerificationCodes() {
        val otpSamples = listOf(
            "Bank" to "Your one-time password is 482910. Do not share it.",
            "Google" to "G-839201 is your Google verification code.",
            "Messages" to "Use code 914 205 to sign in to your account.",
            "Auth" to "Your 2FA code is 774128",
            "Security" to "Login passcode: 601944 expires in 5 minutes.",
            "Stripe" to "Verification code 551029",
            "PayPal" to "Security code: 339104. Never share this code.",
        )

        for ((title, body) in otpSamples) {
            val result = OtpFilter.evaluate(
                packageName = "com.google.android.apps.messaging",
                title = title,
                body = body,
            )
            assertTrue("Expected OTP to be dropped for '$title: $body'", result.shouldDrop)
        }
    }

    @Test
    fun dropsKnownAuthenticatorAppNotifications() {
        val result = OtpFilter.evaluate(
            packageName = "com.duosecurity.duomobile",
            title = "Login Request",
            body = "Approve sign-in from macOS?",
        )
        assertTrue(result.shouldDrop)
        assertEquals("authenticator_package", result.reason)
    }

    @Test
    fun allowsNormalNonOtpMessagesAndBenignNumbers() {
        val normalSamples = listOf(
            Triple("com.slack", "Design Review", "Standup starts in 5 minutes in Room 402"),
            Triple("com.whatsapp", "Alex", "Are we still on for dinner at 7:30?"),
            Triple("com.amazon.mShop.android.shopping", "Delivery Update", "Your order #123456 has shipped"),
            Triple("com.google.android.gm", "Billing", "Invoice total is $1250 for zip code 94105"),
            Triple("com.spotify.music", "Promo", "Use promo code 2025 for 20% off merch"),
            Triple("com.github.android", "Pull Request", "Merged PR #4821 — status code 200 verified"),
        )

        for ((pkg, title, body) in normalSamples) {
            val result = OtpFilter.evaluate(pkg, title, body, isFlaggedSensitive = false)
            assertFalse("Expected normal message to be allowed: '$title: $body' (reason=${result.reason})", result.shouldDrop)
        }
    }
}
