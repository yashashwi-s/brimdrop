package com.brimdrop.android.util

import java.net.InetAddress
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Base64

data class ParsedPairingUri(
    val rawUri: String,
    val version: Int,
    val nodeId: String,
    val token: String,
    val deviceName: String,
    val expiresAtUnix: Long,
    val relayUrl: String?,
    val lanAddrs: List<String>,
    val tailscaleUrl: String?,
) {
    fun nodeFingerprint(): String = PairingUriParser.fingerprint(nodeId)
}

sealed class PairingUriValidationResult {
    data class Valid(val payload: ParsedPairingUri) : PairingUriValidationResult()
    data class Invalid(val reason: String) : PairingUriValidationResult()
}

/**
 * Pure-Kotlin strict validator and parser for `brimdrop://pair?...` QR URIs and optional
 * Tailscale HTTPS routes, aligned with `core/crates/brimdrop-core/src/pairing.rs`.
 */
object PairingUriParser {
    const val SUPPORTED_VERSION = 1
    const val REQUIRED_TOKEN_BYTES = 32
    private val HEX_64_REGEX = Regex("^[0-9a-fA-F]{64}$")
    private val BASE64URL_NOPAD_REGEX = Regex("^[A-Za-z0-9_-]+$")
    private val IPV4_PORT_REGEX = Regex("^(\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}):(\\d{1,5})$")
    private val IPV6_PORT_REGEX = Regex("^\\[([0-9a-fA-F:]+)]:(\\d{1,5})$")

    fun parse(
        rawUri: String,
        nowUnixSecs: Long = System.currentTimeMillis() / 1000L,
    ): PairingUriValidationResult {
        val trimmed = rawUri.trim()
        if (trimmed.isEmpty()) {
            return PairingUriValidationResult.Invalid("Pairing URI is empty.")
        }

        val uri = try {
            URI(trimmed)
        } catch (e: Exception) {
            return PairingUriValidationResult.Invalid("Malformed pairing URI: ${e.message}")
        }

        val scheme = uri.scheme?.lowercase()
        if (scheme != "brimdrop") {
            return PairingUriValidationResult.Invalid(
                "Unsupported URI scheme '${uri.scheme ?: ""}', expected 'brimdrop://pair?...'.",
            )
        }

        val host = uri.host?.lowercase()
        if (host != "pair") {
            return PairingUriValidationResult.Invalid(
                "Unsupported URI host '${uri.host ?: ""}', expected 'pair'.",
            )
        }

        val rawQuery = uri.rawQuery
        if (rawQuery.isNullOrBlank()) {
            return PairingUriValidationResult.Invalid("Pairing URI is missing required query parameters.")
        }

        var version = SUPPORTED_VERSION
        var nodeId: String? = null
        var token: String? = null
        var deviceName: String? = null
        var expiresAtUnix: Long? = null
        var relayUrl: String? = null
        var tailscaleUrl: String? = null
        val lanAddrs = mutableListOf<String>()

        for (pair in rawQuery.split('&')) {
            if (pair.isBlank()) continue
            val eqIdx = pair.indexOf('=')
            val key = decodeQueryComponent(if (eqIdx >= 0) pair.substring(0, eqIdx) else pair)
            val value = if (eqIdx >= 0) decodeQueryComponent(pair.substring(eqIdx + 1)) else ""

            when (key) {
                "v" -> {
                    val parsedVersion = value.toIntOrNull()
                        ?: return PairingUriValidationResult.Invalid("Invalid version parameter '$value'.")
                    version = parsedVersion
                }
                "node" -> nodeId = value.trim()
                "token" -> token = value.trim()
                "name" -> if (value.isNotBlank()) deviceName = value.trim()
                "exp" -> {
                    val parsedExp = value.toLongOrNull()
                        ?: return PairingUriValidationResult.Invalid("Invalid expiration timestamp '$value'.")
                    expiresAtUnix = parsedExp
                }
                "relay" -> if (value.isNotBlank()) relayUrl = value.trim()
                "lan" -> {
                    value.split(',').forEach { part ->
                        val cleaned = part.trim()
                        if (cleaned.isNotEmpty()) lanAddrs.add(cleaned)
                    }
                }
                "ts" -> if (value.isNotBlank()) tailscaleUrl = value.trim()
                else -> Unit // Ignore unknown future optional query parameters cleanly
            }
        }

        if (version != SUPPORTED_VERSION) {
            return PairingUriValidationResult.Invalid(
                "Unsupported pairing URI version $version (supported: $SUPPORTED_VERSION).",
            )
        }

        val validatedNode = nodeId
        if (validatedNode.isNullOrBlank()) {
            return PairingUriValidationResult.Invalid("Missing required 'node' parameter.")
        }
        if (!HEX_64_REGEX.matches(validatedNode)) {
            return PairingUriValidationResult.Invalid(
                "Invalid iroh NodeId format (expected 64-character hex public key).",
            )
        }

        val validatedToken = token
        if (validatedToken.isNullOrBlank()) {
            return PairingUriValidationResult.Invalid("Missing required 'token' parameter.")
        }
        if (!BASE64URL_NOPAD_REGEX.matches(validatedToken)) {
            return PairingUriValidationResult.Invalid("Pairing token must be unpadded base64url.")
        }
        val decodedToken = try {
            Base64.getUrlDecoder().decode(validatedToken)
        } catch (e: IllegalArgumentException) {
            return PairingUriValidationResult.Invalid("Invalid base64url pairing token.")
        }
        if (decodedToken.size != REQUIRED_TOKEN_BYTES) {
            return PairingUriValidationResult.Invalid(
                "Pairing token must decode to $REQUIRED_TOKEN_BYTES bytes (256-bit), got ${decodedToken.size}.",
            )
        }

        val validatedExp = expiresAtUnix
            ?: return PairingUriValidationResult.Invalid("Missing required 'exp' parameter.")
        if (validatedExp <= 0L) {
            return PairingUriValidationResult.Invalid("Expiration timestamp must be positive.")
        }
        if (nowUnixSecs > validatedExp) {
            return PairingUriValidationResult.Invalid("Pairing QR has expired. Generate a fresh QR code on your Mac.")
        }

        if (relayUrl != null) {
            val relayCheck = validateRelayUrl(relayUrl)
            if (relayCheck.isFailure) {
                return PairingUriValidationResult.Invalid(
                    relayCheck.exceptionOrNull()?.message ?: "Invalid relay URL.",
                )
            }
        }

        for (lan in lanAddrs) {
            if (!isValidSocketAddress(lan)) {
                return PairingUriValidationResult.Invalid("Invalid LAN socket address '$lan'.")
            }
        }

        val normalizedTailscale = if (tailscaleUrl != null) {
            val tsCheck = validateTailscaleHttpsUrl(tailscaleUrl)
            if (tsCheck.isFailure) {
                return PairingUriValidationResult.Invalid(
                    tsCheck.exceptionOrNull()?.message ?: "Invalid Tailscale HTTPS URL.",
                )
            }
            tsCheck.getOrNull()
        } else {
            null
        }

        return PairingUriValidationResult.Valid(
            ParsedPairingUri(
                rawUri = trimmed,
                version = version,
                nodeId = validatedNode.lowercase(),
                token = validatedToken,
                deviceName = deviceName ?: "Brimdrop Host",
                expiresAtUnix = validatedExp,
                relayUrl = relayUrl,
                lanAddrs = lanAddrs.toList(),
                tailscaleUrl = normalizedTailscale,
            ),
        )
    }

    /**
     * Validates an optional Tailscale HTTPS route URL:
     * - Strictly requires `https://` scheme (rejects `http://` cleartext downgrade).
     * - Rejects empty host, embedded userinfo credentials, and loopback hosts.
     */
    fun validateTailscaleHttpsUrl(raw: String): Result<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Tailscale URL cannot be empty."))
        }
        val uri = try {
            URI(trimmed)
        } catch (e: Exception) {
            return Result.failure(IllegalArgumentException("Malformed Tailscale URL: ${e.message}"))
        }

        val scheme = uri.scheme?.lowercase()
        if (scheme != "https") {
            return Result.failure(
                IllegalArgumentException("Tailscale route must use https:// scheme (got '${scheme ?: "none"}')."),
            )
        }
        if (!uri.rawUserInfo.isNullOrEmpty()) {
            return Result.failure(
                IllegalArgumentException("Tailscale HTTPS URL must not contain embedded credentials."),
            )
        }
        val host = uri.host?.trim()?.lowercase()
        if (host.isNullOrEmpty()) {
            return Result.failure(IllegalArgumentException("Tailscale HTTPS URL must include a valid host."))
        }
        if (host == "localhost" || host == "::1" || host.startsWith("127.")) {
            return Result.failure(IllegalArgumentException("Tailscale HTTPS URL must not target loopback host '$host'."))
        }
        if (uri.port != -1 && (uri.port !in 1..65535)) {
            return Result.failure(IllegalArgumentException("Invalid port ${uri.port} in Tailscale URL."))
        }

        val normalized = URI(
            "https",
            null,
            host,
            uri.port,
            uri.rawPath?.trimEnd('/'),
            uri.rawQuery,
            null,
        ).toString().trimEnd('/')
        return Result.success(normalized)
    }

    fun fingerprint(nodeId: String): String {
        val clean = nodeId.trim().lowercase()
        if (clean.length < 16) return clean
        return "${clean.substring(0, 8)}…${clean.substring(clean.length - 8)}"
    }

    private fun validateRelayUrl(raw: String): Result<String> {
        val uri = try {
            URI(raw)
        } catch (e: Exception) {
            return Result.failure(IllegalArgumentException("Invalid relay URL '$raw': ${e.message}"))
        }
        val scheme = uri.scheme?.lowercase()
        if ((scheme != "https" && scheme != "http") || uri.host.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("Relay URL must be http(s) with a valid host: $raw"))
        }
        return Result.success(raw)
    }

    private fun isValidSocketAddress(candidate: String): Boolean {
        val v4 = IPV4_PORT_REGEX.matchEntire(candidate)
        if (v4 != null) {
            val ip = v4.groupValues[1]
            val port = v4.groupValues[2].toIntOrNull() ?: return false
            if (port !in 1..65535) return false
            val octets = ip.split('.')
            return octets.size == 4 && octets.all { it.toIntOrNull()?.let { n -> n in 0..255 } == true }
        }
        val v6 = IPV6_PORT_REGEX.matchEntire(candidate)
        if (v6 != null) {
            val ip = v6.groupValues[1]
            val port = v6.groupValues[2].toIntOrNull() ?: return false
            if (port !in 1..65535) return false
            return try {
                InetAddress.getByName(ip)
                true
            } catch (_: Exception) {
                false
            }
        }
        return false
    }

    private fun decodeQueryComponent(raw: String): String =
        try {
            URLDecoder.decode(raw, StandardCharsets.UTF_8.name())
        } catch (_: Exception) {
            raw
        }
}
