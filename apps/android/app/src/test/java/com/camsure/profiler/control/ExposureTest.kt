package com.camsure.profiler.control

import org.junit.Assert.*
import org.junit.Test

class ExposureTest {
    private val cap = ExposureCapability(80, 3200, 100_000L, 33_333_333L)
    private fun discover(sensor: Boolean = true, off: Boolean = true, keys: Boolean = true,
                         minIso: Int? = 80, maxIso: Int? = 3200, minTime: Long? = 100_000,
                         maxTime: Long? = 1_000_000_000) =
        ExposureCapability.discover(sensor, off, keys, minIso, maxIso, minTime, maxTime, 33_333_333)

    @Test fun capabilitiesRequireAllMetadata() {
        assertEquals(cap, discover())
        assertNull(discover(sensor = false))
        assertNull(discover(off = false))
        assertNull(discover(keys = false))
        assertNull(discover(minIso = null))
        assertNull(discover(maxIso = null))
        assertNull(discover(minTime = null))
        assertNull(discover(maxTime = null))
    }
    @Test fun invalidRangesFailClosed() {
        assertNull(discover(minIso = 0))
        assertNull(discover(minIso = 4000))
        assertNull(discover(minTime = 0))
        assertNull(discover(minTime = 40_000_000))
        assertNull(discover(maxTime = 50_000))
    }
    @Test fun isoBounds() {
        listOf(-1 to 80, 80 to 80, 400 to 400, 3200 to 3200, Int.MAX_VALUE to 3200)
            .forEach { (input, output) -> assertEquals(output, cap.iso(input)) }
    }
    @Test fun timeBounds() {
        listOf(-1L to 100_000L, 100_000L to 100_000L, 8_333_333L to 8_333_333L,
            33_333_333L to 33_333_333L, Long.MAX_VALUE to 33_333_333L)
            .forEach { (input, output) -> assertEquals(output, cap.time(input)) }
    }
    @Test fun manualStartsFromResultsAndRetainsAutoPreferences() {
        val original = CameraControlValues(exposure = 3, aeLock = true, torch = true, focusDistance = 2f)
        val manual = exposureTransition(original, ExposureMode.MANUAL, cap, 500, 8_333_333)
        assertEquals(ExposureMode.MANUAL, manual.exposureMode)
        assertEquals(500, manual.iso)
        assertEquals(8_333_333L, manual.exposureTimeNs)
        assertEquals(3, manual.exposure)
        assertTrue(manual.aeLock)
        assertTrue(manual.torch)
        assertEquals(2f, manual.focusDistance)
    }
    @Test fun missingAndInvalidResultsUseDocumentedDefaults() {
        for (reading in listOf(null, -1, 0)) {
            val manual = exposureTransition(CameraControlValues(), ExposureMode.MANUAL, cap, reading, reading?.toLong())
            assertEquals(80, manual.iso)
            assertEquals(16_666_667L, manual.exposureTimeNs)
        }
        val tiny = cap.copy(timeMaxNs = 1_000_000)
        assertEquals(1_000_000L, exposureTransition(CameraControlValues(), ExposureMode.MANUAL, tiny, null, null).exposureTimeNs)
    }
    @Test fun reportedValuesAreClamped() {
        val manual = exposureTransition(CameraControlValues(), ExposureMode.MANUAL, cap, 9999, Long.MAX_VALUE)
        assertEquals(3200, manual.iso)
        assertEquals(33_333_333L, manual.exposureTimeNs)
    }
    @Test fun autoClearsManualKeysAndRestoresEvLock() {
        val manual = CameraControlValues(exposureMode = ExposureMode.MANUAL, iso = 400, exposureTimeNs = 8_333_333, exposure = 3, aeLock = true)
        val submittedManual = exposureRequest(manual, cap, 33_333_333)
        assertTrue(submittedManual.manual)
        assertEquals(0, submittedManual.ev)
        assertFalse(submittedManual.aeLock)
        assertEquals(33_333_333L, submittedManual.frameNs)
        val auto = exposureTransition(manual, ExposureMode.AUTO, cap, null, null)
        val request = exposureRequest(auto, cap, 33_333_333)
        assertFalse(request.manual)
        assertNull(request.iso)
        assertNull(request.timeNs)
        assertNull(request.frameNs)
        assertEquals(3, request.ev)
        assertTrue(request.aeLock)
    }
    @Test fun autoCannotRetainSensorOverrides() {
        val auto = validateExposure(CameraControlValues(iso = 800, exposureTimeNs = 100_000), cap)
        assertNull(auto.iso)
        assertNull(auto.exposureTimeNs)
    }
    @Test fun newRouteRevalidatesBeforeSubmission() {
        val old = CameraControlValues(exposureMode = ExposureMode.MANUAL, iso = 3200, exposureTimeNs = 33_333_333)
        val newCap = ExposureCapability(100, 800, 200_000, 16_666_666)
        val request = exposureRequest(old, newCap, 16_666_666)
        assertEquals(800, request.iso)
        assertEquals(16_666_666L, request.timeNs)
        val unsupported = validateExposure(old, null)
        assertEquals(ExposureMode.AUTO, unsupported.exposureMode)
        assertNull(unsupported.iso)
        assertNull(unsupported.exposureTimeNs)
    }
    @Test fun sliderExtremesAndMonotonicity() {
        for ((min, max) in listOf(80L to 3200L, 100_000L to 33_333_333L, 100L to 100L)) {
            assertEquals(min, exposureSliderValue(0, min, max))
            assertEquals(max, exposureSliderValue(1000, min, max))
            val values = (0..1000).map { exposureSliderValue(it, min, max) }
            assertTrue(values.zipWithNext().all { (a, b) -> a <= b })
            assertTrue(values.all { it in min..max })
        }
    }
    @Test fun shutterFormattingPreservesExactInputSeparately() {
        assertEquals("1/120 s", shutterLabel(8_333_333))
        assertEquals("1.50 s", shutterLabel(1_500_000_000))
    }
    @Test fun shutterDetentsFilterToSensorAndFrameBounds() {
        assertEquals(
            listOf(33_333_333L, 20_000_000L, 16_666_667L, 10_000_000L, 8_333_333L, 4_000_000L, 2_000_000L),
            shutterDetents(100_000L, 33_333_333L)
        )
        assertEquals(
            listOf(16_666_667L, 10_000_000L, 8_333_333L, 4_000_000L),
            shutterDetents(3_000_000L, 16_666_667L)
        )
        assertTrue(shutterDetents(500_000L, 1_000_000L).isEmpty())
    }
}
