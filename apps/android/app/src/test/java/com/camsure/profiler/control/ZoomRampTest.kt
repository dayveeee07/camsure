package com.camsure.profiler.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomRampTest {
    @Test
    fun parsesValidSmoothZoomCommandsAndRejectsMalformed() {
        assertEquals(SmoothZoomCommand(2.5f, 1200), parseSmoothZoomCommand("2.5|1200"))
        assertEquals(SmoothZoomCommand(1.75f, 0), parseSmoothZoomCommand("1.75"))
        assertEquals(SmoothZoomCommand(3.0f, 10_000), parseSmoothZoomCommand("3.0|25000"))
        assertEquals(SmoothZoomCommand(1.2f, 0), parseSmoothZoomCommand("1.2|-50"))
        assertNull(parseSmoothZoomCommand(""))
        assertNull(parseSmoothZoomCommand("0|500"))
        assertNull(parseSmoothZoomCommand("-1.5|500"))
        assertNull(parseSmoothZoomCommand("NaN|500"))
        assertNull(parseSmoothZoomCommand("2.0|abc"))
    }

    @Test
    fun logarithmicSmoothstepRampHitsGeometricMidpointAndCompletes() {
        val controller = SmoothZoomController()
        val t0 = 1_000_000_000L
        controller.start(fromZoom = 1.0f, targetZoom = 4.0f, startNs = t0, durationMs = 1000)
        assertTrue(controller.isActive)

        val (startRatio, startDone) = controller.sample(t0)
        assertFalse(startDone)
        assertEquals(1.0f, startRatio, 0.0001f)

        // At t = 0.5, smoothstep u = 0.5, geometric mean of 1.0x and 4.0x is 2.0x.
        val (midRatio, midDone) = controller.sample(t0 + 500_000_000L)
        assertFalse(midDone)
        assertEquals(2.0f, midRatio, 0.0001f)

        // Retarget mid-ramp from current position (~2.0x) to 1.0x over 500ms.
        controller.start(fromZoom = midRatio, targetZoom = 1.0f, startNs = t0 + 500_000_000L, durationMs = 500)
        assertTrue(controller.isActive)
        val (doneRatio, done) = controller.sample(t0 + 1_000_000_000L)
        assertTrue(done)
        assertFalse(controller.isActive)
        assertEquals(1.0f, doneRatio, 0.0001f)
    }

    @Test
    fun zeroDurationOrCancelStopsImmediately() {
        val controller = SmoothZoomController()
        controller.start(fromZoom = 1.0f, targetZoom = 2.0f, startNs = 100L, durationMs = 0)
        assertFalse(controller.isActive)
        val (instantRatio, instantDone) = controller.sample(100L)
        assertTrue(instantDone)
        assertEquals(2.0f, instantRatio, 0.0001f)

        controller.start(fromZoom = 1.0f, targetZoom = 3.0f, startNs = 100L, durationMs = 1500)
        assertTrue(controller.isActive)
        controller.cancel()
        assertFalse(controller.isActive)
        assertNotNull(parseSmoothZoomCommand("2.0|1200"))
    }
}
