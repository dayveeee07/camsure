package com.camsure.profiler.phase3

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveBitrateControllerTest {
    @Test
    fun stepsDownOnCongestionRespectsCooldownAndRecoversCleanly() {
        val abr = AdaptiveBitrateController(8_000_000, 500_000, 20_000_000)
        assertEquals(8_000_000, abr.ceilingBps)
        assertEquals(2_000_000, abr.floorBps)

        // Heavy loss triggers 25% step down to 6 Mbps
        val firstDrop = abr.onMetricsTick(lossPermille = 60, nackDelta = 0, kfDelta = 0, slowSendDelta = 0, queueDropDelta = 0)
        assertEquals(6_000_000, firstDrop)

        // Cooldown suppresses consecutive immediate drop (2 ticks)
        assertNull(abr.onMetricsTick(lossPermille = 60, nackDelta = 0, kfDelta = 0, slowSendDelta = 0, queueDropDelta = 0))
        assertNull(abr.onMetricsTick(lossPermille = 60, nackDelta = 0, kfDelta = 0, slowSendDelta = 0, queueDropDelta = 0))

        // After cooldown, moderate loss drops another 12%
        val secondDrop = abr.onMetricsTick(lossPermille = 20, nackDelta = 0, kfDelta = 0, slowSendDelta = 0, queueDropDelta = 0)
        assertNotNull(secondDrop)
        assertTrue(secondDrop!! in 5_200_000..5_350_000)

        // Clean ticks step back up only after cooldown expires + 4 clean ticks
        repeat(3) {
            assertNull(abr.onMetricsTick(lossPermille = 0, nackDelta = 0, kfDelta = 0, slowSendDelta = 0, queueDropDelta = 0))
        }
        val stepUp = abr.onMetricsTick(lossPermille = 0, nackDelta = 0, kfDelta = 0, slowSendDelta = 0, queueDropDelta = 0)
        assertNotNull(stepUp)
        assertTrue(stepUp!! > secondDrop)
    }

    @Test
    fun neverDropsBelowFloorOrAboveCeiling() {
        val abr = AdaptiveBitrateController(6_000_000, 500_000, 20_000_000)
        repeat(30) {
            abr.onMetricsTick(lossPermille = 100, nackDelta = 10, kfDelta = 5, slowSendDelta = 5, queueDropDelta = 2)
        }
        assertEquals(1_500_000, abr.currentBps)
    }
}
