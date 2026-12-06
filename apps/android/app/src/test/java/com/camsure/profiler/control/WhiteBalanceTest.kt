package com.camsure.profiler.control

import android.hardware.camera2.CaptureRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhiteBalanceTest {
    @Test
    fun kelvinGainsNeutralizeWarmAndCoolLightingWithinBounds() {
        val warm = WhiteBalance.kelvinToRggbGains(2700)
        assertEquals(4, warm.size)
        assertEquals(1.0f, warm[1], 0.0001f)
        assertEquals(1.0f, warm[2], 0.0001f)
        assertTrue("Warm bulbs should boost blue over red", warm[3] > warm[0])

        val cool = WhiteBalance.kelvinToRggbGains(7500)
        assertEquals(1.0f, cool[1], 0.0001f)
        assertEquals(1.0f, cool[2], 0.0001f)
        assertTrue("Cool shade should boost red over blue", cool[0] > cool[3])

        for (k in listOf(1000, 2500, 3200, 4500, 5600, 6500, 8000, 12000)) {
            val g = WhiteBalance.kelvinToRggbGains(k)
            assertTrue(g.all { it.isFinite() && it in 0.5f..4.0f })
        }
    }

    @Test
    fun snapKelvinRoundsAndClampsTo100KSteps() {
        assertEquals(2500, WhiteBalance.snapKelvin(1800))
        assertEquals(2500, WhiteBalance.snapKelvin(2540))
        assertEquals(3200, WhiteBalance.snapKelvin(3160))
        assertEquals(5600, WhiteBalance.snapKelvin(5600))
        assertEquals(8000, WhiteBalance.snapKelvin(9500))
    }

    @Test
    fun capabilityDiscoveryGatesPresetsAndManualKelvin() {
        val full = WhiteBalanceCapability.discover(
            availableAwbModes = intArrayOf(
                CaptureRequest.CONTROL_AWB_MODE_OFF,
                CaptureRequest.CONTROL_AWB_MODE_AUTO,
                CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT,
                CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT
            ),
            requestKeysPresent = true,
            manualPostProcessing = true,
            colorCorrectionKeysPresent = true,
            awbLockAvailable = true
        )
        assertEquals(
            listOf(WhiteBalanceMode.AUTO, WhiteBalanceMode.INCANDESCENT, WhiteBalanceMode.DAYLIGHT),
            full.presets
        )
        assertTrue(full.manualKelvin)
        assertTrue(full.awbLock)
        assertTrue(full.hasAny)

        val noManual = WhiteBalanceCapability.discover(
            availableAwbModes = intArrayOf(
                CaptureRequest.CONTROL_AWB_MODE_OFF,
                CaptureRequest.CONTROL_AWB_MODE_AUTO
            ),
            requestKeysPresent = true,
            manualPostProcessing = false,
            colorCorrectionKeysPresent = true,
            awbLockAvailable = false
        )
        assertFalse(noManual.manualKelvin)
        assertFalse(noManual.hasAny)

        val noKeys = WhiteBalanceCapability.discover(
            availableAwbModes = intArrayOf(CaptureRequest.CONTROL_AWB_MODE_AUTO, CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT),
            requestKeysPresent = false,
            manualPostProcessing = true,
            colorCorrectionKeysPresent = true,
            awbLockAvailable = false
        )
        assertTrue(noKeys.presets.isEmpty())
        assertFalse(noKeys.manualKelvin)
        assertFalse(noKeys.hasAny)
    }
}
