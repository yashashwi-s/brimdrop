package com.brimdrop.android

import com.brimdrop.android.util.KillAggressiveness
import com.brimdrop.android.util.OemBatteryAdvisor
import com.brimdrop.android.util.OemFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OemBatteryAdvisorTest {

    @Test
    fun detectsGooglePixelFamilyAndGuidance() {
        val guidance = OemBatteryAdvisor.guidanceFor(manufacturer = "Google", brand = "google")
        assertEquals(OemFamily.GOOGLE_PIXEL, guidance.family)
        assertEquals(KillAggressiveness.LOW, guidance.aggressiveness)
        assertTrue(guidance.steps.isNotEmpty())
        assertTrue(guidance.steps.any { it.contains("Unrestricted", ignoreCase = true) })
    }

    @Test
    fun detectsSamsungOneUiGuidance() {
        val guidance = OemBatteryAdvisor.guidanceFor(manufacturer = "samsung", brand = "samsung")
        assertEquals(OemFamily.SAMSUNG, guidance.family)
        assertEquals(KillAggressiveness.HIGH, guidance.aggressiveness)
        assertTrue(guidance.steps.any { it.contains("Never auto sleeping apps", ignoreCase = true) })
    }

    @Test
    fun detectsXiaomiRedmiAndPocoHyperOsGuidance() {
        for (mfr in listOf("Xiaomi", "Redmi", "POCO")) {
            val guidance = OemBatteryAdvisor.guidanceFor(manufacturer = mfr, brand = mfr)
            assertEquals("Expected XIAOMI family for $mfr", OemFamily.XIAOMI, guidance.family)
            assertEquals(KillAggressiveness.VERY_HIGH, guidance.aggressiveness)
            assertTrue(guidance.steps.any { it.contains("Autostart", ignoreCase = true) })
        }
    }

    @Test
    fun detectsOnePlusRealmeAndOppoColorOsGuidance() {
        for (mfr in listOf("OnePlus", "realme", "OPPO")) {
            val guidance = OemBatteryAdvisor.guidanceFor(manufacturer = mfr, brand = mfr)
            assertEquals("Expected ONEPLUS_REALME_OPPO family for $mfr", OemFamily.ONEPLUS_REALME_OPPO, guidance.family)
            assertEquals(KillAggressiveness.VERY_HIGH, guidance.aggressiveness)
            assertTrue(guidance.steps.any { it.contains("auto-launch", ignoreCase = true) })
        }
    }

    @Test
    fun fallsBackToGenericGuidanceForUnknownOems() {
        val guidance = OemBatteryAdvisor.guidanceFor(manufacturer = "Fairphone", brand = "Fairphone")
        assertEquals(OemFamily.GENERIC, guidance.family)
        assertEquals(KillAggressiveness.MODERATE, guidance.aggressiveness)
        assertTrue(guidance.steps.isNotEmpty())
    }
}
