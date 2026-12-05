package com.brimdrop.android.service

import android.content.ClipData
import android.content.ClipDescription
import android.os.Build
import java.util.Locale

data class ClipboardFilterDecision(
    val shouldBlock: Boolean,
    val reason: String? = null,
)

/**
 * Defense-in-depth Android clipboard privacy shield.
 *
 * Strictly prevents passwords, passkeys, and OTP codes copied from password managers
 * (Android 13+ `ClipDescription.EXTRA_IS_SENSITIVE`, Bitwarden, 1Password, KeePassDX, Proton Pass)
 * from ever syncing over the wire to a paired Mac.
 */
object ClipboardPrivacyGuard {
    const val EXTRA_IS_SENSITIVE_KEY = "android.content.extra.IS_SENSITIVE"

    private val PASSWORD_MANAGER_LABELS = setOf(
        "1password",
        "bitwarden",
        "keepass",
        "keepassdx",
        "proton pass",
        "dashlane",
        "lastpass",
        "enpass",
        "nordpass",
        "password",
        "passcode",
        "totp",
        "otp",
    )

    fun evaluate(
        text: String?,
        clipLabel: String? = null,
        isSensitiveExtra: Boolean = false,
    ): ClipboardFilterDecision {
        if (isSensitiveExtra) {
            return ClipboardFilterDecision(shouldBlock = true, reason = "android_extra_is_sensitive")
        }
        val normalizedLabel = clipLabel?.trim()?.lowercase(Locale.US).orEmpty()
        if (normalizedLabel.isNotEmpty() && PASSWORD_MANAGER_LABELS.any { normalizedLabel.contains(it) }) {
            return ClipboardFilterDecision(shouldBlock = true, reason = "password_manager_label")
        }
        if (!text.isNullOrBlank()) {
            val otpDecision = OtpFilter.evaluate(
                packageName = null,
                title = clipLabel,
                body = text,
                isFlaggedSensitive = false,
            )
            if (otpDecision.shouldDrop) {
                return ClipboardFilterDecision(shouldBlock = true, reason = "otp_clipboard_guard")
            }
        }
        return ClipboardFilterDecision(shouldBlock = false)
    }

    fun evaluateClip(clip: ClipData?): ClipboardFilterDecision {
        if (clip == null || clip.itemCount == 0) {
            return ClipboardFilterDecision(shouldBlock = false)
        }
        val desc = clip.description
        val extras = desc?.extras
        val isSensitive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
        } else {
            extras?.getBoolean(EXTRA_IS_SENSITIVE_KEY, false) == true
        }
        val text = clip.getItemAt(0)?.text?.toString()
        val label = desc?.label?.toString()
        return evaluate(text = text, clipLabel = label, isSensitiveExtra = isSensitive)
    }
}
