package com.brimdrop.android

import com.brimdrop.android.util.PairingUriParser
import com.brimdrop.android.util.PairingUriValidationResult
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingUriParserTest {

    private val validNodeId =
        "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    private val validToken =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { (it + 1).toByte() })
    private val now = 1_800_000_000L
    private val validExp = now + 300L

    @Test
    fun parsesValidCompletePairingUri() {
        val uri = "brimdrop://pair?v=1&node=$validNodeId&token=$validToken&exp=$validExp" +
            "&name=Yash%20MacBook%20Pro&lan=192.168.1.42:54321" +
            "&ts=https%3A%2F%2Fmac.tail1234.ts.net&relay=https%3A%2F%2Frelay.brimdrop.app"

        val result = PairingUriParser.parse(uri, nowUnixSecs = now)
        assertTrue("Expected valid URI, got $result", result is PairingUriValidationResult.Valid)
        val payload = (result as PairingUriValidationResult.Valid).payload
        assertEquals(1, payload.version)
        assertEquals(validNodeId, payload.nodeId)
        assertEquals(validToken, payload.token)
        assertEquals("Yash MacBook Pro", payload.deviceName)
        assertEquals(listOf("192.168.1.42:54321"), payload.lanAddrs)
        assertEquals("https://mac.tail1234.ts.net", payload.tailscaleUrl)
        assertEquals("https://relay.brimdrop.app", payload.relayUrl)
    }

    @Test
    fun rejectsWrongSchemeAndWrongHost() {
        val badScheme = "https://pair?v=1&node=$validNodeId&token=$validToken&exp=$validExp"
        assertTrue(PairingUriParser.parse(badScheme, now) is PairingUriValidationResult.Invalid)

        val badHost = "brimdrop://connect?v=1&node=$validNodeId&token=$validToken&exp=$validExp"
        assertTrue(PairingUriParser.parse(badHost, now) is PairingUriValidationResult.Invalid)
    }

    @Test
    fun rejectsMissingOrUndersizedToken() {
        val missingToken = "brimdrop://pair?v=1&node=$validNodeId&exp=$validExp"
        val res1 = PairingUriParser.parse(missingToken, now)
        assertTrue(res1 is PairingUriValidationResult.Invalid)
        assertTrue((res1 as PairingUriValidationResult.Invalid).reason.contains("token", ignoreCase = true))

        val shortToken = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(16) { 7 })
        val uriShort = "brimdrop://pair?v=1&node=$validNodeId&token=$shortToken&exp=$validExp"
        val res2 = PairingUriParser.parse(uriShort, now)
        assertTrue(res2 is PairingUriValidationResult.Invalid)
        assertTrue((res2 as PairingUriValidationResult.Invalid).reason.contains("32 bytes"))
    }

    @Test
    fun rejectsExpiredPairingUri() {
        val expiredUri = "brimdrop://pair?v=1&node=$validNodeId&token=$validToken&exp=${now - 10}"
        val result = PairingUriParser.parse(expiredUri, now)
        assertTrue(result is PairingUriValidationResult.Invalid)
        assertTrue((result as PairingUriValidationResult.Invalid).reason.contains("expired", ignoreCase = true))
    }

    @Test
    fun rejectsCleartextHttpAndLoopbackTailscaleUrls() {
        val httpTsUri = "brimdrop://pair?v=1&node=$validNodeId&token=$validToken&exp=$validExp" +
            "&ts=http%3A%2F%2Fmac.tail1234.ts.net"
        val res = PairingUriParser.parse(httpTsUri, now)
        assertTrue(res is PairingUriValidationResult.Invalid)
        assertTrue((res as PairingUriValidationResult.Invalid).reason.contains("https://", ignoreCase = true))

        assertTrue(PairingUriParser.validateTailscaleHttpsUrl("http://mac.ts.net").isFailure)
        assertTrue(PairingUriParser.validateTailscaleHttpsUrl("https://user:pass@mac.ts.net").isFailure)
        assertTrue(PairingUriParser.validateTailscaleHttpsUrl("https://127.0.0.1:8443").isFailure)
        assertTrue(PairingUriParser.validateTailscaleHttpsUrl("https://mac.tail1234.ts.net/").isSuccess)
    }

    @Test
    fun rejectsUnsupportedSchemaVersionAndInvalidNodeId() {
        val badVer = "brimdrop://pair?v=2&node=$validNodeId&token=$validToken&exp=$validExp"
        assertTrue(PairingUriParser.parse(badVer, now) is PairingUriValidationResult.Invalid)

        val badNode = "brimdrop://pair?v=1&node=not-a-valid-hex-node-id&token=$validToken&exp=$validExp"
        assertTrue(PairingUriParser.parse(badNode, now) is PairingUriValidationResult.Invalid)
    }
}
