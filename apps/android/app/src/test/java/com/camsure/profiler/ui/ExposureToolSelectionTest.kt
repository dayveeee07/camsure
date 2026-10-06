package com.camsure.profiler.ui

import com.camsure.profiler.control.*
import org.junit.Assert.*
import org.junit.Test

class ExposureToolSelectionTest {
    private val cap = ExposureCapability(100, 3200, 100_000, 33_333_333)

    @Test fun autoToEitherManualEditorUsesExistingTransition() {
        for (tool in listOf("iso", "shutter")) {
            var state = CameraControlValues()
            var transitions = 0
            assertTrue(selectExposureTool(tool, state.exposureMode, true) { mode ->
                transitions++
                state = exposureTransition(state, mode, cap, 400, 8_333_333)
            })
            assertEquals(1, transitions)
            assertEquals(ExposureMode.MANUAL, state.exposureMode)
            assertEquals(400, state.iso)
            assertEquals(8_333_333L, state.exposureTimeNs)
        }
    }
    @Test fun manualEditorSwitchesPreserveBothValuesWithoutCommands() {
        val state = CameraControlValues(exposureMode = ExposureMode.MANUAL, iso = 800, exposureTimeNs = 8_333_333)
        for (tool in listOf("shutter", "iso", "iso", "shutter"))
            assertTrue(selectExposureTool(tool, state.exposureMode, true) { fail("Unnecessary transition") })
        assertEquals(800, state.iso)
        assertEquals(8_333_333L, state.exposureTimeNs)
    }
    @Test fun evReturnsManualToAutoAndRestoresPreferences() {
        var state = CameraControlValues(exposureMode = ExposureMode.MANUAL, iso = 800,
            exposureTimeNs = 8_333_333, exposure = 2, aeLock = true)
        assertTrue(selectExposureTool("ev", state.exposureMode, true) { mode ->
            state = exposureTransition(state, mode, cap, null, null)
        })
        assertEquals(ExposureMode.AUTO, state.exposureMode)
        assertNull(state.iso)
        assertNull(state.exposureTimeNs)
        assertEquals(2, state.exposure)
        assertTrue(state.aeLock)
        assertTrue(selectExposureTool("ev", state.exposureMode, true) { fail("Already AUTO") })
    }
    @Test fun newUnsupportedRouteRejectsManualSelections() {
        for (tool in listOf("iso", "shutter")) {
            assertFalse(selectExposureTool(tool, ExposureMode.AUTO, false) { fail("Unsupported command") })
            assertFalse(selectExposureTool(tool, null, true) { fail("Absent owner") })
        }
        assertTrue(selectExposureTool("ev", ExposureMode.AUTO, false) { fail("Already AUTO") })
        assertTrue(selectExposureTool("focus", ExposureMode.MANUAL, false) { fail("Unrelated control") })
    }
}
