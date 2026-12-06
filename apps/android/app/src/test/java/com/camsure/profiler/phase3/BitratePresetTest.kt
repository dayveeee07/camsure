package com.camsure.profiler.phase3

import org.junit.Assert.assertEquals
import org.junit.Test

class BitratePresetTest {
    @Test
    fun autoScalesByResolutionAndClamps() {
        assertEquals(8_000_000, resolveBitrateBps(0, 1920, 1080, 500_000, 40_000_000))
        assertEquals(3_555_556, resolveBitrateBps(0, 1280, 720, 500_000, 40_000_000))
        assertEquals(32_000_000, resolveBitrateBps(0, 3840, 2160, 500_000, 40_000_000))
        assertEquals(1_500_000, resolveBitrateBps(0, 640, 360, 500_000, 40_000_000))
    }

    @Test
    fun explicitPresetIsUsedAndClampedToEncoderRange() {
        assertEquals(4_000_000, resolveBitrateBps(4_000_000, 1920, 1080, 1_000_000, 20_000_000))
        assertEquals(12_000_000, resolveBitrateBps(12_000_000, 1280, 720, 1_000_000, 20_000_000))
        assertEquals(10_000_000, resolveBitrateBps(16_000_000, 1920, 1080, 1_000_000, 10_000_000))
        assertEquals(5_000_000, resolveBitrateBps(4_000_000, 1920, 1080, 5_000_000, 20_000_000))
    }

    @Test
    fun presetLookupFallsBackToAuto() {
        assertEquals(BitratePreset.MBPS_6, BitratePreset.fromBitrateBps(6_000_000))
        assertEquals(BitratePreset.AUTO, BitratePreset.fromBitrateBps(999_999))
    }
}
