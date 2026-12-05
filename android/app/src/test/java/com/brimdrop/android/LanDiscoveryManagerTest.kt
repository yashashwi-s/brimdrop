package com.brimdrop.android

import com.brimdrop.android.service.LanEndpointValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LanDiscoveryManagerTest {
    @Test
    fun acceptsPrivateRfc1918AndUlaEndpoints() {
        assertEquals("_brimdrop._udp.", LanEndpointValidator.SERVICE_TYPE)
        assertEquals("192.168.1.42:54321", LanEndpointValidator.formatValidatedLanEndpoint("192.168.1.42", 54321))
        assertEquals("10.0.0.15:44000", LanEndpointValidator.formatValidatedLanEndpoint("10.0.0.15", 44000))
        assertEquals("172.16.5.9:51000", LanEndpointValidator.formatValidatedLanEndpoint("172.16.5.9", 51000))
        assertEquals("[fd12:3456:0:0:0:0:0:10]:54321", LanEndpointValidator.formatValidatedLanEndpoint("fd12:3456::10", 54321))
    }

    @Test
    fun rejectsPublicLoopbackCgnatAndTailscaleUla() {
        assertNull(LanEndpointValidator.formatValidatedLanEndpoint("8.8.8.8", 54321))
        assertNull(LanEndpointValidator.formatValidatedLanEndpoint("127.0.0.1", 54321))
        assertNull(LanEndpointValidator.formatValidatedLanEndpoint("100.64.10.5", 54321))
        assertNull(LanEndpointValidator.formatValidatedLanEndpoint("169.254.1.9", 54321))
        assertNull(LanEndpointValidator.formatValidatedLanEndpoint("fd7a:115c:a1e0::1", 54321))
        assertNull(LanEndpointValidator.formatValidatedLanEndpoint("192.168.1.42", 0))
    }
}
