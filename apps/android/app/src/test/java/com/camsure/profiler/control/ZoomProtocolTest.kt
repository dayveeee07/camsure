package com.camsure.profiler.control

import org.junit.Assert.*
import org.junit.Test

class ZoomProtocolTest {
    @Test fun preservesTheSharedWireFixtureAndSessionIdentity() {
        val message = ZoomMessage(1, 0x12345678, 0, 0x0102030405060708, .5f, 8f)
        val hex = message.encode().joinToString("") { "%02x".format(it.toInt() and 255) }
        assertEquals("43535a3100000001123456780000000001020304050607083f000000410000003f8000003f8000007fc0000000000000" +
            "00000000000000000000000000000000", hex)
        val roundtrip = ZoomMessage.decode(message.encode())
        assertEquals(message.nonce, roundtrip.nonce)
        assertEquals(message.ssrc, roundtrip.ssrc)
        assertEquals(.5f, roundtrip.minimum)
        assertTrue(roundtrip.reported.isNaN())
    }
    @Test fun rejectsMalformedFramesAndUnsafeNumbers() {
        fun rejected(bytes: ByteArray) {
            try { ZoomMessage.decode(bytes); fail("Malformed zoom frame accepted") } catch (_: IllegalArgumentException) {}
        }
        val valid = ZoomMessage(3, 9, 1, 123, requested = 2f).encode()
        rejected(valid.copyOf(63))
        rejected(valid.copyOf().apply { this[0] = 0 })
        rejected(valid.copyOf().apply { this[7] = 99 })
        rejected(valid.copyOf().apply { this[63] = 1 })
        rejected(ZoomMessage(3, 9, 1, 123, requested = Float.NaN).encode())
        rejected(ZoomMessage(2, 9, 1, 123, reported = Float.POSITIVE_INFINITY).encode())
    }
}
