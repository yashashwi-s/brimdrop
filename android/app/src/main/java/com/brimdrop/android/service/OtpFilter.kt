package com.brimdrop.android.service

import android.app.Notification
import android.service.notification.StatusBarNotification
import java.util.Locale

data class NotificationFilterDecision(
    val shouldDrop: Boolean,
    val reason: String? = null,
)

/**
 * Defense-in-depth OTP & Android 15 sensitive notification filter.
 *
 * Brimdrop explicitly drops OTP / 2FA / verification code notifications and respects Android's
 * sensitive notification redaction without ever requesting restricted SMS or sensitive permissions.
 */
object OtpFilter {
    const val ANDROID_REDACTED_SENSITIVE_TEXT = "sensitive notification content hidden"

    private val REDACTED_MARKERS = listOf(
        ANDROID_REDACTED_SENSITIVE_TEXT,
        "sensitive content hidden",
        "hidden sensitive notification",
        "contents hidden",
    )

    private val AUTHENTICATOR_PACKAGES = setOf(
        "com.google.android.apps.authenticator2",
        "com.authy.authy",
        "com.azure.authenticator",
        "com.microsoft.authenticator",
        "com.duosecurity.duomobile",
        "com.okta.android.auth",
        "org.fedorahosted.freeotp",
        "org.fedorahosted.freeotpplus",
        "com.beemdevelopment.aegis",
        "com.yubico.yubioath",
        "com.bitwarden.authenticator",
        "com.twofasapp",
    )

    private val STRONG_OTP_PHRASES = listOf(
        "one-time password",
        "one time password",
        "one-time passcode",
        "one time passcode",
        "one-time code",
        "one time code",
        "verification code",
        "2fa code",
        "two-factor code",
        "two factor code",
        "security code",
        "login code",
        "sign-in code",
        "sign in code",
        "signin code",
        "authentication code",
        "mfa code",
        "your otp",
        "otp is",
        "otp:",
        "passcode is",
        "do not share this code",
        "never share this code",
        "don't share this code",
        "use code",
    )

    private val NON_OTP_CODE_PHRASES = listOf(
        "zip code",
        "postal code",
        "area code",
        "promo code",
        "discount code",
        "coupon code",
        "source code",
        "error code",
        "status code",
        "qr code",
        "dress code",
        "color code",
        "bar code",
        "barcode",
        "invite code",
        "referral code",
        "gift code",
    )

    private val CONTEXTUAL_OTP_CUE_REGEX = Regex(
        "\\b(otp|2fa|mfa|passcode|verif(y|ication)|authenticat(e|ion)|sign[\\s-]?in|log[\\s-]?in|tan|security|code)\\b",
    )

    private val GOOGLE_PREFIX_OTP_REGEX = Regex("\\b[Gg]-\\d{6}\\b")
    private val NUMERIC_OTP_CODE_REGEX = Regex("(?<![\\d#$])(?:\\d{4,8}|\\d{3}[\\s-]\\d{3})(?!\\d)")

    /**
     * Pure-Kotlin evaluation entry point used by both runtime [BrimdropNotificationListener]
     * and JVM unit tests.
     */
    fun evaluate(
        packageName: String?,
        title: String?,
        body: String?,
        isFlaggedSensitive: Boolean = false,
    ): NotificationFilterDecision {
        if (isFlaggedSensitive) {
            return NotificationFilterDecision(shouldDrop = true, reason = "android_flag_sensitive")
        }

        val normalizedPkg = packageName?.trim()?.lowercase(Locale.US)
        if (!normalizedPkg.isNullOrEmpty() && normalizedPkg in AUTHENTICATOR_PACKAGES) {
            return NotificationFilterDecision(shouldDrop = true, reason = "authenticator_package")
        }

        val combinedRaw = "${title.orEmpty()} ${body.orEmpty()}".trim()
        if (combinedRaw.isEmpty()) {
            return NotificationFilterDecision(shouldDrop = false)
        }

        val lower = combinedRaw.lowercase(Locale.US)

        if (REDACTED_MARKERS.any { lower.contains(it) }) {
            return NotificationFilterDecision(shouldDrop = true, reason = "os_redacted_sensitive")
        }

        if (GOOGLE_PREFIX_OTP_REGEX.containsMatchIn(combinedRaw)) {
            return NotificationFilterDecision(shouldDrop = true, reason = "google_otp_pattern")
        }

        if (STRONG_OTP_PHRASES.any { lower.contains(it) }) {
            return NotificationFilterDecision(shouldDrop = true, reason = "strong_otp_phrase")
        }

        // Remove benign "code" phrases (e.g., promo code, zip code, error code) before running
        // contextual cue + 4-8 digit OTP matching so regular messages aren't false-flagged.
        var sanitized = lower
        for (benign in NON_OTP_CODE_PHRASES) {
            sanitized = sanitized.replace(benign, " ")
        }

        if (CONTEXTUAL_OTP_CUE_REGEX.containsMatchIn(sanitized) &&
            NUMERIC_OTP_CODE_REGEX.containsMatchIn(sanitized)
        ) {
            return NotificationFilterDecision(shouldDrop = true, reason = "otp_cue_with_digits")
        }

        return NotificationFilterDecision(shouldDrop = false)
    }

    /**
     * Inspects an Android [StatusBarNotification] including Android 15 sensitive-notification
     * flags/redaction before extracting text.
     */
    fun evaluateStatusBarNotification(sbn: StatusBarNotification): NotificationFilterDecision {
        val notification = sbn.notification
        val extras = notification.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
        val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        val subText = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
        val body = listOfNotNull(bigText, text, subText)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(" ")

        val sensitiveFlag = hasAndroidSensitiveFlag(notification)
        return evaluate(
            packageName = sbn.packageName,
            title = title,
            body = body,
            isFlaggedSensitive = sensitiveFlag,
        )
    }

    /**
     * Checks Android 15's internal `Notification.FLAG_SENSITIVE` (when present via framework field)
     * or `VISIBILITY_SECRET` combined with redacted content without ever requiring private APIs.
     */
    internal fun hasAndroidSensitiveFlag(notification: Notification): Boolean {
        val flagMask = cachedSensitiveFlagBit
        if (flagMask != 0 && (notification.flags and flagMask) != 0) {
            return true
        }
        if (notification.visibility == Notification.VISIBILITY_SECRET) {
            val text = notification.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.lowercase(Locale.US).orEmpty()
            if (text.isBlank() || REDACTED_MARKERS.any { text.contains(it) }) {
                return true
            }
        }
        return false
    }

    private val cachedSensitiveFlagBit: Int by lazy {
        try {
            val field = Notification::class.java.getDeclaredField("FLAG_SENSITIVE")
            field.getInt(null)
        } catch (_: Throwable) {
            0
        }
    }
}
