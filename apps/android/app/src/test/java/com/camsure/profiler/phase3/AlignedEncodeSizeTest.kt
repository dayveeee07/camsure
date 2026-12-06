package com.camsure.profiler.phase3

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlignedEncodeSizeTest {
    @Test
    fun roundsOddHeightOrWidthToEncoderAlignmentWhenNeeded() {
        assertEquals(1920 to 1088, alignedEncodeSize(1920, 1080, 16, 16))
        assertEquals(864 to 480, alignedEncodeSize(854, 480, 16, 16))
    }

    @Test
    fun returnsNullWhenAlreadyAlignedOrInvalid() {
        assertNull(alignedEncodeSize(1920, 1080, 2, 2))
        assertNull(alignedEncodeSize(1280, 720, 16, 16))
        assertNull(alignedEncodeSize(3840, 2160, 16, 16))
        assertNull(alignedEncodeSize(0, 1080, 16, 16))
        assertNull(alignedEncodeSize(1920, 1080, 0, 16))
        assertNull(alignedEncodeSize(1920, 1080, 16, -4))
        assertNull(alignedEncodeSize(1920, 1080, 128, 16))
    }
}
